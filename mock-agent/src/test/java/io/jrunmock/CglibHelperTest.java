package io.jrunmock;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CglibHelperTest {
    @Test
    void isCglibProxy_detectsEnhancerSuffix() {
        assertTrue(JrunmockAgent.isCglibProxy("com.example.Foo$$EnhancerBySpringCGLIB$$464b030e"));
        assertTrue(JrunmockAgent.isCglibProxy("a$$EnhancerBySpringCGLIB$$abc"));
    }

    @Test
    void isCglibProxy_rejectsPlainClasses() {
        assertFalse(JrunmockAgent.isCglibProxy("com.example.Foo"));
        assertFalse(JrunmockAgent.isCglibProxy("com.example.Foo$Inner"));
        assertFalse(JrunmockAgent.isCglibProxy("com.example.Foo$$FastClassBySpringCGLIB$$abc"));
    }

    @Test
    void cglibOriginalName_stripsCglibSuffix() {
        assertEquals("com.example.Foo",
                JrunmockAgent.cglibOriginalName("com.example.Foo$$EnhancerBySpringCGLIB$$464b030e"));
    }

    @Test
    void cglibOriginalName_identityForNonProxy() {
        assertEquals("com.example.Foo",
                JrunmockAgent.cglibOriginalName("com.example.Foo"));
    }

    @Test
    void cglibOriginalName_preservesInnerDollar() {
        assertEquals("com.example.Foo$Bar",
                JrunmockAgent.cglibOriginalName("com.example.Foo$Bar$$EnhancerBySpringCGLIB$$xxx"));
    }

    @Test
    void decide_normalizesCglibProxyClassName() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        registry.replace(java.util.Arrays.asList(
                new MockRule("r", "com.example.Foo", "m", java.util.Arrays.<String>asList(), "",
                        mapper.readTree("\"mocked\""), null, true, 0)));
        MockRuntime runtime = new MockRuntime(registry, mapper);

        // Direct match (no CGLIB suffix)
        assertEquals("mocked", runtime.decide("com.example.Foo", "m", new String[0], new Object[0],
                String.class, getClass().getClassLoader()).getReturnValue());

        // CGLIB proxy name should still match via normalization
        assertEquals("mocked", runtime.decide(
                "com.example.Foo$$EnhancerBySpringCGLIB$$464b030e", "m",
                new String[0], new Object[0], String.class, getClass().getClassLoader()).getReturnValue());
    }
}
