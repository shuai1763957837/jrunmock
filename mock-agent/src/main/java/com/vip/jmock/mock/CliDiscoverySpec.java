package com.vip.jmock.mock;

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

    CliDiscoverySpec(String command, String channelField, int bridgePort, int timeoutMs, String onError, Map<String, String> outputMapping) {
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
    public CliSpec asCliSpec() {
        return new CliSpec(command, bridgePort, timeoutMs, onError);
    }
}
