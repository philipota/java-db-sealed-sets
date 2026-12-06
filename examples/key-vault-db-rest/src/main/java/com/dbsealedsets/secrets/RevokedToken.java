package com.dbsealedsets.secrets;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;

/** A revoked JWT id. Rows are kept only until {@link #expiresAt} (denylist TTL). */
@Entity
@Table(name = "revoked_tokens")
public class RevokedToken {
    @Id
    @Column(name = "jti", nullable = false, length = 64)
    public String jti;

    @Convert(converter = EpochMicrosConverter.class)
    @Column(name = "revoked_at", nullable = false)
    public OffsetDateTime revokedAt;

    @Convert(converter = EpochMicrosConverter.class)
    @Column(name = "expires_at", nullable = false)
    public OffsetDateTime expiresAt;
}
