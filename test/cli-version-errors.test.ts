import fs from "node:fs";
import os from "node:os";
import path from "node:path";

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

function makeTempDir(): string {
  return fs.mkdtempSync(path.join(os.tmpdir(), "jrunmock-cli-errors-"));
}

async function importCli(env: Record<string, string>): Promise<typeof import("../src/cli")> {
  vi.resetModules();
  for (const [key, value] of Object.entries(env)) {
    vi.stubEnv(key, value);
  }
  return await import("../src/cli");
}

describe("jrunmock --version", () => {
  it.each(["--version", "-v", "-V", "version"])("prints package version for %s", async (flag) => {
    const { executeCli } = await import("../src/cli");
    const pkg = JSON.parse(fs.readFileSync(path.join(__dirname, "..", "package.json"), "utf8")) as { version: string };
    const result = await executeCli([flag]);
    expect(result.exitCode).toBe(0);
    expect(result.output).toBe(pkg.version);
    expect(result.output).not.toContain("No such command");
  });
});

describe("cli error codes", () => {
  let tempDir: string;

  beforeEach(() => {
    vi.unstubAllEnvs();
    tempDir = makeTempDir();
  });

  afterEach(() => {
    fs.rmSync(tempDir, { recursive: true, force: true });
    vi.unstubAllGlobals();
  });

  it("reports missing --pid with missing_pid", async () => {
    const { executeCli } = await importCli({ JM_STATE_DIR: tempDir });
    const result = await executeCli(["mock", "list"]);
    const payload = JSON.parse(result.output);
    expect(payload.error.code).toBe("missing_pid");
    expect(payload.error.suggested_next_actions.length).toBeGreaterThan(0);
  });

  it("reports invalid --pid with invalid_argument", async () => {
    const { executeCli } = await importCli({ JM_STATE_DIR: tempDir });
    const result = await executeCli(["mock", "list", "--pid", "abc"]);
    expect(JSON.parse(result.output).error.code).toBe("invalid_argument");
  });

  it("reports unknown option with invalid_argument", async () => {
    const { executeCli } = await importCli({ JM_STATE_DIR: tempDir });
    const result = await executeCli(["mock", "list", "--pid", "1", "--bogus"]);
    expect(JSON.parse(result.output).error.code).toBe("invalid_argument");
  });

  it("reports a nonexistent pid with pid_not_found instead of fetch failed", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => {
      throw new TypeError("fetch failed");
    }));
    const { executeCli } = await importCli({ JM_STATE_DIR: tempDir });
    const result = await executeCli(["mock", "list", "--pid", "999999"]);
    const payload = JSON.parse(result.output);
    expect(payload.error.code).toBe("pid_not_found");
    expect(payload.message).toContain("does not exist");
    expect(payload.message).not.toBe("fetch failed");
    expect(payload.pid).toBe(999999);
  });

  it("includes the pid when enable fails and --id is present", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => {
      throw new TypeError("fetch failed");
    }));
    const { executeCli } = await importCli({ JM_STATE_DIR: tempDir });
    const result = await executeCli(["mock", "enable", "--pid", String(process.pid), "--id", "rule-a"]);
    const payload = JSON.parse(result.output);
    expect(payload.error.code).toBe("mock_agent_unreachable");
    expect(payload.pid).toBe(process.pid);
  });

  it("reports an alive pid without an agent as mock_agent_unreachable", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => {
      throw new TypeError("fetch failed");
    }));
    const { executeCli } = await importCli({ JM_STATE_DIR: tempDir });
    const result = await executeCli(["mock", "list", "--pid", String(process.pid)]);
    expect(JSON.parse(result.output).error.code).toBe("mock_agent_unreachable");
  });

  it.each([
    ["duplicate id: rule-a", "duplicate_rule_id"],
    ["failed to parse json: Unexpected character", "invalid_script_json"],
    ["className is required", "invalid_rules"],
  ])("keeps agent rule error detail %s as %s", async (detail, expected) => {
    vi.stubGlobal("fetch", vi.fn(async () => new Response(
      JSON.stringify({ ok: false, code: "invalid_rules", errors: [{ file: "a.mock.json", message: detail }] }),
      { status: 400, headers: { "Content-Type": "application/json" } },
    )));
    const { executeCli } = await importCli({ JM_STATE_DIR: tempDir });
    const result = await executeCli(["mock", "reload", "--pid", String(process.pid)]);
    const payload = JSON.parse(result.output);
    expect(payload.error.code).toBe(expected);
    expect(payload.message).toContain(detail);
  });

  it("rejects attach when --script-dir does not exist and does not write status", async () => {
    const { executeCli } = await importCli({ JM_STATE_DIR: tempDir });
    const missing = path.join(tempDir, "not-exist");
    const result = await executeCli(["mock", "attach", "--pid", String(process.pid), "--script-dir", missing]);
    const payload = JSON.parse(result.output);
    expect(result.exitCode).toBe(4);
    expect(payload.success).toBe(false);
    expect(payload.error.code).toBe("script_dir_not_found");
    expect(fs.existsSync(path.join(tempDir, `mock-agent-${process.pid}.json`))).toBe(false);
  });

  it("rejects attach for a nonexistent pid before launching java", async () => {
    const scripts = path.join(tempDir, "scripts");
    fs.mkdirSync(scripts);
    const { executeCli } = await importCli({ JM_STATE_DIR: tempDir });
    const result = await executeCli(["mock", "attach", "--pid", "999999", "--script-dir", scripts]);
    const payload = JSON.parse(result.output);
    expect(payload.error.code).toBe("pid_not_found");
    expect(payload.message).toContain("does not exist");
    expect(fs.existsSync(path.join(tempDir, "mock-agent-999999.attach.log"))).toBe(false);
  });
});
