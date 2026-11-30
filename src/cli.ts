#!/usr/bin/env node

import { parseArgs, type ParseArgsOptionsConfig } from "node:util";

import { settings } from "./config";
import { DEFAULT_CLI_BRIDGE_PORT, EXIT_CODE_ENV_ERROR, EXIT_CODE_EXEC_ERROR, EXIT_CODE_OK, EXIT_CODE_PROCESS_ERROR } from "./constants";
import { startCliBridge } from "./cli-bridge-service";
import { buildHelpText, buildTopicHelpText, normalizeHelpTarget } from "./help-text";
import { EnvironmentError, ProcessDiscoveryError } from "./errors";
import { ErrorResult } from "./models";
import { attachMockAgent, errorToMockAttachPayload, resolveMockAgentEndpoint } from "./mock-agent-attach";
import {
  disableMockRule,
  enableMockRule,
  listMockRules,
  reloadMockRules,
  resetMockRules,
} from "./mock-agent-client";
import { renderResult, toPublicResultPayload } from "./output";
import { discoverEnvironment, listJavaProcesses } from "./java-utils";
import {
  loadRemoteMockRules,
  remoteMockErrorPayload,
  runRemoteMock,
  type RemoteMockRule,
} from "./remote-mock";
import { startWebServer } from "./web-server";
import { handleLocalcall } from "./localcall";

export type CommandResult = {
  exitCode: number;
  output: string;
};

class CliValidationError extends Error {}

function parseNumber(value: string | undefined, flagName: string): number | undefined {
  if (value == null) {
    return undefined;
  }
  const parsed = Number.parseInt(value, 10);
  if (Number.isNaN(parsed)) {
    throw new CliValidationError(`Invalid integer value for ${flagName}`);
  }
  return parsed;
}

function parseOptionalNumber(value: unknown, flagName: string): number | undefined {
  if (value == null || value === false) {
    return undefined;
  }
  if (typeof value === "number") {
    return value;
  }
  if (typeof value === "string") {
    return parseNumber(value, flagName);
  }
  throw new CliValidationError(`Invalid integer value for ${flagName}`);
}

function parseOptionalPositiveInteger(value: unknown, flagName: string): number | undefined {
  if (value == null || value === false) {
    return undefined;
  }
  const parsed = typeof value === "number" ? value : Number(String(value).trim());
  if (!Number.isInteger(parsed) || parsed <= 0) {
    throw new CliValidationError(`Invalid positive integer value for ${flagName}`);
  }
  return parsed;
}

function parseString(value: unknown): string | undefined {
  return typeof value === "string" ? value : undefined;
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value != null && !Array.isArray(value);
}

function buildErrorResult(message: string, errorType = "ValidationError"): CommandResult {
  const payload: ErrorResult = {
    success: false,
    message,
    exit_code: EXIT_CODE_EXEC_ERROR,
    error_type: errorType,
    error_code: "unknown_error",
    category: "runtime",
    retryable: false,
    suggested_next_actions: [],
    details: {},
  };
  return {
    exitCode: EXIT_CODE_EXEC_ERROR,
    output: renderResult(toPublicResultPayload(payload as unknown as Record<string, unknown>)),
  };
}

function errorPayload(error: unknown): CommandResult {
  const errorType = error instanceof CliValidationError ? "ValidationError" : "RuntimeError";
  return buildErrorResult(String((error as Error).message), errorType);
}

function parseWithConfig(
  args: string[],
  options: ParseArgsOptionsConfig,
): { values: Record<string, unknown>; positionals: string[] } {
  const result = parseArgs({
    args,
    options,
    allowPositionals: true,
    strict: true,
  });
  return {
    values: result.values as Record<string, unknown>,
    positionals: result.positionals,
  };
}

/** Render a raw result payload (mock-agent / remote-mock contract) as CLI output. */
function renderPayload(payload: Record<string, unknown>): CommandResult {
  const renderedPayload = toPublicResultPayload(payload);
  const success = Boolean(payload.success ?? true);
  const exitCode = Number(payload.exit_code ?? EXIT_CODE_EXEC_ERROR);
  return {
    exitCode: success ? EXIT_CODE_OK : exitCode,
    output: renderResult(renderedPayload),
  };
}

function handleHelpText(helpTarget: string): CommandResult {
  try {
    return {
      exitCode: EXIT_CODE_OK,
      output: helpTarget === "" ? buildHelpText() : buildTopicHelpText(helpTarget),
    };
  } catch (error) {
    return {
      exitCode: EXIT_CODE_EXEC_ERROR,
      output: String((error as Error).message),
    };
  }
}

async function handleList(args: string[]): Promise<CommandResult> {
  try {
    parseWithConfig(args, {});
    const result = {
      success: true,
      message: "ok",
      data: {
        environment: discoverEnvironment(),
        processes: listJavaProcesses(),
      },
    };
    return renderPayload(result as unknown as Record<string, unknown>);
  } catch (error) {
    if (error instanceof EnvironmentError) {
      return renderPayload({
        success: false,
        message: String(error.message),
        exit_code: EXIT_CODE_ENV_ERROR,
        error_type: "EnvironmentError",
      });
    }
    if (error instanceof ProcessDiscoveryError) {
      return renderPayload({
        success: false,
        message: String(error.message),
        exit_code: EXIT_CODE_PROCESS_ERROR,
        error_type: "ProcessDiscoveryError",
      });
    }
    return errorPayload(error);
  }
}

function mockOptions(includeScriptDir = false, includePort = false, includeId = false): ParseArgsOptionsConfig {
  return {
    pid: { type: "string" },
    ...(includeScriptDir ? { "script-dir": { type: "string" } } : {}),
    ...(includePort ? { port: { type: "string" } } : {}),
    ...(includePort ? { debug: { type: "boolean", default: false } } : {}),
    ...(includeId ? { id: { type: "string" } } : {}),
  };
}

function requireCliNumber(value: unknown, flagName: string): number {
  const parsed = parseOptionalNumber(value, flagName);
  if (parsed == null) {
    throw new CliValidationError(`Missing required ${flagName}`);
  }
  return parsed;
}

function requireCliString(value: unknown, flagName: string): string {
  const parsed = parseString(value)?.trim();
  if (!parsed) {
    throw new CliValidationError(`Missing required ${flagName}`);
  }
  return parsed;
}

function mockPayload(
  commandId: string,
  pid: number,
  data: Record<string, unknown>,
  message = "mock command success",
): Record<string, unknown> {
  const endpoint = resolveMockAgentEndpoint(pid);
  return {
    success: true,
    message,
    pid,
    data: {
      pid,
      command_id: commandId,
      agent_endpoint: `http://${endpoint.host}:${endpoint.port}`,
      ...data,
    },
  };
}

async function handleMock(args: string[]): Promise<CommandResult> {
  const [action, ...rest] = args;
  const actionName = action ?? "";
  try {
    if (actionName === "attach") {
      const { values } = parseWithConfig(rest, mockOptions(true, true));
      const pid = requireCliNumber(values.pid, "--pid");
      const scriptDir = requireCliString(values["script-dir"], "--script-dir");
      const payload = await attachMockAgent({
        pid,
        scriptDir,
        port: parseOptionalNumber(values.port, "--port"),
        debug: Boolean(values.debug),
      });
      return renderPayload(payload);
    }

    if (["reload", "list", "enable", "disable", "reset"].includes(actionName)) {
      const needsId = actionName === "enable" || actionName === "disable";
      const { values } = parseWithConfig(rest, mockOptions(false, false, needsId));
      const pid = requireCliNumber(values.pid, "--pid");
      const id = needsId ? requireCliString(values.id, "--id") : "";
      const endpoint = resolveMockAgentEndpoint(pid);
      const data =
        actionName === "reload" ? await reloadMockRules(endpoint) :
        actionName === "list" ? await listMockRules(endpoint) :
        actionName === "enable" ? await enableMockRule(endpoint, id) :
        actionName === "disable" ? await disableMockRule(endpoint, id) :
        await resetMockRules(endpoint);
      return renderPayload(mockPayload(`mock-${actionName}`, pid, data));
    }

    return buildErrorResult("No such command");
  } catch (error) {
    if (error instanceof CliValidationError) {
      return errorPayload(error);
    }
    if (actionName === "attach") {
      const pid = (() => {
        try {
          const { values } = parseWithConfig(rest, mockOptions(true, true));
          return parseOptionalNumber(values.pid, "--pid");
        } catch {
          return undefined;
        }
      })();
      return renderPayload(errorToMockAttachPayload(error, pid));
    }
    return errorPayload(error);
  }
}

async function handleRemoteMock(args: string[]): Promise<CommandResult> {
  try {
    const { values } = parseWithConfig(args, {
      host: { type: "string" },
      port: { type: "string" },
      rules: { type: "string" },
      "max-hits": { type: "string" },
      "ttl-seconds": { type: "string", default: "300" },
      "timeout-ms": { type: "string", default: "3000" },
    });
    const host = requireCliString(values.host, "--host");
    const port = requireCliNumber(values.port, "--port");
    const timeoutMs = parseOptionalNumber(values["timeout-ms"], "--timeout-ms") ?? 3000;
    const ttlSeconds = parseOptionalNumber(values["ttl-seconds"], "--ttl-seconds") ?? 300;
    const maxHits = parseOptionalPositiveInteger(values["max-hits"], "--max-hits") ?? 1;
    const rulesPath = requireCliString(values.rules, "--rules");
    const rules = loadRemoteMockRules(rulesPath, { timeoutMs, maxHits });
    const payload = await runRemoteMock({
      host,
      port,
      rules,
      ttlSeconds,
      timeoutMs,
    });
    return renderPayload(payload);
  } catch (error) {
    return renderPayload(remoteMockErrorPayload(error));
  }
}

async function handleRemoteWatch(args: string[]): Promise<CommandResult> {
  try {
    const { values, positionals } = parseWithConfig(args, {
      host: { type: "string" },
      port: { type: "string" },
      "max-hits": { type: "string", default: "1" },
      "ttl-seconds": { type: "string", default: "300" },
      "timeout-ms": { type: "string", default: "3000" },
      when: { type: "string" },
      "parameter-types": { type: "string" },
      "expand-depth": { type: "string", default: "3" },
    });
    const host = requireCliString(values.host, "--host");
    const port = requireCliNumber(values.port, "--port");
    const timeoutMs = parseOptionalNumber(values["timeout-ms"], "--timeout-ms") ?? 3000;
    const ttlSeconds = parseOptionalNumber(values["ttl-seconds"], "--ttl-seconds") ?? 300;
    const maxHits = parseOptionalPositiveInteger(values["max-hits"], "--max-hits") ?? 1;
    const expandDepth = parseOptionalNumber(values["expand-depth"], "--expand-depth") ?? 3;

    const classMethod = positionals[0];
    if (!classMethod || !classMethod.includes(".")) {
      throw new Error("Expected className.methodName as first positional argument (e.g. com.example.UserService.queryName)");
    }
    const lastDot = classMethod.lastIndexOf(".");
    const className = classMethod.slice(0, lastDot);
    const methodName = classMethod.slice(lastDot + 1);

    const when = parseString(values.when) ?? "";
    const parameterTypesStr = parseString(values["parameter-types"]) ?? "";
    const parameterTypes = parameterTypesStr ? parameterTypesStr.split(",").map((s) => s.trim()).filter(Boolean) : [];

    const rules: RemoteMockRule[] = [{
      id: `watch-${className}.${methodName}`,
      className,
      method: methodName,
      parameterTypes,
      when,
      enabled: true,
      priority: 0,
      maxHits,
      timeoutMs,
      observe: true,
      expandDepth,
    }];

    const payload = await runRemoteMock({ host, port, rules, ttlSeconds, timeoutMs });
    return renderPayload(payload);
  } catch (error) {
    return renderPayload(remoteMockErrorPayload(error));
  }
}

async function handleWeb(args: string[]): Promise<CommandResult> {
  const { values } = parseWithConfig(args, {
    port: { type: "string" },
  });
  try {
    const started = await startWebServer({
      port: parseOptionalNumber(values.port, "--port"),
    });
    // Best-effort: cli rules inside attached agents call back into the bridge.
    // A pre-existing bridge on the port is fine (already running elsewhere).
    let bridgeStatus = "not-started";
    let bridgePort: number | null = null;
    try {
      const bridge = await startCliBridge({ port: DEFAULT_CLI_BRIDGE_PORT });
      bridgeStatus = "started";
      bridgePort = bridge.port;
    } catch {
      bridgeStatus = "already-running";
      bridgePort = DEFAULT_CLI_BRIDGE_PORT;
    }
    const payload = {
      success: true,
      message: "jrunmock web started",
      data: {
        host: "127.0.0.1",
        port: started.port,
        url: started.url,
        cli_bridge: { status: bridgeStatus, port: bridgePort },
      },
    };
    return renderPayload(payload);
  } catch (error) {
    return errorPayload(error);
  }
}

async function handleBridge(args: string[]): Promise<CommandResult> {
  const { values } = parseWithConfig(args, {
    port: { type: "string" },
  });
  const port = parseOptionalNumber(values.port, "--port") ?? DEFAULT_CLI_BRIDGE_PORT;
  let bridge;
  try {
    bridge = await startCliBridge({ port });
  } catch (error) {
    return errorPayload(error);
  }
  process.stdout.write(`jrunmock bridge listening on 127.0.0.1:${bridge.port}\n`);
  let exitCode = EXIT_CODE_OK;
  const shutdown = (signal: string): void => {
    process.stdout.write(`jrunmock bridge received ${signal}, shutting down\n`);
    bridge.close().then(
      () => {
        process.exitCode = EXIT_CODE_OK;
        process.exit(EXIT_CODE_OK);
      },
      () => {
        exitCode = EXIT_CODE_EXEC_ERROR;
        process.exit(exitCode);
      },
    );
  };
  process.on("SIGINT", () => shutdown("SIGINT"));
  process.on("SIGTERM", () => shutdown("SIGTERM"));
  // Keep the process alive until signal; the CLI result shape is unused in this mode.
  await new Promise<void>(() => undefined);
  return { exitCode, output: "" };
}

export async function executeCli(argv: string[]): Promise<CommandResult> {
  const helpTarget = normalizeHelpTarget(argv);
  if (helpTarget !== null) {
    return handleHelpText(helpTarget);
  }

  const [first, second, ...rest] = argv;
  if (first === "help") {
    return {
      exitCode: EXIT_CODE_EXEC_ERROR,
      output: "jrunmock help 已移除，请使用 jrunmock --help 或 jrunmock <命令> --help",
    };
  }
  if (first === "list") return await handleList([second, ...rest].filter((item): item is string => item != null));
  if (first === "mock") return await handleMock([second, ...rest].filter((item): item is string => item != null));
  if (first === "localcall") return await handleLocalcall([second, ...rest].filter((item): item is string => item != null));
  if (first === "remote-mock") return await handleRemoteMock([second, ...rest].filter((item): item is string => item != null));
  if (first === "remote-watch") return await handleRemoteWatch([second, ...rest].filter((item): item is string => item != null));
  if (first === "web") return await handleWeb([second, ...rest].filter((item): item is string => item != null));
  if (first === "bridge") return await handleBridge([second, ...rest].filter((item): item is string => item != null));
  return {
    exitCode: EXIT_CODE_EXEC_ERROR,
    output: "No such command",
  };
}

export async function main(argv: string[] = process.argv.slice(2)): Promise<number> {
  const result = await executeCli(argv);
  process.stdout.write(`${result.output}\n`);
  return result.exitCode;
}

if (require.main === module) {
  main().then(
    (code) => {
      process.exitCode = code;
    },
    (error) => {
      process.stderr.write(`${String((error as Error).message)}\n`);
      process.exitCode = 1;
    },
  );
}
