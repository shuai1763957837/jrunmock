package io.jrunmock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.lang.reflect.Constructor;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class MockRuntime {
    private final RuleRegistry registry;
    private final ObjectMapper objectMapper;
    private final MockMetrics metrics;
    private final ConcurrentHashMap<String, AtomicLong> scriptHits = new ConcurrentHashMap<String, AtomicLong>();

    // Thread tracking: which threads are currently inside decide()
    private static final ConcurrentHashMap<Thread, DecisionEntry> activeDecisions = new ConcurrentHashMap<Thread, DecisionEntry>();

    public MockRuntime(RuleRegistry registry, ObjectMapper objectMapper) {
        this(registry, objectMapper, new MockMetrics());
    }

    private final ForwardCoordinator forwards;

    public MockRuntime(RuleRegistry registry, ObjectMapper objectMapper, MockMetrics metrics) {
        this.registry = registry;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        this.forwards = new ForwardCoordinator(metrics, objectMapper);
    }

    public MockDecision decide(String className, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader) {
        return decide(className, method, parameterTypes, args, returnType, classLoader, null);
    }

    public MockDecision decide(String className, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader, Object instance) {
        // Track thread entry for /threads diagnostics
        Thread currentThread = Thread.currentThread();
        activeDecisions.put(currentThread, new DecisionEntry(currentThread.getName(), className, method, System.currentTimeMillis()));
        try {
            return decideInternal(className, method, parameterTypes, args, returnType, classLoader, instance);
        } finally {
            activeDecisions.remove(currentThread);
        }
    }

    private MockDecision decideInternal(String className, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader, Object instance) {
        // Normalize CGLIB proxy names so rules targeting the original class still match
        String normalized = JrunmockAgent.isCglibProxy(className) ? JrunmockAgent.cglibOriginalName(className) : className;
        List<MockRule> candidates = registry.candidates(normalized, method, parameterTypes);
        for (MockRule rule : candidates) {
            if (!WhenMatcher.matches(rule, args, instance)) {
                continue;
            }
            if (rule.acquireHit() == 0) {
                continue;
            }
            MockDecision decision;
            try {
                decision = applyMatchedRule(rule, normalized, method, parameterTypes, args, returnType, classLoader, instance);
            } catch (RuntimeException e) {
                rule.releaseHit();
                throw e;
            } catch (Error e) {
                rule.releaseHit();
                throw e;
            }
            if (decision == null) {
                rule.releaseHit();
            }
            return decision;
        }
        return null;
    }

    private MockDecision applyMatchedRule(MockRule rule, String className, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader, Object instance) {
        if (rule.isForward()) {
            return forwards.decide(rule, className, method, parameterTypes, args, returnType, classLoader, instance);
        }
        if (rule.isCli()) {
            return decideCli(rule, className, method, parameterTypes, args, returnType, classLoader);
        }
        if (rule.getThrowsSpec() != null) {
            MockDecision decision = new MockDecision(rule, null, createThrowable(rule.getThrowsSpec(), classLoader));
            metrics.record(rule.getId(), args, "throw");
            return decision;
        }
        if (rule.getScript() != null) {
            return decideScript(rule, className, method, parameterTypes, args, returnType, classLoader, instance);
        }
        try {
            Type effectiveReturnType = resolveEffectiveReturnType(rule, returnType, classLoader);
            Object returnValue;
            if (effectiveReturnType instanceof Class) {
                returnValue = convertReturn(rule.getReturns(), (Class<?>) effectiveReturnType);
            } else {
                returnValue = convertReturnGeneric(rule.getReturns(), effectiveReturnType, classLoader);
            }
            MockDecision decision = new MockDecision(rule, returnValue, null);
            metrics.record(rule.getId(), args, "return");
            return decision;
        } catch (Exception e) {
            metrics.record(rule.getId(), args, "deserialize-error");
            debug("mock rule " + rule.getId() + " return deserialization failed: " + e.getMessage());
            return null;
        }
    }

    private MockDecision decideScript(MockRule rule, String className, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader, Object instance) {
        long hit = nextScriptHit(rule.getId());
        MockScriptDecision decision;
        try {
            String returnTypeStr = rule.getReturnType() != null && !rule.getReturnType().trim().isEmpty()
                    ? rule.getReturnType()
                    : typeName(returnType);
            decision = MockScriptEvaluator.evaluate(rule.getScript(), rule.getId(), className, method, parameterTypes, args, returnTypeStr, hit, instance);
        } catch (Exception e) {
            metrics.record(rule.getId(), args, "script-error");
            debug("script evaluation error for rule " + rule.getId() + ": " + e.getMessage());
            return null;
        } catch (Throwable t) {
            // Serious JVM errors (OutOfMemoryError, StackOverflowError) -- still skip mock but log
            metrics.record(rule.getId(), args, "script-error");
            debug("script evaluation fatal error for rule " + rule.getId() + ": " + t.getClass().getName() + ": " + t.getMessage());
            return null;
        }
        if (decision.isTimeout()) {
            metrics.record(rule.getId(), args, "script-timeout");
            MockScriptSpec scriptSpec = rule.getScript();
            String policy = scriptSpec != null ? scriptSpec.getOnTimeout() : MockScriptSpec.DEFAULT_ON_TIMEOUT;
            String msg = "jrunmock script-timeout rule=" + rule.getId()
                    + " onTimeout=" + policy
                    + " timeoutMs=" + (scriptSpec != null ? scriptSpec.getTimeoutMs() : MockScriptSpec.DEFAULT_TIMEOUT_MS)
                    + " -- original method NOT executed (prevents accidental real I/O)";
            System.err.println("[jrunmock-agent] [script-timeout] " + msg);
            debug(msg);
            if (scriptSpec != null && scriptSpec.isFallbackOnTimeout()) {
                debug("script onTimeout=fallback for rule " + rule.getId() + " -- continuing to original method");
                return null;
            }
            if (scriptSpec != null && scriptSpec.isReturnOnTimeout()) {
                try {
                    Type effectiveReturnType = resolveEffectiveReturnType(rule, returnType, classLoader);
                    Object returnValue;
                    JsonNode timeoutReturns = scriptSpec.getOnTimeoutReturns();
                    if (timeoutReturns == null || timeoutReturns.isNull()) {
                        returnValue = null;
                    } else if (effectiveReturnType instanceof Class) {
                        returnValue = convertReturn(timeoutReturns, (Class<?>) effectiveReturnType);
                    } else {
                        returnValue = convertReturnGeneric(timeoutReturns, effectiveReturnType, classLoader);
                    }
                    metrics.record(rule.getId(), args, "script-timeout-return");
                    return new MockDecision(rule, returnValue, null);
                } catch (Exception e) {
                    metrics.record(rule.getId(), args, "script-timeout-return-error");
                    debug("script onTimeout=return failed for rule " + rule.getId() + ": " + e.getMessage());
                    return new MockDecision(rule, null, new MockScriptTimeoutException(msg + "; onTimeoutReturns failed: " + e.getMessage(), e));
                }
            }
            return new MockDecision(rule, null, new MockScriptTimeoutException(msg));
        }
        if (decision.isContinue()) {
            metrics.record(rule.getId(), args, "continue");
            return null;
        }
        if (decision.isThrow()) {
            MockDecision mockDecision = new MockDecision(rule, null, createThrowable(decision.getThrowSpec(), classLoader));
            metrics.record(rule.getId(), args, "throw");
            return mockDecision;
        }
        try {
            Type effectiveReturnType = resolveEffectiveReturnType(rule, returnType, classLoader);
            Object returnValue;
            if (effectiveReturnType instanceof Class) {
                returnValue = convertReturnValue(decision.getValue(), (Class<?>) effectiveReturnType);
            } else {
                returnValue = convertReturnValueGeneric(decision.getValue(), effectiveReturnType, classLoader);
            }
            MockDecision mockDecision = new MockDecision(rule, returnValue, null);
            metrics.record(rule.getId(), args, "return");
            return mockDecision;
        } catch (Exception e) {
            metrics.record(rule.getId(), args, "deserialize-error");
            debug("script return value deserialization failed for rule " + rule.getId() + ": " + e.getMessage());
            return null;
        }
    }

    private long nextScriptHit(String ruleId) {
        AtomicLong counter = scriptHits.get(ruleId);
        if (counter == null) {
            AtomicLong created = new AtomicLong();
            AtomicLong existing = scriptHits.putIfAbsent(ruleId, created);
            counter = existing == null ? created : existing;
        }
        return counter.incrementAndGet();
    }

    private Type resolveEffectiveReturnType(MockRule rule, Class<?> returnType, ClassLoader classLoader) {
        String customReturnType = rule.getReturnType();
        if (customReturnType == null || customReturnType.trim().isEmpty()) {
            return returnType;
        }
        if (GenericTypeParser.isGeneric(customReturnType)) {
            Type parsed = GenericTypeParser.parse(customReturnType, classLoader);
            if (parsed != null) {
                debug("rule " + rule.getId() + " using generic returnType: " + customReturnType);
                return parsed;
            }
            debug("rule " + rule.getId() + " generic returnType parse failed: " + customReturnType + ", falling back to erased type");
        }
        try {
            Class<?> resolved = Class.forName(customReturnType, false, classLoader == null ? ClassLoader.getSystemClassLoader() : classLoader);
            debug("rule " + rule.getId() + " using custom returnType: " + customReturnType);
            return resolved;
        } catch (ClassNotFoundException e) {
            debug("rule " + rule.getId() + " custom returnType not found: " + customReturnType + ", falling back to " + returnType.getName());
            return returnType;
        }
    }

    private Object convertReturnGeneric(JsonNode returns, Type targetType, ClassLoader classLoader) {
        if (returns == null || returns.isNull()) {
            return null;
        }
        try {
            String json = objectMapper.writeValueAsString(returns);
            return JsonBridge.fromJson(json, targetType, classLoader);
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to convert mock return to " + targetType.getTypeName(), e);
        }
    }

    private Object convertReturnValueGeneric(Object value, Type targetType, ClassLoader classLoader) {
        if (value == null) {
            return null;
        }
        try {
            return JsonBridge.fromJson(value, targetType, classLoader);
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to convert mock script return to " + targetType.getTypeName(), e);
        }
    }

    private static Class<?> erasedClassOf(Type type) {
        if (type instanceof Class) {
            return (Class<?>) type;
        }
        if (type instanceof ParameterizedType) {
            Type raw = ((ParameterizedType) type).getRawType();
            if (raw instanceof Class) {
                return (Class<?>) raw;
            }
        }
        // Last resort: parse type name
        String name = type.getTypeName();
        int lt = name.indexOf('<');
        try {
            return Class.forName(lt > 0 ? name.substring(0, lt).trim() : name, false, ClassLoader.getSystemClassLoader());
        } catch (ClassNotFoundException e) {
            return Object.class;
        }
    }

    private Object convertReturn(JsonNode returns, Class<?> returnType) {
        if (returnType == Void.TYPE) {
            return null;
        }
        if (returns == null || returns.isNull()) {
            return null;
        }
        Class<?> targetType = boxed(returnType);
        try {
            return objectMapper.treeToValue(returns, targetType);
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to convert mock return to " + returnType.getName(), e);
        }
    }

    private Object convertReturnValue(Object value, Class<?> returnType) {
        if (returnType == Void.TYPE || value == null) {
            return null;
        }
        Class<?> targetType = boxed(returnType);
        try {
            return objectMapper.convertValue(value, targetType);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Failed to convert mock script return to " + returnType.getName(), e);
        }
    }

    public static Throwable createThrowable(ThrowSpec spec, ClassLoader classLoader) {
        try {
            Class<?> type = Class.forName(spec.getClassName(), false, classLoader == null ? ClassLoader.getSystemClassLoader() : classLoader);
            if (!Throwable.class.isAssignableFrom(type)) {
                throw new IllegalArgumentException(spec.getClassName() + " is not a Throwable");
            }
            @SuppressWarnings("unchecked")
            Class<? extends Throwable> throwableType = (Class<? extends Throwable>) type;
            String message = spec.getMessage();
            if (message != null) {
                try {
                    Constructor<? extends Throwable> constructor = throwableType.getConstructor(String.class);
                    return constructor.newInstance(message);
                } catch (NoSuchMethodException ignored) {
                    // Fall back to no-arg constructor below.
                }
            }
            Constructor<? extends Throwable> constructor = throwableType.getConstructor();
            return constructor.newInstance();
        } catch (Exception e) {
            return new IllegalArgumentException("Failed to create mock throwable " + spec.getClassName(), e);
        }
    }

    private MockDecision decideCli(MockRule rule, String className, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader) {
        CliSpec spec = rule.getCli();
        String interpolatedCommand = CliBridgeClient.interpolate(spec.getCommand(), args);
        try {
            String stdout = CliBridgeClient.execute(spec, interpolatedCommand, args, parameterTypes);
            if (returnType == Void.TYPE) {
                metrics.record(rule.getId(), args, "cli");
                return new MockDecision(rule, null, null);
            }
            Type effectiveReturnType = resolveEffectiveReturnType(rule, returnType, classLoader);
            Object result;
            try {
                JsonNode jsonNode = objectMapper.readTree(stdout);
                if (effectiveReturnType instanceof Class) {
                    result = convertReturn(jsonNode, (Class<?>) effectiveReturnType);
                } else {
                    result = convertReturnGeneric(jsonNode, effectiveReturnType, classLoader);
                }
            } catch (Exception jsonError) {
                Class<?> erasedReturnType = effectiveReturnType instanceof Class
                        ? (Class<?>) effectiveReturnType
                        : erasedClassOf(effectiveReturnType);
                result = convertCliTextOutput(stdout, erasedReturnType);
            }
            metrics.record(rule.getId(), args, "cli");
            return new MockDecision(rule, result, null);
        } catch (CliBridgeException e) {
            metrics.record(rule.getId(), args, "cli-error");
            if (spec.isFallbackOnError()) {
                debug("cli bridge error, falling back to original: " + e.getMessage());
                return null;
            }
            return new MockDecision(rule, null, new RuntimeException("CLI bridge error: " + e.getMessage(), e));
        } catch (Throwable e) {
            metrics.record(rule.getId(), args, "cli-error");
            if (spec.isFallbackOnError()) {
                debug("cli failed, falling back to original: " + e.getMessage());
                return null;
            }
            return new MockDecision(rule, null, e instanceof Throwable ? (Throwable) e : new RuntimeException(e));
        }
    }

    private Object convertCliTextOutput(String text, Class<?> returnType) {
        String trimmed = text.trim();
        Class<?> targetType = boxed(returnType);
        if (targetType == String.class) {
            return trimmed;
        }
        try {
            if (targetType == Integer.class) return Integer.valueOf(Integer.parseInt(trimmed));
            if (targetType == Long.class) return Long.valueOf(Long.parseLong(trimmed));
            if (targetType == Double.class) return Double.valueOf(Double.parseDouble(trimmed));
            if (targetType == Float.class) return Float.valueOf(Float.parseFloat(trimmed));
            if (targetType == Boolean.class) return Boolean.valueOf(Boolean.parseBoolean(trimmed));
        } catch (NumberFormatException ignored) {
        }
        throw new IllegalArgumentException("Cannot convert CLI output to " + returnType.getName() + ": " + trimmed);
    }

    public static void debug(String message) {
        JrunmockAgent.debug(message);
    }

    private static Class<?> boxed(Class<?> type) {
        if (!type.isPrimitive()) {
            return type;
        }
        if (type == Boolean.TYPE) {
            return Boolean.class;
        }
        if (type == Byte.TYPE) {
            return Byte.class;
        }
        if (type == Short.TYPE) {
            return Short.class;
        }
        if (type == Integer.TYPE) {
            return Integer.class;
        }
        if (type == Long.TYPE) {
            return Long.class;
        }
        if (type == Float.TYPE) {
            return Float.class;
        }
        if (type == Double.TYPE) {
            return Double.class;
        }
        if (type == Character.TYPE) {
            return Character.class;
        }
        return type;
    }

    private static String typeName(Class<?> type) {
        return type == null ? "" : type.getName();
    }

    // ── Thread tracking for /threads diagnostics ──────────────────────

    static final class DecisionEntry {
        final String threadName;
        final String className;
        final String method;
        final long entryTimeMs;

        DecisionEntry(String threadName, String className, String method, long entryTimeMs) {
            this.threadName = threadName;
            this.className = className;
            this.method = method;
            this.entryTimeMs = entryTimeMs;
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("threadName", threadName);
            map.put("className", className);
            map.put("method", method);
            map.put("durationMs", System.currentTimeMillis() - entryTimeMs);
            return map;
        }
    }

    static List<Map<String, Object>> activeDecisionsSnapshot() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (DecisionEntry entry : activeDecisions.values()) {
            result.add(entry.toMap());
        }
        return result;
    }

    static List<Map<String, Object>> stuckThreads(long thresholdMs) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        long now = System.currentTimeMillis();
        for (DecisionEntry entry : activeDecisions.values()) {
            long duration = now - entry.entryTimeMs;
            if (duration > thresholdMs) {
                Map<String, Object> map = entry.toMap();
                map.put("stuck", true);
                result.add(map);
            }
        }
        return result;
    }
}

