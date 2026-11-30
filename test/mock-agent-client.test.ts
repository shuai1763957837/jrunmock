import { describe, expect, it, vi, afterEach } from "vitest";

import { __testing, getMockAgentHealth, getMockMetrics, MockAgentHttpError, reloadMockRules } from "../src/mock-agent-client";

function jsonResponse(payload: Record<string, unknown>, init?: ResponseInit): Response {
  return new Response(JSON.stringify(payload), {
    status: init?.status ?? 200,
    statusText: init?.statusText,
    headers: { "Content-Type": "application/json" },
  });
}

describe("mock-agent-client", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("preserves structured agent errors", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => jsonResponse(
      { ok: false, code: "invalid_rules", errors: [{ file: "bad.mock.json", message: "bad" }] },
      { status: 400, statusText: "Bad Request" },
    )));

    await expect(__testing.requestMockAgent({ host: "127.0.0.1", port: 1 }, "POST", "/reload")).rejects.toMatchObject({
      status: 400,
      code: "invalid_rules",
      message: "invalid_rules: bad.mock.json: bad",
      errors: [{ file: "bad.mock.json", message: "bad" }],
    });
  });

  it("does not fall back to HTTP statusText when agent errors have no message", () => {
    const error = new MockAgentHttpError(
      400,
      { ok: false, code: "invalid_rules", errors: [{ file: "a.mock.json", id: "dup", message: "duplicate id: dup" }] },
      "Bad Request",
    );
    expect(error.message).toBe("invalid_rules: a.mock.json [dup]: duplicate id: dup");
    expect(error.message).not.toBe("Bad Request");
  });

  it("gives /reload a 30s timeout so retransform can finish", async () => {
    const timeouts: number[] = [];
    const originalSetTimeout = setTimeout;
    vi.stubGlobal("setTimeout", ((fn: TimerHandler, ms?: number, ...args: unknown[]) => {
      if (typeof ms === "number") {
        timeouts.push(ms);
      }
      return originalSetTimeout(fn as never, ms as never, ...args as never);
    }) as typeof setTimeout);
    const fetchMock = vi.fn(async () => jsonResponse({ ok: true, ruleCount: 1 }));
    vi.stubGlobal("fetch", fetchMock);

    await reloadMockRules({ host: "127.0.0.1", port: 19001 });
    expect(fetchMock).toHaveBeenCalledWith(
      "http://127.0.0.1:19001/reload",
      expect.objectContaining({ method: "POST" }),
    );
    expect(timeouts).toContain(30_000);
  });

  it("keeps /health on the short default timeout", async () => {
    const timeouts: number[] = [];
    const originalSetTimeout = setTimeout;
    vi.stubGlobal("setTimeout", ((fn: TimerHandler, ms?: number, ...args: unknown[]) => {
      if (typeof ms === "number") {
        timeouts.push(ms);
      }
      return originalSetTimeout(fn as never, ms as never, ...args as never);
    }) as typeof setTimeout);
    vi.stubGlobal("fetch", vi.fn(async () => jsonResponse({ ok: true, status: "UP" })));

    await getMockAgentHealth({ host: "127.0.0.1", port: 19001 });
    expect(timeouts).toContain(2_000);
    expect(timeouts).not.toContain(30_000);
  });

  it("adds metrics endpoint helper", async () => {
    const fetchMock = vi.fn(async () => jsonResponse({ count: 1, metrics: [{ id: "r1" }] }));
    vi.stubGlobal("fetch", fetchMock);

    await expect(getMockMetrics({ host: "127.0.0.1", port: 19001 })).resolves.toEqual({
      count: 1,
      metrics: [{ id: "r1" }],
    });
    expect(fetchMock).toHaveBeenCalledWith(
      "http://127.0.0.1:19001/metrics",
      expect.objectContaining({ method: "GET" }),
    );
  });

  it("exposes MockAgentHttpError for typed catches", () => {
    const error = new MockAgentHttpError(404, { ok: false, code: "not_found", message: "missing" }, "Not Found");

    expect(error).toBeInstanceOf(Error);
    expect(error).toMatchObject({ status: 404, code: "not_found", message: "missing" });
  });
});
