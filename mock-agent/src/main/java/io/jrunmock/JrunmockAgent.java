package io.jrunmock;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.agent.builder.ResettableClassFileTransformer;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import io.jrunmock.spi.PluginHost;
import io.jrunmock.spi.TypeMatcherExtension;

import static net.bytebuddy.matcher.ElementMatchers.isMethod;
import static net.bytebuddy.matcher.ElementMatchers.isStatic;
import static net.bytebuddy.matcher.ElementMatchers.isSynthetic;
import static net.bytebuddy.matcher.ElementMatchers.is;
import static net.bytebuddy.matcher.ElementMatchers.nameStartsWith;
import static net.bytebuddy.matcher.ElementMatchers.not;
import static net.bytebuddy.matcher.ElementMatchers.returns;
import static net.bytebuddy.matcher.ElementMatchers.nameMatches;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.nameContains;

public final class JrunmockAgent {
    private static final Object LOCK = new Object();
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final RuleRegistry REGISTRY = new RuleRegistry();
    private static final MockMetrics METRICS = new MockMetrics();
    private static final TypeMatchCache TYPE_MATCH_CACHE = new TypeMatchCache();
    private static final Set<String> INSTRUMENTED = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static volatile MockRuntime runtime;
    private static volatile MockHttpServer httpServer;
    private static volatile Instrumentation activeInstrumentation;
    private static volatile boolean debug;
    private static volatile boolean SCRIPT_MODE;
    private static volatile AgentBuilder ACTIVE_BUILDER;
    private static volatile ResettableClassFileTransformer mockTransformer;
    private static volatile ResettableClassFileTransformer springTransformer;

    private JrunmockAgent() {
    }

    // ── CGLIB proxy helpers ──────────────────────────────────────

    static boolean isCglibProxy(String className) {
        return CglibNames.isProxy(className);
    }

    static String cglibOriginalName(String className) {
        return CglibNames.originalName(className);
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

    /** mockReply 纯 JSON 返回体要拦全 JVM 类时置位；开关变化时对已加载候选类重织。 */
    static void setScriptMode(boolean enabled) {
        if (SCRIPT_MODE == enabled) {
            return;
        }
        SCRIPT_MODE = enabled;
        if (!enabled) {
            TYPE_MATCH_CACHE.clear();
        }
        retransformActiveRules();
    }

    static boolean isScriptMode() {
        return SCRIPT_MODE;
    }

    static RetransformResult notifyRulesChanged() {
        TYPE_MATCH_CACHE.clear();
        return retransformActiveRules();
    }

    static void shutdownAgent() {
        synchronized (LOCK) {
            SCRIPT_MODE = false;
            MockReplyRuleRegistry.clearLocals();
            REGISTRY.reset();
            METRICS.clear();
            TYPE_MATCH_CACHE.clear();
            try {
                resetInstalledTransformers();
            } catch (Throwable e) {
                logPhase("transformer reset FAILED", stackTraceOf(e));
            }
            INSTRUMENTED.clear();
            if (httpServer != null) {
                httpServer.stop();
                httpServer = null;
            }
            MockScriptEvaluator.shutdown();
            INSTALLED.set(false);
        }
    }

    private static void resetInstalledTransformers() {
        Instrumentation instrumentation = activeInstrumentation;
        if (instrumentation == null) {
            mockTransformer = null;
            springTransformer = null;
            ACTIVE_BUILDER = null;
            return;
        }
        if (mockTransformer != null) {
            mockTransformer.reset(instrumentation, AgentBuilder.RedefinitionStrategy.RETRANSFORMATION);
            mockTransformer = null;
        }
        if (springTransformer != null) {
            springTransformer.reset(instrumentation, AgentBuilder.RedefinitionStrategy.RETRANSFORMATION);
            springTransformer = null;
        }
        ACTIVE_BUILDER = null;
    }

    /** 纯 JSON 模式下除 jrunmock 自身与 JDK 之外，所有已加载类都要挂拦截，构造也包括在内。 */
    private static boolean shouldTransformAllInstances() {
        return SCRIPT_MODE && runtime != null;
    }

    public static TypeMatchCache typeMatchCache() {
        return TYPE_MATCH_CACHE;
    }

    public static void debug(String message) {
        if (debug) {
            System.err.println("[jrunmock-agent] " + message);
        }
    }

    static Instrumentation instrumentation() {
        return activeInstrumentation;
    }

    /** Always-visible phase log — unconditional stderr output so operator sees progress even without --debug. */
    private static void logPhase(String phase, String detail) {
        System.err.println("[jrunmock-agent] [" + phase + "] " + detail);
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
        // 无参 retransformClasses() 是空操作；一次传入全部已加载类又会在单个 CGLIB
        // 失败时整批中止。改为逐类重织：当前应织入的类，以及曾经织入、现在要恢复原字节码的类。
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
            boolean wasInstrumented = INSTRUMENTED.contains(loaded.getName());
            if (!should && !wasInstrumented) {
                continue;
            }
            try {
                instrumentation.retransformClasses(loaded);
                retransformed++;
                if (!should) {
                    INSTRUMENTED.remove(loaded.getName());
                }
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
            MockScriptEvaluator.configurePoolSize(args.scriptPoolSize);
            logPhase("args parsed", "scriptDir=" + args.scriptDir + " port=" + args.port + " debug=" + args.debug + " scriptPoolSize=" + MockScriptEvaluator.poolSize());

            PluginHost.load(args.plugins, args.pluginDir, resolveAgentDirectory());
            if (!PluginHost.names().isEmpty()) {
                logPhase("plugins", PluginHost.names().toString());
            }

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
                    ACTIVE_BUILDER = installTransformer(instrumentation);
                    logPhase("transformer", "installed with RETRANSFORMATION");
                } catch (Throwable t) {
                    INSTALLED.set(false);
                    logPhase("transformer FAILED", stackTraceOf(t));
                }
                try {
                    installSpringContextCapture(instrumentation, ACTIVE_BUILDER);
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

            // Phase 3b: Best-effort locate an already-created Spring context after late attach.
            try {
                boolean found = SpringContextLocator.locate();
                logPhase("spring-locate", found ? "context found" : "not found yet");
            } catch (Throwable t) {
                logPhase("spring-locate FAILED", stackTraceOf(t));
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

    private static AgentBuilder installTransformer(Instrumentation instrumentation) {
        AgentBuilder builder = new AgentBuilder.Default()
                .disableClassFormatChanges()
                .ignore(nameStartsWith("net.bytebuddy.")
                        .or(nameStartsWith("io.jrunmock.").and(not(nameStartsWith("io.jrunmock.fixture."))))
                        .or(nameStartsWith("com.vip.jrunmock."))
                        .or(nameStartsWith("com.fasterxml.jackson."))
                        .or(nameStartsWith("com.alibaba.fastjson."))
                        .or(nameStartsWith("java."))
                        .or(nameStartsWith("javax."))
                        .or(nameStartsWith("jdk."))
                        .or(nameStartsWith("sun.")))
                .type(new AgentBuilder.RawMatcher() {
                    @Override
                    public boolean matches(TypeDescription typeDescription, ClassLoader classLoader, JavaModule module, Class<?> classBeingRedefined, ProtectionDomain protectionDomain) {
                        return shouldTransformAllInstances() || shouldTransform(typeDescription.getName());
                    }
                })
                .transform(new AgentBuilder.Transformer() {
                    @Override
                    public DynamicType.Builder<?> transform(DynamicType.Builder<?> builder, TypeDescription typeDescription, ClassLoader classLoader, JavaModule module, ProtectionDomain protectionDomain) {
                        String name = typeDescription.getName();
                        try {
                            Advice.WithCustomMapping adviceMapping = Advice.withCustomMapping();
                            boolean scriptMode = SCRIPT_MODE;
                            builder = builder
                                    .visit(adviceMapping
                                            .to(MockInterceptor.class)
                                            .on(isMethod()
                                                    .and(not(isStatic()))
                                                    .and(not(isSynthetic()))
                                                    .and(not(nameStartsWith("CGLIB$")))
                                                    .and(returns(not(is(void.class))))))
                                    .visit(adviceMapping
                                            .to(VoidMockInterceptor.class)
                                            .on(isMethod()
                                                    .and(not(isStatic()))
                                                    .and(not(isSynthetic()))
                                                    .and(not(nameStartsWith("CGLIB$")))
                                                    .and(returns(is(void.class)))));
                            if (scriptMode) {
                                // mockReply 期间：所有实例方法（含 void）交 ScopedMockInterceptor 作答，
                                // 没有调用方规则时 enter 返回 null、照旧走原逻辑
                                builder = builder
                                        .visit(adviceMapping
                                                .to(ScopedMockInterceptor.class)
                                                .on(isMethod()
                                                        .and(not(isStatic()))
                                                        .and(not(isSynthetic()))
                                                        .and(not(nameStartsWith("CGLIB$")))));
                            }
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
                        INSTRUMENTED.add(typeDescription.getName());
                        logPhase("transformed", typeDescription.getName() + " loaded=" + loaded);
                    }

                    @Override
                    public void onError(String typeName, ClassLoader classLoader, JavaModule module, boolean loaded, Throwable throwable) {
                        logPhase("transform-error", typeName + " loaded=" + loaded + " error=" + throwable.getMessage());
                    }
                })
                .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION);
        mockTransformer = builder.installOn(instrumentation);
        return builder;
    }

    // ── Spring context passive capture ──────────────────────────────
    //
    // Separate AgentBuilder from the mock-rule transformer: matching is purely by
    // Spring framework type names and must not interact with shouldTransform().
    // Advice writes the first observed ApplicationContext into SpringContextBridge;
    // afterwards the gate flips off and the advice degrades to one volatile read.

    private static void installSpringContextCapture(Instrumentation instrumentation, AgentBuilder outer) {
        springTransformer = new AgentBuilder.Default()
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
                        .or(nameStartsWith("io.jrunmock.").and(not(nameStartsWith("io.jrunmock.fixture."))))
                        .or(nameStartsWith("com.vip.jrunmock."))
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
        // mock transformer is already installed in installTransformer; do not install it a second time.
    }


    private static Path resolveAgentDirectory() {
        try {
            CodeSource source = JrunmockAgent.class.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return null;
            }
            Path location = Paths.get(source.getLocation().toURI());
            return Files.isDirectory(location) ? location : location.getParent();
        } catch (Exception e) {
            debug("unable to resolve agent directory: " + e.getMessage());
            return null;
        }
    }

    // ── shouldTransform — name-based pre-filter (called during class load / retransform) ──

    static boolean shouldTransform(String className) {
        return shouldTransform(className, REGISTRY.list());
    }

    static boolean shouldTransform(String className, List<MockRule> rules) {
        String effectiveName = isCglibProxy(className) ? cglibOriginalName(className) : null;
        for (MockRule rule : rules) {
            if (!rule.isEnabled()) {
                continue;
            }
            if (rule.isForward()) {
                if (rule.getClassName() != null) {
                    if (className.equals(rule.getClassName())) {
                        return true;
                    }
                    if (effectiveName != null && effectiveName.equals(rule.getClassName())) {
                        return true;
                    }
                    continue;
                }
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

    /** 纯 JSON 模式重扫已加载类时要排除的类，与 transformer 的 ignore 保持一致。 */
    private static boolean isScriptModeCandidate(String className, ClassLoader classLoader) {
        if (className == null || className.startsWith("net.bytebuddy.")
                || (className.startsWith("io.jrunmock.") && !className.startsWith("io.jrunmock.fixture."))
                || className.startsWith("com.vip.jrunmock.")
                || className.startsWith("com.fasterxml.jackson.")
                || className.startsWith("com.alibaba.fastjson.")
                || className.startsWith("java.")
                || className.startsWith("javax.")
                || className.startsWith("jdk.")
                || className.startsWith("sun.")) {
            return false;
        }
        return classLoader != null;
    }

    private static boolean shouldTransform(Class<?> clazz) {
        if (shouldTransformAllInstances()) {
            return isScriptModeCandidate(clazz.getName(), clazz.getClassLoader());
        }
        String className = clazz.getName();
        String effectiveName = isCglibProxy(className) ? cglibOriginalName(className) : null;
        for (MockRule rule : REGISTRY.list()) {
            if (!rule.isEnabled()) {
                continue;
            }
            if (rule.isForward()) {
                // ClassName-bound forward rules (including plugin saturn-direct pointcuts)
                // match exactly like a mock rule, bypassing domain/type matchers.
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

    /** Checks whether the given original class name matches any enabled rule (no CGLIB recursion). */
    private static boolean shouldTransformByOriginalName(String originalName) {
        return shouldTransform(originalName);
    }

    private static boolean shouldTransformForward(String className, MockRule rule) {
        for (TypeMatcherExtension matcher : PluginHost.typeMatchers()) {
            if (matcher.applies(rule) && matcher.shouldTransformByName(className, rule)) {
                return true;
            }
        }
        return false;
    }

    private static boolean shouldTransformForwardByClass(Class<?> clazz, String className, MockRule rule) {
        try {
            for (TypeMatcherExtension matcher : PluginHost.typeMatchers()) {
                if (!matcher.applies(rule)) {
                    continue;
                }
                if (matcher.shouldTransform(clazz, className, rule, TYPE_MATCH_CACHE)) {
                    if (isCglibProxy(className)) {
                        TypeMatchCache.Entry entry = TYPE_MATCH_CACHE.find(className, rule.getId());
                        if (entry != null) {
                            TYPE_MATCH_CACHE.put(cglibOriginalName(className), rule.getId(), entry.getAttributes());
                        }
                    }
                    return true;
                }
            }
        } catch (Exception e) {
            debug("shouldTransformForwardByClass failed for " + className + ": " + e.getMessage());
        }
        return false;
    }
}

