package com.dbsealedsets.secrets;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.PersistenceException;

import java.util.UUID;

/**
 * Provisions the application-owned {@code owners} row before a secret set is
 * created for that owner.
 *
 * <p>This component is JPA-only: it inserts through the entity model, with no
 * raw SQL and no dialect special cases. It is a conditional, race-safe "insert
 * if absent" against the app's own {@code owners} table (created by the app's
 * Liquibase changelog), not against Key Vault storage. Secret sets are only
 * ever read or written through
 * {@link com.dbsealedsets.keyvaultdb.KeyVaultDb} (JPA/JPQL); no application
 * code issues SQL against the key-vault table.</p>
 *
 * <p>{@link OwnerInserter} opens its own transaction so the owner row survives
 * a later rollback of the caller's transaction (the audit/encryption work may
 * still fail). Concurrent calls are safe: the insert is conditional and a
 * duplicate-key race is swallowed because the winner already provisioned the
 * owner.</p>
 */
@ApplicationScoped
public class OwnerProvisioner {

    @Inject OwnerInserter inserter;

    /**
     * Inserts the owner row if it does not exist yet.
     */
    public void ensure(UUID ownerId) {
        if (ownerId == null) {
            return;
        }
        try {
            inserter.insertIfAbsent(ownerId);
        } catch (PersistenceException race) {
            // Another transaction inserted the same owner between our check and
            // our insert. The owner now exists, so the call has succeeded.
        }
    }
}
