package com.vip.jmock.mock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Structured result of {@link JmMockAgent#retransformActiveRules()}.
 * Exposed via the {@code /reload} HTTP endpoint so callers can distinguish
 * "rules loaded" from "bytecode actually injected into JVM classes".
 */
public final class RetransformResult {
    private final int retransformed;
    private final int skipped;
    private final int failed;
    private final int proxyRetransformed;
    private final List<String> failedClasses;

    public RetransformResult(int retransformed, int skipped, int failed,
                             int proxyRetransformed, List<String> failedClasses) {
        this.retransformed = retransformed;
        this.skipped = skipped;
        this.failed = failed;
        this.proxyRetransformed = proxyRetransformed;
        this.failedClasses = Collections.unmodifiableList(
                failedClasses != null ? failedClasses : new ArrayList<String>());
    }

    public int getRetransformed() { return retransformed; }
    public int getSkipped() { return skipped; }
    public int getFailed() { return failed; }
    public int getProxyRetransformed() { return proxyRetransformed; }
    public List<String> getFailedClasses() { return failedClasses; }
}
