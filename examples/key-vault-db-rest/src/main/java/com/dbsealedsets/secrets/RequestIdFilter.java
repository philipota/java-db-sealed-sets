package com.dbsealedsets.secrets;

import jakarta.annotation.Priority;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.ext.Provider;
import java.util.UUID;
import org.jboss.logging.MDC;

/** Runs before authentication (2000) so that every error body/header uses the same id. */
@Provider
@Priority(1)
public class RequestIdFilter implements ContainerRequestFilter, ContainerResponseFilter {
    public static final String REQUEST_ID_PROPERTY = "requestId";
    public static final String HEADER_NAME = "X-Request-Id";
    public static final String MDC_KEY = "requestId";
    private static final int MAX_LENGTH = 64;

    @Override
    public void filter(ContainerRequestContext requestContext) {
        String requestId = validate(requestContext.getHeaderString(HEADER_NAME));
        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
        }
        requestContext.setProperty(REQUEST_ID_PROPERTY, requestId);
        putMdc(requestId);
    }

    @Override
    public void filter(ContainerRequestContext requestContext, ContainerResponseContext responseContext) {
        try {
            String requestId = current(requestContext);
            responseContext.getHeaders().putSingle(HEADER_NAME, requestId);
        } finally {
            clearMdc();
        }
    }

    /**
     * Returns the request id established by this filter (or establishes one if the
     * filter did not run) and publishes it on the context so that no other UUID can
     * be generated later in the same request.
     */
    public static String current(ContainerRequestContext requestContext) {
        String requestId = fromProperty(requestContext);
        if (requestId == null) {
            Object mdcValue = MDC.get(MDC_KEY);
            if (mdcValue == null) mdcValue = org.slf4j.MDC.get(MDC_KEY);
            requestId = validate(mdcValue == null ? null : mdcValue.toString());
        }
        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
            putMdc(requestId);
        }
        if (requestContext != null) {
            requestContext.setProperty(REQUEST_ID_PROPERTY, requestId);
        }
        return requestId;
    }

    private static String fromProperty(ContainerRequestContext requestContext) {
        if (requestContext == null) return null;
        Object value = requestContext.getProperty(REQUEST_ID_PROPERTY);
        return value == null ? null : validate(value.toString());
    }

    /** Accept a caller supplied id only when it is short and free of whitespace/control chars. */
    private static String validate(String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        if (value.isEmpty() || value.length() > MAX_LENGTH) return null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x20 || c >= 0x7f) return null;
        }
        return value;
    }

    private static void putMdc(String requestId) {
        MDC.put(MDC_KEY, requestId);
        org.slf4j.MDC.put(MDC_KEY, requestId);
    }

    private static void clearMdc() {
        MDC.remove(MDC_KEY);
        org.slf4j.MDC.remove(MDC_KEY);
    }
}
