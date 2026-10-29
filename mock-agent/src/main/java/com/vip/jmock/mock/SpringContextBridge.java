package com.vip.jmock.mock;

/**
 * Static holder for the provider-side Spring {@code ApplicationContext}. The context is
 * captured passively inside the target JVM by {@link SpringContextCaptureAdvice} (first
 * bean resolution or servlet request after attach), then read by the {@code /invoke}
 * endpoint on every forwarded call. {@code jm localcall enable} polls {@code /health}
 * to confirm availability.
 *
 * <p>The context is stored as {@code Object} to avoid a compile-time dependency on Spring —
 * all method calls go through reflection.
 */
public final class SpringContextBridge {
    private static volatile Object applicationContext;
    private static volatile boolean captureEnabled = true;

    private SpringContextBridge() {
    }

    public static void set(Object context) {
        applicationContext = context;
    }

    /**
     * First-writer-wins capture entry. After the first successful write the capture
     * gate flips off so the advice becomes a single volatile read (idempotent no-op).
     */
    public static synchronized void setIfAbsent(Object context) {
        if (context != null && applicationContext == null) {
            applicationContext = context;
            captureEnabled = false;
        }
    }

    public static boolean isCaptureEnabled() {
        return captureEnabled;
    }

    public static Object get() {
        return applicationContext;
    }

    public static boolean isAvailable() {
        return applicationContext != null;
    }
}
