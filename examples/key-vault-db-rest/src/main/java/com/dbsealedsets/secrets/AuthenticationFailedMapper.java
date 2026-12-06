package com.dbsealedsets.secrets;

import io.quarkus.security.AuthenticationFailedException;
import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import jakarta.inject.Inject;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Proactive JWT validation can reject a token before AuthFilter ever runs (bad signature,
 * expired token, wrong issuer/audience). Keep the exact same 401 ApiError contract here:
 * generic message, request id shared with the response header, Bearer challenge and audit.
 */
@Provider
public class AuthenticationFailedMapper implements ExceptionMapper<AuthenticationFailedException> {
    private static final Logger LOG = Logger.getLogger(AuthenticationFailedMapper.class.getName());
    private static final String GENERIC_MESSAGE = "Authentication required";

    @Inject
    AuditService audit;

    @Context
    ContainerRequestContext requestContext;

    @Override
    public Response toResponse(AuthenticationFailedException exception) {
        String requestId = RequestIdFilter.current(requestContext);
        safeAudit();
        // The exception message/cause may contain JWT internals or token material: never log it.
        LOG.warning("Authentication failed for request " + requestId);
        ApiError body = new ApiError("unauthorized", GENERIC_MESSAGE, requestId);
        return Response.status(Response.Status.UNAUTHORIZED)
                .type(MediaType.APPLICATION_JSON_TYPE)
                .entity(body)
                .header("WWW-Authenticate", "Bearer")
                .build();
    }

    /**
     * Proactive authentication runs on the Vert.x event loop, where JDBC and blocking waits
     * are forbidden. Offload the audit write to a worker thread; failures are logged locally
     * and never change the 401 response.
     */
    private void safeAudit() {
        try {
            Uni.createFrom().voidItem()
                    .invoke(() -> audit.record("AUTH_FAILED", (UUID) null, false,
                            "invalid or expired bearer token"))
                    .runSubscriptionOn(Infrastructure.getDefaultWorkerPool())
                    .subscribe().with(
                            ignored -> { },
                            failure -> LOG.warning("audit failed: " + failure.getClass().getSimpleName()));
        } catch (Exception ignored) {
        }
    }
}
