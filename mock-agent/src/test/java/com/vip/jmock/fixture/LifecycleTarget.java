package com.vip.jmock.fixture;

/** Target class for process-level lifecycle tests; must live outside agent ignore prefixes. */
public final class LifecycleTarget {
    public String echo() {
        return "original";
    }
}
