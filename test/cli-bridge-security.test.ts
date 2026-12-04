import http from "node:http";

import { afterAll, beforeAll, describe, expect, it } from "vitest";

import {
  bridgeContentTypeAllowed,
  bridgeHostAllowed,
  bridgeOriginAllowed,
  needsWindowsShell,
  startCliBridge,
  type CliBridgeHandle,
} from "../src/cli-bridge-service";

type Reply = { status: number; body: Record<string, unknown> };

function post(port: number, headers: Record<string, string>, body: string): Promise<Reply> {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: "127.0.0.1", port, method: "POST", path: "/cli-exec", headers }, (res) => {
      const chunks: Buffer[] = [];
      res.on("data", (chunk: Buffer) => chunks.push(chunk));
      res.on("end", () => {
        const text = Buffer.concat(chunks).toString("utf8");
        resolve({ status: res.statusCode ?? 0, body: text ? JSON.parse(text) as Record<string, unknown> : {} });
      });
    });
    req.on("error", reject);
    req.end(body);
  });
}

describe("cli-bridge request guards", () => {
  it("allows loopback Host headers only", () => {
    expect(bridgeHostAllowed("127.0.0.1:37042")).toBe(true);
    expect(bridgeHostAllowed("localhost")).toBe(true);
    expect(bridgeHostAllowed("[::1]:37042")).toBe(true);
    expect(bridgeHostAllowed("evil.example")).toBe(false);
    expect(bridgeHostAllowed(undefined)).toBe(false);
  });

  it("allows missing Origin and loopback Origin only", () => {
    expect(bridgeOriginAllowed(undefined)).toBe(true);
    expect(bridgeOriginAllowed("http://127.0.0.1:18680")).toBe(true);
    expect(bridgeOriginAllowed("http://localhost:3000")).toBe(true);
    expect(bridgeOriginAllowed("http://[::1]:37042")).toBe(true);
    expect(bridgeOriginAllowed("http://evil.example")).toBe(false);
    expect(bridgeOriginAllowed("null")).toBe(false);
  });

  it("requires application/json content type", () => {
    expect(bridgeContentTypeAllowed("application/json; charset=utf-8")).toBe(true);
    expect(bridgeContentTypeAllowed("text/plain")).toBe(false);
    expect(bridgeContentTypeAllowed("application/x-www-form-urlencoded")).toBe(false);
    expect(bridgeContentTypeAllowed(undefined)).toBe(false);
  });

  it("uses a Windows shell only for .cmd/.bat commands", () => {
    expect(needsWindowsShell("tool.cmd", "win32")).toBe(true);
    expect(needsWindowsShell("tool.bat", "win32")).toBe(true);
    expect(needsWindowsShell("C:\\Windows\\System32\\cmd.exe", "win32")).toBe(false);
    expect(needsWindowsShell("anything", "linux")).toBe(false);
  });
});

describe("cli-bridge HTTP enforcement", () => {
  let bridge: CliBridgeHandle;
  const harmless = JSON.stringify({ command: process.platform === "win32" ? "cmd /c echo bridge-ok" : "echo bridge-ok" });

  beforeAll(async () => {
    bridge = await startCliBridge({ port: 0 });
  });

  afterAll(async () => {
    await bridge.close();
  });

  it("executes a harmless command for a local JSON request without Origin", async () => {
    const reply = await post(bridge.port, { "Content-Type": "application/json" }, harmless);
    expect(reply.status).toBe(200);
    expect(reply.body.ok).toBe(true);
    expect(String(reply.body.stdout)).toContain("bridge-ok");
  });

  it("rejects forged Host", async () => {
    const reply = await post(bridge.port, { Host: "evil.example", "Content-Type": "application/json" }, harmless);
    expect(reply.status).toBe(403);
  });

  it("rejects cross-site Origin", async () => {
    const reply = await post(bridge.port, { Origin: "http://evil.example", "Content-Type": "application/json" }, harmless);
    expect(reply.status).toBe(403);
  });

  it("rejects text/plain simple requests", async () => {
    const reply = await post(bridge.port, { "Content-Type": "text/plain", Origin: "http://evil.example" }, harmless);
    expect(reply.status).toBe(403);
    const noOrigin = await post(bridge.port, { "Content-Type": "text/plain" }, harmless);
    expect(noOrigin.status).toBe(415);
  });
});
