package com.vip.jmock.mock;

/**
 * CLI execution specification for mock rules. Describes a CLI command template
 * that is dispatched to the CLI Bridge service, with configurable timeout and
 * error-handling policy.
 */
public final class CliSpec {
    static final int DEFAULT_BRIDGE_PORT = 37042;
    static final int DEFAULT_TIMEOUT_MS = 15000;
    static final String DEFAULT_ON_ERROR = "fallback";

    private final String command;
    private final int bridgePort;
    private final int timeoutMs;
    private final String onError;

    CliSpec(String command, int bridgePort, int timeoutMs, String onError) {
        this.command = command;
        this.bridgePort = bridgePort;
        this.timeoutMs = timeoutMs;
        this.onError = onError != null ? onError : DEFAULT_ON_ERROR;
    }

    public String getCommand() {
        return command;
    }

    public int getBridgePort() {
        return bridgePort;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public String getOnError() {
        return onError;
    }

    public boolean isFallbackOnError() {
        return !"throw".equals(onError);
    }
}
