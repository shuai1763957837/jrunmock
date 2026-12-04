import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { spawnSync } from "node:child_process";

import { settings } from "./config";
import { EnvironmentError, ProcessDiscoveryError } from "./errors";
import { EnvironmentStatus, JavaProcess } from "./models";

const ENCODING = settings.encoding as BufferEncoding;
const JAR_LAUNCH_CLASS_CACHE = new Map<string, string | null>();

function isWindows(): boolean {
  return process.platform === "win32";
}

function whichBinary(name: string): string | null {
  const command = isWindows() ? "where" : "which";
  const completed = spawnSync(command, [name], {
    encoding: ENCODING,
    stdio: ["ignore", "pipe", "ignore"],
    windowsHide: true,
  });
  if (completed.status !== 0) {
    return null;
  }
  const line = (completed.stdout ?? "")
    .split(/\r?\n/)
    .map((item) => item.trim())
    .find(Boolean);
  return line ?? null;
}

function resolveJavaFromJavaHome(): string | null {
  const javaHome = (process.env.JAVA_HOME ?? "").trim();
  if (!javaHome) {
    return null;
  }
  const binaryName = isWindows() ? "java.exe" : "java";
  const candidate = path.join(javaHome, "bin", binaryName);
  return fs.existsSync(candidate) ? candidate : null;
}

function resolveConfiguredJavaPath(): string | null {
  const configured = settings.resolveJavaPath();
  if (!configured || !fs.existsSync(configured)) {
    return null;
  }
  return configured;
}

function readProcessCommandLine(pid: number): string | null {
  if (pid <= 0) {
    return null;
  }
  const command = isWindows()
    ? [
        "powershell",
        "-NoProfile",
        "-Command",
        `(Get-CimInstance Win32_Process -Filter "ProcessId = ${pid}").CommandLine`,
      ]
    : ["ps", "eww", "-p", String(pid), "-o", "command="];
  const completed = spawnSync(command[0], command.slice(1), {
    encoding: ENCODING,
    stdio: ["ignore", "pipe", "ignore"],
    windowsHide: true,
  });
  if (completed.status !== 0) {
    return null;
  }
  return (completed.stdout ?? "").trim() || null;
}

function extractJavaPathFromCommandLine(commandLine: string): string | null {
  if (!commandLine) {
    return null;
  }
  const firstToken = commandLine.trim().match(/^"([^"]+)"|^(\S+)/);
  const executable = (firstToken?.[1] ?? firstToken?.[2] ?? "").trim();
  if (!executable) {
    return null;
  }
  const normalizedName = path.basename(executable).toLowerCase();
  if (normalizedName !== "java" && normalizedName !== "java.exe") {
    return null;
  }
  if (path.isAbsolute(executable) && fs.existsSync(executable)) {
    return executable;
  }
  return whichBinary(executable);
}

function resolveJarBinaryPath(): string | null {
  const javaPath = resolveConfiguredJavaPath() ?? resolveJavaFromJavaHome() ?? whichBinary("java");
  if (javaPath) {
    const candidate = path.join(path.dirname(javaPath), isWindows() ? "jar.exe" : "jar");
    if (fs.existsSync(candidate)) {
      return candidate;
    }
  }
  return whichBinary("jar");
}

function parseManifestAttributes(text: string): Record<string, string> {
  const attributes: Record<string, string> = {};
  let currentKey: string | null = null;
  for (const rawLine of text.split(/\r?\n/)) {
    if (!rawLine) {
      currentKey = null;
      continue;
    }
    if (rawLine.startsWith(" ") && currentKey) {
      attributes[currentKey] = `${attributes[currentKey] ?? ""}${rawLine.slice(1)}`;
      continue;
    }
    const separatorIndex = rawLine.indexOf(":");
    if (separatorIndex < 0) {
      currentKey = null;
      continue;
    }
    currentKey = rawLine.slice(0, separatorIndex).trim();
    attributes[currentKey] = rawLine.slice(separatorIndex + 1).trim();
  }
  return attributes;
}

function readJarManifestText(jarPath: string): string | null {
  const jarBinary = resolveJarBinaryPath();
  if (!jarBinary) {
    return null;
  }
  const tempDir = fs.mkdtempSync(path.join(os.tmpdir(), "jm-manifest-"));
  try {
    const completed = spawnSync(jarBinary, ["xf", path.resolve(jarPath), "META-INF/MANIFEST.MF"], {
      cwd: tempDir,
      encoding: ENCODING,
      stdio: ["ignore", "pipe", "pipe"],
      windowsHide: true,
    });
    if (completed.status !== 0) {
      return null;
    }
    const manifestPath = path.join(tempDir, "META-INF", "MANIFEST.MF");
    if (!fs.existsSync(manifestPath)) {
      return null;
    }
    return fs.readFileSync(manifestPath, ENCODING);
  } finally {
    fs.rmSync(tempDir, { recursive: true, force: true });
  }
}

function resolveJarLaunchClass(jarPath: string): string | null {
  const resolved = path.resolve(jarPath);
  if (JAR_LAUNCH_CLASS_CACHE.has(resolved)) {
    return JAR_LAUNCH_CLASS_CACHE.get(resolved) ?? null;
  }
  const manifestText = readJarManifestText(resolved);
  const launchClass = manifestText
    ? (() => {
        const attributes = parseManifestAttributes(manifestText);
        return attributes["Start-Class"] ?? attributes["Main-Class"] ?? null;
      })()
    : null;
  JAR_LAUNCH_CLASS_CACHE.set(resolved, launchClass);
  return launchClass;
}

function normalizeListedMainClass(mainClass: string, launchClassResolver: (jarPath: string) => string | null = resolveJarLaunchClass): string {
  const trimmed = mainClass.trim();
  if (!trimmed.toLowerCase().endsWith(".jar") || !fs.existsSync(trimmed)) {
    return trimmed;
  }
  return launchClassResolver(trimmed) ?? trimmed;
}

/**
 * Whether a java executable can launch the attach launcher.
 * The launcher needs com.sun.tools.attach.VirtualMachine. JDK 8 ships that class in
 * lib/tools.jar; JDK 9+ ships it in the jdk.attach module. A pure JRE (JDK 8 JRE, or a
 * jlink runtime without jdk.attach) has neither, and launching with it throws
 * ClassNotFoundException.
 */
export function javaSupportsAttach(javaPath: string): boolean {
  if (!javaPath || !fs.existsSync(javaPath)) {
    return false;
  }
  if (resolveToolsJar(javaPath)) {
    return true;
  }
  try {
    const completed = spawnSync(javaPath, ["--list-modules"], {
      encoding: ENCODING,
      stdio: ["ignore", "pipe", "pipe"],
      windowsHide: true,
      timeout: 5000,
    });
    if (completed.status === 0) {
      const output = `${completed.stdout ?? ""}\n${completed.stderr ?? ""}`;
      return /^jdk\.attach(@|\s|$)/m.test(output);
    }
  } catch {
    // fall through to the version-based guess
  }
  // --list-modules is unavailable (JDK 8 has no such option): a JDK 8 tree without tools.jar is a pure JRE.
  const version = detectJavaVersion(javaPath);
  if (version && version.startsWith("1.")) {
    return false;
  }
  // If version detection fails, keep the previous behavior and do not reject the candidate.
  return true;
}

function samePath(a: string | null, b: string | null): boolean {
  if (!a || !b) {
    return false;
  }
  const normalize = (value: string) => (isWindows() ? path.resolve(value).toLowerCase() : path.resolve(value));
  return normalize(a) === normalize(b);
}

export type AttachJavaCandidates = {
  configured: string | null;
  processJava: string | null;
  javaHome: string | null;
  pathJava: string | null;
};

/**
 * Pure selection (unit-tested):
 * 1. An explicit configured path always wins.
 * 2. Use the target process java when it can attach.
 * 3. When the target java is a pure JRE, fall back to a JDK from JAVA_HOME, then PATH.
 * 4. If none can attach, keep the old order so the launcher reports the failure.
 */
export function selectAttachJava(
  candidates: AttachJavaCandidates,
  supportsAttach: (javaPath: string) => boolean = javaSupportsAttach,
): string | null {
  if (candidates.configured) {
    return candidates.configured;
  }
  const { processJava } = candidates;
  if (processJava && supportsAttach(processJava)) {
    return processJava;
  }
  for (const candidate of [candidates.javaHome, candidates.pathJava]) {
    if (candidate && !samePath(candidate, processJava) && supportsAttach(candidate)) {
      return candidate;
    }
  }
  return processJava ?? candidates.javaHome ?? candidates.pathJava ?? null;
}

/**
 * Choose the java used to launch the attach launcher:
 * 1. JRUNMOCK_JAVA_PATH / JM_JAVA_PATH always wins when set (the caller named it).
 * 2. The target process java, when it can attach.
 * 3. When the target java is a pure JRE, a JDK from JAVA_HOME, then PATH.
 * 4. If no attach-capable JDK is found, the old order, and the launcher reports the error.
 */
export function resolveAttachJavaPath(pid?: number | null): string | null {
  let processJava: string | null = null;
  if (pid != null) {
    const processCommand = readProcessCommandLine(pid);
    processJava = extractJavaPathFromCommandLine(processCommand ?? "");
  }
  return selectAttachJava({
    configured: resolveConfiguredJavaPath(),
    processJava,
    javaHome: resolveJavaFromJavaHome(),
    pathJava: whichBinary("java"),
  });
}

/**
 * Detect the JDK version of a java executable by running `java -version`.
 * Returns the major version string: "1.8" for JDK 8, "21" for JDK 21, etc.
 * Returns null if detection fails.
 */
export function detectJavaVersion(javaPath: string): string | null {
  if (!javaPath || !fs.existsSync(javaPath)) {
    return null;
  }
  try {
    const completed = spawnSync(javaPath, ["-version"], {
      encoding: ENCODING,
      stdio: ["ignore", "pipe", "pipe"],  // java -version outputs to stderr
      windowsHide: true,
      timeout: 5000,
    });
    const output = (completed.stderr ?? "") + (completed.stdout ?? "");
    // JDK 8: java version "1.8.0_202"
    // JDK 21: openjdk version "21.0.1" or java version "21"
    const match = /version\s+"([^"]+)"/.exec(output);
    if (!match) {
      return null;
    }
    return normalizeJavaVersion(match[1]);
  } catch {
    return null;
  }
}

function normalizeJavaVersion(raw: string): string {
  // "1.8.0_202" → "1.8", "21.0.1" → "21", "17" → "17"
  if (raw.startsWith("1.")) {
    const parts = raw.split(".");
    return parts.length >= 2 ? `${parts[0]}.${parts[1]}` : raw;
  }
  return raw.split(".")[0];
}

/**
 * JDK 8 及更早版本的 attach API（com.sun.tools.attach.VirtualMachine）位于
 * $JAVA_HOME/lib/tools.jar，不在 `java -jar` 的默认 classpath；JDK 9+ 该类并入
 * jdk.attach 模块默认可见、且不再发布 tools.jar。返回需追加到 classpath 的
 * tools.jar 路径；JDK 9+ 或纯 JRE（无 tools.jar，本就无法 attach）返回 null。
 */
export function resolveToolsJar(javaPath: string): string | null {
  // java(.exe) 位于 <home>/bin/；JRE-in-JDK 布局下为 <jdk>/jre/bin/，故向上多探一层。
  const homeDir = path.dirname(path.dirname(javaPath));
  const candidates = [
    path.join(homeDir, "lib", "tools.jar"),
    path.join(path.dirname(homeDir), "lib", "tools.jar"),
  ];
  return candidates.find((candidate) => fs.existsSync(candidate)) ?? null;
}

export function pidExists(pid: number): boolean {
  if (pid <= 0) {
    return false;
  }
  try {
    process.kill(pid, 0);
    return true;
  } catch (error) {
    const code = (error as NodeJS.ErrnoException).code;
    return code === "EPERM";
  }
}

export function isPidAlive(pid: number): boolean {
  return pidExists(pid);
}

export function discoverEnvironment(): EnvironmentStatus {
  const javaPath = resolveConfiguredJavaPath() ?? resolveJavaFromJavaHome() ?? whichBinary("java");
  const jpsPath = whichBinary("jps");
  const javacPath = whichBinary("javac");
  const missing: string[] = [];
  if (!javaPath) {
    missing.push("java");
  }
  if (!jpsPath) {
    missing.push("jps");
  }
  return {
    java_path: javaPath,
    jps_path: jpsPath,
    javac_path: javacPath,
    missing,
  };
}

export function requireEnvironment(): EnvironmentStatus {
  const status = discoverEnvironment();
  const hardMissing = status.missing.filter((item) => item === "java" || item === "jps");
  if (hardMissing.length > 0) {
    throw new EnvironmentError(`缺少依赖: ${hardMissing.join(", ")}`);
  }
  return status;
}

export function listJavaProcesses(): JavaProcess[] {
  const status = requireEnvironment();
  if (!status.jps_path) {
    throw new ProcessDiscoveryError("jps 不可用");
  }
  const completed = spawnSync(status.jps_path, ["-l"], {
    encoding: ENCODING,
    stdio: ["ignore", "pipe", "pipe"],
    windowsHide: true,
  });
  if (completed.status !== 0) {
    throw new ProcessDiscoveryError((completed.stderr ?? "").trim() || "jps -l 执行失败");
  }
  const processes: JavaProcess[] = [];
  for (const rawLine of (completed.stdout ?? "").split(/\r?\n/)) {
    const raw = rawLine.trim();
    if (!raw) {
      continue;
    }
    const parts = raw.split(/\s+/, 2);
    if (!/^\d+$/.test(parts[0] ?? "")) {
      continue;
    }
    const rawMainClass = parts[1] ?? "unknown";
    if (rawMainClass.endsWith("sun.tools.jps.Jps")) {
      continue;
    }
    if (rawMainClass === "unknown") {
      continue;
    }
    const mainClass = normalizeListedMainClass(rawMainClass);
    processes.push({
      pid: Number(parts[0]),
      main_class: mainClass,
      raw_line: raw,
    });
  }
  return processes;
}

export function runCommand(command: string[], cwd?: string): { status: number | null; stdout: string; stderr: string } {
  const completed = spawnSync(command[0], command.slice(1), {
    cwd,
    encoding: ENCODING,
    stdio: ["ignore", "pipe", "pipe"],
    windowsHide: true,
  });
  return {
    status: completed.status,
    stdout: completed.stdout ?? "",
    stderr: completed.stderr ?? "",
  };
}

export function requireExistingFiles(paths: string[], allowedSuffixes: string[]): string[] {
  if (paths.length === 0) {
    throw new Error("At least one file path is required.");
  }
  const normalized: string[] = [];
  for (const rawPath of paths) {
    const resolved = path.resolve(rawPath);
    if (!fs.existsSync(resolved)) {
      throw new Error(resolved);
    }
    if (!allowedSuffixes.includes(path.extname(resolved))) {
      throw new Error(
        `Unsupported file type for ${path.basename(resolved)}; expected one of: ${[...allowedSuffixes]
          .sort()
          .join(", ")}`,
      );
    }
    normalized.push(resolved);
  }
  return normalized;
}

/**
 * Compare two semver-like version strings (e.g. "4.1.9" vs "4.2.2").
 * Returns negative if a < b, 0 if equal, positive if a > b.
 */
export function compareSemVer(a: string, b: string): number {
  const pa = a.split(".").map(Number);
  const pb = b.split(".").map(Number);
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    const va = pa[i] ?? 0;
    const vb = pb[i] ?? 0;
    if (va !== vb) return va - vb;
  }
  return 0;
}

export const __testing = {
  parseManifestAttributes,
  normalizeListedMainClass,
  compareSemVer,
};
