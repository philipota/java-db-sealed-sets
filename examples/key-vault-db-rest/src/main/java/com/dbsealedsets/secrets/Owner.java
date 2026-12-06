package com.dbsealedsets.secrets;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * An owner provisioned by an administrator. Identity is the UUID only: there is
 * deliberately no name and no email, so no unique constraint on either.
 */
@Entity
@Table(name = "owners")
public class Owner {
    @Id
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, nullable = false)
    public UUID id;

    @Convert(converter = EpochMicrosConverter.class)
    @Column(name = "created_at", nullable = false)
    public OffsetDateTime createdAt;

    /** Monotonic version embedded in owner JWTs as the "tv" claim; bumping it revokes old tokens. */
    @Column(name = "token_version", nullable = false)
    public int tokenVersion = 1;

    /** Observability only: when the last token (new or rotated) was issued for this owner. */
    @Convert(converter = EpochMicrosConverter.class)
    @Column(name = "last_token_issued_at")
    public OffsetDateTime lastTokenIssuedAt;

    @PrePersist
    void prePersist() {
        if (id == null) id = UuidV7.generate();
        if (createdAt == null) createdAt = OffsetDateTime.now();
    }
}
