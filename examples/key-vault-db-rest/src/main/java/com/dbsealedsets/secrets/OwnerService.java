package com.dbsealedsets.secrets;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Admin-facing owner provisioning and listing. */
@ApplicationScoped
public class OwnerService {
    @Inject OwnerRepository owners;
    @Inject com.dbsealedsets.keyvaultdb.KeyVaultDb keyVaultDb;
    @Inject OwnerTokenService tokens;
    @Inject RefreshTokenService refreshTokens;
    @Inject AuditService audit;

    public record OwnerCreated(UUID ownerId, String token, String refreshToken, String tokenType, long expiresIn,
                               OffsetDateTime createdAt) {}

    public record OwnerSummary(UUID ownerId, OffsetDateTime createdAt, long setCount) {}

    public record PagedOwners(List<OwnerSummary> items, int page, int size, long total,
                              int totalPages, boolean hasNext, boolean hasPrevious) {}

    /** Token-only projection used by the optional re-issue endpoint. */
    public record OwnerTokenResponse(UUID ownerId, String token, String refreshToken, String tokenType, long expiresIn) {}

    /**
     * Persist the owner, sign a fresh JWT for it and audit the operation in the
     * same transaction. If signing or auditing fails, the owner row is rolled back.
     */
    @Transactional
    public OwnerCreated createOwner() {
        Owner owner = new Owner();
        owners.persist(owner);
        owner.lastTokenIssuedAt = OffsetDateTime.now();
        String token = tokens.issue(owner.id, owner.tokenVersion);
        String refreshToken = refreshTokens.issue(owner.id, owner.tokenVersion);
        audit.record("OWNER_CREATED", null, owner.id, null, null, true, null);
        return new OwnerCreated(owner.id, token, refreshToken, "Bearer", tokens.ttlSeconds(), owner.createdAt);
    }

    @Transactional
    public PagedOwners listOwners(int page, int size) {
        if (page < 0) throw new BadRequestException("page must be >= 0");
        if (size < 1 || size > 100) throw new BadRequestException("size must be between 1 and 100");
        List<OwnerSummary> items = owners.findAllPaged(page, size).list().stream()
                .map(o -> new OwnerSummary(o.id, o.createdAt, keyVaultDb.countSets(o.id)))
                .toList();
        long total = owners.count();
        int totalPages = (int) Math.ceil((double) total / size);
        boolean hasNext = page + 1 < totalPages;
        boolean hasPrevious = page > 0;
        return new PagedOwners(items, page, size, total, totalPages, hasNext, hasPrevious);
    }

    /** Re-issue a token for an existing owner without changing its token version. */
    @Transactional
    public OwnerTokenResponse issueOwnerToken(UUID ownerId) {
        Owner owner = requireOwner(ownerId);
        // A re-issue keeps existing access tokens valid (same tv) but replaces the
        // refresh family: only one active refresh token per owner at a time.
        refreshTokens.revokeAllForOwner(ownerId);
        owner.lastTokenIssuedAt = OffsetDateTime.now();
        String token = tokens.issue(owner.id, owner.tokenVersion);
        String refreshToken = refreshTokens.issue(owner.id, owner.tokenVersion);
        // Fail-closed: the audit row is written in this transaction, before it commits.
        audit.record("OWNER_TOKEN_ISSUED", ownerId, ownerId, null, null, true, null);
        return new OwnerTokenResponse(ownerId, token, refreshToken, "Bearer", tokens.ttlSeconds());
    }

    /**
     * Rotate the owner token: bump tokenVersion so every token issued before this call is
     * rejected by AuthFilter, then return a freshly signed token. Atomic with the audit row.
     */
    @Transactional
    public OwnerTokenResponse rotateOwnerToken(UUID ownerId) {
        Owner owner = requireOwner(ownerId);
        owner.tokenVersion++;
        owner.lastTokenIssuedAt = OffsetDateTime.now();
        // Rotation invalidates the whole refresh family before issuing the new one.
        refreshTokens.revokeAllForOwner(ownerId);
        String token = tokens.issue(owner.id, owner.tokenVersion);
        String refreshToken = refreshTokens.issue(owner.id, owner.tokenVersion);
        audit.record("OWNER_TOKEN_ROTATED", ownerId, ownerId, null, null, true, null);
        return new OwnerTokenResponse(ownerId, token, refreshToken, "Bearer", tokens.ttlSeconds());
    }

    private Owner requireOwner(UUID ownerId) {
        // PanacheRepository<Owner> is keyed by Long in this Quarkus version, so use a query.
        return owners.find("id", ownerId).firstResultOptional()
                .orElseThrow(() -> new NotFoundException("owner not found: " + ownerId));
    }
}
