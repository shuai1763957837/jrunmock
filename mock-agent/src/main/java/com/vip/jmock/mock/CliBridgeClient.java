package com.vip.jmock.mock;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sends a CLI command to the CLI Bridge service's {@code /cli-exec} endpoint and returns
 * the captured stdout, or throws {@link CliBridgeException} on failure.
 */
public final class CliBridgeClient {

    private CliBridgeClient() {
    }

    @SuppressWarnings("unchecked")
    public static String execute(CliSpec spec, String interpolatedCommand, Object[] args, String[] argTypes) throws Exception {
        Map<String, Object> request = new LinkedHashMap<String, Object>();
        request.put("command", interpolatedCommand);
        List<String> serializedArgs = new ArrayList<String>();
        if (args != null) {
            for (Object arg : args) {
                serializedArgs.add(String.valueOf(arg));
            }
        }
        request.put("args", serializedArgs);
        List<String> argTypeList = new ArrayList<String>();
        if (argTypes != null) {
            for (String at : argTypes) {
                argTypeList.add(at);
            }
        }
        request.put("argTypes", argTypeList);
        request.put("timeoutMs", spec.getTimeoutMs());

        byte[] body = JsonBridge.toBytes(request);
        String url = "http://127.0.0.1:" + spec.getBridgePort() + "/cli-exec";
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(Math.min(5000, spec.getTimeoutMs() / 3));
        conn.setReadTimeout(spec.getTimeoutMs());
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        try {
            OutputStream output = conn.getOutputStream();
            output.write(body);
            output.flush();
            output.close();
            int status = conn.getResponseCode();
            InputStream input = status < 400 ? conn.getInputStream() : conn.getErrorStream();
            byte[] responseBytes = readAll(input);
            input.close();
            String responseText = new String(responseBytes, StandardCharsets.UTF_8);
            Map<String, Object> response = (Map<String, Object>) JsonBridge.parseJson(responseText, Map.class, null);
            if (Boolean.TRUE.equals(response.get("ok"))) {
                return (String) response.get("stdout");
            }
            String error = (String) response.get("error");
            int exitCode = response.get("exitCode") instanceof Number ? ((Number) response.get("exitCode")).intValue() : 1;
            throw new CliBridgeException(error != null ? error : "cli-exec failed with status " + status, exitCode);
        } finally {
            conn.disconnect();
        }
    }

    public static String interpolate(String template, Object[] args) {
        if (template == null || args == null) {
            return template;
        }
        String result = template;
        for (int i = 0; i < args.length; i++) {
            result = result.replace("{{args[" + i + "]}}", String.valueOf(args[i]));
        }
        return result;
    }

    static byte[] readAll(InputStream input) throws Exception {
        byte[] buffer = new byte[8192];
        int offset = 0;
        while (true) {
            if (offset >= buffer.length) {
                byte[] grown = new byte[buffer.length * 2];
                System.arraycopy(buffer, 0, grown, 0, offset);
                buffer = grown;
            }
            int read = input.read(buffer, offset, buffer.length - offset);
            if (read < 0) {
                break;
            }
            offset += read;
        }
        byte[] result = new byte[offset];
        System.arraycopy(buffer, 0, result, 0, offset);
        return result;
    }
}
