export type MockAgentEndpoint = {
  host: string;
  port: number;
};

export type MockAgentRequestOptions = MockAgentEndpoint & {
  timeoutSeconds?: number;
};

export class MockAgentHttpError extends Error {
  status: number;
  code: string;
  errors?: unknown;
  payload: Record<string, unknown>;

  constructor(status: number, payload: Record<string, unknown>, statusText: string) {
    const code = typeof payload.code === "string" && payload.code.trim() ? payload.code : "mock_agent_http_error";
    const message = typeof payload.message === "string" && payload.message.trim()
      ? payload.message
      : statusText || `Mock agent request failed with HTTP ${status}.`;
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

export async function getMockAgentHealth(endpoint: MockAgentRequestOptions): Promise<Record<string, unknown>> {
  return await requestMockAgent(endpoint, "GET", "/health");
}

export async function listMockRules(endpoint: MockAgentRequestOptions): Promise<Record<string, unknown>> {
  return await requestMockAgent(endpoint, "GET", "/rules");
}

export async function getMockMetrics(endpoint: MockAgentRequestOptions): Promise<Record<string, unknown>> {
  return await requestMockAgent(endpoint, "GET", "/metrics");
}

export async function reloadMockRules(endpoint: MockAgentRequestOptions): Promise<Record<string, unknown>> {
  return await requestMockAgent(endpoint, "POST", "/reload");
}

export async function enableMockRule(endpoint: MockAgentRequestOptions, id: string): Promise<Record<string, unknown>> {
  return await requestMockAgent(endpoint, "POST", "/enable", { id });
}

export async function disableMockRule(endpoint: MockAgentRequestOptions, id: string): Promise<Record<string, unknown>> {
  return await requestMockAgent(endpoint, "POST", "/disable", { id });
}

export async function deleteMockRule(endpoint: MockAgentRequestOptions, id: string): Promise<Record<string, unknown>> {
  return await requestMockAgent(endpoint, "POST", "/delete", { id });
}

export async function resetMockRules(endpoint: MockAgentRequestOptions): Promise<Record<string, unknown>> {
  return await requestMockAgent(endpoint, "POST", "/reset");
}

export async function invokeBean(
  endpoint: MockAgentRequestOptions,
  payload: { interface: string; method: string; parameterTypes: string[]; args: unknown[] },
): Promise<Record<string, unknown>> {
  return await requestMockAgent(endpoint, "POST", "/invoke", payload as unknown as Record<string, unknown>);
}

export const __testing = {
  endpointBaseUrl,
  requestMockAgent,
};
