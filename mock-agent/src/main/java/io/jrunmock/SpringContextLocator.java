package io.jrunmock;

import javax.management.MBeanServer;
import javax.management.MBeanServerFactory;
import javax.management.ObjectName;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Best-effort discovery of an already-created Spring {@code ApplicationContext} after a
 * late attach. Java {@link Instrumentation} has no heap {@code getInstances} API, and this
 * locator never uses JVMTI. Every path is defensive: failures are swallowed so the host
 * process is not disturbed.
 *
 * <p>Discovery order:
 * <ol>
 *   <li>{@code ContextLoader.getCurrentWebApplicationContext()}</li>
 *   <li>JVM shutdown hooks ({@code java.lang.ApplicationShutdownHooks}), including Spring Boot
 *       {@code SpringApplicationShutdownHook} and {@code AbstractApplicationContext} hooks</li>
 *   <li>Platform MBeans (Spring Boot Admin, Tomcat/Servlet context attributes)</li>
 *   <li>Bounded static-field scan of already-loaded application classes</li>
 * </ol>
 *
 * On success the context is stored with {@link SpringContextBridge#setIfAbsent(Object)}.
 */
public final class SpringContextLocator {

    static final long DEFAULT_WAIT_MS = 3000L;
    static final long DEFAULT_POLL_MS = 50L;
    static final String WAIT_MS_PROPERTY = "jrunmock.spring.locate.waitMs";
    static final String WAIT_MS_ENV = "JRUNMOCK_SPRING_LOCATE_WAIT_MS";
    static final String WAIT_MS_ENV_LEGACY = "JM_SPRING_LOCATE_WAIT_MS";

    private static final int MAX_GRAPH_DEPTH = 5;
    private static final int MAX_GRAPH_VISITS = 320;
    private static final int MAX_COLLECTION_ITEMS = 64;
    private static final long STATIC_SCAN_BUDGET_MS = 1500L;
    private static final long FULL_SCAN_COOLDOWN_MS = 1000L;
    private static final String SERVLET_ROOT_ATTR =
            "org.springframework.web.context.WebApplicationContext.ROOT";

    private static final String[] MBEAN_ATTRIBUTE_NAMES = {
            "ApplicationContext",
            "WebApplicationContext",
            "ConfigurableApplicationContext",
            "context",
            "Context",
            "servletContext",
            "ServletContext",
            "managedResource",
            "ManagedResource",
            "rootContext",
            "RootContext"
    };

    private static volatile long lastFullScanAt;

    private SpringContextLocator() {
    }

    /**
     * Run every discovery path once (the expensive static-field scan is rate-limited).
     * Safe to call from attach, {@code /health}, and {@code /invoke}.
     */
    public static boolean locate() {
        try {
            if (SpringContextBridge.isAvailable()) {
                return true;
            }
            return locate(defaultLoadedClasses(), true);
        } catch (Throwable t) {
            debug("spring locate failed: " + t);
            return SpringContextBridge.isAvailable();
        }
    }

    /**
     * Locate immediately, then poll until a context appears or {@link #resolveWaitMs()} elapses.
     * Used by {@code /invoke} so a process that is still starting is not failed with 503 at once.
     */
    public static boolean locateAndWait() {
        return locateAndWait(resolveWaitMs(), DEFAULT_POLL_MS);
    }

    static boolean locateAndWait(long waitMs, long pollMs) {
        try {
            if (locate()) {
                return true;
            }
            long wait = Math.max(0L, waitMs);
            if (wait == 0L) {
                return SpringContextBridge.isAvailable();
            }
            long poll = Math.max(10L, pollMs);
            long deadline = System.currentTimeMillis() + wait;
            while (System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(poll);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (locate()) {
                    return true;
                }
            }
            return locate();
        } catch (Throwable t) {
            debug("spring locateAndWait failed: " + t);
            return SpringContextBridge.isAvailable();
        }
    }

    static long resolveWaitMs() {
        String raw = System.getenv(WAIT_MS_ENV);
        if (raw == null || raw.trim().isEmpty()) {
            raw = System.getenv(WAIT_MS_ENV_LEGACY);
        }
        if (raw == null || raw.trim().isEmpty()) {
            raw = System.getProperty(WAIT_MS_PROPERTY, Long.toString(DEFAULT_WAIT_MS));
        }
        try {
            return Math.max(0L, Long.parseLong(raw.trim()));
        } catch (NumberFormatException e) {
            return DEFAULT_WAIT_MS;
        }
    }

    static boolean locate(Class<?>[] loadedClasses, boolean productionFilter) {
        if (SpringContextBridge.isAvailable()) {
            return true;
        }
        try {
            if (tryContextLoader()) {
                return true;
            }
        } catch (Throwable t) {
            debug("spring locate ContextLoader failed: " + t);
        }
        if (SpringContextBridge.isAvailable()) {
            return true;
        }
        try {
            if (tryShutdownHooks()) {
                return true;
            }
        } catch (Throwable t) {
            debug("spring locate shutdown hooks failed: " + t);
        }
        if (SpringContextBridge.isAvailable()) {
            return true;
        }
        try {
            if (tryMBeans()) {
                return true;
            }
        } catch (Throwable t) {
            debug("spring locate MBeans failed: " + t);
        }
        if (SpringContextBridge.isAvailable()) {
            return true;
        }
        long now = System.currentTimeMillis();
        if (now - lastFullScanAt >= FULL_SCAN_COOLDOWN_MS) {
            lastFullScanAt = now;
            try {
                if (tryStaticFields(loadedClasses, productionFilter)) {
                    return true;
                }
            } catch (Throwable t) {
                debug("spring locate static scan failed: " + t);
            }
        }
        return SpringContextBridge.isAvailable();
    }

    static boolean tryContextLoader() {
        try {
            Class<?> loader = Class.forName("org.springframework.web.context.ContextLoader");
            return tryContextLoaderOn(loader);
        } catch (ClassNotFoundException ignored) {
            return false;
        } catch (Throwable t) {
            debug("ContextLoader lookup failed: " + t);
            return false;
        }
    }

    static boolean tryContextLoaderOn(Class<?> loaderClass) {
        if (loaderClass == null) {
            return false;
        }
        try {
            Method method = loaderClass.getMethod("getCurrentWebApplicationContext");
            Object context = method.invoke(null);
            return acceptAndStore(context);
        } catch (Throwable t) {
            debug("ContextLoader.getCurrentWebApplicationContext failed: " + t);
            return SpringContextBridge.isAvailable();
        }
    }

    static boolean tryShutdownHooks() {
        try {
            Class<?> hooksClass = Class.forName("java.lang.ApplicationShutdownHooks");
            Object hooks = readStaticField(hooksClass, "hooks");
            if (hooks instanceof Map<?, ?>) {
                return walkShutdownHookMap((Map<?, ?>) hooks);
            }
        } catch (Throwable t) {
            debug("ApplicationShutdownHooks access failed: " + t);
        }
        return SpringContextBridge.isAvailable();
    }

    static boolean walkShutdownHookMap(Map<?, ?> hooks) {
        if (hooks == null) {
            return false;
        }
        try {
            for (Map.Entry<?, ?> entry : hooks.entrySet()) {
                if (inspectShutdownHookNode(entry.getKey()) || inspectShutdownHookNode(entry.getValue())) {
                    return true;
                }
            }
        } catch (Throwable t) {
            debug("shutdown hook map walk failed: " + t);
        }
        return SpringContextBridge.isAvailable();
    }

    static boolean inspectShutdownHookNode(Object node) {
        if (node == null) {
            return false;
        }
        try {
            if (acceptAndStore(node)) {
                return true;
            }
            Object target = node;
            if (node instanceof Thread) {
                Object runnable = threadRunnable((Thread) node);
                if (runnable != null) {
                    target = runnable;
                }
            }
            return scanObjectGraph(target, 0);
        } catch (Throwable t) {
            debug("shutdown hook inspect failed: " + t);
            return SpringContextBridge.isAvailable();
        }
    }

    static boolean tryMBeans() {
        List<MBeanServer> servers = new ArrayList<MBeanServer>();
        try {
            servers.add(java.lang.management.ManagementFactory.getPlatformMBeanServer());
        } catch (Throwable ignored) {
            // no platform server
        }
        try {
            List<MBeanServer> found = MBeanServerFactory.findMBeanServer(null);
            if (found != null) {
                for (MBeanServer server : found) {
                    if (server != null && !containsSame(servers, server)) {
                        servers.add(server);
                    }
                }
            }
        } catch (Throwable ignored) {
            // ignore
        }
        for (MBeanServer server : servers) {
            if (scanMBeanServer(server)) {
                return true;
            }
        }
        return SpringContextBridge.isAvailable();
    }

    static boolean tryStaticFields(Class<?>[] loadedClasses, boolean productionFilter) {
        if (loadedClasses == null || loadedClasses.length == 0) {
            return false;
        }
        long deadline = System.currentTimeMillis() + STATIC_SCAN_BUDGET_MS;
        List<Class<?>> preferred = new ArrayList<Class<?>>();
        List<Class<?>> others = new ArrayList<Class<?>>();
        for (int i = 0; i < loadedClasses.length; i++) {
            Class<?> type = loadedClasses[i];
            if (type == null) {
                continue;
            }
            if (productionFilter && shouldSkipClass(type)) {
                continue;
            }
            if (isPreferredScanClass(type)) {
                preferred.add(type);
            } else {
                others.add(type);
            }
        }
        if (scanStaticOn(preferred, true, deadline)) {
            return true;
        }
        if (SpringContextBridge.isAvailable()) {
            return true;
        }
        return scanStaticOn(others, false, deadline);
    }

    static void resetFullScanCooldownForTesting() {
        lastFullScanAt = 0L;
    }

    static boolean acceptAndStore(Object candidate) {
        if (SpringContextBridge.isAvailable()) {
            return true;
        }
        if (!looksLikeApplicationContext(candidate)) {
            return false;
        }
        try {
            SpringContextBridge.setIfAbsent(candidate);
        } catch (Throwable t) {
            debug("setIfAbsent failed: " + t);
        }
        return SpringContextBridge.isAvailable();
    }

    static boolean looksLikeApplicationContext(Object candidate) {
        if (candidate == null) {
            return false;
        }
        Class<?> type = candidate.getClass();
        return typeNameSuggestsContext(type) && hasGetBeanMethods(type);
    }

    static boolean scanObjectGraph(Object root, int depth) {
        IdentityHashMap<Object, Boolean> visited = new IdentityHashMap<Object, Boolean>();
        return scanObjectGraph(root, depth, visited, new int[] {0});
    }

    private static Class<?>[] defaultLoadedClasses() {
        try {
            Instrumentation instrumentation = JrunmockAgent.instrumentation();
            if (instrumentation != null) {
                return instrumentation.getAllLoadedClasses();
            }
        } catch (Throwable t) {
            debug("getAllLoadedClasses failed: " + t);
        }
        return new Class<?>[0];
    }

    private static boolean typeNameSuggestsContext(Class<?> type) {
        Set<Class<?>> seen = Collections.newSetFromMap(new IdentityHashMap<Class<?>, Boolean>());
        ArrayDeque<Class<?>> queue = new ArrayDeque<Class<?>>();
        queue.add(type);
        while (!queue.isEmpty()) {
            Class<?> current = queue.removeFirst();
            if (current == null || current == Object.class || !seen.add(current)) {
                continue;
            }
            if (isApplicationContextTypeName(current.getName()) && !isExcludedContextName(current.getName())) {
                return true;
            }
            Class<?> superclass = current.getSuperclass();
            if (superclass != null) {
                queue.add(superclass);
            }
            Class<?>[] interfaces = current.getInterfaces();
            if (interfaces != null) {
                for (int i = 0; i < interfaces.length; i++) {
                    queue.add(interfaces[i]);
                }
            }
        }
        return false;
    }

    private static boolean isApplicationContextTypeName(String name) {
        if (name == null) {
            return false;
        }
        int dot = name.lastIndexOf('.');
        String simple = dot >= 0 ? name.substring(dot + 1) : name;
        int dollar = simple.lastIndexOf('$');
        if (dollar >= 0) {
            simple = simple.substring(dollar + 1);
        }
        return simple.endsWith("ApplicationContext")
                || simple.endsWith("ApplicationContextImpl")
                || "ConfigurableApplicationContext".equals(simple)
                || "WebApplicationContext".equals(simple);
    }

    private static boolean isExcludedContextName(String name) {
        if (name == null) {
            return false;
        }
        int dot = name.lastIndexOf('.');
        String simple = dot >= 0 ? name.substring(dot + 1) : name;
        return simple.contains("Aware")
                || simple.contains("Event")
                || simple.contains("Exception")
                || simple.contains("Initializer")
                || simple.contains("Factory")
                || simple.contains("Listener")
                || simple.contains("ClassLoader")
                || simple.contains("ResourceLoader")
                || simple.endsWith("Provider");
    }

    private static boolean hasGetBeanMethods(Class<?> type) {
        boolean hasClass = false;
        boolean hasName = false;
        Method[] methods;
        try {
            methods = type.getMethods();
        } catch (Throwable t) {
            return false;
        }
        for (int i = 0; i < methods.length; i++) {
            Method method = methods[i];
            if (!"getBean".equals(method.getName())) {
                continue;
            }
            Class<?>[] parameters = method.getParameterTypes();
            if (parameters.length == 1 && parameters[0] == Class.class) {
                hasClass = true;
            } else if (parameters.length == 1 && parameters[0] == String.class) {
                hasName = true;
            }
        }
        return hasClass && hasName;
    }

    private static boolean scanObjectGraph(Object node, int depth, IdentityHashMap<Object, Boolean> visited, int[] visits) {
        if (node == null || depth > MAX_GRAPH_DEPTH || visits[0] >= MAX_GRAPH_VISITS) {
            return SpringContextBridge.isAvailable();
        }
        if (skipGraphNode(node) || visited.put(node, Boolean.TRUE) != null) {
            return false;
        }
        visits[0]++;
        if (acceptAndStore(node)) {
            return true;
        }
        if (node instanceof Thread) {
            Object runnable = threadRunnable((Thread) node);
            if (runnable != null && scanObjectGraph(runnable, depth + 1, visited, visits)) {
                return true;
            }
        }
        if (node instanceof Map<?, ?>) {
            return scanMap((Map<?, ?>) node, depth, visited, visits);
        }
        if (node instanceof Iterable<?>) {
            return scanIterable((Iterable<?>) node, depth, visited, visits);
        }
        Class<?> type = node.getClass();
        if (type.isArray() && !type.getComponentType().isPrimitive()) {
            return scanArray(node, depth, visited, visits);
        }
        if (isOptionalType(type)) {
            Object value = readOptionalValue(node);
            return value != null && scanObjectGraph(value, depth + 1, visited, visits);
        }
        return scanInstanceFields(node, type, depth, visited, visits);
    }

    private static boolean scanMap(Map<?, ?> map, int depth, IdentityHashMap<Object, Boolean> visited, int[] visits) {
        int count = 0;
        try {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (count++ >= MAX_COLLECTION_ITEMS) {
                    break;
                }
                if (scanObjectGraph(entry.getKey(), depth + 1, visited, visits)
                        || scanObjectGraph(entry.getValue(), depth + 1, visited, visits)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            debug("map walk failed: " + t);
        }
        return SpringContextBridge.isAvailable();
    }

    private static boolean scanIterable(Iterable<?> iterable, int depth, IdentityHashMap<Object, Boolean> visited, int[] visits) {
        int count = 0;
        try {
            for (Object item : iterable) {
                if (count++ >= MAX_COLLECTION_ITEMS) {
                    break;
                }
                if (scanObjectGraph(item, depth + 1, visited, visits)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            debug("iterable walk failed: " + t);
        }
        return SpringContextBridge.isAvailable();
    }

    private static boolean scanArray(Object array, int depth, IdentityHashMap<Object, Boolean> visited, int[] visits) {
        try {
            int length = Array.getLength(array);
            int limit = Math.min(length, MAX_COLLECTION_ITEMS);
            for (int i = 0; i < limit; i++) {
                if (scanObjectGraph(Array.get(array, i), depth + 1, visited, visits)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            debug("array walk failed: " + t);
        }
        return SpringContextBridge.isAvailable();
    }

    private static boolean scanInstanceFields(
            Object node, Class<?> type, int depth, IdentityHashMap<Object, Boolean> visited, int[] visits) {
        Class<?> current = type;
        while (current != null && current != Object.class) {
            Field[] fields;
            try {
                fields = current.getDeclaredFields();
            } catch (Throwable t) {
                break;
            }
            for (int i = 0; i < fields.length; i++) {
                Field field = fields[i];
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                Object value = readField(field, node);
                if (value != null && scanObjectGraph(value, depth + 1, visited, visits)) {
                    return true;
                }
            }
            current = current.getSuperclass();
        }
        return SpringContextBridge.isAvailable();
    }

    private static boolean scanMBeanServer(MBeanServer server) {
        if (server == null) {
            return false;
        }
        Set<ObjectName> names;
        try {
            names = server.queryNames(null, null);
        } catch (Throwable t) {
            debug("MBean queryNames failed: " + t);
            return false;
        }
        if (names == null) {
            return false;
        }
        for (ObjectName name : names) {
            if (name == null || !interestingMBeanName(name)) {
                continue;
            }
            if (inspectMBean(server, name)) {
                return true;
            }
        }
        return SpringContextBridge.isAvailable();
    }

    private static boolean interestingMBeanName(ObjectName name) {
        String canonical;
        try {
            canonical = name.getCanonicalName();
        } catch (Throwable t) {
            return false;
        }
        if (canonical == null) {
            return false;
        }
        String lower = canonical.toLowerCase(Locale.ROOT);
        if (lower.contains("spring")
                || lower.contains("applicationcontext")
                || lower.contains("tomcat")
                || lower.contains("catalina")
                || lower.contains("jetty")
                || lower.contains("undertow")
                || lower.contains("servlet")
                || lower.contains("webapp")) {
            return true;
        }
        String type = name.getKeyProperty("type");
        return "Context".equals(type) || "Admin".equals(type);
    }

    private static boolean inspectMBean(MBeanServer server, ObjectName name) {
        try {
            if (inspectMBeanResource(server, name)) {
                return true;
            }
        } catch (Throwable t) {
            debug("MBean resource unwrap failed: " + t);
        }
        for (int i = 0; i < MBEAN_ATTRIBUTE_NAMES.length; i++) {
            Object attribute;
            try {
                attribute = server.getAttribute(name, MBEAN_ATTRIBUTE_NAMES[i]);
            } catch (Throwable ignored) {
                continue;
            }
            if (inspectMBeanAttribute(attribute)) {
                return true;
            }
        }
        return SpringContextBridge.isAvailable();
    }

    private static boolean inspectMBeanAttribute(Object attribute) {
        if (attribute == null) {
            return false;
        }
        if (acceptAndStore(attribute) || scanObjectGraph(attribute, 0)) {
            return true;
        }
        return readServletContextAttribute(attribute);
    }

    private static boolean readServletContextAttribute(Object maybeServletContext) {
        try {
            Method getAttribute = maybeServletContext.getClass().getMethod("getAttribute", String.class);
            Object value = getAttribute.invoke(maybeServletContext, SERVLET_ROOT_ATTR);
            return acceptAndStore(value) || scanObjectGraph(value, 0);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean inspectMBeanResource(MBeanServer server, ObjectName name) {
        Object interceptor = readInstanceField(server, "mbsInterceptor");
        Object repository = interceptor != null ? readInstanceField(interceptor, "repository") : null;
        if (repository == null) {
            repository = readInstanceField(server, "repository");
        }
        if (repository == null) {
            return false;
        }
        Object named;
        try {
            Method retrieve = repository.getClass().getMethod("retrieve", ObjectName.class);
            named = retrieve.invoke(repository, name);
        } catch (Throwable t) {
            return false;
        }
        if (named == null) {
            return false;
        }
        Object wrapper = firstNonNull(
                readInstanceField(named, "object"),
                readInstanceField(named, "resource"),
                named);
        Object resource = unwrapMBeanWrapper(wrapper);
        return inspectMBeanAttribute(resource);
    }

    private static Object unwrapMBeanWrapper(Object wrapper) {
        if (wrapper == null) {
            return null;
        }
        Object impl = invokeNoArg(wrapper, "getImplementation");
        if (impl == null) {
            impl = invokeNoArg(wrapper, "getResource");
        }
        if (impl == null) {
            impl = invokeNoArg(wrapper, "getManagedResource");
        }
        if (impl == null) {
            impl = firstNonNull(
                    readInstanceField(wrapper, "implementation"),
                    readInstanceField(wrapper, "resource"),
                    readInstanceField(wrapper, "managedResource"),
                    readInstanceField(wrapper, "userMBean"),
                    readInstanceField(wrapper, "instance"));
        }
        return impl != null ? impl : wrapper;
    }

    private static boolean scanStaticOn(List<Class<?>> types, boolean walkContainers, long deadline) {
        for (int i = 0; i < types.size(); i++) {
            if (System.currentTimeMillis() > deadline) {
                break;
            }
            if (scanStaticClass(types.get(i), walkContainers, deadline)) {
                return true;
            }
        }
        return SpringContextBridge.isAvailable();
    }

    private static boolean scanStaticClass(Class<?> type, boolean walkContainers, long deadline) {
        Class<?> current = type;
        while (current != null && current != Object.class) {
            if (System.currentTimeMillis() > deadline) {
                return SpringContextBridge.isAvailable();
            }
            Field[] fields;
            try {
                fields = current.getDeclaredFields();
            } catch (Throwable t) {
                break;
            }
            for (int i = 0; i < fields.length; i++) {
                Field field = fields[i];
                if (!Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                Class<?> fieldType = field.getType();
                boolean looksLikeContext = typeNameSuggestsContext(fieldType)
                        || isApplicationContextTypeName(fieldType.getName());
                boolean container = walkContainers && isWalkableContainer(fieldType);
                if (!looksLikeContext && !container) {
                    continue;
                }
                Object value = readField(field, null);
                if (value == null) {
                    continue;
                }
                if (acceptAndStore(value)) {
                    return true;
                }
                if ((looksLikeContext || walkContainers) && scanObjectGraph(value, 0)) {
                    return true;
                }
            }
            current = current.getSuperclass();
        }
        return false;
    }

    private static boolean isPreferredScanClass(Class<?> type) {
        String name = type.getName().toLowerCase(Locale.ROOT);
        return name.contains("springframework")
                || name.contains("springboot")
                || name.contains("catalina")
                || name.contains("tomcat")
                || name.contains("jetty")
                || name.contains("undertow")
                || name.contains("applicationcontext")
                || name.contains("webapplication");
    }

    private static boolean shouldSkipClass(Class<?> type) {
        if (type == null || type.isPrimitive() || type.isArray()) {
            return true;
        }
        String name = type.getName();
        return name.startsWith("java.")
                || name.startsWith("javax.")
                || name.startsWith("jakarta.")
                || name.startsWith("jdk.")
                || name.startsWith("sun.")
                || name.startsWith("com.sun.")
                || name.startsWith("org.ietf.")
                || name.startsWith("org.w3c.")
                || name.startsWith("org.xml.")
                || name.startsWith("org.omg.")
                || name.startsWith("kotlin.")
                || name.startsWith("net.bytebuddy.")
                || name.startsWith("io.jrunmock.")
                || name.startsWith("io.netty.")
                || name.startsWith("com.mysql.")
                || name.startsWith("org.apache.logging.")
                || name.startsWith("org.slf4j.")
                || name.startsWith("ch.qos.logback.")
                || name.startsWith("org.apache.kafka.")
                || name.startsWith("org.apache.zookeeper.")
                || name.startsWith("redis.clients.")
                || name.startsWith("com.fasterxml.")
                || name.startsWith("org.objectweb.asm.")
                || name.startsWith("org.junit.")
                || name.startsWith("org.mockito.");
    }

    private static boolean isWalkableContainer(Class<?> type) {
        if (type == null) {
            return false;
        }
        if (type.isArray()) {
            return !type.getComponentType().isPrimitive();
        }
        return Map.class.isAssignableFrom(type)
                || Collection.class.isAssignableFrom(type)
                || Iterable.class.isAssignableFrom(type)
                || isOptionalType(type);
    }

    private static boolean isOptionalType(Class<?> type) {
        return type != null && "java.util.Optional".equals(type.getName());
    }

    private static Object readOptionalValue(Object optional) {
        try {
            Method isPresent = optional.getClass().getMethod("isPresent");
            Object present = isPresent.invoke(optional);
            if (!(present instanceof Boolean) || !((Boolean) present).booleanValue()) {
                return null;
            }
            return optional.getClass().getMethod("get").invoke(optional);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean skipGraphNode(Object obj) {
        if (obj instanceof Class<?>
                || obj instanceof ClassLoader
                || obj instanceof ThreadGroup
                || obj instanceof String
                || obj instanceof Number
                || obj instanceof Boolean
                || obj instanceof Character
                || obj instanceof Enum<?>
                || obj instanceof Package) {
            return true;
        }
        Class<?> type = obj.getClass();
        if (type.isPrimitive()) {
            return true;
        }
        if (type.isArray()) {
            Class<?> component = type.getComponentType();
            return component.isPrimitive() || component == String.class;
        }
        String name = type.getName();
        return name.startsWith("java.lang.reflect.")
                || name.startsWith("java.security.")
                || name.startsWith("java.io.")
                || name.startsWith("java.nio.")
                || name.startsWith("java.net.")
                || name.startsWith("java.util.logging.")
                || name.startsWith("java.lang.ref.")
                || name.startsWith("sun.")
                || name.startsWith("jdk.internal.");
    }

    private static Object threadRunnable(Thread thread) {
        Object target = readInstanceField(thread, "target");
        if (target instanceof Runnable) {
            return target;
        }
        Object holder = readInstanceField(thread, "holder");
        if (holder != null) {
            Object task = readInstanceField(holder, "task");
            if (task instanceof Runnable) {
                return task;
            }
            Object nested = firstRunnableField(holder);
            if (nested != null) {
                return nested;
            }
        }
        return firstRunnableField(thread);
    }

    private static Object firstRunnableField(Object instance) {
        if (instance == null) {
            return null;
        }
        Class<?> current = instance.getClass();
        while (current != null && current != Object.class) {
            Field[] fields;
            try {
                fields = current.getDeclaredFields();
            } catch (Throwable t) {
                break;
            }
            for (int i = 0; i < fields.length; i++) {
                Field field = fields[i];
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                Object value = readField(field, instance);
                if (value instanceof Runnable && !(value instanceof Thread)) {
                    return value;
                }
            }
            current = current.getSuperclass();
        }
        return null;
    }

    private static Object readStaticField(Class<?> type, String name) {
        Field field = findField(type, name);
        return field == null ? null : readField(field, null);
    }

    private static Object readInstanceField(Object instance, String name) {
        if (instance == null) {
            return null;
        }
        Field field = findField(instance.getClass(), name);
        return field == null ? null : readField(field, instance);
    }

    private static Field findField(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null && current != Object.class) {
            try {
                Field field = current.getDeclaredField(name);
                return field;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static Object readField(Field field, Object instance) {
        try {
            if (!field.isAccessible()) {
                field.setAccessible(true);
            }
            return field.get(instance);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object invokeNoArg(Object target, String methodName) {
        try {
            Method method = target.getClass().getMethod(methodName);
            return method.invoke(target);
        } catch (Throwable t) {
            try {
                Method method = target.getClass().getDeclaredMethod(methodName);
                if (!method.isAccessible()) {
                    method.setAccessible(true);
                }
                return method.invoke(target);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static boolean containsSame(List<MBeanServer> servers, MBeanServer server) {
        for (int i = 0; i < servers.size(); i++) {
            if (servers.get(i) == server) {
                return true;
            }
        }
        return false;
    }

    private static Object firstNonNull(Object... values) {
        if (values == null) {
            return null;
        }
        for (int i = 0; i < values.length; i++) {
            if (values[i] != null) {
                return values[i];
            }
        }
        return null;
    }

    private static void debug(String message) {
        try {
            JrunmockAgent.debug(message);
        } catch (Throwable ignored) {
            // agent may not be loaded in unit tests
        }
    }
}
