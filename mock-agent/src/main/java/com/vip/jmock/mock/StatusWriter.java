package com.vip.jmock.mock;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

final class StatusWriter {
    private final ObjectMapper objectMapper;
    private final Path statusFile;

    StatusWriter(ObjectMapper objectMapper, Path statusFile) {
        this.objectMapper = objectMapper;
        this.statusFile = statusFile;
    }

    void write(String state, int port, int ruleCount, String message) {
        if (statusFile == null) {
            return;
        }
        try {
            Path parent = statusFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> json = readExisting();
            json.put("state", state);
            json.put("port", port);
            json.put("ruleCount", ruleCount);
            json.put("message", message);
            json.put("timestamp", System.currentTimeMillis());
            Files.write(statusFile, objectMapper.writeValueAsString(json).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            JmMockAgent.debug("failed to write status file: " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readExisting() {
        if (statusFile == null || !Files.isRegularFile(statusFile)) {
            return new LinkedHashMap<String, Object>();
        }
        try {
            Object value = objectMapper.readValue(statusFile.toFile(), Map.class);
            if (value instanceof Map) {
                return new LinkedHashMap<String, Object>((Map<String, Object>) value);
            }
        } catch (Exception ignored) {
            // Rewrite malformed status files with the current runtime state.
        }
        return new LinkedHashMap<String, Object>();
    }
}
