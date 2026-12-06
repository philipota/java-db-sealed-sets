package com.dbsealedsets.secrets;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;

/**
 * Single-row (id = 1) global revocation state. Admin tokens issued before
 * {@link #adminRevokedBefore} are rejected. Owner tokens use their "tv" claim instead.
 */
@Entity
@Table(name = "token_revocation_state")
public class TokenRevocationState {
    @Id
    public Integer id;

    @Convert(converter = EpochMicrosConverter.class)
    @Column(name = "admin_revoked_before")
    public OffsetDateTime adminRevokedBefore;
}
