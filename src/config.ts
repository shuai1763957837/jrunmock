import fs from "node:fs";
import os from "node:os";
import path from "node:path";

import {
  DEFAULT_ATTACH_TIMEOUT_SECONDS,
  DEFAULT_ENCODING,
  DEFAULT_SATURN_FLOW_COMMAND,
  DEFAULT_STATE_DIR,
  LEGACY_STATE_DIR,
  DEFAULT_TIMEOUT_SECONDS,
  DEFAULT_WEB_PORT,
} from "./constants";

function expandUser(inputPath: string): string {
  if (!inputPath.startsWith("~")) {
    return inputPath;
  }
  return path.join(os.homedir(), inputPath.slice(1));
}

function readEnvValue(names: string[], defaultValue = ""): string {
  for (const name of names) {
    const raw = process.env[name];
    if (raw != null && raw.trim() !== "") {
      return raw.trim();
    }
  }
  return defaultValue;
}

function readPositiveFloat(envNames: string[], defaultValue: number): number {
  const raw = readEnvValue(envNames);
  if (!raw) {
    return defaultValue;
  }
  const parsed = Number(raw);
  if (!Number.isFinite(parsed) || parsed <= 0) {
    return defaultValue;
  }
  return parsed;
}


function defaultStateDir(): string {
  const legacy = expandUser(LEGACY_STATE_DIR);
  const modern = expandUser(DEFAULT_STATE_DIR);
  try {
    if (fs.existsSync(legacy) && !fs.existsSync(modern)) {
      return LEGACY_STATE_DIR;
    }
  } catch {
    // fall through to the new default
  }
  return DEFAULT_STATE_DIR;
}

export class Settings {
  encoding: string;
  timeout_seconds: number;
  attach_timeout_seconds: number;
  java_path: string;
  state_dir: string;
  mock_agent_jar: string;
  mock_script_dir: string;
  mock_port: number;
  web_port: number;
  saturn_flow_command: string;

  constructor() {
    this.encoding = readEnvValue(["JRUNMOCK_ENCODING", "JM_ENCODING"], DEFAULT_ENCODING);
    this.timeout_seconds = Number.parseInt(
      readEnvValue(["JRUNMOCK_TIMEOUT", "JM_TIMEOUT"], String(DEFAULT_TIMEOUT_SECONDS)),
      10,
    );
    this.attach_timeout_seconds = readPositiveFloat(
      ["JRUNMOCK_ATTACH_TIMEOUT_SECONDS", "JM_ATTACH_TIMEOUT_SECONDS"],
      DEFAULT_ATTACH_TIMEOUT_SECONDS,
    );
    this.java_path = readEnvValue(["JRUNMOCK_JAVA_PATH", "JM_JAVA_PATH"]);
    this.state_dir = readEnvValue(["JRUNMOCK_STATE_DIR", "JM_STATE_DIR"], defaultStateDir());
    this.mock_agent_jar = readEnvValue(["JRUNMOCK_AGENT_JAR", "JM_MOCK_AGENT_JAR"]);
    this.mock_script_dir = readEnvValue(["JRUNMOCK_SCRIPT_DIR", "JM_MOCK_SCRIPT_DIR"], path.join(process.cwd(), "mock-scripts"));
    this.mock_port = Number.parseInt(readEnvValue(["JRUNMOCK_PORT", "JM_MOCK_PORT"], "0"), 10);
    this.web_port = Number.parseInt(readEnvValue(["JRUNMOCK_WEB_PORT", "JM_WEB_PORT"], String(DEFAULT_WEB_PORT)), 10);
    this.saturn_flow_command = readEnvValue(
      ["JRUNMOCK_SATURN_FLOW_COMMAND", "JM_SATURN_FLOW_COMMAND"],
      DEFAULT_SATURN_FLOW_COMMAND,
    );
  }

  resolveStateDir(): string {
    return expandUser(this.state_dir || DEFAULT_STATE_DIR);
  }

  resolveJavaPath(): string | null {
    return this.java_path ? expandUser(this.java_path) : null;
  }

  resolveMockAgentJar(): string | null {
    return this.mock_agent_jar ? expandUser(this.mock_agent_jar) : null;
  }

  resolveMockScriptDir(): string {
    return expandUser(this.mock_script_dir);
  }

  resolveProjectScriptDir(project: string): string {
    return path.join(this.resolveStateDir(), "projects", project);
  }

  /**
   * Resolve the saturn flow discovery command for the given channel.
   * The command template may contain `{{channel}}` which is interpolated to the
   * channel value. Executed via PATH lookup (default `curl-flow`), not a hardcoded
   * framework path. Override with JM_SATURN_FLOW_COMMAND env var.
   */
  resolveSaturnFlowCommand(channel: string): string {
    return this.saturn_flow_command.replaceAll("{{channel}}", channel);
  }
}

export const settings = new Settings();
export const expandUserPath = expandUser;
