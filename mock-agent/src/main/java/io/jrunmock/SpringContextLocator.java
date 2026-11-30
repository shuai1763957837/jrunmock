package io.jrunmock;

/**
 * Attempts to locate the Spring {@code ApplicationContext} in the current JVM. Used by the
 * provider-side mock-agent when the {@code /invoke} endpoint first receives a request and
 * {@link SpringContextBridge} has not yet been populated.
 *
 * <p>Discovery order:
 * <ol>
 *   <li>{@code ContextLoader.getCurrentWebApplicationContext()} — works for traditional WAR deployments</li>
 * </ol>
 *
 * <p>The primary capture path is {@link SpringContextCaptureAdvice} (passive, inside the agent);
 * this locator stays as a ContextLoader fallback for WAR deployments.
 */
public final class SpringContextLocator {
    private static final String CONTEXT_LOADER = "org.springframework.web.context.ContextLoader";
    private static final String GET_CURRENT_METHOD = "getCurrentWebApplicationContext";

    private SpringContextLocator() {
    }

    /**
     * Tries to find and store the ApplicationContext. Returns true if found.
     * This is called lazily from {@code /invoke} when the bridge is empty.
     */
    public static boolean locate() {
        if (SpringContextBridge.isAvailable()) {
            return true;
        }
        return tryContextLoader();
    }

    private static boolean tryContextLoader() {
        try {
            Class<?> loaderClass = Class.forName(CONTEXT_LOADER);
            java.lang.reflect.Method method = loaderClass.getMethod(GET_CURRENT_METHOD);
            Object context = method.invoke(null);
            if (context != null) {
                SpringContextBridge.set(context);
                return true;
            }
        } catch (ClassNotFoundException ignored) {
            // Spring Web not on classpath
        } catch (Exception e) {
            JrunmockAgent.debug("ContextLoader lookup failed: " + e.getMessage());
        }
        return false;
    }
}
