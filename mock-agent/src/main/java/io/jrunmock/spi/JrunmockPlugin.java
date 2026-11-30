package io.jrunmock.spi;

/**
 * Entry point for a jrunmock agent plugin, discovered via {@link java.util.ServiceLoader}.
 *
 * <p>Implementations must be listed in {@code META-INF/services/io.jrunmock.spi.JrunmockPlugin}
 * inside the plugin jar. The agent loads plugins from {@code JRUNMOCK_PLUGIN_DIR} / {@code JM_PLUGIN_DIR},
 * a {@code plugins/} directory next to the agent jar, {@code jrunmock-plugin-*.jar} sitting beside
 * the agent, the {@code plugins} / {@code pluginDir} agent arguments, and the agent classloader
 * itself (for a shaded distribution).
 */
public interface JrunmockPlugin {
    String name();

    void initialize(PluginContext context);
}
