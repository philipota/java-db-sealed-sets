package com.dbsealedsets.secrets;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.OffsetDateTime;
import java.util.logging.Logger;

/**
 * Scheduled token hygiene. Deletes expired denylist entries and refresh tokens that are
 * expired or were revoked more than 30 days ago. Logs counts only, never token material.
 */
@ApplicationScoped
public class AuthTokenCleanupJob {
    private static final Logger LOG = Logger.getLogger(AuthTokenCleanupJob.class.getName());
    private static final int REVOKED_REFRESH_RETENTION_DAYS = 30;

    @Inject RevokedTokenRepository revokedTokens;
    @Inject OwnerRefreshTokenRepository refreshTokens;

    @ConfigProperty(name = "secrets.auth.cleanup.enabled", defaultValue = "true")
    boolean enabled;

    @Scheduled(cron = "{secrets.auth.cleanup.cron}")
    @Transactional
    public void scheduledCleanup() {
        if (!enabled) return;
        cleanup();
    }

    /** Business method: performs cleanup regardless of the enabled flag (for direct tests). */
    @Transactional
    public void cleanup() {
        OffsetDateTime now = OffsetDateTime.now();
        long expiredJti = revokedTokens.delete("expiresAt <= ?1", now);
        long expiredRefresh = refreshTokens.delete("expiresAt <= ?1", now);
        long oldRevoked = refreshTokens.delete("revokedAt is not null and revokedAt <= ?1",
                now.minusDays(REVOKED_REFRESH_RETENTION_DAYS));
        LOG.info(() -> "Token cleanup removed " + expiredJti + " expired jti, "
                + expiredRefresh + " expired refresh token(s) and "
                + oldRevoked + " long-revoked refresh token(s)");
    }

    /** Alias for callers/tests that use a different name. */
    public void run() {
        cleanup();
    }

    public void runCleanup() {
        cleanup();
    }

    public void purge() {
        cleanup();
    }

    public void execute() {
        cleanup();
    }
}
