package com.vip.jmock.mock;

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

    public MockRuntime(RuleRegistry registry, ObjectMapper objectMapper, MockMetrics metrics) {
        this.registry = registry;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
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
        String normalized = JmMockAgent.isCglibProxy(className) ? JmMockAgent.cglibOriginalName(className) : className;
        List<MockRule> candidates = registry.candidates(normalized, method, parameterTypes);
        for (MockRule rule : candidates) {
            if (!WhenMatcher.matches(rule.getWhen(), args, instance)) {
                continue;
            }
            if (rule.acquireHit() == 0) {
                continue;
            }
            if (rule.isForward()) {
                return decideForward(rule, normalized, method, parameterTypes, args, returnType, classLoader, instance);
            }
            if (rule.isCli()) {
                return decideCli(rule, normalized, method, parameterTypes, args, returnType, classLoader);
            }
            if (rule.getThrowsSpec() != null) {
                MockDecision decision = new MockDecision(rule, null, createThrowable(rule.getThrowsSpec(), classLoader));
                metrics.record(rule.getId(), args, "throw");
                return decision;
            }
            if (rule.getScript() != null) {
                return decideScript(rule, normalized, method, parameterTypes, args, returnType, classLoader);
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
        return null;
    }

    private MockDecision decideScript(MockRule rule, String className, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader) {
        long hit = nextScriptHit(rule.getId());
        MockScriptDecision decision;
        try {
            String returnTypeStr = rule.getReturnType() != null && !rule.getReturnType().trim().isEmpty()
                    ? rule.getReturnType()
                    : typeName(returnType);
            decision = MockScriptEvaluator.evaluate(rule.getScript(), rule.getId(), className, method, parameterTypes, args, returnTypeStr, hit);
        } catch (Exception e) {
            metrics.record(rule.getId(), args, "script-error");
            debug("script evaluation error for rule " + rule.getId() + ": " + e.getMessage());
            return null;
        } catch (Throwable t) {
            // Serious JVM errors (OutOfMemoryError, StackOverflowError) — still skip mock but log
            metrics.record(rule.getId(), args, "script-error");
            debug("script evaluation fatal error for rule " + rule.getId() + ": " + t.getClass().getName() + ": " + t.getMessage());
            return null;
        }
        if (decision.isTimeout()) {
            metrics.record(rule.getId(), args, "script-timeout");
            debug("script evaluation timed out for rule " + rule.getId());
            return null;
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

    private Throwable createThrowable(ThrowSpec spec, ClassLoader classLoader) {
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

    private MockDecision decideForward(MockRule rule, String className, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader, Object instance) {
        ForwardSpec spec = rule.getForward();

        // Saturn mode: CLI discovery + /invoke-saturn-job
        if (spec.isSaturnDirectMode()) {
            return decideSaturnDirectForward(rule, spec, className, method, parameterTypes, args, returnType, classLoader);
        }
        if (spec.isSaturnMode()) {
            return decideSaturnForward(rule, spec, className, method, parameterTypes, args, returnType, classLoader, instance);
        }

        // OSP mode: existing logic
        TypeMatchCache.Entry entry = JmMockAgent.typeMatchCache().find(className, rule.getId());
        String ospInterface = entry != null ? entry.getOspInterface() : null;
        try {
            Object result = ForwardClient.invoke(spec, ospInterface, method, parameterTypes, args, returnType, classLoader);
            metrics.record(rule.getId(), args, "forward");
            return new MockDecision(rule, result, null);
        } catch (ForwardException e) {
            // Provider threw a business exception — reconstruct and propagate
            Throwable businessEx = createThrowable(new ThrowSpec(e.getExceptionClass(), e.getMessage()), classLoader);
            metrics.record(rule.getId(), args, "forward-exception");
            return new MockDecision(rule, null, businessEx);
        } catch (Throwable e) {
            metrics.record(rule.getId(), args, "forward-error");
            if (spec.isFallbackOnError()) {
                debug("forward failed, falling back to original: " + e.getMessage());
                return null;
            }
            return new MockDecision(rule, null, e instanceof Throwable ? (Throwable) e : new RuntimeException(e));
        }
    }

    private MockDecision decideSaturnForward(MockRule rule, ForwardSpec spec, String className, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader, Object instance) {
        String discoveredDomain = null;
        String discoveredJobClass = null;
        String targetHost = spec.getHost();
        int targetPort = spec.getPort();

        // CLI Discovery step (if configured)
        CliDiscoverySpec discovery = spec.getCliDiscovery();
        if (discovery != null) {
            try {
                // Read channel from instance
                String channel = readInstanceField(instance, discovery.getChannelField());
                if (channel == null) {
                    debug("saturn forward: could not read channel field '" + discovery.getChannelField() + "' from instance");
                    if (spec.isFallbackOnError()) return null;
                    return new MockDecision(rule, null, new RuntimeException("saturn forward: channel field is null"));
                }

                // Interpolate command
                String command = discovery.getCommand().replace("{{channel}}", channel);

                // Execute CLI via bridge
                CliSpec cliSpec = discovery.asCliSpec();
                String stdout = CliBridgeClient.execute(cliSpec, command, args, parameterTypes);

                // Parse output
                JsonNode cliResult = objectMapper.readTree(stdout);
                Map<String, String> mapping = discovery.getOutputMapping();
                if (mapping.containsKey("domain")) {
                    JsonNode domainNode = cliResult;
                    for (String key : mapping.get("domain").split("\\.")) {
                        if (domainNode != null) domainNode = domainNode.get(key);
                    }
                    if (domainNode != null) discoveredDomain = domainNode.asText();
                }
                if (mapping.containsKey("jobClass")) {
                    JsonNode jobNode = cliResult;
                    for (String key : mapping.get("jobClass").split("\\.")) {
                        if (jobNode != null) jobNode = jobNode.get(key);
                    }
                    if (jobNode != null) discoveredJobClass = jobNode.asText();
                }

                // Lookup provider from registry
                if (discoveredDomain != null) {
                    java.net.InetSocketAddress provider = JmMockAgent.providerRegistry().lookup(discoveredDomain);
                    if (provider != null) {
                        targetHost = provider.getHostString();
                        targetPort = provider.getPort();
                    }
                }

                debug("saturn forward: channel=" + channel + " domain=" + discoveredDomain + " jobClass=" + discoveredJobClass + " target=" + targetHost + ":" + targetPort);
            } catch (CliBridgeException e) {
                metrics.record(rule.getId(), args, "saturn-cli-error");
                if (spec.isFallbackOnError()) { debug("saturn CLI discovery failed, falling back: " + e.getMessage()); return null; }
                return new MockDecision(rule, null, new RuntimeException("saturn CLI discovery error: " + e.getMessage(), e));
            } catch (Throwable e) {
                metrics.record(rule.getId(), args, "saturn-cli-error");
                if (spec.isFallbackOnError()) { debug("saturn CLI discovery failed, falling back: " + e.getMessage()); return null; }
                return new MockDecision(rule, null, e instanceof Throwable ? (Throwable) e : new RuntimeException(e));
            }
        }

        // Build /invoke-saturn-job request
        try {
            // Extract payload from MessageWrap arg
            byte[] payload = null;
            if (args != null && args.length > 0) {
                payload = extractPayload(args[0]);
            }

            Map<String, Object> request = new LinkedHashMap<String, Object>();
            if (discoveredJobClass != null) {
                request.put("jobClass", discoveredJobClass);
            }
            if (payload != null) {
                request.put("payload", java.util.Base64.getEncoder().encodeToString(payload));
            }
            if (discoveredDomain != null) {
                request.put("domain", discoveredDomain);
            }
            request.put("jobName", discoveredJobClass != null ? discoveredJobClass : "");
            request.put("shardItem", 0);

            byte[] body = JsonBridge.toBytes(request);
            String url = "http://" + targetHost + ":" + targetPort + "/invoke-saturn-job";
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(Math.min(spec.getTimeoutMs(), 5000));
            conn.setReadTimeout(spec.getTimeoutMs());
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try {
                java.io.OutputStream output = conn.getOutputStream();
                output.write(body);
                output.flush();
                output.close();
                int status = conn.getResponseCode();
                java.io.InputStream input = status < 400 ? conn.getInputStream() : conn.getErrorStream();
                byte[] responseBytes = ForwardClient.readAll(input);
                input.close();
                String responseText = new String(responseBytes, java.nio.charset.StandardCharsets.UTF_8);

                @SuppressWarnings("unchecked")
                Map<String, Object> response = (Map<String, Object>) JsonBridge.parseJson(responseText, Map.class, classLoader);
                if (Boolean.TRUE.equals(response.get("ok"))) {
                    Object rawResult = response.get("result");
                    String resultType = (String) response.get("resultType");
                    Object result = JsonBridge.fromJson(rawResult, resultType != null ? resultType : returnType.getName(), classLoader);
                    metrics.record(rule.getId(), args, "saturn-forward");
                    return new MockDecision(rule, result, null);
                }
                String exceptionClass = (String) response.get("exceptionClass");
                String message = (String) response.get("message");
                if (exceptionClass != null) {
                    Throwable businessEx = createThrowable(new ThrowSpec(exceptionClass, message), classLoader);
                    metrics.record(rule.getId(), args, "saturn-forward-exception");
                    return new MockDecision(rule, null, businessEx);
                }
                String code = (String) response.get("code");
                throw new RuntimeException("saturn forward failed: " + (code != null ? code : status) + " " + responseText);
            } finally {
                conn.disconnect();
            }
        } catch (Throwable e) {
            metrics.record(rule.getId(), args, "saturn-forward-error");
            if (spec.isFallbackOnError()) {
                debug("saturn forward failed, falling back: " + e.getMessage());
                return null;
            }
            return new MockDecision(rule, null, e instanceof Throwable ? (Throwable) e : new RuntimeException(e));
        }
    }

    /**
     * Saturn-direct mode: jobClass/jobName are carried inline in the rule (discovered once
     * at enable time), so runtime skips CLI discovery and ProviderRegistry lookup. The
     * intercepted arg is a business object (not a MessageWrap), so it is serialized to JSON
     * via the same fastjson path the app uses, then base64-encoded as the Saturn job payload.
     */
    private MockDecision decideSaturnDirectForward(MockRule rule, ForwardSpec spec, String className, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader) {
        String jobClass = spec.getJobClass();
        String jobName = spec.getJobName() != null ? spec.getJobName() : jobClass;
        String targetHost = spec.getHost();
        int targetPort = spec.getPort();

        try {
            // Serialize the business object arg into the JSON payload a Saturn msg job consumes
            byte[] payload = null;
            if (args != null && args.length > 0 && args[0] != null) {
                String json = JsonBridge.toJsonString(args[0]);
                payload = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }

            Map<String, Object> request = new LinkedHashMap<String, Object>();
            if (jobClass != null) {
                request.put("jobClass", jobClass);
            }
            if (payload != null) {
                request.put("payload", java.util.Base64.getEncoder().encodeToString(payload));
            }
            if (jobName != null) {
                request.put("jobName", jobName);
            }
            request.put("shardItem", 0);

            byte[] body = JsonBridge.toBytes(request);
            String url = "http://" + targetHost + ":" + targetPort + "/invoke-saturn-job";
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(Math.min(spec.getTimeoutMs(), 5000));
            conn.setReadTimeout(spec.getTimeoutMs());
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try {
                java.io.OutputStream output = conn.getOutputStream();
                output.write(body);
                output.flush();
                output.close();
                int status = conn.getResponseCode();
                java.io.InputStream input = status < 400 ? conn.getInputStream() : conn.getErrorStream();
                byte[] responseBytes = ForwardClient.readAll(input);
                input.close();
                String responseText = new String(responseBytes, java.nio.charset.StandardCharsets.UTF_8);

                @SuppressWarnings("unchecked")
                Map<String, Object> response = (Map<String, Object>) JsonBridge.parseJson(responseText, Map.class, classLoader);
                if (Boolean.TRUE.equals(response.get("ok"))) {
                    Object rawResult = response.get("result");
                    String resultType = (String) response.get("resultType");
                    Object result = JsonBridge.fromJson(rawResult, resultType != null ? resultType : returnType.getName(), classLoader);
                    metrics.record(rule.getId(), args, "saturn-forward");
                    return new MockDecision(rule, result, null);
                }
                String exceptionClass = (String) response.get("exceptionClass");
                String message = (String) response.get("message");
                if (exceptionClass != null) {
                    Throwable businessEx = createThrowable(new ThrowSpec(exceptionClass, message), classLoader);
                    metrics.record(rule.getId(), args, "saturn-forward-exception");
                    return new MockDecision(rule, null, businessEx);
                }
                String code = (String) response.get("code");
                throw new RuntimeException("saturn forward failed: " + (code != null ? code : status) + " " + responseText);
            } finally {
                conn.disconnect();
            }
        } catch (Throwable e) {
            metrics.record(rule.getId(), args, "saturn-forward-error");
            if (spec.isFallbackOnError()) {
                debug("saturn direct forward failed, falling back: " + e.getMessage());
                return null;
            }
            return new MockDecision(rule, null, e instanceof Throwable ? (Throwable) e : new RuntimeException(e));
        }
    }

    private static String readInstanceField(Object instance, String fieldName) {
        if (instance == null) return null;
        try {
            // Try getter first
            String getter = "get" + Character.toUpperCase(fieldName.charAt(0)) + fieldName.substring(1);
            java.lang.reflect.Method getterMethod = instance.getClass().getMethod(getter);
            Object value = getterMethod.invoke(instance);
            return value != null ? String.valueOf(value) : null;
        } catch (NoSuchMethodException ignored) {
        } catch (Exception e) {
            return null;
        }
        try {
            java.lang.reflect.Field field = instance.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            Object value = field.get(instance);
            return value != null ? String.valueOf(value) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] extractPayload(Object messageWrap) {
        if (messageWrap == null) return null;
        try {
            // Try getMessageBytes() method
            java.lang.reflect.Method getMessageBytes = messageWrap.getClass().getMethod("getMessageBytes");
            Object bytes = getMessageBytes.invoke(messageWrap);
            if (bytes instanceof byte[]) return (byte[]) bytes;
        } catch (NoSuchMethodException ignored) {
        } catch (Exception e) {
            // fall through
        }
        try {
            // Try getMessage() method
            java.lang.reflect.Method getMessage = messageWrap.getClass().getMethod("getMessage");
            Object msg = getMessage.invoke(messageWrap);
            if (msg instanceof byte[]) return (byte[]) msg;
        } catch (NoSuchMethodException ignored) {
        } catch (Exception e) {
            // fall through
        }
        try {
            // Try body field
            java.lang.reflect.Field bodyField = messageWrap.getClass().getDeclaredField("body");
            bodyField.setAccessible(true);
            Object body = bodyField.get(messageWrap);
            if (body instanceof byte[]) return (byte[]) body;
        } catch (Exception e) {
            // fall through
        }
        try {
            // Try getBody() method
            java.lang.reflect.Method getBody = messageWrap.getClass().getMethod("getBody");
            Object body = getBody.invoke(messageWrap);
            if (body instanceof byte[]) return (byte[]) body;
        } catch (Exception e) {
            // give up
        }
        return null;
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

    private static void debug(String message) {
        JmMockAgent.debug(message);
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
