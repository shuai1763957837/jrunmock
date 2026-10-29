import java.util.concurrent.atomic.AtomicInteger;

public class VoidMockDemo {
    private final AtomicInteger realInvocations = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        VoidMockDemo demo = new VoidMockDemo();
        int round = 0;
        while (true) {
            round++;
            try {
                demo.record("event-" + round);
            } catch (RuntimeException e) {
                System.out.println("CAUGHT-THROW " + e.getMessage() + " at round=" + round);
                System.out.flush();
            }
            System.out.println("after-call round=" + round + " realInvocations=" + demo.realInvocations.get());
            System.out.flush();
            Thread.sleep(500L);
        }
    }

    public void record(String event) {
        realInvocations.incrementAndGet();
        System.out.println("REAL-INVOKE " + event + " total=" + realInvocations.get());
    }
}
