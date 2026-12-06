package com.dbsealedsets.secrets;

import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.ext.Provider;

@Provider
@Priority(Priorities.HEADER_DECORATOR)
public class SecurityHeadersFilter implements ContainerResponseFilter {
    @Override
    public void filter(ContainerRequestContext requestContext, ContainerResponseContext responseContext) {
        responseContext.getHeaders().putSingle("X-Content-Type-Options", "nosniff");
        responseContext.getHeaders().putSingle("X-Frame-Options", "DENY");
        responseContext.getHeaders().putSingle("Cache-Control", "no-store, private");
        responseContext.getHeaders().putSingle("Pragma", "no-cache");
        responseContext.getHeaders().putSingle("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
        responseContext.getHeaders().putSingle("Referrer-Policy", "no-referrer");
        String path = requestContext.getUriInfo().getPath();
        String normalized = path.startsWith("/") ? path : "/" + path;
        boolean documentationUi = normalized.startsWith("/q/swagger-ui") || normalized.startsWith("/q/openapi");
        String csp = documentationUi
                ? "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; "
                  + "img-src 'self' data:; font-src 'self'; connect-src 'self'; object-src 'none'; "
                  + "frame-ancestors 'none'; base-uri 'self'"
                : "default-src 'none'; script-src 'none'; style-src 'none'; img-src 'none'; "
                  + "connect-src 'none'; object-src 'none'; frame-ancestors 'none'; "
                  + "base-uri 'none'; form-action 'none'";
        responseContext.getHeaders().putSingle("Content-Security-Policy", csp);
    }
}
