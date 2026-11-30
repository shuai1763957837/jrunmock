package io.jrunmock;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Collects the binary names of a class and all of its super types.
 */
public final class AssignableTypes {
    private AssignableTypes() {
    }

    public static Set<String> names(Class<?> type) {
        Set<String> names = new LinkedHashSet<String>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            names.add(current.getName());
            collectInterfaceNames(current, names);
        }
        return names;
    }

    private static void collectInterfaceNames(Class<?> type, Set<String> out) {
        for (Class<?> iface : type.getInterfaces()) {
            if (out.add(iface.getName())) {
                collectInterfaceNames(iface, out);
            }
        }
    }
}
