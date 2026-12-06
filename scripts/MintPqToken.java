import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Security;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.UUID;

import org.bouncycastle.jce.provider.BouncyCastleProvider;

/**
 * Self-contained operator helper: mints a compact ML-DSA-65 JWT from a PKCS#8
 * private key. Run in source-file mode together with the BouncyCastle jar:
 *
 * <pre>
 * java -cp bcprov-jdk18on-1.79.jar scripts/MintPqToken.java \
 *   --pq-private /path/pq-private-key.bin \
 *   --issuer java-db-sealed-sets --audience java-db-sealed-sets \
 *   --subject &lt;uuid&gt; --groups admin|user[,group2] [--ttl 3600] [--tv 1]
 * </pre>
 *
 * The key material is never printed or logged. The minted token is written to
 * stdout as a single line.
 */
public class MintPqToken {

    public static void main(String[] args) throws Exception {
        if (Security.getProvider("BC") == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
        String pqPrivatePath = null;
        String issuer = null;
        String audience = null;
        String subject = null;
        String groups = "user";
        long ttl = 3600L;
        Integer tv = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--pq-private" -> pqPrivatePath = args[++i];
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
            System.err.println("Usage: MintPqToken --pq-private <file> --issuer <iss> --audience <aud> "
                    + "--subject <uuid> [--groups a,b] [--ttl seconds] [--tv n]");
            System.exit(2);
        }

        PrivateKey pqPrivate = loadPrivate(pqPrivatePath);
        long now = System.currentTimeMillis() / 1000L;
        long exp = now + ttl;
        String jti = UUID.randomUUID().toString();

        StringBuilder payload = new StringBuilder();
        payload.append("{\"iss\":\"").append(esc(issuer)).append("\",");
        payload.append("\"aud\":\"").append(esc(audience)).append("\",");
        payload.append("\"sub\":\"").append(esc(subject)).append("\",");
        payload.append("\"groups\":[");
        String[] groupArr = groups.split(",");
        for (int i = 0; i < groupArr.length; i++) {
            if (i > 0) payload.append(",");
            payload.append("\"").append(esc(groupArr[i].trim())).append("\"");
        }
        payload.append("],");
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
        System.out.println(signingInput + "." + b64u(sig.sign()));
    }

    private static PrivateKey loadPrivate(String path) throws Exception {
        byte[] raw = Files.readAllBytes(Path.of(path));
        KeyFactory kf = KeyFactory.getInstance("ML-DSA-65", "BC");
        return kf.generatePrivate(new PKCS8EncodedKeySpec(decodePemOrBinary(raw)));
    }

    private static byte[] decodePemOrBinary(byte[] raw) {
        String prefix = new String(raw, 0, Math.min(raw.length, 20), StandardCharsets.US_ASCII);
        if (!prefix.startsWith("-----BEGIN")) {
            return raw;
        }
        StringBuilder sb = new StringBuilder();
        for (String line : new String(raw, StandardCharsets.UTF_8).split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("-----") || trimmed.isEmpty()) continue;
            sb.append(trimmed);
        }
        return Base64.getDecoder().decode(sb.toString());
    }

    private static String b64u(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
