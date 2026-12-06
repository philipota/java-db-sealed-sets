---
title: "Releasing"
---

# Releasing the library

This checklist covers the reusable library modules (`lib/key-vault-db-core`,
`lib/key-vault-db-jpa` and `lib/key-vault-db-quarkus`). The `examples/*`
modules are not published.

## Published artifacts

| Coordinate | Contents | Consumer |
|---|---|---|
| `com.dbsealedsets:keyvaultdb-core` | Pure Java API, key provider and validation. **Tink only** (plus JUnit for tests). | Any JVM application. |
| `com.dbsealedsets:keyvaultdb-jpa` | JPA/Hibernate entity, naming strategy and Liquibase changelog. **No Quarkus.** | Plain Java/JPA applications, on top of `core`. |
| `com.dbsealedsets:keyvaultdb` | Quarkus runtime extension: CDI beans, configuration, key loading and schema bootstrap. | Quarkus applications. |
| `com.dbsealedsets:keyvaultdb-deployment` | Quarkus build steps used by the extension at augmentation time. | Pulled automatically by `keyvaultdb`; never added by hand. |

### Separation guarantee

The four artifacts are deliberately split:

- `keyvaultdb-core` is pure Java and depends only on Tink. It never pulls a
  Quarkus or Agroal artifact.
- `keyvaultdb-jpa` adds JPA/Hibernate and Liquibase, but **no Quarkus and no
  Agroal**.
- `keyvaultdb` is the Quarkus runtime extension; `keyvaultdb-deployment`
  contains its build steps.

A plain-Java consumer therefore depends on `keyvaultdb-core` (and optionally
`keyvaultdb-jpa`) and never resolves the Quarkus extension. A Quarkus consumer
depends on `keyvaultdb` and gets the runtime, deployment module and their
Quarkus dependencies.

Both `key-vault-db-core/pom.xml` and `key-vault-db-jpa/pom.xml` enforce this
with a `maven-enforcer-plugin` `bannedDependencies` rule that rejects
`io.quarkus:*` and `io.agroal:*`, including transitive dependencies. The build
fails if either module ever acquires one.

## Prerequisites

- JDK 17 or newer and Maven 3.9 or newer (the root POM enforces both).
- The `release` profile in `lib/pom.xml` supplies the deployment target. It is
  inert unless activated with `-Prelease` and requires
  `-Drelease.repository.url=...`; there is no default URL on purpose.
- The repository id defaults to `releases` (`-Drelease.repository.id=...` to
  change it) and must match a `<server>` entry in `~/.m2/settings.xml` when the
  repository needs credentials.

## Release steps for 1.0.0

1. **Confirm the release version.** The release starts from `1.0.0`: the root
   POM, `lib/pom.xml`, the Quarkus parent and its modules, and every example POM
   that references `com.dbsealedsets:*` already declare `1.0.0`. Before tagging,
   verify that no POM still references the previous release version:

   ```bash
   grep -rn "<previous-version>" --include=pom.xml .
   ```

   The command must print nothing. Replace `<previous-version>` with the version
   being superseded (for example `0.9.0` when releasing `1.0.0`). (Non-POM files
   such as generated `.flattened-pom.xml`, docs or READMEs are not part of the
   release version.)

2. **Pin the reproducible-build timestamp.** `project.build.outputTimestamp` is
   set in the root `pom.xml` and in `lib/pom.xml`. Set both to the release
   instant (ISO-8601 UTC, for example `2026-06-01T12:00:00Z`) so the archive
   entries are reproducible. Both files must agree.

3. **Build and test the library.**

   ```bash
   mvn -B -f lib/pom.xml clean install
   ```

   All tests must pass with zero skips. The install step is also what the
   examples and the rest of this checklist use locally.

4. **Verify the source and Javadoc jars.** After the build, each publishable
   module must have both jars in its `target/` directory:

   ```bash
   ls lib/key-vault-db-core/target/keyvaultdb-core-1.0.0-sources.jar \
      lib/key-vault-db-core/target/keyvaultdb-core-1.0.0-javadoc.jar \
      lib/key-vault-db-jpa/target/keyvaultdb-jpa-1.0.0-sources.jar \
      lib/key-vault-db-jpa/target/keyvaultdb-jpa-1.0.0-javadoc.jar \
      lib/key-vault-db-quarkus/runtime/target/keyvaultdb-1.0.0-sources.jar \
      lib/key-vault-db-quarkus/runtime/target/keyvaultdb-1.0.0-javadoc.jar \
      lib/key-vault-db-quarkus/deployment/target/keyvaultdb-deployment-1.0.0-sources.jar \
      lib/key-vault-db-quarkus/deployment/target/keyvaultdb-deployment-1.0.0-javadoc.jar
   ```

5. **Verify that core and jpa never resolve Quarkus.** These commands must
   print an empty tree (only the `---` header lines are acceptable):

   ```bash
   mvn -B -f lib/key-vault-db-core/pom.xml dependency:tree -Dincludes=io.quarkus:*
   mvn -B -f lib/key-vault-db-jpa/pom.xml dependency:tree -Dincludes=io.quarkus:*
   ```

   The same check for Agroal must also be empty:

   ```bash
   mvn -B -f lib/key-vault-db-core/pom.xml dependency:tree -Dincludes=io.agroal:*
   mvn -B -f lib/key-vault-db-jpa/pom.xml dependency:tree -Dincludes=io.agroal:*
   ```

   The enforcer executions `ban-quarkus-and-agroal` in both modules enforce the
   same rule during every build.

6. **Deploy.** Activate the release profile and supply the target URL:

   ```bash
   mvn -B -f lib/pom.xml -Prelease \
     -Drelease.repository.url=https://repo.example.org/releases \
     clean deploy
   ```

   This publishes the four artifacts in reactor order:
   `keyvaultdb-core`, `keyvaultdb-jpa`, `keyvaultdb`, `keyvaultdb-deployment`
   (each with its `-sources.jar` and `-javadoc.jar`). Add
   `-Drelease.repository.id=<id>` when the server id is not `releases`.

7. **Verify the installed coordinates.** For each coordinate, the `1.0.0`
   directory must contain the main jar, the sources jar and the Javadoc jar:

   ```bash
   for a in keyvaultdb-core keyvaultdb-jpa keyvaultdb keyvaultdb-deployment; do
     ls ~/.m2/repository/com/dbsealedsets/$a/1.0.0/
   done
   ```

   The installed POMs are flattened: they must not contain a `<parent>` that
   points at the local-only aggregator POMs.

8. **Tag the release.** Create an annotated tag on the release commit and push
   it:

   ```bash
   git tag -a v1.0.0 -m "Release v1.0.0"
   git push origin v1.0.0
   ```

9. **Bump to the next development version.** After the tag, update the POMs on
   `main` to the next version (for example `1.1.0-SNAPSHOT`) and commit. Re-run
   the check from step 1 with the released `1.0.0` as the previous version to
   make sure no POM still points at the tag.
