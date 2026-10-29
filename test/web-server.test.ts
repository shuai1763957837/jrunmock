import http from "node:http";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const tempRoot = fs.mkdtempSync(path.join(os.tmpdir(), "jmock-web-server-"));
const scriptRoot = path.join(tempRoot, "scripts");
const stateFile = path.join(tempRoot, "state");

vi.mock("../src/config", async () => {
  const actual = await vi.importActual<typeof import("../src/config")>("../src/config");
  return {
    ...actual,
    settings: {
      ...actual.settings,
      web_port: 0,
      resolveMockScriptDir: () => scriptRoot,
      resolveStateDir: () => stateFile,
    },
  };
});

vi.mock("../src/java-utils", async () => {
  const actual = await vi.importActual<typeof import("../src/java-utils")>("../src/java-utils");
  return {
    ...actual,
    listJavaProcesses: vi.fn(() => [{ pid: 1234, main_class: "demo.Main", raw_line: "1234 demo.Main" }]),
  };
});

vi.mock("../src/mock-agent-attach", async () => {
  const actual = await vi.importActual<typeof import("../src/mock-agent-attach")>("../src/mock-agent-attach");
  return {
    ...actual,
    resolveMockAgentEndpoint: vi.fn(() => ({ host: "127.0.0.1", port: 19001, token: "agent-token" })),
    attachMockAgent: vi.fn(async () => ({ success: true, data: { reused: false } })),
  };
});

vi.mock("../src/mock-agent-client", async () => {
  const actual = await vi.importActual<typeof import("../src/mock-agent-client")>("../src/mock-agent-client");
  return {
    ...actual,
    getMockAgentHealth: vi.fn(async () => ({ ok: true, status: "UP" })),
    listMockRules: vi.fn(async () => ({ count: 1, rules: [{ id: "r1", enabled: true, hitCount: 2 }] })),
    getMockMetrics: vi.fn(async () => ({ count: 1, metrics: [{ id: "r1", hitCount: 2 }] })),
    reloadMockRules: vi.fn(async () => ({ ok: true, ruleCount: 1 })),
    resetMockRules: vi.fn(async () => ({ ok: true, ruleCount: 0 })),
    enableMockRule: vi.fn(async (_endpoint, id) => ({ ok: true, id })),
    disableMockRule: vi.fn(async (_endpoint, id) => ({ ok: true, id })),
  };
});

import { startWebServer } from "../src/web-server";

type Started = Awaited<ReturnType<typeof startWebServer>>;

async function request(
  started: Started,
  method: string,
  requestPath: string,
  options?: { host?: string; body?: unknown },
): Promise<{ status: number; body: string; json: Record<string, unknown> }> {
  const response = await fetch(`http://127.0.0.1:${started.port}${requestPath}`, {
    method,
    headers: {
      Host: options?.host ?? `127.0.0.1:${started.port}`,
      ...(options?.body != null ? { "Content-Type": "application/json" } : {}),
    },
    body: options?.body == null ? undefined : JSON.stringify(options.body),
  });
  const body = await response.text();
  const contentType = response.headers.get("content-type") ?? "";
  const json = body && contentType.includes("application/json") ? JSON.parse(body) as Record<string, unknown> : {};
  return { status: response.status, body, json };
}

function rawRequest(
  started: Started,
  method: string,
  requestPath: string,
  options?: { host?: string },
): Promise<{ status: number; body: string; json: Record<string, unknown> }> {
  return new Promise((resolve, reject) => {
    const req = http.request(
      {
        host: "127.0.0.1",
        port: started.port,
        path: requestPath,
        method,
        headers: {
          Host: options?.host ?? `127.0.0.1:${started.port}`,
        },
      },
      (res) => {
        const chunks: Buffer[] = [];
        res.on("data", (chunk) => chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk))));
        res.on("end", () => {
          const body = Buffer.concat(chunks).toString("utf8");
          const json = body ? JSON.parse(body) as Record<string, unknown> : {};
          resolve({ status: res.statusCode ?? 0, body, json });
        });
      },
    );
    req.on("error", reject);
    req.end();
  });
}

describe("web-server", () => {
  let started: Started | null = null;

  beforeEach(() => {
    fs.rmSync(tempRoot, { recursive: true, force: true });
    fs.mkdirSync(scriptRoot, { recursive: true });
    fs.mkdirSync(stateFile, { recursive: true });
    // 脚本路由按 pid 反查挂载目录（mock-agent-<pid>.json 的 script_dir）；预写状态文件指向 scriptRoot。
    fs.writeFileSync(
      path.join(stateFile, "mock-agent-1234.json"),
      JSON.stringify({ pid: 1234, host: "127.0.0.1", port: 19001, script_dir: scriptRoot, agent_jar: "x", attached_at: 0 }),
    );
  });

  afterEach(async () => {
    if (started) {
      await new Promise<void>((resolve) => started!.server.close(() => resolve()));
      started = null;
    }
  });

  it("serves static assets and local API without auth", async () => {
    started = await startWebServer({ port: 0 });

    const index = await request(started, "GET", "/");
    const targets = await request(started, "GET", "/api/targets");

    expect(index.status).toBe(200);
    expect(index.body).toContain("Mock 管理台");
    expect(targets).toMatchObject({
      status: 200,
      json: {
        ok: true,
        targets: [expect.objectContaining({ pid: 1234, mock_attached: true })],
      },
    });
  });

  it("rejects invalid host headers", async () => {
    started = await startWebServer({ port: 0 });

    const response = await rawRequest(started, "GET", "/api/targets", { host: "evil.example" });

    expect(response).toMatchObject({ status: 403, json: { ok: false, code: "invalid_host" } });
  });

  it("routes overview, script CRUD, and validation errors", async () => {
    started = await startWebServer({ port: 0 });

    const overview = await request(started, "GET", "/api/mock/1234/overview");
    const invalid = await request(started, "PUT", "/api/mock/1234/scripts/bad.mock.json", {
      body: { content: "{ \"id\": \"broken\", \"className\": \"A\", \"method\": \"m\" }" },
    });
    const saved = await request(started, "PUT", "/api/mock/1234/scripts/ok.mock.json", {
      body: { content: JSON.stringify({ id: "r1", className: "A", method: "m", returns: 1 }) },
    });
    const scripts = await request(started, "GET", "/api/mock/1234/scripts");

    expect(overview).toMatchObject({
      status: 200,
      json: { ok: true, rules: [expect.objectContaining({ id: "r1" })] },
    });
    expect(invalid).toMatchObject({ status: 400, json: { ok: false, code: "invalid_rules" } });
    expect(saved).toMatchObject({ status: 200, json: { ok: true, file: "ok.mock.json" } });
    expect(scripts).toMatchObject({
      status: 200,
      json: { ok: true, scripts: [expect.objectContaining({ file: "ok.mock.json", ruleCount: 1 })] },
    });
  });
});
