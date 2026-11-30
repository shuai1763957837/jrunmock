package io.jrunmock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Mock 模式下单次调用期间的本地规则表，由 {@code /invoke-saturn-job} 的 {@code mockReply} 逐次装载。
 * 拦到的方法用这些规则作答，没拦到的照旧走原逻辑；空表即整体放行。
 * <p>两种形态：
 * <ul>
 *   <li>规则列表（envelope）：按 className + method 命中；</li>
 *   <li>纯 JSON：该会话内实例方法按目标类型现造对象（见 {@link FakeValueFactory}）。</li>
 * </ul>
 * 规则挂在可继承的线程局部变量上，下游新建线程会继承同一张表。{@code clear()} 会关闭这份表，
 * 已继承的子线程后续调用不再命中。JVM {@code SCRIPT_MODE} 打开期间，未继承会话的线程走
 * {@link LocalRules#DENY}，拒绝执行原方法。
 */
public final class MockReplyRuleRegistry {
    private static final InheritableThreadLocal<LocalRules> LOCAL = new InheritableThreadLocal<LocalRules>();
    /** 当前线程正在作答的对象，envelope 脚本可通过 self 引用（若调用方设置）。 */
    private static final InheritableThreadLocal<Object> CURRENT_TARGET = new InheritableThreadLocal<Object>();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private MockReplyRuleRegistry() {
    }

    /**
     * 装载本次调用的本地规则。
     *
     * @param rawRules {@code [{"className","method","parameterTypes","script","timeoutMs","onTimeout"}]}
     */
    public static void install(List<Map<String, Object>> rawRules) {
        List<MockRule> rules = new ArrayList<MockRule>();
        LocalRules local = new LocalRules();
        int index = 0;
        for (Map<String, Object> raw : rawRules) {
            if (raw == null) {
                continue;
            }
            String className = nonEmpty(str(raw.get("className")));
            String script = nonEmpty(str(raw.get("script")));
            if (className == null || script == null) {
                throw new IllegalArgumentException("mockReply[" + index + "] requires className and script");
            }
            String id = firstNonNull(nonEmpty(str(raw.get("id"))), "mockReply-" + index);
            List<String> parameterTypes = new ArrayList<String>();
            Object rawTypes = raw.get("parameterTypes");
            if (rawTypes instanceof List) {
                for (Object type : (List<?>) rawTypes) {
                    if (type != null) {
                        parameterTypes.add(type.toString());
                    }
                }
            }
            String when = raw.get("when") == null ? "" : String.valueOf(raw.get("when"));
            MockRule rule = new MockRule(id, className, nonEmpty(str(raw.get("method"))), parameterTypes, when,
                    null, null,
                    new MockScriptSpec(script, asInt(raw.get("timeoutMs")), nonEmpty(str(raw.get("onTimeout"))), null),
                    true, 100, MockRule.UNLIMITED_MAX_HITS);
            rules.add(rule);
            index++;
        }
        local.rules = Collections.unmodifiableList(rules);
        LOCAL.set(local);
        FakeValueFactory.reset();
    }

    /** 纯 JSON 返回体：会话内实例方法按目标类型造这份值；模型带类名时按类名 + 方法名命中。 */
    public static void installScriptMode(String jsonValue) throws Exception {
        JsonNode node = MAPPER.readTree(jsonValue);
        String className = node.isObject() ? text(node, "className") : null;
        String method = node.isObject() ? text(node, "method") : null;
        JsonNode reply = node.isObject() && node.has("reply") ? node.get("reply") : node;
        if (className != null) {
            MockScriptSpec spec = new MockScriptSpec("['action':'return', 'value':" + reply.toString() + "];",
                    30000, "throw", null);
            List<MockRule> rules = Collections.<MockRule>singletonList(new MockRule("mockReply-script-mode",
                    className, method, Collections.<String>emptyList(), "", null, null, spec, true, 100,
                    MockRule.UNLIMITED_MAX_HITS));
            LocalRules scoped = new LocalRules();
            scoped.rules = rules;
            LOCAL.set(scoped);
            FakeValueFactory.reset();
            return;
        }
        LocalRules local = new LocalRules();
        local.scriptMode = true;
        local.jsonValue = reply.toString();
        LOCAL.set(local);
        FakeValueFactory.reset();
        JrunmockAgent.setScriptMode(true);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    static boolean isScriptMode() {
        LocalRules local = current();
        return local != null && local.scriptMode;
    }

    /** 纯 JSON 会话：当前线程有 scriptMode，或 JVM SCRIPT_MODE 仍开着（未继承的线程走 DENY）。 */
    static boolean shouldDecideAny() {
        return isScriptMode() || JrunmockAgent.isScriptMode();
    }

    /** 是否有规则覆盖到该类；没覆盖到的方法放行原逻辑。 */
    static boolean allows(String className) {
        LocalRules local = current();
        if (local == null) {
            return true;
        }
        for (MockRule rule : local.rules) {
            if (rule.getClassName() != null && rule.getClassName().equals(className)) {
                return true;
            }
        }
        return false;
    }

    public static void clear() {
        clearLocals();
        JrunmockAgent.setScriptMode(false);
    }

    static void clearLocals() {
        LocalRules local = LOCAL.get();
        if (local != null && local != LocalRules.DENY) {
            local.closed = true;
        }
        LOCAL.remove();
        CURRENT_TARGET.remove();
    }

    public static Map<String, Object> snapshot() {
        LocalRules local = current();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("scriptMode", local != null && local.scriptMode);
        List<String> ids = new ArrayList<String>();
        if (local != null) {
            for (MockRule rule : local.rules) {
                ids.add(rule.getId());
            }
        }
        out.put("ruleIds", ids);
        return out;
    }

    /** envelope 命中后的作答入口（由 {@link ScopedMockInterceptor} 调用）；返回 {@code null} 即放行原方法。 */
    static MockDecision decide(String className, String method, Object[] args, Type returnType) {
        LocalRules local = current();
        if (local == null) {
            return null;
        }
        if (local == LocalRules.DENY) {
            return deny(className, method);
        }
        for (MockRule rule : local.rules) {
            if (rule.getClassName() == null || !rule.getClassName().equals(className)
                    || !matchesMethod(rule.getMethod(), method) || !WhenMatcher.matches(rule.getWhen(), args, null)) {
                continue;
            }
            return evaluate(rule, className, method, args, returnType);
        }
        return null;
    }

    /** 纯 JSON 模式：按真实返回类型造值；返回 {@code null} 表示这条线程不该被拦。 */
    static MockDecision decideAny(String className, String method, Type returnType, ClassLoader classLoader) {
        LocalRules local = current();
        if (local == null) {
            if (JrunmockAgent.isScriptMode()) {
                local = LocalRules.DENY;
            } else {
                return null;
            }
        }
        if (local == LocalRules.DENY) {
            return deny(className, method);
        }
        MockRule rule = new MockRule("mockReply", className, method, Collections.<String>emptyList(), "", null, null,
                null, true, 100, MockRule.UNLIMITED_MAX_HITS);
        try {
            Object value = FakeValueFactory.convert(returnType, local.jsonValue, classLoader);
            return new MockDecision(rule, value, null);
        } catch (Exception e) {
            return new MockDecision(rule, null,
                    new IllegalStateException("mockReply 无法按返回类型 " + returnType + " 造值: " + e.getMessage(), e));
        }
    }

    private static LocalRules current() {
        LocalRules local = LOCAL.get();
        if (local == null) {
            return null;
        }
        if (local.closed) {
            LOCAL.remove();
            CURRENT_TARGET.remove();
            return null;
        }
        return local;
    }

    private static MockDecision deny(String className, String method) {
        return new MockDecision(null, null, new IllegalStateException("jmock mockReply: " + className + "#" + method
                + " 由非 mock 线程发起，未持有 mock 返回值，已拒绝执行"));
    }

    private static boolean matchesMethod(String ruleMethod, String method) {
        return ruleMethod == null || "*".equals(ruleMethod) || ruleMethod.equals(method);
    }

    private static MockDecision evaluate(MockRule rule, String className, String method, Object[] args, Type returnType) {
        try {
            MockScriptDecision decision = MockScriptEvaluator.evaluate(rule.getScript(), rule.getId(), className,
                    method, new String[0], args, typeName(returnType), 1L);
            if (decision == null || decision.isContinue()) {
                return null;
            }
            if (decision.isTimeout()) {
                return new MockDecision(rule, null, new MockScriptTimeoutException("mockReply script-timeout rule="
                        + rule.getId()));
            }
            if (decision.isThrow()) {
                return new MockDecision(rule, null, MockRuntime.createThrowable(decision.getThrowSpec(),
                        Thread.currentThread().getContextClassLoader()));
            }
            Object value = decision.getValue();
            if (value instanceof JsonNode) {
                value = FakeValueFactory.convert(returnType, ((JsonNode) value).toString(),
                        Thread.currentThread().getContextClassLoader());
            }
            return new MockDecision(rule, value, null);
        } catch (RuntimeException e) {
            return new MockDecision(rule, null, e);
        } catch (Exception e) {
            return new MockDecision(rule, null, new IllegalStateException("mockReply rule " + rule.getId()
                    + " failed: " + e, e));
        }
    }

    private static String typeName(Type type) {
        return type == null ? Void.TYPE.getName() : type instanceof Class ? ((Class<?>) type).getName() : type.toString();
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String nonEmpty(String value) {
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }

    private static int asInt(Object value) {
        return value instanceof Number ? ((Number) value).intValue() : 0;
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }

    /**
     * 当前线程的规则表。{@code DENY} 表示 JVM 已进入 SCRIPT_MODE，但该线程没有继承到会话规则。
     * {@code closed} 为 true 时会话已结束，继承到这份表的子线程不再作答。
     */
    private static final class LocalRules {
        private static final LocalRules DENY = new LocalRules();
        private List<MockRule> rules = Collections.emptyList();
        private boolean scriptMode;
        private String jsonValue;
        private volatile boolean closed;
    }
}
