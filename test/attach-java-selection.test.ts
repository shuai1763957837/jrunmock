import fs from "node:fs";
import os from "node:os";
import path from "node:path";

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

type JavaKind = "jre8" | "jdk8" | "jdk21" | "jre17-jlink";

const kinds = new Map<string, JavaKind>();

vi.mock("node:child_process", async () => {
  const actual = await vi.importActual<typeof import("node:child_process")>("node:child_process");
  return {
    ...actual,
    spawnSync: vi.fn((command: string, args: string[]) => {
      const kind = kinds.get(path.resolve(command));
      if (!kind) {
        return { status: 1, stdout: "", stderr: "" };
      }
      if (args[0] === "--list-modules") {
        if (kind === "jdk21") {
          return { status: 0, stdout: "java.base@21.0.2\njdk.attach@21.0.2\n", stderr: "" };
        }
        if (kind === "jre17-jlink") {
          return { status: 0, stdout: "java.base@17.0.1\n", stderr: "" };
        }
        return { status: 1, stdout: "", stderr: "Unrecognized option: --list-modules" };
      }
      if (args[0] === "-version") {
        const text = kind === "jre8" || kind === "jdk8" ? 'java version "1.8.0_202"' : 'openjdk version "21.0.2"';
        return { status: 0, stdout: "", stderr: text };
      }
      return { status: 0, stdout: "", stderr: "" };
    }),
  };
});

import { javaSupportsAttach } from "../src/java-utils";

function makeJava(root: string, name: string, kind: JavaKind, toolsJar: boolean): string {
  const home = path.join(root, name);
  fs.mkdirSync(path.join(home, "bin"), { recursive: true });
  const java = path.join(home, "bin", process.platform === "win32" ? "java.exe" : "java");
  fs.writeFileSync(java, "");
  if (toolsJar) {
    fs.mkdirSync(path.join(home, "lib"), { recursive: true });
    fs.writeFileSync(path.join(home, "lib", "tools.jar"), "");
  }
  kinds.set(path.resolve(java), kind);
  return java;
}

describe("attach launcher java capability", () => {
  let root: string;

  beforeEach(() => {
    root = fs.mkdtempSync(path.join(os.tmpdir(), "jrunmock-attach-java-"));
    kinds.clear();
  });

  afterEach(() => {
    fs.rmSync(root, { recursive: true, force: true });
  });

  it("treats a full JDK 8 (with tools.jar) as attach-capable", () => {
    expect(javaSupportsAttach(makeJava(root, "jdk8", "jdk8", true))).toBe(true);
  });

  it("treats a pure JRE 8 (no tools.jar) as not attach-capable", () => {
    expect(javaSupportsAttach(makeJava(root, "jre8", "jre8", false))).toBe(false);
  });

  it("treats JDK 9+ with jdk.attach module as attach-capable", () => {
    expect(javaSupportsAttach(makeJava(root, "jdk21", "jdk21", false))).toBe(true);
  });

  it("treats a jlink runtime without jdk.attach as not attach-capable", () => {
    expect(javaSupportsAttach(makeJava(root, "jre17", "jre17-jlink", false))).toBe(false);
  });
});

describe("attach launcher java selection", () => {
  const capable = new Set(["/jdk21/bin/java", "/jdk8/bin/java", "/configured-jre/bin/java"]);
  const supports = (javaPath: string) => capable.has(javaPath);

  it("keeps explicit JRUNMOCK_JAVA_PATH first even if it is a JRE", async () => {
    const { selectAttachJava } = await import("../src/java-utils");
    expect(
      selectAttachJava(
        { configured: "/configured-jre/bin/java", processJava: "/jre8/bin/java", javaHome: "/jdk21/bin/java", pathJava: null },
        supports,
      ),
    ).toBe("/configured-jre/bin/java");
  });

  it("uses the target process java when it can attach (full JDK 8)", async () => {
    const { selectAttachJava } = await import("../src/java-utils");
    expect(
      selectAttachJava(
        { configured: null, processJava: "/jdk8/bin/java", javaHome: "/jdk21/bin/java", pathJava: null },
        supports,
      ),
    ).toBe("/jdk8/bin/java");
  });

  it("falls back to JAVA_HOME JDK when the target java is a pure JRE 8", async () => {
    const { selectAttachJava } = await import("../src/java-utils");
    expect(
      selectAttachJava(
        { configured: null, processJava: "/jre8/bin/java", javaHome: "/jdk21/bin/java", pathJava: null },
        supports,
      ),
    ).toBe("/jdk21/bin/java");
  });

  it("falls back to PATH java when JAVA_HOME is also a JRE", async () => {
    const { selectAttachJava } = await import("../src/java-utils");
    expect(
      selectAttachJava(
        { configured: null, processJava: "/jre8/bin/java", javaHome: "/jre8-home/bin/java", pathJava: "/jdk21/bin/java" },
        supports,
      ),
    ).toBe("/jdk21/bin/java");
  });

  it("keeps the previous candidate when no attach-capable JDK exists", async () => {
    const { selectAttachJava } = await import("../src/java-utils");
    expect(
      selectAttachJava(
        { configured: null, processJava: "/jre8/bin/java", javaHome: null, pathJava: "/jre8/bin/java" },
        supports,
      ),
    ).toBe("/jre8/bin/java");
  });
});
