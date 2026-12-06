package com.dbsealedsets.secrets;
import io.quarkus.hibernate.orm.panache.PanacheQuery;
import io.quarkus.hibernate.orm.panache.PanacheRepository;
import io.quarkus.panache.common.Page;
import io.quarkus.panache.common.Sort;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class AuditLogRepository implements PanacheRepository<AuditLog> {

    public List<AuditLog> findAdmin(UUID owner, String action, int page, int size) {
        List<Object> params = new ArrayList<>();
        StringBuilder q = new StringBuilder("1=1");
        if (owner != null) { q.append(" and targetOwnerId = ?").append(params.size() + 1); params.add(owner); }
        if (action != null && !action.isBlank()) { q.append(" and action = ?").append(params.size() + 1); params.add(action); }
        PanacheQuery<AuditLog> pq = find(q.toString(), Sort.by("occurredAt", Sort.Direction.Descending).and("id", Sort.Direction.Descending), params.toArray());
        pq.page(Page.of(page, size));
        return pq.list();
    }

    public long countAdmin(UUID owner, String action) {
        List<Object> params = new ArrayList<>();
        StringBuilder q = new StringBuilder("1=1");
        if (owner != null) { q.append(" and targetOwnerId = ?").append(params.size() + 1); params.add(owner); }
        if (action != null && !action.isBlank()) { q.append(" and action = ?").append(params.size() + 1); params.add(action); }
        return count(q.toString(), params.toArray());
    }

    /**
     * Owner-scoped audit view. An admin sees every event whose target is this owner
     * (including events performed by the admin). A normal owner only sees its own
     * actions on its own resources: actor = owner AND target = owner.
     */
    public List<AuditLog> findByOwnerAudit(UUID owner, boolean isAdmin, int page, int size) {
        PanacheQuery<AuditLog> pq = isAdmin
                ? find("targetOwnerId = ?1", Sort.by("occurredAt", Sort.Direction.Descending).and("id", Sort.Direction.Descending), owner)
                : find("actorOwnerId = ?1 and targetOwnerId = ?2", Sort.by("occurredAt", Sort.Direction.Descending).and("id", Sort.Direction.Descending), owner, owner);
        pq.page(Page.of(page, size));
        return pq.list();
    }

    public List<AuditLog> findByOwnerAudit(UUID owner, int page, int size) {
        return findByOwnerAudit(owner, false, page, size);
    }

    public long countByOwnerAudit(UUID owner, boolean isAdmin) {
        return isAdmin
                ? count("targetOwnerId = ?1", owner)
                : count("actorOwnerId = ?1 and targetOwnerId = ?2", owner, owner);
    }

    public long countByOwnerAudit(UUID owner) {
        return countByOwnerAudit(owner, false);
    }

    public List<AuditLog> findAll(UUID owner, String action, int page, int size) {
        return findAdmin(owner, action, page, size);
    }

    /** Retention helper (no HTTP route yet): purge audit rows older than the given instant. */
    @Transactional
    public long deleteOlderThan(Instant cutoff) {
        if (cutoff == null) return 0L;
        return delete("occurredAt < ?1", OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC));
    }
}