import http from "node:http";
import { execFile } from "node:child_process";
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
 * e.g. `curl-flow saturn-get_config "id=hello world"`
 *   → { file: "curl-flow", args: ["saturn-get_config", "id=hello world"] }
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
    shell: process.platform === "win32",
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
