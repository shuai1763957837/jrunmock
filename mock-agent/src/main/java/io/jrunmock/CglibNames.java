package io.jrunmock;

/**
 * Spring CGLIB enhancer name helpers, shared by the agent and type-matcher plugins.
 */
public final class CglibNames {
    private static final String MARKER = "$$EnhancerBySpringCGLIB$$";

    private CglibNames() {
    }

    public static boolean isProxy(String className) {
        return className != null && className.contains(MARKER);
    }

    public static String originalName(String className) {
        if (className == null) {
            return null;
        }
        int idx = className.indexOf(MARKER);
        return idx > 0 ? className.substring(0, idx) : className;
    }
}
