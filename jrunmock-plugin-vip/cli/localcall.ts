import type { CommandResult } from "../../src/cli";
import { parseArgs } from "node:util";
import { execFile as nodeExecFile } from "node:child_process";
import { listJavaProcesses } from "../../src/java-utils";
import { attachMockAgent, resolveMockAgentEndpoint } from "../../src/mock-agent-attach";
import { getMockAgentHealth, reloadMockRules, listMockRules } from "../../src/mock-agent-client";
import { parseCommand } from "../../src/cli-bridge-service";
import { DEFAULT_SPRING_CAPTURE_TIMEOUT_SECONDS, EXIT_CODE_OK, EXIT_CODE_EXEC_ERROR } from "../../src/constants";
import { renderResult } from "../../src/output";
import { settings } from "../../src/config";
import { writeFileSync, mkdirSync, existsSync, readdirSync, unlinkSync } from "node:fs";
import { join } from "node:path";

type LocalcallAction = "enable" | "disable" | "status";

const LOCALCALL_OPTIONS = {
  domain: { type: "string" },
  channel: { type: "string" },
  "from-pid": { type: "string" },
  "to-pid": { type: "string" },
  port: { type: "string" },
  "class-name": { type: "string" },
  method: { type: "string" },
  "parameter-types": { type: "string" },
  project: { type: "string" },
} as const;

export type LocalcallIntercept = {
  className: string;
  method: string;
  parameterTypes?: string[];
};

const SPRING_CAPTURE_POLL_INTERVAL_MS = 200;

function optionalNumber(value: string | undefined, _flag: string): number | undefined {
  if (!value) return undefined;
  const n = Number.parseInt(value, 10);
  return Number.isNaN(n) ? undefined : n;
}

function stateDir(): string {
  return settings.resolveStateDir();
}

function projectScriptDir(project: string): string {
  return join(stateDir(), "projects", project);
}

function localcallScriptDir(pid: number, project?: string): string {
  if (project && project.trim()) {
    return projectScriptDir(project.trim());
  }
  return join(stateDir(), "mock-scripts", `pid-${pid}`);
}

function domainToAppName(domain: string): string {
  return domain
    .replace(/\.vip\.vip\.com$/, "")
    .replace(/^osp-/, "");
}

/**
 * Auto-discover caller and provider PIDs from jps output.
 *
 * Provider: matches the appName derived from domain (e.g. "ptp-admin" from "osp-ptp-admin.vip.vip.com")
 *   but only processes whose main_class or raw_line contains "osp-" prefix (i.e. "osp-ptp-admin").
 * Caller: matches the appName but does NOT contain "osp-" prefix (i.e. "ptp-admin" without "osp-").
 *   Also excludes the provider PID to avoid collision.
 */
async function discoverPids(domain: string, fromPid?: number, toPid?: number): Promise<{ callerPid: number; providerPid: number }> {
  if (fromPid != null && toPid != null) {
    return { callerPid: fromPid, providerPid: toPid };
  }
  const processes = await listJavaProcesses();
  const appName = domainToAppName(domain);
  const lowerAppName = appName.toLowerCase();

  let resolvedProvider: number | undefined = toPid;
  let resolvedCaller: number | undefined = fromPid;

  for (const proc of processes) {
    const lower = proc.main_class.toLowerCase();
    const lowerRaw = proc.raw_line.toLowerCase();

    // Provider: contains appName AND has "osp-" prefix or domain in the class/args
    if (resolvedProvider == null) {
      const isProvider = (lower.includes("osp-" + lowerAppName) || lowerRaw.includes("osp-" + lowerAppName))
        || (lower.includes(lowerAppName) && lower.includes("osp"));
      if (isProvider) {
        resolvedProvider = proc.pid;
        continue;
      }
    }

    // Caller: contains appName but NOT "osp-" prefix (exclude provider)
    if (resolvedCaller == null) {
      const isCaller = lower.includes(lowerAppName) && !lower.includes("osp-") && !lowerRaw.includes("osp-");
      if (isCaller) {
        resolvedCaller = proc.pid;
        continue;
      }
    }
  }

  if (resolvedProvider == null) {
    throw new Error(`Cannot find provider JVM for domain "${domain}". Use --to-pid to specify manually.`);
  }
  if (resolvedCaller == null) {
    throw new Error(`Cannot find caller JVM for domain "${domain}". Use --from-pid to specify manually.`);
  }
  return { callerPid: resolvedCaller, providerPid: resolvedProvider };
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/**
 * Wait until the provider mock-agent has captured the Spring ApplicationContext.
 * The context is captured passively inside the agent (SpringContextCaptureAdvice
 * intercepts AbstractApplicationContext#getBean* / FrameworkServlet#processRequest);
 * here we only poll /health for `spring_context: true`.
 */
async function waitForSpringContext(providerPid: number): Promise<void> {
  const endpoint = resolveMockAgentEndpoint(providerPid);
  const deadline = Date.now() + DEFAULT_SPRING_CAPTURE_TIMEOUT_SECONDS * 1000;
  while (Date.now() < deadline) {
    try {
      const health = await getMockAgentHealth(endpoint);
      if (health.spring_context === true) {
        return;
      }
    } catch {
      // Health may briefly fail right after attach; keep polling until deadline.
    }
    await sleep(SPRING_CAPTURE_POLL_INTERVAL_MS);
  }
  throw new Error(
    `Spring context not captured on provider PID ${providerPid} within ${DEFAULT_SPRING_CAPTURE_TIMEOUT_SECONDS}s. ` +
    "The agent captures it on the first Spring bean resolution or servlet request. " +
    "Trigger one request against the target JVM and retry; for a pure background (Saturn worker) JVM " +
    "start the target with -javaagent:<path>/jmock-agent.jar so the context is captured at startup.",
  );
}

function generateForwardRule(domain: string, host: string, port: number): Record<string, unknown> {
  return {
    id: `localcall-${domain.replace(/\./g, "-")}`,
    kind: "forward",
    domain,
    forward: {
      host,
      port,
      timeoutMs: 10000,
      onError: "fallback",
      channel: "bean",
    },
    enabled: true,
    priority: 100,
  };
}

function generateSaturnForwardRule(channel: string, jobClass: string, jobName: string, host: string, port: number, intercept: LocalcallIntercept, jobParameter?: string): Record<string, unknown> {
  const channelSlug = channel.replace(/\./g, "-");
  const forward: Record<string, unknown> = {
      mode: "saturn-direct",
      host,
      port,
      timeoutMs: 10000,
      onError: "fallback",
      channel: "bean",
      jobClass,
      jobName,
  };
  if (jobParameter != null && jobParameter !== "") {
    forward.jobParameter = jobParameter;
  }
  const rule: Record<string, unknown> = {
    id: `vms-saturn-channel-${channelSlug}`,
    className: intercept.className,
    method: intercept.method,
    when: "",
    forward,
    enabled: true,
    priority: 100,
  };
  if (intercept.parameterTypes && intercept.parameterTypes.length > 0) {
    rule.parameterTypes = intercept.parameterTypes;
  }
  return rule;
}

function parseIntercept(values: { "class-name"?: string; method?: string; "parameter-types"?: string }): LocalcallIntercept {
  const className = (values["class-name"] ?? "").trim();
  const method = (values.method ?? "").trim();
  if (!className || !method) {
    throw new Error("--class-name and --method are required for channel mode (the caller intercept point)");
  }
  const rawTypes = values["parameter-types"];
  const parameterTypes = rawTypes
    ? rawTypes.split(",").map((item) => item.trim()).filter((item) => item.length > 0)
    : undefined;
  return { className, method, parameterTypes };
}

async function handleLocalcallEnable(
  domain: string,
  callerPid: number,
  providerPid: number,
  providerPort: number | undefined,
  project?: string,
): Promise<CommandResult> {
  // 1. Attach mock-agent to provider
  const providerScriptDir = localcallScriptDir(providerPid, project);
  await attachMockAgent({
    pid: providerPid,
    scriptDir: providerScriptDir,
    port: providerPort,
  });

  // Resolve provider port — prefer status file, then attach result, then explicit param
  const providerEndpoint = resolveMockAgentEndpoint(providerPid);
  let resolvedProviderPort = providerEndpoint.port || providerPort || 0;
  if (!resolvedProviderPort) {
    throw new Error("Failed to determine provider mock-agent port. Use --port to specify manually.");
  }

  // 2. Wait until the provider agent has captured the Spring context
  await waitForSpringContext(providerPid);

  // 3. Attach mock-agent to caller
  const callerScriptDir = localcallScriptDir(callerPid, project);
  if (!existsSync(callerScriptDir)) {
    mkdirSync(callerScriptDir, { recursive: true });
  }
  await attachMockAgent({
    pid: callerPid,
    scriptDir: callerScriptDir,
  });

  // 4. Generate forward rule and write to caller scriptDir
  const rule = generateForwardRule(domain, "127.0.0.1", resolvedProviderPort);
  const rulePath = join(callerScriptDir, `${rule.id}.mock.json`);
  writeFileSync(rulePath, JSON.stringify(rule, null, 2), "utf-8");

  // 5. Reload caller rules
  const callerEndpoint = resolveMockAgentEndpoint(callerPid);
  await reloadMockRules(callerEndpoint);

  return {
    exitCode: EXIT_CODE_OK,
    output: renderResult({
      success: true,
      data: {
        action: "enable",
        domain,
        callerPid,
        providerPid,
        providerPort: resolvedProviderPort,
        ruleId: rule.id,
      },
    }),
  };
}

// ── Saturn (VMS→Saturn) helpers ──

/**
 * Execute the saturn flow discovery command (default `curl-flow flow
 * job_getJobsByChannel channel=<channel>`) to resolve {domain, jobClass}
 * for a VMS channel. The command is resolved via PATH lookup (configurable
 * via JM_SATURN_FLOW_COMMAND), not a hardcoded framework path.
 */
async function runSaturnFlow(channel: string): Promise<{ domain: string; jobClass: string; jobName: string }> {
  const command = settings.resolveSaturnFlowCommand(channel);
  const { file, args } = parseCommand(command);
  return new Promise((resolve, reject) => {
    nodeExecFile(file, args, { timeout: 30000, maxBuffer: 10 * 1024 * 1024, windowsHide: true, shell: process.platform === "win32" }, (error, stdout, stderr) => {
      if (error) {
        reject(new Error(`flow job_getJobsByChannel failed: ${error.message}\n${stderr ?? ""}`));
        return;
      }
      try {
        const result = JSON.parse(stdout.trim()) as Record<string, unknown>;
        // curl-flow returns { status, message, obj: { jobs: [{ jobName, jobClass, ... }] } }
        const obj = (result.obj as Record<string, unknown> | undefined) ?? {};
        const jobs = (obj.jobs as Array<Record<string, unknown>> | undefined) ?? [];
        const firstJob = jobs[0] ?? {};
        const jobClass = typeof firstJob.jobClass === "string" ? firstJob.jobClass : "";
        const jobName = typeof firstJob.jobName === "string" ? firstJob.jobName : "";
        if (!jobClass) {
          reject(new Error(`flow job_getJobsByChannel returned no jobClass for channel "${channel}": ${String(stdout ?? "").slice(0, 200)}`));
          return;
        }
        resolve({ domain: "", jobClass, jobName });
      } catch (parseError) {
        reject(new Error(`Failed to parse flow output: ${String(stdout ?? "").slice(0, 200)}\n${parseError}`));
      }
    });
  });
}


async function fetchSaturnJobConfig(jobName: string, namespace = "vip.job.psp"): Promise<{ jobParameter?: string; jobClass?: string; jobName?: string; raw?: Record<string, unknown> }> {
  return await new Promise((resolve, reject) => {
    nodeExecFile(
      "cur",
      ["stagingSaturn_getJobConfig", `jobName=${jobName}`, `namespace=${namespace}`],
      { encoding: "utf8", shell: true, windowsHide: true, timeout: 60000 },
      (error, stdout, stderr) => {
        if (error) {
          reject(new Error(`cur stagingSaturn_getJobConfig failed for jobName=${jobName}: ${error.message}\n${stderr || stdout || ""}`));
          return;
        }
        try {
          const parsed = JSON.parse(String(stdout ?? ""));
          const obj = (parsed && typeof parsed === "object" ? (parsed as any).obj : null) as Record<string, unknown> | null;
          if (!obj || typeof obj !== "object") {
            reject(new Error(`cur stagingSaturn_getJobConfig returned unexpected payload: ${String(stdout ?? "").slice(0, 300)}`));
            return;
          }
          resolve({
            jobParameter: typeof obj.jobParameter === "string" ? obj.jobParameter : undefined,
            jobClass: typeof obj.jobClass === "string" ? obj.jobClass : undefined,
            jobName: typeof obj.jobName === "string" ? obj.jobName : undefined,
            raw: obj,
          });
        } catch (parseError) {
          reject(new Error(`Failed to parse cur stagingSaturn_getJobConfig output: ${String(stdout ?? "").slice(0, 200)}\n${parseError}`));
        }
      },
    );
  });
}

async function handleLocalcallEnableSaturn(
  channel: string,
  callerPid: number,
  toPid: number | undefined,
  providerPort: number | undefined,
  intercept: LocalcallIntercept,
  project?: string,
): Promise<CommandResult> {
  if (!toPid) {
    throw new Error("--to-pid is required for channel mode (the Saturn job provider JVM)");
  }

  // 1. Run flow job_getJobsByChannel to discover jobClass + jobName (domain is unused in direct mode)
  const flowResult = await runSaturnFlow(channel);
  const { jobClass, jobName } = flowResult;

  // 1b. Pull Saturn job settings (jobParameter etc.) via cur stagingSaturn_getJobConfig
  // Auth failure must surface — do not silently enable with a null/empty jobParameter.
  const cfg = await fetchSaturnJobConfig(jobName || jobClass);
  const jobParameter = cfg.jobParameter;

  const providerPid = toPid;

  // 2. Attach mock-agent to provider
  const providerScriptDir = localcallScriptDir(providerPid, project);
  await attachMockAgent({
    pid: providerPid,
    scriptDir: providerScriptDir,
    port: providerPort,
  });

  // Resolve provider port
  const providerEndpoint = resolveMockAgentEndpoint(providerPid);
  let resolvedProviderPort = providerEndpoint.port || providerPort || 0;
  if (!resolvedProviderPort) {
    throw new Error("Failed to determine provider mock-agent port. Use --port to specify manually.");
  }

  // 3. Wait until the provider agent has captured the Spring context
  await waitForSpringContext(providerPid);

  // 4. Attach mock-agent to caller
  const callerScriptDir = localcallScriptDir(callerPid, project);
  if (!existsSync(callerScriptDir)) {
    mkdirSync(callerScriptDir, { recursive: true });
  }
  await attachMockAgent({
    pid: callerPid,
    scriptDir: callerScriptDir,
  });

  // 5. Generate saturn-direct forward rule (jobClass/jobName inline; runtime needs no CLI bridge / provider registry)
  const rule = generateSaturnForwardRule(channel, jobClass, jobName, "127.0.0.1", resolvedProviderPort, intercept, jobParameter);
  const rulePath = join(callerScriptDir, `${rule.id}.mock.json`);
  writeFileSync(rulePath, JSON.stringify(rule, null, 2), "utf-8");

  // 6. Reload caller rules
  const callerEndpoint = resolveMockAgentEndpoint(callerPid);
  await reloadMockRules(callerEndpoint);

  return {
    exitCode: EXIT_CODE_OK,
    output: renderResult({
      success: true,
      data: {
        action: "enable",
        mode: "saturn-direct",
        channel,
        jobClass,
        jobName,
        jobParameter: jobParameter ?? null,
        callerPid,
        providerPid,
        providerPort: resolvedProviderPort,
        ruleId: rule.id,
      },
    }),
  };
}

async function handleLocalcallDisable(ruleId: string, callerPid: number, label: string): Promise<CommandResult> {
  const callerScriptDir = localcallScriptDir(callerPid, project);
  const rulePath = join(callerScriptDir, `${ruleId}.mock.json`);

  // Try to disable via HTTP API first
  try {
    const callerEndpoint = resolveMockAgentEndpoint(callerPid);
    const rules = await listMockRules(callerEndpoint);
    const ruleList = (rules as Record<string, unknown>).rules as Array<Record<string, unknown>> | undefined;
    const found = ruleList?.find((r) => r.id === ruleId);
    if (found) {
      const { disableMockRule } = await import("./mock-agent-client");
      await disableMockRule(callerEndpoint, ruleId);
    }
  } catch {
    // Agent may not be running; try file-based approach
  }

  // Remove the rule file and reload
  try {
    if (existsSync(rulePath)) {
      unlinkSync(rulePath);
    }
    const callerEndpoint = resolveMockAgentEndpoint(callerPid);
    await reloadMockRules(callerEndpoint);
  } catch {
    // Best effort
  }

  return {
    exitCode: EXIT_CODE_OK,
    output: renderResult({
      success: true,
      data: { action: "disable", label, callerPid, ruleId },
    }),
  };
}

async function handleLocalcallStatus(callerPid: number | undefined, domain: string | undefined): Promise<CommandResult> {
  const result: Record<string, unknown> = { ok: true, action: "status", rules: [] };

  // If no callerPid provided, scan state dir for mock-agent status files
  const pidsToCheck: number[] = [];
  if (callerPid != null) {
    pidsToCheck.push(callerPid);
  } else {
    const dir = stateDir();
    if (existsSync(dir)) {
      try {
        for (const file of readdirSync(dir)) {
          const match = file.match(/^mock-agent-(\d+)\.json$/);
          if (match) {
            pidsToCheck.push(Number.parseInt(match[1], 10));
          }
        }
      } catch {
        // Cannot read state dir
      }
    }
  }

  const allForwardRules: Array<Record<string, unknown>> = [];
  for (const pid of pidsToCheck) {
    try {
      const endpoint = resolveMockAgentEndpoint(pid);
      const rules = await listMockRules(endpoint);
      const ruleList = (rules as Record<string, unknown>).rules as Array<Record<string, unknown>> | undefined;
      if (ruleList) {
        const forwardRules = ruleList.filter((r) => {
          const forward = r.forward as Record<string, unknown> | undefined;
          return r.kind === "forward" || r.domain != null || (forward != null && forward.mode === "saturn");
        });
        const filtered = domain ? forwardRules.filter((r) => r.domain === domain) : forwardRules;
        for (const r of filtered) {
          r._pid = pid;
          allForwardRules.push(r);
        }
      }
    } catch {
      // Agent unreachable — skip
    }
  }
  result.rules = allForwardRules;

  return { exitCode: EXIT_CODE_OK, output: renderResult({ success: true, data: result }) };
}

export const __testing = {
  domainToAppName,
  generateForwardRule,
  generateSaturnForwardRule,
  runSaturnFlow,
  projectScriptDir,
  localcallScriptDir,
  parseIntercept,
};

export async function handleLocalcall(args: string[]): Promise<CommandResult> {
  try {
    const [action, ...rest] = args;
    const actionName = (action ?? "") as LocalcallAction;

    const { values } = parseArgs({
      args: rest,
      options: LOCALCALL_OPTIONS,
      strict: false,
    });

    const domain = values.domain as string | undefined;
    const channel = values.channel as string | undefined;
    const fromPid = optionalNumber(values["from-pid"] as string | undefined, "--from-pid");
    const toPid = optionalNumber(values["to-pid"] as string | undefined, "--to-pid");
    const providerPort = optionalNumber(values.port as string | undefined, "--port");
    const project = values.project as string | undefined;

    if (actionName === "enable") {
      if (channel) {
        // VMS→Saturn mode
        if (!fromPid) throw new Error("--from-pid is required for channel mode");
        const intercept = parseIntercept({
          "class-name": values["class-name"] as string | undefined,
          method: values.method as string | undefined,
          "parameter-types": values["parameter-types"] as string | undefined,
        });
        return await handleLocalcallEnableSaturn(channel, fromPid, toPid, providerPort, intercept, project);
      }
      if (!domain) throw new Error("--domain or --channel is required for enable");
      const { callerPid, providerPid } = await discoverPids(domain, fromPid, toPid);
      return await handleLocalcallEnable(domain, callerPid, providerPid, providerPort, project);
    }

    if (actionName === "disable") {
      if (channel) {
        const channelSlug = channel.replace(/\./g, "-");
        const ruleId = `vms-saturn-channel-${channelSlug}`;
        if (!fromPid) throw new Error("--from-pid is required for disable");
        return await handleLocalcallDisable(ruleId, fromPid, `channel=${channel}`);
      }
      if (!domain) throw new Error("--domain is required for disable");
      if (!fromPid) throw new Error("--from-pid is required for disable");
      const ruleId = `localcall-${domain.replace(/\./g, "-")}`;
      return await handleLocalcallDisable(ruleId, fromPid, `domain=${domain}`);
    }

    if (actionName === "status") {
      return await handleLocalcallStatus(fromPid, domain);
    }

    return {
      exitCode: EXIT_CODE_EXEC_ERROR,
      output: renderResult({
        success: false,
        message: `Unknown localcall action: ${actionName}. Use enable, disable, or status.`,
      }),
    };
  } catch (error) {
    return {
      exitCode: EXIT_CODE_EXEC_ERROR,
      output: renderResult({
        success: false,
        message: error instanceof Error ? error.message : String(error),
      }),
    };
  }
}
