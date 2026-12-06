package com.dbsealedsets.secrets;

import java.security.PrivateKey;
import java.security.PublicKey;

/**
 * Post-quantum (ML-DSA-65, FIPS 204) key material used to sign and verify the
 * {@code pq_sig} carried in the JWT header. Implementations must never log key
 * material.
 */
public interface PqKeyMaterial {

    /** {@code true} when both the private and public keys could be loaded. */
    boolean available();

    /** The ML-DSA-65 private key, or {@code null} when unavailable. */
    PrivateKey privateKey();

    /** The ML-DSA-65 public key, or {@code null} when unavailable. */
    PublicKey publicKey();
}
