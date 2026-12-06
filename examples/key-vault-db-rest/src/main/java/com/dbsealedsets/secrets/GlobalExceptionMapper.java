package com.dbsealedsets.secrets;

import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import io.quarkus.security.AuthenticationFailedException;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.ValidationException;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import java.util.NoSuchElementException;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Single place where exceptions become JSON errors; internal details never reach the client. */
@Provider
public class GlobalExceptionMapper implements ExceptionMapper<Throwable> {
    private static final Logger LOG = Logger.getLogger(GlobalExceptionMapper.class.getName());

    @Context
    ContainerRequestContext requestContext;

    @Override
    public Response toResponse(Throwable exception) {
        String requestId = RequestIdFilter.current(requestContext);
        int status;
        String error;
        KeyVaultDbException vaultFailure = keyVaultFailure(exception);
        if (vaultFailure != null) {
            ErrorMapping mapping = switch (vaultFailure.code()) {
                case NOT_FOUND_OR_DENIED -> new ErrorMapping(404, "not_found");
                case VALIDATION -> new ErrorMapping(400, "validation");
                case CONFLICT -> new ErrorMapping(409, "conflict");
                case KEY_VERSION_UNSUPPORTED -> new ErrorMapping(409, "key_version_unsupported");
                case TRANSIENT, SCHEMA -> new ErrorMapping(503, "unavailable");
                case UNREADABLE, KEY_MISMATCH, INTERNAL -> new ErrorMapping(500, "internal");
            };
            status = mapping.status();
            error = mapping.error();
        } else if (isAuthenticationFailure(exception)) {
            // Proactive JWT validation may surface a Quarkus/ SmallRye auth exception before AuthFilter.
            status = Response.Status.UNAUTHORIZED.getStatusCode();
            error = "unauthorized";
        } else if (exception instanceof NotFoundException || exception instanceof NoSuchElementException) {
            status = Response.Status.NOT_FOUND.getStatusCode();
            error = "not_found";
        } else if (exception instanceof NotAuthorizedException) {
            status = Response.Status.UNAUTHORIZED.getStatusCode();
            error = "unauthorized";
        } else if (exception instanceof ForbiddenException) {
            status = Response.Status.FORBIDDEN.getStatusCode();
            error = "forbidden";
        } else if (exception instanceof BadRequestException
                || exception instanceof ConstraintViolationException
                || exception instanceof ValidationException
                || exception instanceof IllegalArgumentException) {
            status = Response.Status.BAD_REQUEST.getStatusCode();
            error = "validation";
        } else if (exception instanceof WebApplicationException wae && wae.getResponse() != null) {
            status = wae.getResponse().getStatus();
            error = errorForStatus(status);
        } else {
            status = Response.Status.INTERNAL_SERVER_ERROR.getStatusCode();
            error = "internal";
        }

        log(exception, requestId, status);
        ApiError body = new ApiError(error, messageFor(error), requestId);
        Response.ResponseBuilder response = Response.status(status)
                .type(MediaType.APPLICATION_JSON_TYPE)
                .entity(body);
        if (status == Response.Status.UNAUTHORIZED.getStatusCode()) {
            response.header("WWW-Authenticate", "Bearer");
        }
        return response.build();
    }

    private void log(Throwable exception, String requestId, int status) {
        String msg = "Request " + requestId + " failed with HTTP " + status;
        if (status >= 500) {
            LOG.log(Level.SEVERE, msg, exception);
        } else if (status == 401 || status == 403) {
            LOG.log(Level.WARNING, msg, exception);
        } else {
            LOG.log(Level.INFO, msg, exception);
        }
    }

    /** Unwrap causes so wrapped JWT validation failures still get the stable 401 contract. */
    private static boolean isAuthenticationFailure(Throwable exception) {
        for (Throwable t = exception; t != null; t = t.getCause()) {
            if (t instanceof AuthenticationFailedException) {
                return true;
            }
        }
        return false;
    }

    /** Unwrap causes so wrapped library failures map by their typed code, never by message. */
    private static KeyVaultDbException keyVaultFailure(Throwable exception) {
        for (Throwable t = exception; t != null; t = t.getCause()) {
            if (t instanceof KeyVaultDbException kve) {
                return kve;
            }
        }
        return null;
    }

    private record ErrorMapping(int status, String error) {}

    private static String errorForStatus(int status) {
        return switch (status) {
            case 400, 422 -> "validation";
            case 401 -> "unauthorized";
            case 403 -> "forbidden";
            case 404 -> "not_found";
            case 409 -> "conflict";
            case 503 -> "unavailable";
            default -> "internal";
        };
    }

    /** Fixed client messages: exception.getMessage() may contain internal details. */
    private static String messageFor(String error) {
        return switch (error) {
            case "validation" -> "Invalid request";
            case "unauthorized" -> "Authentication required";
            case "forbidden" -> "Access denied";
            case "not_found" -> "Resource not found";
            case "conflict" -> "Conflict";
            case "key_version_unsupported" -> "Key version is not supported";
            case "unavailable" -> "Service temporarily unavailable";
            default -> "Internal server error";
        };
    }
}
