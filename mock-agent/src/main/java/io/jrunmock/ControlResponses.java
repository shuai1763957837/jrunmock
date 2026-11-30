package io.jrunmock;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * JSON envelopes used by the agent control plane and by plugins that register extra endpoints.
 */
public final class ControlResponses {
    private ControlResponses() {
    }

    public static final class ResponseEnvelope {
        public final int status;
        public final Object body;

        public ResponseEnvelope(int status, Object body) {
            this.status = status;
            this.body = body;
        }
    }

    public static Map<String, Object> ok(String key, Object value) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", true);
        out.put(key, value);
        return out;
    }

    public static Map<String, Object> ok(String key1, Object value1, String key2, Object value2) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", true);
        out.put(key1, value1);
        out.put(key2, value2);
        return out;
    }

    public static Map<String, Object> errorBody(String code, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", false);
        out.put("code", code);
        if (message != null) {
            out.put("message", message);
        }
        return out;
    }

    public static ResponseEnvelope error(int status, String code, Object detail) {
        Map<String, Object> out = errorBody(code, null);
        out.put("errors", detail);
        return new ResponseEnvelope(status, out);
    }

    public static ResponseEnvelope errorStatus(int status, String code, String message) {
        return new ResponseEnvelope(status, errorBody(code, message));
    }
}
