package com.dbsealedsets.secrets;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public record PqIdentity(
        UUID subject,
        Set<String> groups,
        String jti,
        Integer tv,
        Instant issuedAt,
        Instant expiresAt
) {
}
