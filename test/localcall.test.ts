import { describe, expect, it, vi } from "vitest";

import { validateMockScriptContent } from "../src/mock-script-store";
import { __testing, handleLocalcall } from "../jrunmock-plugin-vip/cli/localcall";
import { settings } from "../src/config";

const { domainToAppName, generateForwardRule, generateSaturnForwardRule, runSaturnFlow, parseIntercept } = __testing;

const INTERCEPT = { className: "com.example.Producer", method: "publish", parameterTypes: ["com.example.Message"] };

// Saturn flow discovery shells out to `curl-flow`; stub execFile so runSaturnFlow
// can be exercised without a real curl-flow binary on PATH.
const { execFileMock } = vi.hoisted(() => ({ execFileMock: vi.fn() }));
vi.mock("node:child_process", async () => {
  const actual = await vi.importActual<typeof import("node:child_process")>("node:child_process");
  return {
    ...actual,
    execFile: execFileMock,
  };
});

describe("validateMockScriptContent — forward rules", () => {
  it("accepts valid forward rule with domain + forward.port + channel:bean", () => {
    const rule = {
      id: "fwd-1",
      kind: "forward",
      domain: "osp-order.vip.vip.com",
      pointcut: null,
      forward: { host: "127.0.0.1", port: 9090, channel: "bean", onError: "fallback" },
    };
    const result = validateMockScriptContent(JSON.stringify(rule));
    expect(result.ok).toBe(true);
    expect(result.ruleCount).toBe(1);
  });

  it("rejects forward rule with only a legacy pointcut field and no domain or className", () => {
    const rule = {
      id: "fwd-2",
      kind: "forward",
      domain: "",
      pointcut: "com.vip.OrderService.query",
      forward: { host: "127.0.0.1", port: 8080, channel: "local" },
    };
    const result = validateMockScriptContent(JSON.stringify(rule));
    expect(result.ok).toBe(false);
    expect(result.errors[0].message).toContain("domain or className");
  });

  it("accepts saturn-direct forward rule with className and no domain", () => {
    const rule = {
      id: "fwd-saturn",
      kind: "forward",
      className: "com.vip.ptp.vms.TagProductImportProducer",
      method: "publish",
      forward: { host: "127.0.0.1", port: 18900, mode: "saturn-direct", jobClass: "com.vip.psp.job.TagProductImportJob" },
    };
    const result = validateMockScriptContent(JSON.stringify(rule));
    expect(result.ok).toBe(true);
    expect(result.ruleCount).toBe(1);
  });

  it("rejects forward rule missing both domain and className", () => {
    const rule = {
      id: "fwd-3",
      kind: "forward",
      forward: { host: "127.0.0.1", port: 9090 },
    };
    const result = validateMockScriptContent(JSON.stringify(rule));
    expect(result.ok).toBe(false);
    expect(result.errors[0].message).toContain("domain or className");
  });

  it("accepts forward rule with domain present (pointcut field is ignored, not enforced as mutually exclusive)", () => {
    // pointcut is not a validated field, so a domain-bearing rule is valid
    // even when pointcut is also present.
    const rule = {
      id: "fwd-4",
      kind: "forward",
      domain: "osp-order.vip.vip.com",
      pointcut: "com.vip.OrderService.query",
      forward: { host: "127.0.0.1", port: 9090 },
    };
    const result = validateMockScriptContent(JSON.stringify(rule));
    expect(result.ok).toBe(true);
    expect(result.ruleCount).toBe(1);
  });

  it("rejects forward rule with invalid channel value", () => {
    const rule = {
      id: "fwd-5",
      kind: "forward",
      domain: "osp-order.vip.vip.com",
      forward: { host: "127.0.0.1", port: 9090, channel: "invalid" },
    };
    const result = validateMockScriptContent(JSON.stringify(rule));
    expect(result.ok).toBe(false);
    expect(result.errors[0].message).toContain("channel");
  });

  it("rejects forward rule without forward object", () => {
    const rule = {
      id: "fwd-6",
      kind: "forward",
      domain: "osp-order.vip.vip.com",
    };
    const result = validateMockScriptContent(JSON.stringify(rule));
    expect(result.ok).toBe(false);
    expect(result.errors[0].message).toContain("forward");
  });

  it("rejects forward rule with invalid onError", () => {
    const rule = {
      id: "fwd-7",
      kind: "forward",
      domain: "osp-order.vip.vip.com",
      forward: { host: "127.0.0.1", port: 9090, onError: "explode" },
    };
    const result = validateMockScriptContent(JSON.stringify(rule));
    expect(result.ok).toBe(false);
    expect(result.errors[0].message).toContain("onError");
  });
});

describe("domainToAppName", () => {
  it("strips .vip.vip.com suffix and osp- prefix", () => {
    expect(domainToAppName("osp-ptp-admin.vip.vip.com")).toBe("ptp-admin");
  });

  it("strips .vip.vip.com suffix and osp- prefix for order", () => {
    expect(domainToAppName("osp-order.vip.vip.com")).toBe("order");
  });

  it("returns unchanged when no .vip.vip.com suffix and no osp- prefix", () => {
    expect(domainToAppName("simple-service")).toBe("simple-service");
  });
});

describe("generateForwardRule", () => {
  it("produces a valid forward rule", () => {
    const rule = generateForwardRule("osp-order.vip.vip.com", "127.0.0.1", 9090);
    const result = validateMockScriptContent(JSON.stringify(rule));
    expect(result.ok).toBe(true);
    expect(rule.id).toBe("localcall-osp-order-vip-vip-com");
    expect(rule.kind).toBe("forward");
    expect(rule.domain).toBe("osp-order.vip.vip.com");
    expect((rule.forward as Record<string, unknown>).port).toBe(9090);
    expect((rule.forward as Record<string, unknown>).channel).toBe("bean");
  });
});

describe("generateSaturnForwardRule", () => {
  it("produces a mock rule with className, method, when, and forward with saturn-direct mode", () => {
    const rule = generateSaturnForwardRule(
      "channel.ptp.tag.product.import",
      "com.vip.psp.job.TagProductImportJob",
      "TagProductImportJob",
      "127.0.0.1",
      18900, INTERCEPT,
    );
    const result = validateMockScriptContent(JSON.stringify(rule));
    expect(result.ok).toBe(true);
    expect(rule.id).toBe("vms-saturn-channel-channel-ptp-tag-product-import");
    expect(rule.className).toBe("com.example.Producer");
    expect(rule.method).toBe("publish");
    expect(rule.when).toBe("");
  });

  it("includes forward with mode=saturn-direct, inline jobClass/jobName, and no cliDiscovery", () => {
    const rule = generateSaturnForwardRule(
      "channel.ptp.tag.product.import",
      "com.vip.psp.job.TagProductImportJob",
      "TagProductImportJob",
      "127.0.0.1",
      18900, INTERCEPT,
    );
    const forward = rule.forward as Record<string, unknown>;
    expect(forward.mode).toBe("saturn-direct");
    expect(forward.host).toBe("127.0.0.1");
    expect(forward.port).toBe(18900);
    expect(forward.timeoutMs).toBe(10000);
    expect(forward.onError).toBe("fallback");
    expect(forward.channel).toBe("bean");
    expect(forward.jobClass).toBe("com.vip.psp.job.TagProductImportJob");
    expect(forward.jobName).toBe("TagProductImportJob");
    expect(forward.cliDiscovery).toBeUndefined();
  });

  it("replaces dots with dashes in channel for rule id", () => {
    const rule = generateSaturnForwardRule(
      "channel.order.sync",
      "com.vip.psp.job.OrderSyncJob",
      "OrderSyncJob",
      "127.0.0.1",
      8080, INTERCEPT,
    );
    expect(rule.id).toBe("vms-saturn-channel-channel-order-sync");
  });

  it("uses the caller-provided intercept class, method, and parameterTypes", () => {
    const rule = generateSaturnForwardRule(
      "channel.ptp.tag.product.import",
      "com.vip.psp.job.TagProductImportJob",
      "TagProductImportJob",
      "127.0.0.1",
      18900, INTERCEPT,
    );
    expect(rule.parameterTypes).toEqual(["com.example.Message"]);
  });
});

describe("runSaturnFlow", () => {
  it("parses jobClass and jobName from flow output (domain is empty in direct mode)", async () => {
    const flowOutput = JSON.stringify({
      status: 0,
      message: "",
      obj: {
        jobs: [
          {
            jobName: "TagProductImportJob",
            jobClass: "com.vip.psp.job.TagProductImportJob",
            description: "",
          },
        ],
      },
    });
    execFileMock.mockImplementation(
      (
        _file: string,
        _args: string[],
        _opts: unknown,
        cb: (err: Error | null, stdout: string, stderr: string) => void,
      ) => {
        cb(null, flowOutput, "");
      },
    );

    const result = await runSaturnFlow("channel.ptp.tag.product.import");
    expect(result.domain).toBe("");
    expect(result.jobClass).toBe("com.vip.psp.job.TagProductImportJob");
    expect(result.jobName).toBe("TagProductImportJob");
  });

  it("rejects when flow output has no jobClass", async () => {
    const flowOutput = JSON.stringify({
      status: 0,
      message: "",
      obj: { jobs: [{ jobName: "TagProductImportJob", description: "" }] },
    });
    execFileMock.mockImplementation(
      (
        _file: string,
        _args: string[],
        _opts: unknown,
        cb: (err: Error | null, stdout: string, stderr: string) => void,
      ) => {
        cb(null, flowOutput, "");
      },
    );

    await expect(runSaturnFlow("channel.ptp.tag.product.import")).rejects.toThrow(
      /returned no jobClass/,
    );
  });
});

describe("settings.resolveSaturnFlowCommand", () => {
  it("interpolates {{channel}} into the configured command", () => {
    const cmd = settings.resolveSaturnFlowCommand("channel.ptp.agent.tagging");
    expect(cmd).toContain("channel=channel.ptp.agent.tagging");
    expect(cmd).not.toContain("{{channel}}");
  });

  it("default command resolves curl-flow via PATH, not a framework path", () => {
    const cmd = settings.resolveSaturnFlowCommand("ch");
    expect(cmd.startsWith("curl-flow ")).toBe(true);
    expect(cmd).not.toContain("node ");
    expect(cmd).not.toContain("\\bin\\");
    expect(cmd).not.toContain("/bin/");
  });

  it("generateSaturnForwardRule carries inline jobClass/jobName (no cliDiscovery in direct mode)", () => {
    const rule = generateSaturnForwardRule(
      "channel.test",
      "com.vip.psp.job.TagProductImportJob",
      "TagProductImportJob",
      "127.0.0.1",
      9090, INTERCEPT,
    );
    const forward = rule.forward as Record<string, unknown>;
    // saturn-direct mode embeds jobClass/jobName inline; discovery now happens
    // up front via runSaturnFlow -> settings.resolveSaturnFlowCommand, so the
    // rule no longer carries a cliDiscovery block.
    expect(forward.cliDiscovery).toBeUndefined();
    expect(forward.jobClass).toBe("com.vip.psp.job.TagProductImportJob");
    expect(forward.jobName).toBe("TagProductImportJob");
  });
});

describe("handleLocalcall routing", () => {
  it("rejects enable without --domain or --channel", async () => {
    const result = await handleLocalcall(["enable"]);
    const payload = JSON.parse(result.output) as Record<string, unknown>;
    expect(payload.success).toBe(false);
    expect(String(payload.message)).toContain("--domain or --channel is required");
  });

  it("rejects channel-mode enable without --from-pid", async () => {
    const result = await handleLocalcall(["enable", "--channel", "channel.test"]);
    const payload = JSON.parse(result.output) as Record<string, unknown>;
    expect(payload.success).toBe(false);
    expect(String(payload.message)).toContain("--from-pid is required for channel mode");
  });

  it("rejects channel-mode disable without --from-pid", async () => {
    const result = await handleLocalcall(["disable", "--channel", "channel.test"]);
    const payload = JSON.parse(result.output) as Record<string, unknown>;
    expect(payload.success).toBe(false);
    expect(String(payload.message)).toContain("--from-pid is required for disable");
  });

  it("rejects domain-mode disable without --from-pid", async () => {
    const result = await handleLocalcall(["disable", "--domain", "osp-test.vip.vip.com"]);
    const payload = JSON.parse(result.output) as Record<string, unknown>;
    expect(payload.success).toBe(false);
    expect(String(payload.message)).toContain("--from-pid is required for disable");
  });
});


describe("channel intercept flags", () => {
  it("parseIntercept requires class-name and method", () => {
    expect(() => parseIntercept({})).toThrow(/--class-name and --method are required/);
    expect(parseIntercept({ "class-name": "com.example.Foo", method: "bar", "parameter-types": "A, B" })).toEqual({
      className: "com.example.Foo",
      method: "bar",
      parameterTypes: ["A", "B"],
    });
  });

  it("rejects channel enable without --class-name and --method", async () => {
    const result = await handleLocalcall([
      "enable",
      "--channel",
      "channel.example",
      "--from-pid",
      "1",
      "--to-pid",
      "2",
    ]);
    expect(result.exitCode).not.toBe(0);
    expect(result.output).toMatch(/--class-name and --method are required/);
  });
});
