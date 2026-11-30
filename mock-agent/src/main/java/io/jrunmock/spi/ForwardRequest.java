package io.jrunmock.spi;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jrunmock.ForwardSpec;
import io.jrunmock.MockMetrics;
import io.jrunmock.MockRule;
import io.jrunmock.TypeMatchCache;

/**
 * Context passed to {@link ForwardHandler#decide}.
 */
public final class ForwardRequest {
    private final MockRule rule;
    private final String className;
    private final String method;
    private final String[] parameterTypes;
    private final Object[] args;
    private final Class<?> returnType;
    private final ClassLoader classLoader;
    private final Object instance;
    private final TypeMatchCache typeMatchCache;
    private final MockMetrics metrics;
    private final ObjectMapper objectMapper;

    public ForwardRequest(
            MockRule rule,
            String className,
            String method,
            String[] parameterTypes,
            Object[] args,
            Class<?> returnType,
            ClassLoader classLoader,
            Object instance,
            TypeMatchCache typeMatchCache,
            MockMetrics metrics,
            ObjectMapper objectMapper) {
        this.rule = rule;
        this.className = className;
        this.method = method;
        this.parameterTypes = parameterTypes;
        this.args = args;
        this.returnType = returnType;
        this.classLoader = classLoader;
        this.instance = instance;
        this.typeMatchCache = typeMatchCache;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
    }

    public MockRule getRule() {
        return rule;
    }

    public ForwardSpec getSpec() {
        return rule.getForward();
    }

    public String getClassName() {
        return className;
    }

    public String getMethod() {
        return method;
    }

    public String[] getParameterTypes() {
        return parameterTypes;
    }

    public Object[] getArgs() {
        return args;
    }

    public Class<?> getReturnType() {
        return returnType;
    }

    public ClassLoader getClassLoader() {
        return classLoader;
    }

    public Object getInstance() {
        return instance;
    }

    public TypeMatchCache getTypeMatchCache() {
        return typeMatchCache;
    }

    public MockMetrics getMetrics() {
        return metrics;
    }

    public ObjectMapper getObjectMapper() {
        return objectMapper;
    }
}
