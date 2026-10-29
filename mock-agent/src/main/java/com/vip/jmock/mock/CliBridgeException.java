package com.vip.jmock.mock;

/**
 * Thrown by {@link CliBridgeClient#execute} when the CLI Bridge service reports a
 * non-zero exit code. Carries the process exit code for caller-side decision making.
 */
public final class CliBridgeException extends Exception {
    private final int exitCode;

    public CliBridgeException(String message, int exitCode) {
        super(message);
        this.exitCode = exitCode;
    }

    public int getExitCode() {
        return exitCode;
    }
}
