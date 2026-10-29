package com.vip.jmock.mock;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Caches the resolved OSP interface and domain for each instrumented class so that
 * {@link MockRuntime#decide} can match forward rules without repeating reflection on the hot path.
 *
 * <p>Entries are populated lazily on first {@link #resolve} call (when an intercepted method
 * enters decide) and never evicted — the set of instrumented classes is small and fixed
 * between reloads.
 */
public final class TypeMatchCache {
    public static final class Entry {
        private final String ruleId;
        private final String ospInterface;
        private final String domain;

        Entry(String ruleId, String ospInterface, String domain) {
            this.ruleId = ruleId;
            this.ospInterface = ospInterface;
            this.domain = domain;
        }

        public String getRuleId() {
            return ruleId;
        }

        public String getOspInterface() {
            return ospInterface;
        }

        public String getDomain() {
            return domain;
        }
    }

    private final ConcurrentHashMap<String, Map<String, Entry>> cache = new ConcurrentHashMap<String, Map<String, Entry>>();

    public Entry find(String className, String ruleId) {
        Map<String, Entry> byRule = cache.get(className);
        if (byRule == null) {
            return null;
        }
        return byRule.get(ruleId);
    }

    public Map<String, Entry> entriesFor(String className) {
        Map<String, Entry> byRule = cache.get(className);
        return byRule == null ? Collections.<String, Entry>emptyMap() : byRule;
    }

    public void put(String className, String ruleId, String ospInterface, String domain) {
        Map<String, Entry> byRule = cache.get(className);
        if (byRule == null) {
            byRule = new ConcurrentHashMap<String, Entry>();
            Map<String, Entry> existing = cache.putIfAbsent(className, byRule);
            if (existing != null) {
                byRule = existing;
            }
        }
        byRule.put(ruleId, new Entry(ruleId, ospInterface, domain));
    }

    public void removeRule(String ruleId) {
        for (Map<String, Entry> byRule : cache.values()) {
            byRule.remove(ruleId);
        }
    }

    public void clear() {
        cache.clear();
    }

    public Set<String> cachedClassNames() {
        return cache.keySet();
    }
}
