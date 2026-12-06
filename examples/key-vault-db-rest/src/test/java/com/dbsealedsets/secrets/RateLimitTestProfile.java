package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTestProfile;
import java.util.Map;

public class RateLimitTestProfile implements QuarkusTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of(
                "secrets.rate-limit.enabled", "true",
                "secrets.rate-limit.max-requests-per-minute", "2");
    }
}
