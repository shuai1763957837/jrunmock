import { describe, expect, it } from "vitest";

import { executeCli } from "../src/cli";
import { HELP_TEXTS, HELP_TOPICS } from "../src/help-text";

describe("help-text", () => {
  it("should return overview text for jrunmock --help", async () => {
    const result = await executeCli(["--help"]);
    expect(result.exitCode).toBe(0);
    expect(result.output).toContain("jrunmock --help");
    expect(result.output).toContain("jrunmock list");
    expect(result.output).toContain("jrunmock remote-mock");
    expect(result.output).toContain("jrunmock mock");
    expect(result.output).not.toContain("jrc");
    expect(() => JSON.parse(result.output)).toThrow();
  });

  it("should render top-level help for bare invocation", async () => {
    const result = await executeCli([]);
    expect(result.exitCode).toBe(0);
    expect(result.output).toContain("jrunmock list");
    expect(result.output).toContain("jrunmock mock");
  });

  it("should render mock command help with subcommand usage", async () => {
    const result = await executeCli(["mock", "--help"]);
    expect(result.exitCode).toBe(0);
    expect(result.output).toContain("jrunmock mock --help");
    expect(result.output).toContain("jrunmock mock attach --pid 12345 --script-dir");
    expect(result.output).toContain("jrunmock mock reload --pid 12345");
    expect(result.output).toContain("jrunmock mock list --pid 12345");
    expect(result.output).toContain("jrunmock mock reset --pid 12345");
    expect(result.output).toContain("示例 .mock.json");
    expect(result.output).toContain('"id": "pricing-return"');
    expect(result.output).toContain('"returns": {');
    expect(result.output).toContain('"throws": {');

    const attachResult = await executeCli(["mock", "attach", "--help"]);
    expect(attachResult.exitCode).toBe(0);
    expect(attachResult.output).toContain("jrunmock mock attach --pid 12345 --script-dir");
  });

  it("should render remote-mock and remote-watch help", async () => {
    const remoteMock = await executeCli(["remote-mock", "--help"]);
    expect(remoteMock.output).toContain("jrunmock remote-mock --help");
    expect(remoteMock.output).toContain("--rules");

    const remoteWatch = await executeCli(["remote-watch", "--help"]);
    expect(remoteWatch.output).toContain("jrunmock remote-watch --help");
    expect(remoteWatch.output).toContain("--expand-depth");
  });

  it("should render localcall, web, and bridge help", async () => {
    const localcall = await executeCli(["localcall", "--help"]);
    expect(localcall.output).toContain("jrunmock localcall --help");
    expect(localcall.output).toContain("--domain");

    const web = await executeCli(["web", "--help"]);
    expect(web.output).toContain("jrunmock web --help");

    const bridge = await executeCli(["bridge", "--help"]);
    expect(bridge.output).toContain("jrunmock bridge --help");
  });

  it("should reject removed jrunmock help subcommand", async () => {
    const result = await executeCli(["help"]);
    expect(result.exitCode).toBe(5);
    expect(result.output).toContain("jrunmock --help");
  });

  it("should reject unknown help topic", async () => {
    const result = await executeCli(["--help", "unknown-topic"]);
    expect(result.exitCode).toBe(5);
    expect(result.output).toContain("未知帮助主题");
    expect(result.output).toContain("可用主题");
  });

  it("should keep all topics free of legacy branding", () => {
    for (const topic of HELP_TOPICS) {
      expect(HELP_TEXTS[topic]).not.toMatch(/jrc|jruntime|Arthas vmtool/);
    }
  });
});
