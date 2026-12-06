package com.dbsealedsets.secrets;

import jakarta.enterprise.context.RequestScoped;
import java.util.UUID;

/**
 * Request-scoped holder for the UUID of the JWT subject of the current request.
 * Defaults to the zero UUID when there is no authenticated subject.
 */
@RequestScoped
public class AuditActorContext {
    public static final UUID ZERO = UUID.fromString("00000000-0000-0000-0000-000000000000");

    private UUID actorOwnerId = ZERO;

    public UUID getActorOwnerId() {
        return actorOwnerId;
    }

    public void setActorOwnerId(UUID id) {
        actorOwnerId = (id == null) ? ZERO : id;
    }

    public void clear() {
        actorOwnerId = ZERO;
    }
}
