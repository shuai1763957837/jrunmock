package io.jrunmock;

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
        JrunmockAgent.setScriptMode(true);
        assertTrue(JrunmockAgent.isScriptMode());
        MockReplyRuleRegistry.clear();
        assertFalse(JrunmockAgent.isScriptMode());
    }
}
