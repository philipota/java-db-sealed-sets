package com.dbsealedsets.secrets;

import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.enums.SecuritySchemeType;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.annotations.security.SecurityScheme;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

/** Admin-only owner provisioning. The owner UUID is also the JWT subject. */
@Path("/api/admin/owners")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Tag(name = "Admin Owners", description = "Admin-only owner creation, listing and token issuance.")
@SecurityScheme(securitySchemeName = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
@SecurityRequirement(name = "bearerAuth")
public class OwnerResource {
    @Inject OwnerService service;

    @POST
    @Operation(summary = "CREATE - Provision an owner and issue its first JWT",
            description = "Creates an owner with a UUIDv7 id and returns a short-lived bearer token (groups: user). The token is only returned in this response; it is never logged.")
    @APIResponses({
            @APIResponse(responseCode = "201", description = "Owner created, with its bearer token"),
            @APIResponse(responseCode = "401", description = "Authentication required"),
            @APIResponse(responseCode = "403", description = "Admin role required")
    })
    public Response create() {
        OwnerService.OwnerCreated created = service.createOwner();
        return Response.status(Response.Status.CREATED).entity(created).build();
    }

    @GET
    @Operation(summary = "LIST - Page through owners with their secret set counts",
            description = "Owners sorted by creation date (newest first). setCount is computed in one grouped query.")
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Page of owners"),
            @APIResponse(responseCode = "400", description = "Invalid page or size"),
            @APIResponse(responseCode = "403", description = "Admin role required")
    })
    public OwnerService.PagedOwners list(
            @Parameter(description = "Zero-based page index.", example = "0") @QueryParam("page") @DefaultValue("0") int page,
            @Parameter(description = "Page size, 1..100.", example = "20") @QueryParam("size") @DefaultValue("20") int size) {
        if (page < 0) throw new BadRequestException("page must be >= 0");
        if (size < 1 || size > 100) throw new BadRequestException("size must be between 1 and 100");
        return service.listOwners(page, size);
    }

    /** Optional endpoint: re-issue a token for an existing owner, without creating one. */
    @POST
    @Path("/{ownerId}/token")
    @Operation(summary = "CREATE - Issue a fresh JWT for an existing owner",
            description = "Returns 404 when the owner does not exist.")
    @APIResponses({
            @APIResponse(responseCode = "201", description = "Token issued"),
            @APIResponse(responseCode = "404", description = "Owner not found")
    })
    public Response issueToken(
            @Parameter(description = "Existing owner id (UUID).", required = true) @PathParam("ownerId") UUID ownerId) {
        return Response.status(Response.Status.CREATED).entity(service.issueOwnerToken(ownerId)).build();
    }

    /** Rotate the owner token: increments tokenVersion, revoking every previously issued token. */
    @POST
    @Path("/{ownerId}/token/rotate")
    @Operation(summary = "ROTATE - Revoke previous JWTs and issue a new one for an owner",
            description = "Increments the owner's token version, then returns a new bearer token. "
                    + "Tokens carrying the previous tv claim are rejected with 401. Returns 404 when the owner does not exist.")
    @APIResponses({
            @APIResponse(responseCode = "201", description = "Token rotated and issued"),
            @APIResponse(responseCode = "404", description = "Owner not found"),
            @APIResponse(responseCode = "401", description = "Authentication required"),
            @APIResponse(responseCode = "403", description = "Admin role required")
    })
    public Response rotateToken(
            @Parameter(description = "Existing owner id (UUID).", required = true) @PathParam("ownerId") UUID ownerId) {
        return Response.status(Response.Status.CREATED).entity(service.rotateOwnerToken(ownerId)).build();
    }
}
