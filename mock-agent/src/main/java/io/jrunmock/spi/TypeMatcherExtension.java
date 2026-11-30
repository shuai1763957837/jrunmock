package io.jrunmock.spi;

import io.jrunmock.MockRule;
import io.jrunmock.TypeMatchCache;

/**
 * Optional type-level matching for forward rules that are not bound to a single {@code className}
 * (for example, matching by a service domain). Without a registered matcher, such rules fail at
 * load time rather than silently matching nothing.
 */
public interface TypeMatcherExtension {
    boolean applies(MockRule rule);

    /** Whether this matcher can resolve rules that use a {@code domain} instead of a className. */
    boolean handlesDomain();

    /**
     * Name-only pre-filter used while classes are being loaded or scanned.
     * Returning {@code true} means the class should be considered for a precise
     * {@link #shouldTransform} check once the {@link Class} object is available.
     */
    boolean shouldTransformByName(String className, MockRule rule);

    /**
     * Precise match. Implementations may populate {@code cache} with attributes
     * (for example {@code interface} and {@code domain}) used later on the decide path.
     */
    boolean shouldTransform(Class<?> type, String className, MockRule rule, TypeMatchCache cache);
}
