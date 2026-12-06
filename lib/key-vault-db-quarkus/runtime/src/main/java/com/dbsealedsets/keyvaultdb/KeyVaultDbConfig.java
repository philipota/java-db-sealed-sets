package com.dbsealedsets.keyvaultdb;

import io.quarkus.runtime.annotations.ConfigPhase;
import io.quarkus.runtime.annotations.ConfigRoot;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import io.smallrye.config.WithName;

import java.util.Optional;

/** Configuration of the extension. All key paths point to files containing 32 raw
 *  bytes or 32 bytes encoded in base64.
 *
 *  <p>The table name is built from {@code table-prefix} and {@code schema}; both
 *  values are validated when the {@link KeyVaultTableName} bean is created. */
@ConfigRoot(phase = ConfigPhase.RUN_TIME)
@ConfigMapping(prefix = "quarkus.key-vault-db")
public interface KeyVaultDbConfig {

    /** Path to the file holding the current AES-256 key (32 raw bytes or base64). */
    @WithName("master-key-path")
    String masterKeyPath();

    /** Optional path to the previous AES-256 key, used only for reads. */
    @WithName("previous-key-path")
    Optional<String> previousKeyPath();

    /** Logical version of the current key; defaults to {@code 1}. */
    @WithName("current-version")
    @WithDefault("1")
    int currentVersion();

    /** Prefix of the single table used by the extension. Absent or empty means the
     *  default {@code kv_}. Any other value must match
     *  {@code ^[A-Za-z_][A-Za-z0-9_]*$}. */
    @WithName("table-prefix")
    Optional<String> tablePrefix();

    /** Optional schema. Empty (the default) means the datasource's default
     *  schema. Must match {@code ^[A-Za-z_][A-Za-z0-9_]*$} when set. */
    @WithName("schema")
    Optional<String> schema();

    /** What to do with the Key Vault DB schema at startup: {@code none},
     *  {@code validate} (default) or {@code migrate}. Any other value fails
     *  startup with a {@code VALIDATION} error. */
    @WithName("schema-management")
    @WithDefault("validate")
    String schemaManagement();

    /** How long to wait for the Liquibase changelog lock, in seconds. */
    @WithName("migration-lock-wait-seconds")
    @WithDefault("30")
    int migrationLockWaitSeconds();

    /** Maximum number of attempts for a transient Liquibase migration failure. */
    @WithName("migration-attempts")
    @WithDefault("3")
    int migrationAttempts();
}
