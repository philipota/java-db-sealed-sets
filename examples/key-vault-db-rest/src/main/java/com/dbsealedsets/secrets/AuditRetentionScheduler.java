package com.dbsealedsets.secrets;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.logging.Logger;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * In-process audit retention scheduler. Disabled by {@code secrets.audit.purge.enabled=false}.
 */
@ApplicationScoped
public class AuditRetentionScheduler {
    private static final Logger LOG = Logger.getLogger(AuditRetentionScheduler.class.getName());

    @Inject AuditRetentionService retention;

    @ConfigProperty(name = "secrets.audit.purge.enabled", defaultValue = "true")
    boolean enabled;

    @Scheduled(cron = "{secrets.audit.purge.cron}")
    public void purge() {
        if (!enabled) return;
        long deleted = retention.purgeNow("scheduled");
        LOG.info(() -> "Audit purge removed " + deleted + " row(s)");
    }

    /** Alias kept for callers/tests that expect the token-cleanup naming. */
    public void cleanup() {
        purge();
    }

    public void run() {
        purge();
    }
}
