import fs from "node:fs";
import path from "node:path";

import { describe, expect, it } from "vitest";

const ROOT = path.resolve(__dirname, "..");
const SKILL_DIR = path.join(ROOT, "skills", "jrunmock");

function readSkill(relativePath: string): string {
  return fs.readFileSync(path.join(SKILL_DIR, relativePath), "utf8");
}

function skillFiles(): string[] {
  const files: string[] = [];
  const walk = (dir: string) => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const fullPath = path.join(dir, entry.name);
      if (entry.isDirectory()) {
        walk(fullPath);
      } else {
        files.push(fullPath);
      }
    }
  };
  walk(SKILL_DIR);
  return files;
}

describe("jrunmock skill", () => {
  it("keeps a single canonical skill directory", () => {
    expect(fs.existsSync(path.join(SKILL_DIR, "SKILL.md"))).toBe(true);
    expect(fs.existsSync(path.join(ROOT, ".claude"))).toBe(false);
  });

  it("routes install and failure to separate references", () => {
    const skill = readSkill("SKILL.md");
    expect(skill).toContain("references/install-jrunmock-cli.md");
    expect(skill).toContain("references/troubleshoot-jrunmock-cli.md");
    expect(skill).toContain("jrunmock --help");
    expect(skill).toContain("npx skills add https://github.com/shuai1763957837/jrunmock");
    expect(skill).toContain("does not");
    expect(skill).not.toContain("npm install");
    expect(skill).not.toContain("git clone");
  });

  it("documents the GitHub source install and one acceptance command", () => {
    const install = readSkill("references/install-jrunmock-cli.md");
    expect(install).toContain("https://github.com/shuai1763957837/jrunmock.git");
    expect(install).toContain("npm install");
    expect(install).toContain("npm run build");
    expect(install).toContain("npm link");
    expect(install).toContain("jrunmock --help");
    expect(install).toContain("mock-agent/target/jrunmock-agent.jar");
    expect(install).toContain("~/.jrunmock");
    expect(install).toContain("--script-dir");
    expect(install).toContain("--pid");
    expect(install).toContain("no `--project`");
    expect(install).toContain("npx skills add https://github.com/shuai1763957837/jrunmock");
    expect(install).toContain("404");
    expect(install).toContain("npm install -g jrunmock");
    expect(install).toMatch(/cannot install it/);
  });

  it("sends a broken install back to the install reference", () => {
    const troubleshoot = readSkill("references/troubleshoot-jrunmock-cli.md");
    expect(troubleshoot).toContain("install-jrunmock-cli.md");
    expect(troubleshoot).toContain("jrunmock --help");
    expect(troubleshoot).toContain("缺少依赖:");
    expect(troubleshoot).toContain("invalid_rules");
    expect(troubleshoot).toContain("Mock agent jar not found");
  });

  it("keeps the skill on the public CLI", () => {
    const banned = [
      /vipdata/i,
      /vipshop/i,
      /jrunmock-vip/i,
      /\bvip\b/i,
      /saturn/i,
      /\bosp\b/i,
      /gitlab/i,
      /intranet/i,
      /doctor --fix/i,
    ];
    for (const filePath of skillFiles()) {
      const text = fs.readFileSync(filePath, "utf8");
      for (const pattern of banned) {
        expect(text, `${filePath} matches ${pattern}`).not.toMatch(pattern);
      }
    }
  });
});
