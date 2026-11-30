export type MockAgentEndpoint = {
  host: string;
  port: number;
};

export type MockAgentRequestOptions = MockAgentEndpoint & {
  timeoutSeconds?: number;
};

// /reload and other mutating endpoints retransform matched classes; a short
// default used for /health is not enough and aborts after the agent already applied rules.
const MUTATING_TIMEOUT_SECONDS = 30;

function formatRuleErrorItem(item: unknown): string {
  if (typeof item === "string") {
    return item.trim();
  }
  if (item == null || typeof item !== "object") {
    return String(item);
  }
  const rec = item as Record<string, unknown>;
  const detail = typeof rec.message === "string" && rec.message.trim()
    ? rec.message.trim()
    : typeof rec.error === "string" && rec.error.trim()
      ? rec.error.trim()
      : "";
  const file = typeof rec.file === "string" ? rec.file.trim() : "";
  const id = typeof rec.id === "string" ? rec.id.trim() : "";
  const where = [file, id ? "[" + id + "]" : ""].filter(Boolean).join(" ");
  if (where && detail) {
    return where + ": " + detail;
  }
  return detail || where || JSON.stringify(item);
}

function formatMockAgentErrorDetails(errors: unknown): string {
  if (typeof errors === "string") {
    return errors.trim();
  }
  if (Array.isArray(errors)) {
    return errors.map(formatRuleErrorItem).filter(Boolean).join("; ");
  }
  if (errors != null && typeof errors === "object") {
    return JSON.stringify(errors);
  }
  return "";
}

function formatMockAgentErrorMessage(payload: Record<string, unknown>, status: number, statusText: string): string {
  if (typeof payload.message === "string" && payload.message.trim()) {
    return payload.message.trim();
  }
  const code = typeof payload.code === "string" ? payload.code.trim() : "";
  const details = formatMockAgentErrorDetails(payload.errors);
  if (code && details) {
    return code + ": " + details;
  }
  if (details) {
    return details;
  }
  if (code) {
    return code;
  }
  return statusText || `Mock agent request failed with HTTP ${status}.`;
}

export class MockAgentHttpError extends Error {
  status: number;
  code: string;
  errors?: unknown;
  payload: Record<string, unknown>;

  constructor(status: number, payload: Record<string, unknown>, statusText: string) {
    const code = typeof payload.code === "string" && payload.code.trim() ? payload.code : "mock_agent_http_error";
    const message = formatMockAgentErrorMessage(payload, status, statusText);
    super(message);
    this.status = status;
    this.code = code;
    this.errors = payload.errors;
    this.payload = payload;
  }
}

function endpointBaseUrl(endpoint: MockAgentEndpoint): string {
  return `http://${endpoint.host}:${endpoint.port}`;
}

async function requestMockAgent(
  endpoint: MockAgentRequestOptions,
  method: "GET" | "POST",
  path: string,
  body?: Record<string, unknown>,
): Promise<Record<string, unknown>> {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), (endpoint.timeoutSeconds ?? 2) * 1000);
  try {
    const headers: Record<string, string> = {};
    if (body != null) {
      headers["Content-Type"] = "application/json";
    }
    const response = await fetch(`${endpointBaseUrl(endpoint)}${path}`, {
      method,
      headers,
      body: body == null ? undefined : JSON.stringify(body),
      signal: controller.signal,
    });
    const text = await response.text();
    const payload = text ? JSON.parse(text) as unknown : {};
    if (typeof payload !== "object" || payload == null || Array.isArray(payload)) {
      throw new Error(`Mock agent returned invalid payload for ${method} ${path}.`);
    }
    if (!response.ok) {
      throw new MockAgentHttpError(response.status, payload as Record<string, unknown>, response.statusText);
    }
    return payload as Record<string, unknown>;
  } finally {
    clearTimeout(timeout);
  }
}

function withMutatingTimeout(endpoint: MockAgentRequestOptions): MockAgentRequestOptions {
  return { ...endpoint, timeoutSeconds: endpoint.timeoutSeconds ?? MUTATING_TIMEOUT_SECONDS };
}

export async function getMockAgentHealth(endpoint: MockAgentRequestOptions): Promise<Record<string, unknown>> {
  return await requestMockAgent(endpoint, "GET", "/health");
}

export async function listMockRules(endpoint: MockAgentRequestOptions): Promise<Record<string, unknown>> {
  return await requestMockAgent(endpoint, "GET", "/rules");
}

export async function getMockMetrics(endpoint: MockAgentRequestOptions): Promise<Record<string, unknown>> {
  return await requestMockAgent(endpoint, "GET", "/metrics");
}

export async function reloadMockRules(endpoint: MockAgentRequestOptions, scriptDir?: string): Promise<Record<string, unknown>> {
  const dir = scriptDir?.trim();
  return await requestMockAgent(
    withMutatingTimeout(endpoint),
    "POST",
    "/reload",
    dir ? { scriptDir: dir } : undefined,
  );
}

export async function enableMockRule(endpoint: MockAgentRequestOptions, id: string): Promise<Record<string, unknown>> {
  return await requestMockAgent(withMutatingTimeout(endpoint), "POST", "/enable", { id });
}

export async function disableMockRule(endpoint: MockAgentRequestOptions, id: string): Promise<Record<string, unknown>> {
  return await requestMockAgent(withMutatingTimeout(endpoint), "POST", "/disable", { id });
}

export async function deleteMockRule(endpoint: MockAgentRequestOptions, id: string): Promise<Record<string, unknown>> {
  return await requestMockAgent(withMutatingTimeout(endpoint), "POST", "/delete", { id });
}

export async function resetMockRules(endpoint: MockAgentRequestOptions): Promise<Record<string, unknown>> {
  return await requestMockAgent(withMutatingTimeout(endpoint), "POST", "/reset");
}

export async function invokeBean(
  endpoint: MockAgentRequestOptions,
  payload: { interface: string; method: string; parameterTypes: string[]; args: unknown[] },
): Promise<Record<string, unknown>> {
  return await requestMockAgent(
    withMutatingTimeout(endpoint),
    "POST",
    "/invoke",
    payload as unknown as Record<string, unknown>,
  );
}

export const __testing = {
  endpointBaseUrl,
  requestMockAgent,
  MUTATING_TIMEOUT_SECONDS,
};
