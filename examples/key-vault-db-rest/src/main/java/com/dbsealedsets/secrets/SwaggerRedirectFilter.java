package com.dbsealedsets.secrets;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;
import java.io.IOException;
@Provider
public class SwaggerRedirectFilter implements ContainerRequestFilter {
    @Override
    public void filter(ContainerRequestContext requestContext) throws IOException {
        String path = requestContext.getUriInfo().getPath();
        if (path.equals("q/swagger-ui") || path.equals("/q/swagger-ui")) {
            requestContext.abortWith(Response.temporaryRedirect(
                requestContext.getUriInfo().getBaseUriBuilder().path("q/swagger-ui/").build()).build());
        }
    }
}
