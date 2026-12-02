import { attachMockAgent, resolveMockAgentEndpoint, resolveMockAgentScriptDir } from "./mock-agent-attach";
import {
  disableMockRule,
  enableMockRule,
  getMockAgentHealth,
  getMockMetrics,
  listMockRules,
  MockAgentHttpError,
  reloadMockRules,
  resetMockRules,
} from "./mock-agent-client";
import { listJavaProcesses } from "./java-utils";
import { deleteMockScript, listMockScripts, readMockScript, writeMockScript } from "./mock-script-store";

export type WebApiRequest = {
  method: string;
  path: string;
  body?: unknown;
};

export type WebApiResponse = {
  status: number;
  body: Record<string, unknown>;
};

function ok(body: Record<string, unknown>): WebApiResponse {
  return { status: 200, body: { ok: true, ...body } };
}

function error(status: number, code: string, message: string, extra?: Record<string, unknown>): WebApiResponse {
  return { status, body: { ok: false, code, message, ...(extra ?? {}) } };
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value != null && !Array.isArray(value);
}

function requireMethod(request: WebApiRequest, expected: string): WebApiResponse | null {
  return request.method === expected ? null : error(405, "method_not_allowed", `Expected ${expected}`);
}

function parsePid(value: string): number {
  const pid = Number.parseInt(value, 10);
  if (!Number.isFinite(pid) || pid <= 0) {
    throw new Error("pid must be a positive integer");
  }
  return pid;
}

function pathParts(requestPath: string): string[] {
  return requestPath.split("/").filter(Boolean).map((part) => decodeURIComponent(part));
}

function firstString(value: unknown): string | null {
  return typeof value === "string" && value.trim() ? value.trim() : null;
}

function normalizeRules(payload: Record<string, unknown>): unknown[] {
  const rules = payload.rules;
  return Array.isArray(rules) ? rules : [];
}

async function targetOverview(pid: number): Promise<WebApiResponse> {
  const endpoint = resolveMockAgentEndpoint(pid);
  const [health, rulesPayload, metricsPayload] = await Promise.all([
    getMockAgentHealth(endpoint),
    listMockRules(endpoint),
    getMockMetrics(endpoint).catch((errorValue: unknown) => {
      if (errorValue instanceof MockAgentHttpError && errorValue.status === 404) {
        return { count: 0, metrics: [] };
      }
      throw errorValue;
    }),
  ]);
  return ok({
    target: { pid, endpoint: `http://${endpoint.host}:${endpoint.port}`, script_dir: resolveMockAgentScriptDir(pid) },
    health,
    rules: normalizeRules(rulesPayload),
    metrics: metricsPayload,
  });
}

async function handleMockRoute(parts: string[], request: WebApiRequest): Promise<WebApiResponse> {
  if (parts.length < 3) {
    return error(404, "not_found", "mock route not found");
  }
  const pid = parsePid(parts[2]);
  const action = parts[3] ?? "";
  if (action === "attach") {
    const methodError = requireMethod(request, "POST");
    if (methodError) return methodError;
    const body = isPlainObject(request.body) ? request.body : {};
    const payload = await attachMockAgent({ pid, scriptDir: firstString(body.scriptDir) });
    return ok({ result: payload });
  }
  if (action === "overview") {
    const methodError = requireMethod(request, "GET");
    return methodError ?? await targetOverview(pid);
  }
  if (action === "scripts") {
    return handleMockScriptRoute(pid, parts, request);
  }
  if (action === "reload" || action === "reset") {
    const methodError = requireMethod(request, "POST");
    if (methodError) return methodError;
    const endpoint = resolveMockAgentEndpoint(pid);
    return ok({ result: action === "reload" ? await reloadMockRules(endpoint) : await resetMockRules(endpoint) });
  }
  if (action === "rule" && parts.length >= 6) {
    const methodError = requireMethod(request, "POST");
    if (methodError) return methodError;
    const endpoint = resolveMockAgentEndpoint(pid);
    const ruleId = parts[4];
    const ruleAction = parts[5];
    if (ruleAction === "enable") {
      return ok({ result: await enableMockRule(endpoint, ruleId) });
    }
    if (ruleAction === "disable") {
      return ok({ result: await disableMockRule(endpoint, ruleId) });
    }
  }
  return error(404, "not_found", "mock route not found");
}

function handleMockScriptRoute(pid: number, parts: string[], request: WebApiRequest): WebApiResponse {
  const scriptDir = resolveMockAgentScriptDir(pid);
  if (!scriptDir) {
    return error(409, "not_attached", "target not attached; attach mock-agent to resolve its script directory");
  }
  const file = parts.slice(4).join("/");
  if (!file) {
    const methodError = requireMethod(request, "GET");
    return methodError ?? ok({ scripts: listMockScripts(scriptDir) });
  }
  if (request.method === "GET") {
    return ok(readMockScript(file, scriptDir));
  }
  if (request.method === "PUT") {
    const body = isPlainObject(request.body) ? request.body : {};
    const content = typeof body.content === "string" ? body.content : "";
    const document = writeMockScript(file, content, scriptDir);
    return {
      status: document.validation.ok ? 200 : 400,
      body: document.validation.ok
        ? { ok: true, ...document }
        : { ok: false, code: "invalid_rules", message: "mock script validation failed", ...document },
    };
  }
  if (request.method === "DELETE") {
    return ok(deleteMockScript(file, scriptDir));
  }
  return error(405, "method_not_allowed", "Expected GET, PUT, or DELETE");
}

export async function dispatchWebApi(request: WebApiRequest): Promise<WebApiResponse> {
  try {
    const parts = pathParts(request.path);
    if (parts[0] !== "api") {
      return error(404, "not_found", "route not found");
    }
    if (parts[1] === "targets") {
      const methodError = requireMethod(request, "GET");
      if (methodError) return methodError;
      const targets = await Promise.all(listJavaProcesses().map(async (target) => {
        const endpoint = resolveMockAgentEndpoint(target.pid);
        const mockAttached = await getMockAgentHealth({ ...endpoint, timeoutSeconds: 0.2 })
          .then(() => true)
          .catch(() => false);
        return {
          ...target,
          mock_attached: mockAttached,
          endpoint: `http://${endpoint.host}:${endpoint.port}`,
        };
      }));
      return ok({ targets });
    }
    if (parts[1] === "mock") {
      return await handleMockRoute(parts, request);
    }
    return error(404, "not_found", "route not found");
  } catch (errorValue) {
    if (errorValue instanceof MockAgentHttpError) {
      return error(errorValue.status, errorValue.code, errorValue.message, { errors: errorValue.errors });
    }
    return error(400, "bad_request", String((errorValue as Error).message));
  }
}
