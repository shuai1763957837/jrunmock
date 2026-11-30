package io.jrunmock.spi;

import com.fasterxml.jackson.databind.JsonNode;
import io.jrunmock.ForwardSpec;
import io.jrunmock.MockDecision;
import io.jrunmock.MockRuntime;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Loads {@link JrunmockPlugin} implementations and dispatches forward / type-match / HTTP extensions.
 *
 * <p>Supported discovery locations (later paths do not replace earlier ones; all jars are merged):
 * <ul>
 *   <li>Agent args {@code plugins} (pipe-separated jar paths) and {@code pluginDir}</li>
 *   <li>Environment variables {@code JRUNMOCK_PLUGIN_DIR} then {@code JM_PLUGIN_DIR}</li>
 *   <li>{@code plugins/} next to the agent jar, and {@code jrunmock-plugin-*.jar} beside the agent jar</li>
 *   <li>{@link ServiceLoader} on the agent classloader (shaded "all-in-one" distributions)</li>
 * </ul>
 */
public final class PluginHost {
    public static final String MODE_INVOKE = "invoke";
    public static final String MODE_PEER = "peer";

    private static final List<JrunmockPlugin> PLUGINS = new CopyOnWriteArrayList<JrunmockPlugin>();
    private static final List<ForwardHandler> FORWARD_HANDLERS = new CopyOnWriteArrayList<ForwardHandler>();
    private static final List<TypeMatcherExtension> TYPE_MATCHERS = new CopyOnWriteArrayList<TypeMatcherExtension>();
    private static final List<HttpEndpointExtension> HTTP_ENDPOINTS = new CopyOnWriteArrayList<HttpEndpointExtension>();
    private static volatile ClassLoader pluginClassLoader = PluginHost.class.getClassLoader();
    private static volatile boolean loaded;

    private PluginHost() {
    }

    public static synchronized void reset() {
        PLUGINS.clear();
        FORWARD_HANDLERS.clear();
        TYPE_MATCHERS.clear();
        HTTP_ENDPOINTS.clear();
        pluginClassLoader = PluginHost.class.getClassLoader();
        loaded = false;
    }

    /**
     * Load plugins from agent args, environment, the agent jar directory, and the classpath.
     * Safe to call more than once; subsequent calls no-op unless {@link #reset()} was used.
     */
    public static synchronized void load(String pluginsArg, String pluginDirArg, Path agentJarDir) {
        if (loaded) {
            return;
        }
        Set<Path> jars = new LinkedHashSet<Path>();
        addPipeSeparated(jars, pluginsArg);
        addDirectory(jars, pluginDirArg);
        addDirectory(jars, firstEnv("JRUNMOCK_PLUGIN_DIR", "JM_PLUGIN_DIR"));
        if (agentJarDir != null) {
            addDirectory(jars, agentJarDir.resolve("plugins").toString());
            addSiblingPlugins(jars, agentJarDir);
        }
        ClassLoader loader = PluginHost.class.getClassLoader();
        if (!jars.isEmpty()) {
            try {
                URL[] urls = new URL[jars.size()];
                int i = 0;
                for (Path jar : jars) {
                    urls[i++] = jar.toUri().toURL();
                    debug("plugin jar: " + jar);
                }
                loader = new URLClassLoader(urls, PluginHost.class.getClassLoader());
            } catch (Exception e) {
                debug("failed to open plugin jars: " + e.getMessage());
            }
        }
        pluginClassLoader = loader;
        instantiate(ServiceLoader.load(JrunmockPlugin.class, loader));
        if (loader != PluginHost.class.getClassLoader()) {
            instantiate(ServiceLoader.load(JrunmockPlugin.class, PluginHost.class.getClassLoader()));
        }
        loaded = true;
        debug("loaded plugins: " + names());
    }

    /** Test helper: load a plugin already on the current classpath, replacing any previous set. */
    public static synchronized void loadForTest(JrunmockPlugin... plugins) {
        reset();
        pluginClassLoader = PluginHost.class.getClassLoader();
        if (plugins != null) {
            for (JrunmockPlugin plugin : plugins) {
                initialize(plugin);
            }
        }
        loaded = true;
    }

    /** Test helper: ServiceLoader scan of the current classloader only. */
    public static synchronized void loadFromClasspath() {
        reset();
        instantiate(ServiceLoader.load(JrunmockPlugin.class, PluginHost.class.getClassLoader()));
        loaded = true;
    }

    public static boolean isLoaded() {
        return loaded;
    }

    public static List<String> names() {
        List<String> names = new ArrayList<String>();
        for (JrunmockPlugin plugin : PLUGINS) {
            names.add(plugin.name());
        }
        return Collections.unmodifiableList(names);
    }

    public static List<TypeMatcherExtension> typeMatchers() {
        return Collections.unmodifiableList(TYPE_MATCHERS);
    }

    public static List<HttpEndpointExtension> httpEndpoints() {
        return Collections.unmodifiableList(HTTP_ENDPOINTS);
    }

    public static boolean isCoreForwardMode(String mode) {
        if (mode == null || mode.trim().isEmpty()) {
            return true;
        }
        return MODE_INVOKE.equals(mode) || MODE_PEER.equals(mode);
    }

    public static boolean isForwardModeSupported(ForwardSpec spec) {
        if (spec == null) {
            return false;
        }
        if (isCoreForwardMode(spec.getMode())) {
            return true;
        }
        return findHandler(spec) != null;
    }

    public static String unsupportedModeMessage(String mode) {
        return "forward mode '" + mode + "' is not supported by the loaded plugins; "
                + "install a jrunmock plugin that registers this mode)";
    }

    public static String missingDomainMatcherMessage() {
        return "forward rules with a domain require a type-matcher plugin; "
                + "install a jrunmock plugin that can match this rule";
    }

    public static boolean hasTypeMatcher(io.jrunmock.MockRule rule) {
        for (TypeMatcherExtension matcher : TYPE_MATCHERS) {
            if (matcher.applies(rule)) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasDomainMatcher() {
        for (TypeMatcherExtension matcher : TYPE_MATCHERS) {
            if (matcher.handlesDomain()) {
                return true;
            }
        }
        return false;
    }

    public static void validateForward(ForwardSpec spec, JsonNode forwardNode, List<String> errors) {
        if (spec == null) {
            return;
        }
        if (isCoreForwardMode(spec.getMode())) {
            return;
        }
        ForwardHandler handler = findHandler(spec);
        if (handler == null) {
            errors.add(unsupportedModeMessage(spec.getMode()));
            return;
        }
        handler.validate(spec, forwardNode, errors);
    }

    public static ForwardHandler findHandler(ForwardSpec spec) {
        if (spec == null) {
            return null;
        }
        for (ForwardHandler handler : FORWARD_HANDLERS) {
            if (handler.supports(spec)) {
                return handler;
            }
        }
        return null;
    }

    public static MockDecision decide(ForwardRequest request) {
        ForwardHandler handler = findHandler(request.getSpec());
        if (handler == null) {
            throw new IllegalStateException(unsupportedModeMessage(request.getSpec().getMode()));
        }
        return handler.decide(request);
    }

    public static ClassLoader pluginClassLoader() {
        return pluginClassLoader;
    }

    private static void instantiate(ServiceLoader<JrunmockPlugin> loader) {
        Set<String> seen = new LinkedHashSet<String>();
        for (JrunmockPlugin existing : PLUGINS) {
            seen.add(existing.getClass().getName());
        }
        for (JrunmockPlugin plugin : loader) {
            if (!seen.add(plugin.getClass().getName())) {
                continue;
            }
            initialize(plugin);
        }
    }

    private static void initialize(JrunmockPlugin plugin) {
        plugin.initialize(new PluginContext() {
            @Override
            public void registerForwardHandler(ForwardHandler handler) {
                if (handler != null) {
                    FORWARD_HANDLERS.add(handler);
                }
            }

            @Override
            public void registerTypeMatcher(TypeMatcherExtension matcher) {
                if (matcher != null) {
                    TYPE_MATCHERS.add(matcher);
                }
            }

            @Override
            public void registerHttpEndpoint(HttpEndpointExtension endpoint) {
                if (endpoint != null) {
                    HTTP_ENDPOINTS.add(endpoint);
                }
            }
        });
        PLUGINS.add(plugin);
    }

    private static void addPipeSeparated(Set<Path> jars, String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return;
        }
        String[] parts = raw.split("[|]");
        for (String part : parts) {
            addPath(jars, part.trim());
        }
    }

    private static void addDirectory(Set<Path> jars, String dir) {
        if (dir == null || dir.trim().isEmpty()) {
            return;
        }
        Path path = Paths.get(dir.trim());
        if (!Files.isDirectory(path)) {
            addPath(jars, dir.trim());
            return;
        }
        try {
            DirectoryStream<Path> stream = Files.newDirectoryStream(path, "*.jar");
            try {
                for (Path jar : stream) {
                    jars.add(jar.toAbsolutePath().normalize());
                }
            } finally {
                stream.close();
            }
        } catch (Exception e) {
            debug("failed to scan plugin dir " + path + ": " + e.getMessage());
        }
    }

    private static void addSiblingPlugins(Set<Path> jars, Path agentJarDir) {
        try {
            DirectoryStream<Path> stream = Files.newDirectoryStream(agentJarDir, "jrunmock-plugin-*.jar");
            try {
                for (Path jar : stream) {
                    jars.add(jar.toAbsolutePath().normalize());
                }
            } finally {
                stream.close();
            }
        } catch (Exception e) {
            debug("failed to scan sibling plugin jars: " + e.getMessage());
        }
    }

    private static void addPath(Set<Path> jars, String raw) {
        if (raw == null || raw.isEmpty()) {
            return;
        }
        Path path = Paths.get(raw);
        if (Files.isRegularFile(path)) {
            jars.add(path.toAbsolutePath().normalize());
        }
    }

    private static String firstEnv(String first, String second) {
        String value = System.getenv(first);
        if (value != null && !value.trim().isEmpty()) {
            return value.trim();
        }
        value = System.getenv(second);
        return value != null && !value.trim().isEmpty() ? value.trim() : null;
    }

    private static void debug(String message) {
        MockRuntime.debug(message);
        // Always print plugin load failures/locations at the same visibility as other agent phases
        // when MockRuntime.debug is a no-op because debug is off — use stderr only for errors.
        if (message != null && message.startsWith("failed")) {
            System.err.println("[jrunmock-agent] " + message);
        }
    }
}
