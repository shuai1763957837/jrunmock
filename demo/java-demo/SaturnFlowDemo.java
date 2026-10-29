
import java.util.Map;
import java.util.List;

public class SaturnFlowDemo {

    public static void main(String[] args) throws Exception {
        SaturnFlowDemo demo = new SaturnFlowDemo();

        System.out.println("=== Test: getJobsByChannel (returns Map from curl-flow) ===");
        Object result = demo.getJobsByChannel("channel.ptp.agent.tagging");
        System.out.println("TYPE: " + (result == null ? "null" : result.getClass().getName()));
        System.out.println("RESULT: " + result);

        // Try to extract fields from the result
        if (result instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) result;
            System.out.println("TOP-LEVEL KEYS: " + map.keySet());

            Object node3 = map.get("node_3");
            if (node3 instanceof Map) {
                Map<?, ?> n3 = (Map<?, ?>) node3;
                System.out.println("node_3.status: " + n3.get("status"));
                System.out.println("node_3.message: " + n3.get("message"));

                Object obj = n3.get("obj");
                if (obj instanceof Map) {
                    Map<?, ?> objMap = (Map<?, ?>) obj;
                    System.out.println("node_3.obj.totalNumber: " + objMap.get("totalNumber"));

                    Object jobs = objMap.get("jobs");
                    if (jobs instanceof List) {
                        List<?> jobList = (List<?>) jobs;
                        System.out.println("node_3.obj.jobs count: " + jobList.size());
                        if (!jobList.isEmpty()) {
                            Map<?, ?> firstJob = (Map<?, ?>) jobList.get(0);
                            System.out.println("First job: jobName=" + firstJob.get("jobName")
                                + " jobClass=" + firstJob.get("jobClass")
                                + " status=" + firstJob.get("status"));
                        }
                    }
                }
            }
        }

        // Continuous loop
        System.out.println("\n=== Continuous loop ===");
        int round = 0;
        while (true) {
            round++;
            Object r = demo.getJobsByChannel("channel.ptp.agent.tagging");
            String summary = "null";
            if (r instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) r;
                Map<?, ?> n3 = (Map<?, ?>) m.get("node_3");
                if (n3 != null) {
                    Map<?, ?> obj = (Map<?, ?>) n3.get("obj");
                    summary = "totalNumber=" + (obj != null ? obj.get("totalNumber") : "?");
                }
            }
            System.out.println("ROUND-" + round + " " + summary);
            System.out.flush();
            Thread.sleep(3000L);
        }
    }

    /** In real code this might call saturn API directly.
     *  With CLI mock, it calls: curl-flow flow job_getJobsByChannel channel={{args[0]}}
     */
    public Object getJobsByChannel(String channel) {
        return "REAL-getJobsByChannel-" + channel;
    }
}