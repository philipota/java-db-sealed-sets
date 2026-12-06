package com.dbsealedsets.secrets;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.transaction.Transactional.TxType;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.logging.Logger;
import org.eclipse.microprofile.config.inject.ConfigProperty;
/**
 * Journalisation des opérations sensibles, POLITIQUE FAIL-CLOSED : l'audit est écrit dans la
 * transaction métier elle-même ({@code REQUIRED}), sans REQUIRES_NEW ni synchronisation
 * post-commit. Si l'insert échoue, l'exception est propagée : l'opération métier échoue aussi
 * et sa transaction est annulée. Un audit manquant vaut mieux qu'un audit mensonger.
 */
@ApplicationScoped
public class AuditService {
    private static final Logger LOG = Logger.getLogger(AuditService.class.getName());
    private static final UUID ZERO = UUID.fromString("00000000-0000-0000-0000-000000000000");
    private static final int MAX_ACTION_LENGTH = 64;
    private static final int MAX_KEY_LENGTH = 128;
    private static final int MAX_DETAIL_LENGTH = 1024;
    /** Stable code replacing exception messages supplied by rotation callers. */
    private static final String ROTATION_FAILURE = "rotation failed: ROTATION_ERROR";

    @Inject EntityManager em;
    @Inject AuditActorContext actorContext;

    /**
     * Default retention window used by {@link #retentionCutoff()}. Purging itself is an explicit
     * admin operation ({@code DELETE /api/admin/audit}); there is intentionally no in-process
     * scheduler, so an external scheduler/cron can call that endpoint with this cutoff.
     */
    @ConfigProperty(name = "secrets.audit.retention-days", defaultValue = "90")
    long retentionDays;

    /** Cutoff instant for the configured retention window (never negative, defaults to 90 days). */
    public Instant retentionCutoff() {
        long days = retentionDays > 0 ? retentionDays : 90L;
        return Instant.now().minus(days, ChronoUnit.DAYS);
    }

    /* Public signatures are unchanged: SecretSetService / KeyRotationService / filters use them. */

    @Transactional(TxType.REQUIRED)
    public AuditLog record(String action, UUID ownerId, UUID setId, String keyName, boolean success, String detail) {
        return record(action, ownerId, ownerId, setId, keyName, success, detail);
    }

    @Transactional(TxType.REQUIRED)
    public AuditLog record(String action, UUID actorOwnerId, UUID targetOwnerId, UUID setId, String keyName, boolean success, String detail) {
        // The authenticated subject is the real actor whenever it is known, even for
        // owner-less events such as ROTATE_ALL. Unauthenticated calls keep the caller's
        // fallback (null for AUTH_FAILED), which applyDefaults later maps to ZERO.
        UUID effectiveActor = actorOwnerId;
        UUID ctxActor = contextActor();
        if (ctxActor != null && !ctxActor.equals(ZERO)) {
            effectiveActor = ctxActor;
        }
        AuditLog log = new AuditLog();
        log.actorOwnerId = effectiveActor;
        log.targetOwnerId = targetOwnerId;
        log.setId = setId;
        log.action = action;
        log.keyName = keyName;
        log.success = success;
        log.detail = detail;
        applyDefaults(log);
        return writeNow(log);
    }

    @Transactional(TxType.REQUIRED)
    public AuditLog record(String action, UUID ownerId, UUID setId, boolean success, String detail) {
        return record(action, ownerId, ownerId, setId, null, success, detail);
    }

    @Transactional(TxType.REQUIRED)
    public AuditLog record(String action, UUID ownerId, boolean success, String detail) {
        return record(action, ownerId, ownerId, null, null, success, detail);
    }

    @Transactional(TxType.REQUIRED)
    public AuditLog record(AuditLog log) {
        if (log == null) return null;
        UUID ctxActor = contextActor();
        if (ctxActor != null && !ctxActor.equals(ZERO)) {
            log.actorOwnerId = ctxActor;
        }
        applyDefaults(log);
        return writeNow(log);
    }

    /**
     * Insert + flush inside the caller's REQUIRED transaction: the audit row is durable iff the
     * business transaction commits. No post-commit callback and no fallback - a write failure is
     * logged (sanitised) and rethrown so the interceptor rolls the business transaction back.
     */
    private AuditLog writeNow(AuditLog log) {
        try {
            em.persist(log);
            em.flush();
            return log;
        } catch (RuntimeException e) {
            // Never log the full exception: it may contain SQL/payload fragments.
            LOG.warning("audit insert failed (business operation rolled back): " + e.getClass().getSimpleName());
            throw e;
        }
    }

    private UUID contextActor() {
        try {
            return (actorContext == null) ? null : actorContext.getActorOwnerId();
        } catch (Exception e) {
            return null;
        }
    }

    private static void applyDefaults(AuditLog log) {
        if (log.id == null) log.id = UUID.randomUUID();
        if (log.occurredAt == null) log.occurredAt = OffsetDateTime.now();
        if (log.actorOwnerId == null) log.actorOwnerId = ZERO;
        if (log.targetOwnerId == null) log.targetOwnerId = ZERO;
        log.action = truncate(log.action, MAX_ACTION_LENGTH);
        log.keyName = truncate(log.keyName, MAX_KEY_LENGTH);
        log.detail = sanitizeDetail(log.detail);
    }

    private static String sanitizeDetail(String detail) {
        if (detail == null) return null;
        // Rotation callers pass "rotation failed: " + e.getMessage(); never persist that message.
        if (detail.startsWith("rotation failed:")) return ROTATION_FAILURE;
        String clean = detail.replaceAll("[\\r\\n\\t]+", " ");
        return clean.length() > MAX_DETAIL_LENGTH ? clean.substring(0, MAX_DETAIL_LENGTH) : clean;
    }

    private static String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() > max ? value.substring(0, max) : value;
    }
}
