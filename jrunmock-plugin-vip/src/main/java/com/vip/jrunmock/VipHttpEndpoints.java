package com.vip.jrunmock;

import io.jrunmock.ControlResponses;
import io.jrunmock.spi.HttpEndpointExtension;

import java.net.HttpURLConnection;
import java.util.Collections;
import java.util.Map;

/**
 * Control-plane routes that belong to the vip OSP/Saturn plugin.
 */
public final class VipHttpEndpoints {
    private VipHttpEndpoints() {
    }

    public static HttpEndpointExtension invokeSaturnJob() {
        return new HttpEndpointExtension() {
            @Override
            public String path() {
                return "/invoke-saturn-job";
            }

            @Override
            public String method() {
                return "POST";
            }

            @Override
            public Object handle(Map<String, Object> body) throws Exception {
                return SaturnJobInvoker.handle(body == null ? Collections.<String, Object>emptyMap() : body);
            }
        };
    }

    public static HttpEndpointExtension registerProvider() {
        return new HttpEndpointExtension() {
            @Override
            public String path() {
                return "/register-provider";
            }

            @Override
            public String method() {
                return "POST";
            }

            @Override
            public Object handle(Map<String, Object> body) {
                Map<String, Object> req = body == null ? Collections.<String, Object>emptyMap() : body;
                String domain = (String) req.get("domain");
                String host = (String) req.get("host");
                Object portObj = req.get("port");
                int port = portObj instanceof Number ? ((Number) portObj).intValue() : 0;
                if (domain == null || domain.trim().isEmpty()) {
                    return ControlResponses.error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "domain is required");
                }
                if (host == null || host.trim().isEmpty()) {
                    return ControlResponses.error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "host is required");
                }
                if (port <= 0) {
                    return ControlResponses.error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "port must be positive");
                }
                ProviderRegistry.getInstance().register(domain, host, port);
                return ControlResponses.ok("registered", domain);
            }
        };
    }

    public static HttpEndpointExtension providers() {
        return new HttpEndpointExtension() {
            @Override
            public String path() {
                return "/providers";
            }

            @Override
            public String method() {
                return "GET";
            }

            @Override
            public Object handle(Map<String, Object> body) {
                return ControlResponses.ok("providers", ProviderRegistry.getInstance().snapshot());
            }
        };
    }
}
