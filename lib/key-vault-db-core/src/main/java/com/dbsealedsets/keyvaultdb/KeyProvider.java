package com.dbsealedsets.keyvaultdb;

import com.google.crypto.tink.Aead;

/**
 * Source of the AES-256-GCM keys used by the JPA-backed implementation.
 *
 * <p>Pure interface: implementations may load keys from files (Quarkus
 * extension) or supply fixed keys (tests).
 */
public interface KeyProvider {

    /** AEAD used for writes. */
    Aead current();

    /** AEAD used for reads of rows whose {@code key_version} is the previous
     *  version, or {@code null} if no previous key is configured. */
    Aead previous();

    /** Logical version of the current key. */
    int currentVersion();

    /** Resolves the AEAD matching {@code version}; returns {@code null} when the
     *  version is no longer supported. */
    default Aead keyFor(int version) {
        if (version == currentVersion()) {
            return current();
        }
        if (previous() != null && version == currentVersion() - 1) {
            return previous();
        }
        return null;
    }
}