import http from "node:http";
import { execFile, spawnSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { URL } from "node:url";

export interface CliBridgeOptions {
  port?: number;
  host?: string;
}

export interface CliBridgeHandle {
  close(): Promise<void>;
  readonly port: number;
}

export interface CliExecRequest {
  command: string;
  args?: string[];
  argTypes?: string[];
  timeoutMs?: number;
}

export interface CliExecResponse {
  ok: boolean;
  stdout?: string;
  exitCode: number;
  error?: string;
}

/**
 * Splits a command string into file + args, respecting double-quoted segments.
 * e.g. `my-tool get_config "id=hello world"`
 *   → { file: "my-tool", args: ["get_config", "id=hello world"] }
 */
export function parseCommand(command: string): { file: string; args: string[] } {
  const tokens: string[] = [];
  let current = "";
  let inQuotes = false;

  for (let i = 0; i < command.length; i++) {
    const ch = command[i];

    if (ch === '"') {
      inQuotes = !inQuotes;
      continue;
    }

    if (ch === " " && !inQuotes) {
      if (current.length > 0) {
        tokens.push(current);
        current = "";
      }
      continue;
    }

    current += ch;
  }

  if (current.length > 0) {
    tokens.push(current);
  }

  const [file, ...args] = tokens;
  return { file, args };
}

const LOOPBACK_HOSTS = new Set(["127.0.0.1", "localhost", "[::1]"]);

function hostnameOf(value: string): string {
  const trimmed = value.trim().toLowerCase();
  if (trimmed.startsWith("[")) {
    const end = trimmed.indexOf("]");
    return end >= 0 ? trimmed.slice(0, end + 1) : trimmed;
  }
  return trimmed.split(":")[0];
}

/** DNS rebinding guard: Host must be a loopback name. A missing Host is rejected. */
export function bridgeHostAllowed(hostHeader: string | undefined): boolean {
  if (!hostHeader) {
    return false;
  }
  return LOOPBACK_HOSTS.has(hostnameOf(hostHeader));
}

/** CSRF guard: a browser cross-site request sends Origin. Java clients (HttpURLConnection) omit it, so a missing Origin is allowed. */
export function bridgeOriginAllowed(originHeader: string | undefined): boolean {
  if (originHeader == null || originHeader.trim() === "") {
    return true;
  }
  try {
    const origin = new URL(originHeader.trim());
    if (origin.protocol !== "http:" && origin.protocol !== "https:") {
      return false;
    }
    const hostname = origin.hostname.toLowerCase();
    return LOOPBACK_HOSTS.has(hostname) || hostname === "::1";
  } catch {
    return false;
  }
}

/** CSRF guard: only application/json is accepted, so a browser text/plain simple request cannot run a command. */
export function bridgeContentTypeAllowed(contentType: string | undefined): boolean {
  if (!contentType) {
    return false;
  }
  const mediaType = contentType.split(";")[0].trim().toLowerCase();
  return mediaType === "application/json";
}

function headerValue(value: string | string[] | undefined): string | undefined {
  return Array.isArray(value) ? value[0] : value;
}

/**
 * On Windows, execFile cannot run .cmd/.bat directly and needs a shell, but a shell also
 * interprets metacharacters such as & and |. Enable the shell only when the target is
 * actually a .cmd/.bat. .exe, and PATH names that resolve to .exe, run directly.
 */
export function needsWindowsShell(file: string, platform: NodeJS.Platform = process.platform): boolean {
  if (platform !== "win32") {
    return false;
  }
  const ext = path.extname(file).toLowerCase();
  if (ext === ".cmd" || ext === ".bat") {
    return true;
  }
  if (ext) {
    return false;
  }
  if (path.isAbsolute(file) || file.includes("\\") || file.includes("/")) {
    return !(fs.existsSync(`${file}.exe`) || fs.existsSync(`${file}.com`));
  }
  const located = spawnSync("where", [file], { encoding: "utf8", windowsHide: true, stdio: ["ignore", "pipe", "ignore"] });
  if (located.status !== 0) {
    return true;
  }
  const matches = (located.stdout ?? "").split(/\r?\n/).map((line) => line.trim()).filter(Boolean);
  const first = matches[0];
  if (!first) {
    return true;
  }
  const firstExt = path.extname(first).toLowerCase();
  return firstExt === ".cmd" || firstExt === ".bat";
}

function readBody(req: http.IncomingMessage): Promise<string> {
  return new Promise((resolve, reject) => {
    const chunks: Buffer[] = [];
    req.on("data", (chunk: Buffer) => chunks.push(chunk));
    req.on("end", () => resolve(Buffer.concat(chunks).toString("utf-8")));
    req.on("error", reject);
  });
}

function jsonResponse(
  res: http.ServerResponse,
  statusCode: number,
  body: CliExecResponse,
): void {
  const payload = JSON.stringify(body);
  res.writeHead(statusCode, {
    "Content-Type": "application/json",
    "Content-Length": Buffer.byteLength(payload),
  });
  res.end(payload);
}

async function handleCliExec(
  req: http.IncomingMessage,
  res: http.ServerResponse,
): Promise<void> {
  let raw: string;
  try {
    raw = await readBody(req);
  } catch {
    jsonResponse(res, 400, { ok: false, exitCode: -1, error: "failed to read request body" });
    return;
  }

  let body: CliExecRequest;
  try {
    body = JSON.parse(raw);
  } catch {
    jsonResponse(res, 400, { ok: false, exitCode: -1, error: "invalid JSON body" });
    return;
  }

  if (typeof body.command !== "string" || body.command.trim().length === 0) {
    jsonResponse(res, 400, { ok: false, exitCode: -1, error: "command must be a non-empty string" });
    return;
  }

  const { file, args: parsedArgs } = parseCommand(body.command);

  // body.args are the original Java method arguments (for logging only),
  // NOT additional CLI arguments. The command template is already interpolated
  // on the Java side, so parsedArgs contains all CLI arguments.
  const allArgs = parsedArgs;

  const requestedTimeout = body.timeoutMs || 15000;
  const execTimeout = Math.max(1000, requestedTimeout - 2000);

  const execOptions = {
    timeout: execTimeout,
    maxBuffer: 10 * 1024 * 1024,
    windowsHide: true,
    shell: needsWindowsShell(file),
  };

  try {
    const stdout = await new Promise<string>((resolve, reject) => {
      execFile(file, allArgs, execOptions, (err, stdout) => {
        if (err) {
          reject(err);
        } else {
          resolve(stdout);
        }
      });
    });

    jsonResponse(res, 200, { ok: true, stdout, exitCode: 0 });
  } catch (err: unknown) {
    const error = err as Error & { code?: string; killed?: boolean; exitCode?: number };

    if (error.killed) {
      // execFile sets killed=true when the process was terminated due to timeout
      jsonResponse(res, 200, {
        ok: false,
        exitCode: -1,
        error: `command timed out after ${execTimeout}ms`,
      });
      return;
    }

    const exitCode = typeof error.exitCode === "number" ? error.exitCode : -1;
    const stderr = (err as { stderr?: string }).stderr ?? "";

    jsonResponse(res, 200, {
      ok: false,
      exitCode,
      error: stderr || error.message || "command failed",
    });
  }
}

export function startCliBridge(options?: CliBridgeOptions): Promise<CliBridgeHandle> {
  const host = options?.host ?? "127.0.0.1";
  const requestedPort = options?.port ?? 37042;

  const server = http.createServer(async (req, res) => {
    let pathname: string;
    try {
      const url = new URL(req.url ?? "/", `http://${host}`);
      pathname = url.pathname;
    } catch {
      jsonResponse(res, 400, { ok: false, exitCode: -1, error: "malformed URL" });
      return;
    }

    if (pathname !== "/cli-exec") {
      res.writeHead(404, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: false, exitCode: -1, error: "not found" }));
      return;
    }

    if (req.method !== "POST") {
      res.writeHead(405, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: false, exitCode: -1, error: "method not allowed" }));
      return;
    }

    if (!bridgeHostAllowed(headerValue(req.headers.host))) {
      jsonResponse(res, 403, { ok: false, exitCode: -1, error: "Host header is not allowed" });
      return;
    }
    if (!bridgeOriginAllowed(headerValue(req.headers.origin))) {
      jsonResponse(res, 403, { ok: false, exitCode: -1, error: "Origin header is not allowed" });
      return;
    }
    if (!bridgeContentTypeAllowed(headerValue(req.headers["content-type"]))) {
      jsonResponse(res, 415, { ok: false, exitCode: -1, error: "Content-Type must be application/json" });
      return;
    }

    await handleCliExec(req, res);
  });

  return new Promise((resolve, reject) => {
    server.on("error", reject);

    server.listen(requestedPort, host, () => {
      server.removeListener("error", reject);

      const addr = server.address();
      const actualPort = typeof addr === "object" && addr !== null ? addr.port : requestedPort;

      const handle: CliBridgeHandle = {
        get port() {
          return actualPort;
        },
        close() {
          return new Promise<void>((resolveClose, rejectClose) => {
            server.close((err) => (err ? rejectClose(err) : resolveClose()));
          });
        },
      };

      resolve(handle);
    });
  });
}

export function stopCliBridge(handle: CliBridgeHandle): Promise<void> {
  return handle.close();
}
