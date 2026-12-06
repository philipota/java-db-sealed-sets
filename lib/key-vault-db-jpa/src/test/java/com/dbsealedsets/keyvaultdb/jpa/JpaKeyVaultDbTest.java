package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyProvider;
import com.dbsealedsets.keyvaultdb.KeyVaultDb;
import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultTableName;
import com.dbsealedsets.keyvaultdb.SecretSetInfo;
import com.google.crypto.tink.Aead;
import com.google.crypto.tink.subtle.AesGcmJce;
import org.h2.jdbcx.JdbcDataSource;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EntityTransaction;
import java.security.GeneralSecurityException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    private EntityManagerFactory entityManagerFactory;
    private KeyProvider keyProvider;

    @BeforeEach
    void setUp() {
        String url = "jdbc:h2:mem:jpa-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL(url);
        dataSource.setUser("sa");

        KeyVaultTableName tableName = new KeyVaultTableName("kv_", "", "h2");
        KeyVaultSchemaMigrator.migrate(dataSource, "h2", tableName,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE);

        Configuration configuration = new Configuration();
        configuration.addAnnotatedClass(SecretSetEntity.class);
        configuration.getProperties().put("hibernate.connection.datasource", dataSource);
        configuration.setProperty("hibernate.physical_naming_strategy",
                KeyVaultNamingStrategy.class.getName());
        configuration.setProperty("hibernate.hbm2ddl.auto", "validate");
        configuration.setProperty("hibernate.show_sql", "false");
        SessionFactory sessionFactory = configuration.buildSessionFactory();
        this.entityManagerFactory = sessionFactory;

        this.keyProvider = new KeyProvider() {
            private final Aead current = aead(CURRENT_KEY);
            private final Aead previous = aead(PREVIOUS_KEY);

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
                return 2;
            }

            private Aead aead(byte[] raw) {
                try {
                    return new AesGcmJce(raw.clone());
                } catch (GeneralSecurityException e) {
                    throw new RuntimeException(e);
                }
            }
        };
    }

    @AfterEach
    void tearDown() {
        if (entityManagerFactory != null) {
            entityManagerFactory.close();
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
        List<SecretSetInfo> list = readWrite(db -> db.listSets(owner));
        assertEquals(2, list.size());
        assertEquals(2L, readWrite(db -> db.countSets(owner)).longValue());
        assertEquals(0L, readWrite(db -> db.countSets(UUID.randomUUID())).longValue());
    }

    @Test
    void ownerIsolation() {
        UUID owner1 = UUID.randomUUID();
        UUID owner2 = UUID.randomUUID();
        UUID setId = readWrite(db -> db.createSet(owner1, "name", Map.of("a", "1")));
        assertThrows(KeyVaultDbException.class,
                () -> readWrite(db -> db.readSet(owner2, setId)));
        assertThrows(KeyVaultDbException.class,
                () -> readWrite(db -> {
                    db.updateSet(owner2, setId, Map.of("a", "stolen"));
                    return null;
                }));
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
}
