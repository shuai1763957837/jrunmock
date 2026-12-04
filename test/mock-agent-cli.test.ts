import fs from "node:fs";
import os from "node:os";
import path from "node:path";

import { beforeEach, describe, expect, it, vi } from "vitest";

const spawnMock = vi.fn(() => ({ pid: 777, unref: vi.fn(), on: vi.fn() }));

vi.mock("node:child_process", async () => {
  const actual = await vi.importActual<typeof import("node:child_process")>("node:child_process");
  return {
    ...actual,
    spawn: spawnMock,
  };
});

vi.mock("../src/java-utils", async () => {
  const actual = await vi.importActual<typeof import("../src/java-utils")>("../src/java-utils");
  return {
    ...actual,
    resolveAttachJavaPath: vi.fn(() => "java"),
    // Fixture pids such as 1234 are not live processes; let the pre-launch pid check pass.
    pidExists: vi.fn(() => true),
  };
});

function makeTempDir(): string {
  return fs.mkdtempSync(path.join(os.tmpdir(), "jmock-mock-cli-"));
}

async function importCli(env: Record<string, string>): Promise<typeof import("../src/cli")> {
  vi.resetModules();
  for (const [key, value] of Object.entries(env)) {
    vi.stubEnv(key, value);
  }
  return await import("../src/cli");
}

function jsonResponse(payload: Record<string, unknown>, init?: ResponseInit): Response {
  return new Response(JSON.stringify(payload), {
    status: init?.status ?? 200,
    headers: { "Content-Type": "application/json" },
  });
}

describe("mock-agent cli", () => {
  beforeEach(() => {
    vi.unstubAllEnvs();
    spawnMock.mockClear();
    vi.stubGlobal("fetch", vi.fn());
  });

  it("should attach mock agent and render jm public payload", async () => {
    const tempDir = makeTempDir();
    const jarPath = path.join(tempDir, "jmock-agent.jar");
    const scriptDir = path.join(tempDir, "scripts");
    fs.writeFileSync(jarPath, "jar", "utf8");
    fs.mkdirSync(scriptDir);
    const fetchMock = vi.mocked(fetch);
    fetchMock.mockResolvedValue(jsonResponse({ ok: true, status: "UP" }));
    const { executeCli } = await importCli({
      JM_MOCK_AGENT_JAR: jarPath,
      JM_STATE_DIR: tempDir,
      JM_ATTACH_TIMEOUT_SECONDS: "1",
    });

    const result = await executeCli([
      "mock",
      "attach",
      "--pid",
      "1234",
      "--script-dir",
      scriptDir,
      "--port",
      "19001",
    ]);
    const payload = JSON.parse(result.output);

    expect(result.exitCode).toBe(0);
    expect(payload).toMatchObject({
      success: true,
      pid: 1234,
      data: {
        pid: 1234,
        script_dir: path.resolve(scriptDir),
        agent_endpoint: "http://127.0.0.1:19001",
        reused: false,
      },
    });
    expect(spawnMock).toHaveBeenCalled();
    expect(spawnMock.mock.calls[0][0]).toBe("java");
    const spawnedArgs = spawnMock.mock.calls[0][1] as string[];
    expect(spawnedArgs).toEqual(expect.arrayContaining([
      "-jar",
      jarPath,
      "--pid",
      "1234",
      "--script-dir",
      path.resolve(scriptDir),
      "--port",
      "19001",
      "--status-file",
    ]));
    expect(spawnedArgs.find((arg) => arg.includes("mock-agent-1234.json"))).toBeTruthy();
    expect(spawnMock.mock.calls[0][2]).toEqual(expect.objectContaining({ detached: true, windowsHide: true }));
    expect(fetchMock).toHaveBeenCalledWith(
      "http://127.0.0.1:19001/health",
      expect.objectContaining({ method: "GET" }),
    );
  });

  it("should reuse healthy mock agent from status file", async () => {
    const tempDir = makeTempDir();
    const jarPath = path.join(tempDir, "jmock-agent.jar");
    const scriptDir = path.join(tempDir, "scripts");
    const stateDir = path.join(tempDir, "state");
    fs.writeFileSync(jarPath, "jar", "utf8");
    fs.mkdirSync(scriptDir);
    fs.mkdirSync(stateDir, { recursive: true });
    fs.writeFileSync(
      path.join(stateDir, "mock-agent-1234.json"),
      JSON.stringify({
        pid: 1234,
        host: "127.0.0.1",
        port: 19001,
        script_dir: path.resolve(scriptDir),
        agent_jar: jarPath,
        attached_at: 1,
      }),
      "utf8",
    );
    vi.mocked(fetch).mockImplementation(async () => jsonResponse({ ok: true, reused: true }));
    const { executeCli } = await importCli({
      JM_MOCK_AGENT_JAR: jarPath,
      JM_STATE_DIR: stateDir,
    });

    const result = await executeCli([
      "mock",
      "attach",
      "--pid",
      "1234",
      "--script-dir",
      scriptDir,
      "--port",
      "19001",
    ]);
    const payload = JSON.parse(result.output);

    expect(result.exitCode).toBe(0);
    expect(payload.data.reused).toBe(true);
    expect(spawnMock).not.toHaveBeenCalled();
  });

  it("should route mock control commands to local HTTP API", async () => {
    const tempDir = makeTempDir();
    const stateDir = path.join(tempDir, "state");
    fs.mkdirSync(stateDir, { recursive: true });
    fs.writeFileSync(
      path.join(stateDir, "mock-agent-2222.json"),
      JSON.stringify({
        pid: 2222,
        host: "127.0.0.1",
        port: 19111,
        script_dir: path.join(tempDir, "scripts"),
        agent_jar: path.join(tempDir, "jmock-agent.jar"),
        attached_at: 1,
      }),
      "utf8",
    );
    const fetchMock = vi.mocked(fetch);
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ rules: [{ id: "r1" }] }))
      .mockResolvedValueOnce(jsonResponse({ reloaded: true }))
      .mockResolvedValueOnce(jsonResponse({ id: "r1", enabled: true }))
      .mockResolvedValueOnce(jsonResponse({ id: "r1", enabled: false }))
      .mockResolvedValueOnce(jsonResponse({ reset: true }));
    const { executeCli } = await importCli({ JM_STATE_DIR: stateDir });

    const list = await executeCli(["mock", "list", "--pid", "2222"]);
    await executeCli(["mock", "reload", "--pid", "2222"]);
    await executeCli(["mock", "enable", "--pid", "2222", "--id", "r1"]);
    await executeCli(["mock", "disable", "--pid", "2222", "--id", "r1"]);
    await executeCli(["mock", "reset", "--pid", "2222"]);

    expect(JSON.parse(list.output)).toMatchObject({
      success: true,
      pid: 2222,
      data: {
        agent_endpoint: "http://127.0.0.1:19111",
        rules: [{ id: "r1" }],
      },
    });
    expect(fetchMock).toHaveBeenNthCalledWith(
      1,
      "http://127.0.0.1:19111/rules",
      expect.objectContaining({ method: "GET" }),
    );
    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      "http://127.0.0.1:19111/reload",
      expect.objectContaining({ method: "POST" }),
    );
    expect(fetchMock).toHaveBeenNthCalledWith(
      3,
      "http://127.0.0.1:19111/enable",
      expect.objectContaining({ body: JSON.stringify({ id: "r1" }) }),
    );
    expect(fetchMock).toHaveBeenNthCalledWith(
      4,
      "http://127.0.0.1:19111/disable",
      expect.objectContaining({ body: JSON.stringify({ id: "r1" }) }),
    );
    expect(fetchMock).toHaveBeenNthCalledWith(
      5,
      "http://127.0.0.1:19111/reset",
      expect.objectContaining({ method: "POST" }),
    );
  });

  it("should validate required mock command options", async () => {
    const { executeCli } = await importCli({ JM_STATE_DIR: makeTempDir() });

    // --format was removed (unified JSON output); omit it so the required-flag
    // validation (not the unknown-option check) is what surfaces.
    const missingPid = await executeCli(["mock", "list"]);
    const missingId = await executeCli(["mock", "enable", "--pid", "1"]);
    // An unknown --format is still rejected as an unknown option.
    const invalidFormat = await executeCli(["mock", "reset", "--pid", "1", "--format", "xml"]);

    expect(missingPid.exitCode).toBe(5);
    expect(JSON.parse(missingPid.output).message).toContain("--pid");
    expect(missingId.exitCode).toBe(5);
    expect(JSON.parse(missingId.output).message).toContain("--id");
    expect(invalidFormat.exitCode).toBe(5);
    expect(JSON.parse(invalidFormat.output).message).toContain("--format");
  });
});
