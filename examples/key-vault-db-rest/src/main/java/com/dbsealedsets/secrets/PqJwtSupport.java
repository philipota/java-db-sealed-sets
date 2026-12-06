package com.dbsealedsets.secrets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Base64;

/**
 * Small helpers to inspect a compact JWT without verifying it.
 */
public final class PqJwtSupport {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private PqJwtSupport() {
    }

    /** Returns the base64url payload segment (the middle part) of a compact JWT. */
    public static String payloadSegment(String compactJwt) {
        if (compactJwt == null) return null;
        String[] parts = compactJwt.split("\\.", -1);
        if (parts.length < 2 || parts[1].isEmpty()) return null;
        return parts[1];
    }

    /** Returns the named header field as a string, or {@code null} when absent/unreadable. */
    public static String headerField(String compactJwt, String name) {
        if (compactJwt == null || name == null) return null;
        try {
            String[] parts = compactJwt.split("\\.", -1);
            if (parts.length < 1 || parts[0].isEmpty()) return null;
            byte[] headerBytes = Base64.getUrlDecoder().decode(parts[0]);
            JsonNode node = MAPPER.readTree(headerBytes);
            JsonNode v = node.get(name);
            if (v == null || v.isNull()) return null;
            return v.isTextual() ? v.asText() : v.toString();
        } catch (Exception e) {
            return null;
        }
    }
}
