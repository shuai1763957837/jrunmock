package com.vip.jmock.mock;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DomainMatcherTest {
    interface Base {
    }

    interface Mid extends Base {
    }

    static class Parent {
    }

    static class Leaf extends Parent implements Mid {
    }

    @Test
    void isOspClientChecksSuperTypeName() {
        assertTrue(DomainMatcher.isOspClient(
                new HashSet<String>(Arrays.asList("com.x.Foo", DomainMatcher.OSP_SERVICE_CLIENT))));
        assertFalse(DomainMatcher.isOspClient(new HashSet<String>(Arrays.asList("com.x.Foo"))));
    }

    @Test
    void assignableTypeNamesIncludesSelfSupersAndTransitiveInterfaces() {
        Set<String> names = DomainMatcher.assignableTypeNames(Leaf.class);
        assertTrue(names.contains(Leaf.class.getName()));
        assertTrue(names.contains(Parent.class.getName()));
        assertTrue(names.contains(Mid.class.getName()));
        assertTrue(names.contains(Base.class.getName()));
    }

    @Test
    void resolveReturnsNullWithoutProcessorAnnotation() {
        assertNull(DomainMatcher.resolve(Leaf.class));
        assertNull(DomainMatcher.resolve(null));
    }
}
