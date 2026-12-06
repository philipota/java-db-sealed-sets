---
title: "Integration guide"
---

# Integration guide

This guide explains how to use the project in two ways:

| Mode | What you use | When to use it |
|---|---|---|
| **Embed the library** | `key-vault-db-*` modules | Your Quarkus/Java app owns its datasource and wants encrypted set storage in-process. |
| **Call the REST example** | HTTP + JWT | You want a reference service with auth/audit/rotation/admin endpoints. |

The reusable library has **no REST layer**. The REST example is in `examples/key-vault-db-rest/`.

## Part A — Embed the library

### Modules

- `com.dbsealedsets:keyvaultdb-core` — pure Java API.
- `com.dbsealedsets:keyvaultdb-jpa` — JPA/Hibernate implementation + one Liquibase changelog.
- `com.dbsealedsets:keyvaultdb` — Quarkus runtime extension (what applications usually depend on).
- `com.dbsealedsets:keyvaultdb-deployment` — Quarkus deployment module (resolved automatically).

```mermaid
flowchart LR
    APP["Application bean"] --> API["KeyVaultDb"]
    API --> JPA["JpaKeyVaultDb"]
    JPA --> EM["EntityManager<br/>JPA/Hibernate"]
    JPA --> TINK["Tink AES-256-GCM<br/>AAD = owner/set/name/key version"]
    EM --> DB[("Configured datasource")]
```

### Build/install locally

```bash
./mvnw -f lib/pom.xml clean install
```

### Maven dependency (Quarkus app)

```xml
<dependency>
  <groupId>com.dbsealedsets</groupId>
  <artifactId>keyvaultdb</artifactId>
  <version>1.0.0</version>
</dependency>
<!-- Add the JDBC driver for your database -->
<dependency>
  <groupId>io.quarkus</groupId>
  <artifactId>quarkus-jdbc-postgresql</artifactId>
</dependency>
```

Use `quarkus-jdbc-mariadb`, `quarkus-jdbc-mysql`, `quarkus-jdbc-mssql`, `quarkus-jdbc-oracle`, or `quarkus-jdbc-h2` as needed.

### Configuration

```properties
quarkus.datasource.db-kind=postgresql
quarkus.datasource.jdbc.url=jdbc:postgresql://localhost:5432/mydb
quarkus.datasource.username=...
quarkus.datasource.password=...

# Master key (32 raw bytes or base64 of 32 bytes)
quarkus.key-vault-db.master-key-path=/secrets/master-key-v2.bin
quarkus.key-vault-db.previous-key-path=/secrets/master-key-v1.bin  # optional
quarkus.key-vault-db.current-version=2

# Physical table name: [schema.]<table-prefix>secret_sets
quarkus.key-vault-db.table-prefix=kv_
quarkus.key-vault-db.schema=
```

Rules:

- `master-key-path` is required. Missing/invalid keys fail startup with `Master key unavailable`.
- `table-prefix` / `schema` must be safe SQL identifiers (letters/digits/underscore; no dots/semicolons/spaces).
- The configured schema must already exist (the library does not create schemas).
- Liquibase applies the library changelog `classpath:db/keyvaultdb/changelog.yaml` using the changelog table `keyvaultdb_changelog` for the default `kv_secret_sets` table; a custom prefix/schema gets a derived `keyvaultdb_<hash>_chglog` table so physical tables do not share migration state.

### Java usage

```java
import com.dbsealedsets.keyvaultdb.KeyVaultDb;
import com.dbsealedsets.keyvaultdb.SecretSetInfo;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@ApplicationScoped
public class CredentialStore {

    @Inject
    KeyVaultDb db;

    public UUID create(UUID ownerId) {
        return db.createSet(ownerId, "demo-credentials",
                Map.of("username", "svc_demo", "password", "initial-secret"));
    }

    public Map<String, String> read(UUID ownerId, UUID setId) {
        return db.readSet(ownerId, setId);
    }

    public void updateEntry(UUID ownerId, UUID setId, String value) {
        db.updateEntry(ownerId, setId, "password", value);
    }

    public List<SecretSetInfo> list(UUID ownerId, int offset, int limit) {
        return db.listSets(ownerId, offset, limit); // one metadata page, bounded
    }

    public void delete(UUID ownerId, UUID setId) {
        db.deleteSet(ownerId, setId);
    }
}
```

### Behaviour notes

- **Encryption**: Tink AES-256-GCM. A length-prefixed AAD binds ciphertext to `ownerId`, `setId`, `name` and `keyVersion`.
- **Persistence**: JPA/Hibernate (`JpaKeyVaultDb`) with `@Version` and pessimistic lock for write paths.
- **Errors**: invalid owner/set access returns a stable "not found or access denied" style message. Today the library exposes a single `KeyVaultDbException` type with generic messages; typed error codes are planned in [roadmap item 4](LIBRARY_ROADMAP.md#4-input-limits-and-error-taxonomy-high).
- **Table**: default `kv_secret_sets` (or `[schema.]<prefix>secret_sets`).
- **Migrations**: one declarative Liquibase changelog at `classpath:db/keyvaultdb/changelog.yaml`, applied programmatically by `KeyVaultSchemaMigrator`.

### Database support

Both the library and the REST example support all six db-kinds — `h2`, `mariadb`, `mssql`, `mysql`, `oracle`, `postgresql` — with one declarative changelog each.

See [TESTING.md](TESTING.md) for CI/local coverage.

## Part B — Call the REST example

The REST example (`examples/key-vault-db-rest`) adds:

- HTTP API for secret sets, rotation, audit, owner admin, token revocation, refresh.
- ML-DSA-65 JWT authentication (no RSA, no SmallRye JWT).
- One application Liquibase changelog (`classpath:db/changelog.yaml`, history table `DATABASECHANGELOG`) covering all six db-kinds.

### Run

```bash
./mvnw -f lib/pom.xml clean install -DskipTests
./scripts/start-swagger.sh
```

Open Swagger UI: <http://localhost:8080/q/swagger-ui/>

### Authentication

Tokens are ML-DSA-65 JWTs (`alg=ML-DSA-65`, `typ=JWT`).

- Admin tokens are minted out of band (private key) and verified by the service (public key).
- Owner tokens are signed by the service, so the REST example needs both the ML-DSA-65 private and public key files.
- Send: `Authorization: Bearer <token>`.

Example (admin mints token out of band, then creates an owner):

```bash
curl -sS -X POST "$BASE_URL/api/admin/owners" \
  -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H "Content-Type: application/json"
```

### Main endpoints

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/admin/owners` | Create owner + issue first access/refresh token (201) |
| GET | `/api/admin/owners?page=&size=` | List owners with their set counts |
| POST | `/api/admin/owners/{ownerId}/token` | Re-issue owner access/refresh token (201) |
| POST | `/api/admin/owners/{ownerId}/token/rotate` | Bump token version (revoke old owner tokens) and issue new tokens (201) |
| POST | `/api/owners/{ownerId}/secret-sets?name=...` | Create secret set |
| GET | `/api/owners/{ownerId}/secret-sets/{id}` | Read set |
| PUT | `/api/owners/{ownerId}/secret-sets/{id}` | Replace set |
| PUT | `/api/owners/{ownerId}/secret-sets/{id}/entries/{key}` | Upsert entry |
| DELETE | `/api/owners/{ownerId}/secret-sets/{id}` | Delete set |
| GET | `/api/owners/{ownerId}/secret-sets/rotation/status` | Rotation status for owner |
| POST | `/api/owners/{ownerId}/secret-sets/rotation` | Run rotation for owner |
| GET/POST | `/api/admin/rotation` | Global rotation status/run |
| GET/DELETE | `/api/admin/audit` | Audit query/purge |
| POST | `/api/admin/tokens/revoke` | Revoke token by `jti` |
| POST | `/api/admin/tokens/revoke-all` | Revoke admin tokens before cutoff |
| POST | `/api/auth/refresh` | Refresh token exchange |

For the exact request/response shapes, use Swagger/OpenAPI at runtime.

### Error contract

Errors are returned as JSON with a stable error shape and request id (see `ApiError` / Swagger). Do not rely on internal exception messages.

## Security notes

- Never log or commit master keys, JWT private keys, or tokens.
- Use ML-DSA-65 keys only for the REST example JWT flow.
- Keep the previous master key only during rotation.
- Review [SECURITY.md](https://github.com/philipota/java-db-sealed-sets/blob/main/SECURITY.md), [THREAT_MODEL.md](THREAT_MODEL.md), and [LIMITES.md](https://github.com/philipota/java-db-sealed-sets/blob/main/LIMITES.md).
