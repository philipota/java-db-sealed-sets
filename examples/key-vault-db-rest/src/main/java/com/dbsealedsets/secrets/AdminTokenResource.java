package com.dbsealedsets.secrets;

import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.enums.SecuritySchemeType;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.annotations.security.SecurityScheme;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

/** Admin-only JWT revocation: one jti at a time, or every admin token before a cutoff. */
@Path("/api/admin/tokens")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Tag(name = "Admin Tokens", description = "Admin-only JWT revocation.")
@SecurityScheme(securitySchemeName = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
@SecurityRequirement(name = "bearerAuth")
public class AdminTokenResource {
    @Inject AdminTokenRevocationService service;

    public record RevokeRequest(String jti, String reason) {}

    public record RevokeAllRequest(String confirm, String issuedBefore) {}

    @POST
    @Path("/revoke")
    @Operation(summary = "REVOKE - Deny one JWT id (jti)",
            description = "Works for owner and admin tokens. The denylist entry expires after "
                    + "secrets.auth.revocation-ttl-seconds.")
    @APIResponses({
            @APIResponse(responseCode = "200", description = "jti revoked"),
            @APIResponse(responseCode = "400", description = "Missing or invalid jti"),
            @APIResponse(responseCode = "403", description = "Admin role required")
    })
    public AdminTokenRevocationService.RevokeResult revoke(RevokeRequest request) {
        if (request == null) throw new BadRequestException("jti is required");
        return service.revoke(request.jti(), request.reason());
    }

    @POST
    @Path("/revoke-all")
    @Operation(summary = "REVOKE ALL - Reject admin tokens issued before a cutoff",
            description = "Owner tokens are unaffected (they are versioned by their tv claim). "
                    + "confirm must be REVOKE_ALL_ADMIN_TOKENS; issuedBefore defaults to now.")
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Cutoff stored"),
            @APIResponse(responseCode = "400", description = "Invalid confirm or issuedBefore"),
            @APIResponse(responseCode = "403", description = "Admin role required")
    })
    public AdminTokenRevocationService.RevokeAllResult revokeAll(RevokeAllRequest request) {
        if (request == null) throw new BadRequestException("confirm is required");
        return service.revokeAll(request.confirm(), request.issuedBefore());
    }
}
