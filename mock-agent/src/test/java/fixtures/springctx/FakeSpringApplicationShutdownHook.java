package fixtures.springctx;

import java.util.HashSet;
import java.util.Set;

/** Mimics Spring Boot's shutdown hook, which holds a set of live contexts. */
public class FakeSpringApplicationShutdownHook implements Runnable {
    private final Set<Object> contexts = new HashSet<Object>();

    public void add(Object context) {
        contexts.add(context);
    }

    @Override
    public void run() {
        // no-op, same as a live hook that only runs on JVM exit
    }
}
