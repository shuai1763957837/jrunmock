package io.jrunmock;

import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForwardTransformMatchTest {
    @Test
    void nameMatcherAcceptsClassNameBoundForwardWithoutDomain() {
        MockRule rule = new MockRule(
                "class-forward",
                "com.vip.ptp.vms.TagProductImportProducer",
                "publish",
                Collections.singletonList("com.vip.ptp.vms.type.TagProductImportMessage"),
                "",
                null,
                null,
                null,
                null,
                new ForwardSpec("127.0.0.1", 18900, 10000, "fallback", "bean", "invoke", null, null),
                null,
                null,
                true,
                100,
                MockRule.UNLIMITED_MAX_HITS);
        assertTrue(JrunmockAgent.shouldTransform("com.vip.ptp.vms.TagProductImportProducer", Collections.singletonList(rule)));
        assertFalse(JrunmockAgent.shouldTransform("com.vip.other.Service", Collections.singletonList(rule)));
    }

    @Test
    void nameMatcherSkipsDisabledRules() {
        MockRule enabled = new MockRule("on", "com.example.A", "m", Collections.<String>emptyList(), "",
                null, null, true, 0);
        MockRule disabled = enabled.withEnabled(false);
        assertTrue(JrunmockAgent.shouldTransform("com.example.A", Collections.singletonList(enabled)));
        assertFalse(JrunmockAgent.shouldTransform("com.example.A", Collections.singletonList(disabled)));
    }

    @Test
    void nameMatcherDoesNotApplyDomainHeuristicsWithoutPlugin() {
        MockRule rule = new MockRule(
                "osp",
                null,
                null,
                Collections.<String>emptyList(),
                "",
                null,
                null,
                null,
                "osp-order.vip.vip.com",
                new ForwardSpec("127.0.0.1", 9090, 10000, "fallback", "bean", null),
                null,
                null,
                true,
                100,
                MockRule.UNLIMITED_MAX_HITS);
        // Domain heuristics live in jrunmock-plugin-vip; core must not silently match them.
        assertFalse(JrunmockAgent.shouldTransform("com.vip.order.OrderClient", Collections.singletonList(rule)));
        assertFalse(JrunmockAgent.shouldTransform("java.net.HttpClient", Collections.singletonList(rule)));
        assertFalse(JrunmockAgent.shouldTransform("com.example.PlainService", Collections.singletonList(rule)));
    }
}
