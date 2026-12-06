package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyProvider;
import com.dbsealedsets.keyvaultdb.KeyVaultDb;
import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import com.dbsealedsets.keyvaultdb.KeyVaultLimits;
import com.dbsealedsets.keyvaultdb.SecretSetInfo;
import com.dbsealedsets.keyvaultdb.UuidV7;
import com.google.crypto.tink.Aead;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Typed;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.TypedQuery;
import jakarta.transaction.Transactional;

import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * JPA/Hibernate implementation of {@link KeyVaultDb}.
 *
 * <p>Every public method is {@link Transactional} with the default
 * {@code REQUIRED} propagation: when a caller transaction is active the library
 * joins it, otherwise the call starts and commits its own transaction. Several
 * calls can therefore be grouped atomically by the caller.
 *
 * <p>Writes take a pessimistic row lock on an owner-scoped query, so no lock is
 * ever taken on a row owned by somebody else. The entity uses
 * {@link jakarta.persistence.Version} as a second line of defence against
 * concurrent updates.
 */
@ApplicationScoped
@Typed(JpaKeyVaultDb.class)
public class JpaKeyVaultDb implements KeyVaultDb {

    private static final String NOT_FOUND =
            "Secret set not found or access denied";
    private static final String UNREADABLE =
            "Stored secret set cannot be decrypted";
    private static final String KEY_VERSION_UNSUPPORTED =
            "Stored key version is no longer supported";
    private static final String KEY_MISMATCH =
            "Stored key does not match the configured key for this version";
    private static final String ENCRYPTION_FAILED =
            "Secret set cannot be encrypted";
    private static final String CONFLICT =
            "Secret set was modified concurrently";

    private static final String SELECT_OWNED =
            "select s from SecretSetEntity s where s.id = :id and s.ownerId = :ownerId";
    private static final String SELECT_METADATA =
            "select s.id, s.name, s.keyVersion, s.createdAt, s.updatedAt"
                    + " from SecretSetEntity s where s.ownerId = :ownerId"
                    + " order by s.createdAt desc, s.id desc";

    @Inject
    EntityManager entityManager;

    @Inject
    KeyProvider keyProvider;

    public JpaKeyVaultDb() {
    }

    public JpaKeyVaultDb(EntityManager entityManager, KeyProvider keyProvider) {
        this.entityManager = entityManager;
        this.keyProvider = keyProvider;
    }

    @Override
    @Transactional
    public UUID createSet(UUID ownerId, String name, Map<String, String> secrets) {
        KeyVaultValidation.requireOwner(ownerId);
        KeyVaultValidation.requireName(name);
        KeyVaultValidation.requireSecrets(secrets);

        KeySnapshot snapshot = snapshot();
        UUID setId = UuidV7.generate();
        SecretSetEntity entity = new SecretSetEntity();
        entity.setId(setId);
        entity.setOwnerId(ownerId);
        entity.setName(name);
        entity.setKeyVersion(snapshot.version());
        entity.setKeyFingerprint(snapshot.fingerprint());
        entity.setEncryptedBlob(encrypt(ownerId, setId, name, snapshot.version(),
                secrets, snapshot.aead()));
        persist(entity);
        flush();
        return setId;
    }

    @Override
    @Transactional
    public Map<String, String> readSet(UUID ownerId, UUID setId) {
        KeyVaultValidation.requireOwner(ownerId);
        KeyVaultValidation.requireSetId(setId);

        SecretSetEntity entity = findOwned(ownerId, setId);
        verifyFingerprint(entity);
        return decrypt(ownerId, setId, entity.getName(), entity.getKeyVersion(),
                entity.getEncryptedBlob());
    }

    @Override
    @Transactional
    public void updateSet(UUID ownerId, UUID setId, Map<String, String> secrets) {
        KeyVaultValidation.requireOwner(ownerId);
        KeyVaultValidation.requireSetId(setId);
        KeyVaultValidation.requireSecrets(secrets);

        KeySnapshot snapshot = snapshot();
        SecretSetEntity entity = lockOwned(ownerId, setId);
        entity.setEncryptedBlob(encrypt(ownerId, setId, entity.getName(), snapshot.version(),
                secrets, snapshot.aead()));
        entity.setKeyVersion(snapshot.version());
        entity.setKeyFingerprint(snapshot.fingerprint());
        flush();
    }

    @Override
    @Transactional
    public void updateEntry(UUID ownerId, UUID setId, String key, String value) {
        KeyVaultValidation.requireOwner(ownerId);
        KeyVaultValidation.requireSetId(setId);
        KeyVaultValidation.requireKey(key);
        KeyVaultValidation.requireValueSize(value);

        KeySnapshot snapshot = snapshot();
        SecretSetEntity entity = lockOwned(ownerId, setId);
        verifyFingerprint(entity);
        Map<String, String> secrets = new LinkedHashMap<>(
                decrypt(ownerId, setId, entity.getName(), entity.getKeyVersion(),
                        entity.getEncryptedBlob()));
        secrets.put(key, value);
        entity.setEncryptedBlob(encrypt(ownerId, setId, entity.getName(), snapshot.version(),
                secrets, snapshot.aead()));
        entity.setKeyVersion(snapshot.version());
        entity.setKeyFingerprint(snapshot.fingerprint());
        flush();
    }

    @Override
    @Transactional
    public void deleteEntry(UUID ownerId, UUID setId, String key) {
        KeyVaultValidation.requireOwner(ownerId);
        KeyVaultValidation.requireSetId(setId);
        KeyVaultValidation.requireKey(key);

        KeySnapshot snapshot = snapshot();
        SecretSetEntity entity = lockOwned(ownerId, setId);
        verifyFingerprint(entity);
        Map<String, String> secrets = new LinkedHashMap<>(
                decrypt(ownerId, setId, entity.getName(), entity.getKeyVersion(),
                        entity.getEncryptedBlob()));
        if (secrets.remove(key) == null) {
            return;
        }
        entity.setEncryptedBlob(encrypt(ownerId, setId, entity.getName(), snapshot.version(),
                secrets, snapshot.aead()));
        entity.setKeyVersion(snapshot.version());
        entity.setKeyFingerprint(snapshot.fingerprint());
        flush();
    }

    @Override
    @Transactional
    public void deleteSet(UUID ownerId, UUID setId) {
        KeyVaultValidation.requireOwner(ownerId);
        KeyVaultValidation.requireSetId(setId);

        SecretSetEntity entity = lockOwned(ownerId, setId);
        remove(entity);
        flush();
    }

    @Override
    @Transactional
    public List<SecretSetInfo> listSets(UUID ownerId) {
        KeyVaultValidation.requireOwner(ownerId);
        return metadata(ownerId, null, null);
    }

    @Override
    @Transactional
    public List<SecretSetInfo> listSets(UUID ownerId, int offset, int limit) {
        KeyVaultValidation.requireOwner(ownerId);
        if (offset < 0 || limit < 1 || limit > KeyVaultLimits.MAX_PAGE_SIZE) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION,
                    "Offset must be >= 0 and limit must be between 1 and "
                            + KeyVaultLimits.MAX_PAGE_SIZE);
        }
        return metadata(ownerId, offset, limit);
    }

    @Override
    @Transactional
    public long countSets(UUID ownerId) {
        KeyVaultValidation.requireOwner(ownerId);
        return persistence("Failed to count secret sets", () -> {
            TypedQuery<Long> query = entityManager.createQuery(
                    "select count(s) from SecretSetEntity s where s.ownerId = :ownerId",
                    Long.class);
            query.setParameter("ownerId", ownerId);
            return query.getSingleResult();
        });
    }

    @Override
    @Transactional
    public int rotateSet(UUID ownerId, UUID setId) {
        KeyVaultValidation.requireOwner(ownerId);
        KeyVaultValidation.requireSetId(setId);

        KeySnapshot snapshot = snapshot();
        SecretSetEntity entity = lockOwned(ownerId, setId);
        if (!rotateLocked(ownerId, setId, snapshot, entity)) {
            return 0;
        }
        flush();
        return 1;
    }

    /**
     * Rotates every outdated set of one owner in the caller's transaction.
     * Each rotated row is flushed and detached individually; this method never
     * clears the persistence context, so unrelated managed entities survive.
     * Rows deleted or moved to another owner between the id query and the lock
     * are skipped instead of aborting the sweep.
     */
    @Override
    @Transactional
    public int rotateOwnerSets(UUID ownerId) {
        KeyVaultValidation.requireOwner(ownerId);

        KeySnapshot snapshot = snapshot();
        List<UUID> ids = persistence("Failed to select sets needing rotation", () -> {
            TypedQuery<UUID> query = entityManager.createQuery(
                    "select s.id from SecretSetEntity s"
                            + " where s.ownerId = :ownerId and s.keyVersion <> :currentVersion"
                            + " order by s.createdAt asc, s.id asc",
                    UUID.class);
            query.setParameter("ownerId", ownerId);
            query.setParameter("currentVersion", snapshot.version());
            return query.getResultList();
        });

        int rotated = 0;
        for (UUID setId : ids) {
            SecretSetEntity entity = lockOwnedOrNull(ownerId, setId);
            if (entity == null) {
                continue;
            }
            if (rotateLocked(ownerId, setId, snapshot, entity)) {
                flush();
                entityManager.detach(entity);
                rotated++;
            }
        }
        return rotated;
    }

    @Override
    @Transactional
    public long countSetsNeedingRotation(UUID ownerId) {
        KeyVaultValidation.requireOwner(ownerId);
        int currentVersion = keyProvider.currentVersion();
        return persistence("Failed to count sets needing rotation", () -> {
            TypedQuery<Long> query = entityManager.createQuery(
                    "select count(s) from SecretSetEntity s"
                            + " where s.ownerId = :ownerId and s.keyVersion <> :currentVersion",
                    Long.class);
            query.setParameter("ownerId", ownerId);
            query.setParameter("currentVersion", currentVersion);
            return query.getSingleResult();
        });
    }

    /** Loads one owner-scoped row without taking a lock. */
    private SecretSetEntity findOwned(UUID ownerId, UUID setId) {
        return persistence("Failed to read secret set", () -> {
            TypedQuery<SecretSetEntity> query = entityManager.createQuery(
                    SELECT_OWNED, SecretSetEntity.class);
            query.setParameter("id", setId);
            query.setParameter("ownerId", ownerId);
            List<SecretSetEntity> result = query.getResultList();
            if (result.isEmpty()) {
                throw notFound();
            }
            return result.get(0);
        });
    }

    /**
     * Locks one row through an owner-scoped query. The predicate is applied by
     * the database, so no lock is ever taken on a row owned by somebody else.
     */
    private SecretSetEntity lockOwned(UUID ownerId, UUID setId) {
        SecretSetEntity entity = lockOwnedOrNull(ownerId, setId);
        if (entity == null) {
            throw notFound();
        }
        return entity;
    }

    /**
     * Like {@link #lockOwned(UUID, UUID)} but returns {@code null} when the
     * owner-scoped row no longer exists (deleted or moved since the id query).
     */
    private SecretSetEntity lockOwnedOrNull(UUID ownerId, UUID setId) {
        return persistence("Failed to lock secret set", () -> {
            TypedQuery<SecretSetEntity> query = entityManager.createQuery(
                    SELECT_OWNED, SecretSetEntity.class);
            query.setParameter("id", setId);
            query.setParameter("ownerId", ownerId);
            query.setLockMode(LockModeType.PESSIMISTIC_WRITE);
            query.setHint("jakarta.persistence.lock.timeout",
                    KeyVaultLimits.DEFAULT_LOCK_TIMEOUT_MS);
            List<SecretSetEntity> result = query.getResultList();
            return result.isEmpty() ? null : result.get(0);
        });
    }

    /**
     * Re-encrypts the given attached entity when needed. Returns {@code false}
     * when the entity is already on the snapshot's key version.
     */
    private boolean rotateLocked(UUID ownerId, UUID setId, KeySnapshot snapshot,
                                 SecretSetEntity entity) {
        verifyFingerprint(entity);
        if (entity.getKeyVersion() == snapshot.version()) {
            return false;
        }
        Map<String, String> secrets = decrypt(
                ownerId, setId, entity.getName(), entity.getKeyVersion(),
                entity.getEncryptedBlob());
        entity.setEncryptedBlob(encrypt(ownerId, setId, entity.getName(), snapshot.version(),
                secrets, snapshot.aead()));
        entity.setKeyVersion(snapshot.version());
        entity.setKeyFingerprint(snapshot.fingerprint());
        return true;
    }

    /**
     * Rejects a row whose stored key fingerprint no longer matches the key the
     * provider exposes for that version. A null fingerprint (provider without
     * identity, or an older row) skips the check.
     */
    private void verifyFingerprint(SecretSetEntity entity) {
        String stored = entity.getKeyFingerprint();
        if (stored == null) {
            return;
        }
        Optional<String> current = keyProvider.fingerprint(entity.getKeyVersion());
        if (current.isPresent() && !stored.equals(current.get())) {
            throw new KeyVaultDbException(KeyVaultErrorCode.KEY_MISMATCH, KEY_MISMATCH);
        }
    }

    /** Metadata projection: never selects {@code encrypted_blob}. */
    private List<SecretSetInfo> metadata(UUID ownerId, Integer offset, Integer limit) {
        return persistence("Failed to list secret sets", () -> {
            TypedQuery<Object[]> query = entityManager.createQuery(
                    SELECT_METADATA, Object[].class);
            query.setParameter("ownerId", ownerId);
            if (offset != null) {
                query.setFirstResult(offset);
            }
            if (limit != null) {
                query.setMaxResults(limit);
            }
            List<Object[]> rows = query.getResultList();
            List<SecretSetInfo> sets = new ArrayList<>(rows.size());
            for (Object[] row : rows) {
                sets.add(new SecretSetInfo(
                        (UUID) row[0],
                        (String) row[1],
                        ((Number) row[2]).intValue(),
                        toOffsetDateTime((Instant) row[3]),
                        toOffsetDateTime((Instant) row[4])));
            }
            return sets;
        });
    }

    private void persist(SecretSetEntity entity) {
        persistence("Failed to persist secret set", () -> {
            entityManager.persist(entity);
            return null;
        });
    }

    private void remove(SecretSetEntity entity) {
        persistence("Failed to delete secret set", () -> {
            entityManager.remove(entity);
            return null;
        });
    }

    private void flush() {
        persistence("Failed to flush secret set", () -> {
            entityManager.flush();
            return null;
        });
    }

    /**
     * Runs one persistence operation, translating JPA failures into stable
     * library errors. A {@link KeyVaultDbException} always passes through.
     */
    static <T> T persistence(String message, Supplier<T> operation) {
        try {
            return operation.get();
        } catch (KeyVaultDbException e) {
            throw e;
        } catch (PersistenceException e) {
            if (hasOptimisticLock(e)) {
                throw new KeyVaultDbException(KeyVaultErrorCode.CONFLICT, CONFLICT, e);
            }
            throw new KeyVaultDbException(KeyVaultErrorCode.TRANSIENT, message, e);
        }
    }

    private static boolean hasOptimisticLock(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof OptimisticLockException) {
                return true;
            }
            Throwable cause = current.getCause();
            if (cause == current) {
                return false;
            }
            current = cause;
        }
        return false;
    }

    /**
     * Captures the current key version and its AEAD exactly once, so the
     * version recorded on a row always matches the key that encrypted it.
     */
    private KeySnapshot snapshot() {
        int version = keyProvider.currentVersion();
        Aead aead = keyProvider.keyFor(version);
        if (aead == null) {
            throw new KeyVaultDbException(KeyVaultErrorCode.INTERNAL,
                    "No encryption key is configured for the current version");
        }
        return new KeySnapshot(version, aead,
                keyProvider.fingerprint(version).orElse(null));
    }

    private String encrypt(UUID ownerId, UUID setId, String name, int keyVersion,
                           Map<String, String> secrets, Aead aead) {
        byte[] plain = SecretCodec.encode(secrets);
        try {
            byte[] blob = aead.encrypt(plain,
                    SecretCodec.aad(ownerId, setId, name, keyVersion));
            return Base64.getEncoder().encodeToString(blob);
        } catch (GeneralSecurityException e) {
            throw new KeyVaultDbException(KeyVaultErrorCode.INTERNAL, ENCRYPTION_FAILED, e);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private Map<String, String> decrypt(UUID ownerId, UUID setId, String name,
                                        int keyVersion, String encryptedBlob) {
        if (encryptedBlob == null
                || encryptedBlob.length() > KeyVaultLimits.MAX_BASE64_CHARS) {
            throw new KeyVaultDbException(KeyVaultErrorCode.UNREADABLE, UNREADABLE);
        }
        byte[] blob;
        try {
            blob = Base64.getDecoder().decode(encryptedBlob);
        } catch (IllegalArgumentException e) {
            throw new KeyVaultDbException(KeyVaultErrorCode.UNREADABLE, UNREADABLE, e);
        }
        Aead aead = keyProvider.keyFor(keyVersion);
        if (aead == null) {
            throw new KeyVaultDbException(KeyVaultErrorCode.KEY_VERSION_UNSUPPORTED,
                    KEY_VERSION_UNSUPPORTED);
        }
        byte[] plain;
        try {
            plain = aead.decrypt(blob, SecretCodec.aad(ownerId, setId, name, keyVersion));
        } catch (GeneralSecurityException e) {
            throw new KeyVaultDbException(KeyVaultErrorCode.UNREADABLE, UNREADABLE, e);
        }
        try {
            return SecretCodec.decode(plain);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private static KeyVaultDbException notFound() {
        return new KeyVaultDbException(KeyVaultErrorCode.NOT_FOUND_OR_DENIED, NOT_FOUND);
    }

    private static OffsetDateTime toOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private record KeySnapshot(int version, Aead aead, String fingerprint) {
    }
}
