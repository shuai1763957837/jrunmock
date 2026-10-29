package com.vip.jmock.mock;

import java.lang.reflect.Field;

/**
 * ByteBuddy advice that passively captures the Spring {@code ApplicationContext} inside
 * the target JVM. Woven by {@code JmMockAgent.installSpringContextCapture} onto:
 *
 * <ul>
 *   <li>{@code org.springframework.context.AbstractApplicationContext#getBean*} —
 *       {@code @Advice.This} is the context itself (primary path: any bean resolution
 *       after attach captures it)</li>
 *   <li>{@code org.springframework.web.servlet.FrameworkServlet#processRequest} —
 *       reflection-reads the {@code webApplicationContext} field (deterministic trigger
 *       for web apps: the next HTTP request captures it)</li>
 * </ul>
 *
 * <p>This class must not import Spring types (advice is inlined into the host class).
 * Every failure path is swallowed: capture is best-effort and must never break the host.
 */
public final class SpringContextCaptureAdvice {
    private SpringContextCaptureAdvice() {
    }

    /**
     * Entry for {@code AbstractApplicationContext#getBean*} — {@code self} is the context.
     */
    public static void captureFromContext(Object self) {
        try {
            if (self != null && SpringContextBridge.isCaptureEnabled()) {
                SpringContextBridge.setIfAbsent(self);
            }
        } catch (Throwable ignored) {
            // Never break the host application.
        }
    }

    /**
     * Entry for {@code FrameworkServlet#processRequest} — the context sits in the
     * {@code webApplicationContext} field of the servlet.
     */
    public static void captureFromServlet(Object self) {
        try {
            if (self == null || !SpringContextBridge.isCaptureEnabled()) {
                return;
            }
            Object context = readField(self, "webApplicationContext");
            if (context != null) {
                SpringContextBridge.setIfAbsent(context);
            }
        } catch (Throwable ignored) {
            // Never break the host application.
        }
    }

    private static Object readField(Object target, String fieldName) {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(fieldName);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }
}
