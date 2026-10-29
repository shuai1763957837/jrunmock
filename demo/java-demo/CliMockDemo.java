
import java.util.concurrent.atomic.AtomicInteger;
public class CliMockDemo {
    public static void main(String[] args) throws Exception {
        CliMockDemo demo = new CliMockDemo();
        int round = 0;
        while (true) {
            round++;
            String result = demo.query("input-" + round);
            System.out.println("ROUND-" + round + " result=" + result);
            System.out.flush();
            Thread.sleep(1000L);
        }
    }
    public String query(String input) {
        return "REAL-QUERY-" + input;
    }
}