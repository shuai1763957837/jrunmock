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

describe("plugin jar discovery", () => {
  const envKeys = ["JRUNMOCK_PLUGIN_JAR", "JM_PLUGIN_JAR"] as const;
  let savedEnv: Record<string, string | undefined>;
  let tmp: string;

  beforeEach(() => {
    savedEnv = {};
    for (const key of envKeys) {
      savedEnv[key] = process.env[key];
      delete process.env[key];
    }
    tmp = fs.mkdtempSync(path.join(os.tmpdir(), "jrunmock-plugin-jars-"));
  });

  afterEach(() => {
    for (const key of envKeys) {
      if (savedEnv[key] === undefined) {
        delete process.env[key];
      } else {
        process.env[key] = savedEnv[key];
      }
    }
    fs.rmSync(tmp, { recursive: true, force: true });
  });

  function writeFile(root: string, rel: string, contents = "jar"): string {
    const full = path.join(root, rel);
    fs.mkdirSync(path.dirname(full), { recursive: true });
    fs.writeFileSync(full, contents);
    return path.resolve(full);
  }

  it("finds jrunmock-plugin-*/target jars when the CLI is bundled under dist/plugins", () => {
    const repo = path.join(tmp, "repo");
    const jar = writeFile(repo, path.join("jrunmock-plugin-vip", "target", "jrunmock-plugin-vip.jar"));
    writeFile(repo, "package.json", JSON.stringify({ name: "jrunmock" }));
    const fromDir = path.join(repo, "dist", "plugins");
    fs.mkdirSync(fromDir, { recursive: true });
    // packageRoot=dist is the wrong parent that bundled vip.js used to use
    const found = __testing.resolvePluginJars(path.join(repo, "dist"), { fromDir });
    expect(found).toContain(jar);
  });

  it("finds jars in plugins/ and next to the agent jar", () => {
    const repo = path.join(tmp, "repo");
    writeFile(repo, "package.json", JSON.stringify({ name: "jrunmock" }));
    const pluginsJar = writeFile(repo, path.join("plugins", "custom.jar"));
    const sibling = writeFile(repo, path.join("mock-agent", "target", "jrunmock-plugin-extra.jar"));
    writeFile(repo, path.join("mock-agent", "target", "jrunmock-agent.jar"));
    writeFile(repo, path.join("jrunmock-plugin-vip", "target", "jrunmock-plugin-vip-sources.jar"));
    const fromDir = path.join(repo, "dist", "plugins");
    fs.mkdirSync(fromDir, { recursive: true });
    const found = __testing.resolvePluginJars(path.join(repo, "dist"), { fromDir });
    expect(found).toContain(pluginsJar);
    expect(found).toContain(sibling);
    expect(found.some((item) => item.endsWith("-sources.jar"))).toBe(false);
  });

  it("honors JRUNMOCK_PLUGIN_JAR", () => {
    const jar = writeFile(tmp, path.join("elsewhere", "custom-plugin.jar"));
    process.env.JRUNMOCK_PLUGIN_JAR = jar;
    const fromDir = path.join(tmp, "empty", "dist", "plugins");
    fs.mkdirSync(fromDir, { recursive: true });
    const found = __testing.resolvePluginJars(path.join(fromDir, ".."), { fromDir });
    expect(found).toContain(jar);
  });

  it("does not walk past the jrunmock root into an unrelated parent plugin", () => {
    const parentJar = writeFile(tmp, path.join("jrunmock-plugin-other", "target", "jrunmock-plugin-other.jar"));
    const repo = path.join(tmp, "repo");
    const jar = writeFile(repo, path.join("jrunmock-plugin-vip", "target", "jrunmock-plugin-vip.jar"));
    writeFile(repo, "package.json", JSON.stringify({ name: "jrunmock" }));
    const fromDir = path.join(repo, "dist", "plugins");
    fs.mkdirSync(fromDir, { recursive: true });
    const found = __testing.resolvePluginJars(path.join(repo, "dist"), { fromDir });
    expect(found).toContain(jar);
    expect(found).not.toContain(parentJar);
  });

  it("finds the mock-agent jar when the CLI is bundled under dist/plugins", () => {
    const repo = path.join(tmp, "repo");
    const jar = writeFile(repo, path.join("mock-agent", "target", "jrunmock-agent.jar"));
    writeFile(repo, "package.json", JSON.stringify({ name: "jrunmock" }));
    const fromDir = path.join(repo, "dist", "plugins");
    fs.mkdirSync(fromDir, { recursive: true });
    const found = __testing.resolveMockAgentJar({ fromDir });
    expect(found).toBe(jar);
  });

});
