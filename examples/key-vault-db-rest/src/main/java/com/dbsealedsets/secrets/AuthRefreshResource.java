package com.dbsealedsets.secrets;

import jakarta.annotation.security.PermitAll;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

import java.util.UUID;

/** Public refresh-token exchange. It is the only /api route exempt from AuthFilter. */
@Path("/api/auth")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Tag(name = "Auth", description = "Refresh token exchange.")
public class AuthRefreshResource {
    @Inject RefreshTokenService refreshTokens;
    @Inject AuditService audit;

    public record RefreshRequest(String refreshToken) {}

    public record RefreshResponse(String token, String refreshToken, String tokenType, long expiresIn) {}

    @POST
    @Path("/refresh")
    @PermitAll
    @Operation(summary = "REFRESH - Exchange a refresh token for a new access token",
            description = "Public endpoint. Rotates the supplied refresh token on every use; "
                    + "reusing an already rotated token revokes the whole owner family.")
    @APIResponses({
            @APIResponse(responseCode = "200", description = "New access and refresh tokens"),
            @APIResponse(responseCode = "401", description = "Invalid, expired or reused refresh token")
    })
    public Response refresh(RefreshRequest request) {
        String raw = (request == null) ? null : request.refreshToken();
        if (raw == null || raw.isBlank()) {
            throw unauthorized();
        }
        try {
            RefreshTokenService.RefreshResult result = refreshTokens.refresh(raw);
            return Response.ok(new RefreshResponse(result.token(), result.refreshToken(),
                    result.tokenType(), result.expiresIn())).build();
        } catch (RefreshTokenService.InvalidRefreshTokenException e) {
            throw unauthorized();
        }
    }

    /**
     * Auth failures must still return a clean 401 even if the audit store is temporarily
     * unavailable (the request is already denied, so there is nothing to fail open to).
     */
    private NotAuthorizedException unauthorized() {
        try {
            audit.record("AUTH_FAILED", (UUID) null, false, "invalid_refresh_token");
        } catch (Exception ignored) {
        }
        return new NotAuthorizedException("Authentication required");
    }
}
