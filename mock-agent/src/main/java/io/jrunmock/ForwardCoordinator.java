package io.jrunmock;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jrunmock.spi.ForwardHandler;
import io.jrunmock.spi.ForwardRequest;
import io.jrunmock.spi.PluginHost;

/**
 * Dispatches a forward rule either to the core peer {@code /invoke} path or to a plugin handler.
 */
final class ForwardCoordinator {
    private final MockMetrics metrics;
    private final ObjectMapper objectMapper;

    ForwardCoordinator(MockMetrics metrics, ObjectMapper objectMapper) {
        this.metrics = metrics;
        this.objectMapper = objectMapper;
    }

    MockDecision decide(MockRule rule, String className, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader, Object instance) {
        ForwardSpec spec = rule.getForward();
        ForwardHandler handler = PluginHost.findHandler(spec);
        if (handler != null) {
            ForwardRequest request = new ForwardRequest(
                    rule, className, method, parameterTypes, args, returnType, classLoader, instance,
                    JrunmockAgent.typeMatchCache(), metrics, objectMapper);
            return handler.decide(request);
        }
        if (spec.isCoreInvokeMode()) {
            return PeerForward.decide(rule, className, method, parameterTypes, args, returnType, classLoader,
                    JrunmockAgent.typeMatchCache(), metrics);
        }
        throw new IllegalStateException(PluginHost.unsupportedModeMessage(spec.getMode()));
    }
}
