package com.vip.jmock.mock;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MockReplySessionTest {
    @AfterEach
    void tearDown() {
        MockReplyRuleRegistry.clear();
    }

    @Test
    void envelopeRuleAnswersOnCurrentThread() {
        MockReplyRuleRegistry.install(Collections.singletonList(envelope(
                "com.example.Svc", "call", "['action':'return', 'value':'mocked']")));
        MockDecision decision = MockReplyRuleRegistry.decide("com.example.Svc", "call", new Object[0], String.class);
        assertNotNull(decision);
        assertEquals("mocked", decision.getReturnValue());
    }

    @Test
    void childThreadInheritsSessionRules() throws Exception {
        MockReplyRuleRegistry.install(Collections.singletonList(envelope(
                "com.example.Svc", "call", "['action':'return', 'value':'from-parent']")));
        final AtomicReference<MockDecision> childDecision = new AtomicReference<MockDecision>();
        Thread child = new Thread(new Runnable() {
            @Override
            public void run() {
                childDecision.set(MockReplyRuleRegistry.decide("com.example.Svc", "call", new Object[0], String.class));
            }
        }, "mock-reply-child");
        child.start();
        child.join(5000L);
        assertFalse(child.isAlive());
        assertNotNull(childDecision.get());
        assertEquals("from-parent", childDecision.get().getReturnValue());
    }

    @Test
    void clearStopsParentSubsequentCallsAndClosesInheritedChildSession() throws Exception {
        MockReplyRuleRegistry.install(Collections.singletonList(envelope(
                "com.example.Svc", "call", "['action':'return', 'value':'live']")));
        final CountDownLatch inherited = new CountDownLatch(1);
        final CountDownLatch cleared = new CountDownLatch(1);
        final AtomicReference<MockDecision> before = new AtomicReference<MockDecision>();
        final AtomicReference<MockDecision> after = new AtomicReference<MockDecision>();
        Thread child = new Thread(new Runnable() {
            @Override
            public void run() {
                before.set(MockReplyRuleRegistry.decide("com.example.Svc", "call", new Object[0], String.class));
                inherited.countDown();
                try {
                    cleared.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                after.set(MockReplyRuleRegistry.decide("com.example.Svc", "call", new Object[0], String.class));
            }
        }, "mock-reply-child-after-clear");
        child.start();
        assertTrue(inherited.await(5, TimeUnit.SECONDS));
        MockReplyRuleRegistry.clear();
        cleared.countDown();
        child.join(5000L);
        assertEquals("live", before.get().getReturnValue());
        assertNull(after.get());
        assertNull(MockReplyRuleRegistry.decide("com.example.Svc", "call", new Object[0], String.class));
        assertFalse(MockReplyRuleRegistry.isScriptMode());
        assertFalse(JmMockAgent.isScriptMode());
    }

    @Test
    void scriptModeConvertsJsonToDeclaredReturnType() throws Exception {
        MockReplyRuleRegistry.installScriptMode("7");
        MockDecision integerDecision = MockReplyRuleRegistry.decideAny(
                "com.example.Svc", "answer", Integer.TYPE, getClass().getClassLoader());
        assertNotNull(integerDecision);
        assertNull(integerDecision.getThrowable());
        assertInstanceOf(Integer.class, integerDecision.getReturnValue());
        assertEquals(7, ((Integer) integerDecision.getReturnValue()).intValue());

        MockReplyRuleRegistry.clear();
        MockReplyRuleRegistry.installScriptMode("{\"n\":3}");
        MockDecision beanDecision = MockReplyRuleRegistry.decideAny(
                "com.example.Svc", "box", SampleBox.class, getClass().getClassLoader());
        assertNotNull(beanDecision);
        assertInstanceOf(SampleBox.class, beanDecision.getReturnValue());
        assertEquals(3, ((SampleBox) beanDecision.getReturnValue()).n);
    }

    @Test
    void throwPathUsesOfficialCreateThrowable() {
        MockReplyRuleRegistry.install(Collections.singletonList(envelope(
                "com.example.Svc",
                "boom",
                "['action':'throw', 'className':'java.lang.IllegalStateException', 'message':'boom']")));
        MockDecision decision = MockReplyRuleRegistry.decide("com.example.Svc", "boom", new Object[0], String.class);
        assertNotNull(decision);
        assertInstanceOf(IllegalStateException.class, decision.getThrowable());
        assertEquals("boom", decision.getThrowable().getMessage());
        Throwable official = MockRuntime.createThrowable(
                new ThrowSpec("java.lang.IllegalStateException", "boom"), getClass().getClassLoader());
        assertInstanceOf(IllegalStateException.class, official);
        assertEquals("boom", official.getMessage());
    }

    @Test
    void unmatchedThreadIsDeniedWhileScriptModeIsOn() throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch go = new CountDownLatch(1);
        final AtomicReference<MockDecision> decision = new AtomicReference<MockDecision>();
        Thread outsider = new Thread(new Runnable() {
            @Override
            public void run() {
                started.countDown();
                try {
                    go.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                decision.set(MockReplyRuleRegistry.decideAny(
                        "com.example.Svc", "answer", Integer.TYPE, getClass().getClassLoader()));
            }
        }, "mock-reply-outsider");
        outsider.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        MockReplyRuleRegistry.installScriptMode("7");
        go.countDown();
        outsider.join(5000L);
        assertNotNull(decision.get());
        assertNotNull(decision.get().getThrowable());
        assertTrue(decision.get().getThrowable().getMessage().contains("未持有 mock 返回值"));
    }

    private static Map<String, Object> envelope(String className, String method, String script) {
        Map<String, Object> raw = new LinkedHashMap<String, Object>();
        raw.put("className", className);
        raw.put("method", method);
        raw.put("script", script);
        return raw;
    }

    public static final class SampleBox {
        public int n;
    }
}
