package com.vip.jrunmock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.jrunmock.CliBridgeClient;
import io.jrunmock.CliBridgeException;
import io.jrunmock.CliSpec;
import io.jrunmock.ForwardClient;
import io.jrunmock.ForwardSpec;
import io.jrunmock.JsonBridge;
import io.jrunmock.MockDecision;
import io.jrunmock.MockMetrics;
import io.jrunmock.MockRuntime;
import io.jrunmock.MockRule;
import io.jrunmock.ThrowSpec;
import io.jrunmock.spi.ForwardHandler;
import io.jrunmock.spi.ForwardRequest;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Saturn {@code saturn} (legacy CLI discovery) and {@code saturn-direct} forward modes.
 */
public final class SaturnForwardHandler implements ForwardHandler {
    @Override
    public boolean supports(ForwardSpec spec) {
        String mode = spec.getMode();
        return "saturn".equals(mode) || "saturn-direct".equals(mode);
    }

    @Override
    public void validate(ForwardSpec spec, com.fasterxml.jackson.databind.JsonNode forwardNode, List<String> errors) {
        if ("saturn-direct".equals(spec.getMode())) {
            String jobClass = spec.getAttributeString("jobClass");
            if (jobClass == null || jobClass.trim().isEmpty()) {
                errors.add("saturn-direct mode requires forward.jobClass");
            }
        }
        Object raw = spec.getAttribute("cliDiscovery");
        if (raw != null && CliDiscoverySpec.fromAttribute(raw) == null) {
            errors.add("cliDiscovery must be an object with a command");
        }
    }

    @Override
    public MockDecision decide(ForwardRequest request) {
        MockRule rule = request.getRule();
        ForwardSpec spec = request.getSpec();
        if ("saturn-direct".equals(spec.getMode())) {
            return decideSaturnDirectForward(rule, spec, request.getClassName(), request.getMethod(),
                    request.getParameterTypes(), request.getArgs(), request.getReturnType(), request.getClassLoader(),
                    request.getMetrics());
        }
        return decideSaturnForward(rule, spec, request.getClassName(), request.getMethod(),
                request.getParameterTypes(), request.getArgs(), request.getReturnType(), request.getClassLoader(),
                request.getInstance(), request.getMetrics(), request.getObjectMapper());
    }

    private MockDecision decideSaturnForward(MockRule rule, ForwardSpec spec, String className, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader, Object instance, MockMetrics metrics, ObjectMapper objectMapper) {
        String discoveredDomain = null;
        String discoveredJobClass = null;
        String targetHost = spec.getHost();
        int targetPort = spec.getPort();

        // CLI Discovery step (if configured)
        CliDiscoverySpec discovery = CliDiscoverySpec.fromAttribute(spec.getAttribute("cliDiscovery"));
        if (discovery != null) {
            try {
                // Read channel from instance
                String channel = readInstanceField(instance, discovery.getChannelField());
                if (channel == null) {
                    log("saturn forward: could not read channel field '" + discovery.getChannelField() + "' from instance");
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
                    java.net.InetSocketAddress provider = ProviderRegistry.getInstance().lookup(discoveredDomain);
                    if (provider != null) {
                        targetHost = provider.getHostString();
                        targetPort = provider.getPort();
                    }
                }

                log("saturn forward: channel=" + channel + " domain=" + discoveredDomain + " jobClass=" + discoveredJobClass + " target=" + targetHost + ":" + targetPort);
            } catch (CliBridgeException e) {
                metrics.record(rule.getId(), args, "saturn-cli-error");
                if (spec.isFallbackOnError()) { log("saturn CLI discovery failed, falling back: " + e.getMessage()); return null; }
                return new MockDecision(rule, null, new RuntimeException("saturn CLI discovery error: " + e.getMessage(), e));
            } catch (Throwable e) {
                metrics.record(rule.getId(), args, "saturn-cli-error");
                if (spec.isFallbackOnError()) { log("saturn CLI discovery failed, falling back: " + e.getMessage()); return null; }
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
                    Throwable businessEx = MockRuntime.createThrowable(new ThrowSpec(exceptionClass, message), classLoader);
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
                log("saturn forward failed, falling back: " + e.getMessage());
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
    private MockDecision decideSaturnDirectForward(MockRule rule, ForwardSpec spec, String className, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader, MockMetrics metrics) {
        String jobClass = spec.getAttributeString("jobClass");
        String jobName = spec.getAttributeString("jobName") != null ? spec.getAttributeString("jobName") : jobClass;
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
            if (spec.getAttributeString("jobParameter") != null) {
                request.put("jobParameter", spec.getAttributeString("jobParameter"));
            }
            request.put("shardItem", 0);

            // 原始 VMS publish 是异步投递：后台线程发送，调用线程立即返回，不等结果
            byte[] body = JsonBridge.toBytes(request);
            String url = "http://" + targetHost + ":" + targetPort + "/invoke-saturn-job";
            Thread dispatcher = new Thread(() -> postSaturnJob(rule, spec, url, body));
            dispatcher.setName("jrunmock-saturn-forward");
            dispatcher.setDaemon(true);
            dispatcher.start();

            metrics.record(rule.getId(), args, "saturn-forward-async");
            return new MockDecision(rule, null, null);
        } catch (Throwable e) {
            metrics.record(rule.getId(), args, "saturn-forward-error");
            if (spec.isFallbackOnError()) {
                log("saturn direct forward failed, falling back: " + e.getMessage());
                return null;
            }
            return new MockDecision(rule, null, e instanceof Throwable ? (Throwable) e : new RuntimeException(e));
        }
    }

    /** 后台投递 /invoke-saturn-job；结果只记 debug，不影响调用线程。 */
    private void postSaturnJob(MockRule rule, ForwardSpec spec, String url, byte[] body) {
        java.net.HttpURLConnection conn = null;
        try {
            conn = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(Math.min(spec.getTimeoutMs(), 5000));
            conn.setReadTimeout(spec.getTimeoutMs());
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            java.io.OutputStream output = conn.getOutputStream();
            output.write(body);
            output.flush();
            output.close();
            int status = conn.getResponseCode();
            if (status >= 400) {
                log("async saturn forward got HTTP " + status);
            }
        } catch (Throwable e) {
            log("async saturn forward failed: " + e.getMessage());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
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


    private static void log(String message) {
        MockRuntime.debug(message);
    }
}
