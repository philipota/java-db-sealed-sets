package com.dbsealedsets.secrets;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.Instant;
import java.util.Set;

/**
 * Shared audit-retention purge logic used by the manual admin endpoint, the in-process
 * scheduler and any other caller. The delete and the AUDIT_PURGED record happen in the
 * SAME transaction, so a purge is always auditable.
 */
@ApplicationScoped
public class AuditRetentionService {

    private static final Set<String> KNOWN_TRIGGERS = Set.of("scheduled", "manual", "cli");

    @Inject AuditLogRepository repo;
    @Inject AuditService audit;

    @Transactional
    public long purgeBefore(Instant cutoff, String trigger) {
        String normalized = normalizeTrigger(trigger);
        long deleted = repo.deleteOlderThan(cutoff);
        // Actor attribution is resolved by AuditService from the request context when
        // available (manual admin call); scheduled/CLI calls have no request context
        // and therefore resolve to the zero UUID.
        audit.record("AUDIT_PURGED", null, AuditActorContext.ZERO, null, null, true,
                "deleted=" + deleted + ",trigger=" + normalized);
        return deleted;
    }

    public long purgeNow(String trigger) {
        return purgeBefore(audit.retentionCutoff(), trigger);
    }

    private static String normalizeTrigger(String trigger) {
        if (trigger == null) return "unknown";
        String value = trigger.trim().toLowerCase();
        return KNOWN_TRIGGERS.contains(value) ? value : "unknown";
    }
}
