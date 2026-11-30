package io.jrunmock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jrunmock.spi.PluginHost;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class RuleLoader {
    private final ObjectMapper objectMapper;

    public RuleLoader(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public RuleLoadResult load(Path scriptDir) {
        List<MockRule> rules = new ArrayList<MockRule>();
        List<RuleError> errors = new ArrayList<RuleError>();
        if (scriptDir == null || !Files.isDirectory(scriptDir)) {
            errors.add(new RuleError(path(scriptDir), null, "scriptDir is not a directory"));
            return new RuleLoadResult(rules, errors);
        }

        List<Path> files = new ArrayList<Path>();
        try {
            Files.walkFileTree(scriptDir, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (file.getFileName().toString().endsWith(".mock.json")) {
                        files.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            errors.add(new RuleError(path(scriptDir), null, "failed to scan scriptDir: " + e.getMessage()));
            return new RuleLoadResult(rules, errors);
        }

        Set<String> ids = new HashSet<String>();
        for (Path file : files) {
            loadFile(file, rules, errors, ids);
        }
        return new RuleLoadResult(RuleStateStore.apply(scriptDir, rules), errors);
    }

    private void loadFile(Path file, List<MockRule> rules, List<RuleError> errors, Set<String> ids) {
        JsonNode root;
        try (InputStream input = Files.newInputStream(file)) {
            root = objectMapper.readTree(input);
        } catch (Exception e) {
            errors.add(new RuleError(path(file), null, "failed to parse json: " + e.getMessage()));
            return;
        }

        if (root.isArray()) {
            int index = 0;
            for (JsonNode node : root) {
                parseRule(file, node, "[" + index + "]", rules, errors, ids);
                index++;
            }
        } else if (root.isObject()) {
            parseRule(file, root, null, rules, errors, ids);
        } else {
            errors.add(new RuleError(path(file), null, "rule document must be an object or array"));
        }
    }

    private void parseRule(Path file, JsonNode node, String suffix, List<MockRule> rules, List<RuleError> errors, Set<String> ids) {
        List<String> validation = new ArrayList<String>();
        if (!node.isObject()) {
            errors.add(new RuleError(path(file), suffix, "rule must be an object"));
            return;
        }

        String id = text(node, "id", null);
        String kind = text(node, "kind", "mock");
        boolean enabled = bool(node, "enabled", true);
        int priority = integer(node, "priority", 0, validation);
        int maxHits = integer(node, "maxHits", MockRule.UNLIMITED_MAX_HITS, validation);
        if (node.has("maxHits") && maxHits < MockRule.UNLIMITED_MAX_HITS) {
            validation.add("maxHits must be a non-negative integer");
        }
        requireText("id", id, validation);
        if (id != null && !ids.add(id)) {
            validation.add("duplicate id: " + id);
        }

        if ("forward".equals(kind)) {
            parseForwardRule(file, node, suffix, id, enabled, priority, maxHits, rules, errors, validation);
        } else {
            parseMockRule(file, node, suffix, id, enabled, priority, maxHits, rules, errors, validation);
        }
    }

    private void parseMockRule(Path file, JsonNode node, String suffix, String id, boolean enabled, int priority, int maxHits, List<MockRule> rules, List<RuleError> errors, List<String> validation) {
        String className = text(node, "className", null);
        String method = text(node, "method", null);
        String when = text(node, "when", "");
        List<String> parameterTypes = strings(node.get("parameterTypes"), "parameterTypes", validation);
        ThrowSpec throwsSpec = throwSpec(node.get("throws"), validation);
        MockScriptSpec script = scriptSpec(node.get("script"), validation);
        JsonNode returns = node.get("returns");
        CliSpec cli = cliSpec(node.get("cli"), validation);
        ForwardSpec forward = forwardSpec(node.get("forward"), validation);
        String returnType = text(node, "returnType", null);

        requireText("className", className, validation);
        requireText("method", method, validation);
        int behaviorCount = (node.has("returns") ? 1 : 0) + (throwsSpec == null ? 0 : 1) + (script == null ? 0 : 1) + (cli == null ? 0 : 1) + (forward == null ? 0 : 1);
        if (behaviorCount > 1) {
            validation.add("returns, throws, script, cli, and forward are mutually exclusive");
        }
        if (behaviorCount == 0) {
            validation.add("one of returns, throws, script, cli, or forward is required");
        }
        List<String> whenAll = expressionList(node, "whenAll", validation);
        List<String> whenAny = expressionList(node, "whenAny", validation);
        if (!WhenMatcher.isSupported(when, whenAll, whenAny)) {
            validation.add("unsupported when expression: " + when);
        }

        if (!validation.isEmpty()) {
            errors.add(new RuleError(path(file), idOrSuffix(id, suffix), join(validation)));
            return;
        }

        rules.add(new MockRule(id, className, method, parameterTypes, when, returns, throwsSpec, script, null, forward, cli, returnType, enabled, priority, maxHits, whenAll, whenAny));
    }

    private void parseForwardRule(Path file, JsonNode node, String suffix, String id, boolean enabled, int priority, int maxHits, List<MockRule> rules, List<RuleError> errors, List<String> validation) {
        String domain = text(node, "domain", null);
        String className = text(node, "className", null);
        String method = text(node, "method", null);
        String when = text(node, "when", "");
        List<String> parameterTypes = strings(node.get("parameterTypes"), "parameterTypes", validation);
        boolean hasDomain = domain != null && !domain.trim().isEmpty();
        boolean hasClassName = className != null && !className.trim().isEmpty();
        if (!hasDomain && !hasClassName) {
            validation.add("forward rule requires domain or className");
        }
        if (hasClassName) {
            requireText("method", method, validation);
        }
        if (!hasDomain) {
            domain = null;
        }

        String defaultMode = hasDomain ? "osp" : PluginHost.MODE_INVOKE;
        String mode = text(node, "mode", defaultMode);
        ForwardSpec forward = forwardSpec(node.get("forward"), validation, mode);
        if (forward == null) {
            validation.add("forward rule requires a forward target");
        }
        if (hasDomain && !PluginHost.hasDomainMatcher()) {
            validation.add(PluginHost.missingDomainMatcherMessage());
        }

        List<String> whenAll = expressionList(node, "whenAll", validation);
        List<String> whenAny = expressionList(node, "whenAny", validation);
        if (!WhenMatcher.isSupported(when, whenAll, whenAny)) {
            validation.add("unsupported when expression: " + when);
        }

        if (!validation.isEmpty()) {
            errors.add(new RuleError(path(file), idOrSuffix(id, suffix), join(validation)));
            return;
        }

        rules.add(new MockRule(id, className, method, parameterTypes, when, null, null, null, domain, forward, null, null, enabled, priority, maxHits, whenAll, whenAny));
    }

    private static ForwardSpec forwardSpec(JsonNode node, List<String> errors) {
        return forwardSpec(node, errors, PluginHost.MODE_INVOKE);
    }

    private static ForwardSpec forwardSpec(JsonNode node, List<String> errors, String mode) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isObject()) {
            errors.add("forward must be an object");
            return null;
        }
        String host = text(node, "host", "127.0.0.1");
        int port = integer(node, "port", 0, errors);
        if (port <= 0) {
            errors.add("forward.port is required and must be positive");
        }
        int timeoutMs = integer(node, "timeoutMs", ForwardSpec.DEFAULT_TIMEOUT_MS, errors);
        String onError = text(node, "onError", "fallback");
        if (!"fallback".equals(onError) && !"throw".equals(onError)) {
            errors.add("forward.onError must be 'fallback' or 'throw'");
        }
        String channel = text(node, "channel", ForwardSpec.DEFAULT_CHANNEL);
        if (!"bean".equals(channel) && !"local".equals(channel)) {
            errors.add("forward.channel must be 'bean' or 'local'");
        }
        String targetInterface = text(node, "interface", null);
        String forwardMode = text(node, "mode", mode);
        if (forwardMode == null || forwardMode.trim().isEmpty()) {
            forwardMode = mode;
        }
        Map<String, Object> attributes = extraAttributes(node);
        if (!errors.isEmpty()) {
            return null;
        }
        ForwardSpec spec = new ForwardSpec(host, port, timeoutMs, onError, channel, forwardMode, targetInterface, attributes);
        PluginHost.validateForward(spec, node, errors);
        if (!errors.isEmpty()) {
            return null;
        }
        return spec;
    }

    /**
     * Stash plugin-specific forward fields (jobClass, cliDiscovery, ...) so core stays unaware
     * of middleware conventions. Known transport fields are excluded.
     */
    private static Map<String, Object> extraAttributes(JsonNode node) {
        Map<String, Object> attributes = new LinkedHashMap<String, Object>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String key = entry.getKey();
            if (isCoreForwardField(key)) {
                continue;
            }
            attributes.put(key, jsonValue(entry.getValue()));
        }
        return attributes;
    }

    private static boolean isCoreForwardField(String key) {
        return "host".equals(key) || "port".equals(key) || "timeoutMs".equals(key)
                || "onError".equals(key) || "channel".equals(key) || "mode".equals(key)
                || "interface".equals(key);
    }

    private static Object jsonValue(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isInt() || node.isLong()) {
            return node.numberValue();
        }
        if (node.isNumber()) {
            return node.numberValue();
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isArray()) {
            List<Object> values = new ArrayList<Object>();
            for (JsonNode child : node) {
                values.add(jsonValue(child));
            }
            return values;
        }
        if (node.isObject()) {
            Map<String, Object> values = new LinkedHashMap<String, Object>();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                values.put(entry.getKey(), jsonValue(entry.getValue()));
            }
            return values;
        }
        return node.asText();
    }

    private static CliSpec cliSpec(JsonNode node, List<String> errors) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isObject()) {
            errors.add("cli must be an object");
            return null;
        }
        String command = text(node, "command", null);
        if (command == null || command.trim().isEmpty()) {
            errors.add("cli.command is required");
            return null;
        }
        int bridgePort = integer(node, "bridgePort", CliSpec.DEFAULT_BRIDGE_PORT, errors);
        int timeoutMs = integer(node, "timeoutMs", CliSpec.DEFAULT_TIMEOUT_MS, errors);
        String onError = text(node, "onError", CliSpec.DEFAULT_ON_ERROR);
        if (!"fallback".equals(onError) && !"throw".equals(onError)) {
            errors.add("cli.onError must be 'fallback' or 'throw'");
        }
        if (!errors.isEmpty()) {
            return null;
        }
        return new CliSpec(command, bridgePort, timeoutMs, onError);
    }

    private static ThrowSpec throwSpec(JsonNode node, List<String> errors) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isObject()) {
            errors.add("throws must be an object");
            return null;
        }
        String className = text(node, "className", null);
        requireText("throws.className", className, errors);
        return new ThrowSpec(className, text(node, "message", null));
    }

    private static MockScriptSpec scriptSpec(JsonNode node, List<String> errors) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isObject()) {
            errors.add("script must be an object");
            return null;
        }
        String mvel = text(node, "mvel", null);
        requireText("script.mvel", mvel, errors);
        if (mvel == null || mvel.trim().isEmpty()) {
            return null;
        }
        int timeoutMs = integer(node, "timeoutMs", MockScriptSpec.DEFAULT_TIMEOUT_MS, errors);
        String onTimeout = text(node, "onTimeout", MockScriptSpec.DEFAULT_ON_TIMEOUT);
        if (!"throw".equals(onTimeout) && !"fallback".equals(onTimeout) && !"return".equals(onTimeout)) {
            errors.add("script.onTimeout must be 'throw', 'fallback', or 'return'");
            onTimeout = MockScriptSpec.DEFAULT_ON_TIMEOUT;
        }
        JsonNode onTimeoutReturns = node.get("onTimeoutReturns");
        return new MockScriptSpec(mvel, timeoutMs, onTimeout, onTimeoutReturns);
    }

    private static List<String> strings(JsonNode node, String field, List<String> errors) {
        List<String> values = new ArrayList<String>();
        if (node == null || node.isNull()) {
            return values;
        }
        if (!node.isArray()) {
            errors.add(field + " must be an array");
            return values;
        }
        Iterator<JsonNode> iterator = node.elements();
        while (iterator.hasNext()) {
            JsonNode value = iterator.next();
            if (!value.isTextual() || value.asText().trim().isEmpty()) {
                errors.add(field + " entries must be non-empty strings");
            } else {
                values.add(value.asText());
            }
        }
        return values;
    }

    private static int integer(JsonNode node, String field, int fallback, List<String> errors) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return fallback;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            errors.add(field + " must be an integer");
            return fallback;
        }
        return value.asInt();
    }

    private static boolean bool(JsonNode node, String field, boolean fallback) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? fallback : value.asBoolean(fallback);
    }

    private static String text(JsonNode node, String field, String fallback) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? fallback : value.asText();
    }

    private static void requireText(String field, String value, List<String> errors) {
        if (value == null || value.trim().isEmpty()) {
            errors.add(field + " is required");
        }
    }

    private static List<String> expressionList(JsonNode node, String field, List<String> validation) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return Collections.emptyList();
        }
        if (!value.isArray()) {
            validation.add(field + " must be an array of strings");
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        for (JsonNode item : value) {
            if (!item.isTextual()) {
                validation.add(field + " entries must be strings");
                continue;
            }
            String expr = item.asText();
            if (!WhenMatcher.isSupported(expr)) {
                validation.add("unsupported " + field + " expression: " + expr);
            }
            out.add(expr);
        }
        return out;
    }

    private static String join(List<String> values) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                out.append("; ");
            }
            out.append(values.get(i));
        }
        return out.toString();
    }

    private static String idOrSuffix(String id, String suffix) {
        if (id != null && !id.trim().isEmpty()) {
            return id;
        }
        return suffix;
    }

    private static String path(Path path) {
        return path == null ? null : path.toString();
    }
}

