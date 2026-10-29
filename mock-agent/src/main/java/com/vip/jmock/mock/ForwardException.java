package com.vip.jmock.mock;

/**
 * Thrown by {@link ForwardClient#invoke} when the provider-side method throws a business
 * exception. The exception class and message are carried so that {@link MockRuntime#decideForward}
 * can either re-create the exception on the caller side or fall back to the original RPC.
 */
public final class ForwardException extends Exception {
    private final String exceptionClass;

    ForwardException(String exceptionClass, String message) {
        super(exceptionClass + ": " + message);
        this.exceptionClass = exceptionClass;
    }

    public String getExceptionClass() {
        return exceptionClass;
    }
}
