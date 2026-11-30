package com.vip.jmock.mock;

/**
 * Thrown when an MVEL mock script exceeds {@code script.timeoutMs}.
 * The original method is skipped (no fallback), so callers never hit real I/O by accident.
 */
public final class MockScriptTimeoutException extends RuntimeException {
    public MockScriptTimeoutException(String message) {
        super(message);
    }

    public MockScriptTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
