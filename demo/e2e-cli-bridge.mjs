#!/usr/bin/env node
// E2E verification: start CLI bridge, then start ObserveDemo with mock agent, verify CLI mock works

import { startCliBridge, stopCliBridge } from "../src/cli-bridge-service.js";

async function main() {
  // 1. Start CLI Bridge
  console.log("[e2e] Starting CLI Bridge on port 37042...");
  const handle = await startCliBridge({ port: 37042, host: "127.0.0.1" });
  console.log(`[e2e] CLI Bridge listening on port ${handle.port}`);

  // 2. Test the bridge directly with a fetch
  const response = await fetch("http://127.0.0.1:37042/cli-exec", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      command: "echo HELLO-FROM-CLI-arthas",
      args: ["arthas"],
      timeoutMs: 10000,
    }),
  });

  const result = await response.json();
  console.log("[e2e] Bridge response:", JSON.stringify(result));

  if (result.ok && result.stdout && result.stdout.includes("HELLO-FROM-CLI-arthas")) {
    console.log("[e2e] ✅ Bridge direct test PASSED");
  } else {
    console.log("[e2e] ❌ Bridge direct test FAILED");
    await stopCliBridge(handle);
    process.exit(1);
  }

  // 3. Test with a command that outputs JSON (use a temp script file for cross-platform)
  const jsonResp = await fetch("http://127.0.0.1:37042/cli-exec", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      command: "node demo/json-echo.js",
      timeoutMs: 10000,
    }),
  });

  const jsonResult = await jsonResp.json();
  console.log("[e2e] Bridge JSON response:", JSON.stringify(jsonResult));

  if (jsonResult.ok && jsonResult.stdout) {
    const parsed = JSON.parse(jsonResult.stdout.trim());
    if (parsed.name === "test" && parsed.value === 42) {
      console.log("[e2e] ✅ Bridge JSON output test PASSED");
    } else {
      console.log("[e2e] ❌ Bridge JSON output test FAILED - parsed:", parsed);
    }
  } else {
    console.log("[e2e] ❌ Bridge JSON output test FAILED");
  }

  // 4. Test timeout behavior
  const timeoutResp = await fetch("http://127.0.0.1:37042/cli-exec", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      command: "ping -n 10 127.0.0.1",
      timeoutMs: 2000,
    }),
  });

  const timeoutResult = await timeoutResp.json();
  console.log("[e2e] Bridge timeout response:", JSON.stringify(timeoutResult));

  if (!timeoutResult.ok && timeoutResult.exitCode === -1) {
    console.log("[e2e] ✅ Bridge timeout test PASSED");
  } else {
    console.log("[e2e] ❌ Bridge timeout test FAILED (expected timeout)");
  }

  // 5. Test 404 for wrong path
  const notFoundResp = await fetch("http://127.0.0.1:37042/wrong-path", { method: "POST" });
  if (notFoundResp.status === 404) {
    console.log("[e2e] ✅ Bridge 404 test PASSED");
  } else {
    console.log("[e2e] ❌ Bridge 404 test FAILED, status:", notFoundResp.status);
  }

  // 6. Test method not allowed
  const methodNotAllowed = await fetch("http://127.0.0.1:37042/cli-exec", { method: "GET" });
  if (methodNotAllowed.status === 405) {
    console.log("[e2e] ✅ Bridge 405 test PASSED");
  } else {
    console.log("[e2e] ❌ Bridge 405 test FAILED, status:", methodNotAllowed.status);
  }

  console.log("[e2e] Bridge-only tests complete. Keeping bridge running for JVM attach test...");
  console.log("[e2e] Bridge port:", handle.port);
  console.log("[e2e] Press Ctrl+C to stop, or run: jrunmock mock attach --pid <PID> --script-dir demo/java-demo --port 37042");

  // Keep running
  process.on("SIGINT", async () => {
    console.log("\n[e2e] Shutting down...");
    await stopCliBridge(handle);
    process.exit(0);
  });
}

main().catch((err) => {
  console.error("[e2e] Error:", err);
  process.exit(1);
});
