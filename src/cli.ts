#!/usr/bin/env node

import fs from "node:fs";
import path from "node:path";
import { parseArgs, type ParseArgsOptionsConfig } from "node:util";

import { DEFAULT_CLI_BRIDGE_PORT, EXIT_CODE_ENV_ERROR, EXIT_CODE_EXEC_ERROR, EXIT_CODE_OK, EXIT_CODE_PROCESS_ERROR } from "./constants";
import { startCliBridge } from "./cli-bridge-service";
import { buildHelpText, buildTopicHelpText, normalizeHelpTarget } from "./help-text";
import { CodedError, EnvironmentError, ProcessDiscoveryError } from "./errors";
import { ErrorResult } from "./models";
import { attachMockAgent, errorToMockAttachPayload, resolveMockAgentEndpoint } from "./mock-agent-attach";
import {
  disableMockRule,
  enableMockRule,
  listMockRules,
  MockAgentHttpError,
  reloadMockRules,
  resetMockRules,
} from "./mock-agent-client";
import { renderResult, toPublicResultPayload } from "./output";
import { discoverEnvironment, listJavaProcesses, pidExists } from "./java-utils";
import { startWebServer } from "./web-server";
import { handleLocalcall } from "./localcall";

export type CommandResult = {
  exitCode: number;
  output: string;
};

class CliValidationError extends CodedError {
  constructor(message: string, errorCode = "invalid_argument", suggestedNextActions: string[] = []) {
    super(message, errorCode, suggestedNextActions);
    this.name = "CliValidationError";
  }
}

type ErrorInfo = {
  errorCode: string;
  errorType: string;
  suggestedNextActions: string[];
  message?: string;
  details?: Record<string, unknown>;
};

function parseNumber(value: string | undefined, flagName: string): number | undefined {
  if (value == null) {
    return undefined;
  }
  const parsed = Number.parseInt(value, 10);
  if (Number.isNaN(parsed) || String(parsed) !== value.trim()) {
    throw new CliValidationError(
      `Invalid integer value for ${flagName}: ${value}`,
      "invalid_argument",
      [`Pass an integer to ${flagName}, for example ${flagName} 12345.`],
    );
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
  throw new CliValidationError(`Invalid integer value for ${flagName}`, "invalid_argument");
}

function parseString(value: unknown): string | undefined {
  return typeof value === "string" ? value : undefined;
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value != null && !Array.isArray(value);
}

function buildErrorResult(message: string, info: Partial<ErrorInfo> = {}): CommandResult {
  const payload: ErrorResult = {
    success: false,
    message,
    exit_code: EXIT_CODE_EXEC_ERROR,
    error_type: info.errorType ?? "ValidationError",
    error_code: info.errorCode ?? "unknown_error",
    category: "runtime",
    retryable: false,
    suggested_next_actions: info.suggestedNextActions ?? [],
    details: info.details ?? {},
  };
  return {
    exitCode: EXIT_CODE_EXEC_ERROR,
    output: renderResult(toPublicResultPayload(payload as unknown as Record<string, unknown>)),
  };
}

function stringifyErrors(errors: unknown): string {
  try {
    return typeof errors === "string" ? errors : JSON.stringify(errors ?? "");
  } catch {
    return "";
  }
}

/** Classify an error raised by a CLI command into a stable error_code and next actions. */
function classifyError(error: unknown, pid?: number): ErrorInfo {
  if (error instanceof CodedError) {
    return {
      errorCode: error.errorCode,
      errorType: error instanceof CliValidationError ? "ValidationError" : "RuntimeError",
      suggestedNextActions: error.suggestedNextActions,
    };
  }
  if (error instanceof MockAgentHttpError) {
    const text = `${error.message} ${stringifyErrors(error.errors)}`;
    if (/duplicate id/i.test(text)) {
      return {
        errorCode: "duplicate_rule_id",
        errorType: "RuleValidationError",
        suggestedNextActions: ["Make every rule id unique across .mock.json files in the script directory, then run `jrunmock mock reload --pid <pid>`."],
        details: { agent_code: error.code, errors: error.errors },
      };
    }
    if (/failed to parse json|Unexpected (character|token|end of JSON)|not valid JSON|JSON\.parse/i.test(text) && error.code === "invalid_rules") {
      return {
        errorCode: "invalid_script_json",
        errorType: "RuleValidationError",
        suggestedNextActions: ["Fix the JSON syntax in the .mock.json file named in the message, then run `jrunmock mock reload --pid <pid>`."],
        details: { agent_code: error.code, errors: error.errors },
      };
    }
    return {
      errorCode: error.code,
      errorType: "MockAgentError",
      suggestedNextActions: error.code === "invalid_rules"
        ? ["Fix the rule errors listed in the message, then run `jrunmock mock reload --pid <pid>`."]
        : ["Check the mock agent status and logs for this pid."],
      details: { errors: error.errors, status: error.status },
    };
  }
  const cause = (error as { cause?: unknown } | undefined)?.cause;
  const nodeCode = (error as NodeJS.ErrnoException | undefined)?.code
    ?? (cause as NodeJS.ErrnoException | undefined)?.code;
  const message = `${String((error as Error | undefined)?.message ?? error)} ${String((cause as Error | undefined)?.message ?? "")}`;
  if (nodeCode?.startsWith("ERR_PARSE_ARGS")) {
    return {
      errorCode: "invalid_argument",
      errorType: "ValidationError",
      suggestedNextActions: ["Run `jrunmock <command> --help` to see supported options."],
    };
  }
  if (/fetch failed|ECONNREFUSED|aborted/i.test(message) || nodeCode === "ECONNREFUSED") {
    if (pid != null && !pidExists(pid)) {
      return {
        errorCode: "pid_not_found",
        errorType: "RuntimeError",
        suggestedNextActions: ["Run `jrunmock list` to find a live JVM pid, then retry with that --pid."],
        message: `Target JVM pid ${pid} does not exist (no such process).`,
      };
    }
    return {
      errorCode: "mock_agent_unreachable",
      errorType: "RuntimeError",
      suggestedNextActions: [
        pid != null
          ? `Attach the mock agent first: jrunmock mock attach --pid ${pid} --script-dir <dir>.`
          : "Attach the mock agent first with `jrunmock mock attach --pid <pid> --script-dir <dir>`.",
      ],
      message: pid != null
        ? `Mock agent is not reachable for pid ${pid} (process exists but no mock agent responded).`
        : "Mock agent is not reachable.",
    };
  }
  return {
    errorCode: "runtime_error",
    errorType: "RuntimeError",
    suggestedNextActions: [],
  };
}

function errorPayload(error: unknown, pid?: number): CommandResult {
  const info = classifyError(error, pid);
  const result = buildErrorResult(info.message ?? String((error as Error).message), info);
  if (pid == null) {
    return result;
  }
  try {
    const parsed = JSON.parse(result.output) as Record<string, unknown>;
    if (parsed.pid == null) {
      parsed.pid = pid;
    }
    return { exitCode: result.exitCode, output: JSON.stringify(parsed, null, 2) };
  } catch {
    return result;
  }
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

/** Render a raw result payload (mock-agent contract) as CLI output. */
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

function missingOptionCode(flagName: string): string {
  const normalized = flagName.replace(/^--/, "").replace(/-/g, "_");
  return `missing_${normalized}`;
}

function requireCliNumber(value: unknown, flagName: string): number {
  const parsed = parseOptionalNumber(value, flagName);
  if (parsed == null) {
    throw new CliValidationError(
      `Missing required ${flagName}`,
      missingOptionCode(flagName),
      [`Add ${flagName} <value>. Run \`jrunmock list\` to find a target JVM pid.`],
    );
  }
  return parsed;
}

function requireCliString(value: unknown, flagName: string): string {
  const parsed = parseString(value)?.trim();
  if (!parsed) {
    throw new CliValidationError(
      `Missing required ${flagName}`,
      missingOptionCode(flagName),
      [`Add ${flagName} <value>.`],
    );
  }
  return parsed;
}

/** Best-effort pid extraction for error reporting (never throws). */
function peekPid(rest: string[], includeScriptDir = false): number | undefined {
  try {
    const options = includeScriptDir ? mockOptions(true, true) : mockOptions(false, false, true);
    const { values } = parseWithConfig(rest, options);
    return parseOptionalNumber(values.pid, "--pid");
  } catch {
    return undefined;
  }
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

    return buildErrorResult("No such command", {
      errorCode: "unknown_command",
      suggestedNextActions: ["Run `jrunmock mock --help` to see mock subcommands: attach, reload, list, enable, disable, reset."],
    });
  } catch (error) {
    if (error instanceof CliValidationError) {
      return errorPayload(error);
    }
    if (actionName === "attach") {
      return renderPayload(errorToMockAttachPayload(error, peekPid(rest, true)));
    }
    return errorPayload(error, peekPid(rest));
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

const VERSION_FLAGS = new Set(["--version", "-v", "-V", "version"]);

/**
 * Read the CLI version from this package's package.json.
 * Works for dist/cli.js (__dirname=dist) and for a file under dist/plugins.
 */
export function readCliVersion(fromDir = __dirname): string {
  let dir = path.resolve(fromDir);
  for (let depth = 0; depth < 4; depth++) {
    const candidate = path.join(dir, "package.json");
    try {
      if (fs.existsSync(candidate)) {
        const pkg = JSON.parse(fs.readFileSync(candidate, "utf8")) as { name?: string; version?: string };
        if (typeof pkg.version === "string" && typeof pkg.name === "string" && pkg.name.includes("jrunmock")) {
          return pkg.version;
        }
      }
    } catch {
      // unreadable package.json: keep walking up
    }
    const parent = path.dirname(dir);
    if (parent === dir) {
      break;
    }
    dir = parent;
  }
  return "unknown";
}

export async function executeCli(argv: string[]): Promise<CommandResult> {
  if (argv.length === 1 && VERSION_FLAGS.has(argv[0])) {
    return { exitCode: EXIT_CODE_OK, output: readCliVersion() };
  }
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
