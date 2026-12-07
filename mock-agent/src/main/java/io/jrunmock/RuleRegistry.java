package io.jrunmock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

public final class RuleRegistry {
    private final AtomicReference<List<MockRule>> activeRules = new AtomicReference<List<MockRule>>(Collections.<MockRule>emptyList());
    private volatile TypeMatchCache typeMatchCache;

    public List<MockRule> list() {
        return activeRules.get();
    }

    public int replace(List<MockRule> rules) {
        List<MockRule> sorted = new ArrayList<MockRule>(rules);
        Collections.sort(sorted, new Comparator<MockRule>() {
            @Override
            public int compare(MockRule left, MockRule right) {
                int priority = Integer.compare(right.getPriority(), left.getPriority());
                if (priority != 0) {
                    return priority;
                }
                return left.getId().compareTo(right.getId());
            }
        });
        activeRules.set(Collections.unmodifiableList(sorted));
        return sorted.size();
    }

    public boolean setEnabled(String id, boolean enabled) {
        List<MockRule> current = activeRules.get();
        List<MockRule> next = new ArrayList<MockRule>(current.size());
        boolean found = false;
        for (MockRule rule : current) {
            if (rule.getId().equals(id)) {
                found = true;
                next.add(rule.withEnabled(enabled));
            } else {
                next.add(rule);
            }
        }
        if (found) {
            replace(next);
        }
        return found;
    }

    public boolean remove(String id) {
        List<MockRule> current = activeRules.get();
        List<MockRule> next = new ArrayList<MockRule>(current.size());
        boolean found = false;
        for (MockRule rule : current) {
            if (rule.getId().equals(id)) {
                found = true;
            } else {
                next.add(rule);
            }
        }
        if (found) {
            replace(next);
        }
        return found;
    }

    public void reset() {
        activeRules.set(Collections.<MockRule>emptyList());
    }

    List<MockRule> candidates(String className, String method, String[] parameterTypes) {
        List<MockRule> matches = new ArrayList<MockRule>();
        for (MockRule rule : activeRules.get()) {
            if (!rule.isEnabled()) {
                continue;
            }
            if (rule.isForward()) {
                if (matchesForward(rule, className, method, parameterTypes)) {
                    matches.add(rule);
                }
            } else {
                if (!rule.getClassName().equals(className) || !rule.getMethod().equals(method)) {
                    continue;
                }
                if (sameParameters(rule.getParameterTypes(), parameterTypes)) {
                    matches.add(rule);
                }
            }
        }
        return matches;
    }

    private boolean matchesForward(MockRule rule, String className, String method, String[] parameterTypes) {
        if (isInfrastructureMethod(method) || isCglibInternalMethod(method)) {
            return false;
        }
        // Class-bound forward rules use the same signature match as mock rules.
        // An omitted parameterTypes list matches only the no-arg method.
        if (rule.getClassName() != null) {
            if (!rule.getClassName().equals(className)) {
                return false;
            }
            if (rule.getMethod() == null || !rule.getMethod().equals(method)) {
                return false;
            }
            return sameParameters(rule.getParameterTypes(), parameterTypes);
        }
        TypeMatchCache cache = this.typeMatchCache;
        TypeMatchCache.Entry entry = cache != null ? cache.find(className, rule.getId()) : null;
        return entry != null;
    }

    private static boolean isInfrastructureMethod(String method) {
        return "toString".equals(method) || "hashCode".equals(method)
            || "equals".equals(method) || "getClass".equals(method)
            || "notify".equals(method) || "notifyAll".equals(method)
            || "wait".equals(method);
    }

    private static boolean isCglibInternalMethod(String method) {
        return method.startsWith("CGLIB$");
    }

    void setTypeMatchCache(TypeMatchCache cache) {
        this.typeMatchCache = cache;
    }

    public Map<String, Object> snapshot() {
        return snapshot(null);
    }

    public Map<String, Object> snapshot(MockMetrics metrics) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        List<MockRule> rules = activeRules.get();
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
        for (MockRule rule : rules) {
            rows.add(ruleSnapshot(rule, metrics));
        }
        out.put("count", rules.size());
        out.put("rules", rows);
        return out;
    }

    public Set<String> ruleIds() {
        Set<String> ids = new HashSet<String>();
        for (MockRule rule : activeRules.get()) {
            ids.add(rule.getId());
        }
        return ids;
    }

    private static Map<String, Object> ruleSnapshot(MockRule rule, MockMetrics metrics) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("id", rule.getId());
        out.put("kind", rule.isForward() ? "forward" : "mock");
        out.put("className", rule.getClassName());
        out.put("method", rule.getMethod());
        out.put("parameterTypes", rule.getParameterTypes());
        out.put("when", rule.getWhen());
        if (rule.getWhenAll() != null && !rule.getWhenAll().isEmpty()) {
            out.put("whenAll", rule.getWhenAll());
        }
        if (rule.getWhenAny() != null && !rule.getWhenAny().isEmpty()) {
            out.put("whenAny", rule.getWhenAny());
        }
        out.put("returns", rule.getReturns());
        out.put("throws", throwSnapshot(rule.getThrowsSpec()));
        out.put("script", scriptSnapshot(rule.getScript()));
        out.put("domain", rule.getDomain());
        out.put("forward", forwardSnapshot(rule.getForward()));
        out.put("cli", cliSnapshot(rule.getCli()));
        out.put("enabled", rule.isEnabled());
        out.put("priority", rule.getPriority());
        out.put("maxHits", rule.getMaxHits());
        if (metrics != null) {
            out.putAll(metrics.snapshotForRule(rule.getId()));
        }
        return out;
    }

    private static Map<String, Object> scriptSnapshot(MockScriptSpec script) {
        if (script == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("mvel", script.getMvel());
        out.put("timeoutMs", script.getTimeoutMs());
        out.put("onTimeout", script.getOnTimeout());
        if (script.getOnTimeoutReturns() != null) {
            out.put("onTimeoutReturns", script.getOnTimeoutReturns());
        }
        return out;
    }

    private static Map<String, Object> throwSnapshot(ThrowSpec spec) {
        if (spec == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("className", spec.getClassName());
        out.put("message", spec.getMessage());
        return out;
    }

    private static Map<String, Object> forwardSnapshot(ForwardSpec spec) {
        if (spec == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("host", spec.getHost());
        out.put("port", spec.getPort());
        out.put("timeoutMs", spec.getTimeoutMs());
        out.put("onError", spec.getOnError());
        out.put("channel", spec.getChannel());
        return out;
    }

    private static Map<String, Object> cliSnapshot(CliSpec spec) {
        if (spec == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("command", spec.getCommand());
        out.put("bridgePort", spec.getBridgePort());
        out.put("timeoutMs", spec.getTimeoutMs());
        out.put("onError", spec.getOnError());
        return out;
    }

    private static boolean sameParameters(List<String> ruleTypes, String[] actualTypes) {
        if (ruleTypes.size() != actualTypes.length) {
            return false;
        }
        for (int i = 0; i < actualTypes.length; i++) {
            if (!ruleTypes.get(i).equals(actualTypes[i])) {
                return false;
            }
        }
        return true;
    }
}

