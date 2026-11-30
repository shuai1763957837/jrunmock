package io.jrunmock;

/**
 * Generic peer-forward path: POST the intercepted call to another agent's {@code /invoke}
 * endpoint and map the result back into the caller's type system.
 */
public final class PeerForward {
    private PeerForward() {
    }

    public static MockDecision decide(
            MockRule rule,
            String className,
            String method,
            String[] parameterTypes,
            Object[] args,
            Class<?> returnType,
            ClassLoader classLoader,
            TypeMatchCache cache,
            MockMetrics metrics) {
        ForwardSpec spec = rule.getForward();
        String iface = spec.getTargetInterface();
        if (iface == null && cache != null) {
            TypeMatchCache.Entry entry = cache.find(className, rule.getId());
            if (entry != null) {
                iface = entry.getInterfaceName();
            }
        }
        try {
            Object result = ForwardClient.invoke(spec, iface, method, parameterTypes, args, returnType, classLoader);
            if (metrics != null) {
                metrics.record(rule.getId(), args, "forward");
            }
            return new MockDecision(rule, result, null);
        } catch (ForwardException e) {
            Throwable businessEx = MockRuntime.createThrowable(new ThrowSpec(e.getExceptionClass(), e.getMessage()), classLoader);
            if (metrics != null) {
                metrics.record(rule.getId(), args, "forward-exception");
            }
            return new MockDecision(rule, null, businessEx);
        } catch (Throwable e) {
            if (metrics != null) {
                metrics.record(rule.getId(), args, "forward-error");
            }
            if (spec.isFallbackOnError()) {
                MockRuntime.debug("forward failed, falling back to original: " + e.getMessage());
                return null;
            }
            return new MockDecision(rule, null, e);
        }
    }
}
