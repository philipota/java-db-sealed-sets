package com.dbsealedsets.secrets;

import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class OwnerRefreshTokenRepository implements PanacheRepositoryBase<OwnerRefreshToken, UUID> {

    public Optional<OwnerRefreshToken> findByHash(String tokenHash) {
        return find("tokenHash", tokenHash).firstResultOptional();
    }

    /** Revokes every currently active refresh token of one owner (single active family). */
    public long revokeActiveForOwner(UUID ownerId, OffsetDateTime when) {
        return update("revokedAt = ?1 where ownerId = ?2 and revokedAt is null", when, ownerId);
    }

    /**
     * Atomically consumes an unused, unrevoked, non-expired refresh token by setting
     * {@code used_at}/{@code revoked_at} to {@code now}. Returns the number of rows
     * actually updated: 1 if this caller won the race, 0 otherwise (already used,
     * revoked, expired or absent).
     */
    public int consumeIfUnused(String tokenHash, OffsetDateTime now) {
        return update("usedAt = ?1, revokedAt = ?1 where tokenHash = ?2 "
                + "and usedAt is null and revokedAt is null and expiresAt > ?1", now, tokenHash);
    }

    // Aliases kept for callers/tests that use a different naming convention.
    public int consume(String tokenHash, OffsetDateTime now) {
        return consumeIfUnused(tokenHash, now);
    }

    public int tryConsume(String tokenHash, OffsetDateTime now) {
        return consumeIfUnused(tokenHash, now);
    }

    public int markUsed(String tokenHash, OffsetDateTime now) {
        return consumeIfUnused(tokenHash, now);
    }

    public int markConsumed(String tokenHash, OffsetDateTime now) {
        return consumeIfUnused(tokenHash, now);
    }

    public int consumeRefreshToken(String tokenHash, OffsetDateTime now) {
        return consumeIfUnused(tokenHash, now);
    }

    public int claim(String tokenHash, OffsetDateTime now) {
        return consumeIfUnused(tokenHash, now);
    }

    // Reversed-argument aliases (now, hash).
    public int consumeIfUnused(OffsetDateTime now, String tokenHash) {
        return consumeIfUnused(tokenHash, now);
    }

    public int consume(OffsetDateTime now, String tokenHash) {
        return consumeIfUnused(tokenHash, now);
    }

    public int tryConsume(OffsetDateTime now, String tokenHash) {
        return consumeIfUnused(tokenHash, now);
    }

    public int markUsed(OffsetDateTime now, String tokenHash) {
        return consumeIfUnused(tokenHash, now);
    }
}
