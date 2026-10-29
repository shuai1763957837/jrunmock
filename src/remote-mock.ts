import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { spawn, spawnSync, type ChildProcessWithoutNullStreams } from "node:child_process";
import { createHash } from "node:crypto";

import { settings } from "./config";
import { EXIT_CODE_EXEC_ERROR } from "./constants";
import { discoverEnvironment } from "./java-utils";
import { resolveMockAgentJar } from "./mock-agent-attach";
import { REMOTE_MOCK_HELPER_SOURCE } from "./remote-mock-helper-source";

export type RemoteMockThrowSpec = {
  className: string;
  message?: string;
};

export type RemoteMockScriptSpec = {
  mvel: string;
};

export type RemoteMockRule = {
  id: string;
  className: string;
  method: string;
  parameterTypes: string[];
  when: string;
  enabled: boolean;
  priority: number;
  maxHits: number;
  timeoutMs: number;
  observe?: boolean;
  expandDepth?: number;
  returns?: unknown;
  throws?: RemoteMockThrowSpec;
  script?: RemoteMockScriptSpec;
};

export type RemoteMockOptions = {
  host: string;
  port: number;
  rules: RemoteMockRule[];
  ttlSeconds: number;
  timeoutMs: number;
};

type HelperEvent =
  | { type: "ready" }
  | { type: "done" }
  | { type: "applied"; ruleId: string; action: string; hit: number }
  | { type: "observing"; ruleId: string; hit: number }
  | { type: "observed"; ruleId: string; snapshot: Record<string, unknown> }
  | { type: "failed"; ruleId: string; message: string };

type RemoteMockStats = {
  ready: boolean;
  applied: Array<{ rule_id: string; action: string; hit: number }>;
  observations: Array<Record<string, unknown>>;
  failures: Array<{ rule_id: string; message: string }>;
  timeouts: Array<{ rule_id: string }>;
};

export type RemoteMockSessionSnapshot = {
  session_id: string;
  host: string;
  port: number;
  rule_count: number;
  started_at: string;
  finished_at: string;
  applied: RemoteMockStats["applied"];
  observations: RemoteMockStats["observations"];
  timeouts: RemoteMockStats["timeouts"];
  failures: RemoteMockStats["failures"];
  rules: Array<{
    id: string;
    className: string;
    method: string;
    parameterTypes: string[];
  }>;
};

export type RemoteMockSessionSummary = {
  session_id: string;
  host: string;
  port: number;
  rule_count: number;
  started_at: string;
  finished_at: string;
  applied_count: number;
  timeout_count: number;
  failure_count: number;
};

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value != null && !Array.isArray(value);
}

function hasOwn(value: Record<string, unknown>, field: string): boolean {
  return Object.prototype.hasOwnProperty.call(value, field);
}

function unb64(value: string): string {
  return Buffer.from(value, "base64").toString("utf8");
}

function parseInteger(value: unknown, field: string, fallback?: number): number {
  if (value == null) {
    if (fallback != null) {
      return fallback;
    }
    throw new Error(`${field} is required`);
  }
  if (typeof value !== "number" || !Number.isInteger(value)) {
    throw new Error(`${field} must be an integer`);
  }
  return value;
}

function parsePositiveInteger(value: unknown, field: string, fallback?: number): number {
  const parsed = parseInteger(value, field, fallback);
  if (parsed <= 0) {
    throw new Error(`${field} must be a positive integer`);
  }
  return parsed;
}

function requireString(value: unknown, field: string): string {
  const text = typeof value === "string" ? value.trim() : "";
  if (!text) {
    throw new Error(`${field} is required`);
  }
  return text;
}

function normalizeParameterTypes(value: unknown): string[] {
  if (value == null) {
    return [];
  }
  if (!Array.isArray(value)) {
    throw new Error("parameterTypes must be an array");
  }
  return value.map((item) => requireString(item, "parameterTypes[]"));
}

function normalizeThrowSpec(value: unknown): RemoteMockThrowSpec | undefined {
  if (value == null) {
    return undefined;
  }
  if (!isPlainObject(value)) {
    throw new Error("throws must be an object");
  }
  const message = value.message == null ? undefined : String(value.message);
  return { className: requireString(value.className, "throws.className"), message };
}

function normalizeScriptSpec(value: unknown): RemoteMockScriptSpec | undefined {
  if (value == null) {
    return undefined;
  }
  if (!isPlainObject(value)) {
    throw new Error("script must be an object");
  }
  return { mvel: requireString(value.mvel, "script.mvel") };
}

function assertNotOldRemoteReturnProtocol(value: unknown): void {
  if (
    isPlainObject(value) &&
    typeof value.type === "string" &&
    ("value" in value || "json" in value)
  ) {
    throw new Error("old remote-mock returns protocol is no longer supported; use unified .mock.json returns directly");
  }
}

export function loadRemoteMockRules(filePath: string, defaults?: { timeoutMs?: number; maxHits?: number }): RemoteMockRule[] {
  const resolved = path.resolve(filePath);
  const content = fs.readFileSync(resolved, "utf8");
  return normalizeRemoteMockRules(content, resolved, defaults);
}

export function loadRemoteMockRulesFromContent(content: string, defaults?: { timeoutMs?: number; maxHits?: number }): RemoteMockRule[] {
  return normalizeRemoteMockRules(content, "<web-editor>", defaults);
}

function normalizeRemoteMockRules(content: string, source: string, defaults?: { timeoutMs?: number; maxHits?: number }): RemoteMockRule[] {
  const document = JSON.parse(content) as unknown;
  const rawRules = Array.isArray(document) ? document : [document];
  return rawRules.map((raw, index) => normalizeRule(raw, source, index, defaults));
}

function normalizeRule(raw: unknown, _baseFile: string, index: number, defaults?: { timeoutMs?: number; maxHits?: number }): RemoteMockRule {
  if (!isPlainObject(raw)) {
    throw new Error(`Rule[${index}] must be an object`);
  }
  assertNotOldRemoteReturnProtocol(raw.returns);
  const returns = raw.returns;
  const throws = normalizeThrowSpec(raw.throws);
  const script = normalizeScriptSpec(raw.script);
  const hasReturns = hasOwn(raw, "returns");
  const hasObserve = Boolean(raw.observe);
  const behaviorCount = (hasReturns ? 1 : 0) + (throws != null ? 1 : 0) + (script ? 1 : 0) + (hasObserve ? 1 : 0);
  if (behaviorCount !== 1) {
    throw new Error(`Rule[${index}] must define exactly one of returns, throws, script, or observe`);
  }
  return {
    id: requireString(raw.id, `Rule[${index}].id`),
    className: requireString(raw.className, `Rule[${index}].className`),
    method: requireString(raw.method, `Rule[${index}].method`),
    parameterTypes: normalizeParameterTypes(raw.parameterTypes),
    when: raw.when == null ? "" : String(raw.when),
    enabled: raw.enabled == null ? true : Boolean(raw.enabled),
    priority: parseInteger(raw.priority, `Rule[${index}].priority`, 0),
    maxHits: parsePositiveInteger(raw.maxHits, `Rule[${index}].maxHits`, defaults?.maxHits ?? 1),
    timeoutMs: parseInteger(raw.timeoutMs, `Rule[${index}].timeoutMs`, defaults?.timeoutMs ?? 3000),
    observe: hasObserve || undefined,
    expandDepth: raw.expandDepth == null ? undefined : parsePositiveInteger(raw.expandDepth, `Rule[${index}].expandDepth`, 3),
    returns,
    throws,
    script,
  };
}

function escapeConfigValue(value: string): string {
  return value.replace(/\r?\n/g, " ");
}

function ruleToWire(rule: RemoteMockRule): Record<string, unknown> {
  const wire: Record<string, unknown> = {
    id: rule.id,
    className: rule.className,
    method: rule.method,
    parameterTypes: rule.parameterTypes,
    when: rule.when,
    enabled: rule.enabled,
    priority: rule.priority,
    maxHits: rule.maxHits,
    timeoutMs: rule.timeoutMs,
  };
  if (rule.observe) {
    wire.observe = true;
  }
  if (rule.expandDepth != null) {
    wire.expandDepth = rule.expandDepth;
  }
  if (rule.returns !== undefined) {
    wire.returns = JSON.stringify(rule.returns);
  }
  if (rule.throws) {
    wire.throws = rule.throws;
  }
  if (rule.script) {
    wire.script = rule.script;
  }
  return wire;
}

export function writeHelperConfig(options: RemoteMockOptions, filePath: string): void {
  const lines = [
    `host=${escapeConfigValue(options.host)}`,
    `port=${options.port}`,
    `ttlMs=${options.ttlSeconds * 1000}`,
    `timeoutMs=${options.timeoutMs}`,
  ];
  for (const rule of options.rules) {
    lines.push(`rule\t${JSON.stringify(ruleToWire(rule))}`);
  }
  fs.writeFileSync(filePath, lines.join("\n"), "utf8");
}

function resolveRemoteMockSnapshotDir(): string {
  return path.join(settings.resolveStateDir(), "remote-mock");
}

function remoteMockSnapshotPath(sessionId: string): string {
  if (!/^[a-z0-9_-]+$/i.test(sessionId)) {
    throw new Error("remote-mock session_id contains unsafe characters");
  }
  return path.join(resolveRemoteMockSnapshotDir(), `${sessionId}.json`);
}

function buildRemoteMockSessionId(finishedAt: string, rules: RemoteMockRule[], stats: RemoteMockStats): string {
  const finishedMs = Date.parse(finishedAt);
  const timePart = (Number.isFinite(finishedMs) ? finishedMs : Date.now()).toString(36);
  const hash = createHash("sha256")
    .update(JSON.stringify({
      rules: rules.map((rule) => ({
        id: rule.id,
        className: rule.className,
        method: rule.method,
        parameterTypes: rule.parameterTypes,
      })),
      applied: stats.applied,
      timeouts: stats.timeouts,
      failures: stats.failures,
    }))
    .digest("base64url")
    .slice(0, 12);
  return `${timePart}_${hash}`;
}

function buildRemoteMockSnapshot(
  options: RemoteMockOptions,
  stats: RemoteMockStats,
  startedAt: string,
  finishedAt: string,
): RemoteMockSessionSnapshot {
  return {
    session_id: buildRemoteMockSessionId(finishedAt, options.rules, stats),
    host: options.host,
    port: options.port,
    rule_count: options.rules.length,
    started_at: startedAt,
    finished_at: finishedAt,
    applied: stats.applied,
    observations: stats.observations,
    timeouts: stats.timeouts,
    failures: stats.failures,
    rules: options.rules.map((rule) => ({
      id: rule.id,
      className: rule.className,
      method: rule.method,
      parameterTypes: rule.parameterTypes,
    })),
  };
}

function assertRemoteMockSnapshot(value: unknown, source: string): RemoteMockSessionSnapshot {
  if (!isPlainObject(value)) {
    throw new Error(`Invalid remote-mock session snapshot: ${source}`);
  }
  const snapshot = value as Partial<RemoteMockSessionSnapshot>;
  if (
    typeof snapshot.session_id !== "string" ||
    typeof snapshot.host !== "string" ||
    typeof snapshot.port !== "number" ||
    typeof snapshot.rule_count !== "number" ||
    typeof snapshot.started_at !== "string" ||
    typeof snapshot.finished_at !== "string" ||
    !Array.isArray(snapshot.applied) ||
    !Array.isArray(snapshot.timeouts) ||
    !Array.isArray(snapshot.failures) ||
    !Array.isArray(snapshot.rules)
  ) {
    throw new Error(`Invalid remote-mock session snapshot: ${source}`);
  }
  return snapshot as RemoteMockSessionSnapshot;
}

function writeRemoteMockSnapshot(snapshot: RemoteMockSessionSnapshot): void {
  const snapshotDir = resolveRemoteMockSnapshotDir();
  fs.mkdirSync(snapshotDir, { recursive: true });
  fs.writeFileSync(remoteMockSnapshotPath(snapshot.session_id), `${JSON.stringify(snapshot, null, 2)}\n`, "utf8");
}

function readRemoteMockSnapshot(filePath: string): RemoteMockSessionSnapshot {
  return assertRemoteMockSnapshot(JSON.parse(fs.readFileSync(filePath, "utf8")) as unknown, filePath);
}

function toRemoteMockSessionSummary(snapshot: RemoteMockSessionSnapshot): RemoteMockSessionSummary {
  return {
    session_id: snapshot.session_id,
    host: snapshot.host,
    port: snapshot.port,
    rule_count: snapshot.rule_count,
    started_at: snapshot.started_at,
    finished_at: snapshot.finished_at,
    applied_count: snapshot.applied.length,
    timeout_count: snapshot.timeouts.length,
    failure_count: snapshot.failures.length,
  };
}

export function listRemoteMockSessions(): RemoteMockSessionSummary[] {
  const snapshotDir = resolveRemoteMockSnapshotDir();
  if (!fs.existsSync(snapshotDir)) {
    return [];
  }
  return fs
    .readdirSync(snapshotDir, { withFileTypes: true })
    .filter((entry) => entry.isFile() && entry.name.endsWith(".json"))
    .map((entry) => readRemoteMockSnapshot(path.join(snapshotDir, entry.name)))
    .sort((left, right) => right.finished_at.localeCompare(left.finished_at))
    .map((snapshot) => toRemoteMockSessionSummary(snapshot));
}

export function showRemoteMockSession(sessionId: string): RemoteMockSessionSnapshot {
  const filePath = remoteMockSnapshotPath(sessionId);
  if (!fs.existsSync(filePath)) {
    throw new Error(`remote-mock session not found: ${sessionId}`);
  }
  return readRemoteMockSnapshot(filePath);
}

function resolveJavacPath(javaPath: string): string | null {
  const candidate = path.join(path.dirname(javaPath), process.platform === "win32" ? "javac.exe" : "javac");
  if (fs.existsSync(candidate)) {
    return candidate;
  }
  const completed = spawnSync(process.platform === "win32" ? "where" : "which", ["javac"], {
    encoding: "utf8",
    stdio: ["ignore", "pipe", "ignore"],
    windowsHide: true,
  });
  if (completed.status !== 0) {
    return null;
  }
  return (completed.stdout ?? "").split(/\r?\n/).map((line) => line.trim()).find(Boolean) ?? null;
}

export function prepareHelper(tempDir: string): { javaPath: string; classDir: string; agentJar: string } {
  const environment = discoverEnvironment();
  const javaPath = settings.resolveJavaPath() ?? environment.java_path;
  if (!javaPath) {
    throw new Error("Unable to resolve java executable for remote-mock.");
  }
  const agentJar = resolveMockAgentJar();
  const javacPath = resolveJavacPath(javaPath);
  if (!javacPath) {
    throw new Error("Unable to resolve javac executable for remote-mock.");
  }
  const sourcePath = path.join(tempDir, "JmRemoteMockHelper.java");
  fs.writeFileSync(sourcePath, REMOTE_MOCK_HELPER_SOURCE, "utf8");
  const completed = spawnSync(javacPath, ["-encoding", "UTF-8", "-cp", agentJar, "-d", tempDir, sourcePath], {
    encoding: "utf8",
    stdio: ["ignore", "pipe", "pipe"],
    windowsHide: true,
  });
  if (completed.status !== 0) {
    throw new Error((completed.stderr ?? "").trim() || "remote-mock helper compilation failed.");
  }
  return { javaPath, classDir: tempDir, agentJar };
}

function decodeHelperLine(line: string): HelperEvent | null {
  const parts = line.split("\t");
  if (parts[0] === "ready") {
    return { type: "ready" };
  }
  if (parts[0] === "done") {
    return { type: "done" };
  }
  if (parts[0] === "applied" && parts.length >= 4) {
    return { type: "applied", ruleId: unb64(parts[1]), action: parts[2], hit: Number(parts[3]) || 0 };
  }
  if (parts[0] === "observing" && parts.length >= 3) {
    return { type: "observing", ruleId: unb64(parts[1]), hit: Number(parts[2]) || 0 };
  }
  if (parts[0] === "observed" && parts.length >= 3) {
    const jsonStr = unb64(parts[2]);
    let snapshot: Record<string, unknown>;
    try {
      snapshot = JSON.parse(jsonStr) as Record<string, unknown>;
    } catch {
      snapshot = { raw: jsonStr };
    }
    return { type: "observed", ruleId: unb64(parts[1]), snapshot };
  }
  if (parts[0] === "failed" && parts.length >= 3) {
    return { type: "failed", ruleId: unb64(parts[1]), message: unb64(parts[2]) };
  }
  return null;
}

export async function runRemoteMock(options: RemoteMockOptions): Promise<Record<string, unknown>> {
  const tempDir = fs.mkdtempSync(path.join(os.tmpdir(), "jm-remote-mock-"));
  const stats: RemoteMockStats = { ready: false, applied: [], observations: [], failures: [], timeouts: [] };
  const startedAt = new Date().toISOString();
  let child: ChildProcessWithoutNullStreams | null = null;
  try {
    const helper = prepareHelper(tempDir);
    const configPath = path.join(tempDir, "remote-mock.conf");
    writeHelperConfig(options, configPath);
    child = spawn(helper.javaPath, ["-cp", [helper.classDir, helper.agentJar].join(path.delimiter), "JmRemoteMockHelper", "--config", configPath], {
      stdio: ["pipe", "pipe", "pipe"],
      windowsHide: true,
    });
    const stderrChunks: string[] = [];
    child.stderr.on("data", (chunk) => stderrChunks.push(String(chunk)));
    const lines = createLineReader(child.stdout);
    for await (const line of lines) {
      const event = decodeHelperLine(line);
      if (!event) {
        continue;
      }
      if (event.type === "ready") {
        stats.ready = true;
      } else if (event.type === "done") {
        break;
      } else if (event.type === "applied") {
        stats.applied.push({ rule_id: event.ruleId, action: event.action, hit: event.hit });
      } else if (event.type === "observed") {
        stats.observations.push(normalizeRemoteWatchSnapshot(event.snapshot));
      } else if (event.type === "failed") {
        stats.failures.push({ rule_id: event.ruleId, message: event.message });
      }
    }
    const exitCode = await waitForExit(child);
    if (exitCode !== 0) {
      throw new Error(stderrChunks.join("").trim() || `remote-mock helper exited with code ${exitCode}`);
    }
    const finishedAt = new Date().toISOString();
    const snapshot = buildRemoteMockSnapshot(options, stats, startedAt, finishedAt);
    writeRemoteMockSnapshot(snapshot);
    return {
      success: true,
      message: "remote mock session finished",
      data: {
        session_id: snapshot.session_id,
        host: options.host,
        port: options.port,
        rule_count: options.rules.length,
        applied: stats.applied,
        observations: stats.observations,
        failures: stats.failures,
        timeouts: stats.timeouts,
      },
    };
  } finally {
    if (child && child.exitCode == null) {
      child.kill();
    }
    fs.rmSync(tempDir, { recursive: true, force: true });
  }
}

async function* createLineReader(stream: NodeJS.ReadableStream & AsyncIterable<Buffer | string>): AsyncGenerator<string> {
  let buffer = "";
  for await (const chunk of stream) {
    buffer += String(chunk);
    while (true) {
      const index = buffer.indexOf("\n");
      if (index < 0) {
        break;
      }
      const line = buffer.slice(0, index).replace(/\r$/, "");
      buffer = buffer.slice(index + 1);
      yield line;
    }
  }
  if (buffer) {
    yield buffer.replace(/\r$/, "");
  }
}

function waitForExit(child: ChildProcessWithoutNullStreams): Promise<number | null> {
  if (child.exitCode != null) {
    return Promise.resolve(child.exitCode);
  }
  return new Promise((resolve) => child.once("exit", (code) => resolve(code)));
}

function normalizeRemoteWatchSnapshot(raw: Record<string, unknown>): Record<string, unknown> {
  const isException = raw.exception != null;
  return {
    method: `${raw.class_name}.${raw.method}`,
    location: isException ? "AtExceptionExit" : "AtExit",
    timestamp: new Date().toISOString(),
    cost_ms: raw.cost_ms,
    params: raw.args,
    result: isException ? raw.exception : raw.return_value,
    is_exception: isException,
    hit: raw.hit,
  };
}

export function remoteMockErrorPayload(error: unknown): Record<string, unknown> {
  return {
    success: false,
    message: String((error as Error).message),
    exit_code: EXIT_CODE_EXEC_ERROR,
    error_type: "RemoteMockError",
    error_code: "remote_mock_failed",
    category: "runtime",
    retryable: true,
    suggested_next_actions: [
      "Check JDWP host and port.",
      "Use exact className, method, and parameterTypes.",
      "Keep remote-mock rules low frequency and short lived.",
    ],
    details: {},
  };
}

export const __testing = {
  loadRemoteMockRules,
  loadRemoteMockRulesFromContent,
  writeHelperConfig,
  decodeHelperLine,
  buildRemoteMockSnapshot,
  buildRemoteMockSessionId,
  resolveRemoteMockSnapshotDir,
  remoteMockSnapshotPath,
  writeRemoteMockSnapshot,
};
