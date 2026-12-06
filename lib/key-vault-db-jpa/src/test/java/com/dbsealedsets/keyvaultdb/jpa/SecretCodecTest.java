package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import com.dbsealedsets.keyvaultdb.KeyVaultLimits;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SecretCodecTest {

    @Test
    void roundTripsVersion1Format() {
        Map<String, String> input = new LinkedHashMap<>();
        input.put("a", "1");
        input.put("b", null);
        input.put("unicodé", "välue");

        Map<String, String> decoded = SecretCodec.decode(SecretCodec.encode(input));

        assertEquals(input, decoded);
        assertThrows(UnsupportedOperationException.class, () -> decoded.put("x", "y"));
    }

    @Test
    void decodesLegacyFormat() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(2);
            out.writeUTF("a");
            out.writeBoolean(true);
            out.writeUTF("1");
            out.writeUTF("b");
            out.writeBoolean(false);
        }

        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("a", "1");
        expected.put("b", null);

        assertEquals(expected, SecretCodec.decode(bytes.toByteArray()));
    }

    @Test
    void rejectsUnknownVersion() {
        byte[] encoded = SecretCodec.encode(Map.of("a", "1"));
        encoded[4] = 2;
        assertUnreadable(encoded);
    }

    @Test
    void rejectsNegativeLegacyCount() {
        assertUnreadable(intBytes(-1));
    }

    @Test
    void rejectsNegativeCountInVersion1() throws IOException {
        assertUnreadable(header(1, -1));
    }

    @Test
    void rejectsCountAboveLimit() throws IOException {
        assertUnreadable(header(1, KeyVaultLimits.MAX_ENTRIES + 1));
    }

    @Test
    void rejectsLegacyCountAboveLimit() {
        assertUnreadable(intBytes(KeyVaultLimits.MAX_ENTRIES + 1));
    }

    @Test
    void rejectsTruncatedPayload() {
        byte[] encoded = SecretCodec.encode(Map.of("a", "1"));
        assertUnreadable(Arrays.copyOf(encoded, encoded.length - 1));
    }

    @Test
    void rejectsTrailingBytes() {
        byte[] encoded = SecretCodec.encode(Map.of("a", "1"));
        byte[] withTrailing = Arrays.copyOf(encoded, encoded.length + 1);
        withTrailing[encoded.length] = 0x7f;
        assertUnreadable(withTrailing);
    }

    private static void assertUnreadable(byte[] payload) {
        KeyVaultDbException exception = assertThrows(KeyVaultDbException.class,
                () -> SecretCodec.decode(payload));
        assertEquals(KeyVaultErrorCode.UNREADABLE, exception.code());
    }

    private static byte[] header(int version, int count) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(0x4B564431);
            out.writeByte(version);
            out.writeInt(count);
        }
        return bytes.toByteArray();
    }

    private static byte[] intBytes(int value) {
        return new byte[]{
                (byte) (value >>> 24),
                (byte) (value >>> 16),
                (byte) (value >>> 8),
                (byte) value
        };
    }
}
