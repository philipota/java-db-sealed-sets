package com.dbsealedsets.secrets;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.narayana.jta.TransactionExceptionResult;

/**
 * Issues and rotates owner refresh tokens.
 *
 * <p>Only the SHA-256 hex digest of a 32-byte {@link SecureRandom} secret is stored. The
 * raw token is returned once to the caller and is never logged. Every accepted refresh
 * rotates the token (old row used/revoked + replaced_by) and emits a new access token
 * carrying the owner's <em>current</em> token_version.</p>
 */
@ApplicationScoped
public class RefreshTokenService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();
    private static final int TOKEN_BYTES = 32;
    private static final long DEFAULT_REFRESH_TTL_SECONDS = 2_592_000L;
    private static final Object[] REFRESH_LOCKS = new Object[64];
    static {
        for (int i = 0; i < REFRESH_LOCKS.length; i++) REFRESH_LOCKS[i] = new Object();
    }

    @Inject OwnerRefreshTokenRepository tokens;
    @Inject EntityManager em;
    @Inject OwnerRepository owners;
    @Inject OwnerTokenService accessTokens;
    @Inject AuditService audit;

    @ConfigProperty(name = "secrets.owner-token.refresh-ttl-seconds", defaultValue = "2592000")
    long refreshTtlSeconds;

    public record RefreshResult(String token, String refreshToken, String tokenType, long expiresIn) {}

    /** Signals an unusable refresh token; callers translate it into a 401. */
    public static class InvalidRefreshTokenException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public InvalidRefreshTokenException() {
            super("invalid refresh token");
        }
    }

    /** Issues a new refresh token for an owner (joins the caller's transaction). */
    @Transactional
    public String issue(UUID ownerId, int tokenVersion) {
        return persist(ownerId, tokenVersion, OffsetDateTime.now()).raw();
    }

    /** Revokes every active refresh token for an owner, keeping only a single active family. */
    @Transactional
    public void revokeAllForOwner(UUID ownerId) {
        tokens.revokeActiveForOwner(ownerId, OffsetDateTime.now());
    }

    /**
     * Exchanges a raw refresh token for a new access token and a rotated refresh token.
     * A reused (already used or revoked) token revokes the whole owner family, bumps the
     * owner token_version and is audited; the transaction still commits because
     * {@code InvalidRefreshTokenException} maps to {@code TransactionExceptionResult.COMMIT}.
     */
    public RefreshResult refresh(String rawToken) {
        String hash = sha256Hex(rawToken);
        Object lock = REFRESH_LOCKS[Math.floorMod(hash.hashCode(), REFRESH_LOCKS.length)];
        synchronized (lock) {
            return QuarkusTransaction.requiringNew()
                    .exceptionHandler(t -> (t instanceof InvalidRefreshTokenException)
                            ? TransactionExceptionResult.COMMIT
                            : TransactionExceptionResult.ROLLBACK)
                    .call(() -> doRefresh(rawToken));
        }
    }

    private RefreshResult doRefresh(String rawToken) {
        OffsetDateTime now = OffsetDateTime.now();
        String hash = sha256Hex(rawToken);
        OwnerRefreshToken row = tokens.findByHash(hash).orElse(null);
        if (row == null || row.expiresAt == null || !row.expiresAt.isAfter(now)) {
            throw new InvalidRefreshTokenException();
        }

        // Version check before consuming: a token issued for an old token_version is
        // invalid without being treated as a reuse.
        Owner owner = owners.find("id", row.ownerId).firstResultOptional().orElse(null);
        if (owner == null || owner.tokenVersion != row.tokenVersion) {
            throw new InvalidRefreshTokenException();
        }

        // Atomic consumption: only one concurrent caller flips used_at/revoked_at.
        // The JVM-level lock above serialises in-process callers; this UPDATE keeps
        // cross-JVM callers safe. MariaDB can deadlock when an INSERT runs while a
        // row lock is held, so the rotated token is inserted only after the
        // consumption UPDATE has committed (see below).
        int updated = tokens.consumeIfUnused(hash, now);
        if (updated != 1) {
            OwnerRefreshToken current = tokens.findByHash(hash).orElse(null);
            if (current != null && (current.usedAt != null || current.revokedAt != null)) {
                revokeFamilyOnReuse(current, now);
            }
            throw new InvalidRefreshTokenException();
        }

        // We won the race: rotate. Persisting now runs after consumption, so no row
        // lock on the old token is held during the insert.
        IssuedRefresh next = persist(owner.id, owner.tokenVersion, now);
        row.usedAt = now;
        row.revokedAt = now;
        row.replacedBy = next.id();
        em.flush();

        String accessToken = accessTokens.issue(owner.id, owner.tokenVersion);
        return new RefreshResult(accessToken, next.raw(), "Bearer", accessTokens.ttlSeconds());
    }

    private void revokeFamilyOnReuse(OwnerRefreshToken reused, OffsetDateTime now) {
        tokens.revokeActiveForOwner(reused.ownerId, now);
        Owner owner = owners.find("id", reused.ownerId).firstResultOptional().orElse(null);
        if (owner != null) {
            owner.tokenVersion = owner.tokenVersion + 1;
        }
        // Fail-closed: if the audit write fails this transaction rolls back.
        audit.record("REFRESH_TOKEN_REUSED", AuditActorContext.ZERO, reused.ownerId,
                null, null, false, "refresh token reuse detected");
        throw new InvalidRefreshTokenException();
    }

    private IssuedRefresh persist(UUID ownerId, int tokenVersion, OffsetDateTime now) {
        String raw = generateToken();
        OwnerRefreshToken row = new OwnerRefreshToken();
        row.id = UuidV7.generate();
        row.ownerId = ownerId;
        row.tokenHash = sha256Hex(raw);
        row.tokenVersion = tokenVersion;
        row.issuedAt = now;
        row.expiresAt = now.plusSeconds(ttlSeconds());
        tokens.persist(row);
        return new IssuedRefresh(row.id, raw);
    }

    private long ttlSeconds() {
        return refreshTtlSeconds > 0 ? refreshTtlSeconds : DEFAULT_REFRESH_TTL_SECONDS;
    }

    static String generateToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return BASE64_URL.encodeToString(bytes);
    }

    static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private record IssuedRefresh(UUID id, String raw) {}
}
