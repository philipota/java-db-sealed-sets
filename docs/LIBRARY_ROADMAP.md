---
title: "Library roadmap"
---

# Library roadmap — production readiness

This roadmap covers the **reusable library** only: `lib/key-vault-db-core`, `lib/key-vault-db-jpa` and `lib/key-vault-db-quarkus`. The goal is a production-grade embedded library with predictable schema management, bounded operations, a stable error contract and releasable artifacts.

The `examples/*` modules are POC skeletons used to demonstrate integration. They are **out of scope** here; their missing auth/ops/scale features are intentional non-goals documented in [LIMITES.md](https://github.com/philipota/java-db-sealed-sets/blob/main/LIMITES.md).

Items marked `done` satisfy every acceptance criterion below. Items marked `in progress` have a landed partial implementation; their note names the one remaining gap.

## Summary

| Item | Severity | Status | What it changes |
|---|---|---|---|
| 1. Atomic, concurrency-safe rotation | Blocker | done | A library rotation API that locks, decrypts, re-encrypts and writes `key_version` in one transaction, with rotation status/counts. |
| 2. Safe and optional schema bootstrap | High | in progress | `schema-management=none\|validate\|migrate`, pre-Hibernate startup ordering, separate migration credentials, lock handling and DDL documentation. |
| 3. Naming, configuration and schema correctness | High | done | Compose instead of replacing the application's naming strategy; make prefix/schema build-time-fixed and treat schema as a real schema. |
| 4. Input limits and error taxonomy | High | done | Documented maxima and typed error codes, with persistence failures wrapped instead of leaking driver messages. |
| 5. Bounded listing and metadata queries | High | done | Paged/projection listing, `(owner_id, created_at)` index, and count-by-version for rotation. |
| 6. Key identity and lifecycle | High | done | A row-level key fingerprint bound to each write, rejection of identical current/previous keys, and `FileKeyProvider` tests. KMS/key-id lifecycle remains out of scope. |
| 7. Shippable artifact | High/Medium | done | Publishable POMs, sources/javadoc, module names, reproducible builds, convergence and a Quarkus/native-image policy. |
| 8. Production test suite | High | done | The failure-mode tests that gate a production release. |

## 1. Atomic, concurrency-safe rotation (Blocker)

**Current state (done).** The library exposes `rotateSet(ownerId, setId)`, `rotateOwnerSets(ownerId)` and `countSetsNeedingRotation(ownerId)`; each set is row-locked, decrypted with its stored version and re-encrypted with the current key in one transaction, and the REST example calls `rotateSet` per set. `JpaKeyVaultDbConcurrencyTest` exercises two independent `EntityManagerFactory` instances and covers lost-update prevention, idempotent re-runs and a writer racing a rotator. The full concurrency suite now runs on H2, PostgreSQL, MariaDB, MySQL, MSSQL and Oracle through the database matrix.

**Work.**

- Add `rotateSet(ownerId, setId)` and `rotateOwnerSets(ownerId)` to the library API and JPA implementation.
- Lock the row (`PESSIMISTIC_WRITE`), decrypt with the old version, re-encrypt with the current key and update `key_version` plus the blob in one transaction.
- Return a typed result per set and an owner-level summary, including skipped/failed sets.
- Expose `needsRotation(ownerId)` and version counts without loading blobs.
- Define behavior when the old key is missing (`KEY_VERSION_UNSUPPORTED`) and when another writer/rotator is active (`CONFLICT`/retry).

**Acceptance criteria.**

- Concurrent rotators and writers on the same set cannot lose an update or leave `key_version` inconsistent with the blob.
- Rotation is idempotent: re-running it on an up-to-date set skips it.
- A completed rotation can be read after the previous key is removed.
- Concurrency tests run against H2 and at least one real database.

## 2. Safe and optional schema bootstrap (High)

**Current state (in progress).** `quarkus.key-vault-db.schema-management` selects `none`, `validate` (default) or `migrate`; `none` does no DDL, `validate` fails with a typed `SCHEMA` error on unrun change sets, and `migrate` applies the changelog with a configurable Liquibase lock wait and transient-failure retries. Schema management now runs at `RUNTIME_INIT` through `KeyVaultSchemaRecorder`, before Hibernate ORM initialises: the deployment step consumes `BeanContainerBuildItem` and produces `JdbcDataSourceSchemaReadyBuildItem`, the same ordering mechanism Flyway and Liquibase use. `quarkus.hibernate-orm.database.generation=validate` is therefore supported against a fresh database and is exercised by the sample, Kotlin sample and REST example test suites with `schema-management=migrate`. A least-privilege migration datasource is supported through `quarkus.key-vault-db.migration-datasource`: the recorder resolves that named Agroal datasource with the `io.quarkus.agroal.DataSource` qualifier, uses it only for Liquibase, and fails with `VALIDATION` when the bean is missing; it must point at the same physical database and engine as the runtime datasource. Both `validate` and `migrate` preflight a non-empty configured schema via `DatabaseMetaData.getSchemas()` and fail with `SCHEMA` when it does not exist; the library never creates schemas. Changelog locks are now handled predictably: `quarkus.key-vault-db.migration-lock-stale-seconds` (default `0`, force-release disabled) releases a lock older than the threshold before the update, while a younger lock is waited on through Liquibase and surfaces as `TRANSIENT` on timeout. Held and stale locks are covered by tests on all six databases through the database matrix. Remaining gap: operator-run recovery (how to inspect and clear a lock manually, and when to use it) is documented but not automated.

**Work.**

- Add `quarkus.key-vault-db.schema-management=none|validate|migrate` with an explicit documented default (proposal: `migrate` for backward compatibility; `validate` recommended for production).
- ~~Allow a separate migration datasource/credentials so the runtime user does not need DDL rights.~~ Done: `quarkus.key-vault-db.migration-datasource` selects a named datasource for Liquibase, resolved with the `io.quarkus.agroal.DataSource` qualifier; it must target the same database/engine as the runtime datasource.
- ~~Run migration before Hibernate initializes the entity manager factory, or document and test the guaranteed order.~~ Done: a `RUNTIME_INIT` recorder produces `JdbcDataSourceSchemaReadyBuildItem`, which Hibernate ORM consumes before starting persistence units; the examples test `generation=validate` on a fresh database.
- ~~Preflight the configured schema and fail with a typed error instead of auto-creating it.~~ Done: `validate`/`migrate` check `DatabaseMetaData.getSchemas()` and raise `SCHEMA` with `configured schema does not exist: <schema>`.
- ~~Configure and document Liquibase lock timeout/stale-lock recovery.~~ Done: `migration-lock-wait-seconds` and `migration-attempts` exist, `migration-lock-stale-seconds` (default off) force-releases a stale lock, and held/stale lock tests run on all six databases. Operator-run recovery remains documented in [LIMITES.md](https://github.com/philipota/java-db-sealed-sets/blob/main/LIMITES.md).
- Document required DDL privileges and the failure modes for each mode.

**Acceptance criteria.**

- `none` performs no DDL and does not acquire a Liquibase lock.
- `validate` fails fast with a typed error when the schema is missing or out of date.
- `migrate` still works with the runtime datasource, and with a separate migration datasource when configured.
- A non-empty configured schema is verified to exist before any Liquibase work, and a missing schema is not auto-created. *Covered by the JPA migrator tests on every database.*
- Startup ordering is covered by a test (migration before ORM validation). *Covered by the sample, Kotlin sample and REST example suites, which run `schema-management=migrate` with `quarkus.hibernate-orm.database.generation=validate`.*
- A deliberately held/stale changelog lock is handled predictably and documented. *Covered by the JPA migrator tests on all six databases; manual recovery is documented in [LIMITES.md](https://github.com/philipota/java-db-sealed-sets/blob/main/LIMITES.md).*

## 3. Naming, configuration and schema correctness (High)

**Current state (done).** `KeyVaultNamingStrategy` composes with the application's physical naming strategy configured through `quarkus.hibernate-orm.physical-naming-strategy` (falling back to the `hibernate.physical_naming_strategy` system property and then Hibernate's standard implementation), so application entities keep their own physical names while the key-vault table is still prefixed. The schema is applied through `toPhysicalSchemaName` as a real schema identifier instead of being folded into the table name. `table-prefix` and `schema` moved to a build-time-fixed config root, and an unknown db-kind is rejected with `VALIDATION` instead of silently defaulting to PostgreSQL. A strategy configured only in `persistence.xml` remains unsupported (configure it through `quarkus.hibernate-orm.physical-naming-strategy`), and schema creation stays the deployment's responsibility. The non-empty-schema test resolves the connection's current schema, so it runs on every database in the matrix, including PostgreSQL.

**Work.**

- Compose with the application's physical naming strategy (delegate, rewriting only the library's logical table) or remove the need for a global strategy.
- Make `table-prefix` and `schema` build-time-fixed, or resolve them once and pass exactly the same values to the migrator and the ORM.
- Implement schema as a real schema identifier via `toPhysicalSchemaName`/catalog handling rather than a dotted table name.
- Add a test with a non-empty schema.

**Acceptance criteria.**

- An application keeps its own naming strategy for its entities while the library table is still prefixed/schema-qualified.
- Migrator and Hibernate always target the same physical table.
- Non-empty-schema tests pass on H2 and PostgreSQL.
- Misconfiguration fails at build/startup with a clear message.

## 4. Input limits and error taxonomy (High)

**Current state (done).** `KeyVaultLimits` documents and enforces name/key/value/entry/encoded-payload/page bounds with `VALIDATION` before encryption or a database round trip, and `KeyVaultDbException.code()` exposes typed codes; every code has a contract test, including the `KEY_MISMATCH` and `SCHEMA` cases. Persistence and optimistic-lock failures are wrapped as `TRANSIENT`/`CONFLICT`, and messages stay generic without key material, file paths or SQL detail.

**Work.**

- Define and document defaults for: set name (proposal: 255 characters, non-blank), entry key (proposal: `^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$`), value (proposal: 65,536 characters), entries per set (proposal: 1,000) and total encoded payload (proposal: 1 MiB). Values may be configurable, but the effective limits must be documented.
- Validate before encryption and before hitting database constraints.
- Introduce typed codes on `KeyVaultDbException`: `NOT_FOUND_OR_DENIED`, `KEY_VERSION_UNSUPPORTED`, `UNREADABLE`, `VALIDATION`, `CONFLICT`, `TRANSIENT`.
- Map persistence and optimistic-lock failures to `CONFLICT`/`TRANSIENT` without exposing SQL or driver text.

**Acceptance criteria.**

- Each code has a test and is part of the public contract.
- Oversized/null/blank inputs fail with `VALIDATION` before a database round trip.
- Optimistic-lock and transient persistence failures map to stable codes.
- Error messages remain non-sensitive and never contain key material, file paths or SQL detail.

## 5. Bounded listing and metadata queries (High)

**Current state (done).** `listSets(ownerId, offset, limit)` returns a bounded metadata projection without loading `encrypted_blob`, `countSets`/`countSetsNeedingRotation` count in SQL and the Liquibase changelog adds an `(owner_id, created_at)` index. The legacy unbounded `listSets(UUID)` overload has been removed from the public interface and the JPA implementation. The REST example and both samples page through the bounded API until a short page, so no caller can request an unbounded result set from the library.

**Work.**

- Add a paged/cursor listing API and a metadata projection that does not load `encrypted_blob`.
- Add an `(owner_id, created_at)` index through a Liquibase changeset (and keep names within the 30-character cap).
- Add a count-by-key-version query for rotation status.
- Use the paged API in the REST example so the example stops loading all sets per request.

**Acceptance criteria.**

- Listing never returns an unbounded result set.
- The query plan uses the owner/created-at index.
- Tests cover empty pages, page boundaries and more sets than one page.
- Rotation status is computed by count query, not by loading every blob.

## 6. Key identity and lifecycle (High)

**Current state (done).** `KeyProvider.fingerprint(version)` exposes a non-secret full SHA-256 of the key material, `FileKeyProvider` logs each version's fingerprint at startup and rejects identical current/previous keys with `VALIDATION`, and its failure modes are covered by unit tests. Row-level fingerprint binding is in place: each write and rotation stores the fingerprint in `key_fingerprint`, and reads/rotations fail with `KEY_MISMATCH` when the configured key for that version differs. KMS integration, an external key-id lifecycle and a fuller lifecycle/retirement model remain out of scope for the library.

**Work.**

- Bind a non-secret key fingerprint to each stored row and log the current fingerprint at startup without logging key material.
- Reject identical current and previous keys at startup.
- Keep `keyFor(version)` behavior explicit for current, previous and unsupported versions.
- Add `FileKeyProvider` tests for missing files, wrong sizes, valid base64, invalid base64, unreadable paths and duplicate keys.

**Acceptance criteria.**

- Startup exposes a non-secret fingerprint that operators can compare with their key inventory.
- Identical current/previous keys fail fast.
- No log line contains raw key bytes or base64 key material.
- `FileKeyProvider` failure modes are covered by tests.

## 7. Shippable artifact (High/Medium)

**Current state (done for the local release setup).** The version is `1.0.0`. The build produces sources and Javadoc jars, sets `Automatic-Module-Name` on every published jar, flattens consumer-facing POMs, pins `project.build.outputTimestamp` for reproducible archives and ships a `release` profile that publishes the four artifacts. The extension is JVM-only: native image is explicitly unsupported and untested. Publishing still requires a repository URL supplied through `-Drelease.repository.url=...` and credentials for the target repository.

**Work.**

- Publish required parent POMs or flatten them out of the consumer-facing artifacts.
- Produce sources and javadoc jars.
- Add `Automatic-Module-Name` to each published jar.
- Make the build reproducible (`project.build.outputTimestamp`).
- Enforce dependency convergence and add a bounded, tested Quarkus version range.
- Record the native-image decision: currently **JVM-only, native not supported or tested**; either add native tests or fail/document native use explicitly.

**Acceptance criteria.**

- A consumer can depend on the artifacts without resolving unpublished parent POMs.
- Sources/javadoc jars are present and valid.
- `jar --describe-module` reports a stable module name.
- Two clean builds produce byte-identical artifacts.
- Dependency convergence passes and the Quarkus range is documented and tested.
- Native-image support is either tested or explicitly unsupported in the docs and build metadata.

## 8. Production test suite (High)

**Current state (done).** The suite covers AAD/tenant binding, rotation idempotence and concurrency, input limits, key misconfiguration, non-empty schema, typed errors, caller-managed transactions, named/migration datasources and held/stale changelog locks. The library JPA suite runs every test against H2, PostgreSQL, MariaDB, MySQL, MSSQL and Oracle through the database matrix, so failure-mode coverage is no longer H2-only.

**Work.** Add focused tests for the failure modes this roadmap changes:

- AAD/tenant swap: moving a row or reading with another owner fails.
- Rotation concurrency: simultaneous rotators/writers, idempotent re-run.
- Oversized, null and blank inputs at every API boundary.
- Key misconfiguration: missing, wrong-size, invalid base64, duplicate current/previous keys.
- Non-empty schema and schema upgrade.
- Liquibase lock contention/stale lock.
- Typed error codes for each failure mode.
- Caller-managed transactions: multiple library calls commit/rollback together, and `REQUIRED` joins the caller transaction.
- Named datasources and a separate migration datasource.

**Acceptance criteria.**

- Every item above has a test that fails on the old behavior.
- The suite runs in CI on H2 plus at least one real database.
- No production-release test is skipped or `@Disabled` without a tracked issue.
- Test names and assertions describe the contract, not the implementation detail.

## Out of scope for the library (belongs to the consuming application)

- HTTP transport, authentication and authorisation.
- Owner tokens and token lifecycle.
- Audit logging and retention.
- Rate limiting and abuse controls.
- KMS/HSM integration and envelope encryption/per-set DEKs.
- Backup, TDE, and day-to-day DDL operations in production (beyond optional bootstrap).
- Business validation of secret names/keys/values beyond the storage-safety limits in item 4.
