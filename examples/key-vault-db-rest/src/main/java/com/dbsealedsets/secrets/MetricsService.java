package com.dbsealedsets.secrets;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.concurrent.TimeUnit;

/**
 * Business metrics for sealed-set operations and key rotation.
 *
 * <p>Counters are declared with their final Prometheus {@code _total} suffix so the
 * exported names are exactly the ones published in the production dashboards.
 */
@ApplicationScoped
public class MetricsService {

    public static final String OPERATIONS = "sealed_sets_operations_total";
    public static final String ROTATION = "sealed_sets_rotation_total";
    public static final String DECRYPT_ERRORS = "sealed_sets_decrypt_errors_total";
    public static final String OPERATION_DURATION = "sealed_sets_operation_duration_seconds";

    @Inject
    MeterRegistry registry;

    /** Action that produces a value and may throw a checked exception. */
    @FunctionalInterface
    public interface CheckedSupplier<T> {
        T get() throws Exception;
    }

    /**
     * Required API: run {@code action} and record the outcome for {@code operation}.
     * A runtime failure flips the outcome to {@code failure} before being propagated.
     */
    public void operation(String operation, boolean success, Runnable action) {
        long start = System.nanoTime();
        boolean ok = success;
        try {
            if (action != null) {
                action.run();
            }
        } catch (RuntimeException | Error e) {
            ok = false;
            throw e;
        } finally {
            record(operation, ok, start);
        }
    }

    /**
     * Checked-exception-friendly variant used by services whose methods declare
     * {@code throws Exception}. The outcome is derived from whether the action
     * completed normally.
     */
    public <T> T operation(String operation, CheckedSupplier<T> action) throws Exception {
        long start = System.nanoTime();
        boolean ok = false;
        try {
            T result = action.get();
            ok = true;
            return result;
        } finally {
            record(operation, ok, start);
        }
    }

    /** Record one key-rotation attempt. */
    public void rotation(boolean success) {
        Counter.builder(ROTATION)
                .description("Secret-set key rotations")
                .tag("outcome", outcome(success))
                .register(registry)
                .increment();
    }

    /** Record a decryption failure (bad blob, wrong key, unsupported key version). */
    public void decryptError() {
        Counter.builder(DECRYPT_ERRORS)
                .description("Secret-set decryption failures")
                .register(registry)
                .increment();
    }

    private void record(String operation, boolean success, long startNanos) {
        String outcome = outcome(success);
        Counter.builder(OPERATIONS)
                .description("Secret-set operations")
                .tag("operation", operation)
                .tag("outcome", outcome)
                .register(registry)
                .increment();
        Timer.builder(OPERATION_DURATION)
                .description("Secret-set operation duration")
                .tag("operation", operation)
                .tag("outcome", outcome)
                .register(registry)
                .record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
    }

    private static String outcome(boolean success) {
        return success ? "success" : "failure";
    }
}
