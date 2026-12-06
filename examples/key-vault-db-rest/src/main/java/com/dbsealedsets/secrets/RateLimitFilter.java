package com.dbsealedsets.secrets;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.ext.Provider;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Instant;
import java.util.UUID;

@Provider
@Priority(Priorities.AUTHORIZATION + 1)
public class RateLimitFilter implements ContainerRequestFilter {

    @Inject RateLimitService rateLimitService;
    @Inject AuditService audit;
    @Inject MeterRegistry registry;

    @ConfigProperty(name = "secrets.rate-limit.enabled", defaultValue = "true")
    boolean enabled;

    @ConfigProperty(name = "secrets.rate-limit.max-requests-per-minute", defaultValue = "120")
    int maxRequestsPerMinute;

    @ConfigProperty(name = "secrets.rate-limit.trust-proxy", defaultValue = "false")
    boolean trustProxy;

    @jakarta.ws.rs.core.Context
    io.vertx.ext.web.RoutingContext routingContext;

    private static final long WINDOW_SECONDS = 60L;

    @Override
    public void filter(ContainerRequestContext ctx) {
        String path = normalize(ctx.getUriInfo().getPath());
        if (!path.startsWith("/api/")) return;
        if (!enabled) return;

        String key = resolveKey(ctx);
        boolean allowed = rateLimitService.allow(key, maxRequestsPerMinute, WINDOW_SECONDS);
        if (allowed) return;

        // Audit (path only, never tokens) and metric.
        UUID subject = subjectUuid(ctx);
        safeAudit(() -> audit.record("RATE_LIMITED", subject, subject == null ? null : subject, null, null, false,
                path));
        Counter.builder("sealed_sets_rate_limited_total")
                .description("Requests rejected by the rate limiter")
                .register(registry)
                .increment();

        long now = System.currentTimeMillis() / 1000L;
        long windowStart = (now / WINDOW_SECONDS) * WINDOW_SECONDS;
        long retryAfter = (windowStart + WINDOW_SECONDS) - now;
        if (retryAfter <= 0) retryAfter = 1;
        if (retryAfter > WINDOW_SECONDS) retryAfter = WINDOW_SECONDS;

        String requestId = RequestIdFilter.current(ctx);
        Response response = Response.status(429)
                .type(MediaType.APPLICATION_JSON_TYPE)
                .header("Retry-After", retryAfter)
                .entity(new ApiError("rate_limited", "Too many requests", requestId))
                .build();
        ctx.abortWith(response);
    }

    private String resolveKey(ContainerRequestContext ctx) {
        String sub = subjectString(ctx);
        if (sub != null && !sub.isBlank()) {
            return "u:" + sub;
        }
        return "ip:" + resolveIp(ctx);
    }

    private String subjectString(ContainerRequestContext ctx) {
        SecurityContext sc = ctx.getSecurityContext();
        if (sc == null) return null;
        Object principal = sc.getUserPrincipal();
        if (principal instanceof java.security.Principal p) return p.getName();
        return null;
    }

    private UUID subjectUuid(ContainerRequestContext ctx) {
        String sub = subjectString(ctx);
        if (sub == null) return null;
        try {
            return UUID.fromString(sub);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String resolveIp(ContainerRequestContext ctx) {
        if (trustProxy) {
            String xff = ctx.getHeaderString("X-Forwarded-For");
            if (xff != null && !xff.isBlank()) {
                String first = xff.split(",")[0].trim();
                if (!first.isBlank()) return first;
            }
        }
        if (routingContext != null && routingContext.request() != null) {
            try {
                io.vertx.core.net.SocketAddress addr = routingContext.request().remoteAddress();
                if (addr != null && addr.host() != null && !addr.host().isBlank()) {
                    return addr.host();
                }
            } catch (RuntimeException ignored) {
            }
        }
        return "unknown";
    }

    private static String normalize(String path) {
        if (path == null) return "";
        return path.startsWith("/") ? path : "/" + path;
    }

    private static void safeAudit(Runnable action) {
        try {
            action.run();
        } catch (Exception ignored) {
        }
    }
}
