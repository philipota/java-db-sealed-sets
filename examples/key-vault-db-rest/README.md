> **POC skeleton** — demonstration only, not a production application. See [LIMITES.md](../../LIMITES.md) ("Examples — non-goals").

# key-vault-db-rest (example)

Reference Quarkus REST application built on top of the `keyvaultdb` Quarkus extension. It exposes encrypted secret-set CRUD over HTTP, with JWT authentication, audit, rotation, admin endpoints and Swagger UI.

This is an **example/application** module, not the reusable library.

## What it demonstrates

- Reusing `com.dbsealedsets:keyvaultdb` (JPA/Liquibase-backed `KeyVaultDb`) inside a Quarkus app.
- Owner-scoped secret-set REST API (`/api/owners/{ownerId}/secret-sets/...`).
- Admin routes for owner provisioning, token issuance/rotation, audit and global rotation.
- **JWT ML-DSA-65 only** (post-quantum, Bouncy Castle 1.79). Tokens are `header.payload.signature` with header `{"alg":"ML-DSA-65","typ":"JWT"}`.
- Admin tokens are minted out of band (see `scripts/MintPqToken.java` / `PqTokenMinter`), not issued by the service.
- Liquibase migrations for the application schema (`DATABASECHANGELOG`) on top of the library schema (`keyvaultdb_changelog`). The application schema is one declarative changelog covering all six db-kinds.

## Run locally (dev)

From the repository root:

```bash
./mvnw -f lib/pom.xml clean install -DskipTests
./mvnw -f examples/key-vault-db-rest/pom.xml quarkus:dev
```

For the guided Swagger/dev flow (generates dev keys, mints a short-lived admin token, uses H2), use the repository script:

```bash
./scripts/start-swagger.sh
```

Then open <http://localhost:8080/q/swagger-ui/> and paste the printed token (without `Bearer `).

## Endpoints (overview)

| Area | Examples |
|---|---|
| Secret sets | `POST/GET /api/owners/{ownerId}/secret-sets`, `GET/PUT/DELETE .../{id}`, entry routes, bulk, count, delete-all |
| Owner rotation | `GET /api/owners/{owner}/secret-sets/rotation/status`, `POST /api/owners/{owner}/secret-sets/rotation` |
| Admin | `/api/admin/owners`, `/api/admin/rotation`, `/api/admin/audit`, `/api/admin/tokens/revoke*` |
| Auth | `POST /api/auth/refresh` |

Owner routes require a token whose `sub` matches the owner UUID (or an admin). Admin routes require the `admin` group.

## Configuration highlights

```properties
quarkus.liquibase.migrate-at-start=true
quarkus.liquibase.change-log=db/changelog.yaml
quarkus.key-vault-db.table-prefix=kv_
quarkus.key-vault-db.master-key-path=/secrets/master-key-v2.bin
quarkus.key-vault-db.current-version=2
```

The application uses the datasource configured by `quarkus.datasource.*`. In dev/test it can run on H2; see the root README for full configuration and production notes. The app's schema is one Liquibase changelog covering all six db-kinds (`h2`, `postgresql`, `mariadb`, `mysql`, `mssql`, `oracle`); `h2`/`postgresql`/`mariadb` drivers are runtime, while `mysql`/`mssql`/`oracle` are test scope.

## Tests

```bash
./mvnw -f examples/key-vault-db-rest/pom.xml clean test
```

The module has **139** tests (REST Assured / `@QuarkusTest`) covering auth, CRUD, audit, rotation, rate limiting, metrics, and error contracts.
