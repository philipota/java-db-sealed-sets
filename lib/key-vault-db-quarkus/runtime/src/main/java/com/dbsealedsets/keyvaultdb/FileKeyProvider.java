package com.dbsealedsets.keyvaultdb;

import com.google.crypto.tink.Aead;
import com.google.crypto.tink.subtle.AesGcmJce;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.arc.DefaultBean;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;

/** Loads the configured AES-256 keys from files and exposes them as a {@link KeyProvider}.
 *
 *  <p>Both key files must contain exactly 32 raw bytes or base64 text decoding to
 *  32 bytes. A missing or invalid file fails fast with a generic message. */
@ApplicationScoped
@DefaultBean
public class FileKeyProvider implements KeyProvider {

    private static final String GENERIC_ERROR = "Master key unavailable";

    private final KeyVaultDbConfig config;

    private volatile Keys keys;

    public FileKeyProvider(KeyVaultDbConfig config) {
        this.config = config;
    }

    /** Fail at boot rather than on the first secret-set operation. */
    void loadAtStartup(@Observes StartupEvent event) {
        keys();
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

    private Keys keys() {
        Keys local = keys;
        if (local != null) {
            return local;
        }
        synchronized (this) {
            local = keys;
            if (local == null) {
                int version = config.currentVersion();
                Aead current = newAead(readKey(config.masterKeyPath()));
                Aead previous = null;
                Optional<String> previousPath = config.previousKeyPath();
                if (previousPath.isPresent() && !previousPath.get().isBlank()) {
                    previous = newAead(readKey(previousPath.get()));
                }
                local = new Keys(version, current, previous);
                keys = local;
            }
            return local;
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

    private record Keys(int version, Aead current, Aead previous) {
    }
}