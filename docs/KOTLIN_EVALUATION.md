---
title: "Kotlin evaluation"
---

# Kotlin rewrite evaluation for the Key Vault DB library

## Summary

**No, not now. Keep the library in Java.**

The library is a small, stable Quarkus/JPA extension with a narrow Tink crypto
surface. A Kotlin rewrite would add cost and consumer-facing trade-offs without
delivering functional gains.

## Context

- The library is split into three Java modules:
  - `lib/key-vault-db-core` — pure Java API (`KeyVaultDb`, `SecretSetInfo`, `KeyProvider`, `KeyVaultTableName`).
  - `lib/key-vault-db-jpa` — JPA/Hibernate implementation (`JpaKeyVaultDb`, `SecretSetEntity`, Liquibase changelog).
  - `lib/key-vault-db-quarkus` — Quarkus extension (CDI wiring, config, `FileKeyProvider`, schema bootstrap).
- It is consumed by **both Java and Kotlin applications** (Java-first public API).
- The public API is small and stable (`KeyVaultDb`).
- It is covered by tests (core 6, JPA 31, runtime 6, REST example 141, sample Java 14, sample Kotlin 14).

See the module READMEs under [`lib/`](https://github.com/philipota/java-db-sealed-sets/tree/main/lib) for the contract and configuration.

## Potential benefits of Kotlin for the library

- **Null-safety** in the implementation (clearer `String?` vs non-null contracts).
- **Concision** (data/value-like types, expression bodies, less boilerplate).
- **Coroutines** for I/O-oriented APIs, if a suspend-first API were a real goal.
- **Kotlin idioms** (extension functions, sealed hierarchies, nicer DSL-like
  builders) for Kotlin consumers.

## Drawbacks and costs

- **`kotlin-stdlib` dependency for all consumers**, including Java-only apps that
  currently depend on a plain Java library.
- **Build complexity**: Kotlin compiler/plugin setup in a Quarkus extension
  (runtime + deployment modules), mixed Java/Kotlin toolchain, IDE/CI nuances.
- **Interop and nullability annotations**: maintaining a Java-friendly API would
  still require care (`@JvmStatic`/`@JvmOverloads` where relevant, explicit
  nullability, binary/API compatibility checks).
- **Regression risk**: encryption, key handling, SQL identifier validation, and
  schema migrations are security-sensitive; a rewrite risks behavior drift.
- **Migration and maintenance cost**: rewriting, revalidating, and then
  maintaining a different language/style for little payoff.
- **No functional gain**: the library's value is its encryption/JPA/Liquibase behavior and
  Quarkus integration, not language features. The current Java API is already
  straightforward to call from Kotlin.

## Recommended alternative

- **Keep the library in Java.**
- Provide a **Kotlin integration example** showing idiomatic usage from Kotlin
  (see [`examples/key-vault-db-sample-kotlin/`](https://github.com/philipota/java-db-sealed-sets/tree/main/examples/key-vault-db-sample-kotlin)).
- If real demand appears, add an **optional Kotlin wrapper module** (separate
  artifact) with Kotlin extensions/suspend helpers, without forcing
  `kotlin-stdlib` or a rewrite on existing Java consumers.
- Do **not** rewrite the core library.

## Conditions that would justify a rewrite

- The owning team becomes **100% Kotlin** and is willing to maintain a Kotlin
  Quarkus extension long term.
- Consumers are also Kotlin-first, so the `kotlin-stdlib` requirement is neutral.
- There is a concrete need for a **coroutine/suspend-native API** that cannot be
  cleanly provided by a small wrapper.
- The API is expected to grow significantly and Kotlin would materially reduce
  maintenance risk (not the case today).
- The migration includes a full regression test plan across the supported databases,
  with compatibility validation for existing Java consumers.

## Conclusion

Keep the Key Vault DB library as Java: it is small, tested, multi-DB, and already
usable from Kotlin. Invest in Kotlin ergonomics at the edges (examples, and only
if needed an optional wrapper) rather than rewriting the core.
