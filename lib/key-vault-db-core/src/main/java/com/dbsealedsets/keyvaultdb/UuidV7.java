package com.dbsealedsets.keyvaultdb;

import java.security.SecureRandom;
import java.util.UUID;

/** Minimal UUIDv7 generator (time-ordered, 74 random bits). */
public final class UuidV7 {
    private static final SecureRandom RNG = new SecureRandom();

    private UuidV7() {
    }

    public static UUID generate() {
        byte[] v = new byte[16];
        RNG.nextBytes(v);
        long ts = System.currentTimeMillis();
        v[0] = (byte) ((ts >> 40) & 0xff);
        v[1] = (byte) ((ts >> 32) & 0xff);
        v[2] = (byte) ((ts >> 24) & 0xff);
        v[3] = (byte) ((ts >> 16) & 0xff);
        v[4] = (byte) ((ts >> 8) & 0xff);
        v[5] = (byte) (ts & 0xff);
        v[6] = (byte) ((v[6] & 0x0f) | 0x70);
        v[8] = (byte) ((v[8] & 0x3f) | 0x80);
        long msb = 0;
        long lsb = 0;
        for (int i = 0; i < 8; i++) {
            msb = (msb << 8) | (v[i] & 0xff);
        }
        for (int i = 8; i < 16; i++) {
            lsb = (lsb << 8) | (v[i] & 0xff);
        }
        return new UUID(msb, lsb);
    }
}
