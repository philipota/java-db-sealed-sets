package com.dbsealedsets.keyvaultdb.it

import io.quarkus.test.junit.QuarkusTestProfile

/**
 * Runs one test class with a non-default table prefix. The datasource stays the
 * one selected by the build (H2 locally, PostgreSQL/MariaDB in CI), so the
 * profile only changes the extension configuration.
 */
class PrefixTestProfile : QuarkusTestProfile {

    override fun getConfigOverrides(): Map<String, String> =
        mapOf("quarkus.key-vault-db.table-prefix" to "demo_")
}
