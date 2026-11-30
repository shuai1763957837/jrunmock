package io.jrunmock;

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
 * Sends an intercepted method call to a peer mock-agent's {@code /invoke} endpoint and
 * deserializes the result back into the caller's type system.
 */
public final class ForwardClient {

    private ForwardClient() {
    }

    @SuppressWarnings("unchecked")
    public static Object invoke(ForwardSpec spec, String ospInterface, String method, String[] parameterTypes, Object[] args, Class<?> returnType, ClassLoader classLoader) throws Exception {
        Map<String, Object> request = new LinkedHashMap<String, Object>();
        String iface = ospInterface != null ? ospInterface : spec.getTargetInterface();
        if (iface != null) {
            request.put("interface", iface);
        }
        request.put("method", method);
        List<String> paramList = new ArrayList<String>();
        for (String pt : parameterTypes) {
            paramList.add(pt);
        }
        request.put("parameterTypes", paramList);
        List<Object> serializedArgs = new ArrayList<Object>();
        if (args != null) {
            for (Object arg : args) {
                serializedArgs.add(JsonBridge.toJson(arg, arg != null ? arg.getClass().getClassLoader() : classLoader));
            }
        }
        request.put("args", serializedArgs);

        byte[] body = JsonBridge.toBytes(request);
        String url = "http://" + spec.getHost() + ":" + spec.getPort() + "/invoke";
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(Math.min(spec.getTimeoutMs(), 5000));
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
            Map<String, Object> response = (Map<String, Object>) JsonBridge.parseJson(responseText, Map.class, classLoader);
            if (Boolean.TRUE.equals(response.get("ok"))) {
                Object rawResult = response.get("result");
                String resultType = (String) response.get("resultType");
                return JsonBridge.fromJson(rawResult, resultType != null ? resultType : returnType.getName(), classLoader);
            }
            String exceptionClass = (String) response.get("exceptionClass");
            String message = (String) response.get("message");
            if (exceptionClass != null) {
                throw new ForwardException(exceptionClass, message);
            }
            String code = (String) response.get("code");
            throw new RuntimeException("forward invoke failed: " + (code != null ? code : status) + " " + responseText);
        } finally {
            conn.disconnect();
        }
    }

    public static byte[] readAll(InputStream input) throws Exception {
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
