---
title: "Releasing"
---

# Releasing the library

This checklist covers the reusable library modules (`lib/key-vault-db-core`,
`lib/key-vault-db-jpa` and `lib/key-vault-db-quarkus`). The `examples/*`
modules are not published.

## Prerequisites

- JDK 17 or newer and Maven 3.9 or newer (the root POM enforces both).
- A `distributionManagement` section or a release profile that supplies one.
  The repository intentionally does **not** commit repository coordinates;
  define them in your release profile or in `~/.m2/settings.xml` before
  deploying.
- Credentials for the target repository (for example in `~/.m2/settings.xml`).

## Checklist

1. **Bump the reproducible-build timestamp.** Set
   `project.build.outputTimestamp` in the root `pom.xml` and in
   `lib/pom.xml` to the release instant (ISO-8601 UTC, for example
   `2026-06-01T12:00:00Z`). Both files must agree.
2. **Set a non-SNAPSHOT version.** Update the `1.0.0-SNAPSHOT` version in the
   root POM, `lib/pom.xml`, `lib/key-vault-db-quarkus/pom.xml` and in every
   module POM that declares the version explicitly.
3. **Verify the build locally.**

   ```bash
   ./mvnw -B -f lib/pom.xml clean install
   ```

4. **Deploy.** The release profile (or `settings.xml`) must define
   `distributionManagement`. Then run:

   ```bash
   ./mvnw -B -f lib/pom.xml clean deploy
   ```

5. **Verify the published artifacts.** For `keyvaultdb-core`,
   `keyvaultdb-jpa`, `keyvaultdb` and `keyvaultdb-deployment`, confirm that
   the `-sources.jar` and `-javadoc.jar` were uploaded and that each main jar
   contains the expected `Automatic-Module-Name`:

   ```bash
   unzip -p ~/.m2/repository/com/dbsealedsets/keyvaultdb-core/<version>/keyvaultdb-core-<version>.jar \
     META-INF/MANIFEST.MF
   ```

   The installed POMs are flattened: they must not contain a `<parent>` that
   points at the local-only aggregator POMs.
6. **Tag the release.** Create an annotated tag on the release commit and push
   it:

   ```bash
   git tag -a v<version> -m "Release v<version>"
   git push origin v<version>
   ```

7. **Bump back to the next SNAPSHOT** on `main` after the tag.
