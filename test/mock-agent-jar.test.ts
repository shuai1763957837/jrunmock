import fs from "node:fs";
import os from "node:os";
import path from "node:path";

import { afterEach, describe, expect, it } from "vitest";

import { PACKAGED_MOCK_AGENT_JAR, VENDOR_MOCK_AGENT_JAR, resolveMockAgentJarCandidates, selectMockAgentJar } from "../src/mock-agent-attach";
function loadPackageJson(): Record<string, unknown> {
  const root = path.resolve(__dirname, "..");
  return JSON.parse(fs.readFileSync(path.join(root, "package.json"), "utf8"));
}

describe("mock agent jar resolution", () => {
  let root: string;

  afterEach(() => {
    if (root) {
      fs.rmSync(root, { recursive: true, force: true });
    }
  });

  it("prefers the packaged target jar over vendor when both exist", () => {
    root = fs.mkdtempSync(path.join(os.tmpdir(), "jm-jar-"));
    const packaged = path.join(root, PACKAGED_MOCK_AGENT_JAR);
    const vendor = path.join(root, VENDOR_MOCK_AGENT_JAR);
    fs.mkdirSync(path.dirname(packaged), { recursive: true });
    fs.mkdirSync(path.dirname(vendor), { recursive: true });
    fs.writeFileSync(packaged, "packaged");
    fs.writeFileSync(vendor, "vendor");
    const candidates = resolveMockAgentJarCandidates(root);
    expect(candidates[0]).toBe(packaged);
    expect(candidates).toContain(vendor);
    expect(candidates).toHaveLength(4);
    expect(selectMockAgentJar(candidates, fs.existsSync)).toBe(packaged);
  });

  it("falls back to vendor when the packaged jar is absent", () => {
    root = fs.mkdtempSync(path.join(os.tmpdir(), "jm-jar-"));
    const vendor = path.join(root, VENDOR_MOCK_AGENT_JAR);
    fs.mkdirSync(path.dirname(vendor), { recursive: true });
    fs.writeFileSync(vendor, "vendor");
    expect(selectMockAgentJar(resolveMockAgentJarCandidates(root), fs.existsSync)).toBe(vendor);
  });

  it("uses JM_MOCK_AGENT_JAR when it exists and fails closed when it does not", () => {
    root = fs.mkdtempSync(path.join(os.tmpdir(), "jm-jar-"));
    const packaged = path.join(root, PACKAGED_MOCK_AGENT_JAR);
    fs.mkdirSync(path.dirname(packaged), { recursive: true });
    fs.writeFileSync(packaged, "packaged");
    const configured = path.join(root, "custom", "agent.jar");
    fs.mkdirSync(path.dirname(configured), { recursive: true });
    fs.writeFileSync(configured, "custom");
    expect(selectMockAgentJar(resolveMockAgentJarCandidates(root, configured), fs.existsSync, configured)).toBe(configured);
    expect(() => selectMockAgentJar(resolveMockAgentJarCandidates(root, "/missing/agent.jar"), fs.existsSync, "/missing/agent.jar")).toThrow(/JRUNMOCK_AGENT_JAR \/ JM_MOCK_AGENT_JAR is set but not found/);
  });

  it("package.json files lists only the packaged jar, not vendor", () => {
    const files = loadPackageJson().files as string[];
    expect(files).toContain(PACKAGED_MOCK_AGENT_JAR.replace(/\\/g, "/"));
    expect(files.join("\n")).not.toContain("vendor/jmock-agent");
  });
});
