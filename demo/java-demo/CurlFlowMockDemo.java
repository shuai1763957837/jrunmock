
import java.util.List;
import java.util.Map;

public class CurlFlowMockDemo {

    public static void main(String[] args) throws Exception {
        CurlFlowMockDemo demo = new CurlFlowMockDemo();

        // Test 1: getJobs returns a Map (parsed from JSON)
        System.out.println("=== Test 1: getJobs (returns Map) ===");
        Object result = demo.getJobs("queue.ptp.agent.tagging");
        System.out.println("TYPE: " + (result == null ? "null" : result.getClass().getName()));
        System.out.println("RESULT: " + result);

        // Test 2: getJobCount returns an int (parsed from JSON nested field)
        System.out.println("\n=== Test 2: getJobCount (returns int) ===");
        int count = demo.getJobCount("queue.ptp.agent.tagging");
        System.out.println("COUNT: " + count);

        // Test 3: getFlowResult returns a Map (simulating curl-flow flow output)
        System.out.println("\n=== Test 3: getFlowResult (returns Map) ===");
        Object flowResult = demo.getFlowResult("channel.ptp.agent.tagging");
        System.out.println("FLOW TYPE: " + (flowResult == null ? "null" : flowResult.getClass().getName()));
        System.out.println("FLOW RESULT: " + flowResult);

        // Continuous loop for attach-mode testing
        System.out.println("\n=== Continuous loop (Ctrl+C to stop) ===");
        int round = 0;
        while (true) {
            round++;
            Object r = demo.getJobs("queue-" + round);
            System.out.println("ROUND-" + round + " result=" + r);
            System.out.flush();
            Thread.sleep(2000L);
        }
    }

    /** Simulates: curl-flow saturn-getJobByQueue queueName={{args[0]}} */
    public Object getJobs(String queueName) {
        return "REAL-getJobs-" + queueName;
    }

    /** Simulates: curl-flow saturn-getJobByQueue → extract totalNumber */
    public int getJobCount(String queueName) {
        return -1;
    }

    /** Simulates: curl-flow flow job_getJobsByChannel channel={{args[0]}} */
    public Object getFlowResult(String channel) {
        return "REAL-getFlowResult-" + channel;
    }
}