package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyVaultDbException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Serialises the secret map to the byte array encrypted by the AEAD. */
final class SecretCodec {

    private static final String UNREADABLE = "Stored secret set cannot be decrypted";

    private SecretCodec() {
    }

    static byte[] encode(Map<String, String> secrets) {
        for (String key : secrets.keySet()) {
            if (key == null) {
                throw new KeyVaultDbException("Secret keys must not be null");
            }
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(secrets.size());
            for (Map.Entry<String, String> entry : new TreeMap<>(secrets).entrySet()) {
                String key = entry.getKey();
                out.writeUTF(key);
                String value = entry.getValue();
                out.writeBoolean(value != null);
                if (value != null) {
                    out.writeUTF(value);
                }
            }
        } catch (IOException e) {
            throw new KeyVaultDbException("Secret set is too large", e);
        }
        return bytes.toByteArray();
    }

    static Map<String, String> decode(byte[] plain) {
        Map<String, String> secrets = new LinkedHashMap<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(plain))) {
            int size = in.readInt();
            if (size < 0) {
                throw new KeyVaultDbException(UNREADABLE);
            }
            for (int i = 0; i < size; i++) {
                String key = in.readUTF();
                secrets.put(key, in.readBoolean() ? in.readUTF() : null);
            }
        } catch (IOException e) {
            throw new KeyVaultDbException(UNREADABLE, e);
        }
        return Collections.unmodifiableMap(secrets);
    }

    static byte[] aad(UUID ownerId, UUID setId) {
        return (ownerId + ":" + setId).getBytes(StandardCharsets.UTF_8);
    }
}
