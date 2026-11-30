package io.jrunmock.spi;

import java.util.Map;

/**
 * Extra control-plane HTTP route registered on the agent loopback server.
 */
public interface HttpEndpointExtension {
    String path();

    /** HTTP method, typically {@code GET} or {@code POST}. */
    String method();

    /**
     * Handle the request. For GET or an empty body, {@code body} may be empty.
     * Return a JSON-serializable object, or a {@link io.jrunmock.ControlResponses.ResponseEnvelope}
     * to set a non-200 status.
     */
    Object handle(Map<String, Object> body) throws Exception;
}
