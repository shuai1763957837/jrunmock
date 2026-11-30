import fs from "node:fs";
import os from "node:os";
import path from "node:path";

import { afterEach, beforeEach, describe, expect, it } from "vitest";

import { resolveToolsJar } from "../src/java-utils";
import { __testing } from "../src/mock-agent-attach";

const LAUNCHER_MAIN = "io.jrunmock.MockAgentLauncher";

function baseArgs(javaPath: string) {
  return {
    javaPath,
    agentJar: "/agents/jrunmock-agent.jar",
    pid: 4321,
    scriptDir: "/scripts",
    port: 19003,
    statusFile: "/state/mock-agent-4321.json",
  };
}

describe("mock-agent attach launch args", () => {
  let jdk8: string;
  let jdk9: string;

  beforeEach(() => {
    // JDK 8 布局：<home>/bin/java(.exe) + <home>/lib/tools.jar
    jdk8 = fs.mkdtempSync(path.join(os.tmpdir(), "jm-jdk8-"));
    fs.mkdirSync(path.join(jdk8, "bin"), { recursive: true });
    fs.mkdirSync(path.join(jdk8, "lib"), { recursive: true });
    fs.writeFileSync(path.join(jdk8, "bin", "java.exe"), "");
    fs.writeFileSync(path.join(jdk8, "lib", "tools.jar"), "");
    // JDK 9+ 布局：无 tools.jar
    jdk9 = fs.mkdtempSync(path.join(os.tmpdir(), "jm-jdk9-"));
    fs.mkdirSync(path.join(jdk9, "bin"), { recursive: true });
    fs.writeFileSync(path.join(jdk9, "bin", "java.exe"), "");
  });

  afterEach(() => {
    fs.rmSync(jdk8, { recursive: true, force: true });
    fs.rmSync(jdk9, { recursive: true, force: true });
  });

  it("locates tools.jar for a JDK 8 layout and returns null for JDK 9+", () => {
    expect(resolveToolsJar(path.join(jdk8, "bin", "java.exe"))).toBe(path.join(jdk8, "lib", "tools.jar"));
    expect(resolveToolsJar(path.join(jdk9, "bin", "java.exe"))).toBeNull();
  });

  it("adds tools.jar to the classpath and invokes the launcher main on JDK 8", () => {
    const args = __testing.buildAttachArgs(baseArgs(path.join(jdk8, "bin", "java.exe")));
    expect(args.slice(0, 3)).toEqual([
      "-cp",
      [`/agents/jrunmock-agent.jar`, path.join(jdk8, "lib", "tools.jar")].join(path.delimiter),
      LAUNCHER_MAIN,
    ]);
    expect(args).not.toContain("-jar");
    expect(args).toContain("--status-file");
  });

  it("falls back to -jar on JDK 9+ without tools.jar", () => {
    const args = __testing.buildAttachArgs(baseArgs(path.join(jdk9, "bin", "java.exe")));
    expect(args.slice(0, 2)).toEqual(["-jar", "/agents/jrunmock-agent.jar"]);
    expect(args).not.toContain("-cp");
    expect(args).not.toContain(LAUNCHER_MAIN);
  });
});

describe("mock-agent default control port", () => {
  it("uses 18663 + pid % 1000 and skips the web console port 18680", () => {
    expect(__testing.resolvePort(1)).toBe(18664);
    expect(__testing.resolvePort(17)).toBe(18681);
    expect(__testing.resolvePort(1017)).toBe(18681);
    expect(__testing.resolvePort(217)).toBe(18880);
    expect(__testing.resolvePort(999)).toBe(19662);
    expect(__testing.resolvePort(4321, 19003)).toBe(19003);
  });
});
