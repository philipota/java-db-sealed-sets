package com.dbsealedsets.secrets;

import com.dbsealedsets.keyvaultdb.KeyProvider;
import com.dbsealedsets.keyvaultdb.KeyVaultDb;
import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import com.dbsealedsets.keyvaultdb.KeyVaultLimits;
import com.dbsealedsets.keyvaultdb.SecretSetInfo;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import java.util.*;
import java.util.UUID;

@ApplicationScoped
public class KeyRotationService {
    public record RotationStatus(int currentVersion, long total, long upToDate, long needsRotation) {}
    /** failedIds is capped at MAX_FAILED_IDS; failedCount is the uncapped number of failures. */
    public record RotationResult(long rotated, long skipped, long failed, List<UUID> failedIds, long failedCount) {}

    private static final int MAX_FAILED_IDS = 100;
    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {};

    @Inject KeyVaultDb db;
    @Inject KeyProvider keyProvider;
    @Inject EntityManager entityManager;
    @Inject ObjectMapper mapper;
    @Inject AuditService audit;
    @Inject MetricsService metrics;

    public int getCurrentVersion() { return keyProvider.currentVersion(); }
    public int currentVersion() { return keyProvider.currentVersion(); }

    private static void addFailedId(List<UUID> failedIds, UUID id) {
        if (failedIds.size() < MAX_FAILED_IDS) failedIds.add(id);
    }

    public RotationStatus rotationStatus(UUID owner) {
        long total = db.countSets(owner);
        long needsRotation = db.countSetsNeedingRotation(owner);
        return new RotationStatus(currentVersion(), total, total - needsRotation, needsRotation);
    }

    /**
     * Aggregate rotation status across all sets (grouped by key version).
     */
    @Transactional
    public RotationStatus aggregateStatus() {
        Map<Integer, Long> counts = countByKeyVersion();
        long total = 0;
        long upToDate = 0;
        for (Map.Entry<Integer, Long> e : counts.entrySet()) {
            long c = (e.getValue() == null) ? 0L : e.getValue();
            total += c;
            if (e.getKey() != null && e.getKey() == currentVersion()) {
                upToDate += c;
            }
        }
        return new RotationStatus(currentVersion(), total, upToDate, total - upToDate);
    }

    /** JPQL only: the Key Vault DB entity owns the secret_sets schema. */
    private Map<Integer, Long> countByKeyVersion() {
        Map<Integer, Long> out = new LinkedHashMap<>();
        List<Object[]> rows = entityManager
                .createQuery("select s.keyVersion, count(s) from SecretSetEntity s group by s.keyVersion",
                        Object[].class)
                .getResultList();
        for (Object[] row : rows) {
            int v = ((Number) row[0]).intValue();
            long cnt = ((Number) row[1]).longValue();
            out.put(v, cnt);
        }
        return out;
    }

    public RotationResult rotateOwnerSets(UUID owner) {
        List<SecretSetInfo> sets = allSets(owner);
        long rotated = 0, skipped = 0, failed = 0;
        List<UUID> failedIds = new ArrayList<>();
        for (SecretSetInfo info : sets) {
            UUID setId = info.id();
            int oldVersion = info.keyVersion();
            if (oldVersion == currentVersion()) {
                skipped++;
                continue;
            }
            try {
                if (db.rotateSet(owner, setId) == 1) {
                    audit.record("ROTATE_SET", owner, setId, true,
                            "v" + oldVersion + "->v" + currentVersion());
                    rotated++;
                    metrics.rotation(true);
                } else {
                    skipped++;
                }
            } catch (KeyVaultDbException e) {
                if (e.code() == KeyVaultErrorCode.NOT_FOUND_OR_DENIED) {
                    // Deleted between listing and rotation: nothing left to rotate.
                    skipped++;
                    continue;
                }
                failed++;
                metrics.rotation(false);
                addFailedId(failedIds, setId);
                try {
                    audit.record("ROTATE_SET", owner, setId, false, "rotation failed");
                } catch (Exception auditFailure) {
                    // best effort
                }
            }
        }
        audit.record("ROTATE_OWNER", owner, failed == 0,
                "rotated=" + rotated + ",skipped=" + skipped + ",failed=" + failed);
        return new RotationResult(rotated, skipped, failed, failedIds, failed);
    }

    /** Pages through the bounded listing API until a short page. */
    private List<SecretSetInfo> allSets(UUID owner) {
        List<SecretSetInfo> out = new ArrayList<>();
        int offset = 0;
        while (true) {
            List<SecretSetInfo> page = db.listSets(owner, offset, KeyVaultLimits.MAX_PAGE_SIZE);
            out.addAll(page);
            if (page.size() < KeyVaultLimits.MAX_PAGE_SIZE) {
                return out;
            }
            offset += page.size();
        }
    }

    public Map<String, Object> rotateAllSets() {
        // JPQL only: distinct owners come from the Key Vault DB entity.
        Set<UUID> owners = new LinkedHashSet<>(QuarkusTransaction.requiringNew().call(() ->
                entityManager.createQuery(
                                "select distinct s.ownerId from SecretSetEntity s",
                                UUID.class)
                        .getResultList()));
        long ownersProcessed = 0;
        long rotated = 0, skipped = 0, failed = 0;
        List<UUID> failedIds = new ArrayList<>();
        for (UUID owner : owners) {
            try {
                RotationResult r = rotateOwnerSets(owner);
                ownersProcessed++;
                rotated += r.rotated();
                skipped += r.skipped();
                failed += r.failed();
                for (UUID id : r.failedIds()) addFailedId(failedIds, id);
            } catch (Exception e) {
                failed++;
                audit.record("ROTATE_OWNER", owner, false, "rotation failed");
            }
        }
        audit.record("ROTATE_ALL", null, failed == 0,
                "owners=" + ownersProcessed + ",rotated=" + rotated + ",skipped=" + skipped + ",failed=" + failed);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ownersProcessed", ownersProcessed);
        out.put("rotated", rotated);
        out.put("skipped", skipped);
        out.put("failed", failed);
        out.put("failedCount", failed);
        out.put("failedIds", failedIds);
        return out;
    }
}
