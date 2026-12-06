package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PersistenceException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PersistenceErrorTranslationTest {

    @Test
    void nestedOptimisticLockBecomesConflict() {
        PersistenceException failure = new PersistenceException(
                "wrapped", new OptimisticLockException("stale"));

        KeyVaultDbException translated = assertThrows(KeyVaultDbException.class,
                () -> JpaKeyVaultDb.persistence("operation failed", () -> {
                    throw failure;
                }));

        assertEquals(KeyVaultErrorCode.CONFLICT, translated.code());
        assertSame(failure, translated.getCause());
    }

    @Test
    void plainPersistenceExceptionBecomesTransient() {
        PersistenceException failure = new PersistenceException("connection lost");

        KeyVaultDbException translated = assertThrows(KeyVaultDbException.class,
                () -> JpaKeyVaultDb.persistence("operation failed", () -> {
                    throw failure;
                }));

        assertEquals(KeyVaultErrorCode.TRANSIENT, translated.code());
        assertSame(failure, translated.getCause());
    }

    @Test
    void existingKeyVaultExceptionIsRethrownUnchanged() {
        KeyVaultDbException original = new KeyVaultDbException(
                KeyVaultErrorCode.VALIDATION, "already typed");

        KeyVaultDbException translated = assertThrows(KeyVaultDbException.class,
                () -> JpaKeyVaultDb.persistence("operation failed", () -> {
                    throw original;
                }));

        assertSame(original, translated);
    }
}
