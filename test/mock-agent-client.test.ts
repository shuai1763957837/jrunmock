import { describe, expect, it, vi } from "vitest";

import { __testing, getMockMetrics, MockAgentHttpError } from "../src/mock-agent-client";

function jsonResponse(payload: Record<string, unknown>, init?: ResponseInit): Response {
  return new Response(JSON.stringify(payload), {
    status: init?.status ?? 200,
    statusText: init?.statusText,
    headers: { "Content-Type": "application/json" },
  });
}

describe("mock-agent-client", () => {
  it("preserves structured agent errors", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => jsonResponse(
      { ok: false, code: "invalid_rules", errors: [{ file: "bad.mock.json", message: "bad" }] },
      { status: 400, statusText: "Bad Request" },
    )));

    await expect(__testing.requestMockAgent({ host: "127.0.0.1", port: 1 }, "POST", "/reload")).rejects.toMatchObject({
      status: 400,
      code: "invalid_rules",
      errors: [{ file: "bad.mock.json", message: "bad" }],
    });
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
