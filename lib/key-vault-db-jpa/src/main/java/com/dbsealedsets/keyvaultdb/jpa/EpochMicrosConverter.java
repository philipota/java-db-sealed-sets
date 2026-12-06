package com.dbsealedsets.keyvaultdb.jpa;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Persists an {@link Instant} as a BIGINT Unix epoch value in microseconds (UTC).
 * Truncation happens here so every write has the same precision regardless of
 * the platform clock.
 */
@Converter
public class EpochMicrosConverter implements AttributeConverter<Instant, Long> {

    private static final long MICROS_PER_SECOND = 1_000_000L;

    @Override
    public Long convertToDatabaseColumn(Instant value) {
        if (value == null) {
            return null;
        }
        Instant truncated = value.truncatedTo(ChronoUnit.MICROS);
        return truncated.getEpochSecond() * MICROS_PER_SECOND + truncated.getNano() / 1_000L;
    }

    @Override
    public Instant convertToEntityAttribute(Long value) {
        if (value == null) {
            return null;
        }
        long seconds = Math.floorDiv(value, MICROS_PER_SECOND);
        long micros = Math.floorMod(value, MICROS_PER_SECOND);
        return Instant.ofEpochSecond(seconds, micros * 1_000L);
    }
}
