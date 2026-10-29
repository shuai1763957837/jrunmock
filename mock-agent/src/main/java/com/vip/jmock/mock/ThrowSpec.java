package com.vip.jmock.mock;

public final class ThrowSpec {
    private final String className;
    private final String message;

    ThrowSpec(String className, String message) {
        this.className = className;
        this.message = message;
    }

    public String getClassName() {
        return className;
    }

    public String getMessage() {
        return message;
    }
}
