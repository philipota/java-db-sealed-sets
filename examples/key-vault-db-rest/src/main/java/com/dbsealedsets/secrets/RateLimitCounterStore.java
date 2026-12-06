package com.dbsealedsets.secrets;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import jakarta.transaction.Transactional;

/**
 * Transactional persistence for the distributed fixed-window rate limiter.
 * Each call runs in its own transaction so the conditional increment and the
 * first-insert race are isolated from callers.
 */
@ApplicationScoped
public class RateLimitCounterStore {

    public enum Outcome {
        GRANTED,
        DENIED,
        RETRY
    }

    /** Thrown when a concurrent first-insert won the race; the transaction rolls back. */
    public static class ConcurrentInsertException extends RuntimeException {
        public ConcurrentInsertException(Throwable cause) {
            super(cause);
        }
    }

    @Inject EntityManager em;

    @Transactional
    public Outcome tryAcquire(String key, long windowStart, int max) {
        int updated = em.createQuery(
                        "UPDATE RateLimitCounter c SET c.requestCount = c.requestCount + 1 "
                                + "WHERE c.principal = :p AND c.windowStart = :w AND c.requestCount < :max")
                .setParameter("p", key)
                .setParameter("w", windowStart)
                .setParameter("max", max)
                .executeUpdate();
        if (updated == 1) {
            return Outcome.GRANTED;
        }

        // No increment happened: either the row exists at/over the limit, or it is missing.
        RateLimitCounter counter = em.find(RateLimitCounter.class, new RateLimitCounter.Key(key, windowStart));
        if (counter != null) {
            return Outcome.DENIED;
        }

        // Missing row: try to insert the first request for this window.
        RateLimitCounter newCounter = new RateLimitCounter();
        newCounter.principal = key;
        newCounter.windowStart = windowStart;
        newCounter.requestCount = 1;
        try {
            em.persist(newCounter);
            em.flush();
        } catch (PersistenceException lostRace) {
            throw new ConcurrentInsertException(lostRace);
        }
        return Outcome.GRANTED;
    }
}
