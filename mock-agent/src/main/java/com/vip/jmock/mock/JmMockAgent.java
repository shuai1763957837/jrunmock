package com.vip.jmock.mock;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.utility.JavaModule;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static net.bytebuddy.matcher.ElementMatchers.isMethod;
import static net.bytebuddy.matcher.ElementMatchers.isSynthetic;
import static net.bytebuddy.matcher.ElementMatchers.is;
import static net.bytebuddy.matcher.ElementMatchers.nameStartsWith;
import static net.bytebuddy.matcher.ElementMatchers.not;
import static net.bytebuddy.matcher.ElementMatchers.returns;
import static net.bytebuddy.matcher.ElementMatchers.nameMatches;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.nameContains;

public final class JmMockAgent {
    private static final Object LOCK = new Object();
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final RuleRegistry REGISTRY = new RuleRegistry();
    private static final MockMetrics METRICS = new MockMetrics();
    private static final TypeMatchCache TYPE_MATCH_CACHE = new TypeMatchCache();
    private static final ProviderRegistry PROVIDER_REGISTRY = new ProviderRegistry();
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static volatile MockRuntime runtime;
    private static volatile MockHttpServer httpServer;
    private static volatile Instrumentation activeInstrumentation;
    private static volatile boolean debug;

    private JmMockAgent() {
    }

    // ── CGLIB proxy helpers ──────────────────────────────────────

    static boolean isCglibProxy(String className) {
        return className.contains("$$EnhancerBySpringCGLIB$$");
    }

    static String cglibOriginalName(String className) {
        int idx = className.indexOf("$$EnhancerBySpringCGLIB$$");
        return idx > 0 ? className.substring(0, idx) : className;
    }

    static Class<?> findCglibProxy(Instrumentation inst, String originalName) {
        for (Class<?> loaded : inst.getAllLoadedClasses()) {
            if (loaded != null && isCglibProxy(loaded.getName())
                    && cglibOriginalName(loaded.getName()).equals(originalName)) {
                return loaded;
            }
        }
        return null;
    }

    private static boolean isJdk8OrLower() {
        String v = System.getProperty("java.version", "");
        return v.startsWith("1.8") || v.startsWith("1.7") || v.startsWith("1.6");
    }

    public static void premain(String args, Instrumentation instrumentation) {
        install(args, instrumentation);
    }

    public static void agentmain(String args, Instrumentation instrumentation) {
        install(args, instrumentation);
    }

    public static MockRuntime runtime() {
        return runtime;
    }

    static TypeMatchCache typeMatchCache() {
        return TYPE_MATCH_CACHE;
    }

    public static ProviderRegistry providerRegistry() {
        return PROVIDER_REGISTRY;
    }

    static void debug(String message) {
        if (debug) {
            System.err.println("[jmock-agent] " + message);
        }
    }

    /** Always-visible phase log — unconditional stderr output so operator sees progress even without --debug. */
    private static void logPhase(String phase, String detail) {
        System.err.println("[jmock-agent] [" + phase + "] " + detail);
    }

    private static String stackTraceOf(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString().trim();
    }

    static RetransformResult retransformActiveRules() {
        Instrumentation instrumentation = activeInstrumentation;
        if (instrumentation == null || !instrumentation.isRetransformClassesSupported()) {
            return new RetransformResult(0, 0, 0, 0, new ArrayList<String>());
        }
        int retransformed = 0;
        int skipped = 0;
        int failed = 0;
        int proxyRetransformed = 0;
        List<String> failedClasses = new ArrayList<String>();
        for (Class<?> loaded : instrumentation.getAllLoadedClasses()) {
            if (loaded == null || loaded.isArray() || loaded.isPrimitive()) {
                continue;
            }
            if (!instrumentation.isModifiableClass(loaded)) {
                continue;
            }
            boolean should;
            try {
                should = shouldTransform(loaded);
            } catch (Exception e) {
                skipped++;
                continue;
            }
            if (!should) {
                continue;
            }
            try {
                instrumentation.retransformClasses(loaded);
                retransformed++;
            } catch (Throwable e) {
                failed++;
                failedClasses.add(loaded.getName());
                debug("failed to retransform " + loaded.getName() + ": " + e.getMessage());
                // ── JDK 8 CGLIB fallback: retransform the proxy class instead ──
                if (isJdk8OrLower() && !isCglibProxy(loaded.getName())) {
                    Class<?> proxy = findCglibProxy(instrumentation, loaded.getName());
                    if (proxy != null) {
                        try {
                            instrumentation.retransformClasses(proxy);
                            proxyRetransformed++;
                            debug("retransformed CGLIB proxy " + proxy.getName()
                                    + " as fallback for " + loaded.getName());
                        } catch (Throwable pe) {
                            debug("proxy retransform also failed for " + proxy.getName()
                                    + ": " + pe.getMessage());
                        }
                    }
                }
            }
        }
        // ── JDK 8 proactive scan: ensure CGLIB proxies for rule-matched classes are also retransformed ──
        // Even when parent retransform "succeeds", external callers invoke the proxy override,
        // so the proxy must also carry the advice.
        if (isJdk8OrLower()) {
            for (Class<?> loaded : instrumentation.getAllLoadedClasses()) {
                if (loaded == null || !isCglibProxy(loaded.getName())) {
                    continue;
                }
                if (!instrumentation.isModifiableClass(loaded)) {
                    continue;
                }
                String origName = cglibOriginalName(loaded.getName());
                if (!shouldTransformByOriginalName(origName)) {
                    continue;
                }
                try {
                    instrumentation.retransformClasses(loaded);
                    proxyRetransformed++;
                } catch (Throwable e) {
                    failedClasses.add(loaded.getName());
                    debug("proactive proxy retransform failed for " + loaded.getName()
                            + ": " + e.getMessage());
                }
            }
        }
        if (retransformed > 0 || failed > 0 || proxyRetransformed > 0) {
            logPhase("retransform", "retransformed=" + retransformed
                    + " skipped=" + skipped + " failed=" + failed
                    + " proxyRetransformed=" + proxyRetransformed);
        }
        return new RetransformResult(retransformed, skipped, failed, proxyRetransformed, failedClasses);
    }

    private static void install(String rawArgs, Instrumentation instrumentation) {
        synchronized (LOCK) {
            AgentArgs args = AgentArgs.parse(rawArgs);
            activeInstrumentation = instrumentation;
            debug = args.debug;
            logPhase("args parsed", "scriptDir=" + args.scriptDir + " port=" + args.port + " debug=" + args.debug);

            RuleLoader loader = new RuleLoader(OBJECT_MAPPER);
            StatusWriter statusWriter = new StatusWriter(OBJECT_MAPPER, args.statusFile);

            // Phase 1: Load rules — failure does not block agent startup
            try {
                RuleLoadResult initial = loader.load(args.scriptDir);
                if (initial.isValid()) {
                    REGISTRY.replace(initial.getRules());
                    METRICS.retainRuleIds(REGISTRY.ruleIds());
                } else {
                    statusWriter.write("running_with_rule_errors", args.port, REGISTRY.list().size(), "initial rule load failed");
                    debug("initial rule load failed: " + initial.getErrors().size());
                }
                logPhase("rules loaded", REGISTRY.list().size() + " rules");
            } catch (Exception e) {
                logPhase("rules FAILED", stackTraceOf(e));
            }

            // Phase 1b: Wire TypeMatchCache into registry so matchesForward() can look up resolved domains
            REGISTRY.setTypeMatchCache(TYPE_MATCH_CACHE);

            runtime = new MockRuntime(REGISTRY, OBJECT_MAPPER, METRICS);

            // Phase 2: Install ByteBuddy transformer
            if (INSTALLED.compareAndSet(false, true)) {
                try {
                    installTransformer(instrumentation);
                    logPhase("transformer", "installed with RETRANSFORMATION");
                } catch (Throwable t) {
                    INSTALLED.set(false);
                    logPhase("transformer FAILED", stackTraceOf(t));
                }
                try {
                    installSpringContextCapture(instrumentation);
                    logPhase("spring-capture", "installed");
                } catch (Throwable t) {
                    logPhase("spring-capture FAILED", stackTraceOf(t));
                }
            }

            // Phase 3: Retransform already-loaded classes — non-fatal
            try {
                retransformActiveRules();
                logPhase("retransform", "done");
            } catch (Exception e) {
                logPhase("retransform FAILED", stackTraceOf(e));
            }

            // Phase 4: Start HTTP management server — fatal if this fails
            restartHttpServer(loader, args, statusWriter);
            statusWriter.write("running", httpServer.address().getPort(), REGISTRY.list().size(), "agent started");
            logPhase("agent ready", "port=" + httpServer.address().getPort());

            // Phase 5: Register shutdown hook for MVEL executor cleanup
            try {
                Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                    @Override
                    public void run() {
                        MockScriptEvaluator.shutdown();
                    }
                }, "jm-mock-shutdown-hook"));
            } catch (Exception ignored) {
                // JVM may already be shutting down
            }
        }
    }

    private static void restartHttpServer(RuleLoader loader, AgentArgs args, StatusWriter statusWriter) {
        if (httpServer != null) {
            httpServer.stop();
        }
        try {
            httpServer = new MockHttpServer(OBJECT_MAPPER, loader, REGISTRY, METRICS, args.scriptDir, args.port, statusWriter);
            httpServer.start();
        } catch (Exception e) {
            statusWriter.write("http_failed", args.port, REGISTRY.list().size(), e.getMessage());
            throw new IllegalStateException("Failed to start JMock mock HTTP server", e);
        }
    }

    private static void installTransformer(Instrumentation instrumentation) {
        new AgentBuilder.Default()
                .disableClassFormatChanges()
                .ignore(nameStartsWith("net.bytebuddy.")
                        .or(nameStartsWith("com.vip.jmock.mock."))
                        .or(nameStartsWith("com.fasterxml.jackson."))
                        .or(nameStartsWith("com.alibaba.fastjson."))
                        .or(nameStartsWith("java."))
                        .or(nameStartsWith("javax."))
                        .or(nameStartsWith("jdk."))
                        .or(nameStartsWith("sun.")))
                .type(new AgentBuilder.RawMatcher() {
                    @Override
                    public boolean matches(TypeDescription typeDescription, ClassLoader classLoader, JavaModule module, Class<?> classBeingRedefined, ProtectionDomain protectionDomain) {
                        return shouldTransform(typeDescription.getName());
                    }
                })
                .transform(new AgentBuilder.Transformer() {
                    @Override
                    public DynamicType.Builder<?> transform(DynamicType.Builder<?> builder, TypeDescription typeDescription, ClassLoader classLoader, JavaModule module, ProtectionDomain protectionDomain) {
                        String name = typeDescription.getName();
                        try {
                            Advice.WithCustomMapping adviceMapping = Advice.withCustomMapping();
                            builder = builder
                                    .visit(adviceMapping
                                            .to(MockInterceptor.class)
                                            .on(isMethod()
                                                    .and(not(isSynthetic()))
                                                    .and(not(nameStartsWith("CGLIB$")))
                                                    .and(returns(not(is(void.class))))))
                                    .visit(adviceMapping
                                            .to(VoidMockInterceptor.class)
                                            .on(isMethod()
                                                    .and(not(isSynthetic()))
                                                    .and(not(nameStartsWith("CGLIB$")))
                                                    .and(returns(is(void.class)))));
                            return builder;
                        } catch (Throwable t) {
                            logPhase("transform-ERROR", name + ": " + t.getClass().getName() + ": " + t.getMessage());
                            throw t;
                        }
                    }
                })
                .with(new AgentBuilder.Listener.Adapter() {
                    @Override
                    public void onTransformation(TypeDescription typeDescription, ClassLoader classLoader, JavaModule module, boolean loaded, DynamicType dynamicType) {
                        logPhase("transformed", typeDescription.getName() + " loaded=" + loaded);
                    }

                    @Override
                    public void onError(String typeName, ClassLoader classLoader, JavaModule module, boolean loaded, Throwable throwable) {
                        logPhase("transform-error", typeName + " loaded=" + loaded + " error=" + throwable.getMessage());
                    }
                })
                .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
                .installOn(instrumentation);
    }

    // ── Spring context passive capture ──────────────────────────────
    //
    // Separate AgentBuilder from the mock-rule transformer: matching is purely by
    // Spring framework type names and must not interact with shouldTransform().
    // Advice writes the first observed ApplicationContext into SpringContextBridge;
    // afterwards the gate flips off and the advice degrades to one volatile read.

    private static void installSpringContextCapture(Instrumentation instrumentation) {
        new AgentBuilder.Default()
                .disableClassFormatChanges()
                .with(new AgentBuilder.Listener.Adapter() {
                    @Override
                    public void onTransformation(TypeDescription typeDescription, ClassLoader classLoader, JavaModule module, boolean loaded, DynamicType dynamicType) {
                        logPhase("spring-capture transformed", typeDescription.getName() + " loaded=" + loaded);
                    }

                    @Override
                    public void onError(String typeName, ClassLoader classLoader, JavaModule module, boolean loaded, Throwable throwable) {
                        logPhase("spring-capture transform-error", typeName + " loaded=" + loaded + " error=" + throwable.getMessage());
                    }
                })
                .ignore(nameStartsWith("net.bytebuddy.")
                        .or(nameStartsWith("com.vip.jmock.mock."))
                        .or(nameStartsWith("com.fasterxml.")))
                .type(named("org.springframework.context.support.AbstractApplicationContext")
                        .or(named("org.springframework.context.AbstractApplicationContext"))
                        .or(named("org.springframework.web.servlet.FrameworkServlet")))
                .transform(new AgentBuilder.Transformer() {
                    @Override
                    public DynamicType.Builder<?> transform(DynamicType.Builder<?> builder, TypeDescription typeDescription, ClassLoader classLoader, JavaModule module, ProtectionDomain protectionDomain) {
                        try {
                            Advice.WithCustomMapping adviceMapping = Advice.withCustomMapping();
                            if (typeDescription.getName().endsWith("FrameworkServlet")) {
                                return builder
                                        .visit(adviceMapping.to(SpringContextCaptureAdvice.class)
                                                .on(named("processRequest")));
                            }
                            return builder
                                    .visit(adviceMapping.to(SpringContextCaptureAdvice.class)
                                            .on(isMethod()
                                                    .and(nameContains("getBean"))
                                                    .and(not(isSynthetic()))));
                        } catch (Throwable t) {
                            logPhase("spring-capture transform-ERROR", typeDescription.getName() + ": " + t.getMessage());
                            return builder;
                        }
                    }
                })
                .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
                .installOn(instrumentation);
    }

    // ── shouldTransform — name-based pre-filter (called during class load / retransform) ──

    private static boolean shouldTransform(String className) {
        String effectiveName = isCglibProxy(className) ? cglibOriginalName(className) : null;
        for (MockRule rule : REGISTRY.list()) {
            if (rule.isForward()) {
                if (shouldTransformForward(className, rule)) {
                    return true;
                }
                if (effectiveName != null && shouldTransformForward(effectiveName, rule)) {
                    return true;
                }
            } else {
                if (className.equals(rule.getClassName())) {
                    return true;
                }
                if (effectiveName != null && effectiveName.equals(rule.getClassName())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean shouldTransform(Class<?> clazz) {
        String className = clazz.getName();
        String effectiveName = isCglibProxy(className) ? cglibOriginalName(className) : null;
        for (MockRule rule : REGISTRY.list()) {
            if (rule.isForward()) {
                // saturn-direct rules carry an explicit className (pointcut moved to the
                // producer class); match it exactly like a mock rule, bypassing domain/pointcut.
                if (rule.getClassName() != null) {
                    if (className.equals(rule.getClassName())) {
                        return true;
                    }
                    if (effectiveName != null && effectiveName.equals(rule.getClassName())) {
                        return true;
                    }
                    continue;
                }
                if (shouldTransformForwardByClass(clazz, className, rule)) {
                    return true;
                }
                if (effectiveName != null && shouldTransformForwardByClass(clazz, effectiveName, rule)) {
                    return true;
                }
            } else {
                if (className.equals(rule.getClassName())) {
                    return true;
                }
                if (effectiveName != null && effectiveName.equals(rule.getClassName())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Checks whether the given original class name matches any rule (no CGLIB recursion). */
    private static boolean shouldTransformByOriginalName(String originalName) {
        for (MockRule rule : REGISTRY.list()) {
            if (rule.isForward()) {
                if (shouldTransformForward(originalName, rule)) {
                    return true;
                }
            } else if (originalName.equals(rule.getClassName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean shouldTransformForward(String className, MockRule rule) {
        if (rule.getDomain() != null) {
            // CGLIB 代理必须通过名称预筛选，精确过滤由 shouldTransformForwardByClass 反射完成
            // 注意：不能使用 contains("$")，否则 fastjson/luna 等库的内部类都会被 transform，
            // 导致 decide() 内部调用这些类时递归进入 advice → StackOverflow
            if (isCglibProxy(className)) {
                return true;
            }
            // 仅匹配 com.vip.* 包下以 Client/Helper 结尾的类，排除 java.net.HttpClient 等误匹配
            if (className.startsWith("com.vip.") && (className.endsWith("Client") || className.endsWith("Helper"))) {
                return true;
            }
            return false;
        }
        return false;
    }

    private static boolean shouldTransformForwardByClass(Class<?> clazz, String className, MockRule rule) {
        if (rule.getDomain() != null) {
            try {
                Set<String> typeNames = DomainMatcher.assignableTypeNames(clazz);
                if (!DomainMatcher.isOspClient(typeNames)) {
                    return false;
                }
                DomainMatcher.Resolved resolved = DomainMatcher.resolve(clazz);
                if (resolved != null && rule.getDomain().equals(resolved.getDomain())) {
                    TYPE_MATCH_CACHE.put(className, rule.getId(), resolved.getOspInterface(), resolved.getDomain());
                    // 双写：decide() normalize 后用原始名查找，此处必须同时写入
                    if (isCglibProxy(className)) {
                        TYPE_MATCH_CACHE.put(cglibOriginalName(className), rule.getId(), resolved.getOspInterface(), resolved.getDomain());
                    }
                    return true;
                }
            } catch (Exception e) {
                debug("shouldTransformForwardByClass failed for " + className + ": " + e.getMessage());
            }
        }
        return false;
    }
}
