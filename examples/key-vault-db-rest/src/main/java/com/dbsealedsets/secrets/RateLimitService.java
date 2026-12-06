package com.dbsealedsets.secrets;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import jakarta.transaction.Transactional;
import java.util.logging.Logger;

/**
 * Distributed fixed-window rate limiter backed by a database table shared across instances.
 * Fail-open on database errors: a rate limiter that is unavailable must not take the API down.
 *
 * <p>Persistence is JPA-only (see {@link RateLimitCounterStore} and
 * {@link RateLimitCounter}). It is not Key Vault storage; all secret-set access
 * goes through the Key Vault DB API/JPQL.</p>
 */
@ApplicationScoped
public class RateLimitService {
    private static final Logger LOG = Logger.getLogger(RateLimitService.class.getName());

    @Inject RateLimitCounterStore counterStore;

    @Inject EntityManager em;

    public boolean allow(String key, int max, long windowSeconds) {
        if (key == null || key.isBlank()) return true;
        if (max <= 0) return false;
        if (windowSeconds <= 0) windowSeconds = 60;
        long nowEpoch = System.currentTimeMillis() / 1000L;
        long windowStart = (nowEpoch / windowSeconds) * windowSeconds;

        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                switch (counterStore.tryAcquire(key, windowStart, max)) {
                    case GRANTED:
                        return true;
                    case DENIED:
                        return false;
                    case RETRY:
                        continue;
                }
            } catch (RateLimitCounterStore.ConcurrentInsertException lostRace) {
                // Lost the first-insert race; retry the conditional update.
            } catch (RuntimeException e) {
                LOG.warning("rate limit check failed, failing open: " + e.getClass().getSimpleName());
                return true;
            }
        }
        // Exhausted retries (heavy contention): fail open rather than block traffic.
        return true;
    }

    @Transactional
    public long cleanup(long olderThanEpochSeconds) {
        try {
            return em.createQuery("DELETE FROM RateLimitCounter c WHERE c.windowStart < :cutoff")
                    .setParameter("cutoff", olderThanEpochSeconds)
                    .executeUpdate();
        } catch (PersistenceException e) {
            LOG.warning("rate limit cleanup failed: " + e.getClass().getSimpleName());
            return 0L;
        }
    }
}
