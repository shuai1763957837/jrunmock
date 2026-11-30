package io.jrunmock;

import fixtures.springctx.BrokenApplicationContext;
import fixtures.springctx.FakeAdmin;
import fixtures.springctx.FakeApplicationContext;
import fixtures.springctx.FakeContextLoader;
import fixtures.springctx.FakeServletContext;
import fixtures.springctx.FakeSpringApplicationShutdownHook;
import fixtures.springctx.NotAContext;
import fixtures.springctx.StaticContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.management.MBeanServer;
import javax.management.ObjectName;
import java.lang.management.ManagementFactory;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpringContextLocatorTest {

    private static final String ROOT_ATTR = "org.springframework.web.context.WebApplicationContext.ROOT";

    @BeforeEach
    void setUp() {
        SpringContextBridge.clearForTesting();
        SpringContextLocator.resetFullScanCooldownForTesting();
        StaticContextHolder.reset();
        FakeContextLoader.setCurrentWebApplicationContext(null);
        System.clearProperty(SpringContextLocator.WAIT_MS_PROPERTY);
    }

    @AfterEach
    void tearDown() {
        SpringContextBridge.clearForTesting();
        StaticContextHolder.reset();
        FakeContextLoader.setCurrentWebApplicationContext(null);
        System.clearProperty(SpringContextLocator.WAIT_MS_PROPERTY);
    }

    @Test
    void rejectsObjectsThatOnlyLookLikeAContextByNameOrByGetBean() {
        assertFalse(SpringContextLocator.looksLikeApplicationContext(new BrokenApplicationContext()));
        assertFalse(SpringContextLocator.looksLikeApplicationContext(new NotAContext()));
        assertFalse(SpringContextLocator.looksLikeApplicationContext(new Object()));
        assertFalse(SpringContextLocator.acceptAndStore(new BrokenApplicationContext()));
        assertFalse(SpringContextBridge.isAvailable());
    }

    @Test
    void acceptAndStore_keepsARecognizedContext() {
        FakeApplicationContext context = new FakeApplicationContext("kept");
        assertTrue(SpringContextLocator.looksLikeApplicationContext(context));
        assertTrue(SpringContextLocator.acceptAndStore(context));
        assertSame(context, SpringContextBridge.get());
        assertFalse(SpringContextBridge.isCaptureEnabled());

        FakeApplicationContext second = new FakeApplicationContext("ignored");
        assertTrue(SpringContextLocator.acceptAndStore(second));
        assertSame(context, SpringContextBridge.get());
    }

    @Test
    void contextLoaderPath_readsCurrentWebApplicationContext() {
        FakeApplicationContext context = new FakeApplicationContext("loader");
        FakeContextLoader.setCurrentWebApplicationContext(context);
        assertTrue(SpringContextLocator.tryContextLoaderOn(FakeContextLoader.class));
        assertSame(context, SpringContextBridge.get());
    }

    @Test
    void shutdownHookPath_walksASpringBootStyleContextSet() {
        FakeApplicationContext context = new FakeApplicationContext("hook");
        FakeSpringApplicationShutdownHook hook = new FakeSpringApplicationShutdownHook();
        hook.add(context);
        assertTrue(SpringContextLocator.inspectShutdownHookNode(hook));
        assertSame(context, SpringContextBridge.get());
    }

    @Test
    void shutdownHookPath_walksAThreadHoldingTheHook() {
        FakeApplicationContext context = new FakeApplicationContext("thread-hook");
        FakeSpringApplicationShutdownHook hook = new FakeSpringApplicationShutdownHook();
        hook.add(context);
        Thread thread = new Thread(hook, "spring-app-shutdown");
        assertTrue(SpringContextLocator.inspectShutdownHookNode(thread));
        assertSame(context, SpringContextBridge.get());
    }

    @Test
    void shutdownHookPath_walksAHookMapLikeApplicationShutdownHooks() {
        FakeApplicationContext context = new FakeApplicationContext("hook-map");
        FakeSpringApplicationShutdownHook hook = new FakeSpringApplicationShutdownHook();
        hook.add(context);
        Thread thread = new Thread(hook, "spring-app-shutdown-map");
        Map<Thread, Thread> hooks = new HashMap<Thread, Thread>();
        hooks.put(thread, thread);
        assertTrue(SpringContextLocator.walkShutdownHookMap(hooks));
        assertSame(context, SpringContextBridge.get());
    }

    @Test
    void mbeanPath_readsApplicationContextAttribute() throws Exception {
        FakeApplicationContext context = new FakeApplicationContext("mbean");
        MBeanServer server = ManagementFactory.getPlatformMBeanServer();
        ObjectName name = new ObjectName("fixtures.springctx:type=Admin,name=jrunmockLocateTest");
        if (server.isRegistered(name)) {
            server.unregisterMBean(name);
        }
        server.registerMBean(new FakeAdmin(context), name);
        try {
            assertTrue(SpringContextLocator.tryMBeans());
            assertSame(context, SpringContextBridge.get());
        } finally {
            if (server.isRegistered(name)) {
                server.unregisterMBean(name);
            }
        }
    }

    @Test
    void graphWalk_readsServletContextRootAttribute() {
        FakeApplicationContext context = new FakeApplicationContext("servlet");
        FakeServletContext servletContext = new FakeServletContext();
        servletContext.setAttribute(ROOT_ATTR, context);
        assertTrue(SpringContextLocator.scanObjectGraph(servletContext, 0));
        assertSame(context, SpringContextBridge.get());
    }

    @Test
    void staticFieldPath_findsAContextHeldOnALoadedClass() {
        FakeApplicationContext context = new FakeApplicationContext("static");
        StaticContextHolder.CONTEXT = context;
        assertTrue(SpringContextLocator.tryStaticFields(new Class<?>[] {StaticContextHolder.class}, false));
        assertSame(context, SpringContextBridge.get());
    }

    @Test
    void locate_runsStaticFieldScanWhenEarlierPathsAreEmpty() {
        FakeApplicationContext context = new FakeApplicationContext("order");
        StaticContextHolder.CONTEXT = context;
        assertTrue(SpringContextLocator.locate(new Class<?>[] {StaticContextHolder.class}, false));
        assertSame(context, SpringContextBridge.get());
    }

    @Test
    void locateAndWait_observesAContextThatAppearsDuringTheShortWait() throws Exception {
        final FakeApplicationContext context = new FakeApplicationContext("delayed");
        final CountDownLatch started = new CountDownLatch(1);
        final AtomicReference<Throwable> error = new AtomicReference<Throwable>();
        Thread publisher = new Thread(new Runnable() {
            @Override
            public void run() {
                started.countDown();
                try {
                    Thread.sleep(120);
                    SpringContextBridge.setIfAbsent(context);
                } catch (Throwable t) {
                    error.set(t);
                }
            }
        }, "jrunmock-locate-wait-test");
        publisher.start();
        assertTrue(started.await(1, TimeUnit.SECONDS));
        assertTrue(SpringContextLocator.locateAndWait(1000L, 20L));
        publisher.join(2000L);
        if (error.get() != null) {
            throw new AssertionError("publisher failed", error.get());
        }
        assertSame(context, SpringContextBridge.get());
    }

    @Test
    void locateAndWait_timesOutWhenNoContextAppears() {
        long started = System.currentTimeMillis();
        assertFalse(SpringContextLocator.locateAndWait(80L, 20L));
        assertFalse(SpringContextBridge.isAvailable());
        assertTrue(System.currentTimeMillis() - started >= 80L);
    }

    @Test
    void invoke_waitsThenReturnsAClearErrorWhenStillMissing() throws Exception {
        System.setProperty(SpringContextLocator.WAIT_MS_PROPERTY, "0");
        Object raw = SpringBeanInvoker.handle(Collections.<String, Object>emptyMap());
        assertTrue(raw instanceof MockHttpServer.ResponseEnvelope);
        MockHttpServer.ResponseEnvelope envelope = (MockHttpServer.ResponseEnvelope) raw;
        assertEquals(503, envelope.status);
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) envelope.body;
        assertEquals("no_context", body.get("code"));
        String message = String.valueOf(body.get("message"));
        assertTrue(message.contains("waiting 0ms"), message);
        assertTrue(message.contains("shutdown hooks"), message);
        assertFalse(message.toLowerCase().contains("arthas"), message);
    }
}
