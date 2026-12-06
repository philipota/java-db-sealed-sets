package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyProvider;
import com.dbsealedsets.keyvaultdb.KeyVaultDb;
import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import com.dbsealedsets.keyvaultdb.KeyVaultLimits;
import com.dbsealedsets.keyvaultdb.KeyVaultTableName;
import com.dbsealedsets.keyvaultdb.SecretSetInfo;
import com.google.crypto.tink.Aead;
import com.google.crypto.tink.subtle.AesGcmJce;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EntityTransaction;
import javax.sql.DataSource;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JpaKeyVaultDbTest {

    private static final byte[] CURRENT_KEY = new byte[32];
    private static final byte[] PREVIOUS_KEY = new byte[32];

    static {
        for (int i = 0; i < 32; i++) {
            CURRENT_KEY[i] = (byte) (i + 1);
            PREVIOUS_KEY[i] = (byte) (100 + i);
        }
    }

    private TestDatabase database;
    private DataSource dataSource;
    private KeyVaultTableName tableName;
    private EntityManagerFactory entityManagerFactory;
    private MutableKeyProvider keyProvider;

    @BeforeEach
    void setUp() {
        this.database = new TestDatabase();
        this.dataSource = database.dataSource();
        this.tableName = new KeyVaultTableName(
                database.uniquePrefix() + "_", "", database.dbKind());
        database.applyNamingConfiguration();

        KeyVaultSchemaMigrator.migrate(dataSource, database.dbKind(), tableName,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE);

        Configuration configuration = new Configuration();
        configuration.addAnnotatedClass(SecretSetEntity.class);
        configuration.getProperties().put("hibernate.connection.datasource", dataSource);
        configuration.setProperty("hibernate.physical_naming_strategy",
                KeyVaultNamingStrategy.class.getName());
        configuration.setProperty("hibernate.hbm2ddl.auto", "validate");
        configuration.setProperty("hibernate.show_sql", "false");
        configuration.setProperty("hibernate.generate_statistics", "true");
        SessionFactory sessionFactory = configuration.buildSessionFactory();
        this.entityManagerFactory = sessionFactory;

        this.keyProvider = new MutableKeyProvider(2, CURRENT_KEY, PREVIOUS_KEY);
    }

    @AfterEach
    void tearDown() {
        if (entityManagerFactory != null) {
            entityManagerFactory.close();
        }
        if (database != null && dataSource != null && tableName != null) {
            database.cleanup(dataSource, tableName);
            database.restoreNamingConfiguration();
        }
    }

    @Test
    void createAndReadSet() {
        UUID owner = UUID.randomUUID();
        Map<String, String> input = new LinkedHashMap<>();
        input.put("a", "1");
        input.put("b", null);
        UUID setId = readWrite(db -> db.createSet(owner, "name", input));
        assertTrue(setId != null);
        assertEquals(input, readWrite(db -> db.readSet(owner, setId)));
    }

    @Test
    void updateSetReplacesContent() {
        UUID owner = UUID.randomUUID();
        UUID setId = readWrite(db -> db.createSet(owner, "name", Map.of("a", "1")));
        readWrite(db -> {
            db.updateSet(owner, setId, Map.of("x", "y"));
            return null;
        });
        assertEquals(Map.of("x", "y"), readWrite(db -> db.readSet(owner, setId)));
    }

    @Test
    void updateEntryAndDeleteEntry() {
        UUID owner = UUID.randomUUID();
        UUID setId = readWrite(db -> db.createSet(owner, "name", Map.of("a", "1")));
        readWrite(db -> {
            db.updateEntry(owner, setId, "b", "2");
            return null;
        });
        assertEquals(Map.of("a", "1", "b", "2"), readWrite(db -> db.readSet(owner, setId)));

        readWrite(db -> {
            db.deleteEntry(owner, setId, "a");
            return null;
        });
        assertEquals(Map.of("b", "2"), readWrite(db -> db.readSet(owner, setId)));

        // A missing entry is a no-op.
        readWrite(db -> {
            db.deleteEntry(owner, setId, "nope");
            return null;
        });
        assertEquals(Map.of("b", "2"), readWrite(db -> db.readSet(owner, setId)));
    }

    @Test
    void deleteSetAndNotFound() {
        UUID owner = UUID.randomUUID();
        UUID setId = readWrite(db -> db.createSet(owner, "name", Map.of("a", "1")));
        readWrite(db -> {
            db.deleteSet(owner, setId);
            return null;
        });
        assertThrows(KeyVaultDbException.class,
                () -> readWrite(db -> db.readSet(owner, setId)));
        assertThrows(KeyVaultDbException.class,
                () -> readWrite(db -> {
                    db.deleteSet(owner, setId);
                    return null;
                }));
    }

    @Test
    void listSetsAndCountSets() {
        UUID owner = UUID.randomUUID();
        readWrite(db -> db.createSet(owner, "n1", Map.of()));
        readWrite(db -> db.createSet(owner, "n2", Map.of()));
        List<SecretSetInfo> list = readWrite(db -> db.listSets(owner, 0, KeyVaultLimits.MAX_PAGE_SIZE));
        assertEquals(2, list.size());
        assertEquals(2L, readWrite(db -> db.countSets(owner)).longValue());
        assertEquals(0L, readWrite(db -> db.countSets(UUID.randomUUID())).longValue());
    }

    @Test
    void ownerIsolation() {
        UUID owner1 = UUID.randomUUID();
        UUID owner2 = UUID.randomUUID();
        UUID setId = readWrite(db -> db.createSet(owner1, "name", Map.of("a", "1")));
        assertCode(KeyVaultErrorCode.NOT_FOUND_OR_DENIED,
                () -> readWrite(db -> db.readSet(owner2, setId)));
        assertCode(KeyVaultErrorCode.NOT_FOUND_OR_DENIED,
                () -> readWrite(db -> {
                    db.updateSet(owner2, setId, Map.of("a", "stolen"));
                    return null;
                }));
    }

    @Test
    void notFoundIsTyped() {
        UUID owner = UUID.randomUUID();
        assertCode(KeyVaultErrorCode.NOT_FOUND_OR_DENIED,
                () -> readWrite(db -> db.readSet(owner, UUID.randomUUID())));
    }

    @Test
    void validationRejectsBlankAndOversizedInput() {
        UUID owner = UUID.randomUUID();

        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> db.createSet(owner, " ", Map.of())));
        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> db.createSet(owner, "name", Map.of(" ", "v"))));
        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> db.createSet(owner, "name",
                        Map.of("k".repeat(256), "v"))));

        Map<String, String> oversizedValue = new LinkedHashMap<>();
        oversizedValue.put("k", "v".repeat(KeyVaultLimits.MAX_VALUE_BYTES + 1));
        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> db.createSet(owner, "name", oversizedValue)));

        Map<String, String> tooManyEntries = new LinkedHashMap<>();
        for (int i = 0; i <= KeyVaultLimits.MAX_ENTRIES; i++) {
            tooManyEntries.put("k" + i, "v");
        }
        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> db.createSet(owner, "name", tooManyEntries)));

        UUID setId = readWrite(db -> db.createSet(owner, "valid", Map.of("k", "v")));
        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> db.createSet(null, "name", Map.of())));
        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> db.readSet(null, setId)));
        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> db.readSet(owner, null)));
        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> {
                    db.updateSet(owner, null, Map.of());
                    return null;
                }));
    }

    @Test
    void pagedListingUsesMetadataOnly() {
        UUID owner = UUID.randomUUID();
        UUID set1 = readWrite(db -> db.createSet(owner, "n1", Map.of("secret", "one")));
        UUID set2 = readWrite(db -> db.createSet(owner, "n2", Map.of("secret", "two")));
        UUID set3 = readWrite(db -> db.createSet(owner, "n3", Map.of("secret", "three")));

        // Deterministic creation order, independent of clock granularity.
        updateCreatedAt(set1, 1_000L);
        updateCreatedAt(set2, 2_000L);
        updateCreatedAt(set3, 3_000L);

        assertEquals(List.of("n3", "n2", "n1"),
                names(readWrite(db -> db.listSets(owner, 0, KeyVaultLimits.MAX_PAGE_SIZE))));

        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        List<SecretSetInfo> firstPage = readWrite(db -> db.listSets(owner, 0, 2));
        assertEquals(List.of("n3", "n2"), names(firstPage));
        assertEquals(2, firstPage.size());
        assertEquals(0L, statistics.getEntityLoadCount(),
                "metadata listing must not load SecretSetEntity (and therefore not the blob)");

        List<SecretSetInfo> secondPage = readWrite(db -> db.listSets(owner, 2, 1));
        assertEquals(List.of("n1"), names(secondPage));
        assertEquals(set1, secondPage.get(0).id());

        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> db.listSets(owner, 0, 0)));
        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> db.listSets(owner, 0, KeyVaultLimits.MAX_PAGE_SIZE + 1)));
        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> db.listSets(owner, -1, 1)));
    }

    @Test
    void nameLimitIsByteBased() {
        UUID owner = UUID.randomUUID();

        String ascii255 = "a".repeat(KeyVaultLimits.MAX_NAME_BYTES);
        assertEquals(255, ascii255.length());
        UUID setId = readWrite(db -> db.createSet(owner, ascii255, Map.of("k", "v")));
        assertTrue(setId != null);

        String ascii256 = "a".repeat(KeyVaultLimits.MAX_NAME_BYTES + 1);
        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> db.createSet(owner, ascii256, Map.of())));

        // 128 characters but 256 UTF-8 bytes: rejected even though length() <= 255.
        String multiByte = "é".repeat(128);
        assertEquals(128, multiByte.length());
        assertEquals(256, multiByte.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        assertCode(KeyVaultErrorCode.VALIDATION,
                () -> readWrite(db -> db.createSet(owner, multiByte, Map.of())));
    }

    @Test
    void rotationReencryptsAndIsIdempotent() {
        keyProvider.set(1, PREVIOUS_KEY, null);
        UUID owner = UUID.randomUUID();
        UUID setId = readWrite(db -> db.createSet(owner, "name", Map.of("a", "1")));
        assertEquals(1, storedKeyVersion(setId));

        keyProvider.set(2, CURRENT_KEY, PREVIOUS_KEY);
        int firstRotation = readWrite(db -> db.rotateSet(owner, setId));
        assertEquals(1, firstRotation);
        assertEquals(2, storedKeyVersion(setId));
        assertEquals(Map.of("a", "1"), readWrite(db -> db.readSet(owner, setId)));

        // Already on the current version: no rewrite.
        int secondRotation = readWrite(db -> db.rotateSet(owner, setId));
        assertEquals(0, secondRotation);

        // Reading still works once the previous key is gone.
        keyProvider.set(2, CURRENT_KEY, null);
        assertEquals(Map.of("a", "1"), readWrite(db -> db.readSet(owner, setId)));
    }

    @Test
    void rotatesAllOwnerSetsInOneTransaction() {
        keyProvider.set(1, PREVIOUS_KEY, null);
        UUID owner = UUID.randomUUID();
        UUID otherOwner = UUID.randomUUID();
        UUID set1 = readWrite(db -> db.createSet(owner, "n1", Map.of("a", "1")));
        UUID set2 = readWrite(db -> db.createSet(owner, "n2", Map.of("b", "2")));
        UUID set3 = readWrite(db -> db.createSet(owner, "n3", Map.of("c", "3")));
        UUID otherSet = readWrite(db -> db.createSet(otherOwner, "n4", Map.of("d", "4")));

        keyProvider.set(2, CURRENT_KEY, PREVIOUS_KEY);
        long needingRotation = readWrite(db -> db.countSetsNeedingRotation(owner));
        long otherNeedingRotation = readWrite(db -> db.countSetsNeedingRotation(otherOwner));
        assertEquals(3L, needingRotation);
        assertEquals(1L, otherNeedingRotation);

        int rotated = readWrite(db -> db.rotateOwnerSets(owner));
        long remaining = readWrite(db -> db.countSetsNeedingRotation(owner));
        long otherRemaining = readWrite(db -> db.countSetsNeedingRotation(otherOwner));
        assertEquals(3, rotated);
        assertEquals(0L, remaining);
        assertEquals(1L, otherRemaining);
        assertEquals(2, storedKeyVersion(set1));
        assertEquals(2, storedKeyVersion(set2));
        assertEquals(2, storedKeyVersion(set3));
        assertEquals(1, storedKeyVersion(otherSet));
        assertEquals(Map.of("b", "2"), readWrite(db -> db.readSet(owner, set2)));
    }

    @Test
    void rotationSweepHandlesMoreThanOneHundredSets() {
        keyProvider.set(1, PREVIOUS_KEY, null);
        UUID owner = UUID.randomUUID();
        readWrite(db -> {
            for (int i = 0; i < 101; i++) {
                db.createSet(owner, "n" + i, Map.of("k", "v"));
            }
            return null;
        });

        keyProvider.set(2, CURRENT_KEY, PREVIOUS_KEY);
        int rotated = readWrite(db -> db.rotateOwnerSets(owner));
        long remaining = readWrite(db -> db.countSetsNeedingRotation(owner));
        assertEquals(101, rotated);
        assertEquals(0L, remaining);
    }

    @Test
    void rotationReportsMissingOldKey() {
        keyProvider.set(1, PREVIOUS_KEY, null);
        UUID owner = UUID.randomUUID();
        UUID setId = readWrite(db -> db.createSet(owner, "name", Map.of("a", "1")));

        keyProvider.set(2, CURRENT_KEY, null);
        assertCode(KeyVaultErrorCode.KEY_VERSION_UNSUPPORTED,
                () -> readWrite(db -> db.rotateSet(owner, setId)));
    }

    @Test
    void aadBindsCiphertextToOwner() {
        UUID owner = UUID.randomUUID();
        UUID otherOwner = UUID.randomUUID();
        UUID setId = readWrite(db -> db.createSet(owner, "name", Map.of("a", "1")));

        // Move the row to another owner behind the API's back. The owner-scoped
        // predicate now matches, so only the AAD check can reject the read.
        updateOwner(setId, otherOwner);

        assertCode(KeyVaultErrorCode.UNREADABLE,
                () -> readWrite(db -> db.readSet(otherOwner, setId)));
        assertCode(KeyVaultErrorCode.NOT_FOUND_OR_DENIED,
                () -> readWrite(db -> db.readSet(owner, setId)));
    }

    @Test
    void aadBindsCiphertextToName() {
        UUID owner = UUID.randomUUID();
        UUID setId = readWrite(db -> db.createSet(owner, "original-name", Map.of("a", "1")));

        // Only the name column changes. Owner, set and key version are untouched,
        // so only the name component of the AAD can reject the read.
        updateName(setId, "tampered-name");

        assertCode(KeyVaultErrorCode.UNREADABLE,
                () -> readWrite(db -> db.readSet(owner, setId)));
    }

    @Test
    void keyFingerprintMismatchIsRejectedOnReadAndRotation() {
        UUID owner = UUID.randomUUID();
        UUID setId = readWrite(db -> db.createSet(owner, "name", Map.of("a", "1")));
        assertEquals(2, storedKeyVersion(setId));
        assertNotNull(storedKeyFingerprint(setId));

        // Same version number, different key material: the row-level fingerprint
        // no longer matches the configured key.
        keyProvider.set(2, PREVIOUS_KEY, null);

        assertCode(KeyVaultErrorCode.KEY_MISMATCH,
                () -> readWrite(db -> db.readSet(owner, setId)));
        assertCode(KeyVaultErrorCode.KEY_MISMATCH,
                () -> readWrite(db -> db.rotateSet(owner, setId)));
    }

    @Test
    void providerWithoutFingerprintsStillWorks() {
        keyProvider = new MutableKeyProvider(2, CURRENT_KEY, PREVIOUS_KEY, false);
        UUID owner = UUID.randomUUID();
        UUID setId = readWrite(db -> db.createSet(owner, "name", Map.of("a", "1")));

        assertNull(storedKeyFingerprint(setId));
        assertEquals(Map.of("a", "1"), readWrite(db -> db.readSet(owner, setId)));
    }

    private <T> T readWrite(Function<KeyVaultDb, T> operation) {
        EntityManager entityManager = entityManagerFactory.createEntityManager();
        EntityTransaction transaction = entityManager.getTransaction();
        transaction.begin();
        try {
            T result = operation.apply(new JpaKeyVaultDb(entityManager, keyProvider));
            transaction.commit();
            return result;
        } catch (RuntimeException e) {
            if (transaction.isActive()) {
                transaction.rollback();
            }
            throw e;
        } finally {
            entityManager.close();
        }
    }

    private static KeyVaultDbException assertCode(KeyVaultErrorCode expected, Executable operation) {
        KeyVaultDbException exception = assertThrows(KeyVaultDbException.class, operation);
        assertEquals(expected, exception.code(),
                "unexpected error code for message: " + exception.getMessage());
        return exception;
    }

    private static List<String> names(List<SecretSetInfo> sets) {
        return sets.stream().map(SecretSetInfo::name).toList();
    }

    private int storedKeyVersion(UUID setId) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "select key_version from " + tableName.tableName() + " where id = ?")) {
            statement.setString(1, setId.toString());
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next(), "missing row " + setId);
                return result.getInt(1);
            }
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
    }

    private String storedKeyFingerprint(UUID setId) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "select key_fingerprint from " + tableName.tableName() + " where id = ?")) {
            statement.setString(1, setId.toString());
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next(), "missing row " + setId);
                return result.getString(1);
            }
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
    }

    private void updateOwner(UUID setId, UUID ownerId) {
        execute("update " + tableName.tableName() + " set owner_id = ? where id = ?",
                ownerId.toString(), setId.toString());
    }

    private void updateName(UUID setId, String name) {
        execute("update " + tableName.tableName() + " set name = ? where id = ?",
                name, setId.toString());
    }

    private void updateCreatedAt(UUID setId, long epochMicros) {
        execute("update " + tableName.tableName() + " set created_at = ? where id = ?",
                epochMicros, setId.toString());
    }

    private void execute(String sql, Object... parameters) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            assertEquals(1, statement.executeUpdate(), "expected one updated row");
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
    }

    /** Test key provider whose key material can be swapped between operations. */
    private static final class MutableKeyProvider implements KeyProvider {

        private int currentVersion;
        private Aead current;
        private Aead previous;
        private final boolean exposeFingerprints;
        private final Map<Integer, String> fingerprints = new LinkedHashMap<>();

        private MutableKeyProvider(int currentVersion, byte[] currentKey, byte[] previousKey) {
            this(currentVersion, currentKey, previousKey, true);
        }

        private MutableKeyProvider(int currentVersion, byte[] currentKey, byte[] previousKey,
                                   boolean exposeFingerprints) {
            this.exposeFingerprints = exposeFingerprints;
            set(currentVersion, currentKey, previousKey);
        }

        void set(int currentVersion, byte[] currentKey, byte[] previousKey) {
            this.currentVersion = currentVersion;
            this.current = aead(currentKey);
            this.previous = previousKey == null ? null : aead(previousKey);
            fingerprints.clear();
            if (exposeFingerprints) {
                fingerprints.put(currentVersion, fingerprint(currentKey));
                if (previousKey != null) {
                    fingerprints.put(currentVersion - 1, fingerprint(previousKey));
                }
            }
        }

        @Override
        public Aead current() {
            return current;
        }

        @Override
        public Aead previous() {
            return previous;
        }

        @Override
        public int currentVersion() {
            return currentVersion;
        }

        @Override
        public Optional<String> fingerprint(int version) {
            return Optional.ofNullable(fingerprints.get(version));
        }

        private static Aead aead(byte[] raw) {
            try {
                return new AesGcmJce(raw.clone());
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }

        private static String fingerprint(byte[] raw) {
            try {
                return java.util.HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(raw));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
