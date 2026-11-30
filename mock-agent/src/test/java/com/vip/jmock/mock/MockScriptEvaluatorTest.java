package com.vip.jmock.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MockScriptEvaluatorTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        MockScriptEvaluator.configurePoolSize(16);
    }

    @AfterEach
    void tearDown() {
        MockScriptEvaluator.configurePoolSize(0);
    }

    @Test
    void concurrentEvaluationsDoNotSerializeOnSingleThread() throws Exception {
        final int concurrent = 12;
        final int sleepMs = 200;
        MockScriptSpec script = new MockScriptSpec(
                "Thread.sleep(" + sleepMs + "); m = new java.util.HashMap(); m.put(\"action\", \"return\"); m.put(\"value\", hit); m;",
                5000,
                "throw",
                null);

        ExecutorService callers = Executors.newFixedThreadPool(concurrent);
        long start = System.nanoTime();
        List<Future<MockScriptDecision>> futures = new ArrayList<Future<MockScriptDecision>>();
        for (int i = 0; i < concurrent; i++) {
            final long hit = i;
            futures.add(callers.submit(new Callable<MockScriptDecision>() {
                @Override
                public MockScriptDecision call() {
                    return MockScriptEvaluator.evaluate(script, "r", "C", "m", new String[0], new Object[0], "int", hit);
                }
            }));
        }
        for (Future<MockScriptDecision> f : futures) {
            MockScriptDecision d = f.get(10, TimeUnit.SECONDS);
            assertTrue(d.isReturn());
            assertFalse(d.isTimeout());
        }
        callers.shutdownNow();
        long elapsedMs = (System.nanoTime() - start) / 1000000L;
        assertTrue(elapsedMs < concurrent * sleepMs / 2,
                "expected parallel pool, elapsedMs=" + elapsedMs);
    }

    @Test
    void timeoutDecisionIsTimeoutNotReturn() {
        MockScriptSpec script = new MockScriptSpec(
                "Thread.sleep(2000); m = new java.util.HashMap(); m.put(\"action\", \"return\"); m.put(\"value\", 1); m;",
                100,
                "throw",
                null);
        MockScriptDecision d = MockScriptEvaluator.evaluate(script, "slow", "C", "m", new String[0], new Object[0], "int", 1L);
        assertTrue(d.isTimeout());
    }

    @Test
    void runtimeTimeoutThrowsByDefaultAndSkipsOriginal() {
        MockRule rule = new MockRule(
                "timeout-rule",
                "com.example.Svc",
                "call",
                Collections.<String>emptyList(),
                null,
                null,
                null,
                new MockScriptSpec(
                        "Thread.sleep(1500); m = new java.util.HashMap(); m.put(\"action\", \"return\"); m.put(\"value\", 1); m;",
                        100,
                        "throw",
                        null),
                null,
                null,
                null,
                "java.lang.Integer",
                true,
                100,
                MockRule.UNLIMITED_MAX_HITS);
        RuleRegistry registry = new RuleRegistry();
        registry.replace(Collections.singletonList(rule));
        MockRuntime runtime = new MockRuntime(registry, mapper, new MockMetrics());
        MockDecision decision = runtime.decide("com.example.Svc", "call", new String[0], new Object[0], Integer.class, getClass().getClassLoader(), null);
        assertNotNull(decision, "timeout must not fall through (null = run original)");
        assertNotNull(decision.getThrowable());
        assertTrue(decision.getThrowable() instanceof MockScriptTimeoutException);
        assertNull(decision.getReturnValue());
    }

    @Test
    void runtimeTimeoutFallbackStillAllowsOriginalWhenConfigured() {
        MockRule rule = new MockRule(
                "timeout-fallback",
                "com.example.Svc",
                "call",
                Collections.<String>emptyList(),
                null,
                null,
                null,
                new MockScriptSpec(
                        "Thread.sleep(1500); m = new java.util.HashMap(); m.put(\"action\", \"return\"); m.put(\"value\", 1); m;",
                        100,
                        "fallback",
                        null),
                null,
                null,
                null,
                "java.lang.Integer",
                true,
                100,
                MockRule.UNLIMITED_MAX_HITS);
        RuleRegistry registry = new RuleRegistry();
        registry.replace(Collections.singletonList(rule));
        MockRuntime runtime = new MockRuntime(registry, mapper, new MockMetrics());
        MockDecision decision = runtime.decide("com.example.Svc", "call", new String[0], new Object[0], Integer.class, getClass().getClassLoader(), null);
        assertNull(decision, "onTimeout=fallback should return null to run original");
    }

    @Test
    void runtimeTimeoutReturnUsesConfiguredValue() throws Exception {
        MockRule rule = new MockRule(
                "timeout-return",
                "com.example.Svc",
                "call",
                Collections.<String>emptyList(),
                null,
                null,
                null,
                new MockScriptSpec(
                        "Thread.sleep(1500); m = new java.util.HashMap(); m.put(\"action\", \"return\"); m.put(\"value\", 1); m;",
                        100,
                        "return",
                        mapper.readTree("7")),
                null,
                null,
                null,
                "java.lang.Integer",
                true,
                100,
                MockRule.UNLIMITED_MAX_HITS);
        RuleRegistry registry = new RuleRegistry();
        registry.replace(Collections.singletonList(rule));
        MockRuntime runtime = new MockRuntime(registry, mapper, new MockMetrics());
        MockDecision decision = runtime.decide("com.example.Svc", "call", new String[0], new Object[0], Integer.class, getClass().getClassLoader(), null);
        assertNotNull(decision);
        assertNull(decision.getThrowable());
        assertEquals(7, ((Number) decision.getReturnValue()).intValue());
    }

    @Test
    void timeoutReturnsToCallerWithoutGuaranteeingBackgroundStop() throws Exception {
        final java.util.concurrent.atomic.AtomicBoolean finished = new java.util.concurrent.atomic.AtomicBoolean(false);
        MockScriptSpec script = new MockScriptSpec(
                "end = System.currentTimeMillis() + 800; while (System.currentTimeMillis() < end) { } m = new java.util.HashMap(); m.put(\"action\", \"return\"); m.put(\"value\", 1); m;",
                80,
                "throw",
                null);
        long start = System.nanoTime();
        MockScriptDecision decision = MockScriptEvaluator.evaluate(script, "busy-loop", "C", "m", new String[0], new Object[0], "int", 1L);
        long elapsedMs = (System.nanoTime() - start) / 1000000L;
        assertTrue(decision.isTimeout());
        assertTrue(elapsedMs < 400, "call should return on timeout, elapsedMs=" + elapsedMs);
        Thread.sleep(150);
        // cancel(true) does not stop a non-interruptible busy loop; this is observed, not guaranteed.
        finished.set(true);
    }

    @Test
    void busyPoolStillTimesOutTheWaitingCaller() throws Exception {
        MockScriptEvaluator.configurePoolSize(1);
        final MockScriptSpec blocker = new MockScriptSpec(
                "Thread.sleep(800); m = new java.util.HashMap(); m.put(\"action\", \"return\"); m.put(\"value\", 1); m;",
                5000,
                "throw",
                null);
        final MockScriptSpec waiter = new MockScriptSpec(
                "m = new java.util.HashMap(); m.put(\"action\", \"return\"); m.put(\"value\", 2); m;",
                100,
                "throw",
                null);
        ExecutorService starter = Executors.newSingleThreadExecutor();
        try {
            starter.submit(new Callable<MockScriptDecision>() {
                @Override
                public MockScriptDecision call() {
                    return MockScriptEvaluator.evaluate(blocker, "blocker", "C", "m", new String[0], new Object[0], "int", 1L);
                }
            });
            Thread.sleep(80);
            long start = System.nanoTime();
            MockScriptDecision decision = MockScriptEvaluator.evaluate(waiter, "waiter", "C", "m", new String[0], new Object[0], "int", 2L);
            long elapsedMs = (System.nanoTime() - start) / 1000000L;
            assertTrue(decision.isTimeout());
            assertTrue(elapsedMs < 400, "queued caller should time out, elapsedMs=" + elapsedMs);
        } finally {
            starter.shutdownNow();
        }
    }

    @Test
    void compiledCacheHandlesRepeatedHits() {
        MockScriptSpec script = new MockScriptSpec(
                "m = new java.util.HashMap(); m.put(\"action\", \"return\"); m.put(\"value\", hit); m;",
                2000,
                "throw",
                null);
        AtomicInteger ok = new AtomicInteger();
        for (int i = 0; i < 50; i++) {
            MockScriptDecision d = MockScriptEvaluator.evaluate(script, "cache", "C", "m", new String[0], new Object[0], "long", (long) i);
            assertTrue(d.isReturn());
            assertEquals((long) i, ((Number) d.getValue()).longValue());
            ok.incrementAndGet();
        }
        assertEquals(50, ok.get());
    }

    public static final class ScriptTarget {
        public String getName() {
            return "bean";
        }
    }

    @Test
    void exposesInstanceAndSelfOnVariableTable() {
        MockScriptSpec script = new MockScriptSpec(
                "m = new java.util.HashMap(); m.put(\"action\", \"return\"); m.put(\"value\", self.name + instance.name); m;",
                1000,
                "throw",
                null);
        ScriptTarget target = new ScriptTarget();
        MockScriptDecision d = MockScriptEvaluator.evaluate(script, "r", "C", "m", new String[0], new Object[0], "java.lang.String", 1L, target);
        assertTrue(d.isReturn());
        assertEquals("beanbean", d.getValue());
    }
}
