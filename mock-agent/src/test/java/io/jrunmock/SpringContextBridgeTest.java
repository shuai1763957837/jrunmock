package io.jrunmock;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests run in declaration order because the bridge holds JVM-wide static state:
 * gate checks must observe the pre-capture state, then capture flips it off.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SpringContextBridgeTest {

    @BeforeAll
    static void resetBridge() {
        SpringContextBridge.clearForTesting();
    }

    @Test
    @Order(1)
    void captureGate_initiallyEnabled() {
        assertTrue(SpringContextBridge.isCaptureEnabled());
        assertFalse(SpringContextBridge.isAvailable());
    }

    @Test
    @Order(2)
    void setIfAbsent_rejectsNullAndKeepsGate() {
        SpringContextBridge.setIfAbsent(null);
        assertFalse(SpringContextBridge.isAvailable());
        assertTrue(SpringContextBridge.isCaptureEnabled());
    }

    @Test
    @Order(3)
    void setIfAbsent_firstWriterWinsAndFlipsGate() {
        Object first = new Object();
        SpringContextBridge.setIfAbsent(first);
        assertEquals(first, SpringContextBridge.get());
        assertFalse(SpringContextBridge.isCaptureEnabled());

        // later writers are ignored
        Object second = new Object();
        SpringContextBridge.setIfAbsent(second);
        assertEquals(first, SpringContextBridge.get());
    }

    @Test
    @Order(4)
    void explicitSet_overridesValue() {
        Object explicit = new Object();
        SpringContextBridge.set(explicit);
        assertEquals(explicit, SpringContextBridge.get());
        assertTrue(SpringContextBridge.isAvailable());
    }
}
