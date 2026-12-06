package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyProvider;
import com.dbsealedsets.keyvaultdb.KeyVaultDb;
import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.SecretSetInfo;
import com.dbsealedsets.keyvaultdb.UuidV7;
import com.google.crypto.tink.Aead;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Typed;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import jakarta.transaction.Transactional;

import java.security.GeneralSecurityException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * JPA/Hibernate implementation of {@link KeyVaultDb}.
 *
 * <p>Every method assumes that a transaction is already active. In the Quarkus
 * extension the bean is {@link ApplicationScoped} and each public method is
 * {@link Transactional}, so callers get one transaction per operation. When the
 * class is used directly (tests, plain Java SE), the caller must open and commit
 * the JPA transaction.
 *
 * <p>Writes take a pessimistic row lock while reading the current blob, then rely
 * on the {@link jakarta.persistence.Version} column to detect stale entity state.
 * This serialises concurrent updates of the same set instead of losing entries.
 */
@ApplicationScoped
@Typed(JpaKeyVaultDb.class)
public class JpaKeyVaultDb implements KeyVaultDb {

    private static final String NOT_FOUND = "Secret set not found or access denied";
    private static final String UNREADABLE = "Stored secret set cannot be decrypted";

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
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(secrets, "secrets");

        UUID setId = UuidV7.generate();
        SecretSetEntity entity = new SecretSetEntity();
        entity.setId(setId);
        entity.setOwnerId(ownerId);
        entity.setName(name);
        entity.setKeyVersion(keyProvider.currentVersion());
        entity.setEncryptedBlob(encrypt(ownerId, setId, secrets));
        entityManager.persist(entity);
        entityManager.flush();
        return setId;
    }

    @Override
    @Transactional
    public Map<String, String> readSet(UUID ownerId, UUID setId) {
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(setId, "setId");

        SecretSetEntity entity = entityManager.find(SecretSetEntity.class, setId);
        if (entity == null || !ownerId.equals(entity.getOwnerId())) {
            throw new KeyVaultDbException(NOT_FOUND);
        }
        return decrypt(ownerId, setId, entity.getEncryptedBlob(), entity.getKeyVersion());
    }

    @Override
    @Transactional
    public void updateSet(UUID ownerId, UUID setId, Map<String, String> secrets) {
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(setId, "setId");
        Objects.requireNonNull(secrets, "secrets");

        SecretSetEntity entity = requireOwnedForWrite(ownerId, setId);
        entity.setEncryptedBlob(encrypt(ownerId, setId, secrets));
        entity.setKeyVersion(keyProvider.currentVersion());
        entityManager.flush();
    }

    @Override
    @Transactional
    public void updateEntry(UUID ownerId, UUID setId, String key, String value) {
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(setId, "setId");
        Objects.requireNonNull(key, "key");

        SecretSetEntity entity = requireOwnedForWrite(ownerId, setId);
        Map<String, String> secrets = new LinkedHashMap<>(
                decrypt(ownerId, setId, entity.getEncryptedBlob(), entity.getKeyVersion()));
        secrets.put(key, value);
        entity.setEncryptedBlob(encrypt(ownerId, setId, secrets));
        entity.setKeyVersion(keyProvider.currentVersion());
        entityManager.flush();
    }

    @Override
    @Transactional
    public void deleteEntry(UUID ownerId, UUID setId, String key) {
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(setId, "setId");
        Objects.requireNonNull(key, "key");

        SecretSetEntity entity = requireOwnedForWrite(ownerId, setId);
        Map<String, String> secrets = new LinkedHashMap<>(
                decrypt(ownerId, setId, entity.getEncryptedBlob(), entity.getKeyVersion()));
        if (secrets.remove(key) == null) {
            return;
        }
        entity.setEncryptedBlob(encrypt(ownerId, setId, secrets));
        entity.setKeyVersion(keyProvider.currentVersion());
        entityManager.flush();
    }

    @Override
    @Transactional
    public void deleteSet(UUID ownerId, UUID setId) {
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(setId, "setId");

        SecretSetEntity entity = requireOwnedForWrite(ownerId, setId);
        entityManager.remove(entity);
        entityManager.flush();
    }

    @Override
    @Transactional
    public List<SecretSetInfo> listSets(UUID ownerId) {
        Objects.requireNonNull(ownerId, "ownerId");

        TypedQuery<SecretSetEntity> query = entityManager.createQuery(
                "select s from SecretSetEntity s where s.ownerId = :ownerId"
                        + " order by s.createdAt desc",
                SecretSetEntity.class);
        query.setParameter("ownerId", ownerId);
        List<SecretSetInfo> sets = new ArrayList<>();
        for (SecretSetEntity entity : query.getResultList()) {
            sets.add(new SecretSetInfo(
                    entity.getId(),
                    entity.getName(),
                    entity.getKeyVersion(),
                    toOffsetDateTime(entity.getCreatedAt()),
                    toOffsetDateTime(entity.getUpdatedAt())));
        }
        return sets;
    }

    @Override
    @Transactional
    public long countSets(UUID ownerId) {
        Objects.requireNonNull(ownerId, "ownerId");

        TypedQuery<Long> query = entityManager.createQuery(
                "select count(s) from SecretSetEntity s where s.ownerId = :ownerId",
                Long.class);
        query.setParameter("ownerId", ownerId);
        return query.getSingleResult();
    }

    private SecretSetEntity requireOwnedForWrite(UUID ownerId, UUID setId) {
        SecretSetEntity entity = entityManager.find(
                SecretSetEntity.class, setId, LockModeType.PESSIMISTIC_WRITE);
        if (entity == null || !ownerId.equals(entity.getOwnerId())) {
            throw new KeyVaultDbException(NOT_FOUND);
        }
        return entity;
    }

    private String encrypt(UUID ownerId, UUID setId, Map<String, String> secrets) {
        byte[] plain = SecretCodec.encode(secrets);
        Aead aead = keyProvider.current();
        try {
            byte[] blob = aead.encrypt(plain, SecretCodec.aad(ownerId, setId));
            return Base64.getEncoder().encodeToString(blob);
        } catch (GeneralSecurityException e) {
            throw new KeyVaultDbException("Secret set cannot be encrypted", e);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private Map<String, String> decrypt(UUID ownerId, UUID setId,
                                        String encryptedBlob, int keyVersion) {
        byte[] blob;
        try {
            blob = Base64.getDecoder().decode(encryptedBlob);
        } catch (IllegalArgumentException e) {
            throw new KeyVaultDbException(UNREADABLE, e);
        }
        Aead aead = keyProvider.keyFor(keyVersion);
        if (aead == null) {
            throw new KeyVaultDbException("Stored key version is no longer supported");
        }
        byte[] plain;
        try {
            plain = aead.decrypt(blob, SecretCodec.aad(ownerId, setId));
        } catch (GeneralSecurityException e) {
            throw new KeyVaultDbException(UNREADABLE, e);
        }
        try {
            return SecretCodec.decode(plain);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private static OffsetDateTime toOffsetDateTime(java.time.Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
