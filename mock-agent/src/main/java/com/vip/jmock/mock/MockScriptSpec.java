package com.vip.jmock.mock;

public final class MockScriptSpec {
    static final int DEFAULT_TIMEOUT_MS = 5000;

    private final String mvel;
    private final int timeoutMs;

    public MockScriptSpec(String mvel) {
        this(mvel, DEFAULT_TIMEOUT_MS);
    }

    public MockScriptSpec(String mvel, int timeoutMs) {
        if (mvel == null || mvel.trim().isEmpty()) {
            throw new IllegalArgumentException("script.mvel is required");
        }
        this.mvel = mvel;
        this.timeoutMs = timeoutMs > 0 ? timeoutMs : DEFAULT_TIMEOUT_MS;
    }

    public String getMvel() {
        return mvel;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }
}
