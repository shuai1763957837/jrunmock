package com.vip.jmock.mock;

import com.fasterxml.jackson.databind.JsonNode;

public final class MockScriptSpec {
    static final int DEFAULT_TIMEOUT_MS = 5000;
    /** Default: skip original method and throw {@link MockScriptTimeoutException}. */
    static final String DEFAULT_ON_TIMEOUT = "throw";

    private final String mvel;
    private final int timeoutMs;
    /** throw | fallback | return */
    private final String onTimeout;
    /** Used when onTimeout=return; may be null (then null/empty return is attempted). */
    private final JsonNode onTimeoutReturns;

    public MockScriptSpec(String mvel) {
        this(mvel, DEFAULT_TIMEOUT_MS, DEFAULT_ON_TIMEOUT, null);
    }

    public MockScriptSpec(String mvel, int timeoutMs) {
        this(mvel, timeoutMs, DEFAULT_ON_TIMEOUT, null);
    }

    public MockScriptSpec(String mvel, int timeoutMs, String onTimeout, JsonNode onTimeoutReturns) {
        if (mvel == null || mvel.trim().isEmpty()) {
            throw new IllegalArgumentException("script.mvel is required");
        }
        this.mvel = mvel;
        this.timeoutMs = timeoutMs > 0 ? timeoutMs : DEFAULT_TIMEOUT_MS;
        String policy = onTimeout == null || onTimeout.trim().isEmpty() ? DEFAULT_ON_TIMEOUT : onTimeout.trim();
        if (!"throw".equals(policy) && !"fallback".equals(policy) && !"return".equals(policy)) {
            throw new IllegalArgumentException("script.onTimeout must be 'throw', 'fallback', or 'return'");
        }
        this.onTimeout = policy;
        this.onTimeoutReturns = onTimeoutReturns;
    }

    public String getMvel() {
        return mvel;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public String getOnTimeout() {
        return onTimeout;
    }

    public JsonNode getOnTimeoutReturns() {
        return onTimeoutReturns;
    }

    public boolean isThrowOnTimeout() {
        return "throw".equals(onTimeout);
    }

    public boolean isFallbackOnTimeout() {
        return "fallback".equals(onTimeout);
    }

    public boolean isReturnOnTimeout() {
        return "return".equals(onTimeout);
    }
}
