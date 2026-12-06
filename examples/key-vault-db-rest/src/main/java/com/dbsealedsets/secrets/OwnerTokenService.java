package com.dbsealedsets.secrets;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.List;
import java.util.UUID;

/** Signs the short-lived bearer token handed to an owner when it is created. */
@ApplicationScoped
public class OwnerTokenService {
    @Inject
    PqJwtService pqJwtService;

    @ConfigProperty(name = "secrets.owner-token.ttl-seconds", defaultValue = "3600")
    long ttlSeconds;

    public String issue(UUID ownerId, int tokenVersion) {
        return pqJwtService.issue(ownerId, tokenVersion, List.of("user"));
    }

    public long ttlSeconds() {
        return pqJwtService.ttlSeconds();
    }
}
