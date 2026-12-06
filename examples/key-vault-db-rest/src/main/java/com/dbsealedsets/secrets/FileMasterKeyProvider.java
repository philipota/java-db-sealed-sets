package com.dbsealedsets.secrets;

import io.quarkus.arc.DefaultBean;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.logging.Logger;

/**
 * Default {@link MasterKeyProvider}: reads the key from the local filesystem.
 *
 * <p>Behaviour is identical to the historical loader in {@code TinkAeadProducer}:
 * in locked-down mode ({@code prod} profile or {@code require-volume=true}) only
 * the configured current path is read. Outside that mode the legacy raw path,
 * base64 path and environment variable are tried in order, followed by the test
 * classpath resource. The classpath fallback is reserved to the {@code test}
 * profile.</p>
 *
 * <p>Key material is never logged. Invalid, empty or wrongly sized files are
 * reported as "not available" ({@code null}); the producer turns that into the
 * generic {@code Master key unavailable} error.</p>
 */
@ApplicationScoped
@DefaultBean
public class FileMasterKeyProvider implements MasterKeyProvider {

    private static final Logger LOG = Logger.getLogger(FileMasterKeyProvider.class.getName());
    private static final String PROD = "prod";
    private static final String TEST = "test";
    private static final String DEV_RESOURCE = "dev-master-key.b64";

    @ConfigProperty(name = "secrets.master-key.current-path", defaultValue = "/secrets/master-key-v2.bin")
    String currentPath;
    @ConfigProperty(name = "secrets.master-key.previous-path", defaultValue = "/nonexistent/master-key-previous.bin")
    String previousPath;
    @ConfigProperty(name = "secrets.master-key.require-volume", defaultValue = "false")
    boolean requireVolume;
    @ConfigProperty(name = "quarkus.profile", defaultValue = "prod")
    String activeProfile;
    @ConfigProperty(name = "secrets.master-key.current-version", defaultValue = "2")
    int currentVersion;
    // Legacy sources. Consulted ONLY outside of the locked-down (prod / volume-required) mode.
    @ConfigProperty(name = "secrets.master-key.raw-path", defaultValue = "/nonexistent/master-key.bin")
    String rawPath;
    @ConfigProperty(name = "secrets.master-key.path", defaultValue = "/nonexistent/master-key.b64")
    String b64Path;
    @ConfigProperty(name = "secrets.master-key.env", defaultValue = "MASTER_KEY_B64")
    String envName;

    @Override
    public byte[] currentKey() {
        try {
            return lockedDown() ? readConfiguredKey(currentPath) : loadNonProdKey();
        } catch (RuntimeException e) {
            // A malformed path/env value is "unavailable", never a leaked reason.
            return null;
        }
    }

    @Override
    public byte[] previousKey() {
        try {
            return readConfiguredKey(previousPath);
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    public int currentVersion() {
        return currentVersion;
    }

    boolean lockedDown() {
        return PROD.equals(activeProfile) || requireVolume;
    }

    /** Non-locked mode: current path, then legacy file/env sources, then a classpath
     *  test-only fallback. The dev profile never uses the classpath development key. */
    private byte[] loadNonProdKey() {
        byte[] raw = readConfiguredKey(currentPath);
        if (raw != null) {
            LOG.fine("Master key source: configured-current-path");
            return raw;
        }
        raw = readConfiguredKey(rawPath);
        if (raw != null) {
            LOG.fine("Master key source: legacy-raw-path");
            return raw;
        }
        raw = readConfiguredKey(b64Path);
        if (raw != null) {
            LOG.fine("Master key source: legacy-base64-path");
            return raw;
        }
        String env = System.getenv(envName);
        if (env != null && !env.isBlank()) {
            byte[] decoded = Base64.getDecoder().decode(env.trim());
            if (decoded.length == 32) {
                LOG.fine("Master key source: environment");
                return decoded;
            }
            Arrays.fill(decoded, (byte) 0);
        }
        // Classpath fallback is reserved to automated tests (never dev, never prod).
        if (TEST.equals(activeProfile)) {
            try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(DEV_RESOURCE)) {
                if (in != null) {
                    LOG.fine("Master key source: test-classpath-resource");
                    byte[] text = in.readAllBytes();
                    try {
                        byte[] decoded = Base64.getDecoder().decode(new String(text, StandardCharsets.UTF_8).trim());
                        if (decoded.length == 32) return decoded;
                        Arrays.fill(decoded, (byte) 0);
                        return null;
                    } finally {
                        Arrays.fill(text, (byte) 0);
                    }
                }
            } catch (IOException e) {
                return null;
            }
        }
        return null;
    }

    /** Reads one configured file. Raw 32 bytes or base64 text decoding to 32 bytes are
     *  accepted; an absent/empty/invalid file is reported as "not available". */
    private byte[] readConfiguredKey(String path) {
        if (path == null || path.isBlank()) return null;
        Path p;
        try {
            p = Path.of(path);
            if (!Files.isRegularFile(p) || !Files.isReadable(p)) return null;
        } catch (RuntimeException e) {
            return null;
        }
        byte[] data;
        try {
            data = Files.readAllBytes(p);
        } catch (IOException | RuntimeException e) {
            return null;
        }
        if (data.length == 32) return data;
        try {
            String text = new String(data, StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) return null;
            try {
                byte[] decoded = Base64.getDecoder().decode(text);
                if (decoded.length == 32) return decoded;
                Arrays.fill(decoded, (byte) 0);
                return null;
            } catch (IllegalArgumentException e) {
                return null;
            }
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }
}
