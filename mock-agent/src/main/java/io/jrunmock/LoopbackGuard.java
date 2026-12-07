package io.jrunmock;

import java.net.URI;
import java.util.Locale;

/**
 * Loopback checks for the agent control plane. The server already binds
 * 127.0.0.1; these checks reject a browser page that reaches it through DNS
 * rebinding or a cross-site POST.
 */
final class LoopbackGuard {
    private LoopbackGuard() {
    }

    static boolean hostAllowed(String hostHeader) {
        if (hostHeader == null) {
            return false;
        }
        String trimmed = hostHeader.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return false;
        }
        String host;
        if (trimmed.charAt(0) == '[') {
            int end = trimmed.indexOf(']');
            host = end >= 0 ? trimmed.substring(0, end + 1) : trimmed;
        } else {
            int colon = trimmed.indexOf(':');
            host = colon >= 0 ? trimmed.substring(0, colon) : trimmed;
        }
        return "127.0.0.1".equals(host) || "localhost".equals(host) || "[::1]".equals(host);
    }

    /** A missing Origin is allowed. Java and Node clients do not send one. */
    static boolean originAllowed(String originHeader) {
        if (originHeader == null || originHeader.trim().isEmpty()) {
            return true;
        }
        try {
            URI origin = new URI(originHeader.trim());
            String scheme = origin.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            String hostname = origin.getHost();
            if (hostname == null) {
                return false;
            }
            hostname = hostname.toLowerCase(Locale.ROOT);
            return "127.0.0.1".equals(hostname) || "localhost".equals(hostname) || "::1".equals(hostname);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Mutating calls that name a Content-Type must use JSON. A missing
     * Content-Type is allowed so an empty POST such as /reset still works.
     */
    static boolean contentTypeAllowed(String method, String contentType) {
        if (!isMutating(method) || contentType == null || contentType.trim().isEmpty()) {
            return true;
        }
        String mediaType = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return "application/json".equals(mediaType);
    }

    private static boolean isMutating(String method) {
        return "POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method) || "PATCH".equalsIgnoreCase(method);
    }
}
