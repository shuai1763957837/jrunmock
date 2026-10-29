#!/usr/bin/env node
// Simulates `curl-flow saturn-getJobByQueue` output format
// Usage: node mock-curl-flow.js <queueName>
const queueName = process.argv[2] || "queue.ptp.agent.tagging";
console.log(JSON.stringify({
  status: 0,
  message: "success",
  obj: {
    totalNumber: 3,
    jobs: [
      { jobClass: "com.vip.job.MockJob1", description: "mock job 1 for " + queueName, createBy: "cli-mock", lastUpdateBy: "cli-mock" },
      { jobClass: "com.vip.job.MockJob2", description: "mock job 2 for " + queueName, createBy: "cli-mock", lastUpdateBy: "cli-mock" },
      { jobClass: "com.vip.job.MockJob3", description: "mock job 3 for " + queueName, createBy: "cli-mock", lastUpdateBy: "cli-mock" },
    ]
  }
}));
