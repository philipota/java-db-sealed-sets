package com.dbsealedsets.secrets;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

public class TestJwtUtil {
    static {
        if (java.security.Security.getProvider("BC") == null) {
            java.security.Security.addProvider(new org.bouncycastle.jce.provider.BouncyCastleProvider());
        }
    }
    private static final String ISSUER = "java-db-sealed-sets-dev";
    private static final String AUDIENCE = "java-db-sealed-sets-dev";
    private static final long EXPIRES_IN_SECONDS = 600L;

    private static final KeyPair TRUSTED_KP = PqTestKeyMaterial.KEY_PAIR;

    public static String ownerToken(UUID owner) {
        return token(owner, List.of("user"), EXPIRES_IN_SECONDS, null);
    }

    public static String adminToken(UUID owner) {
        return token(owner, List.of("admin"), EXPIRES_IN_SECONDS, null);
    }

    /** Backwards-compatible alias. */
    public static String tokenFor(UUID owner) {
        return ownerToken(owner);
    }

    public static String token(UUID sub, List<String> groups, long ttlSeconds, Integer tv) {
        long now = Instant.now().getEpochSecond();
        return token(sub, groups, Instant.ofEpochSecond(now), Instant.ofEpochSecond(now + ttlSeconds), tv, UUID.randomUUID().toString());
    }

    public static String token(UUID sub, List<String> groups, Instant iat, Instant exp, Integer tv, String jti) {
        return build(sub.toString(), groups, ISSUER, AUDIENCE, iat, exp, tv, jti, TRUSTED_KP.getPrivate());
    }

    public static String token(UUID sub, String group, long ttlSeconds, Integer tv) {
        return token(sub, List.of(group), ttlSeconds, tv);
    }

    /** Signed by the trusted key, but expired well beyond the configured grace period. */
    public static String expiredToken(UUID owner) {
        long now = Instant.now().getEpochSecond();
        return token(owner, List.of("user"), Instant.ofEpochSecond(now - 3600), Instant.ofEpochSecond(now - 3600 + 10), null, UUID.randomUUID().toString());
    }

    /** Correct signature, but an issuer the verifier does not trust. */
    public static String wrongIssuerToken(UUID owner) {
        long now = Instant.now().getEpochSecond();
        return build(owner.toString(), List.of("user"), "https://evil.example/issuer", AUDIENCE,
                Instant.ofEpochSecond(now), Instant.ofEpochSecond(now + EXPIRES_IN_SECONDS), null,
                UUID.randomUUID().toString(), TRUSTED_KP.getPrivate());
    }

    /** Correct signature, but an audience the verifier does not accept. */
    public static String wrongAudienceToken(UUID owner) {
        long now = Instant.now().getEpochSecond();
        return build(owner.toString(), List.of("user"), ISSUER, "https://evil.example/audience",
                Instant.ofEpochSecond(now), Instant.ofEpochSecond(now + EXPIRES_IN_SECONDS), null,
                UUID.randomUUID().toString(), TRUSTED_KP.getPrivate());
    }

    /** Correct claims, but signed with a different ML-DSA key so signature verification fails. */
    public static String badSignatureToken(UUID owner) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("ML-DSA-65", "BC");
            KeyPair pair = generator.generateKeyPair();
            long now = Instant.now().getEpochSecond();
            return build(owner.toString(), List.of("user"), ISSUER, AUDIENCE,
                    Instant.ofEpochSecond(now), Instant.ofEpochSecond(now + EXPIRES_IN_SECONDS), null,
                    UUID.randomUUID().toString(), pair.getPrivate());
        } catch (Exception e) {
            throw new IllegalStateException("Unable to generate an untrusted signing key", e);
        }
    }

    public static String tokenWithNonUuidSubject() {
        long now = Instant.now().getEpochSecond();
        return build("not-a-uuid-subject", List.of("user"), ISSUER, AUDIENCE,
                Instant.ofEpochSecond(now), Instant.ofEpochSecond(now + EXPIRES_IN_SECONDS), null,
                UUID.randomUUID().toString(), TRUSTED_KP.getPrivate());
    }

    public static String tokenWithAlg(UUID owner, String alg) {
        // Take a valid token and replace the header alg field. Signature no longer matches
        // either way, but alg check happens before signature verification.
        String valid = ownerToken(owner);
        String[] parts = valid.split("\\.", -1);
        String headerJson = "{\"alg\":\"" + alg + "\",\"typ\":\"JWT\"}";
        String headerB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(headerJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return headerB64 + "." + parts[1] + "." + parts[2];
    }

    public static String tokenWithoutIat(UUID owner, List<String> groups) {
        long now = Instant.now().getEpochSecond();
        // Build payload manually without iat.
        String jti = UUID.randomUUID().toString();
        StringBuilder payload = new StringBuilder();
        payload.append("{\"iss\":\"").append(esc(ISSUER)).append("\",");
        payload.append("\"aud\":\"").append(esc(AUDIENCE)).append("\",");
        payload.append("\"sub\":\"").append(esc(owner.toString())).append("\",");
        payload.append("\"groups\":[");
        for (int i = 0; i < groups.size(); i++) {
            if (i > 0) payload.append(",");
            payload.append("\"").append(esc(groups.get(i))).append("\"");
        }
        payload.append("],");
        payload.append("\"exp\":").append(now + EXPIRES_IN_SECONDS).append(",");
        payload.append("\"jti\":\"").append(jti).append("\"}");
        String headerJson = "{\"alg\":\"ML-DSA-65\",\"typ\":\"JWT\"}";
        String headerB64 = b64u(headerJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String payloadB64 = b64u(payload.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String signingInput = headerB64 + "." + payloadB64;
        try {
            java.security.Signature s = java.security.Signature.getInstance("ML-DSA-65", "BC");
            s.initSign(TRUSTED_KP.getPrivate());
            s.update(signingInput.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            String sig = b64u(s.sign());
            return signingInput + "." + sig;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String build(String subject, List<String> groups, String issuer, String audience,
                               Instant iat, Instant exp, Integer tv, String jti, PrivateKey key) {
        StringBuilder payload = new StringBuilder();
        payload.append("{\"iss\":\"").append(esc(issuer)).append("\",");
        payload.append("\"aud\":\"").append(esc(audience)).append("\",");
        payload.append("\"sub\":\"").append(esc(subject)).append("\",");
        payload.append("\"groups\":[");
        for (int i = 0; i < groups.size(); i++) {
            if (i > 0) payload.append(",");
            payload.append("\"").append(esc(groups.get(i))).append("\"");
        }
        payload.append("],");
        payload.append("\"iat\":").append(iat.getEpochSecond()).append(",");
        payload.append("\"exp\":").append(exp.getEpochSecond()).append(",");
        payload.append("\"jti\":\"").append(esc(jti)).append("\"");
        if (tv != null) payload.append(",\"tv\":").append(tv);
        payload.append("}");

        String headerJson = "{\"alg\":\"ML-DSA-65\",\"typ\":\"JWT\"}";
        String headerB64 = b64u(headerJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String payloadB64 = b64u(payload.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String signingInput = headerB64 + "." + payloadB64;
        try {
            java.security.Signature s = java.security.Signature.getInstance("ML-DSA-65", "BC");
            s.initSign(key);
            s.update(signingInput.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            String sig = b64u(s.sign());
            return signingInput + "." + sig;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String b64u(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
