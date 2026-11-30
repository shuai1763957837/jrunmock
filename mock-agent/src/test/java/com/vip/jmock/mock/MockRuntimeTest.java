package com.vip.jmock.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class MockRuntimeTest {
    @Test
    void convertsPrimitiveStringAndPojoReturns() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        registry.replace(Arrays.asList(
                new MockRule("i", "A", "m", Arrays.asList("int"), "args[0] == 1", mapper.readTree("7"), null, true, 0),
                new MockRule("s", "A", "s", Arrays.<String>asList(), "", mapper.readTree("\"ok\""), null, true, 0),
                new MockRule("p", "A", "p", Arrays.<String>asList(), "", mapper.readTree("{\"name\":\"n\"}"), null, true, 0)));
        MockRuntime runtime = new MockRuntime(registry, mapper);

        assertEquals(7, runtime.decide("A", "m", new String[]{"int"}, new Object[]{1}, int.class, getClass().getClassLoader()).getReturnValue());
        assertEquals("ok", runtime.decide("A", "s", new String[0], new Object[0], String.class, getClass().getClassLoader()).getReturnValue());
        SamplePojo pojo = (SamplePojo) runtime.decide("A", "p", new String[0], new Object[0], SamplePojo.class, getClass().getClassLoader()).getReturnValue();
        assertEquals("n", pojo.name);
    }

    @Test
    void createsConfiguredThrowable() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        registry.replace(Arrays.asList(new MockRule("t", "A", "m", Arrays.<String>asList(), "",
                null, new ThrowSpec("java.lang.IllegalStateException", "boom"), true, 0)));
        MockDecision decision = new MockRuntime(registry, mapper)
                .decide("A", "m", new String[0], new Object[0], String.class, getClass().getClassLoader());

        assertInstanceOf(IllegalStateException.class, decision.getThrowable());
        assertEquals("boom", decision.getThrowable().getMessage());
    }

    @Test
    void recordsReturnAndThrowMetricsWithoutBreakingDecision() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        MockMetrics metrics = new MockMetrics();
        registry.replace(Arrays.asList(
                new MockRule("r", "A", "m", Arrays.asList("java.lang.String"), "", mapper.readTree("\"ok\""), null, true, 1),
                new MockRule("t", "A", "boom", Arrays.<String>asList(), "", null,
                        new ThrowSpec("java.lang.IllegalStateException", "boom"), true, 0)));
        MockRuntime runtime = new MockRuntime(registry, mapper, metrics);

        assertEquals("ok", runtime.decide("A", "m", new String[]{"java.lang.String"}, new Object[]{new BadToString()}, String.class, getClass().getClassLoader()).getReturnValue());
        assertInstanceOf(IllegalStateException.class, runtime.decide("A", "boom", new String[0], new Object[0], String.class, getClass().getClassLoader()).getThrowable());

        Map<String, Object> snapshot = metrics.snapshot();
        assertEquals(2, snapshot.get("count"));
    }

    @Test
    void stopsMatchingAfterMaxHits() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        registry.replace(Arrays.asList(new MockRule("limited", "A", "m", Arrays.<String>asList(), "",
                mapper.readTree("\"ok\""), null, null, true, 0, 1)));
        MockRuntime runtime = new MockRuntime(registry, mapper);

        assertEquals("ok", runtime.decide("A", "m", new String[0], new Object[0], String.class, getClass().getClassLoader()).getReturnValue());
        assertNull(runtime.decide("A", "m", new String[0], new Object[0], String.class, getClass().getClassLoader()));
    }

    @Test
    void doesNotConsumeHitWhenDeserializationFails() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        MockRule rule = new MockRule("bad-json", "A", "m", Arrays.<String>asList(), "",
                mapper.readTree("{\"nope\":true}"), null, true, 0, 1);
        registry.replace(Arrays.asList(rule));
        MockRuntime runtime = new MockRuntime(registry, mapper);

        assertNull(runtime.decide("A", "m", new String[0], new Object[0], Integer.TYPE, getClass().getClassLoader()));
        assertEquals(0, rule.hitCount());
    }

    @Test
    void doesNotConsumeHitWhenScriptFails() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        MockRule rule = new MockRule("bad-script", "A", "m", Arrays.<String>asList(), "",
                null, null, new MockScriptSpec("return missing;"), true, 0, 1);
        registry.replace(Arrays.asList(rule));
        MockRuntime runtime = new MockRuntime(registry, mapper);

        assertNull(runtime.decide("A", "m", new String[0], new Object[0], String.class, getClass().getClassLoader()));
        assertEquals(0, rule.hitCount());
    }

    @Test
    void doesNotConsumeHitWhenForwardFallbackReturnsNull() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        MockRule rule = new MockRule("fwd-fallback", null, null,
                Collections.<String>emptyList(), "", null, null, null,
                "test-domain",
                new ForwardSpec("127.0.0.1", 59999, 200, "fallback", "bean", null),
                true, 0, 1);
        registry.replace(Arrays.asList(rule));
        TypeMatchCache cache = new TypeMatchCache();
        cache.put("A", "fwd-fallback", "com.test.Service", "test-domain");
        registry.setTypeMatchCache(cache);
        MockRuntime runtime = new MockRuntime(registry, mapper);

        assertNull(runtime.decide("A", "m", new String[0], new Object[0], String.class, getClass().getClassLoader()));
        assertEquals(0, rule.hitCount());
    }

    @Test
    void concurrentMaxHitsAreExact() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        MockRule rule = new MockRule("limited", "A", "m", Arrays.<String>asList(), "",
                mapper.readTree("\"ok\""), null, null, true, 0, 8);
        registry.replace(Arrays.asList(rule));
        final MockRuntime runtime = new MockRuntime(registry, mapper);
        int threads = 32;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        final CountDownLatch start = new CountDownLatch(1);
        final AtomicInteger mocked = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<Future<?>>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(new Runnable() {
                @Override
                public void run() {
                    try {
                        start.await();
                        MockDecision decision = runtime.decide("A", "m", new String[0], new Object[0], String.class, getClass().getClassLoader());
                        if (decision != null && "ok".equals(decision.getReturnValue())) {
                            mocked.incrementAndGet();
                        }
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            }));
        }
        start.countDown();
        for (Future<?> future : futures) {
            future.get(5, TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        assertEquals(8, mocked.get());
        assertEquals(8, rule.hitCount());
    }

    @Test
    void appliesMvelReturnScriptDecision() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        registry.replace(Arrays.asList(new MockRule("script-return", "A", "m", Arrays.asList("java.lang.String"), "",
                null, null, new MockScriptSpec("['action':'return', 'value':'mock-' + args[0]]"), true, 0)));
        MockRuntime runtime = new MockRuntime(registry, mapper);

        MockDecision decision = runtime.decide("A", "m", new String[]{"java.lang.String"}, new Object[]{"vip"}, String.class, getClass().getClassLoader());

        assertEquals("mock-vip", decision.getReturnValue());
    }

    @Test
    void appliesMvelThrowAndContinueScriptDecisions() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        registry.replace(Arrays.asList(
                new MockRule("script-continue", "A", "m", Arrays.asList("int"), "args[0] == 1",
                        null, null, new MockScriptSpec("['action':'continue']"), true, 10),
                new MockRule("script-throw", "A", "m", Arrays.asList("int"), "",
                        null, null, new MockScriptSpec("['action':'throw', 'className':'java.lang.IllegalStateException', 'message':'boom-' + args[0]]"), true, 0)));
        MockRuntime runtime = new MockRuntime(registry, mapper);

        MockDecision continued = runtime.decide("A", "m", new String[]{"int"}, new Object[]{1}, String.class, getClass().getClassLoader());
        MockDecision thrown = runtime.decide("A", "m", new String[]{"int"}, new Object[]{2}, String.class, getClass().getClassLoader());

        assertNull(continued);
        assertInstanceOf(IllegalStateException.class, thrown.getThrowable());
        assertEquals("boom-2", thrown.getThrowable().getMessage());
    }

    @Test
    void decideForwardFallbackOnError() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        MockRule forwardRule = new MockRule("fwd-fallback", null, null,
                Collections.<String>emptyList(), "", null, null, null,
                "test-domain",
                new ForwardSpec("127.0.0.1", 59999, 500, "fallback", "bean", null),
                true, 0, 0);
        registry.replace(Arrays.asList(forwardRule));
        MockRuntime runtime = new MockRuntime(registry, mapper);

        // No TypeMatchCache entry for "A" + "fwd-fallback" — candidates() returns empty,
        // so decide() returns null (fallback to original method).
        MockDecision decision = runtime.decide("A", "m", new String[0], new Object[0], String.class, getClass().getClassLoader());
        assertNull(decision);
    }

    @Test
    void decideForwardThrowOnError() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        MockRule forwardRule = new MockRule("fwd-throw", null, null,
                Collections.<String>emptyList(), "", null, null, null,
                "test-domain",
                new ForwardSpec("127.0.0.1", 59999, 500, "throw", "bean", null),
                true, 0, 0);
        registry.replace(Arrays.asList(forwardRule));
        MockRuntime runtime = new MockRuntime(registry, mapper);

        // No TypeMatchCache entry — candidates() returns empty — decide() returns null.
        // To actually exercise forward with onError=throw, a cache entry must be present.
        TypeMatchCache cache = new TypeMatchCache();
        cache.put("A", "fwd-throw", "com.test.Service", "test-domain");
        registry.setTypeMatchCache(cache);

        MockDecision decision = runtime.decide("A", "m", new String[0], new Object[0], String.class, getClass().getClassLoader());
        assertNotNull(decision);
        assertNotNull(decision.getThrowable());
    }

    public static class SamplePojo {
        public String name;
    }

    @SuppressWarnings("unchecked")
    @Test
    void genericReturnType_deserializesMapWithLongKeys() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        // Full constructor: (id, className, method, parameterTypes, when, returns, throwsSpec, script, domain, forward, cli, returnType, enabled, priority, maxHits)
        MockRule rule = new MockRule(
                "map-long-key", "A", "m",
                Arrays.<String>asList(), "",
                mapper.readTree("{\"200001\":{\"name\":\"test\"}}"),
                null, null, null, null, null,
                "java.util.Map<java.lang.Long, com.vip.jmock.mock.MockRuntimeTest$SamplePojo>",
                true, 0, MockRule.UNLIMITED_MAX_HITS);
        registry.replace(Arrays.asList(rule));
        MockRuntime runtime = new MockRuntime(registry, mapper);

        Object result = runtime.decide("A", "m", new String[0], new Object[0], Map.class, getClass().getClassLoader()).getReturnValue();
        assertInstanceOf(Map.class, result);
        Map<Object, Object> map = (Map<Object, Object>) result;
        Object value = map.get(200001L);
        assertNotNull(value, "Map.get(200001L) should return non-null when keys are Long");
        assertInstanceOf(SamplePojo.class, value);
        assertEquals("test", ((SamplePojo) value).name);
    }

    @SuppressWarnings("unchecked")
    @Test
    void noReturnType_mapKeysAreString() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        // Rule WITHOUT returnType — existing behavior: Map keys are String
        MockRule rule = new MockRule(
                "map-no-returntype", "A", "m",
                Arrays.<String>asList(), "",
                mapper.readTree("{\"200001\":{\"name\":\"test\"}}"),
                null, true, 0);
        registry.replace(Arrays.asList(rule));
        MockRuntime runtime = new MockRuntime(registry, mapper);

        Object result = runtime.decide("A", "m", new String[0], new Object[0], Map.class, getClass().getClassLoader()).getReturnValue();
        assertInstanceOf(Map.class, result);
        Map<Object, Object> map = (Map<Object, Object>) result;
        assertNull(map.get(200001L), "Map.get(200001L) should return null when keys are String");
        assertNotNull(map.get("200001"), "Map.get(\"200001\") should return non-null when keys are String");
    }

    @SuppressWarnings("unchecked")
    @Test
    void plainReturnType_mapKeysAreString() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        MockRule rule = new MockRule(
                "map-plain-returntype", "A", "m",
                Arrays.<String>asList(), "",
                mapper.readTree("{\"200001\":{\"name\":\"test\"}}"),
                null, null, null, null, null,
                "java.util.Map",
                true, 0, MockRule.UNLIMITED_MAX_HITS);
        registry.replace(Arrays.asList(rule));
        MockRuntime runtime = new MockRuntime(registry, mapper);

        Object result = runtime.decide("A", "m", new String[0], new Object[0], Map.class, getClass().getClassLoader()).getReturnValue();
        assertInstanceOf(Map.class, result);
        Map<Object, Object> map = (Map<Object, Object>) result;
        assertNull(map.get(200001L));
        assertNotNull(map.get("200001"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void genericReturnType_withScriptDecision() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        // Full constructor: (id, className, method, parameterTypes, when, returns, throwsSpec, script, domain, forward, cli, returnType, enabled, priority, maxHits)
        MockRule rule = new MockRule(
                "script-generic", "A", "m",
                Arrays.asList("java.lang.String"), "",
                null, null,
                new MockScriptSpec(
                        "import java.util.LinkedHashMap; import com.vip.jmock.mock.MockRuntimeTest$SamplePojo;"
                        + "map = new LinkedHashMap(); pojo = new SamplePojo(); pojo.name = args[0]; map.put(300001L, pojo);"
                        + "['action':'return', 'value': map]"),
                null, null, null,
                "java.util.Map<java.lang.Long, com.vip.jmock.mock.MockRuntimeTest$SamplePojo>",
                true, 0, MockRule.UNLIMITED_MAX_HITS);
        registry.replace(Arrays.asList(rule));
        MockRuntime runtime = new MockRuntime(registry, mapper);

        Object result = runtime.decide("A", "m", new String[]{"java.lang.String"}, new Object[]{"from-script"}, Map.class, getClass().getClassLoader()).getReturnValue();
        assertInstanceOf(Map.class, result);
        Map<Object, Object> map = (Map<Object, Object>) result;
        Object value = map.get(300001L);
        assertNotNull(value, "Map.get(300001L) should return non-null with generic returnType");
        assertInstanceOf(SamplePojo.class, value);
        assertEquals("from-script", ((SamplePojo) value).name);
    }

    private static final class BadToString {
        @Override
        public String toString() {
            throw new IllegalStateException("cannot print");
        }
    }
}
