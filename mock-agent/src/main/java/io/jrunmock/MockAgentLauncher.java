package io.jrunmock;

import java.lang.reflect.Method;
import java.security.CodeSource;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

public final class MockAgentLauncher {
    private MockAgentLauncher() {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = parseArgs(args);
        String pid = required(options, "pid");
        String agentArgs = agentArgs(options);
        Object vm = attach(pid);
        Class<?> virtualMachine = virtualMachineType();
        try {
            Method loadAgent = virtualMachine.getMethod("loadAgent", String.class, String.class);
            loadAgent.invoke(vm, agentJarPath(), agentArgs);
        } finally {
            Method detach = virtualMachine.getMethod("detach");
            detach.invoke(vm);
        }
    }

    private static Object attach(String pid) throws Exception {
        Method attach = virtualMachineType().getMethod("attach", String.class);
        return attach.invoke(null, pid);
    }

    private static Class<?> virtualMachineType() throws Exception {
        return Class.forName("com.sun.tools.attach.VirtualMachine");
    }

    private static String agentJarPath() throws Exception {
        CodeSource source = MockAgentLauncher.class.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) {
            throw new IllegalStateException("Unable to resolve jrunmock-agent.jar location.");
        }
        return Paths.get(source.getLocation().toURI()).toString();
    }

    private static String agentArgs(Map<String, String> options) {
        Map<String, String> values = new LinkedHashMap<String, String>();
        values.put("scriptDir", required(options, "script-dir"));
        values.put("port", required(options, "port"));
        values.put("statusFile", value(options, "status-file", ""));
        values.put("debug", value(options, "debug", "false"));
        String pool = value(options, "script-pool-size", "");
        if (pool != null && !pool.isEmpty()) {
            values.put("scriptPoolSize", pool);
        }
        String plugins = value(options, "plugins", "");
        if (plugins != null && !plugins.isEmpty()) {
            values.put("plugins", plugins);
        }
        String pluginDir = value(options, "plugin-dir", "");
        if (pluginDir != null && !pluginDir.isEmpty()) {
            values.put("pluginDir", pluginDir);
        }

        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (entry.getValue() == null || entry.getValue().isEmpty()) {
                continue;
            }
            if (out.length() > 0) {
                out.append(',');
            }
            out.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return out.toString();
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> values = new LinkedHashMap<String, String>();
        for (int index = 0; index < args.length; index++) {
            String token = args[index];
            if (!token.startsWith("--")) {
                throw new IllegalArgumentException("Unexpected argument: " + token);
            }
            String key = token.substring(2);
            if (key.isEmpty()) {
                throw new IllegalArgumentException("Invalid argument: " + token);
            }
            String value = "true";
            if (index + 1 < args.length && !args[index + 1].startsWith("--")) {
                value = args[++index];
            }
            values.put(key, value);
        }
        return values;
    }

    private static String required(Map<String, String> values, String key) {
        String value = values.get(key);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("--" + key + " is required");
        }
        return value;
    }

    private static String value(Map<String, String> values, String key, String fallback) {
        String value = values.get(key);
        return value == null ? fallback : value;
    }
}

