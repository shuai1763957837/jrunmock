package com.vip.jmock.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end tests for the forward flow: consumer agent → ForwardClient → provider /invoke → bean.
 * <p>
 * Uses in-process MockHttpServer (provider) + StubContext (simulates Spring ApplicationContext).
 * No real JVM attachment or Spring dependency required.
 */
class ForwardE2ETest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private MockHttpServer providerServer;
    private int providerPort;
    private Object savedContext;
    private MockRuntime savedRuntime;

    // ── Stub Spring ApplicationContext ────────────────────────────

    public static class StubContext {
        private final Map<Class<?>, Object> beans = new LinkedHashMap<Class<?>, Object>();

        void registerBean(Class<?> iface, Object impl) {
            beans.put(iface, impl);
        }

        @SuppressWarnings("unchecked")
        public <T> T getBean(Class<T> requiredType) {
            return (T) beans.get(requiredType);
        }
    }

    // ── Test service ──────────────────────────────────────────────

    public interface GreetingService {
        String greet(String name);
    }

    public static class GreetingServiceImpl implements GreetingService {
        private final String prefix;
        private final RuntimeException toThrow;

        GreetingServiceImpl(String prefix, RuntimeException toThrow) {
            this.prefix = prefix;
            this.toThrow = toThrow;
        }

        @Override
        public String greet(String name) {
            if (toThrow != null) throw toThrow;
            return prefix + name;
        }
    }

    // ── Lifecycle ─────────────────────────────────────────────────

    @BeforeEach
    void saveGlobalState() {
        savedContext = SpringContextBridge.get();
        // Clear agent-level TypeMatchCache (shared singleton) before each test
        JmMockAgent.typeMatchCache().clear();
        try {
            Field f = JmMockAgent.class.getDeclaredField("runtime");
            f.setAccessible(true);
            savedRuntime = (MockRuntime) f.get(null);
        } catch (Exception e) {
            // field may not be set
        }
    }

    @AfterEach
    void restoreGlobalState() {
        SpringContextBridge.set(savedContext);
        try {
            Field f = JmMockAgent.class.getDeclaredField("runtime");
            f.setAccessible(true);
            f.set(null, savedRuntime);
        } catch (Exception e) {
            // best effort
        }
        // Clear agent-level TypeMatchCache to avoid cross-test pollution
        JmMockAgent.typeMatchCache().clear();
        if (providerServer != null) {
            providerServer.stop();
            providerServer = null;
        }
    }

    // ── Helpers ───────────────────────────────────────────────────

    private MockHttpServer startProvider(RuleRegistry providerRegistry) throws Exception {
        RuleLoader loader = new RuleLoader(MAPPER);
        MockMetrics metrics = new MockMetrics();
        StatusWriter sw = new StatusWriter(MAPPER, Files.createTempFile("jm-e2e-status", ".json"));
        MockHttpServer server = new MockHttpServer(
                MAPPER, loader, providerRegistry, metrics,
                Files.createTempDirectory("jm-e2e-scripts"), 0, sw);
        server.start();
        return server;
    }

    private void injectStubContext(GreetingServiceImpl bean) {
        StubContext ctx = new StubContext();
        ctx.registerBean(GreetingService.class, bean);
        SpringContextBridge.set(ctx);
    }

    private MockRuntime consumerRuntime(ForwardSpec spec) {
        RuleRegistry registry = new RuleRegistry();
        MockRule forwardRule = new MockRule("fwd", null, null,
                Collections.<String>emptyList(), "", null, null, null,
                "test-domain", spec, true, 0, 0);
        registry.replace(Arrays.asList(forwardRule));
        TypeMatchCache cache = new TypeMatchCache();
        cache.put(GreetingService.class.getName(), "fwd", GreetingService.class.getName(), "test-domain");
        registry.setTypeMatchCache(cache);
        // Also populate JmMockAgent's static TypeMatchCache — decideForward() reads ospInterface from it
        JmMockAgent.typeMatchCache().put(GreetingService.class.getName(), "fwd",
                GreetingService.class.getName(), "test-domain");
        return new MockRuntime(registry, MAPPER, new MockMetrics());
    }

    // ── Test 1: Full forward chain returns result ─────────────────

    @Test
    void forwardInvokeReturnsResult() throws Exception {
        // Provider: bean returns "hello-{name}"
        injectStubContext(new GreetingServiceImpl("hello-", null));
        providerServer = startProvider(new RuleRegistry());
        providerPort = providerServer.address().getPort();

        // Consumer: forward rule → provider
        ForwardSpec spec = new ForwardSpec("127.0.0.1", providerPort, 5000, "fallback", "bean", null);
        MockRuntime consumer = consumerRuntime(spec);

        MockDecision decision = consumer.decide(
                GreetingService.class.getName(), "greet",
                new String[]{"java.lang.String"}, new Object[]{"world"},
                String.class, getClass().getClassLoader());

        assertNotNull(decision);
        assertEquals("hello-world", decision.getReturnValue());
    }

    // ── Test 2: Business exception propagates ─────────────────────

    @Test
    void forwardInvokePropagatesBusinessException() throws Exception {
        // Provider: bean throws IllegalStateException
        injectStubContext(new GreetingServiceImpl("x", new IllegalStateException("business error")));
        providerServer = startProvider(new RuleRegistry());
        providerPort = providerServer.address().getPort();

        // Consumer: forward with onError=throw
        ForwardSpec spec = new ForwardSpec("127.0.0.1", providerPort, 5000, "throw", "bean", null);
        MockRuntime consumer = consumerRuntime(spec);

        MockDecision decision = consumer.decide(
                GreetingService.class.getName(), "greet",
                new String[]{"java.lang.String"}, new Object[]{"test"},
                String.class, getClass().getClassLoader());

        assertNotNull(decision);
        assertNotNull(decision.getThrowable());
        assertTrue(decision.getThrowable().getClass().getName().contains("IllegalStateException"));
    }

    // ── Test 3: Fallback on unreachable provider ──────────────────

    @Test
    void forwardInvokeFallbackOnError() throws Exception {
        // No provider server — port 59999 unreachable
        ForwardSpec spec = new ForwardSpec("127.0.0.1", 59999, 300, "fallback", "bean", null);
        MockRuntime consumer = consumerRuntime(spec);

        MockDecision decision = consumer.decide(
                GreetingService.class.getName(), "greet",
                new String[]{"java.lang.String"}, new Object[]{"test"},
                String.class, getClass().getClassLoader());

        assertNull(decision); // fallback → null
    }

    // ── Test 4: /invoke respects provider mock rules (validates Fix 3.1) ──

    @Test
    void invokeEndpointRespectsProviderMockRules() throws Exception {
        // Provider: bean returns "real-", but provider has a mock rule returning "mocked"
        injectStubContext(new GreetingServiceImpl("real-", null));

        // Mock rule targets the bean's concrete class (decide() receives bean.getClass().getName())
        RuleRegistry providerRegistry = new RuleRegistry();
        MockRule providerMock = new MockRule("provider-mock",
                GreetingServiceImpl.class.getName(), "greet",
                Arrays.asList("java.lang.String"), "",
                MAPPER.readTree("\"mocked\""), null, true, 0);
        providerRegistry.replace(Arrays.asList(providerMock));

        providerServer = startProvider(providerRegistry);
        providerPort = providerServer.address().getPort();

        // Wire provider runtime so /invoke pre-check works
        MockRuntime providerRuntime = new MockRuntime(providerRegistry, MAPPER, new MockMetrics());
        Field rf = JmMockAgent.class.getDeclaredField("runtime");
        rf.setAccessible(true);
        rf.set(null, providerRuntime);

        // Consumer: forward to provider
        ForwardSpec spec = new ForwardSpec("127.0.0.1", providerPort, 5000, "fallback", "bean", null);
        MockRuntime consumer = consumerRuntime(spec);

        MockDecision decision = consumer.decide(
                GreetingService.class.getName(), "greet",
                new String[]{"java.lang.String"}, new Object[]{"test"},
                String.class, getClass().getClassLoader());

        assertNotNull(decision);
        assertEquals("mocked", decision.getReturnValue()); // not "real-test"
    }

    // ── Test 5: CGLIB proxy cache dual-write (validates Fix 3.2) ──

    @Test
    void cglibProxyCacheDualWrite() {
        TypeMatchCache cache = new TypeMatchCache();
        String proxyName = "com.vip.PtpClientService$$EnhancerBySpringCGLIB$$fee7174f";
        String originalName = "com.vip.PtpClientService";

        // Simulate shouldTransformForwardByClass dual-write
        cache.put(proxyName, "rule-1", "com.vip.PtpClientService", "osp-domain");
        if (JmMockAgent.isCglibProxy(proxyName)) {
            cache.put(JmMockAgent.cglibOriginalName(proxyName), "rule-1",
                    "com.vip.PtpClientService", "osp-domain");
        }

        // MockRuntime.decide() normalizes and looks up by original name
        assertNotNull(cache.find(originalName, "rule-1"));
        assertEquals("osp-domain", cache.find(originalName, "rule-1").getDomain());

        // Proxy name also works (used by shouldTransform path)
        assertNotNull(cache.find(proxyName, "rule-1"));
    }

    // ── Test 6: Infrastructure methods not forwarded (validates Fix 3.3) ──

    @Test
    void infrastructureMethodsNotForwarded() {
        RuleRegistry registry = new RuleRegistry();
        MockRule forwardRule = new MockRule("fwd", null, null,
                Collections.<String>emptyList(), "", null, null, null,
                "test-domain",
                new ForwardSpec("127.0.0.1", 59999, 500, "fallback", "bean", null),
                true, 0, 0);
        registry.replace(Arrays.asList(forwardRule));

        TypeMatchCache cache = new TypeMatchCache();
        cache.put("com.vip.SomeService", "fwd", "com.vip.SomeService", "test-domain");
        registry.setTypeMatchCache(cache);

        // toString, hashCode, equals → should not match (returns empty list → decide returns null)
        assertEquals(0, registry.candidates("com.vip.SomeService", "toString", new String[0]).size());
        assertEquals(0, registry.candidates("com.vip.SomeService", "hashCode", new String[0]).size());
        assertEquals(0, registry.candidates("com.vip.SomeService", "equals", new String[0]).size());

        // Business method → should match
        assertEquals(1, registry.candidates("com.vip.SomeService", "doWork", new String[0]).size());
    }

    // ── Test 7: shouldTransformForward package filter (validates Fix 3.4) ──

    @Test
    void shouldTransformForwardFiltersByPackage() throws Exception {
        MockRule ruleWithDomain = new MockRule("pkg-test", null, null,
                Collections.<String>emptyList(), "", null, null, null,
                "some-domain",
                new ForwardSpec("127.0.0.1", 9999, 5000, "fallback", "bean", null),
                true, 0, 0);

        // Access private method via reflection
        java.lang.reflect.Method m = JmMockAgent.class.getDeclaredMethod("shouldTransformForward",
                String.class, MockRule.class);
        m.setAccessible(true);

        // java.net.HttpClient — not com.vip.* → false
        assertFalse((Boolean) m.invoke(null, "java.net.HttpClient", ruleWithDomain));

        // org.apache.HelperUtils — not com.vip.* → false
        assertFalse((Boolean) m.invoke(null, "org.apache.HelperUtils", ruleWithDomain));

        // com.vip.osp.PtpClient — com.vip.* + endsWith Client → true
        assertTrue((Boolean) m.invoke(null, "com.vip.osp.PtpClient", ruleWithDomain));

        // com.vip.osp.PtpHelper — com.vip.* + endsWith Helper → true
        assertTrue((Boolean) m.invoke(null, "com.vip.osp.PtpHelper", ruleWithDomain));

        // CGLIB proxy — isCglibProxy → true
        assertTrue((Boolean) m.invoke(null,
                "com.vip.osp.PtpClient$$EnhancerBySpringCGLIB$$abc", ruleWithDomain));

        // com.vip.SomeClientUtils — does NOT endWith Client → false
        assertFalse((Boolean) m.invoke(null, "com.vip.SomeClientUtils", ruleWithDomain));

        // 普通内部类（非 CGLIB）— 不会误匹配，防止 decide() 递归导致 StackOverflow
        assertFalse((Boolean) m.invoke(null, "com.alibaba.fastjson.parser.ParserConfig$1", ruleWithDomain));
        assertFalse((Boolean) m.invoke(null, "com.vip.luna.client.handler.GroupLongPollingService$1", ruleWithDomain));
    }
}
