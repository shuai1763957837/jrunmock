package com.vip.jrunmock;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry of provider JVM addresses, keyed by domain name. Populated via the
 * {@code /register-provider} endpoint and queried during saturn forward to resolve
 * the target host:port for a discovered domain.
 */
public final class ProviderRegistry {
    private static final ProviderRegistry INSTANCE = new ProviderRegistry();

    public static ProviderRegistry getInstance() {
        return INSTANCE;
    }

    private final ConcurrentHashMap<String, InetSocketAddress> registry = new ConcurrentHashMap<String, InetSocketAddress>();

    public void register(String domain, String host, int port) {
        registry.put(domain, new InetSocketAddress(host, port));
    }

    public InetSocketAddress lookup(String domain) {
        return registry.get(domain);
    }

    public List<Map<String, Object>> snapshot() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map.Entry<String, InetSocketAddress> entry : registry.entrySet()) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("domain", entry.getKey());
            item.put("host", entry.getValue().getHostName());
            item.put("port", entry.getValue().getPort());
            result.add(item);
        }
        return result;
    }

    public void clear() {
        registry.clear();
    }
}
