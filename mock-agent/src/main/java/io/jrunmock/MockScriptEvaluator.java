package io.jrunmock;

import org.mvel2.MVEL;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Evaluates MVEL mock scripts on a shared thread pool (not a single thread).
 * Expressions are compiled once and cached. Timeout never silently falls through --
 * {@link MockRuntime} decides throw / return / fallback from {@link MockScriptSpec#getOnTimeout()}.
 */
public final class MockScriptEvaluator {
    private static final int DEFAULT_POOL_SIZE = defaultPoolSize();
    private static final AtomicInteger POOL_SIZE = new AtomicInteger(DEFAULT_POOL_SIZE);
    private static volatile ExecutorService EXECUTOR = newPool(DEFAULT_POOL_SIZE);
    private static final ConcurrentHashMap<String, Serializable> COMPILED = new ConcurrentHashMap<String, Serializable>();

    private MockScriptEvaluator() {
    }

    private static int defaultPoolSize() {
        int cores = Runtime.getRuntime().availableProcessors();
        int sized = Math.max(8, cores * 2);
        return Math.min(64, sized);
    }

    private static ExecutorService newPool(int size) {
        int n = size > 0 ? size : defaultPoolSize();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                n,
                n,
                60L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<Runnable>(),
                new DaemonThreadFactory("jm-mock-mvel"),
                new ThreadPoolExecutor.CallerRunsPolicy());
        pool.allowCoreThreadTimeOut(true);
        System.err.println("[jrunmock-agent] [script-pool] size=" + n
                + " (override with agent arg scriptPoolSize=N or -Djrunmock.script.poolSize=N or -Djmock.script.poolSize=N)");
        return pool;
    }

    /**
     * Configure pool size before first evaluate, or replace the pool when attach re-runs install.
     * Safe to call multiple times; in-flight tasks on the old pool are interrupted via shutdownNow.
     */
    public static synchronized void configurePoolSize(int size) {
        int n = size > 0 ? size : defaultPoolSize();
        if (n == POOL_SIZE.get() && EXECUTOR != null && !EXECUTOR.isShutdown()) {
            return;
        }
        ExecutorService previous = EXECUTOR;
        EXECUTOR = newPool(n);
        POOL_SIZE.set(n);
        if (previous != null) {
            previous.shutdownNow();
        }
    }

    static int poolSize() {
        return POOL_SIZE.get();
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
        return evaluate(script, ruleId, className, method, argTypes, args, returnType, hit, null);
    }

    public static MockScriptDecision evaluate(
            MockScriptSpec script,
            String ruleId,
            String className,
            String method,
            String[] argTypes,
            Object[] args,
            String returnType,
            long hit,
            Object instance) {
        final Map<String, Object> variables = new LinkedHashMap<String, Object>();
        variables.put("ruleId", ruleId);
        variables.put("className", className);
        variables.put("method", method);
        variables.put("argTypes", argTypes == null ? new String[0] : argTypes);
        variables.put("args", args == null ? new Object[0] : args);
        variables.put("returnType", returnType == null ? "" : returnType);
        variables.put("hit", hit);
        variables.put("instance", instance);
        variables.put("self", instance);

        final Serializable compiled = compile(script.getMvel());
        final long submittedAt = System.nanoTime();
        Future<Object> future = EXECUTOR.submit(new Callable<Object>() {
            @Override
            public Object call() {
                return MVEL.executeExpression(compiled, variables);
            }
        });

        int timeoutMs = script.getTimeoutMs();
        Object result;
        try {
            result = future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            long waitedMs = (System.nanoTime() - submittedAt) / 1000000L;
            String msg = "MVEL timed out after " + timeoutMs + "ms (waited~" + waitedMs
                    + "ms, poolSize=" + POOL_SIZE.get() + ") for rule " + ruleId
                    + " -- original method will NOT run unless onTimeout=fallback";
            System.err.println("[jrunmock-agent] [script-timeout] " + msg);
            JrunmockAgent.debug(msg);
            return MockScriptDecision.timeout();
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            String msg = "MVEL interrupted for rule " + ruleId;
            System.err.println("[jrunmock-agent] [script-timeout] " + msg);
            JrunmockAgent.debug(msg);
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

    private static Serializable compile(String mvel) {
        Serializable existing = COMPILED.get(mvel);
        if (existing != null) {
            return existing;
        }
        Serializable compiled = MVEL.compileExpression(mvel);
        Serializable raced = COMPILED.putIfAbsent(mvel, compiled);
        return raced != null ? raced : compiled;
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

    static synchronized void shutdown() {
        COMPILED.clear();
        ExecutorService exec = EXECUTOR;
        if (exec != null && !exec.isShutdown()) {
            exec.shutdownNow();
        }
    }
}
