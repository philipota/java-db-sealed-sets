package com.dbsealedsets.secrets;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Alternative;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Security;

@ApplicationScoped
@Alternative
public class PqTestKeyMaterial implements PqKeyMaterial {
    public static final KeyPair KEY_PAIR;

    static {
        if (Security.getProvider("BC") == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("ML-DSA-65", "BC");
            KEY_PAIR = kpg.generateKeyPair();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private final KeyPair kp = KEY_PAIR;

    public PqTestKeyMaterial() {
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public java.security.PrivateKey privateKey() {
        return kp.getPrivate();
    }

    @Override
    public java.security.PublicKey publicKey() {
        return kp.getPublic();
    }
}
