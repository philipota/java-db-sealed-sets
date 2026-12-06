package com.dbsealedsets.secrets;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.BadRequestException;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;

/** Admin operations on the JWT denylist and the global admin-token cutoff. */
@ApplicationScoped
public class AdminTokenRevocationService {
    public static final String REVOKE_ALL_CONFIRMATION = "REVOKE_ALL_ADMIN_TOKENS";
    private static final int MAX_JTI_LENGTH = 64;
    private static final int MAX_DETAIL_LENGTH = 256;
    private static final long DEFAULT_REVOCATION_TTL_SECONDS = 86_400L;

    @Inject RevokedTokenRepository revokedTokens;
    @Inject TokenRevocationStateRepository states;
    @Inject AuditService audit;

    @ConfigProperty(name = "secrets.auth.revocation-ttl-seconds", defaultValue = "86400")
    long revocationTtlSeconds;

    public record RevokeResult(String jti, boolean revoked) {}

    public record RevokeAllResult(OffsetDateTime revokedBefore) {}

    /** Adds (or refreshes) one jti in the denylist. The audit row is in the same transaction. */
    @Transactional
    public RevokeResult revoke(String jti, String reason) {
        if (jti == null || jti.isBlank()) {
            throw new BadRequestException("jti is required");
        }
        String normalized = jti.trim();
        if (normalized.length() > MAX_JTI_LENGTH) {
            throw new BadRequestException("jti must be at most " + MAX_JTI_LENGTH + " characters");
        }
        OffsetDateTime now = OffsetDateTime.now();
        RevokedToken row = revokedTokens.findByIdOptional(normalized).orElseGet(RevokedToken::new);
        row.jti = normalized;
        row.revokedAt = now;
        row.expiresAt = now.plusSeconds(ttlSeconds());
        revokedTokens.persist(row);
        audit.record("TOKEN_REVOKED", AuditActorContext.ZERO, AuditActorContext.ZERO,
                null, null, true, truncate(reason));
        return new RevokeResult(normalized, true);
    }

    /**
     * Rejects every admin token issued before the cutoff. The stored cutoff is monotonic:
     * a call can only move it forward. {@code issuedBefore} defaults to now.
     */
    @Transactional
    public RevokeAllResult revokeAll(String confirm, String issuedBefore) {
        if (!REVOKE_ALL_CONFIRMATION.equals(confirm)) {
            throw new BadRequestException("confirm must be " + REVOKE_ALL_CONFIRMATION);
        }
        OffsetDateTime requested = (issuedBefore == null || issuedBefore.isBlank())
                ? OffsetDateTime.now()
                : parseIssuedBefore(issuedBefore);

        TokenRevocationState state = states.findByIdOptional(TokenRevocationStateRepository.STATE_ID)
                .orElseGet(() -> {
                    TokenRevocationState created = new TokenRevocationState();
                    created.id = TokenRevocationStateRepository.STATE_ID;
                    return created;
                });
        OffsetDateTime effective = state.adminRevokedBefore;
        if (effective == null || requested.isAfter(effective)) {
            effective = requested;
        }
        state.adminRevokedBefore = effective;
        states.persist(state);

        audit.record("ADMIN_TOKENS_REVOKED", AuditActorContext.ZERO, AuditActorContext.ZERO,
                null, null, true, "revokedBefore=" + effective);
        return new RevokeAllResult(effective);
    }

    private long ttlSeconds() {
        return revocationTtlSeconds > 0 ? revocationTtlSeconds : DEFAULT_REVOCATION_TTL_SECONDS;
    }

    private static OffsetDateTime parseIssuedBefore(String value) {
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException offsetFailure) {
            try {
                return Instant.parse(value).atOffset(ZoneOffset.UTC);
            } catch (DateTimeParseException instantFailure) {
                throw new BadRequestException("issuedBefore must be an ISO-8601 instant");
            }
        }
    }

    private static String truncate(String value) {
        if (value == null) return null;
        String clean = value.replaceAll("[\\r\\n\\t]+", " ");
        return clean.length() > MAX_DETAIL_LENGTH ? clean.substring(0, MAX_DETAIL_LENGTH) : clean;
    }
}
