package com.vip.jrunmock;

import io.jrunmock.CliSpec;

import java.util.Collections;
import java.util.Map;

/**
 * CLI discovery specification for saturn forward mode. Describes how to discover
 * the target domain and job class by executing a CLI command that interpolates
 * the channel name from the intercepted instance.
 */
public final class CliDiscoverySpec {
    static final int DEFAULT_BRIDGE_PORT = 37042;
    static final int DEFAULT_TIMEOUT_MS = 15000;
    static final String DEFAULT_ON_ERROR = "fallback";
    static final String DEFAULT_CHANNEL_FIELD = "channelName";

    private final String command;
    private final String channelField;
    private final int bridgePort;
    private final int timeoutMs;
    private final String onError;
    private final Map<String, String> outputMapping;

    public CliDiscoverySpec(String command, String channelField, int bridgePort, int timeoutMs, String onError, Map<String, String> outputMapping) {
        this.command = command;
        this.channelField = channelField != null ? channelField : DEFAULT_CHANNEL_FIELD;
        this.bridgePort = bridgePort;
        this.timeoutMs = timeoutMs;
        this.onError = onError != null ? onError : DEFAULT_ON_ERROR;
        this.outputMapping = outputMapping != null ? Collections.unmodifiableMap(outputMapping) : Collections.emptyMap();
    }

    public String getCommand() { return command; }
    public String getChannelField() { return channelField; }
    public int getBridgePort() { return bridgePort; }
    public int getTimeoutMs() { return timeoutMs; }
    public String getOnError() { return onError; }
    public Map<String, String> getOutputMapping() { return outputMapping; }
    public boolean isFallbackOnError() { return !"throw".equals(onError); }

    /**
     * Convert to CliSpec for execution via CliBridgeClient.
     */

    @SuppressWarnings("unchecked")
    public static CliDiscoverySpec fromAttribute(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof CliDiscoverySpec) {
            return (CliDiscoverySpec) raw;
        }
        if (!(raw instanceof Map)) {
            return null;
        }
        Map<?, ?> map = (Map<?, ?>) raw;
        String command = map.get("command") == null ? null : String.valueOf(map.get("command"));
        String channelField = map.get("channelField") == null ? DEFAULT_CHANNEL_FIELD : String.valueOf(map.get("channelField"));
        int bridgePort = toInt(map.get("bridgePort"), DEFAULT_BRIDGE_PORT);
        int timeoutMs = toInt(map.get("timeoutMs"), DEFAULT_TIMEOUT_MS);
        String onError = map.get("onError") == null ? DEFAULT_ON_ERROR : String.valueOf(map.get("onError"));
        Map<String, String> outputMapping = new java.util.LinkedHashMap<String, String>();
        Object mapping = map.get("outputMapping");
        if (mapping instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) mapping).entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    outputMapping.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
                }
            }
        }
        return new CliDiscoverySpec(command, channelField, bridgePort, timeoutMs, onError, outputMapping);
    }

    private static int toInt(Object value, int fallback) {
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value));
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    public CliSpec asCliSpec() {
        return new CliSpec(command, bridgePort, timeoutMs, onError);
    }
}
