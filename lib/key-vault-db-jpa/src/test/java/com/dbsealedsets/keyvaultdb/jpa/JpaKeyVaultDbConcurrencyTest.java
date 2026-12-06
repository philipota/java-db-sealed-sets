package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyProvider;
import com.dbsealedsets.keyvaultdb.KeyVaultDb;
import com.dbsealedsets.keyvaultdb.KeyVaultTableName;
import com.google.crypto.tink.Aead;
import com.google.crypto.tink.subtle.AesGcmJce;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.IntConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Concurrency tests across two independent {@link EntityManagerFactory}
 * instances that share one database.
 *
 * <p>The library is normally used through CDI, where its {@code @Transactional}
 * annotations drive the transaction. Here there is no container, so every
 * thread opens its own entity manager and manages its own transaction around
 * each library call. The tests therefore exercise the database row locks that
 * make concurrent calls safe, not the CDI transaction interceptor.
 */
class JpaKeyVaultDbConcurrencyTest {

    private static final int ITERATIONS = 25;

    private static final byte[] CURRENT_KEY = new byte[32];
    private static final byte[] PREVIOUS_KEY = new byte[32];

    static {
        for (int i = 0; i < CURRENT_KEY.length; i++) {
            CURRENT_KEY[i] = (byte) (i + 1);
            PREVIOUS_KEY[i] = (byte) (100 + i);
        }
    }

    private TestDatabase database;
    private DataSource dataSource1;
    private DataSource dataSource2;
    private KeyVaultTableName tableName;
    private EntityManagerFactory factory1;
    private EntityManagerFactory factory2;
    private EntityManagerFactory[] factories;
    private MutableKeyProvider keyProvider;

    @BeforeEach
    void setUp() {
        this.database = new TestDatabase();
        this.dataSource1 = database.dataSource();
        this.dataSource2 = database.dataSource();
        this.tableName = new KeyVaultTableName(
                database.uniquePrefix() + "_", "", database.dbKind());
        database.applyNamingConfiguration();

        // The changelog is applied exactly once, through the first datasource.
        KeyVaultSchemaMigrator.migrate(dataSource1, database.dbKind(), tableName,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE);

        this.factory1 = entityManagerFactory(dataSource1);
        this.factory2 = entityManagerFactory(dataSource2);
        this.factories = new EntityManagerFactory[]{factory1, factory2};
        this.keyProvider = new MutableKeyProvider(2, CURRENT_KEY, PREVIOUS_KEY);
    }

    @AfterEach
    void tearDown() {
        if (factory1 != null) {
            factory1.close();
        }
        if (factory2 != null) {
            factory2.close();
        }
        if (database != null && dataSource1 != null && tableName != null) {
            database.cleanup(dataSource1, tableName);
            database.restoreNamingConfiguration();
        }
    }

    @Test
    void concurrentEntryUpdatesDoNotLoseEntries() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID setId = inTransaction(factory1,
                db -> db.createSet(owner, "concurrent", Map.of("seed", "kept")));

        runConcurrently(2, thread -> {
            String key = "thread-" + thread;
            for (int i = 0; i < ITERATIONS; i++) {
                final String value = Integer.toString(i);
                inTransaction(factories[thread], db -> {
                    db.updateEntry(owner, setId, key, value);
                    return null;
                });
            }
        });

        Map<String, String> content = inTransaction(factory1, db -> db.readSet(owner, setId));
        assertEquals("kept", content.get("seed"),
                "the seeded entry must not be lost to concurrent updates");
        assertNotNull(content.get("thread-0"));
        assertNotNull(content.get("thread-1"));
        assertEquals(Integer.toString(ITERATIONS - 1), content.get("thread-0"));
        assertEquals(Integer.toString(ITERATIONS - 1), content.get("thread-1"));
        assertEquals(3, content.size());
    }

    @Test
    void concurrentIncrementsAreNotLost() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID setId = inTransaction(factory1,
                db -> db.createSet(owner, "counter", Map.of("counter", "0")));

        runConcurrently(2, thread -> {
            for (int i = 0; i < ITERATIONS; i++) {
                inTransaction(factories[thread], db -> {
                    // The row is already on the current key version, so rotateSet
                    // takes the library's pessimistic row lock and performs no
                    // write. Holding that lock across the read and the update is
                    // what serialises the read-modify-write below.
                    assertEquals(0, db.rotateSet(owner, setId));
                    Map<String, String> current = db.readSet(owner, setId);
                    int value = Integer.parseInt(current.get("counter"));
                    db.updateEntry(owner, setId, "counter", Integer.toString(value + 1));
                    return null;
                });
            }
        });

        Map<String, String> content = inTransaction(factory1, db -> db.readSet(owner, setId));
        assertEquals(Integer.toString(2 * ITERATIONS), content.get("counter"),
                "every increment must be preserved");
    }

    @Test
    void writerAndRotatorDoNotLoseTheWriterUpdate() throws Exception {
        keyProvider.set(1, PREVIOUS_KEY, null);
        UUID owner = UUID.randomUUID();
        UUID setId = inTransaction(factory1,
                db -> db.createSet(owner, "rotate-race", Map.of("base", "v1")));
        assertEquals(1, storedKeyVersion(setId));

        keyProvider.set(2, CURRENT_KEY, PREVIOUS_KEY);
        runConcurrently(2, thread -> {
            inTransaction(factories[thread], db -> {
                if (thread == 0) {
                    db.updateEntry(owner, setId, "written-during-rotation", "kept");
                } else {
                    db.rotateSet(owner, setId);
                }
                return null;
            });
        });

        assertEquals(2, storedKeyVersion(setId),
                "the set must end on the current key version");
        // Only the version-2 key remains: the result must decrypt with it alone.
        keyProvider.set(2, CURRENT_KEY, null);
        Map<String, String> content = inTransaction(factory1, db -> db.readSet(owner, setId));
        assertEquals("kept", content.get("written-during-rotation"),
                "rotation must not overwrite the writer's update");
        assertEquals("v1", content.get("base"));
    }

    /**
     * Runs {@code task} on {@code threads} threads after a shared start. Any
     * failure is rethrown after every thread has finished so the assertion
     * that failed is preserved.
     */
    private static void runConcurrently(int threads, IntConsumer task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>(threads);
        try {
            for (int thread = 0; thread < threads; thread++) {
                final int index = thread;
                futures.add(pool.submit(() -> {
                    start.await();
                    task.accept(index);
                    return null;
                }));
            }
            start.countDown();
            Throwable failure = null;
            for (Future<?> future : futures) {
                try {
                    future.get(60, TimeUnit.SECONDS);
                } catch (ExecutionException e) {
                    if (failure == null) {
                        failure = e.getCause();
                    }
                }
            }
            if (failure != null) {
                throw new AssertionError(failure.getMessage(), failure);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private <T> T inTransaction(EntityManagerFactory factory, Function<KeyVaultDb, T> operation) {
        EntityManager entityManager = factory.createEntityManager();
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

    private static EntityManagerFactory entityManagerFactory(DataSource dataSource) {
        Configuration configuration = new Configuration();
        configuration.addAnnotatedClass(SecretSetEntity.class);
        configuration.getProperties().put("hibernate.connection.datasource", dataSource);
        configuration.setProperty("hibernate.physical_naming_strategy",
                KeyVaultNamingStrategy.class.getName());
        configuration.setProperty("hibernate.hbm2ddl.auto", "validate");
        configuration.setProperty("hibernate.show_sql", "false");
        return configuration.buildSessionFactory();
    }

    private int storedKeyVersion(UUID setId) {
        try (Connection connection = dataSource1.getConnection();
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

    /** Test key provider whose key material can be swapped between operations. */
    private static final class MutableKeyProvider implements KeyProvider {

        private volatile int currentVersion;
        private volatile Aead current;
        private volatile Aead previous;
        private volatile Map<Integer, String> fingerprints = Map.of();

        private MutableKeyProvider(int currentVersion, byte[] currentKey, byte[] previousKey) {
            set(currentVersion, currentKey, previousKey);
        }

        synchronized void set(int currentVersion, byte[] currentKey, byte[] previousKey) {
            Map<Integer, String> next = new LinkedHashMap<>();
            Aead nextCurrent = aead(currentKey);
            Aead nextPrevious = previousKey == null ? null : aead(previousKey);
            next.put(currentVersion, fingerprint(currentKey));
            if (previousKey != null) {
                next.put(currentVersion - 1, fingerprint(previousKey));
            }
            this.currentVersion = currentVersion;
            this.current = nextCurrent;
            this.previous = nextPrevious;
            this.fingerprints = Map.copyOf(next);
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
