package io.jrunmock;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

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

    @Test
    void supportsAndOrCompositionWithAndBindingTighter() {
        Object[] args = new Object[]{1, "x", 2};
        assertTrue(WhenMatcher.isSupported("args[0] == 1 && args[1] == 'x'"));
        assertTrue(WhenMatcher.matches("args[0] == 1 && args[1] == 'x'", args));
        assertFalse(WhenMatcher.matches("args[0] == 1 && args[1] == 'y'", args));
        assertTrue(WhenMatcher.matches("args[0] == 0 || args[1] == 'x'", args));
        assertTrue(WhenMatcher.matches("args[0] == 0 || args[1] == 'x' && args[2] == 2", args));
        assertFalse(WhenMatcher.matches("args[0] == 0 || args[1] == 'y' && args[2] == 2", args));
        assertTrue(WhenMatcher.matches("(args[0] == 0 || args[1] == 'x') && args[2] == 2", args));
        assertFalse(WhenMatcher.isSupported("args[0] != 1 && args[1] == 'x'"));
    }

    static final class Probe {
        private final String channel;

        Probe(String channel) {
            this.channel = channel;
        }

        public String getChannel() {
            return channel;
        }
    }

    static class ParentProbe {
        private final String channel;

        ParentProbe(String channel) {
            this.channel = channel;
        }
    }

    static final class ChildProbe extends ParentProbe {
        ChildProbe(String channel) {
            super(channel);
        }
    }

    static final class FlagProbe {
        public boolean isActive() {
            return true;
        }
    }

    @Test
    void readsInheritedFieldsAndBooleanIsGetters() {
        assertTrue(WhenMatcher.matches("instance.channel == 'orders'", new Object[0], new ChildProbe("orders")));
        assertFalse(WhenMatcher.matches("instance.channel == 'billing'", new Object[0], new ChildProbe("orders")));
        assertTrue(WhenMatcher.matches("instance.active == true", new Object[0], new FlagProbe()));
    }

    @Test
    void composesInstanceAtomsWithArgs() {
        Probe probe = new Probe("orders");
        assertTrue(WhenMatcher.matches("instance.channel == 'orders' && args[0] == 1", new Object[]{1}, probe));
        assertFalse(WhenMatcher.matches("instance.channel == 'orders' && args[0] == 2", new Object[]{1}, probe));
    }

    @Test
    void whenAllAndWhenAnyAreConjoinedWithWhen() {
        MockRule both = rule("args[0] == 1", Arrays.asList("args[1] == 'x'"), Arrays.asList("args[2] == 2", "args[2] == 3"));
        assertTrue(WhenMatcher.matches(both, new Object[]{1, "x", 2}, null));
        assertTrue(WhenMatcher.matches(both, new Object[]{1, "x", 3}, null));
        assertFalse(WhenMatcher.matches(both, new Object[]{1, "x", 4}, null));
        assertFalse(WhenMatcher.matches(both, new Object[]{0, "x", 2}, null));
        assertFalse(WhenMatcher.matches(both, new Object[]{1, "y", 2}, null));

        MockRule emptyAny = rule("", Collections.singletonList("args[0] == 1"), Collections.<String>emptyList());
        assertTrue(WhenMatcher.matches(emptyAny, new Object[]{1}, null));
        assertFalse(WhenMatcher.matches(emptyAny, new Object[]{2}, null));
    }

    private static MockRule rule(String when, java.util.List<String> whenAll, java.util.List<String> whenAny) {
        return new MockRule(
                "r",
                "A",
                "m",
                Collections.<String>emptyList(),
                when,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                true,
                0,
                MockRule.UNLIMITED_MAX_HITS,
                whenAll,
                whenAny);
    }
}
