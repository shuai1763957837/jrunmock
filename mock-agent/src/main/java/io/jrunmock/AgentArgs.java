package io.jrunmock;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

final class AgentArgs {
    final Path scriptDir;
    final int port;
    final Path statusFile;
    final boolean debug;
    /** 0 = use evaluator default / -Djrunmock.script.poolSize (fallback -Djmock.script.poolSize). */
    final int scriptPoolSize;
    final String plugins;
    final String pluginDir;

    private AgentArgs(Path scriptDir, int port, Path statusFile, boolean debug, int scriptPoolSize, String plugins, String pluginDir) {
        this.scriptDir = scriptDir;
        this.port = port;
        this.statusFile = statusFile;
        this.debug = debug;
        this.scriptPoolSize = scriptPoolSize;
        this.plugins = plugins;
        this.pluginDir = pluginDir;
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
        int scriptPoolSize = integer(values, "scriptPoolSize", 0);
        if (scriptPoolSize == 0) {
            String prop = firstProperty("jrunmock.script.poolSize", "jmock.script.poolSize");
            if (prop != null && !prop.trim().isEmpty()) {
                try {
                    scriptPoolSize = Integer.parseInt(prop.trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("jrunmock.script.poolSize must be an integer", e);
                }
            }
        }
        if (scriptPoolSize < 0) {
            throw new IllegalArgumentException("scriptPoolSize must be >= 0");
        }
        String plugins = emptyToNull(values.get("plugins"));
        String pluginDir = emptyToNull(values.get("pluginDir"));
        return new AgentArgs(scriptDir.toAbsolutePath().normalize(), port, statusFile, debug, scriptPoolSize, plugins, pluginDir);
    }

    private static Path path(Map<String, String> values, String key, Path fallback) {
        String value = values.get(key);
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        return Paths.get(value).toAbsolutePath().normalize();
    }

    private static String firstProperty(String first, String second) {
        String value = System.getProperty(first);
        if (value != null && !value.trim().isEmpty()) {
            return value;
        }
        return System.getProperty(second);
    }

    private static String emptyToNull(String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        return value.trim();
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
