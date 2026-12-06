package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.inject.Inject;
import jakarta.transaction.Status;
import jakarta.transaction.UserTransaction;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Fail-closed audit policy: the audit row is written by the business transaction itself.
 * An audit failure must propagate and doom that transaction; it must never be swallowed.
 */
@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class AuditDurabilityTest {
    @Inject SecretSetService svc;
    @Inject AuditService audit;
    @Inject AuditLogRepository auditRepo;
    @Inject UserTransaction ut;

    /** NULL violates audit_log.action NOT NULL - a deterministic audit write failure. */
    private static AuditLog failingAudit(UUID owner) {
        AuditLog bad = new AuditLog();
        bad.id = UUID.randomUUID();
        bad.occurredAt = OffsetDateTime.now();
        bad.actorOwnerId = owner;
        bad.targetOwnerId = owner;
        bad.action = null;
        bad.success = true;
        return bad;
    }

    private void rollbackIfActive() {
        try {
            int status = ut.getStatus();
            if (status == Status.STATUS_ACTIVE || status == Status.STATUS_MARKED_ROLLBACK) {
                ut.rollback();
            }
        } catch (Exception ignored) {
        }
    }

    @Test
    void auditRowIsVisibleInsideTheBusinessTransaction() throws Exception {
        UUID owner = UuidV7.generate();
        ut.begin();
        try {
            svc.createSet(owner, "durable", Map.of("k", "v"));
            assertEquals(1, svc.countSets(owner));
            // No post-commit synchronization: the audit row must already be in THIS transaction.
            assertEquals(1, auditRepo.count("targetOwnerId", owner),
                    "audit row must join the business transaction and be visible before commit");
            ut.rollback();
        } finally {
            rollbackIfActive();
        }
        assertEquals(0, svc.countSets(owner));
        assertEquals(0, auditRepo.count("targetOwnerId", owner),
                "audit row must roll back together with the business row");
    }

    @Test
    void auditFailureDoomsBusinessTransaction() throws Exception {
        UUID owner = UuidV7.generate();
        ut.begin();
        try {
            svc.createSet(owner, "must-not-commit", Map.of("k", "v"));
            assertThrows(RuntimeException.class, () -> audit.record(failingAudit(owner)),
                    "audit write failure must propagate, not be swallowed");
            // Once the audit insert failed the transaction cannot be committed any more.
            assertThrows(Exception.class, () -> ut.commit());
        } finally {
            rollbackIfActive();
        }
        assertEquals(0, svc.countSets(owner),
                "business write must be rolled back when its audit row cannot be written");
        assertEquals(0, auditRepo.count("targetOwnerId", owner));
    }

    @Test
    void auditFailurePropagatesWithoutCallerTransaction() {
        UUID owner = UuidV7.generate();
        assertThrows(RuntimeException.class, () -> audit.record(failingAudit(owner)),
                "REQUIRED starts a transaction; an audit failure must still be reported");
    }
}
