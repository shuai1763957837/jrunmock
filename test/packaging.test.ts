import fs from "node:fs";
import path from "node:path";

import { describe, expect, it } from "vitest";

const ROOT = path.resolve(__dirname, "..");

function loadPackageJson(): Record<string, unknown> {
  return JSON.parse(fs.readFileSync(path.join(ROOT, "package.json"), "utf8"));
}

function loadReadme(): string {
  return fs.readFileSync(path.join(ROOT, "README.md"), "utf8");
}

function loadPackageLock(): string {
  return fs.readFileSync(path.join(ROOT, "package-lock.json"), "utf8");
}

describe("packaging", () => {
  it("should expose jrunmock bin and keep jrunmock as an alias", () => {
    const pkg = loadPackageJson();
    expect(pkg.name).toBe("jrunmock");
    expect(pkg.bin).toEqual({ jrunmock: "dist/cli.js", jrunmock: "dist/cli.js" });
  });

  it("should declare build and release-friendly scripts", () => {
    const scripts = loadPackageJson().scripts as Record<string, string>;
    expect(scripts["build:mock-agent"]).toContain("scripts/build-cli.cjs");
    expect(scripts.build).toContain("scripts/build-cli.cjs");
    expect(scripts.build).not.toContain("daemon-server");
    expect(scripts.prepare).toBe("npm run build");
    expect(scripts.prepack).toBe("npm run build");
    expect(scripts.test).toContain("vitest");
    expect(scripts.ci).toContain("npm run build");
  });

  it("should document npm build and pack flow", () => {
    const readme = loadReadme();
    expect(readme).toContain("npm install -g jrunmock");
    expect(readme).toContain("npm install");
    expect(readme).toContain("npm run build");
    expect(readme).toContain("npm test");
    expect(readme).toContain("npm pack");
    expect(readme).toContain("jrunmock list");
  });

  it("should package the mock agent jar", () => {
    const files = loadPackageJson().files as string[];
    expect(files).toContain("mock-agent/target/jrunmock-agent.jar");
    expect(files).not.toContain("vendor/jrunmock-agent/jrunmock-agent.jar");
  });

  it("should document mock agent usage", () => {
    const readme = loadReadme();
    expect(readme).toContain("Mock agent");
    expect(readme).toContain("mock-agent/target/jrunmock-agent.jar");
    expect(readme).toContain("vendor/jrunmock-agent/jrunmock-agent.jar");
    expect(readme).toContain("JM_MOCK_AGENT_JAR");
    expect(readme).toContain(".mock.json");
    expect(readme).toContain('"className": "com.example.PricingService"');
    expect(readme).toContain('"parameterTypes": ["java.lang.String"]');
    expect(readme).toContain('"returns": {');
    expect(readme).toContain('"throws": {');
    expect(readme).not.toContain("class: com.example.PricingService");
    expect(readme).not.toContain("action: throw");
    expect(readme).not.toContain("exception: java.lang.RuntimeException");
    expect(readme).toContain("-javaagent:mock-agent/target/jrunmock-agent.jar=scriptDir=");
    expect(readme).toContain("jrunmock mock attach --pid 12345 --script-dir");
    expect(readme).toContain("jrunmock mock reload --pid 12345");
    expect(readme).toContain("jrunmock mock list --pid 12345");
    expect(readme).toContain("jrunmock mock reset --pid 12345");
    expect(readme).toContain("jrunmock remote-mock --help");
    expect(readme).toContain("远程 JVM 已开放的 JDWP debug 端口");
    expect(readme).toContain("JDK 8-21");
  });
});
