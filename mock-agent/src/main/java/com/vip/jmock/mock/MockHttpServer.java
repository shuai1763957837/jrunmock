package com.vip.jmock.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class MockHttpServer {
    private final ObjectMapper objectMapper;
    private final RuleLoader ruleLoader;
    private final RuleRegistry registry;
    private final MockMetrics metrics;
    private final Path scriptDir;
    private final StatusWriter statusWriter;
    private final HttpServer server;
    private final ExecutorService executor;

    MockHttpServer(ObjectMapper objectMapper, RuleLoader ruleLoader, RuleRegistry registry, MockMetrics metrics, Path scriptDir, int port, StatusWriter statusWriter) throws IOException {
        this.objectMapper = objectMapper;
        this.ruleLoader = ruleLoader;
        this.registry = registry;
        this.metrics = metrics;
        this.scriptDir = scriptDir;
        this.statusWriter = statusWriter;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(4, new DaemonThreadFactory("jm-mock-http"));
        this.server.setExecutor(executor);
        route("/health", "GET", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                Map<String, Object> health = ok("status", "UP");
                health.put("spring_context", SpringContextBridge.isAvailable());
                health.put("spring_capture_enabled", SpringContextBridge.isCaptureEnabled());
                return health;
            }
        });
        route("/rules", "GET", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                return registry.snapshot(metrics);
            }
        });
        route("/metrics", "GET", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                return metrics.snapshot();
            }
        });
        route("/reload", "POST", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                RuleLoadResult result = MockHttpServer.this.ruleLoader.load(MockHttpServer.this.scriptDir);
                if (!result.isValid()) {
                    return error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_rules", result.getErrors());
                }
                int count = MockHttpServer.this.registry.replace(result.getRules());
                MockHttpServer.this.metrics.retainRuleIds(MockHttpServer.this.registry.ruleIds());
                RetransformResult rt = JmMockAgent.retransformActiveRules();
                MockHttpServer.this.statusWriter.write("running", address().getPort(), count, "rules reloaded");
                // Check for stuck threads (inside decide() for >10s)
                List<Map<String, Object>> stuck = MockRuntime.stuckThreads(10_000);
                Map<String, Object> response = ok("ruleCount", count);
                response.put("retransform", rt);
                if (!stuck.isEmpty()) {
                    response.put("warnings", stuck);
                }
                return response;
            }
        });
        route("/enable", "POST", new ToggleAction(true));
        route("/disable", "POST", new ToggleAction(false));
        route("/reset", "POST", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                MockHttpServer.this.registry.reset();
                MockHttpServer.this.metrics.clear();
                MockHttpServer.this.statusWriter.write("running", address().getPort(), 0, "rules reset");
                return ok("ruleCount", 0);
            }
        });
        route("/shutdown", "POST", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        stop();
                    }
                }, "jm-mock-shutdown").start();
                return ok("status", "shutting_down");
            }
        });
        route("/invoke", "POST", new InvokeAction());
        route("/threads", "GET", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("ok", true);
                out.put("threads", MockRuntime.activeDecisionsSnapshot());
                return out;
            }
        });
        route("/invoke-saturn-job", "POST", new InvokeSaturnJobAction());
        route("/register-provider", "POST", new RegisterProviderAction());
        route("/providers", "GET", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                return ok("providers", JmMockAgent.providerRegistry().snapshot());
            }
        });
    }

    void start() {
        server.start();
    }

    void stop() {
        statusWriter.write("stopped", address().getPort(), registry.list().size(), "server stopped");
        server.stop(0);
        executor.shutdownNow();
    }

    InetSocketAddress address() {
        return server.getAddress();
    }

    private void route(String path, final String method, final HandlerAction action) {
        server.createContext(path, new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                try {
                    if (!method.equals(exchange.getRequestMethod())) {
                        write(exchange, HttpURLConnection.HTTP_BAD_METHOD, errorBody("method_not_allowed", "Expected " + method));
                        return;
                    }
                    Object body = action.handle(exchange);
                    if (body instanceof ResponseEnvelope) {
                        ResponseEnvelope envelope = (ResponseEnvelope) body;
                        write(exchange, envelope.status, envelope.body);
                    } else {
                        write(exchange, HttpURLConnection.HTTP_OK, body);
                    }
                } catch (Exception e) {
                    write(exchange, HttpURLConnection.HTTP_INTERNAL_ERROR, errorBody("internal_error", e.getMessage()));
                } finally {
                    exchange.close();
                }
            }
        });
    }

    private void write(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = objectMapper.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        OutputStream output = exchange.getResponseBody();
        output.write(bytes);
        output.flush();
    }

    private Map<String, Object> ok(String key, Object value) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", true);
        out.put(key, value);
        return out;
    }

    private ResponseEnvelope error(int status, String code, Object detail) {
        Map<String, Object> out = errorBody(code, null);
        out.put("errors", detail);
        return new ResponseEnvelope(status, out);
    }

    private Map<String, Object> errorBody(String code, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", false);
        out.put("code", code);
        if (message != null) {
            out.put("message", message);
        }
        return out;
    }

    private Map<String, Object> readJson(HttpExchange exchange) throws IOException {
        InputStream input = exchange.getRequestBody();
        if (input == null) {
            return new LinkedHashMap<String, Object>();
        }
        return objectMapper.readValue(input, Map.class);
    }

    private interface HandlerAction {
        Object handle(HttpExchange exchange) throws Exception;
    }

    private static final class ResponseEnvelope {
        final int status;
        final Object body;

        ResponseEnvelope(int status, Object body) {
            this.status = status;
            this.body = body;
        }
    }

    private final class ToggleAction implements HandlerAction {
        private final boolean enabled;

        private ToggleAction(boolean enabled) {
            this.enabled = enabled;
        }

        @Override
        public Object handle(HttpExchange exchange) throws Exception {
            Map<String, Object> body = readJson(exchange);
            Object id = body.get("id");
            if (!(id instanceof String) || ((String) id).trim().isEmpty()) {
                return error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "id is required");
            }
            boolean found = registry.setEnabled((String) id, enabled);
            if (!found) {
                return error(HttpURLConnection.HTTP_NOT_FOUND, "not_found", "rule not found: " + id);
            }
            return ok("id", id);
        }
    }

    private final class InvokeAction implements HandlerAction {
        @Override
        public Object handle(HttpExchange exchange) throws Exception {
            if (!SpringContextLocator.locate()) {
                return error(503, "no_context",
                        "Spring ApplicationContext not captured yet; the agent captures it on the first bean resolution or servlet request (jm localcall enable waits on /health spring_context)");
            }
            Map<String, Object> body = readJson(exchange);
            Object ifaceObj = body.get("interface");
            String method = (String) body.get("method");
            Object paramTypesObj = body.get("parameterTypes");
            Object argsObj = body.get("args");

            if (method == null || method.trim().isEmpty()) {
                return error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "method is required");
            }

            try {
                Object ctx = SpringContextBridge.get();
                Class<?> ctxClass = ctx.getClass();
                java.lang.reflect.Method getBeanMethod = ctxClass.getMethod("getBean", Class.class);

                ClassLoader appCL = ctxClass.getClassLoader();
                Class<?> ifaceClass = null;
                if (ifaceObj instanceof String && !((String) ifaceObj).trim().isEmpty()) {
                    ifaceClass = Class.forName((String) ifaceObj, false, appCL);
                }

                Object bean;
                if (ifaceClass != null) {
                    bean = getBeanMethod.invoke(ctx, ifaceClass);
                } else {
                    return error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "interface is required");
                }

                Class<?>[] paramTypeArray = resolveParameterTypes(paramTypesObj, appCL);
                java.lang.reflect.Method targetMethod = findMethod(bean.getClass(), method, paramTypeArray);
                Object[] deserializedArgs = deserializeArgs(argsObj, targetMethod, appCL);

                // 预检：JDK 8 的 Method.invoke() 走 JNI invoke0() 绕过 ByteBuddy advice，
                // 此处显式调用 decide() 让 provider 侧的 mock/forward 规则也能命中
                MockRuntime rt = JmMockAgent.runtime();
                Object result;
                if (rt != null) {
                    String beanClassName = bean.getClass().getName();
                    String[] paramTypeNames = new String[paramTypeArray.length];
                    for (int i = 0; i < paramTypeArray.length; i++) {
                        paramTypeNames[i] = paramTypeArray[i].getName();
                    }
                    MockDecision decision = rt.decide(beanClassName, method, paramTypeNames,
                            deserializedArgs, targetMethod.getReturnType(), appCL, bean);
                    if (decision != null) {
                        if (decision.getThrowable() != null) {
                            throw new java.lang.reflect.InvocationTargetException(decision.getThrowable());
                        }
                        result = decision.getReturnValue();
                    } else {
                        result = targetMethod.invoke(bean, deserializedArgs);
                    }
                } else {
                    result = targetMethod.invoke(bean, deserializedArgs);
                }
                return ok("result", JsonBridge.toJson(result, appCL),
                        "resultType", targetMethod.getReturnType().getName());
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable cause = e.getTargetException();
                Map<String, Object> errBody = errorBody("exception", cause.getMessage());
                errBody.put("exceptionClass", cause.getClass().getName());
                try {
                    errBody.put("result", JsonBridge.toJson(cause, cause.getClass().getClassLoader()));
                } catch (Exception ignored) {
                    // Some exceptions don't serialize cleanly
                }
                return new ResponseEnvelope(HttpURLConnection.HTTP_OK, errBody);
            } catch (ClassNotFoundException e) {
                return error(HttpURLConnection.HTTP_BAD_REQUEST, "class_not_found", e.getMessage());
            } catch (NoSuchMethodException e) {
                return error(HttpURLConnection.HTTP_BAD_REQUEST, "method_not_found", e.getMessage());
            }
        }

        @SuppressWarnings("unchecked")
        private Class<?>[] resolveParameterTypes(Object paramTypesObj, ClassLoader appCL) throws ClassNotFoundException {
            if (paramTypesObj == null) {
                return new Class<?>[0];
            }
            if (paramTypesObj instanceof List) {
                List<String> names = (List<String>) paramTypesObj;
                Class<?>[] types = new Class<?>[names.size()];
                for (int i = 0; i < names.size(); i++) {
                    types[i] = resolveType(names.get(i), appCL);
                }
                return types;
            }
            return new Class<?>[0];
        }

        private Class<?> resolveType(String name, ClassLoader appCL) throws ClassNotFoundException {
            if ("boolean".equals(name)) return Boolean.TYPE;
            if ("byte".equals(name)) return Byte.TYPE;
            if ("char".equals(name)) return Character.TYPE;
            if ("short".equals(name)) return Short.TYPE;
            if ("int".equals(name)) return Integer.TYPE;
            if ("long".equals(name)) return Long.TYPE;
            if ("float".equals(name)) return Float.TYPE;
            if ("double".equals(name)) return Double.TYPE;
            if ("void".equals(name)) return Void.TYPE;
            return Class.forName(name, false, appCL);
        }

        private java.lang.reflect.Method findMethod(Class<?> beanClass, String methodName, Class<?>[] paramTypes) throws NoSuchMethodException {
            try {
                return beanClass.getMethod(methodName, paramTypes);
            } catch (NoSuchMethodException e) {
                for (java.lang.reflect.Method m : beanClass.getMethods()) {
                    if (m.getName().equals(methodName) && m.getParameterCount() == paramTypes.length) {
                        return m;
                    }
                }
                throw e;
            }
        }

        @SuppressWarnings("unchecked")
        private Object[] deserializeArgs(Object argsObj, java.lang.reflect.Method targetMethod, ClassLoader appCL) throws Exception {
            if (argsObj == null) {
                return new Object[0];
            }
            if (!(argsObj instanceof List)) {
                return new Object[0];
            }
            List<Object> rawArgs = (List<Object>) argsObj;
            java.lang.reflect.Type[] genericParamTypes = targetMethod.getGenericParameterTypes();
            Object[] result = new Object[rawArgs.size()];
            for (int i = 0; i < rawArgs.size(); i++) {
                Object raw = rawArgs.get(i);
                if (raw == null) {
                    result[i] = null;
                } else {
                    java.lang.reflect.Type paramType = i < genericParamTypes.length ? genericParamTypes[i] : Object.class;
                    result[i] = JsonBridge.fromJson(raw, paramType, appCL);
                }
            }
            return result;
        }
    }

    private final class InvokeSaturnJobAction implements HandlerAction {
        @Override
        public Object handle(HttpExchange exchange) throws Exception {
            if (!SpringContextLocator.locate()) {
                return error(503, "no_context",
                        "Spring ApplicationContext not captured yet; the agent captures it on the first bean resolution or servlet request (jm localcall enable waits on /health spring_context)");
            }
            Map<String, Object> body = readJson(exchange);
            String jobClass = (String) body.get("jobClass");
            String payloadBase64 = (String) body.get("payload");
            String jobName = (String) body.get("jobName");
            Object shardItemObj = body.get("shardItem");
            Integer shardItem = shardItemObj instanceof Number ? ((Number) shardItemObj).intValue() : 0;
            String shardParam = (String) body.get("shardParam");

            if (jobClass == null || jobClass.trim().isEmpty()) {
                return error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "jobClass is required");
            }

            try {
                Object ctx = SpringContextBridge.get();
                Class<?> ctxClass = ctx.getClass();
                java.lang.reflect.Method getBeanMethod = ctxClass.getMethod("getBean", Class.class);
                ClassLoader appCL = ctxClass.getClassLoader();

                Class<?> jobClassResolved = Class.forName(jobClass, false, appCL);
                Object jobBean = getBeanMethod.invoke(ctx, jobClassResolved);

                // Decode payload
                byte[] payloadBytes = null;
                if (payloadBase64 != null && !payloadBase64.isEmpty()) {
                    payloadBytes = java.util.Base64.getDecoder().decode(payloadBase64);
                }

                // Construct MsgHolder
                Object msgHolder = constructMsgHolder(payloadBytes, appCL);

                // Find and invoke handleMsgJob method
                java.lang.reflect.Method handleMethod = findHandleMsgJobMethod(jobBean.getClass(), appCL);
                Object result = handleMethod.invoke(jobBean,
                        jobName != null ? jobName : jobClass,
                        shardItem,
                        shardParam,
                        msgHolder,
                        null);  // SaturnJobExecutionContext = null

                // Serialize result
                return ok("result", JsonBridge.toJson(result, appCL),
                        "resultType", result != null ? result.getClass().getName() : "void");
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable cause = e.getTargetException();
                Map<String, Object> errBody = errorBody("exception", cause.getMessage());
                errBody.put("exceptionClass", cause.getClass().getName());
                try {
                    errBody.put("result", JsonBridge.toJson(cause, cause.getClass().getClassLoader()));
                } catch (Exception ignored) {
                }
                return new ResponseEnvelope(HttpURLConnection.HTTP_OK, errBody);
            } catch (ClassNotFoundException e) {
                return error(HttpURLConnection.HTTP_BAD_REQUEST, "class_not_found", e.getMessage());
            } catch (NoSuchMethodException e) {
                return error(HttpURLConnection.HTTP_BAD_REQUEST, "method_not_found",
                        "handleMsgJob not found on " + jobClass + ": " + e.getMessage());
            }
        }

        private Object constructMsgHolder(byte[] payloadBytes, ClassLoader appCL) throws Exception {
            try {
                Class<?> msgHolderClass = Class.forName("com.vip.saturn.job.msg.MsgHolder", false, appCL);
                if (payloadBytes != null) {
                    try {
                        java.lang.reflect.Constructor<?> constructor = msgHolderClass.getConstructor(byte[].class);
                        return constructor.newInstance((Object) payloadBytes);
                    } catch (NoSuchMethodException ignored) {
                    }
                }
                // No single-byte[] ctor; instantiate via no-arg ctor then inject payloadBytes.
                Object holder;
                try {
                    java.lang.reflect.Constructor<?> constructor = msgHolderClass.getConstructor();
                    holder = constructor.newInstance();
                } catch (NoSuchMethodException ignored) {
                    holder = msgHolderClass.newInstance();
                }
                if (payloadBytes != null) {
                    try {
                        java.lang.reflect.Method setPayload = msgHolderClass.getMethod("setPayloadBytes", byte[].class);
                        setPayload.invoke(holder, (Object) payloadBytes);
                    } catch (NoSuchMethodException ignored2) {
                        // No setter — write the private field directly
                        try {
                            java.lang.reflect.Field field = msgHolderClass.getDeclaredField("payloadBytes");
                            field.setAccessible(true);
                            field.set(holder, payloadBytes);
                        } catch (NoSuchFieldException ignored3) {
                        }
                    }
                }
                return holder;
            } catch (ClassNotFoundException e) {
                // MsgHolder not on classpath - return null, let handleMsgJob handle it
                JmMockAgent.debug("MsgHolder class not found, passing null to handleMsgJob");
                return null;
            }
        }

        private java.lang.reflect.Method findHandleMsgJobMethod(Class<?> beanClass, ClassLoader appCL) throws NoSuchMethodException {
            // Try exact signature: handleMsgJob(String, Integer, String, MsgHolder, SaturnJobExecutionContext)
            try {
                Class<?> msgHolderClass = Class.forName("com.vip.saturn.job.msg.MsgHolder", false, appCL);
                Class<?> contextClass = Class.forName("com.vip.saturn.job.SaturnJobExecutionContext", false, appCL);
                return beanClass.getMethod("handleMsgJob", String.class, Integer.class, String.class, msgHolderClass, contextClass);
            } catch (ClassNotFoundException ignored) {
            }
            // Fallback: find by name and parameter count
            for (java.lang.reflect.Method m : beanClass.getMethods()) {
                if (m.getName().equals("handleMsgJob") && m.getParameterCount() == 5) {
                    return m;
                }
            }
            // Try 4-parameter variant
            for (java.lang.reflect.Method m : beanClass.getMethods()) {
                if (m.getName().equals("handleMsgJob") && m.getParameterCount() >= 3) {
                    return m;
                }
            }
            throw new NoSuchMethodException("handleMsgJob not found on " + beanClass.getName());
        }
    }

    private final class RegisterProviderAction implements HandlerAction {
        @Override
        public Object handle(HttpExchange exchange) throws Exception {
            Map<String, Object> body = readJson(exchange);
            String domain = (String) body.get("domain");
            String host = (String) body.get("host");
            Object portObj = body.get("port");
            int port = portObj instanceof Number ? ((Number) portObj).intValue() : 0;

            if (domain == null || domain.trim().isEmpty()) {
                return error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "domain is required");
            }
            if (host == null || host.trim().isEmpty()) {
                return error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "host is required");
            }
            if (port <= 0) {
                return error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "port must be positive");
            }

            JmMockAgent.providerRegistry().register(domain, host, port);
            return ok("registered", domain);
        }
    }

    private Map<String, Object> ok(String key1, Object value1, String key2, Object value2) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", true);
        out.put(key1, value1);
        out.put(key2, value2);
        return out;
    }
}
