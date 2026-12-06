package com.dbsealedsets.secrets;

import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;

/** Consistent JSON 404 body; the raw exception message is never exposed. */
@Provider
public class NotFoundExceptionMapper implements ExceptionMapper<NotFoundException> {
    @Context
    ContainerRequestContext requestContext;

    @Override
    public Response toResponse(NotFoundException exception) {
        ApiError body = new ApiError("not_found", "Resource not found",
                RequestIdFilter.current(requestContext));
        return Response.status(Response.Status.NOT_FOUND)
                .type(MediaType.APPLICATION_JSON_TYPE)
                .entity(body)
                .build();
    }
}
