package com.vip.jmock.mock;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForwardExceptionTest {

    @Test
    void constructorSetsExceptionClassAndMessage() {
        ForwardException ex = new ForwardException("java.lang.IllegalStateException", "boom");

        assertEquals("java.lang.IllegalStateException", ex.getExceptionClass());
        assertTrue(ex.getMessage().contains("boom"));
    }

    @Test
    void exceptionClassIsPropagated() {
        ForwardException ex = new ForwardException("com.acme.BusinessException", "error detail");

        assertEquals("com.acme.BusinessException", ex.getExceptionClass());
    }
}
