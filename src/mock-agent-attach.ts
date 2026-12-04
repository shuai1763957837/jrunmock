import fs from "node:fs";
import path from "node:path";
import { spawn } from "node:child_process";

import { settings } from "./config";
import { DEFAULT_WEB_PORT, EXIT_CODE_ATTACH_ERROR } from "./constants";
import { getMockAgentHealth, type MockAgentEndpoint } from "./mock-agent-client";
import { pidExists, resolveAttachJavaPath, resolveToolsJar } from "./java-utils";
import { CodedError } from "./errors";

type MockAgentStatus = MockAgentEndpoint & {
  pid: number;
  script_dir: string;
  agent_jar: string;
  attached_at: number;
};

export type AttachMockAgentOptions = {
  pid: number;
  scriptDir?: string | null;
  port?: number | null;
  debug?: boolean;
};

const DEFAULT_MOCK_PORT = 18663;

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/** Packaged artifact, listed in package.json files. Preferred over the untracked vendor copy. */
export const PACKAGED_MOCK_AGENT_JAR = path.join("mock-agent", "target", "jrunmock-agent.jar");
export const LEGACY_PACKAGED_MOCK_AGENT_JAR = path.join("mock-agent", "target", "jmock-agent.jar");
/** Local fallback only; not published in the npm package. */
export const VENDOR_MOCK_AGENT_JAR = path.join("vendor", "jrunmock-agent", "jrunmock-agent.jar");
export const LEGACY_VENDOR_MOCK_AGENT_JAR = path.join("vendor", "jmock-agent", "jmock-agent.jar");
/** True when dir looks like a jrunmock checkout, install prefix, or plugin drop folder. */
export function isJrunmockSearchRoot(dir: string): boolean {
  if (fs.existsSync(path.join(dir, "mock-agent", "pom.xml"))) {
    return true;
  }
  if (fs.existsSync(path.join(dir, "mock-agent", "target", "jrunmock-agent.jar"))
    || fs.existsSync(path.join(dir, "mock-agent", "target", "jmock-agent.jar"))) {
    return true;
  }
  const packageJson = path.join(dir, "package.json");
  if (fs.existsSync(packageJson)) {
    try {
      const pkg = JSON.parse(fs.readFileSync(packageJson, "utf8")) as { name?: string };
      if (pkg.name === "jrunmock" || pkg.name === "jmock") {
        return true;
      }
    } catch {
      // ignore unreadable package.json
    }
  }
  try {
    const entries = fs.readdirSync(dir);
    if (entries.some((name) => name.startsWith("jrunmock-plugin-") && fs.existsSync(path.join(dir, name, "pom.xml")))) {
      return true;
    }
    const pluginsDir = path.join(dir, "plugins");
    if (fs.existsSync(pluginsDir) && fs.readdirSync(pluginsDir).some((name) => name.endsWith(".jar"))) {
      return true;
    }
  } catch {
    return false;
  }
  return false;
}

function isDiscoverablePluginJar(name: string): boolean {
  return name.endsWith(".jar")
    && !name.endsWith("-sources.jar")
    && !name.endsWith("-javadoc.jar")
    && !name.includes("original")
    && (name.startsWith("jrunmock-plugin-") || name.startsWith("jmock-plugin-"));
}

function collectPluginJarsFromRoot(root: string): string[] {
  const found: string[] = [];
  const addIfFile = (candidate: string) => {
    try {
      if (fs.existsSync(candidate) && fs.statSync(candidate).isFile()) {
        found.push(path.resolve(candidate));
      }
    } catch {
      // skip unreadable paths
    }
  };
  const scanDir = (dir: string, predicate: (name: string) => boolean) => {
    try {
      for (const name of fs.readdirSync(dir)) {
        if (predicate(name)) {
          addIfFile(path.join(dir, name));
        }
      }
    } catch {
      // skip unreadable directories
    }
  };
  scanDir(path.join(root, "plugins"), (name) => name.endsWith(".jar"));
  scanDir(root, isDiscoverablePluginJar);
  scanDir(path.join(root, "mock-agent", "target"), isDiscoverablePluginJar);
  try {
    for (const entry of fs.readdirSync(root, { withFileTypes: true })) {
      if (!entry.isDirectory() || !entry.name.startsWith("jrunmock-plugin-")) {
        continue;
      }
      scanDir(path.join(root, entry.name, "target"), isDiscoverablePluginJar);
    }
  } catch {
    // package root may be unreadable
  }
  return found;
}

/**
 * Walk from a compiled CLI file toward the install/checkout root.
 * This must work both for dist/cli.js (__dirname=dist) and for a bundled
 * plugin such as dist/plugins/vip.js (__dirname=dist/plugins).
 */
export function resolvePluginSearchRoots(fromDir: string, packageRoot?: string): string[] {
  const roots: string[] = [];
  const seen = new Set<string>();
  const add = (dir: string) => {
    const resolved = path.resolve(dir);
    if (!seen.has(resolved)) {
      seen.add(resolved);
      roots.push(resolved);
    }
  };
  if (packageRoot && packageRoot.trim()) {
    add(packageRoot);
  }
  let dir = path.resolve(fromDir);
  for (let i = 0; i < 8; i++) {
    add(dir);
    if (isJrunmockSearchRoot(dir)) {
      break;
    }
    const parent = path.dirname(dir);
    if (parent === dir) {
      break;
    }
    dir = parent;
  }
  return roots;
}

export function resolvePluginJars(
  packageRoot = path.resolve(__dirname, ".."),
  options?: { fromDir?: string },
): string[] {
  const found: string[] = [];
  const configured = (process.env.JRUNMOCK_PLUGIN_JAR || process.env.JM_PLUGIN_JAR || "").trim();
  if (configured) {
    found.push(path.resolve(configured));
  }
  const fromDir = options?.fromDir ?? __dirname;
  for (const root of resolvePluginSearchRoots(fromDir, packageRoot)) {
    found.push(...collectPluginJarsFromRoot(root));
  }
  const existing = found.filter((candidate) => {
    try {
      return fs.existsSync(candidate) && fs.statSync(candidate).isFile();
    } catch {
      return false;
    }
  });
  return [...new Set(existing)];
}

export function resolveMockAgentJarCandidates(packageRoot: string, configured?: string | null): string[] {
  const candidates = [
    path.resolve(packageRoot, PACKAGED_MOCK_AGENT_JAR),
    path.resolve(packageRoot, LEGACY_PACKAGED_MOCK_AGENT_JAR),
    path.resolve(packageRoot, VENDOR_MOCK_AGENT_JAR),
    path.resolve(packageRoot, LEGACY_VENDOR_MOCK_AGENT_JAR),
  ];
  if (configured && configured.trim()) {
    return [configured, ...candidates];
  }
  return candidates;
}

export function selectMockAgentJar(candidates: string[], exists: (candidate: string) => boolean, configured?: string | null): string {
  if (configured && configured.trim()) {
    if (exists(configured)) {
      return configured;
    }
    throw new Error(`JRUNMOCK_AGENT_JAR / JM_MOCK_AGENT_JAR is set but not found: ${configured}`);
  }
  const found = candidates.find((candidate) => exists(candidate));
  if (!found) {
    throw new Error("Mock agent jar not found. Set JRUNMOCK_AGENT_JAR or JM_MOCK_AGENT_JAR, or run npm run build:mock-agent.");
  }
  return found;
}

export function resolveInstallRoot(fromDir = __dirname): string {
  const guessed = path.resolve(fromDir, "..");
  const found = resolvePluginSearchRoots(fromDir, guessed).find((root) => isJrunmockSearchRoot(root));
  return found ?? guessed;
}

export function resolveMockAgentJar(options?: { fromDir?: string }): string {
  const packageRoot = resolveInstallRoot(options?.fromDir ?? __dirname);
  const configured = settings.resolveMockAgentJar();
  return selectMockAgentJar(resolveMockAgentJarCandidates(packageRoot, configured), fs.existsSync, configured);
}

function resolveScriptDir(scriptDir?: string | null): string {
  return path.resolve(scriptDir?.trim() || settings.resolveMockScriptDir());
}

function resolvePort(pid: number, port?: number | null): number {
  const selected = port ?? settings.mock_port;
  if (selected > 0) {
    return selected;
  }
  const derived = DEFAULT_MOCK_PORT + (pid % 1000);
  return derived === DEFAULT_WEB_PORT ? DEFAULT_WEB_PORT + 1 : derived;
}

function resolveStatusFile(pid: number): string {
  return path.join(settings.resolveStateDir(), `mock-agent-${pid}.json`);
}

function loadStatus(pid: number): MockAgentStatus | null {
  const statusFile = resolveStatusFile(pid);
  try {
    const payload = JSON.parse(fs.readFileSync(statusFile, "utf8")) as unknown;
    if (typeof payload !== "object" || payload == null || Array.isArray(payload)) {
      return null;
    }
    const status = payload as Partial<MockAgentStatus>;
    if (status.pid !== pid || typeof status.port !== "number" || typeof status.host !== "string") {
      return null;
    }
    return status as MockAgentStatus;
  } catch {
    return null;
  }
}

function writeStatus(status: MockAgentStatus): void {
  const statusFile = resolveStatusFile(status.pid);
  fs.mkdirSync(path.dirname(statusFile), { recursive: true });
  fs.writeFileSync(statusFile, JSON.stringify(status, null, 2), "utf8");
}

async function isHealthy(status: MockAgentStatus): Promise<boolean> {
  try {
    await getMockAgentHealth({ host: status.host, port: status.port, timeoutSeconds: 0.5 });
    return true;
  } catch {
    return false;
  }
}

const MOCK_AGENT_LAUNCHER_MAIN = "io.jrunmock.MockAgentLauncher";

function buildAttachArgs(options: {
  javaPath: string;
  agentJar: string;
  pid: number;
  scriptDir: string;
  port: number;
  statusFile: string;
  debug?: boolean;
}): string[] {
  const launcherArgs = [
    "--pid",
    String(options.pid),
    "--script-dir",
    options.scriptDir,
    "--port",
    String(options.port),
    "--status-file",
    options.statusFile,
  ];
  if (options.debug) {
    launcherArgs.push("--debug", "true");
  }
  const poolSize = (process.env.JRUNMOCK_SCRIPT_POOL_SIZE || process.env.JM_SCRIPT_POOL_SIZE)?.trim();
  if (poolSize) {
    launcherArgs.push("--script-pool-size", poolSize);
  }
  const pluginJars = resolvePluginJars();
  if (pluginJars.length) {
    launcherArgs.push("--plugins", pluginJars.join("|"));
  }
  // JDK 8 必须把 tools.jar 显式加入 classpath，否则 launcher 找不到 attach API 启动即崩溃；
  // JDK 9+ 无 tools.jar，回退到 manifest Main-Class 的 -jar 启动。
  const toolsJar = resolveToolsJar(options.javaPath);
  if (toolsJar) {
    return ["-cp", [options.agentJar, toolsJar].join(path.delimiter), MOCK_AGENT_LAUNCHER_MAIN, ...launcherArgs];
  }
  return ["-jar", options.agentJar, ...launcherArgs];
}

function resolveAttachLogFile(pid: number): string {
  return path.join(path.dirname(resolveStatusFile(pid)), `mock-agent-${pid}.attach.log`);
}

function readLogTail(logFile: string, maxBytes = 4096): string {
  try {
    const content = fs.readFileSync(logFile, "utf8").trim();
    return content.length > maxBytes ? `...${content.slice(-maxBytes)}` : content;
  } catch {
    return "";
  }
}

function formatLauncherFailure(
  exit: { code: number | null; signal: NodeJS.Signals | null },
  status: MockAgentStatus,
  logFile: string,
): string {
  const reason = exit.code === null ? `signal ${exit.signal ?? "unknown"}` : `exit code ${exit.code}`;
  const head = `Mock agent launcher exited with ${reason} before becoming healthy on ${status.host}:${status.port}.`;
  const tail = readLogTail(logFile);
  return tail ? `${head}\n--- launcher output ---\n${tail}` : `${head} See ${logFile} for details.`;
}

async function spawnAttachAndWait(options: {
  javaPath: string;
  agentJar: string;
  pid: number;
  scriptDir: string;
  port: number;
  debug?: boolean;
}): Promise<MockAgentStatus> {
  const statusFile = resolveStatusFile(options.pid);
  const logFile = resolveAttachLogFile(options.pid);
  const args = buildAttachArgs({ ...options, statusFile });

  // 子进程输出落盘而非丢弃：旧实现 stdio:"ignore" 吞掉了 CNFE 等启动异常，失败时无从排查。
  fs.mkdirSync(path.dirname(logFile), { recursive: true });
  const logFd = fs.openSync(logFile, "w");
  const childState: {
    exit: { code: number | null; signal: NodeJS.Signals | null } | null;
    error: Error | null;
  } = { exit: null, error: null };
  const child = spawn(options.javaPath, args, {
    detached: true,
    env: { ...process.env },
    stdio: ["ignore", logFd, logFd],
    windowsHide: true,
  });
  child.on("error", (error) => {
    childState.error = error;
  });
  child.on("exit", (code, signal) => {
    childState.exit = { code, signal };
  });
  child.unref();
  fs.closeSync(logFd);

  const status: MockAgentStatus = {
    pid: options.pid,
    host: "127.0.0.1",
    port: options.port,
    script_dir: options.scriptDir,
    agent_jar: options.agentJar,
    attached_at: Date.now() / 1000,
  };
  const deadline = Date.now() + settings.attach_timeout_seconds * 1000;
  while (Date.now() < deadline) {
    if (await isHealthy(status)) {
      writeStatus(status);
      return status;
    }
    if (childState.error) {
      throw new Error(`Failed to launch mock agent via ${options.javaPath}: ${childState.error.message}`);
    }
    // launcher 成功时 attach 完即以 0 退出（mock 服务运行在目标 JVM 内），只有非 0 退出才是真失败 → 快速返回。
    if (childState.exit && childState.exit.code !== 0) {
      throw new Error(formatLauncherFailure(childState.exit, status, logFile));
    }
    await sleep(100);
  }
  throw new Error(`Timed out waiting for mock agent on ${status.host}:${status.port}. See ${logFile} for launcher output.`);
}

function assertScriptDirIsDirectory(scriptDir: string): void {
  let isDirectory = false;
  try {
    isDirectory = fs.statSync(scriptDir).isDirectory();
  } catch {
    isDirectory = false;
  }
  if (!isDirectory) {
    throw new CodedError(
      `Mock script directory does not exist or is not a directory: ${scriptDir}`,
      "script_dir_not_found",
      [
        "Create the directory or pass an existing directory to --script-dir.",
        "Check the path spelling and permissions.",
      ],
    );
  }
}

function assertTargetPidExists(pid: number): void {
  if (!pidExists(pid)) {
    throw new CodedError(
      `Target JVM pid ${pid} does not exist (no such process).`,
      "pid_not_found",
      ["Run `jrunmock list` to find a live JVM pid, then retry with that --pid."],
    );
  }
}

export async function attachMockAgent(options: AttachMockAgentOptions): Promise<Record<string, unknown>> {
  const scriptDir = resolveScriptDir(options.scriptDir);
  // Validate the script directory and target pid before launching, so a bad path does not overwrite an existing status file.
  assertScriptDirIsDirectory(scriptDir);
  assertTargetPidExists(options.pid);
  const agentJar = resolveMockAgentJar();
  const port = resolvePort(options.pid, options.port);
  const existing = loadStatus(options.pid);
  if (
    existing &&
    existing.port === port &&
    existing.script_dir === scriptDir &&
    (await isHealthy(existing))
  ) {
    return {
      success: true,
      message: "mock agent already attached",
      pid: options.pid,
      data: {
        pid: options.pid,
        script_dir: scriptDir,
        agent_endpoint: `http://${existing.host}:${existing.port}`,
        reused: true,
        health: await getMockAgentHealth({ host: existing.host, port: existing.port }),
      },
    };
  }

  const javaPath = resolveAttachJavaPath(options.pid);
  if (!javaPath) {
    throw new Error("Unable to resolve java executable for mock agent attach.");
  }
  const status = await spawnAttachAndWait({ javaPath, agentJar, pid: options.pid, scriptDir, port, debug: options.debug });
  return {
    success: true,
    message: "mock agent attached",
    pid: options.pid,
    data: {
      pid: options.pid,
      script_dir: scriptDir,
      agent_endpoint: `http://${status.host}:${status.port}`,
      reused: false,
    },
  };
}

function summarizeLauncherFailure(message: string, pid?: number): string | null {
  if (/no such process|non[- ]?existent (process|jvm)|No such process/i.test(message)) {
    return pid != null
      ? `Target JVM pid ${pid} does not exist (no such process).`
      : "Target JVM pid does not exist (no such process).";
  }
  if (/ClassNotFoundException:\s*com\.sun\.tools\.attach\.VirtualMachine/.test(message)) {
    return "The java used to launch the mock agent has no attach API (com.sun.tools.attach.VirtualMachine); it looks like a pure JRE.";
  }
  return null;
}

export function errorToMockAttachPayload(error: unknown, pid?: number): Record<string, unknown> {
  const rawMessage = String((error as Error).message);
  const coded = error instanceof CodedError ? error : null;
  const summary = coded ? null : summarizeLauncherFailure(rawMessage, pid);
  const errorCode = coded?.errorCode
    ?? (summary?.includes("does not exist") ? "pid_not_found" : summary ? "attach_java_unsupported" : "mock_agent_attach_failed");
  const suggestions = coded
    ? coded.suggestedNextActions
    : errorCode === "pid_not_found"
      ? ["Run `jrunmock list` to find a live JVM pid, then retry with that --pid."]
      : errorCode === "attach_java_unsupported"
        ? ["Set JRUNMOCK_JAVA_PATH to a full JDK (JDK 8 with lib/tools.jar, or JDK 9+) and retry attach."]
        : ["Check target pid, mock agent jar path, and mock script directory."];
  return {
    success: false,
    message: summary ? `${summary}\n${rawMessage}` : rawMessage,
    exit_code: EXIT_CODE_ATTACH_ERROR,
    error_type: "AttachError",
    error_code: errorCode,
    category: "runtime",
    retryable: true,
    suggested_next_actions: suggestions,
    pid,
    details: {},
  };
}

export function resolveMockAgentEndpoint(pid: number): MockAgentEndpoint {
  const status = loadStatus(pid);
  if (status) {
    return { host: status.host, port: status.port };
  }
  const port = resolvePort(pid);
  return { host: "127.0.0.1", port };
}

// 脚本目录在 attach 时随状态文件持久化；编辑器读写按 pid 反查此目录，
// 保证「保存→reload」命中目标实际加载的同一份脚本。未挂载则无目录可定位。
export function resolveMockAgentScriptDir(pid: number): string | null {
  return loadStatus(pid)?.script_dir ?? null;
}

export const __testing = {
  buildAttachArgs,
  resolveMockAgentJar,
  resolvePluginJars,
  resolvePluginSearchRoots,
  isJrunmockSearchRoot,
  resolveInstallRoot,
  resolveScriptDir,
  resolvePort,
  resolveStatusFile,
  loadStatus,
  writeStatus,
  isHealthy,
  spawnAttachAndWait,
};
