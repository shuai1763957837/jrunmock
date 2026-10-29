#!/usr/bin/env node
// E2E: JVM method → CLI Bridge → curl-flow flow job_getJobsByChannel → JSON → Java Map
// Uses the REAL curl-flow flow with chrome-live-bridge auth

import { startCliBridge, stopCliBridge } from "../src/cli-bridge-service.js";
import { spawn } from "node:child_process";
import fs from "node:fs";
import path from "node:path";

const DEMO_DIR = "D:\\shuaizx\\vph\\plugins\\jmock\\demo\\java-demo";
const AGENT_JAR = "D:\\shuaizx\\vph\\plugins\\jmock\\mock-agent\\target\\jmock-agent.jar";

function sleep(ms) { return new Promise(r => setTimeout(r, ms)); }

async function main() {
  // ── Step 1: Verify curl-flow flow works (curl-flow must be on PATH) ──
  console.log("[e2e-flow] Step 1: Verify curl-flow flow job_getJobsByChannel works...");
  const verifyProc = spawn("curl-flow", [
    "flow", "job_getJobsByChannel",
    "channel=channel.ptp.agent.tagging",
  ], { stdio: ["pipe", "pipe", "pipe"] });

  let verifyOut = "";
  let verifyErr = "";
  verifyProc.stdout.on("data", (d) => { verifyOut += d.toString(); });
  verifyProc.stderr.on("data", (d) => { verifyErr += d.toString(); });

  const verifyExit = await new Promise(r => verifyProc.on("close", r));
  if (verifyExit !== 0) {
    console.log("[e2e-flow] ❌ curl-flow flow failed (exit " + verifyExit + ")");
    console.log("stderr:", verifyErr.slice(0, 300));
    process.exit(1);
  }

  // Parse the flow output to confirm it's valid JSON
  let flowData;
  try {
    // curl-flow outputs JSON to stdout, status to stderr
    flowData = JSON.parse(verifyOut.trim());
    console.log("[e2e-flow] ✅ curl-flow flow output is valid JSON");
    console.log("[e2e-flow]    node_3 status:", flowData.node_3?.status);
    console.log("[e2e-flow]    node_3 totalNumber:", flowData.node_3?.obj?.totalNumber);
  } catch {
    console.log("[e2e-flow] ❌ curl-flow output is not valid JSON");
    console.log("   output:", verifyOut.slice(0, 200));
    process.exit(1);
  }

  // ── Step 2: Start CLI Bridge ──
  console.log("\n[e2e-flow] Step 2: Starting CLI Bridge on :37042...");
  const bridge = await startCliBridge({ port: 37042 });
  console.log(`[e2e-flow] Bridge listening on :${bridge.port}`);

  // ── Step 3: Write Java demo ──
  // Simulates a service method that would call saturn to get jobs by channel
  const javaSrc = `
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
        System.out.println("\\n=== Continuous loop ===");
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
}`;

  fs.writeFileSync(path.join(DEMO_DIR, "SaturnFlowDemo.java"), javaSrc);
  const compileProc = spawn("javac", ["SaturnFlowDemo.java"], { cwd: DEMO_DIR, stdio: "pipe" });
  const compileExit = await new Promise(r => compileProc.on("close", r));
  if (compileExit !== 0) {
    console.log("[e2e-flow] ❌ Compilation failed");
    await stopCliBridge(bridge);
    process.exit(1);
  }
  console.log("[e2e-flow] Step 3: Compiled SaturnFlowDemo.java");

  // ── Step 4: Write CLI mock rule pointing to real curl-flow ──
  const rules = [{
    id: "cli-saturn-flow",
    className: "SaturnFlowDemo",
    method: "getJobsByChannel",
    parameterTypes: ["java.lang.String"],
    cli: {
      command: `curl-flow flow job_getJobsByChannel channel={{args[0]}}`,
      bridgePort: 37042,
      timeoutMs: 30000,
      onError: "fallback",
    },
    maxHits: 0,
  }];
  fs.writeFileSync(path.join(DEMO_DIR, "cli.mock.json"), JSON.stringify(rules, null, 2));
  console.log("[e2e-flow] Step 4: Wrote cli.mock.json (curl-flow flow job_getJobsByChannel)");

  // ── Step 5: Start JVM with -javaagent ──
  console.log("[e2e-flow] Step 5: Starting SaturnFlowDemo with -javaagent...");
  const demoProc = spawn("java", [
    `-javaagent:${AGENT_JAR}=scriptDir=${DEMO_DIR},port=0`,
    "-cp", ".", "SaturnFlowDemo",
  ], {
    cwd: DEMO_DIR,
    stdio: ["pipe", "pipe", "pipe"],
  });

  let stdout = "";
  let stderr = "";
  demoProc.stdout.on("data", (data) => { stdout += data.toString(); });
  demoProc.stderr.on("data", (data) => { stderr += data.toString(); });

  // Wait longer since curl-flow needs to make real HTTP calls
  await sleep(15000);

  // ── Step 6: Verify ──
  console.log("\n[e2e-flow] Step 6: Verifying output...\n");
  console.log("── stdout ──");
  console.log(stdout.trim());

  const lines = stdout.trim().split("\n");

  // Check: result should be a Map (parsed from JSON), not "REAL-getJobsByChannel-..."
  const hasRealResult = lines.some(l => l.includes("REAL-getJobsByChannel"));
  const hasMapResult = lines.some(l => l.includes("TYPE: java.util.LinkedHashMap"));
  const hasNode3 = lines.some(l => l.includes("node_3.status"));
  const hasTotalNumber = lines.some(l => l.includes("totalNumber="));
  const hasJobName = lines.some(l => l.includes("jobName="));

  console.log("\n========== VERIFICATION ==========");
  console.log(`Map result (not REAL): ${hasMapResult && !hasRealResult ? "✅" : "❌"}`);
  console.log(`node_3 parsed:         ${hasNode3 ? "✅" : "❌"}`);
  console.log(`totalNumber extracted: ${hasTotalNumber ? "✅" : "❌"}`);
  console.log(`job details parsed:    ${hasJobName ? "✅" : "❌"}`);

  const allPassed = hasMapResult && !hasRealResult && hasNode3 && hasTotalNumber;
  console.log(allPassed ? "\n🎉 E2E curl-flow flow PASSED!" : "\n❌ E2E curl-flow flow FAILED");

  if (stderr.trim()) {
    console.log("\n── agent log (last 300 chars) ──");
    console.log(stderr.trim().slice(-300));
  }

  // Cleanup
  demoProc.kill();
  await stopCliBridge(bridge);
  process.exit(allPassed ? 0 : 1);
}

main().catch(async (err) => {
  console.error("[e2e-flow] Error:", err);
  process.exit(1);
});
