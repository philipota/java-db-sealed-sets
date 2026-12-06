package com.dbsealedsets.secrets;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

import java.util.UUID;

/**
 * The transactional half of {@link OwnerProvisioner}. It lives in its own bean
 * so the {@code REQUIRES_NEW} boundary is a real CDI call rather than an
 * in-class self-invocation (which the transaction interceptor would bypass).
 */
@ApplicationScoped
public class OwnerInserter {

    @Inject EntityManager em;

    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public void insertIfAbsent(UUID ownerId) {
        if (em.find(Owner.class, ownerId) != null) {
            return;
        }
        Owner owner = new Owner();
        owner.id = ownerId;
        em.persist(owner);
        em.flush();
    }
}
