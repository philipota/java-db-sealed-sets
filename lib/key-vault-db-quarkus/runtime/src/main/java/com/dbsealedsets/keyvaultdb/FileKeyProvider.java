package com.dbsealedsets.keyvaultdb;

import com.google.crypto.tink.Aead;
import com.google.crypto.tink.subtle.AesGcmJce;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.arc.DefaultBean;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Loads the configured AES-256 keys from files and exposes them as a {@link KeyProvider}.
 *
 *  <p>Both key files must contain exactly 32 raw bytes or base64 text decoding to
 *  32 bytes. A missing or invalid file fails fast with a generic message.
 *  Identical current and previous key material is rejected at startup, and each
 *  version is logged with a non-secret SHA-256 fingerprint. */
@ApplicationScoped
@DefaultBean
public class FileKeyProvider implements KeyProvider {

    private static final Logger LOG = Logger.getLogger(FileKeyProvider.class);

    private static final String GENERIC_ERROR = "Master key unavailable";

    private static final String IDENTICAL_KEYS_ERROR = "current and previous master keys must differ";

    private final KeyVaultDbConfig config;

    private volatile Keys keys;

    public FileKeyProvider(KeyVaultDbConfig config) {
        this.config = config;
    }

    /** Fail at boot rather than on the first secret-set operation. */
    void loadAtStartup(@Observes StartupEvent event) {
        Keys loaded = keys();
        LOG.infof("Key Vault DB master key versions and fingerprints: %s", loaded.fingerprints());
    }

    @Override
    public Aead current() {
        return keys().current();
    }

    @Override
    public Aead previous() {
        return keys().previous();
    }

    @Override
    public int currentVersion() {
        return keys().version();
    }

    @Override
    public Optional<String> fingerprint(int version) {
        return Optional.ofNullable(keys().fingerprints().get(version));
    }

    private Keys keys() {
        Keys local = keys;
        if (local != null) {
            return local;
        }
        synchronized (this) {
            local = keys;
            if (local == null) {
                local = load();
                keys = local;
            }
            return local;
        }
    }

    private Keys load() {
        int version = config.currentVersion();
        byte[] currentRaw = readKey(config.masterKeyPath());
        byte[] previousRaw = null;
        try {
            Optional<String> previousPath = config.previousKeyPath();
            if (previousPath.isPresent() && !previousPath.get().isBlank()) {
                previousRaw = readKey(previousPath.get());
            }
            if (previousRaw != null && Arrays.equals(currentRaw, previousRaw)) {
                throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION, IDENTICAL_KEYS_ERROR);
            }

            Map<Integer, String> fingerprints = new LinkedHashMap<>();
            fingerprints.put(version, fingerprint(currentRaw));
            Aead current = newAead(currentRaw);
            Aead previous = null;
            if (previousRaw != null) {
                fingerprints.put(version - 1, fingerprint(previousRaw));
                previous = newAead(previousRaw);
            }
            return new Keys(version, current, previous, Collections.unmodifiableMap(fingerprints));
        } finally {
            Arrays.fill(currentRaw, (byte) 0);
            if (previousRaw != null) {
                Arrays.fill(previousRaw, (byte) 0);
            }
        }
    }

    private static Aead newAead(byte[] raw) {
        try {
            return new AesGcmJce(raw);
        } catch (GeneralSecurityException e) {
            throw new KeyVaultDbException(GENERIC_ERROR, e);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    private static byte[] readKey(String path) {
        if (path == null || path.isBlank()) {
            throw new KeyVaultDbException(GENERIC_ERROR);
        }
        byte[] data;
        try {
            Path file = Path.of(path);
            if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
                throw new KeyVaultDbException(GENERIC_ERROR);
            }
            data = Files.readAllBytes(file);
        } catch (IOException | RuntimeException e) {
            throw new KeyVaultDbException(GENERIC_ERROR, e);
        }
        try {
            if (data.length == 32) {
                return data.clone();
            }
            String text = new String(data, StandardCharsets.UTF_8).trim();
            if (!text.isEmpty()) {
                try {
                    byte[] decoded = Base64.getDecoder().decode(text);
                    if (decoded.length == 32) {
                        return decoded;
                    }
                    Arrays.fill(decoded, (byte) 0);
                } catch (IllegalArgumentException e) {
                    // invalid base64 -> generic failure below
                }
            }
        } finally {
            Arrays.fill(data, (byte) 0);
        }
        throw new KeyVaultDbException(GENERIC_ERROR);
    }

    /** Non-secret identity: first 16 hex characters of SHA-256 over the raw key. */
    private static String fingerprint(byte[] raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw);
            String hex = HexFormat.of().formatHex(digest);
            Arrays.fill(digest, (byte) 0);
            return hex.substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new KeyVaultDbException(GENERIC_ERROR, e);
        }
    }

    private record Keys(int version, Aead current, Aead previous,
                        Map<Integer, String> fingerprints) {
    }
}
