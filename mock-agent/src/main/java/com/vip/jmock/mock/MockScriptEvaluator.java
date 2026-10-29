package com.vip.jmock.mock;

import org.mvel2.MVEL;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class MockScriptEvaluator {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(
            new DaemonThreadFactory("jm-mock-mvel"));

    private MockScriptEvaluator() {
    }

    public static MockScriptDecision evaluate(
            MockScriptSpec script,
            String ruleId,
            String className,
            String method,
            String[] argTypes,
            Object[] args,
            String returnType,
            long hit) {
        final Map<String, Object> variables = new LinkedHashMap<String, Object>();
        variables.put("ruleId", ruleId);
        variables.put("className", className);
        variables.put("method", method);
        variables.put("argTypes", argTypes == null ? new String[0] : argTypes);
        variables.put("args", args == null ? new Object[0] : args);
        variables.put("returnType", returnType == null ? "" : returnType);
        variables.put("hit", hit);

        Future<Object> future = EXECUTOR.submit(new Callable<Object>() {
            @Override
            public Object call() {
                return MVEL.eval(script.getMvel(), variables);
            }
        });

        int timeoutMs = script.getTimeoutMs();
        Object result;
        try {
            result = future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            JmMockAgent.debug("MVEL evaluation timed out after " + timeoutMs + "ms for rule " + ruleId);
            return MockScriptDecision.timeout();
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            JmMockAgent.debug("MVEL evaluation interrupted for rule " + ruleId);
            return MockScriptDecision.timeout();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            throw new RuntimeException("MVEL evaluation failed for " + ruleId, cause);
        }

        return parseDecision(result, ruleId);
    }

    @SuppressWarnings("unchecked")
    private static MockScriptDecision parseDecision(Object result, String ruleId) {
        if (result instanceof MockScriptDecision) {
            return (MockScriptDecision) result;
        }
        if (!(result instanceof Map)) {
            throw new IllegalArgumentException("script must return a decision map for " + ruleId);
        }
        Map<Object, Object> decision = (Map<Object, Object>) result;
        String action = text(decision.get("action"));
        if ("continue".equals(action)) {
            return MockScriptDecision.continueOriginal();
        }
        if ("return".equals(action)) {
            return MockScriptDecision.returnValue(decision.get("value"));
        }
        if ("throw".equals(action)) {
            String className = text(decision.get("className"));
            if (className == null || className.trim().isEmpty()) {
                throw new IllegalArgumentException("script throw decision requires className for " + ruleId);
            }
            return MockScriptDecision.throwValue(className, text(decision.get("message")));
        }
        throw new IllegalArgumentException("unsupported script action for " + ruleId + ": " + action);
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    static void shutdown() {
        EXECUTOR.shutdownNow();
    }
}
