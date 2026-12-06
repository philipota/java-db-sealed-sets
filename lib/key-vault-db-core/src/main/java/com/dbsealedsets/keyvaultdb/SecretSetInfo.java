package com.dbsealedsets.keyvaultdb;

import java.time.OffsetDateTime;
import java.util.UUID;

/** Metadata of a secret set, returned by {@link KeyVaultDb#listSets(UUID, int, int)}. */
public record SecretSetInfo(
        UUID id,
        String name,
        int keyVersion,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
