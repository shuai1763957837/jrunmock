package com.vip.jmock.mock;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Resolves the OSP routing identity of an intercepted class for domain-driven forward rules.
 *
 * <p>Type-time matching is coarse and name based ({@link #isOspClient}): a class is an OSP client
 * when {@code com.vip.osp.client.OspServiceClient} is one of its super types. The precise domain
 * filter happens once per class at decide time via {@link #resolve}, which reads the runtime-visible
 * {@code com.vip.osp.core.idl.annotation.processor} annotation off the implemented service interface.
 */
public final class DomainMatcher {
    public static final String OSP_SERVICE_CLIENT = "com.vip.osp.client.OspServiceClient";
    private static final String PROCESSOR_ANNOTATION = "com.vip.osp.core.idl.annotation.processor";

    private DomainMatcher() {
    }

    /** Type-time test: whether the class (given its super-type binary names) is an OSP client. */
    public static boolean isOspClient(Set<String> assignableTypeNames) {
        return assignableTypeNames.contains(OSP_SERVICE_CLIENT);
    }

    /** Binary names of the class plus all of its super classes and (transitive) interfaces. */
    public static Set<String> assignableTypeNames(Class<?> type) {
        Set<String> names = new LinkedHashSet<String>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            names.add(current.getName());
            collectInterfaceNames(current, names);
        }
        return names;
    }

    /**
     * Resolves the OSP service interface and its {@code @processor} domain for a client class, or
     * null when the class implements no {@code @processor}-annotated interface.
     */
    public static Resolved resolve(Class<?> clientClass) {
        if (clientClass == null) {
            return null;
        }
        for (Class<?> iface : allInterfaces(clientClass)) {
            String domain = readProcessorDomain(iface);
            if (domain != null) {
                return new Resolved(iface.getName(), domain);
            }
        }
        return null;
    }

    private static String readProcessorDomain(Class<?> iface) {
        for (Annotation annotation : iface.getAnnotations()) {
            if (!PROCESSOR_ANNOTATION.equals(annotation.annotationType().getName())) {
                continue;
            }
            try {
                Method domain = annotation.annotationType().getMethod("domain");
                Object value = domain.invoke(annotation);
                return value == null ? "" : value.toString();
            } catch (Exception e) {
                return "";
            }
        }
        return null;
    }

    private static Set<Class<?>> allInterfaces(Class<?> type) {
        Set<Class<?>> interfaces = new LinkedHashSet<Class<?>>();
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            collectInterfaces(current, interfaces);
        }
        return interfaces;
    }

    private static void collectInterfaces(Class<?> type, Set<Class<?>> out) {
        for (Class<?> iface : type.getInterfaces()) {
            if (out.add(iface)) {
                collectInterfaces(iface, out);
            }
        }
    }

    private static void collectInterfaceNames(Class<?> type, Set<String> out) {
        for (Class<?> iface : type.getInterfaces()) {
            if (out.add(iface.getName())) {
                collectInterfaceNames(iface, out);
            }
        }
    }

    public static final class Resolved {
        private final String ospInterface;
        private final String domain;

        Resolved(String ospInterface, String domain) {
            this.ospInterface = ospInterface;
            this.domain = domain;
        }

        public String getOspInterface() {
            return ospInterface;
        }

        public String getDomain() {
            return domain;
        }
    }
}
