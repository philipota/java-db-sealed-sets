package com.dbsealedsets.secrets;

import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.openapi.annotations.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.annotations.security.SecurityScheme;
import org.eclipse.microprofile.openapi.annotations.enums.SecuritySchemeType;
import java.util.List;
import java.util.UUID;

@Path("/")
@Produces(MediaType.APPLICATION_JSON) @Consumes(MediaType.APPLICATION_JSON)
@SecurityScheme(securitySchemeName = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
@SecurityRequirement(name = "bearerAuth")
public class RotationResource {
    @Inject KeyRotationService rotation;
    @GET @Path("/api/owners/{owner}/secret-sets/rotation/status")
    public KeyRotationService.RotationStatus ownerStatus(@PathParam("owner") UUID owner) {
        return rotation.rotationStatus(owner);
    }

    @POST @Path("/api/owners/{owner}/secret-sets/rotation")
    @Consumes(MediaType.WILDCARD)
    public KeyRotationService.RotationResult ownerRotate(@PathParam("owner") UUID owner) {
        return rotation.rotateOwnerSets(owner);
    }

    @GET @Path("/api/admin/rotation")
    public KeyRotationService.RotationStatus adminStatus() {
        return rotation.aggregateStatus();
    }

    @POST @Path("/api/admin/rotation")
    @Consumes(MediaType.WILDCARD)
    public java.util.Map<String, Object> adminRotate() {
        return rotation.rotateAllSets();
    }
}
