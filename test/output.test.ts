import { describe, expect, it } from "vitest";

import {
  errorResult,
  renderResult,
  sanitizePayload,
  sanitizeText,
  toPublicResultPayload,
} from "../src/output";

describe("output", () => {
  it("should sanitize plain text", () => {
    expect(sanitizeText("\x1b[31mhello\x1b[0m\r\n")).toBe("hello");
  });

  it("should sanitize nested payload strings", () => {
    const payload = sanitizePayload({
      message: "\x1b[31mok\x1b[0m",
      data: {
        output: "\x1b[31mraw\x1b[0m",
      },
      nested: {
        line: "\x1b[32mline\x1b[0m",
      },
    }) as Record<string, unknown>;

    expect(payload.message).toBe("ok");
    expect((payload.data as Record<string, unknown>).output).toBe("raw");
    expect((payload.nested as Record<string, unknown>).line).toBe("line");
  });

  it("should render payloads as unified JSON output", () => {
    const renderedDetails = renderResult({
      success: true,
      details: {
        pid: 1,
      },
    });
    const parsed = JSON.parse(renderedDetails);
    expect(parsed.success).toBe(true);
    expect(parsed.details.pid).toBe(1);

    const renderedJson = renderResult({
      success: true,
      message: "ok",
    });
    expect(JSON.parse(renderedJson)).toEqual({
      success: true,
      message: "ok",
    });
  });

  it("should build typed error results", () => {
    const result = errorResult("boom", 5, "AttachError");
    expect(result.success).toBe(false);
    expect(result.exit_code).toBe(5);
    expect(result.error_type).toBe("AttachError");
  });

  it("should compact public success payloads", () => {
    const payload = toPublicResultPayload({
      success: true,
      pid: 42,
      message: "mock command success",
      data: { agent_endpoint: "http://127.0.0.1:18663" },
    });
    expect(payload.success).toBe(true);
    expect(payload.pid).toBe(42);
    expect(payload.data).toEqual({ agent_endpoint: "http://127.0.0.1:18663" });
  });

  it("should wrap public error payloads", () => {
    const payload = toPublicResultPayload({
      success: false,
      message: "attach failed",
      exit_code: 4,
      error_type: "AttachError",
      error_code: "mock_agent_attach_failed",
      category: "runtime",
      retryable: true,
      suggested_next_actions: ["retry"],
      details: {},
    });
    expect(payload.success).toBe(false);
    expect(payload.message).toBe("attach failed");
    expect((payload.error as Record<string, unknown>).type).toBe("AttachError");
  });
});
