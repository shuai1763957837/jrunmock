package com.vip.jrunmock;

import io.jrunmock.CglibNames;
import io.jrunmock.MockRule;
import io.jrunmock.TypeMatchCache;
import io.jrunmock.spi.TypeMatcherExtension;

import java.util.Set;

/**
 * Matches forward rules that declare an OSP {@code domain} against client classes carrying
 * a {@code @processor} annotation.
 */
public final class OspTypeMatcher implements TypeMatcherExtension {
    @Override
    public boolean applies(MockRule rule) {
        return rule != null && rule.getDomain() != null && !rule.getDomain().trim().isEmpty();
    }

    @Override
    public boolean handlesDomain() {
        return true;
    }

    @Override
    public boolean shouldTransformByName(String className, MockRule rule) {
        if (className == null || !applies(rule)) {
            return false;
        }
        if (CglibNames.isProxy(className)) {
            return true;
        }
        return className.startsWith("com.vip.") && (className.endsWith("Client") || className.endsWith("Helper"));
    }

    @Override
    public boolean shouldTransform(Class<?> type, String className, MockRule rule, TypeMatchCache cache) {
        if (type == null || !applies(rule)) {
            return false;
        }
        try {
            Set<String> typeNames = DomainMatcher.assignableTypeNames(type);
            if (!DomainMatcher.isOspClient(typeNames)) {
                return false;
            }
            DomainMatcher.Resolved resolved = DomainMatcher.resolve(type);
            if (resolved != null && rule.getDomain().equals(resolved.getDomain())) {
                cache.put(className, rule.getId(), resolved.getOspInterface(), resolved.getDomain());
                return true;
            }
        } catch (Exception e) {
            io.jrunmock.MockRuntime.debug("OspTypeMatcher failed for " + className + ": " + e.getMessage());
        }
        return false;
    }
}
