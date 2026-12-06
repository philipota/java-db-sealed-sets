package com.dbsealedsets.keyvaultdb;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileKeyProviderTest {

    @TempDir
    Path directory;

    @Test
    void loadsRawThirtyTwoByteKeyAndExposesFingerprint() throws Exception {
        byte[] raw = key(1);
        Path file = writeRaw("current.bin", raw);

        FileKeyProvider provider = new FileKeyProvider(new TestConfig(file, null, 1));

        assertNotNull(provider.current());
        assertEquals(1, provider.currentVersion());
        assertNotNull(provider.keyFor(1));
        assertNull(provider.keyFor(2));
        Optional<String> fingerprint = provider.fingerprint(1);
        assertTrue(fingerprint.isPresent());
        assertEquals(16, fingerprint.get().length());
        assertFalse(fingerprint.get().contains(Base64.getEncoder().encodeToString(raw)));
    }

    @Test
    void loadsBase64KeyAndDistinctPreviousFingerprint() throws Exception {
        byte[] current = key(2);
        byte[] previous = key(7);
        Path currentFile = writeBase64("current.b64", current);
        Path previousFile = writeBase64("previous.b64", previous);

        FileKeyProvider provider = new FileKeyProvider(new TestConfig(currentFile, previousFile, 2));

        assertNotNull(provider.current());
        assertNotNull(provider.previous());
        assertNotNull(provider.keyFor(2));
        assertNotNull(provider.keyFor(1));
        assertNull(provider.keyFor(0));

        String currentFingerprint = provider.fingerprint(2).orElseThrow();
        String previousFingerprint = provider.fingerprint(1).orElseThrow();
        assertNotEquals(currentFingerprint, previousFingerprint);
        assertTrue(provider.fingerprint(3).isEmpty());
    }

    @Test
    void rejectsThirtyOneByteFile() throws Exception {
        Path file = writeRaw("short.bin", new byte[31]);

        FileKeyProvider provider = new FileKeyProvider(new TestConfig(file, null, 1));

        KeyVaultDbException exception = assertThrows(KeyVaultDbException.class, provider::current);
        assertEquals(KeyVaultErrorCode.INTERNAL, exception.code());
    }

    @Test
    void rejectsEmptyFile() throws Exception {
        Path file = writeRaw("empty.bin", new byte[0]);

        FileKeyProvider provider = new FileKeyProvider(new TestConfig(file, null, 1));

        KeyVaultDbException exception = assertThrows(KeyVaultDbException.class, provider::current);
        assertEquals(KeyVaultErrorCode.INTERNAL, exception.code());
    }

    @Test
    void rejectsIdenticalCurrentAndPreviousKeys() throws Exception {
        Path file = writeRaw("same.bin", key(3));

        FileKeyProvider provider = new FileKeyProvider(new TestConfig(file, file, 2));

        KeyVaultDbException exception = assertThrows(KeyVaultDbException.class, provider::current);
        assertEquals(KeyVaultErrorCode.VALIDATION, exception.code());
        assertEquals("current and previous master keys must differ", exception.getMessage());
    }

    @Test
    void fingerprintsAreStableAndDifferentForDifferentKeys() throws Exception {
        Path first = writeRaw("first.bin", key(4));
        Path second = writeRaw("second.bin", key(5));

        FileKeyProvider firstProvider = new FileKeyProvider(new TestConfig(first, null, 1));
        FileKeyProvider sameKeyProvider = new FileKeyProvider(new TestConfig(first, null, 1));
        FileKeyProvider differentKeyProvider = new FileKeyProvider(new TestConfig(second, null, 1));

        String fingerprint = firstProvider.fingerprint(1).orElseThrow();
        assertEquals(fingerprint, sameKeyProvider.fingerprint(1).orElseThrow());
        assertNotEquals(fingerprint, differentKeyProvider.fingerprint(1).orElseThrow());
    }

    private Path writeRaw(String name, byte[] content) throws Exception {
        Path file = directory.resolve(name);
        Files.write(file, content);
        return file;
    }

    private Path writeBase64(String name, byte[] content) throws Exception {
        Path file = directory.resolve(name);
        Files.writeString(file, Base64.getEncoder().encodeToString(content));
        return file;
    }

    private static byte[] key(int seed) {
        byte[] raw = new byte[32];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) (seed * 31 + i);
        }
        return raw;
    }

    /** Minimal immutable config for directly instantiating the provider in a unit test. */
    private static final class TestConfig implements KeyVaultDbConfig {

        private final Path current;
        private final Path previous;
        private final int version;

        private TestConfig(Path current, Path previous, int version) {
            this.current = current;
            this.previous = previous;
            this.version = version;
        }

        @Override
        public String masterKeyPath() {
            return current.toString();
        }

        @Override
        public Optional<String> previousKeyPath() {
            return Optional.ofNullable(previous).map(Path::toString);
        }

        @Override
        public int currentVersion() {
            return version;
        }

        @Override
        public Optional<String> tablePrefix() {
            return Optional.of("kv_");
        }

        @Override
        public Optional<String> schema() {
            return Optional.empty();
        }

        @Override
        public String schemaManagement() {
            return "validate";
        }

        @Override
        public int migrationLockWaitSeconds() {
            return 30;
        }

        @Override
        public int migrationAttempts() {
            return 3;
        }
    }
}
