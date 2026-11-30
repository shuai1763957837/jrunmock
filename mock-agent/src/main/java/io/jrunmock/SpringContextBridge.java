package io.jrunmock;

/**
 * Static holder for the provider-side Spring {@code ApplicationContext}. The context is
 * captured by {@link SpringContextLocator} after attach (ContextLoader, shutdown hooks,
 * JMX, static fields) and by {@link SpringContextCaptureAdvice} on a later bean
 * resolution or servlet request. {@link #set(Object)} remains available for an explicit
 * inject such as Arthas. The {@code /invoke} endpoint reads the holder on every forwarded
 * call; {@code jrunmock localcall enable} polls {@code /health} to confirm availability.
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

    /** Package-visible reset so tests can share a JVM without leaking capture state. */
    static synchronized void clearForTesting() {
        applicationContext = null;
        captureEnabled = true;
    }
}
