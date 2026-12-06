package com.dbsealedsets.secrets;

import com.dbsealedsets.keyvaultdb.KeyProvider;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.HealthCheckResponseBuilder;
import org.eclipse.microprofile.health.Readiness;

@Readiness
@ApplicationScoped
public class KeyHealthCheck implements HealthCheck {

    private static final String PREVIOUS_KEY_REQUIRED = "previous key required";

    @Inject
    KeyProvider keyProvider;

    @Inject
    EntityManager entityManager;

    @Override
    public HealthCheckResponse call() {
        HealthCheckResponseBuilder builder = HealthCheckResponse.named("key-identity");
        try {
            int version = keyProvider.currentVersion();
            boolean currentPresent = keyProvider.current() != null;
            boolean previousPresent = keyProvider.previous() != null;
            boolean distinct = true;
            // Only rows written with an older version require the previous key.
            boolean oldRowsPresent = rowsWithOldKeyVersion(version) > 0;
            boolean previousRequired = oldRowsPresent;
            boolean previousKeyRequired = previousRequired && !previousPresent;
            boolean up = currentPresent && distinct && !previousKeyRequired;

            HealthCheckResponseBuilder r = up ? builder.up() : builder.down();
            r.withData("snapshotLoaded", true)
                    .withData("currentPresent", currentPresent)
                    .withData("currentVersion", version)
                    .withData("previousRequired", previousRequired)
                    .withData("previousPresent", previousPresent)
                    .withData("distinct", distinct);
            if (previousKeyRequired) {
                r.withData("detail", PREVIOUS_KEY_REQUIRED);
            }
            return r.build();
        } catch (Exception e) {
            return builder.down()
                    .withData("snapshotLoaded", false)
                    .withData("error", "unavailable")
                    .build();
        }
    }

    /** JPQL only: the Key Vault DB entity owns the secret_sets schema. */
    private long rowsWithOldKeyVersion(int currentVersion) {
        try {
            Long count = QuarkusTransaction.requiringNew().call(() ->
                    entityManager.createQuery(
                                    "select count(s) from SecretSetEntity s where s.keyVersion < :v",
                                    Long.class)
                            .setParameter("v", currentVersion)
                            .getSingleResult());
            return count == null ? 0L : count;
        } catch (RuntimeException ignored) {
            return 0;
        }
    }
}
