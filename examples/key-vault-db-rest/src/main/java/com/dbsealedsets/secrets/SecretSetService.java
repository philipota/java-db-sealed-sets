package com.dbsealedsets.secrets;

import com.dbsealedsets.keyvaultdb.KeyVaultDb;
import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import com.dbsealedsets.keyvaultdb.KeyVaultLimits;
import com.dbsealedsets.keyvaultdb.SecretSetInfo;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import io.quarkus.panache.common.Sort;
import jakarta.inject.Inject;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.regex.Pattern;

/** CRUD for ENCRYPTED secret sets, backed by the KeyVaultDb extension. */
@ApplicationScoped
public class SecretSetService {
    @Inject KeyVaultDb db;
    @Inject OwnerProvisioner ownerProvisioner;
    @Inject AuditService audit;
    @Inject MetricsService metrics;
    @Inject ObjectMapper mapper;

    private static final Pattern KEY_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$");
    private static final int MAX_NAME_LENGTH = 255;
    private static final int MAX_SECRETS = 1000;
    private static final int MAX_VALUE_LENGTH = 65536;
    private static final int MAX_TOTAL_JSON_BYTES = 1024 * 1024;
    private static final int MAX_BULK_SETS = 100;

    @Inject
    public SecretSetService() {}

    public SecretSetInfo createSet(UUID owner, String name, Map<String, String> secrets) throws Exception {
        return metrics.operation("create", () -> insertSet(owner, name, secrets));
    }

    public List<SecretSetInfo> createSets(UUID owner, Map<String, Map<String, String>> sets) throws Exception {
        return metrics.operation("create_bulk", () -> {
            validateBulkSets(sets);
            List<SecretSetInfo> out = new ArrayList<>();
            for (var e : sets.entrySet()) out.add(insertSet(owner, e.getKey(), e.getValue()));
            audit.record("CREATE_SETS_BULK", owner, owner, null, null, true, null);
            return out;
        });
    }

    private SecretSetInfo insertSet(UUID owner, String name, Map<String, String> secrets) throws Exception {
        validateName(name);
        validateSecrets(secrets);
        String trimmedName = name.trim();
        ownerProvisioner.ensure(owner);
        UUID id = db.createSet(owner, trimmedName, secrets);
        audit.record("CREATE_SET", owner, owner, id, null, true, null);
        return findInfo(owner, id, trimmedName);
    }

    private SecretSetInfo findInfo(UUID owner, UUID id, String name) {
        for (SecretSetInfo s : allSets(owner)) {
            if (s.id().equals(id)) return s;
        }
        return new SecretSetInfo(id, name, 0, OffsetDateTime.now(), OffsetDateTime.now());
    }

    public Map<String, String> readSetById(UUID owner, UUID id) throws Exception {
        return metrics.operation("read", () -> {
            Map<String, String> out;
            try {
                out = db.readSet(owner, id);
            } catch (KeyVaultDbException e) {
                throw translate(e, id);
            }
            audit.record("READ_SET", owner, owner, id, null, true, null);
            return out;
        });
    }

    public Optional<String> readEntry(UUID owner, UUID id, String key) throws Exception {
        return metrics.operation("read_entry", () -> {
            validateKey(key);
            Map<String, String> m;
            try {
                m = db.readSet(owner, id);
            } catch (KeyVaultDbException e) {
                throw translate(e, id);
            }
            boolean present = m.containsKey(key);
            audit.record("READ_ENTRY", owner, owner, id, key, present, null);
            return Optional.ofNullable(m.get(key));
        });
    }

    public List<SecretSetInfo> listSets(UUID owner) {
        List<SecretSetInfo> out = allSets(owner);
        audit.record("LIST_SETS", owner, owner, null, null, true, null);
        return out;
    }

    public List<SecretSetInfo> listSetsByName(UUID owner, String name) {
        List<SecretSetInfo> out = new ArrayList<>();
        for (SecretSetInfo s : allSets(owner)) {
            if (name != null && name.equals(s.name())) out.add(s);
        }
        audit.record("LIST_SETS", owner, owner, null, null, true, null);
        return out;
    }

    public List<SecretSetInfo> listSets(UUID owner, String name, int page, int size, Sort sort) {
        List<SecretSetInfo> filtered = filterAndSort(owner, name, sort);
        int from = Math.min(page * size, filtered.size());
        int to = Math.min(from + size, filtered.size());
        List<SecretSetInfo> out = new ArrayList<>(filtered.subList(from, to));
        audit.record("LIST_SETS", owner, owner, null, null, true, null);
        return out;
    }

    public long countSets(UUID owner, String name) {
        if (name == null || name.isBlank()) return db.countSets(owner);
        long c = 0;
        for (SecretSetInfo s : allSets(owner)) {
            if (name.equals(s.name())) c++;
        }
        return c;
    }

    public List<SecretSetInfo> listSetSummaries(UUID owner, String name, int page, int size, Sort sort) {
        // Reuse the same in-memory filter/sort/page; return SecretSetInfo (caller maps to SetSummary).
        return listSets(owner, name, page, size, sort);
    }

    public long countSets(UUID owner) {
        return db.countSets(owner);
    }

    public SecretSetInfo updateSet(UUID owner, UUID id, Map<String, String> secrets) throws Exception {
        return metrics.operation("update", () -> {
            validateSecrets(secrets);
            try {
                db.updateSet(owner, id, secrets);
            } catch (KeyVaultDbException e) {
                throw translate(e, id);
            }
            audit.record("UPDATE_SET", owner, owner, id, null, true, null);
            return findInfo(owner, id, null);
        });
    }

    public Map<String, String> updateEntry(UUID owner, UUID id, String key, String value) throws Exception {
        return metrics.operation("update_entry", () -> {
            validateKey(key);
            validateValue(value);
            Map<String, String> m;
            try {
                db.updateEntry(owner, id, key, value);
                m = db.readSet(owner, id);
            } catch (KeyVaultDbException e) {
                throw translate(e, id);
            }
            validateSecrets(m);
            audit.record("UPDATE_ENTRY", owner, owner, id, key, true, null);
            return m;
        });
    }

    public boolean deleteEntry(UUID owner, UUID id, String key) throws Exception {
        return metrics.operation("delete_entry", () -> {
            validateKey(key);
            Map<String, String> m;
            try {
                m = db.readSet(owner, id);
            } catch (KeyVaultDbException e) {
                throw translate(e, id);
            }
            boolean existed = m.containsKey(key);
            if (existed) {
                db.deleteEntry(owner, id, key);
            }
            audit.record("DELETE_ENTRY", owner, owner, id, key, existed, null);
            return existed;
        });
    }

    public void deleteSet(UUID owner, UUID id) {
        metrics.operation("delete", true, () -> {
            try {
                db.deleteSet(owner, id);
            } catch (KeyVaultDbException e) {
                throw translate(e, id);
            }
            audit.record("DELETE_SET", owner, owner, id, null, true, null);
        });
    }

    public void deleteAllSets(UUID owner) {
        metrics.operation("delete_all", true, () -> {
            for (SecretSetInfo s : allSets(owner)) {
                db.deleteSet(owner, s.id());
            }
            audit.record("DELETE_ALL_SETS", owner, owner, null, null, true, null);
        });
    }

    // --- helpers ---

    /**
     * Pages through the bounded listing API until a short page and returns the
     * combined metadata. The REST contract still sees every set of the owner.
     */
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

    /** Keeps the REST contract stable while letting the mapper map typed library codes. */
    private static RuntimeException translate(KeyVaultDbException e, UUID setId) {
        return switch (e.code()) {
            case NOT_FOUND_OR_DENIED -> new NoSuchElementException("set not found: " + setId);
            case VALIDATION -> new jakarta.ws.rs.BadRequestException("Invalid request");
            default -> e;
        };
    }

    private List<SecretSetInfo> filterAndSort(UUID owner, String name, Sort sort) {
        List<SecretSetInfo> out = new ArrayList<>();
        for (SecretSetInfo s : allSets(owner)) {
            if (name != null && !name.isBlank() && !name.equals(s.name())) continue;
            out.add(s);
        }
        // sort
        Comparator<SecretSetInfo> cmp = comparator(sort);
        out.sort(cmp);
        return out;
    }

    private Comparator<SecretSetInfo> comparator(Sort sort) {
        String field = "createdAt";
        boolean desc = true;
        if (sort != null && !sort.getColumns().isEmpty()) {
            Sort.Column col = sort.getColumns().get(0);
            if (java.util.Set.of("name", "createdAt", "updatedAt").contains(col.getName())) {
                field = col.getName();
                desc = col.getDirection() == Sort.Direction.Descending;
            }
        }
        Comparator<SecretSetInfo> c;
        switch (field) {
            case "name" -> c = Comparator.comparing(SecretSetInfo::name, Comparator.nullsLast(String::compareTo));
            case "updatedAt" -> c = Comparator.comparing(SecretSetInfo::updatedAt, Comparator.nullsLast(Comparator.naturalOrder()));
            default -> c = Comparator.comparing(SecretSetInfo::createdAt, Comparator.nullsLast(Comparator.naturalOrder()));
        }
        return desc ? c.reversed() : c;
    }


    private void validateName(String name) {
        if (name == null) throw new IllegalArgumentException("name must not be null");
        String trimmed = name.trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("name must not be blank");
        if (trimmed.length() > MAX_NAME_LENGTH) throw new IllegalArgumentException("name length must be <= " + MAX_NAME_LENGTH);
    }

    private void validateBulkSets(Map<String, Map<String, String>> sets) {
        if (sets == null) throw new IllegalArgumentException("sets must not be null");
        if (sets.isEmpty() || sets.size() > MAX_BULK_SETS) throw new IllegalArgumentException("sets size must be 1.." + MAX_BULK_SETS);
        Set<String> names = new HashSet<>();
        for (String name : sets.keySet()) {
            validateName(name);
            if (!names.add(name.trim())) throw new IllegalArgumentException("duplicate set name: " + name.trim());
        }
    }

    private void validateKey(String key) {
        if (key == null || !KEY_PATTERN.matcher(key).matches()) throw new IllegalArgumentException("invalid secret key: " + key);
    }

    private void validateValue(String value) {
        if (value == null) throw new IllegalArgumentException("value must not be null");
        if (value.length() > MAX_VALUE_LENGTH) throw new IllegalArgumentException("value length must be <= " + MAX_VALUE_LENGTH);
    }

    private void validateSecrets(Map<String, String> secrets) {
        if (secrets == null) throw new IllegalArgumentException("secrets must not be null");
        if (secrets.isEmpty() || secrets.size() > MAX_SECRETS) throw new IllegalArgumentException("secrets size must be 1.." + MAX_SECRETS);
        for (var e : secrets.entrySet()) {
            validateKey(e.getKey());
            validateValue(e.getValue());
        }
        try {
            byte[] json = mapper.writeValueAsBytes(secrets);
            if (json.length > MAX_TOTAL_JSON_BYTES) throw new IllegalArgumentException("total JSON size must be <= " + MAX_TOTAL_JSON_BYTES + " bytes");
        } catch (IllegalArgumentException iae) {
            throw iae;
        } catch (Exception e) {
            throw new IllegalArgumentException("invalid secrets payload", e);
        }
    }
}
