# Licenses

## Project license: MIT

**java-db-sealed-sets** is released under the **MIT License**.

Copyright (c) 2026 The java-db-sealed-sets contributors.

The full text is in [LICENSE](LICENSE). This covers the application code, the
reusable library modules under `lib/` (`key-vault-db-core`, `key-vault-db-jpa`,
`key-vault-db-quarkus`), the example applications under `examples/`, the scripts,
the documentation and the deployment manifests in this repository, unless a file
states otherwise.

Third-party dependencies keep their own licenses. The table below is an
OSS-only audit of the main runtime/build/documentation dependencies; it is not a
replacement for the license files shipped by each project.

## OSS-only audit

| Component | License | Notes |
|---|---|---|
| Quarkus 3.15.3 | Apache-2.0 | Application framework and extension runtime. |
| Google Tink Java | Apache-2.0 | `com.google.crypto.tink:tink` (AES-256-GCM AEAD). |
| Hibernate ORM | LGPL-2.1 | JPA implementation used by `key-vault-db-jpa` / Quarkus extension. |
| Liquibase | Apache-2.0 | Schema migrations (pinned to 4.29.2; 5.x Community is FSL and is deliberately not used). |
| PostgreSQL / MariaDB / MySQL / MSSQL / H2 / Oracle JDBC drivers | Project-specific (BSD/LGPL/Apache/MIT/vendor) | Only the drivers you select are used at runtime. |
| Bouncy Castle (`bcprov-jdk18on`) | Bouncy Castle License (MIT-style) | ML-DSA-65 (FIPS 204) JWT signing/verification. |
| Jackson | Apache-2.0 | JSON handling. |
| Jakarta / MicroProfile APIs | EPL-2.0 / Apache-2.0 | API specifications. |
| MkDocs Material | MIT | Documentation site theme (`mkdocs.yml`, `docs/`). |
| svg-pan-zoom | BSD-2-Clause | Mermaid diagram pan/zoom in the docs UI. |
| Mermaid (CDN) | MIT | Diagram rendering in documentation pages. |

## Notes

- This table is informational. When distributing, verify the exact versions and transitive licenses from the build (`mvn` dependency/license reports).
