package com.vip.jmock.mock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Persistence overlay for control-plane enable/disable/delete.
 * Lives next to the script directory as {@code .jmock-rule-state.json}; it is not
 * a rule document and is ignored by {@link RuleLoader}'s {@code .mock.json} scan.
 * {@code ~/.jmock/mock-agent-<pid>.json} remains attach status only.
 */
final class RuleStateStore {
    static final String FILE_NAME = ".jmock-rule-state.json";

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    private RuleStateStore() {
    }

    static Path path(Path scriptDir) {
        return scriptDir.resolve(FILE_NAME);
    }

    static void setEnabled(Path scriptDir, String id, boolean enabled) throws IOException {
        State state = read(scriptDir);
        state.deleted.remove(id);
        state.enabled.put(id, Boolean.valueOf(enabled));
        write(scriptDir, state);
    }

    static void delete(Path scriptDir, String id) throws IOException {
        State state = read(scriptDir);
        state.enabled.remove(id);
        state.deleted.add(id);
        write(scriptDir, state);
    }

    static List<MockRule> apply(Path scriptDir, List<MockRule> rules) {
        State state = read(scriptDir);
        if (state.enabled.isEmpty() && state.deleted.isEmpty()) {
            return rules;
        }
        List<MockRule> next = new ArrayList<MockRule>(rules.size());
        for (MockRule rule : rules) {
            if (state.deleted.contains(rule.getId())) {
                continue;
            }
            Boolean overlay = state.enabled.get(rule.getId());
            if (overlay != null && overlay.booleanValue() != rule.isEnabled()) {
                next.add(rule.withEnabled(overlay.booleanValue()));
            } else {
                next.add(rule);
            }
        }
        return next;
    }

    static State read(Path scriptDir) {
        State state = new State();
        if (scriptDir == null) {
            return state;
        }
        Path file = path(scriptDir);
        if (!Files.isRegularFile(file)) {
            return state;
        }
        try {
            JsonNode root = MAPPER.readTree(file.toFile());
            JsonNode enabled = root.get("enabled");
            if (enabled != null && enabled.isObject()) {
                Iterator<String> names = enabled.fieldNames();
                while (names.hasNext()) {
                    String id = names.next();
                    JsonNode value = enabled.get(id);
                    if (value != null && value.isBoolean()) {
                        state.enabled.put(id, Boolean.valueOf(value.asBoolean()));
                    }
                }
            }
            JsonNode deleted = root.get("deleted");
            if (deleted != null && deleted.isArray()) {
                for (JsonNode item : deleted) {
                    if (item.isTextual() && !item.asText().trim().isEmpty()) {
                        state.deleted.add(item.asText());
                    }
                }
            }
        } catch (Exception e) {
            JmMockAgent.debug("failed to read " + file + ": " + e.getMessage());
        }
        return state;
    }

    private static void write(Path scriptDir, State state) throws IOException {
        if (scriptDir == null) {
            throw new IOException("scriptDir is required to persist rule state");
        }
        Files.createDirectories(scriptDir);
        Map<String, Object> json = new LinkedHashMap<String, Object>();
        json.put("enabled", state.enabled);
        json.put("deleted", new ArrayList<String>(state.deleted));
        Path file = path(scriptDir);
        Files.write(file, MAPPER.writeValueAsString(json).getBytes(StandardCharsets.UTF_8));
    }

    static final class State {
        final Map<String, Boolean> enabled = new LinkedHashMap<String, Boolean>();
        final Set<String> deleted = new LinkedHashSet<String>();
    }
}
