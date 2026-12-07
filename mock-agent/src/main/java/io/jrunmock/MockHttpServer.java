package io.jrunmock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.jrunmock.spi.HttpEndpointExtension;
import io.jrunmock.spi.PluginHost;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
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
    private volatile Path scriptDir;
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
        this.server = ControlPorts.bindLoopback(port);
        // 必须有线程池：默认（直接）执行器让所有请求在 accept/receive 循环里串行跑，
        // 触发一次同步的长调用（例如插件提供的 Job 调用）就会把整个管理端口卡死，连 /health 都不响应
        this.executor = Executors.newCachedThreadPool(new DaemonThreadFactory("jrunmock-http"));
        this.server.setExecutor(executor);
        route("/health", "GET", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                Map<String, Object> health = ok("status", "UP");
                health.put("spring_context", SpringContextLocator.locate());
                health.put("spring_capture_enabled", SpringContextBridge.isCaptureEnabled());
                health.put("plugins", PluginHost.names());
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
            public Object handle(HttpExchange exchange) throws Exception {
                Map<String, Object> body;
                try {
                    body = readReloadBody(exchange);
                } catch (IllegalArgumentException invalid) {
                    return new ResponseEnvelope(HttpURLConnection.HTTP_BAD_REQUEST,
                            errorBody("invalid_request", invalid.getMessage()));
                }
                // 不覆盖就重载 attach 时的目录。scriptDir 只在新目录加载成功后切换，
                // 失败时保留上一次的目录和规则。
                Path target = MockHttpServer.this.scriptDir;
                Object rawDir = body.get("scriptDir");
                if (rawDir instanceof String && !((String) rawDir).trim().isEmpty()) {
                    try {
                        target = Paths.get(((String) rawDir).trim());
                    } catch (InvalidPathException invalid) {
                        return new ResponseEnvelope(HttpURLConnection.HTTP_BAD_REQUEST,
                                errorBody("invalid_request", "scriptDir is not a valid path"));
                    }
                }
                RuleLoadResult result = MockHttpServer.this.ruleLoader.load(target);
                if (!result.isValid()) {
                    return error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_rules", result.getErrors());
                }
                MockHttpServer.this.scriptDir = target;
                int count = MockHttpServer.this.registry.replace(result.getRules());
                MockHttpServer.this.metrics.retainRuleIds(MockHttpServer.this.registry.ruleIds());
                RetransformResult rt = JrunmockAgent.notifyRulesChanged();
                MockHttpServer.this.statusWriter.write("running", address().getPort(), count, "rules reloaded");
                // Check for stuck threads (inside decide() for >10s)
                List<Map<String, Object>> stuck = MockRuntime.stuckThreads(10_000);
                Map<String, Object> response = ok("ruleCount", count);
                response.put("scriptDir", String.valueOf(MockHttpServer.this.scriptDir));
                response.put("retransform", rt);
                if (!stuck.isEmpty()) {
                    response.put("warnings", stuck);
                }
                return response;
            }
        });
        route("/enable", "POST", new ToggleAction(true));
        route("/disable", "POST", new ToggleAction(false));
        route("/delete", "POST", new DeleteAction());
        route("/reset", "POST", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                JrunmockAgent.setScriptMode(false);
                MockHttpServer.this.registry.reset();
                MockHttpServer.this.metrics.clear();
                RetransformResult rt = JrunmockAgent.notifyRulesChanged();
                MockHttpServer.this.statusWriter.write("running", address().getPort(), 0, "rules reset");
                Map<String, Object> response = ok("ruleCount", 0);
                response.put("retransform", rt);
                return response;
            }
        });
        route("/shutdown", "POST", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        // 先让响应回到调用方再停：直接就地 stop() 会连当前这条请求一起断掉（调用方只见 socket hang up）
                        try {
                            Thread.sleep(300L);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                        JrunmockAgent.shutdownAgent();
                    }
                }, "jrunmock-shutdown").start();
                return ok("status", "shutting_down");
            }
        });
        route("/invoke", "POST", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) throws Exception {
                return SpringBeanInvoker.handle(readJson(exchange));
            }
        });
        route("/threads", "GET", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("ok", true);
                out.put("threads", MockRuntime.activeDecisionsSnapshot());
                return out;
            }
        });
        route("/retransform-all", "POST", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                JrunmockAgent.setScriptMode(true);
                Object rt = JrunmockAgent.retransformActiveRules();
                return ok("retransform", rt);
            }
        });
        // 探活写端点：POST 无 body 时会话层拒绝读请求体，用于确认目标 JVM 里的这版 agent 是否在服务
        // 只回状态、不做任何上下文判断的探针：用于区分「agent 在服务」与「Job 端点在当前 JVM 里跑不通」
        route("/debug", "POST", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                return ok("debug", true);
            }
        });
        route("/ping", "POST", new HandlerAction() {
            @Override
            public Object handle(HttpExchange exchange) {
                return ok("agent", "ready", "hasMockReply", Boolean.TRUE);
            }
        });
        registerPluginEndpoints();
    }

    private void registerPluginEndpoints() {
        for (final HttpEndpointExtension endpoint : PluginHost.httpEndpoints()) {
            route(endpoint.path(), endpoint.method(), new HandlerAction() {
                @Override
                public Object handle(HttpExchange exchange) throws Exception {
                    Map<String, Object> body = new LinkedHashMap<String, Object>();
                    if ("POST".equalsIgnoreCase(endpoint.method()) || "PUT".equalsIgnoreCase(endpoint.method()) || "PATCH".equalsIgnoreCase(endpoint.method())) {
                        try {
                            body = readJson(exchange);
                        } catch (Exception ignored) {
                            body = new LinkedHashMap<String, Object>();
                        }
                    }
                    return endpoint.handle(body);
                }
            });
        }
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
                    if (!LoopbackGuard.hostAllowed(exchange.getRequestHeaders().getFirst("Host"))) {
                        write(exchange, HttpURLConnection.HTTP_FORBIDDEN, errorBody("forbidden", "Host header is not allowed"));
                        return;
                    }
                    if (!LoopbackGuard.originAllowed(exchange.getRequestHeaders().getFirst("Origin"))) {
                        write(exchange, HttpURLConnection.HTTP_FORBIDDEN, errorBody("forbidden", "Origin header is not allowed"));
                        return;
                    }
                    if (!method.equals(exchange.getRequestMethod())) {
                        write(exchange, HttpURLConnection.HTTP_BAD_METHOD, errorBody("method_not_allowed", "Expected " + method));
                        return;
                    }
                    if (!LoopbackGuard.contentTypeAllowed(method, exchange.getRequestHeaders().getFirst("Content-type"))) {
                        write(exchange, HttpURLConnection.HTTP_UNSUPPORTED_TYPE,
                                errorBody("unsupported_media_type", "Content-Type must be application/json"));
                        return;
                    }
                    Object body = action.handle(exchange);
                    if (body instanceof ResponseEnvelope) {
                        ResponseEnvelope envelope = (ResponseEnvelope) body;
                        write(exchange, envelope.status, envelope.body);
                    } else {
                        write(exchange, HttpURLConnection.HTTP_OK, body);
                    }
                } catch (Throwable e) {
                    // handler 里的 Error（链接错误、类版本不匹配等）若不在这里兜住，连接会被 JDK HttpServer 直接断开
                    System.err.println("[jmock-agent] [handler-ERROR] " + path + " -> " + e.getClass().getName() + ": " + e.getMessage());
                    try {
                        write(exchange, HttpURLConnection.HTTP_INTERNAL_ERROR, errorBody("internal_error",
                                e.getClass().getSimpleName() + ": " + e.getMessage()));
                    } catch (Throwable ignored) {
                        // 响应已开始或连接已断，无处可写
                    }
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

    static Map<String, Object> ok(String key, Object value) {
        return ControlResponses.ok(key, value);
    }

    static ResponseEnvelope error(int status, String code, Object detail) {
        ControlResponses.ResponseEnvelope env = ControlResponses.error(status, code, detail);
        return new ResponseEnvelope(env.status, env.body);
    }

    static Map<String, Object> errorBody(String code, String message) {
        return ControlResponses.errorBody(code, message);
    }

    private Map<String, Object> readJson(HttpExchange exchange) throws IOException {
        InputStream input = exchange.getRequestBody();
        if (input == null) {
            return new LinkedHashMap<String, Object>();
        }
        return objectMapper.readValue(input, Map.class);
    }

    /**
     * An empty reload body reloads the current directory. A non-empty body must
     * be a JSON object; malformed JSON is not treated as "no body".
     */
    private Map<String, Object> readReloadBody(HttpExchange exchange) throws IOException {
        String raw = readBodyText(exchange);
        if (raw.trim().isEmpty()) {
            return new LinkedHashMap<String, Object>();
        }
        try {
            Object parsed = objectMapper.readValue(raw, Map.class);
            if (!(parsed instanceof Map)) {
                throw new IllegalArgumentException("reload body must be a JSON object");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> body = (Map<String, Object>) parsed;
            return body;
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (Exception e) {
            throw new IllegalArgumentException("reload body must be a JSON object");
        }
    }

    private static String readBodyText(HttpExchange exchange) throws IOException {
        InputStream input = exchange.getRequestBody();
        if (input == null) {
            return "";
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            output.write(buffer, 0, read);
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private interface HandlerAction {
        Object handle(HttpExchange exchange) throws Exception;
    }

    static final class ResponseEnvelope {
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
            RuleStateStore.setEnabled(scriptDir, (String) id, enabled);
            RetransformResult rt = JrunmockAgent.notifyRulesChanged();
            Map<String, Object> response = ok("id", id);
            response.put("retransform", rt);
            return response;
        }
    }


    private final class DeleteAction implements HandlerAction {
        @Override
        public Object handle(HttpExchange exchange) throws Exception {
            Map<String, Object> body = readJson(exchange);
            Object id = body.get("id");
            if (!(id instanceof String) || ((String) id).trim().isEmpty()) {
                return error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "id is required");
            }
            boolean found = registry.remove((String) id);
            if (!found) {
                return error(HttpURLConnection.HTTP_NOT_FOUND, "not_found", "rule not found: " + id);
            }
            RuleStateStore.delete(scriptDir, (String) id);
            RetransformResult rt = JrunmockAgent.notifyRulesChanged();
            Map<String, Object> response = ok("id", id);
            response.put("retransform", rt);
            return response;
        }
    }


    static Map<String, Object> ok(String key1, Object value1, String key2, Object value2) {
        return ControlResponses.ok(key1, value1, key2, value2);
    }
}
