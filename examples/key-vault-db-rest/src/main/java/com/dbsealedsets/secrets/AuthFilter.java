package com.dbsealedsets.secrets;

import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.ext.Provider;
import java.security.Principal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Provider
@Priority(Priorities.AUTHORIZATION)
public class AuthFilter implements ContainerRequestFilter, ContainerResponseFilter {
    private static final Pattern OWNER_PATH = Pattern.compile("^/api/owners/([^/]+)(/.*)?$");

    @Inject
    AuditService audit;

    @Inject
    AuditActorContext auditActor;

    @Inject
    OwnerRepository owners;

    @Inject
    RevokedTokenRepository revokedTokens;

    @Inject
    TokenRevocationStateRepository revocationStates;

    @Inject
    PqJwtService pqJwtService;

    @Inject
    PqIdentityContext identityContext;

    @Override
    public void filter(ContainerRequestContext ctx) {
        String path = ctx.getUriInfo().getPath();
        if (!path.startsWith("api/") && !path.startsWith("/api/")) return;
        String p = path.startsWith("/") ? path : "/" + path;
        if (!p.startsWith("/api/")) return;
        if (isRefreshEndpoint(p)) return;

        // Extract bearer token.
        String token = extractBearer(ctx);
        if (token == null) {
            safeAudit(() -> audit.record("AUTH_FAILED", (UUID) null, false, "missing or invalid bearer token"));
            abort(ctx, 401, "unauthorized", "Authentication required");
            return;
        }

        PqIdentity identity;
        try {
            identity = pqJwtService.verify(token);
        } catch (Exception e) {
            UUID sub = null;
            safeAudit(() -> audit.record("AUTH_FAILED", (UUID) null, false, "invalid or expired bearer token"));
            abort(ctx, 401, "unauthorized", "Authentication required");
            return;
        }

        UUID subUuid = identity.subject();

        if (auditActor != null) {
            auditActor.setActorOwnerId(subUuid);
        }

        // Per-token denylist (jti).
        if (identity.jti() != null && isJtiRevoked(identity.jti())) {
            safeAudit(() -> audit.record("AUTH_FAILED", subUuid, false, "token_revoked"));
            abort(ctx, 401, "unauthorized", "Authentication required");
            return;
        }

        boolean admin = identity.groups() != null && identity.groups().contains("admin");

        // Global admin cutover.
        if (admin && !isAdminTokenStillValid(identity)) {
            safeAudit(() -> audit.record("AUTH_FAILED", subUuid, false, "token_revoked"));
            abort(ctx, 401, "unauthorized", "Authentication required");
            return;
        }

        // Owner token version check.
        if (!admin && identity.tv() != null && !matchesOwnerTokenVersion(subUuid, identity.tv())) {
            safeAudit(() -> audit.record("AUTH_FAILED", subUuid, false, "token_revoked"));
            abort(ctx, 401, "unauthorized", "Authentication required");
            return;
        }

        // admin-only paths
        if (p.startsWith("/api/admin/")) {
            if (!admin) {
                safeAudit(() -> audit.record("FORBIDDEN", subUuid, false, "admin role required"));
                abort(ctx, 403, "forbidden", "Access denied");
                return;
            }
        }
        // owner path authorization
        Matcher m = OWNER_PATH.matcher(p);
        if (m.matches()) {
            UUID ownerUuid;
            try {
                ownerUuid = UUID.fromString(m.group(1));
            } catch (IllegalArgumentException e) {
                safeAudit(() -> audit.record("FORBIDDEN", subUuid, false, "invalid owner id"));
                abort(ctx, 403, "forbidden", "Access denied");
                return;
            }
            if (!admin && !subUuid.equals(ownerUuid)) {
                safeAudit(() -> audit.record("FORBIDDEN", subUuid, ownerUuid, null, null, false, "owner mismatch"));
                abort(ctx, 403, "forbidden", "Access denied");
                return;
            }
        }

        // Set request identity.
        if (identityContext != null) {
            identityContext.set(identity);
        }
        final boolean isAdmin = admin;
        final UUID subject = subUuid;
        ctx.setSecurityContext(new SecurityContext() {
            public Principal getUserPrincipal() {
                return () -> subject.toString();
            }
            public boolean isUserInRole(String role) {
                return "admin".equals(role) && isAdmin;
            }
            public boolean isSecure() {
                return false;
            }
            public String getAuthenticationScheme() {
                return "Bearer";
            }
        });
    }

    private static String extractBearer(ContainerRequestContext ctx) {
        String authHeader = ctx.getHeaderString(HttpHeaders.AUTHORIZATION);
        if (authHeader == null) return null;
        String trimmed = authHeader.trim();
        if (!trimmed.toLowerCase().startsWith("bearer ")) return null;
        String t = trimmed.substring(7).trim();
        return t.isEmpty() ? null : t;
    }

    private static boolean isRefreshEndpoint(String path) {
        String normalized = path.length() > 1 && path.endsWith("/")
                ? path.substring(0, path.length() - 1) : path;
        return "/api/auth/refresh".equals(normalized);
    }

    private boolean isJtiRevoked(String jti) {
        try {
            return revokedTokens.isActive(jti, OffsetDateTime.now());
        } catch (Exception e) {
            return true;
        }
    }

    private boolean isAdminTokenStillValid(PqIdentity identity) {
        OffsetDateTime cutoff;
        try {
            cutoff = revocationStates.cutoff().orElse(null);
        } catch (Exception e) {
            return false;
        }
        if (cutoff == null) return true;
        if (identity == null || identity.issuedAt() == null) return false;
        return !identity.issuedAt().isBefore(cutoff.toInstant());
    }

    private boolean matchesOwnerTokenVersion(UUID ownerId, int tokenVersion) {
        try {
            return owners.find("id", ownerId).firstResultOptional()
                    .map(owner -> owner.tokenVersion == tokenVersion)
                    .orElse(false);
        } catch (Exception e) {
            return false;
        }
    }

    private static void safeAudit(Runnable action) {
        try {
            action.run();
        } catch (Exception ignored) {
        }
    }

    private static void abort(ContainerRequestContext ctx, int status, String error, String message) {
        Response.ResponseBuilder response = Response.status(status)
                .type(MediaType.APPLICATION_JSON_TYPE)
                .entity(new ApiError(error, message, RequestIdFilter.current(ctx)));
        if (status == 401) {
            response.header("WWW-Authenticate", "Bearer");
        }
        ctx.abortWith(response.build());
    }

    @Override
    public void filter(ContainerRequestContext requestContext, ContainerResponseContext responseContext) {
        try {
            if (auditActor != null) auditActor.clear();
            if (identityContext != null) identityContext.clear();
        } catch (Exception ignored) {
        }
    }
}
