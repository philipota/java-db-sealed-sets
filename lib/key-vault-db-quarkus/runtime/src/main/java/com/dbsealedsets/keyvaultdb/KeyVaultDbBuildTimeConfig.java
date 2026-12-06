package com.dbsealedsets.keyvaultdb;

import io.quarkus.runtime.annotations.ConfigPhase;
import io.quarkus.runtime.annotations.ConfigRoot;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithName;

import java.util.Optional;

/**
 * Build-time-fixed configuration of the extension.
 *
 * <p>The table prefix and schema determine the physical table name that is
 * baked into Hibernate metadata during static initialization, so they must be
 * identical when the application is built and when it runs. Changing either
 * value requires a rebuild; a runtime-only override cannot change the table
 * Hibernate targets and would silently disagree with the migrator.
 */
@ConfigRoot(phase = ConfigPhase.BUILD_AND_RUN_TIME_FIXED)
@ConfigMapping(prefix = "quarkus.key-vault-db")
public interface KeyVaultDbBuildTimeConfig {

    /** Prefix of the single table used by the extension. Absent or empty means the
     *  default {@code kv_}. Any other value must match
     *  {@code ^[A-Za-z_][A-Za-z0-9_]*$}.
     *
     *  <p>Fixed at build time: changing it requires a rebuild because the physical
     *  name is baked into Hibernate metadata. */
    @WithName("table-prefix")
    Optional<String> tablePrefix();

    /** Optional schema. Empty (the default) means the datasource's default
     *  schema. Must match {@code ^[A-Za-z_][A-Za-z0-9_]*$} when set.
     *
     *  <p>Fixed at build time: changing it requires a rebuild because the physical
     *  schema is baked into Hibernate metadata. */
    @WithName("schema")
    Optional<String> schema();
}
