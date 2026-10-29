package com.vip.jmock.mock;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WhenMatcherTest {
    @Test
    void supportsDefaultTrueAndLiteralEquality() {
        assertTrue(WhenMatcher.matches("", new Object[0]));
        assertTrue(WhenMatcher.matches("true", new Object[0]));
        assertTrue(WhenMatcher.matches("args[0] == 'abc'", new Object[]{"abc"}));
        assertTrue(WhenMatcher.matches("args[1] == 42", new Object[]{"x", 42}));
        assertTrue(WhenMatcher.matches("args[0] == null", new Object[]{null}));
    }

    @Test
    void rejectsUnsupportedOrNonMatchingExpressions() {
        assertFalse(WhenMatcher.isSupported("args[0] != 1"));
        assertFalse(WhenMatcher.matches("args[2] == 1", new Object[]{1}));
        assertFalse(WhenMatcher.matches("args[0] == 'abc'", new Object[]{"def"}));
    }
}
