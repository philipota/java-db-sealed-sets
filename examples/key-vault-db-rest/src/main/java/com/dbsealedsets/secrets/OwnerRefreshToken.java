package com.dbsealedsets.secrets;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * A refresh token issued to an owner. The raw token is returned to the caller once and
 * never stored: only its SHA-256 hex digest is persisted. Rotation marks the old row
 * used/revoked and links the successor via {@link #replacedBy}.
 */
@Entity
@Table(name = "owner_refresh_tokens")
public class OwnerRefreshToken {
    @Id
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, nullable = false)
    public UUID id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "owner_id", length = 36, nullable = false)
    public UUID ownerId;

    /** SHA-256 hex digest of the raw token (64 lowercase hex characters). */
    @Column(name = "token_hash", nullable = false, length = 64, unique = true)
    public String tokenHash;

    /** Owner token_version at issue time; a mismatch revokes the refresh token. */
    @Column(name = "token_version", nullable = false)
    public int tokenVersion;

    @Convert(converter = EpochMicrosConverter.class)
    @Column(name = "issued_at", nullable = false)
    public OffsetDateTime issuedAt;

    @Convert(converter = EpochMicrosConverter.class)
    @Column(name = "expires_at", nullable = false)
    public OffsetDateTime expiresAt;

    @Convert(converter = EpochMicrosConverter.class)
    @Column(name = "revoked_at")
    public OffsetDateTime revokedAt;

    /** Id of the refresh token that replaced this one during rotation. */
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "replaced_by", length = 36)
    public UUID replacedBy;

    @Convert(converter = EpochMicrosConverter.class)
    @Column(name = "used_at")
    public OffsetDateTime usedAt;
}
