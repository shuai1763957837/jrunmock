package com.vip.jrunmock;

import io.jrunmock.spi.JrunmockPlugin;
import io.jrunmock.spi.PluginContext;

/**
 * Internal Vipshop middleware plugin: OSP domain matching/forwarding and Saturn job invocation.
 */
public final class VipMiddlewarePlugin implements JrunmockPlugin {
    public static final String NAME = "jrunmock-plugin-vip";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void initialize(PluginContext context) {
        context.registerForwardHandler(new OspForwardHandler());
        context.registerForwardHandler(new SaturnForwardHandler());
        context.registerTypeMatcher(new OspTypeMatcher());
        context.registerHttpEndpoint(VipHttpEndpoints.invokeSaturnJob());
        context.registerHttpEndpoint(VipHttpEndpoints.registerProvider());
        context.registerHttpEndpoint(VipHttpEndpoints.providers());
    }
}
