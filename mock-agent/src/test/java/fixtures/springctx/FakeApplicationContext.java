package fixtures.springctx;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stand-in for a Spring ApplicationContext. The class name and getBean signatures
 * are what {@code SpringContextLocator} uses to recognize a context; no Spring
 * dependency is required on the test classpath.
 */
public class FakeApplicationContext {

    public static final AtomicInteger GET_BEAN_CALLS = new AtomicInteger();
    private final String name;

    public FakeApplicationContext() {
        this("default");
    }

    public FakeApplicationContext(String name) {
        this.name = name;
    }

    public Object getBean(Class<?> type) {
        GET_BEAN_CALLS.incrementAndGet();
        return null;
    }

    public Object getBean(String beanName) {
        GET_BEAN_CALLS.incrementAndGet();
        return null;
    }

    public String getName() {
        return name;
    }
}
