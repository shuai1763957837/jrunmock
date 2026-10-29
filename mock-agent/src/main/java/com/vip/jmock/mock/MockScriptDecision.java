package com.vip.jmock.mock;

public final class MockScriptDecision {
    private static final String ACTION_TIMEOUT = "timeout";

    private final String action;
    private final Object value;
    private final ThrowSpec throwSpec;

    private MockScriptDecision(String action, Object value, ThrowSpec throwSpec) {
        this.action = action;
        this.value = value;
        this.throwSpec = throwSpec;
    }

    public static MockScriptDecision continueOriginal() {
        return new MockScriptDecision("continue", null, null);
    }

    public static MockScriptDecision returnValue(Object value) {
        return new MockScriptDecision("return", value, null);
    }

    public static MockScriptDecision throwValue(String className, String message) {
        return new MockScriptDecision("throw", null, new ThrowSpec(className, message));
    }

    public static MockScriptDecision timeout() {
        return new MockScriptDecision(ACTION_TIMEOUT, null, null);
    }

    public String getAction() {
        return action;
    }

    public Object getValue() {
        return value;
    }

    public ThrowSpec getThrowSpec() {
        return throwSpec;
    }

    public boolean isContinue() {
        return "continue".equals(action);
    }

    public boolean isReturn() {
        return "return".equals(action);
    }

    public boolean isThrow() {
        return "throw".equals(action);
    }

    public boolean isTimeout() {
        return ACTION_TIMEOUT.equals(action);
    }
}
