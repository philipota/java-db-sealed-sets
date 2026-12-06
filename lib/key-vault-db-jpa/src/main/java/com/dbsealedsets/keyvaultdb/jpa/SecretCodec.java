package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import com.dbsealedsets.keyvaultdb.KeyVaultLimits;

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

/**
 * Serialises the secret map to the byte array encrypted by the AEAD.
 *
 * <p>Wire format (version 1), all integers big-endian:
 * <pre>
 *   magic            4 bytes   0x4B564431
 *   format version   1 byte    0x01
 *   entry count      int
 *   for each entry:
 *     key length     int
 *     key bytes      UTF-8
 *     present        1 byte    0 = null value, 1 = value follows
 *     value length   int       only when present = 1
 *     value bytes    UTF-8     only when present = 1
 * </pre>
 *
 * <p>The decoder also accepts the pre-magic legacy layout ({@code int count},
 * then {@code writeUTF(key)}, {@code writeBoolean(present)}, optional
 * {@code writeUTF(value)}) so rows written by earlier versions remain readable.
 *
 * <p>Encoding validates the documented limits before writing a single byte.
 * Decoding never trusts a stored length: every length is range-checked against
 * the limits and the remaining input before an array is allocated.
 */
final class SecretCodec {

    private static final int MAGIC = 0x4B564431;
    private static final int FORMAT_VERSION = 1;
    private static final int HEADER_BYTES = 4 + 1 + 4;

    private static final String UNREADABLE = "Stored secret set cannot be decrypted";

    private SecretCodec() {
    }

    static byte[] encode(Map<String, String> secrets) {
        KeyVaultValidation.requireSecrets(secrets);
        Map<String, String> ordered = new TreeMap<>(secrets);

        long plaintextSize = HEADER_BYTES;
        for (Map.Entry<String, String> entry : ordered.entrySet()) {
            plaintextSize += 4L + KeyVaultValidation.utf8Length(entry.getKey()) + 1L;
            if (entry.getValue() != null) {
                plaintextSize += 4L + KeyVaultValidation.utf8Length(entry.getValue());
            }
        }
        KeyVaultValidation.requirePlaintextSize(plaintextSize);

        ByteArrayOutputStream bytes = new ByteArrayOutputStream((int) plaintextSize);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeByte(FORMAT_VERSION);
            out.writeInt(ordered.size());
            for (Map.Entry<String, String> entry : ordered.entrySet()) {
                byte[] key = entry.getKey().getBytes(StandardCharsets.UTF_8);
                out.writeInt(key.length);
                out.write(key);
                String value = entry.getValue();
                if (value == null) {
                    out.writeByte(0);
                } else {
                    byte[] valueBytes = value.getBytes(StandardCharsets.UTF_8);
                    out.writeByte(1);
                    out.writeInt(valueBytes.length);
                    out.write(valueBytes);
                }
            }
        } catch (IOException e) {
            // ByteArrayOutputStream does not perform I/O, but keep a stable wrapper.
            throw new KeyVaultDbException(KeyVaultErrorCode.INTERNAL,
                    "Secret set cannot be encoded", e);
        }
        return bytes.toByteArray();
    }

    static Map<String, String> decode(byte[] plain) {
        if (plain == null || plain.length > KeyVaultLimits.MAX_PLAINTEXT_BYTES) {
            throw unreadable(null);
        }
        Map<String, String> secrets;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(plain))) {
            int first = in.readInt();
            if (first == MAGIC) {
                if (in.readUnsignedByte() != FORMAT_VERSION) {
                    throw unreadable(null);
                }
                int size = in.readInt();
                if (size < 0 || size > KeyVaultLimits.MAX_ENTRIES) {
                    throw unreadable(null);
                }
                secrets = decodeVersion1(in, size);
            } else {
                // Legacy fallback: rows written before the magic/version header used
                // `int count` directly, so accept them to keep old data readable.
                if (first < 0 || first > KeyVaultLimits.MAX_ENTRIES) {
                    throw unreadable(null);
                }
                secrets = decodeLegacy(in, first);
            }
            if (in.available() != 0) {
                throw unreadable(null);
            }
        } catch (IOException e) {
            throw unreadable(e);
        }
        return Collections.unmodifiableMap(secrets);
    }

    private static Map<String, String> decodeVersion1(DataInputStream in, int size)
            throws IOException {
        Map<String, String> secrets = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            int keyLength = in.readInt();
            if (keyLength < 0 || keyLength > KeyVaultLimits.MAX_KEY_BYTES
                    || keyLength > in.available()) {
                throw unreadable(null);
            }
            byte[] keyBytes = new byte[keyLength];
            in.readFully(keyBytes);
            String key = new String(keyBytes, StandardCharsets.UTF_8);

            int present = in.readUnsignedByte();
            if (present == 0) {
                secrets.put(key, null);
            } else if (present == 1) {
                int valueLength = in.readInt();
                if (valueLength < 0 || valueLength > KeyVaultLimits.MAX_VALUE_BYTES
                        || valueLength > in.available()) {
                    throw unreadable(null);
                }
                byte[] valueBytes = new byte[valueLength];
                in.readFully(valueBytes);
                secrets.put(key, new String(valueBytes, StandardCharsets.UTF_8));
            } else {
                throw unreadable(null);
            }
        }
        return secrets;
    }

    private static Map<String, String> decodeLegacy(DataInputStream in, int size)
            throws IOException {
        Map<String, String> secrets = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            String key = in.readUTF();
            if (KeyVaultValidation.utf8Length(key) > KeyVaultLimits.MAX_KEY_BYTES) {
                throw unreadable(null);
            }
            if (in.readBoolean()) {
                String value = in.readUTF();
                if (KeyVaultValidation.utf8Length(value) > KeyVaultLimits.MAX_VALUE_BYTES) {
                    throw unreadable(null);
                }
                secrets.put(key, value);
            } else {
                secrets.put(key, null);
            }
        }
        return secrets;
    }

    static byte[] aad(UUID ownerId, UUID setId) {
        return (ownerId + ":" + setId).getBytes(StandardCharsets.UTF_8);
    }

    private static KeyVaultDbException unreadable(Throwable cause) {
        return new KeyVaultDbException(KeyVaultErrorCode.UNREADABLE, UNREADABLE, cause);
    }
}
