package com.dbsealedsets.secrets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.nio.charset.StandardCharsets;
import java.security.Security;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import io.quarkus.runtime.StartupEvent;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

@ApplicationScoped
public class PqJwtService {

    private static final Logger LOG = Logger.getLogger(PqJwtService.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper();

    static {
        if (Security.getProvider("BC") == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    @Inject
    PqKeyMaterial keyMaterial;

    @ConfigProperty(name = "secrets.jwt.issuer", defaultValue = "java-db-sealed-sets")
    String issuer;

    @ConfigProperty(name = "secrets.jwt.audience", defaultValue = "java-db-sealed-sets")
    String audience;

    @ConfigProperty(name = "secrets.owner-token.ttl-seconds", defaultValue = "3600")
    long ttlSeconds;

    void failFast(@Observes StartupEvent event) {
        if (keyMaterial == null || !keyMaterial.available()) {
            throw new IllegalStateException("Post-quantum signing key unavailable");
        }
    }

    public String issue(UUID ownerId, int tokenVersion, List<String> groups) {
        if (keyMaterial == null || !keyMaterial.available()) {
            throw new IllegalStateException("Post-quantum signing key unavailable");
        }
        long iat = Instant.now().getEpochSecond();
        long exp = iat + ttlSeconds;
        String jti = UUID.randomUUID().toString();

        String payloadJson = buildPayload(ownerId, groups, iat, exp, jti, tokenVersion);
        String headerJson = "{\"alg\":\"ML-DSA-65\",\"typ\":\"JWT\"}";

        String headerB64 = b64u(headerJson.getBytes(StandardCharsets.UTF_8));
        String payloadB64 = b64u(payloadJson.getBytes(StandardCharsets.UTF_8));
        String signingInput = headerB64 + "." + payloadB64;

        byte[] signature;
        try {
            Signature s = Signature.getInstance("ML-DSA-65", "BC");
            s.initSign(keyMaterial.privateKey());
            s.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            signature = s.sign();
        } catch (Exception e) {
            throw new IllegalStateException("Post-quantum signing failed", e);
        }
        return signingInput + "." + b64u(signature);
    }

    public PqIdentity verify(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("token is blank");
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3) {
            throw new IllegalArgumentException("invalid token format");
        }
        if (keyMaterial == null || !keyMaterial.available()) {
            throw new IllegalStateException("Post-quantum signing key unavailable");
        }

        JsonNode header;
        try {
            header = MAPPER.readTree(Base64.getUrlDecoder().decode(parts[0]));
        } catch (Exception e) {
            throw new IllegalArgumentException("invalid header", e);
        }
        String alg = header.path("alg").asText(null);
        if (!"ML-DSA-65".equals(alg)) {
            throw new IllegalArgumentException("invalid algorithm");
        }

        byte[] payloadBytes;
        try {
            payloadBytes = Base64.getUrlDecoder().decode(parts[1]);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid payload encoding", e);
        }
        JsonNode payload;
        try {
            payload = MAPPER.readTree(payloadBytes);
        } catch (Exception e) {
            throw new IllegalArgumentException("invalid payload", e);
        }

        byte[] sig;
        try {
            sig = Base64.getUrlDecoder().decode(parts[2]);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid signature encoding", e);
        }
        try {
            Signature s = Signature.getInstance("ML-DSA-65", "BC");
            s.initVerify(keyMaterial.publicKey());
            s.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!s.verify(sig)) {
                throw new IllegalArgumentException("invalid signature");
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("signature verification failed", e);
        }

        String iss = payload.path("iss").asText(null);
        if (iss == null || !iss.equals(issuer)) {
            throw new IllegalArgumentException("invalid issuer");
        }
        if (!audienceMatches(payload.path("aud"))) {
            throw new IllegalArgumentException("invalid audience");
        }

        String subStr = payload.path("sub").asText(null);
        if (subStr == null || subStr.isBlank()) {
            throw new IllegalArgumentException("missing subject");
        }
        UUID subject;
        try {
            subject = UUID.fromString(subStr);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid subject");
        }

        JsonNode expNode = payload.get("exp");
        if (expNode == null || !expNode.isNumber()) {
            throw new IllegalArgumentException("missing exp");
        }
        long expEpoch = expNode.asLong();
        Instant expiresAt = Instant.ofEpochSecond(expEpoch);
        if (Instant.now().isAfter(expiresAt)) {
            throw new IllegalArgumentException("token expired");
        }

        JsonNode nbfNode = payload.get("nbf");
        if (nbfNode != null && nbfNode.isNumber()) {
            Instant nbf = Instant.ofEpochSecond(nbfNode.asLong());
            if (Instant.now().isBefore(nbf)) {
                throw new IllegalArgumentException("token not yet valid");
            }
        }

        Instant issuedAt = null;
        JsonNode iatNode = payload.get("iat");
        if (iatNode != null && iatNode.isNumber()) {
            issuedAt = Instant.ofEpochSecond(iatNode.asLong());
        }

        Set<String> groups = new java.util.LinkedHashSet<>();
        JsonNode groupsNode = payload.get("groups");
        if (groupsNode != null && groupsNode.isArray()) {
            for (JsonNode g : groupsNode) {
                if (g.isTextual()) groups.add(g.asText());
            }
        }

        String jti = null;
        JsonNode jtiNode = payload.get("jti");
        if (jtiNode != null && !jtiNode.isNull()) {
            jti = jtiNode.isTextual() ? jtiNode.asText() : jtiNode.toString();
            if (jti.isBlank()) jti = null;
        }

        Integer tv = null;
        JsonNode tvNode = payload.get("tv");
        if (tvNode != null && !tvNode.isNull()) {
            if (tvNode.isNumber()) tv = tvNode.asInt();
            else {
                try { tv = Integer.valueOf(tvNode.asText()); } catch (NumberFormatException ignored) { tv = null; }
            }
        }

        return new PqIdentity(subject, groups, jti, tv, issuedAt, expiresAt);
    }

    public long ttlSeconds() {
        return ttlSeconds;
    }

    private boolean audienceMatches(JsonNode audNode) {
        if (audNode == null || audNode.isNull()) return false;
        if (audNode.isTextual()) {
            return audience.equals(audNode.asText());
        }
        if (audNode.isArray()) {
            for (JsonNode a : audNode) {
                if (a.isTextual() && audience.equals(a.asText())) return true;
            }
        }
        return false;
    }

    private String buildPayload(UUID ownerId, List<String> groups, long iat, long exp, String jti, int tokenVersion) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"iss\":\"").append(esc(issuer)).append("\",");
        sb.append("\"aud\":\"").append(esc(audience)).append("\",");
        sb.append("\"sub\":\"").append(esc(ownerId.toString())).append("\",");
        sb.append("\"groups\":[");
        for (int i = 0; i < groups.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append("\"").append(esc(groups.get(i))).append("\"");
        }
        sb.append("],");
        sb.append("\"iat\":").append(iat).append(",");
        sb.append("\"exp\":").append(exp).append(",");
        sb.append("\"jti\":\"").append(esc(jti)).append("\",");
        sb.append("\"tv\":").append(tokenVersion);
        sb.append("}");
        return sb.toString();
    }

    private static String b64u(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
