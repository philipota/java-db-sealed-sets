package com.dbsealedsets.secrets;

import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;

import java.time.OffsetDateTime;

@ApplicationScoped
public class RevokedTokenRepository implements PanacheRepositoryBase<RevokedToken, String> {

    /** True only while the stored denylist entry has not expired. */
    public boolean isActive(String jti, OffsetDateTime now) {
        return findByIdOptional(jti)
                .map(row -> row.expiresAt != null && row.expiresAt.isAfter(now))
                .orElse(false);
    }
}
