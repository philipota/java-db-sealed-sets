package com.dbsealedsets.secrets;

import io.quarkus.arc.DefaultBean;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Security;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.logging.Logger;

import org.bouncycastle.jce.provider.BouncyCastleProvider;

/**
 * Default {@link PqKeyMaterial}: reads the ML-DSA-65 private (PKCS#8) and public
 * (X.509) keys from the configured paths. Both raw binary and PEM encodings are
 * accepted. Key material is never logged.
 */
@ApplicationScoped
@DefaultBean
public class FilePqKeyMaterial implements PqKeyMaterial {

    private static final Logger LOG = Logger.getLogger(FilePqKeyMaterial.class.getName());

    static {
        if (Security.getProvider("BC") == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    @ConfigProperty(name = "secrets.jwt.pq.private-key-path", defaultValue = "/secrets/pq-private-key.bin")
    String privateKeyPath;

    @ConfigProperty(name = "secrets.jwt.pq.public-key-path", defaultValue = "/secrets/pq-public-key.bin")
    String publicKeyPath;

    private volatile boolean loaded;
    private volatile PrivateKey privateKey;
    private volatile PublicKey publicKey;
    private volatile boolean available;

    @Override
    public boolean available() {
        ensureLoaded();
        return available;
    }

    @Override
    public PrivateKey privateKey() {
        ensureLoaded();
        return privateKey;
    }

    @Override
    public PublicKey publicKey() {
        ensureLoaded();
        return publicKey;
    }

    private synchronized void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        try {
            byte[] privRaw = readBytes(privateKeyPath);
            byte[] pubRaw = readBytes(publicKeyPath);
            if (privRaw == null || pubRaw == null) {
                available = false;
                return;
            }
            KeyFactory kf = KeyFactory.getInstance("ML-DSA-65", "BC");
            PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(decodePemOrBinary(privRaw)));
            PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(decodePemOrBinary(pubRaw)));
            if (!"ML-DSA-65".equals(priv.getAlgorithm()) || !"ML-DSA-65".equals(pub.getAlgorithm())) {
                available = false;
                return;
            }
            this.privateKey = priv;
            this.publicKey = pub;
            this.available = true;
        } catch (Exception e) {
            this.available = false;
            this.privateKey = null;
            this.publicKey = null;
        }
    }

    private static byte[] readBytes(String path) {
        if (path == null || path.isBlank()) return null;
        try {
            Path p = Paths.get(path);
            if (!Files.exists(p) || !Files.isRegularFile(p)) return null;
            byte[] data = Files.readAllBytes(p);
            if (data == null || data.length == 0) return null;
            return data;
        } catch (IOException e) {
            return null;
        }
    }

    static byte[] decodePemOrBinary(byte[] raw) {
        String prefix = new String(raw, 0, Math.min(raw.length, 20), StandardCharsets.US_ASCII);
        if (prefix.startsWith("-----BEGIN")) {
            StringBuilder sb = new StringBuilder();
            for (String line : new String(raw, StandardCharsets.UTF_8).split("\\R")) {
                String trimmed = line.trim();
                if (trimmed.startsWith("-----") || trimmed.isEmpty()) continue;
                sb.append(trimmed);
            }
            return Base64.getDecoder().decode(sb.toString());
        }
        return raw;
    }
}
