package com.vip.jmock.mock;

/**
 * Forward action: route an intercepted call to a peer mock-agent's {@code /invoke} endpoint
 * (OSP mode) or {@code /invoke-saturn-job} endpoint (saturn mode) instead of returning a
 * static value. The target bean (the OSP service interface) is resolved from the matched
 * class at decide time, so only the transport target lives here.
 */
public final class ForwardSpec {
    static final int DEFAULT_TIMEOUT_MS = 10000;
    static final String DEFAULT_CHANNEL = "bean";

    private final String host;
    private final int port;
    private final int timeoutMs;
    private final String onError;
    private final String channel;
    private final String ospInterface;   // optional: OSP service interface to call on provider
    private final String mode;           // "osp" (default), "saturn", or "saturn-direct"
    private final CliDiscoverySpec cliDiscovery;  // optional: CLI discovery config for saturn mode
    private final String jobClass;       // optional: saturn-direct mode, target Saturn job class
    private final String jobName;        // optional: saturn-direct mode, target Saturn job name
    private final String jobParameter;   // optional: SaturnJobExecutionContext.jobParameter

    ForwardSpec(String host, int port, int timeoutMs, String onError, String channel, String ospInterface) {
        this(host, port, timeoutMs, onError, channel, ospInterface, "osp", null, null, null, null);
    }

    ForwardSpec(String host, int port, int timeoutMs, String onError, String channel, String ospInterface, String mode, CliDiscoverySpec cliDiscovery) {
        this(host, port, timeoutMs, onError, channel, ospInterface, mode, cliDiscovery, null, null, null);
    }

    ForwardSpec(String host, int port, int timeoutMs, String onError, String channel, String ospInterface, String mode, CliDiscoverySpec cliDiscovery, String jobClass, String jobName) {
        this(host, port, timeoutMs, onError, channel, ospInterface, mode, cliDiscovery, jobClass, jobName, null);
    }

    ForwardSpec(String host, int port, int timeoutMs, String onError, String channel, String ospInterface, String mode, CliDiscoverySpec cliDiscovery, String jobClass, String jobName, String jobParameter) {
        this.host = host;
        this.port = port;
        this.timeoutMs = timeoutMs;
        this.onError = onError;
        this.channel = channel != null ? channel : DEFAULT_CHANNEL;
        this.ospInterface = ospInterface;
        this.mode = mode != null ? mode : "osp";
        this.cliDiscovery = cliDiscovery;
        this.jobClass = jobClass;
        this.jobName = jobName;
        this.jobParameter = jobParameter;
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

    public String getOspInterface() {
        return ospInterface;
    }

    public String getMode() {
        return mode;
    }

    public CliDiscoverySpec getCliDiscovery() {
        return cliDiscovery;
    }

    public boolean isSaturnMode() {
        return "saturn".equals(mode);
    }

    public boolean isSaturnDirectMode() {
        return "saturn-direct".equals(mode);
    }

    public String getJobClass() {
        return jobClass;
    }

    public String getJobName() {
        return jobName;
    }

    public String getJobParameter() {
        return jobParameter;
    }

    public boolean isFallbackOnError() {
        return !"throw".equals(onError);
    }
}
