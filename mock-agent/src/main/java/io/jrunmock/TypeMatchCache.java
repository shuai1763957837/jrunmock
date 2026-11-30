package io.jrunmock;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Caches type-match attributes for each instrumented class so that
 * {@link MockRuntime#decide} and {@link RuleRegistry} can match domain-style forward
 * rules without repeating reflection on the hot path.
 *
 * <p>Entries are populated by {@link io.jrunmock.spi.TypeMatcherExtension} implementations.
 * The cache is cleared on reload, reset, disable, enable and shutdown so stale hits
 * cannot survive a rule change.
 */
public final class TypeMatchCache {
    public static final class Entry {
        private final String ruleId;
        private final Map<String, String> attributes;

        Entry(String ruleId, Map<String, String> attributes) {
            this.ruleId = ruleId;
            this.attributes = attributes == null
                    ? Collections.<String, String>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, String>(attributes));
        }

        public String getRuleId() {
            return ruleId;
        }

        public Map<String, String> getAttributes() {
            return attributes;
        }

        public String getAttribute(String key) {
            return attributes.get(key);
        }

        public String getInterfaceName() {
            String value = attributes.get("interface");
            return value != null ? value : attributes.get("ospInterface");
        }

        public String getDomain() {
            return attributes.get("domain");
        }

        /** @deprecated use {@link #getInterfaceName()} */
        public String getOspInterface() {
            return getInterfaceName();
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

    public void put(String className, String ruleId, Map<String, String> attributes) {
        Map<String, Entry> byRule = cache.get(className);
        if (byRule == null) {
            byRule = new ConcurrentHashMap<String, Entry>();
            Map<String, Entry> existing = cache.putIfAbsent(className, byRule);
            if (existing != null) {
                byRule = existing;
            }
        }
        byRule.put(ruleId, new Entry(ruleId, attributes));
    }

    /**
     * Convenience for the common {@code interface} + {@code domain} attribute pair.
     */
    public void put(String className, String ruleId, String interfaceName, String domain) {
        Map<String, String> attributes = new LinkedHashMap<String, String>();
        if (interfaceName != null) {
            attributes.put("interface", interfaceName);
        }
        if (domain != null) {
            attributes.put("domain", domain);
        }
        put(className, ruleId, attributes);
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
