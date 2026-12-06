package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTestProfile;
import java.util.Map;
import java.util.Set;

public class PqJwtTestProfile implements QuarkusTestProfile {
    @Override
    public Set<Class<?>> getEnabledAlternatives() {
        return Set.of(PqTestKeyMaterial.class);
    }

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of();
    }
}
