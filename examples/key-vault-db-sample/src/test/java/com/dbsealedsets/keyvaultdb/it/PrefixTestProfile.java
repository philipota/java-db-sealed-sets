package com.dbsealedsets.keyvaultdb.it;

import io.quarkus.test.junit.QuarkusTestProfile;

import java.util.Map;

/** Runs one test class with a non-default table prefix. The datasource stays the
 *  one selected by the build (H2 locally, PostgreSQL/MariaDB in CI), so the
 *  profile only changes the extension configuration. */
public class PrefixTestProfile implements QuarkusTestProfile {

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of("quarkus.key-vault-db.table-prefix", "demo_");
    }
}
