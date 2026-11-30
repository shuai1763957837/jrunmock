package io.jrunmock;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Forward action: route an intercepted call to another process instead of returning a
 * static value.
 *
 * <p>The core agent implements {@code invoke} (alias {@code peer}): HTTP POST to a peer
 * agent's {@code /invoke} endpoint. Other modes (for example {@code osp}, {@code saturn},
 * {@code saturn-direct}) are provided by plugins through
 * {@link io.jrunmock.spi.ForwardHandler}. Plugin-specific fields live in {@link #getAttributes()}.
 */
public final class ForwardSpec {
    public static final int DEFAULT_TIMEOUT_MS = 10000;
    public static final String DEFAULT_CHANNEL = "bean";
    public static final String MODE_INVOKE = "invoke";

    private final String host;
    private final int port;
    private final int timeoutMs;
    private final String onError;
    private final String channel;
    private final String mode;
    private final String targetInterface;
    private final Map<String, Object> attributes;

    public ForwardSpec(String host, int port, int timeoutMs, String onError, String channel, String targetInterface) {
        this(host, port, timeoutMs, onError, channel, MODE_INVOKE, targetInterface, null);
    }

    public ForwardSpec(String host, int port, int timeoutMs, String onError, String channel, String mode, String targetInterface, Map<String, Object> attributes) {
        this.host = host;
        this.port = port;
        this.timeoutMs = timeoutMs;
        this.onError = onError;
        this.channel = channel != null ? channel : DEFAULT_CHANNEL;
        this.mode = (mode == null || mode.trim().isEmpty()) ? MODE_INVOKE : mode;
        this.targetInterface = targetInterface;
        this.attributes = attributes == null
                ? Collections.<String, Object>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(attributes));
    }

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public String getOnError() {
        return onError;
    }

    public String getChannel() {
        return channel;
    }

    public String getMode() {
        return mode;
    }

    public String getTargetInterface() {
        return targetInterface;
    }

    /** @deprecated use {@link #getTargetInterface()} */
    public String getOspInterface() {
        return targetInterface;
    }

    public Map<String, Object> getAttributes() {
        return attributes;
    }

    public Object getAttribute(String key) {
        return attributes.get(key);
    }

    public String getAttributeString(String key) {
        Object value = attributes.get(key);
        return value == null ? null : String.valueOf(value);
    }

    public boolean isCoreInvokeMode() {
        return io.jrunmock.spi.PluginHost.isCoreForwardMode(mode);
    }

    public boolean isFallbackOnError() {
        return !"throw".equals(onError);
    }
}
