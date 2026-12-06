package com.dbsealedsets.secrets;

import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;

import java.time.OffsetDateTime;
import java.util.Optional;

@ApplicationScoped
public class TokenRevocationStateRepository implements PanacheRepositoryBase<TokenRevocationState, Integer> {

    public static final int STATE_ID = 1;

    public Optional<OffsetDateTime> cutoff() {
        return findByIdOptional(STATE_ID).map(state -> state.adminRevokedBefore);
    }
}
