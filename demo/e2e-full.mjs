#!/usr/bin/env node
// Full E2E: Start Bridge → Start CliMockDemo with -javaagent preloaded → Verify CLI mock output

import { startCliBridge, stopCliBridge } from "../src/cli-bridge-service.js";
import { spawn } from "node:child_process";
import fs from "node:fs";
import path from "node:path";

const DEMO_DIR = "D:\\shuaizx\\vph\\plugins\\jmock\\demo\\java-demo";
const AGENT_JAR = "D:\\shuaizx\\vph\\plugins\\jmock\\mock-agent\\target\\jmock-agent.jar";

function sleep(ms) { return new Promise(r => setTimeout(r, ms)); }

async function main() {
  // 1. Start CLI Bridge
  console.log("[e2e] Step 1: Starting CLI Bridge on :37042...");
  const bridge = await startCliBridge({ port: 37042 });
  console.log(`[e2e] Bridge listening on :${bridge.port}`);

  // Self-test
  const testResp = await fetch("http://127.0.0.1:37042/cli-exec", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ command: "echo BRIDGE-OK", timeoutMs: 5000 }),
  });
  const testResult = await testResp.json();
  console.log(`[e2e] Bridge self-test: ${testResult.stdout.trim()}`);

  // 2. Write CliMockDemo
  const javaSrc = `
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
}`;
  fs.writeFileSync(path.join(DEMO_DIR, "CliMockDemo.java"), javaSrc);

  const compileProc = spawn("javac", ["CliMockDemo.java"], { cwd: DEMO_DIR, stdio: "pipe" });
  await new Promise(r => compileProc.on("close", r));
  console.log("[e2e] Step 2: Compiled CliMockDemo.java");

  // 3. Write CLI mock rule
  const rule = [{
    id: "cli-query",
    className: "CliMockDemo",
    method: "query",
    parameterTypes: ["java.lang.String"],
    cli: {
      command: "echo CLI-MOCK-{{args[0]}}",
      bridgePort: 37042,
      timeoutMs: 10000,
      onError: "fallback",
    },
    maxHits: 0,
  }];
  fs.writeFileSync(path.join(DEMO_DIR, "cli.mock.json"), JSON.stringify(rule, null, 2));
  console.log("[e2e] Step 3: Wrote cli.mock.json");

  // 4. Start CliMockDemo with -javaagent preloaded
  console.log("[e2e] Step 4: Starting CliMockDemo with -javaagent preloaded...");
  const demoProc = spawn("java", [
    `-javaagent:${AGENT_JAR}=scriptDir=${DEMO_DIR},port=0`,
    "-cp", ".", "CliMockDemo",
  ], {
    cwd: DEMO_DIR,
    stdio: ["pipe", "pipe", "pipe"],
  });

  let output = "";
  let stderr = "";
  demoProc.stdout.on("data", (data) => { output += data.toString(); });
  demoProc.stderr.on("data", (data) => { stderr += data.toString(); });

  await sleep(5000);

  const allLines = output.trim().split("\n").filter(l => l.trim());
  console.log(`[e2e] Step 5: Output after 5s (${allLines.length} rounds):`);
  allLines.forEach(l => console.log(`  ${l}`));

  if (stderr.trim()) {
    console.log("[e2e] Stderr (first 500 chars):");
    console.log(stderr.trim().slice(0, 500));
  }

  const hasRealQuery = allLines.filter(l => l.includes("REAL-QUERY")).length;
  const hasCliMock = allLines.filter(l => l.includes("CLI-MOCK")).length;

  console.log("\n========== VERIFICATION ==========");
  console.log(`Rounds with REAL-QUERY: ${hasRealQuery}`);
  console.log(`Rounds with CLI-MOCK:  ${hasCliMock}`);

  if (hasCliMock > 0) {
    console.log("\n🎉 E2E CLI MOCK PASSED — Java method returns CLI command output!");
  } else if (hasRealQuery > 0 && hasCliMock === 0) {
    console.log("\n⚠️  Mock not taking effect — checking why...");
    // Could be: agent loaded but cli rule not matched, or bridge unreachable from JVM
    // Check if agent even started by looking for its HTTP port
    const statusDir = path.join(process.env.USERPROFILE || process.env.HOME, ".jmock");
    try {
      const files = fs.readdirSync(statusDir);
      const agentFile = files.find(f => f.startsWith("mock-agent"));
      if (agentFile) {
        console.log("[e2e] Agent status file found:", agentFile);
        const content = fs.readFileSync(path.join(statusDir, agentFile), "utf-8");
        console.log("[e2e] Agent status:", content);
      } else {
        console.log("[e2e] No agent status file found in", statusDir);
      }
    } catch (e) {
      console.log("[e2e] Could not read agent status:", e.message);
    }
  } else {
    console.log("\n❌ No output detected at all");
  }

  // Cleanup
  demoProc.kill();
  await stopCliBridge(bridge);
  process.exit(hasCliMock > 0 ? 0 : 1);
}

main().catch(async (err) => {
  console.error("[e2e] Error:", err);
  process.exit(1);
});
