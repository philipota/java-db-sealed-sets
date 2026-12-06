package com.dbsealedsets.secrets;

import jakarta.enterprise.context.RequestScoped;

@RequestScoped
public class PqIdentityContext {
    private PqIdentity identity;

    public void set(PqIdentity identity) {
        this.identity = identity;
    }

    public PqIdentity get() {
        return identity;
    }

    public void clear() {
        identity = null;
    }
}
