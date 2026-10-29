import { ErrorResult } from "./models";

const ANSI_ESCAPE_RE = /\x1b\[[0-9;]*[A-Za-z]/g;

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

export function renderResult(data: unknown): string {
  const payload = sanitizePayload(toPayload(data));
  return JSON.stringify(payload, null, 2);
}

export function toPayload(data: unknown): unknown {
  if (
    data &&
    typeof data === "object" &&
    "toDict" in data &&
    typeof (data as { toDict: () => unknown }).toDict === "function"
  ) {
    return (data as { toDict: () => unknown }).toDict();
  }
  return data;
}

export function sanitizePayload(data: unknown): unknown {
  if (Array.isArray(data)) {
    return data.map((item) => sanitizePayload(item));
  }
  if (isPlainObject(data)) {
    const sanitized: Record<string, unknown> = {};
    for (const [key, value] of Object.entries(data)) {
      sanitized[key] = sanitizePayload(value);
    }
    return sanitized;
  }
  if (typeof data === "string") {
    return sanitizeText(data);
  }
  return data;
}

export function sanitizeText(text: string): string {
  return text.replace(ANSI_ESCAPE_RE, "").replace(/\r\n/g, "\n").replace(/\r/g, "\n").trim();
}

function compactObject(input: Record<string, unknown>): Record<string, unknown> {
  const output: Record<string, unknown> = {};
  for (const [key, value] of Object.entries(input)) {
    if (value === undefined) {
      continue;
    }
    if (isPlainObject(value) && Object.keys(value).length === 0) {
      continue;
    }
    output[key] = value;
  }
  return output;
}

function publicErrorPayload(payload: Record<string, unknown>): Record<string, unknown> {
  const details = isPlainObject(payload.details) ? payload.details : {};
  const error = compactObject({
    code: payload.error_code ?? "unknown_error",
    type: payload.error_type,
    category: payload.category ?? "runtime",
    retryable: payload.retryable ?? false,
    suggested_next_actions: Array.isArray(payload.suggested_next_actions) ? payload.suggested_next_actions : [],
    details,
  });
  return compactObject({
    success: false,
    pid: payload.pid,
    message: payload.message,
    error,
  });
}

const GENERIC_SUCCESS_MESSAGES = new Set([
  "ok",
  "command success",
  "exec success",
  "dashboard success",
  "mock command success",
]);

export function toPublicResultPayload(payload: Record<string, unknown>): Record<string, unknown> {
  if (payload.success === false) {
    return publicErrorPayload(payload);
  }
  if (payload.success !== true) {
    return payload;
  }
  if ("port" in payload || "session_count" in payload || "job_count" in payload || "job" in payload || "jobs" in payload) {
    return payload;
  }

  let data: Record<string, unknown> = {};
  if (isPlainObject(payload.data)) {
    data = payload.data;
  }

  const message = typeof payload.message === "string" ? payload.message : undefined;
  const meaningfulMessage = message && !GENERIC_SUCCESS_MESSAGES.has(message) ? message : undefined;

  const result = compactObject({
    success: true,
    pid: payload.pid,
    message: meaningfulMessage,
  });
  result.data = data;
  return result;
}

export function errorResult(
  message: string,
  exitCode: number,
  errorType: string,
  details?: Record<string, unknown>,
): ErrorResult {
  return {
    success: false,
    message,
    exit_code: exitCode,
    error_type: errorType,
    error_code: "unknown_error",
    category: "runtime",
    retryable: false,
    suggested_next_actions: [],
    details: details ?? {},
  };
}
