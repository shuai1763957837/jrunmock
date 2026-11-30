package io.jrunmock;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public final class MockRule {
    static final int UNLIMITED_MAX_HITS = 0;

    private final String id;
    private final String className;
    private final String method;
    private final List<String> parameterTypes;
    private final String when;
    private final JsonNode returns;
    private final ThrowSpec throwsSpec;
    private final MockScriptSpec script;
    private final String domain;
    private final ForwardSpec forward;
    private final CliSpec cli;
    private final String returnType;
    private final boolean enabled;
    private final int priority;
    private final int maxHits;
    private final List<String> whenAll;
    private final List<String> whenAny;
    private final AtomicInteger hits = new AtomicInteger();

    public MockRule(
            String id,
            String className,
            String method,
            List<String> parameterTypes,
            String when,
            JsonNode returns,
            ThrowSpec throwsSpec,
            boolean enabled,
            int priority) {
        this(id, className, method, parameterTypes, when, returns, throwsSpec, null, null, null, null, null, enabled, priority, UNLIMITED_MAX_HITS);
    }

    public MockRule(
            String id,
            String className,
            String method,
            List<String> parameterTypes,
            String when,
            JsonNode returns,
            ThrowSpec throwsSpec,
            boolean enabled,
            int priority,
            int maxHits) {
        this(id, className, method, parameterTypes, when, returns, throwsSpec, null, null, null, null, null, enabled, priority, maxHits);
    }

    public MockRule(
            String id,
            String className,
            String method,
            List<String> parameterTypes,
            String when,
            JsonNode returns,
            ThrowSpec throwsSpec,
            MockScriptSpec script,
            boolean enabled,
            int priority) {
        this(id, className, method, parameterTypes, when, returns, throwsSpec, script, null, null, null, null, enabled, priority, UNLIMITED_MAX_HITS);
    }

    public MockRule(
            String id,
            String className,
            String method,
            List<String> parameterTypes,
            String when,
            JsonNode returns,
            ThrowSpec throwsSpec,
            MockScriptSpec script,
            boolean enabled,
            int priority,
            int maxHits) {
        this(id, className, method, parameterTypes, when, returns, throwsSpec, script, null, null, null, null, enabled, priority, maxHits);
    }

    public MockRule(
            String id,
            String className,
            String method,
            List<String> parameterTypes,
            String when,
            JsonNode returns,
            ThrowSpec throwsSpec,
            MockScriptSpec script,
            String domain,
            ForwardSpec forward,
            boolean enabled,
            int priority,
            int maxHits) {
        this(id, className, method, parameterTypes, when, returns, throwsSpec, script, domain, forward, null, null, enabled, priority, maxHits);
    }

    public MockRule(
            String id,
            String className,
            String method,
            List<String> parameterTypes,
            String when,
            JsonNode returns,
            ThrowSpec throwsSpec,
            MockScriptSpec script,
            String domain,
            ForwardSpec forward,
            CliSpec cli,
            String returnType,
            boolean enabled,
            int priority,
            int maxHits) {
        this(id, className, method, parameterTypes, when, returns, throwsSpec, script, domain, forward, cli, returnType, enabled, priority, maxHits, Collections.<String>emptyList(), Collections.<String>emptyList());
    }

    public MockRule(
            String id,
            String className,
            String method,
            List<String> parameterTypes,
            String when,
            JsonNode returns,
            ThrowSpec throwsSpec,
            MockScriptSpec script,
            String domain,
            ForwardSpec forward,
            CliSpec cli,
            String returnType,
            boolean enabled,
            int priority,
            int maxHits,
            List<String> whenAll,
            List<String> whenAny) {
        this.id = id;
        this.className = className;
        this.method = method;
        this.parameterTypes = Collections.unmodifiableList(new ArrayList<String>(parameterTypes));
        this.when = when;
        this.returns = returns;
        this.throwsSpec = throwsSpec;
        this.script = script;
        this.domain = domain;
        this.forward = forward;
        this.cli = cli;
        this.returnType = returnType;
        this.enabled = enabled;
        this.priority = priority;
        this.maxHits = maxHits;
        this.whenAll = Collections.unmodifiableList(new ArrayList<String>(whenAll == null ? Collections.<String>emptyList() : whenAll));
        this.whenAny = Collections.unmodifiableList(new ArrayList<String>(whenAny == null ? Collections.<String>emptyList() : whenAny));
    }

    public String getId() {
        return id;
    }

    public String getClassName() {
        return className;
    }

    public String getMethod() {
        return method;
    }

    public List<String> getParameterTypes() {
        return parameterTypes;
    }

    public String getWhen() {
        return when;
    }

    public List<String> getWhenAll() {
        return whenAll;
    }

    public List<String> getWhenAny() {
        return whenAny;
    }

    public JsonNode getReturns() {
        return returns;
    }

    public ThrowSpec getThrowsSpec() {
        return throwsSpec;
    }

    public MockScriptSpec getScript() {
        return script;
    }

    public String getDomain() {
        return domain;
    }

    public ForwardSpec getForward() {
        return forward;
    }

    public CliSpec getCli() {
        return cli;
    }

    public String getReturnType() {
        return returnType;
    }

    public boolean isForward() {
        return forward != null;
    }

    public boolean isCli() {
        return cli != null;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int getPriority() {
        return priority;
    }

    public int getMaxHits() {
        return maxHits;
    }

    int acquireHit() {
        while (true) {
            int current = hits.get();
            if (maxHits > UNLIMITED_MAX_HITS && current >= maxHits) {
                return 0;
            }
            int next = current == Integer.MAX_VALUE ? current : current + 1;
            if (hits.compareAndSet(current, next)) {
                return next;
            }
        }
    }

    void releaseHit() {
        while (true) {
            int current = hits.get();
            if (current <= 0) {
                return;
            }
            if (hits.compareAndSet(current, current - 1)) {
                return;
            }
        }
    }

    int hitCount() {
        return hits.get();
    }

    MockRule withEnabled(boolean enabled) {
        MockRule next = new MockRule(id, className, method, parameterTypes, when, returns, throwsSpec, script, domain, forward, cli, returnType, enabled, priority, maxHits, whenAll, whenAny);
        next.hits.set(hits.get());
        return next;
    }
}
