package com.dbsealedsets.secrets;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.util.Objects;

/**
 * One fixed-window rate-limit counter per (principal, window). Both columns
 * form the composite primary key.
 */
@Entity
@Table(name = "rate_limit_counters")
@IdClass(RateLimitCounter.Key.class)
public class RateLimitCounter {

    @Id
    @Column(name = "principal", length = 160, nullable = false)
    public String principal;

    @Id
    @Column(name = "window_start", nullable = false)
    public long windowStart;

    @Column(name = "request_count", nullable = false)
    public int requestCount;

    public static class Key implements Serializable {
        public String principal;
        public long windowStart;

        public Key() {
        }

        public Key(String principal, long windowStart) {
            this.principal = principal;
            this.windowStart = windowStart;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Key key)) return false;
            return windowStart == key.windowStart && Objects.equals(principal, key.principal);
        }

        @Override
        public int hashCode() {
            return Objects.hash(principal, windowStart);
        }
    }
}
