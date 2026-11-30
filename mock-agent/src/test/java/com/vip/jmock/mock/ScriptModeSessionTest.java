package com.vip.jmock.mock;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScriptModeSessionTest {
    @AfterEach
    void tearDown() {
        MockReplyRuleRegistry.clear();
    }

    @Test
    void clearClosesAgentScriptMode() {
        JmMockAgent.setScriptMode(true);
        assertTrue(JmMockAgent.isScriptMode());
        MockReplyRuleRegistry.clear();
        assertFalse(JmMockAgent.isScriptMode());
    }
}
