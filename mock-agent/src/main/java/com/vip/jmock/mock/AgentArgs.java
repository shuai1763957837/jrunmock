package com.vip.jmock.mock;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

final class AgentArgs {
    final Path scriptDir;
    final int port;
    final Path statusFile;
    final boolean debug;

    private AgentArgs(Path scriptDir, int port, Path statusFile, boolean debug) {
        this.scriptDir = scriptDir;
        this.port = port;
        this.statusFile = statusFile;
        this.debug = debug;
    }

    static AgentArgs parse(String raw) {
        Map<String, String> values = new LinkedHashMap<String, String>();
        if (raw != null && !raw.trim().isEmpty()) {
            String[] parts = raw.split(",");
            for (String part : parts) {
                int idx = part.indexOf('=');
                if (idx <= 0) {
                    throw new IllegalArgumentException("Invalid agent arg segment: " + part);
                }
                values.put(part.substring(0, idx).trim(), part.substring(idx + 1).trim());
            }
        }

        Path scriptDir = path(values, "scriptDir", Paths.get("."));
        int port = integer(values, "port", 0);
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be between 0 and 65535");
        }
        Path statusFile = path(values, "statusFile", null);
        boolean debug = Boolean.parseBoolean(values.containsKey("debug") ? values.get("debug") : "false");
        return new AgentArgs(scriptDir.toAbsolutePath().normalize(), port, statusFile, debug);
    }

    private static Path path(Map<String, String> values, String key, Path fallback) {
        String value = values.get(key);
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        return Paths.get(value).toAbsolutePath().normalize();
    }

    private static int integer(Map<String, String> values, String key, int fallback) {
        String value = values.get(key);
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be an integer", e);
        }
    }
}
