package com.dbsealedsets.secrets;

import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.annotations.security.SecurityScheme;
import org.eclipse.microprofile.openapi.annotations.enums.SecuritySchemeType;

@Path("/")
@Produces(MediaType.APPLICATION_JSON) @Consumes(MediaType.APPLICATION_JSON)
@SecurityScheme(securitySchemeName = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
@SecurityRequirement(name = "bearerAuth")
public class AuditResource {
    private static final String PURGE_CONFIRMATION = "PURGE_AUDIT";

    @Inject AuditLogRepository repo;
    @Inject AuditService audit;
    @Inject AuditRetentionService retention;
    @Context SecurityContext securityContext;

    /** Public projection of an audit row: no entity/JPA internals are serialized. */
    public record AuditEntry(UUID id, OffsetDateTime occurredAt, UUID actorOwnerId, UUID targetOwnerId,
                             UUID setId, String action, String keyName, boolean success, String detail) {
        static AuditEntry from(AuditLog log) {
            return new AuditEntry(log.id, log.occurredAt, log.actorOwnerId, log.targetOwnerId,
                log.setId, log.action, log.keyName, log.success, log.detail);
        }
    }

    public record AuditPage(List<AuditEntry> items, int page, int size, long total, int totalPages,
                            boolean hasNext, boolean hasPrevious) {}

    public record PurgeResult(long deleted) {}

    /**
     * Explicit retention purge: deletes every audit row strictly older than {@code before} and
     * records one AUDIT_PURGED event in the SAME transaction. There is no in-process scheduler;
     * an external job can call this endpoint with {@code AuditService.retentionCutoff()}.
     */
    @DELETE @Path("/api/admin/audit")
    @Transactional
    public PurgeResult purgeAudit(@QueryParam("before") String before,
                                  @QueryParam("confirm") String confirm) {
        if (!PURGE_CONFIRMATION.equals(confirm)) {
            throw new BadRequestException("confirm must be " + PURGE_CONFIRMATION);
        }
        if (before == null || before.isBlank()) {
            throw new BadRequestException("before is required");
        }
        Instant cutoff;
        try {
            cutoff = Instant.parse(before);
        } catch (DateTimeParseException e) {
            throw new BadRequestException("before must be an ISO-8601 instant");
        }
        long deleted = retention.purgeBefore(cutoff, "manual");
        return new PurgeResult(deleted);
    }

    private UUID currentActor() {
        if (securityContext == null || securityContext.getUserPrincipal() == null) {
            return AuditActorContext.ZERO;
        }
        try {
            return UUID.fromString(securityContext.getUserPrincipal().getName());
        } catch (RuntimeException e) {
            return AuditActorContext.ZERO;
        }
    }

    @GET @Path("/api/admin/audit")
    public AuditPage adminAudit(@QueryParam("owner") UUID owner,
                                @QueryParam("action") String action,
                                @QueryParam("page") @DefaultValue("0") int page,
                                @QueryParam("size") @DefaultValue("20") int size) {
        if (page < 0) throw new BadRequestException("page must be >= 0");
        if (size < 1 || size > 100) throw new BadRequestException("size must be between 1 and 100");
        List<AuditEntry> items = repo.findAdmin(owner, action, page, size).stream().map(AuditEntry::from).toList();
        long total = repo.countAdmin(owner, action);
        int totalPages = size == 0 ? 0 : (int) Math.ceil((double) total / size);
        boolean hasNext = page + 1 < totalPages;
        boolean hasPrevious = page > 0;
        return new AuditPage(items, page, size, total, totalPages, hasNext, hasPrevious);
    }

    @GET @Path("/api/owners/{ownerId}/audit")
    public AuditPage ownerAudit(@PathParam("ownerId") String ownerStr,
                                @QueryParam("page") @DefaultValue("0") int page,
                                @QueryParam("size") @DefaultValue("20") int size) {
        if (page < 0) throw new BadRequestException("page must be >= 0");
        if (size < 1 || size > 100) throw new BadRequestException("size must be between 1 and 100");
        UUID owner = UUID.fromString(ownerStr);
        boolean isAdmin = securityContext != null && securityContext.isUserInRole("admin");
        List<AuditEntry> items = repo.findByOwnerAudit(owner, isAdmin, page, size).stream().map(AuditEntry::from).toList();
        long total = repo.countByOwnerAudit(owner, isAdmin);
        int totalPages = size == 0 ? 0 : (int) Math.ceil((double) total / size);
        boolean hasNext = page + 1 < totalPages;
        boolean hasPrevious = page > 0;
        return new AuditPage(items, page, size, total, totalPages, hasNext, hasPrevious);
    }
}
