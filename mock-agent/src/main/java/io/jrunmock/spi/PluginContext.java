package io.jrunmock.spi;

/**
 * Registration surface given to a plugin during {@link JrunmockPlugin#initialize}.
 */
public interface PluginContext {
    void registerForwardHandler(ForwardHandler handler);

    void registerTypeMatcher(TypeMatcherExtension matcher);

    void registerHttpEndpoint(HttpEndpointExtension endpoint);
}
