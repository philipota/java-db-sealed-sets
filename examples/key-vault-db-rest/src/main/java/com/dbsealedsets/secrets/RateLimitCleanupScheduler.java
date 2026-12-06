package com.dbsealedsets.secrets;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.logging.Logger;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Periodic cleanup of expired rate-limit windows (older than one hour).
 */
@ApplicationScoped
public class RateLimitCleanupScheduler {
    private static final Logger LOG = Logger.getLogger(RateLimitCleanupScheduler.class.getName());

    @Inject RateLimitService rateLimitService;

    @ConfigProperty(name = "secrets.rate-limit.cleanup.enabled", defaultValue = "true")
    boolean enabled;

    @Scheduled(cron = "{secrets.rate-limit.cleanup.cron}")
    public void cleanup() {
        if (!enabled) return;
        long cutoff = (System.currentTimeMillis() / 1000L) - 3600L;
        long removed = rateLimitService.cleanup(cutoff);
        LOG.info(() -> "Rate limit cleanup removed " + removed + " expired window(s)");
    }
}
