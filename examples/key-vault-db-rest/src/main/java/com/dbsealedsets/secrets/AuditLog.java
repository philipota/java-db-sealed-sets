package com.dbsealedsets.secrets;
import jakarta.persistence.*;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
/** ONE ROW = ONE AUDIT EVENT. */
@Entity @Table(name="audit_log")
public class AuditLog extends io.quarkus.hibernate.orm.panache.PanacheEntityBase {
    @Id @JdbcTypeCode(SqlTypes.VARCHAR) @Column(name="id", length=36, nullable=false) public UUID id;
    @Convert(converter = EpochMicrosConverter.class) @Column(name="occurred_at", nullable=false) public OffsetDateTime occurredAt;
    @JdbcTypeCode(SqlTypes.VARCHAR) @Column(name="actor_owner_id", length=36, nullable=false) public UUID actorOwnerId;
    @JdbcTypeCode(SqlTypes.VARCHAR) @Column(name="target_owner_id", length=36, nullable=false) public UUID targetOwnerId;
    @JdbcTypeCode(SqlTypes.VARCHAR) @Column(name="set_id", length=36) public UUID setId;
    @Column(nullable=false, length=64) public String action;
    @Column(name="key_name", length=128) public String keyName;
    @Column(nullable=false) public boolean success;
    @Column(length=1024) public String detail;
    @PrePersist void prePersist(){ if (id == null) id = UuidV7.generate(); if (occurredAt == null) occurredAt = OffsetDateTime.now(); }
}
