package com.vip.jmock.mock;

public final class MockDecision {
    private final MockRule rule;
    private final Object returnValue;
    private final Throwable throwable;

    MockDecision(MockRule rule, Object returnValue, Throwable throwable) {
        this.rule = rule;
        this.returnValue = returnValue;
        this.throwable = throwable;
    }

    public MockRule getRule() {
        return rule;
    }

    public Object getReturnValue() {
        return returnValue;
    }

    public Throwable getThrowable() {
        return throwable;
    }
}
