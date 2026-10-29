import fs from "node:fs";
import http, { type IncomingMessage, type ServerResponse } from "node:http";
import path from "node:path";

import { settings } from "./config";
import { dispatchWebApi } from "./web-api";

export type WebServerOptions = {
  port?: number;
};

export type StartedWebServer = {
  server: http.Server;
  port: number;
  url: string;
};

const STATIC_TYPES: Record<string, string> = {
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
};

function webRoot(): string {
  const distRoot = path.join(__dirname, "web");
  if (fs.existsSync(path.join(distRoot, "index.html"))) {
    return distRoot;
  }
  return path.resolve(__dirname, "..", "src", "web");
}

function parsePort(port?: number): number {
  if (port != null) {
    return port;
  }
  const selected = settings.web_port;
  return selected > 0 ? selected : 18680;
}

function writeJson(response: ServerResponse, status: number, body: Record<string, unknown>): void {
  const bytes = Buffer.from(JSON.stringify(body, null, 2), "utf8");
  response.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": bytes.length,
  });
  response.end(bytes);
}

function hostAllowed(hostHeader: string | undefined): boolean {
  if (!hostHeader) {
    return true;
  }
  const host = hostHeader.split(":")[0].toLowerCase();
  return host === "127.0.0.1" || host === "localhost";
}

async function readBody(request: IncomingMessage): Promise<unknown> {
  const chunks: Buffer[] = [];
  for await (const chunk of request) {
    chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk)));
  }
  if (chunks.length === 0) {
    return undefined;
  }
  const text = Buffer.concat(chunks).toString("utf8");
  if (!text.trim()) {
    return undefined;
  }
  return JSON.parse(text);
}

function staticPath(urlPath: string): string | null {
  const root = webRoot();
  const relative = urlPath === "/" ? "index.html" : decodeURIComponent(urlPath.replace(/^\/+/, ""));
  const fullPath = path.resolve(root, relative);
  const rootWithSep = root.endsWith(path.sep) ? root : root + path.sep;
  if (fullPath !== root && !fullPath.startsWith(rootWithSep)) {
    return null;
  }
  return fullPath;
}

function serveStatic(urlPath: string, response: ServerResponse): void {
  const filePath = staticPath(urlPath);
  if (!filePath || !fs.existsSync(filePath) || !fs.statSync(filePath).isFile()) {
    writeJson(response, 404, { ok: false, code: "not_found", message: "static asset not found" });
    return;
  }
  const ext = path.extname(filePath);
  const bytes = fs.readFileSync(filePath);
  response.writeHead(200, {
    "Content-Type": STATIC_TYPES[ext] ?? "application/octet-stream",
    "Content-Length": bytes.length,
    "Cache-Control": "no-store",
  });
  response.end(bytes);
}

async function handleRequest(request: IncomingMessage, response: ServerResponse): Promise<void> {
  const rawUrl = request.url ?? "/";
  const parsed = new URL(rawUrl, "http://127.0.0.1");
  if (!hostAllowed(request.headers.host)) {
    writeJson(response, 403, { ok: false, code: "invalid_host", message: "Host header is not allowed" });
    return;
  }
  if (!parsed.pathname.startsWith("/api/")) {
    serveStatic(parsed.pathname, response);
    return;
  }
  let body: unknown;
  try {
    body = request.method === "GET" || request.method === "HEAD" ? undefined : await readBody(request);
  } catch (error) {
    writeJson(response, 400, { ok: false, code: "invalid_json", message: String((error as Error).message) });
    return;
  }
  const result = await dispatchWebApi({ method: request.method ?? "GET", path: parsed.pathname, body });
  writeJson(response, result.status, result.body);
}

export async function startWebServer(options: WebServerOptions = {}): Promise<StartedWebServer> {
  const port = parsePort(options.port);
  const server = http.createServer((request, response) => {
    handleRequest(request, response).catch((error) => {
      writeJson(response, 500, { ok: false, code: "internal_error", message: String((error as Error).message) });
    });
  });
  await new Promise<void>((resolve, reject) => {
    server.once("error", reject);
    server.listen(port, "127.0.0.1", () => {
      server.off("error", reject);
      resolve();
    });
  });
  const actualPort = (server.address() as { port: number }).port;
  const url = `http://127.0.0.1:${actualPort}/`;
  return { server, port: actualPort, url };
}

export const __testing = {
  hostAllowed,
  staticPath,
  webRoot,
};
