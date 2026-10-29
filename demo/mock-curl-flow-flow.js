#!/usr/bin/env node
// Simulates `curl-flow flow job_getJobsByChannel` flow output format
// Flow: vms-get_channel_id → vms-getChannelAndQueue → saturn-getJobByQueue
// Usage: node mock-curl-flow-flow.js <channel>
const channel = process.argv[2] || "channel.ptp.agent.tagging";
console.log(JSON.stringify({
  node_1: {
    status: 200,
    body: {
      data: {
        payload: [{ channelRegistryId: 1001, channelName: channel, physicalChannel: "pc" }]
      }
    }
  },
  node_2: {
    status: 200,
    body: {
      data: [{ queueName: "queue.ptp.agent.tagging" }]
    }
  },
  node_3: {
    status: 200,
    body: {
      status: 0,
      message: "success",
      obj: {
        totalNumber: 2,
        jobs: [
          { jobClass: "com.vip.job.FlowJob1", description: "flow mock job 1 for " + channel },
          { jobClass: "com.vip.job.FlowJob2", description: "flow mock job 2 for " + channel },
        ]
      }
    }
  }
}));
