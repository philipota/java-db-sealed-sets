package com.dbsealedsets.secrets;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Security;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.UUID;

import org.bouncycastle.jce.provider.BouncyCastleProvider;

/**
 * Operator tool: mints a compact ML-DSA-65 JWT. Run with the classpath of the application.
 * Keys are never logged.
 *
 * <pre>
 * java com.dbsealedsets.secrets.PqTokenMinter \
 *   --pq-private /path/pq-private-key.bin \
 *   [--pq-public /path/pq-public-key.bin] \
 *   --issuer java-db-sealed-sets \
 *   --audience java-db-sealed-sets \
 *   --subject &lt;uuid&gt; \
 *   --groups admin|user[,group2] \
 *   [--ttl 3600] \
 *   [--tv 1]
 * </pre>
 */
public class PqTokenMinter {

    public static void main(String[] args) throws Exception {
        if (Security.getProvider("BC") == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
        String pqPrivatePath = null;
        String pqPublicPath = null;
        String issuer = null;
        String audience = null;
        String subject = null;
        String groups = "user";
        long ttl = 3600L;
        Integer tv = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--pq-private" -> pqPrivatePath = args[++i];
                case "--pq-public" -> pqPublicPath = args[++i];
                case "--issuer" -> issuer = args[++i];
                case "--audience" -> audience = args[++i];
                case "--subject" -> subject = args[++i];
                case "--groups" -> groups = args[++i];
                case "--ttl" -> ttl = Long.parseLong(args[++i]);
                case "--tv" -> tv = Integer.valueOf(args[++i]);
                default -> {
                    System.err.println("Unknown argument: " + args[i]);
                    System.exit(2);
                }
            }
        }
        if (pqPrivatePath == null || issuer == null || audience == null || subject == null) {
            System.err.println("Missing required arguments.");
            System.exit(2);
        }

        PrivateKey pqPrivate = loadPqPrivate(pqPrivatePath);
        if (pqPublicPath != null) {
            // Validate public key loads, but it is not needed for signing.
            loadPqPublic(pqPublicPath);
        }

        long now = System.currentTimeMillis() / 1000L;
        long exp = now + ttl;
        String jti = UUID.randomUUID().toString();

        String[] groupArr = groups.split(",");
        StringBuilder groupsJson = new StringBuilder("[");
        for (int i = 0; i < groupArr.length; i++) {
            if (i > 0) groupsJson.append(",");
            groupsJson.append("\"").append(esc(groupArr[i].trim())).append("\"");
        }
        groupsJson.append("]");

        StringBuilder payload = new StringBuilder();
        payload.append("{\"iss\":\"").append(esc(issuer)).append("\",");
        payload.append("\"aud\":\"").append(esc(audience)).append("\",");
        payload.append("\"sub\":\"").append(esc(subject)).append("\",");
        payload.append("\"groups\":").append(groupsJson).append(",");
        payload.append("\"iat\":").append(now).append(",");
        payload.append("\"exp\":").append(exp).append(",");
        payload.append("\"jti\":\"").append(jti).append("\"");
        if (tv != null) {
            payload.append(",\"tv\":").append(tv);
        }
        payload.append("}");

        String headerJson = "{\"alg\":\"ML-DSA-65\",\"typ\":\"JWT\"}";
        String headerB64 = b64u(headerJson.getBytes(StandardCharsets.UTF_8));
        String payloadB64 = b64u(payload.toString().getBytes(StandardCharsets.UTF_8));
        String signingInput = headerB64 + "." + payloadB64;

        Signature sig = Signature.getInstance("ML-DSA-65", "BC");
        sig.initSign(pqPrivate);
        sig.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        String sigB64 = b64u(sig.sign());

        System.out.println(signingInput + "." + sigB64);
    }

    private static PrivateKey loadPqPrivate(String path) throws Exception {
        byte[] raw = Files.readAllBytes(Paths.get(path));
        byte[] der = FilePqKeyMaterial.decodePemOrBinary(raw);
        KeyFactory kf = KeyFactory.getInstance("ML-DSA-65", "BC");
        return kf.generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    private static void loadPqPublic(String path) throws Exception {
        byte[] raw = Files.readAllBytes(Paths.get(path));
        byte[] der = FilePqKeyMaterial.decodePemOrBinary(raw);
        KeyFactory kf = KeyFactory.getInstance("ML-DSA-65", "BC");
        kf.generatePublic(new java.security.spec.X509EncodedKeySpec(der));
    }

    private static String b64u(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
