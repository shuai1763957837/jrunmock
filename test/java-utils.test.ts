import fs from "node:fs";
import os from "node:os";
import path from "node:path";

import { describe, expect, it } from "vitest";

import { __testing as javaUtilsTesting } from "../src/java-utils";

describe("java-utils", () => {
  it("should parse manifest attributes with continuation lines", () => {
    const attributes = javaUtilsTesting.parseManifestAttributes(
      [
        "Manifest-Version: 1.0",
        "Main-Class: org.springframework.boot.loader.launch.JarLauncher",
        "Start-Class: com.example.app.",
        " Application",
        "",
      ].join("\n"),
    );

    expect(attributes["Main-Class"]).toBe("org.springframework.boot.loader.launch.JarLauncher");
    expect(attributes["Start-Class"]).toBe("com.example.app.Application");
  });

  it("should normalize jar main class to resolved launch class", () => {
    const tempDir = fs.mkdtempSync(path.join(os.tmpdir(), "jrunmock-java-utils-"));
    const jarPath = path.join(tempDir, "example-app.jar");
    fs.writeFileSync(jarPath, "placeholder", "utf8");

    try {
      expect(
        javaUtilsTesting.normalizeListedMainClass(jarPath, () => "com.example.app.Application"),
      ).toBe("com.example.app.Application");
      expect(
        javaUtilsTesting.normalizeListedMainClass(jarPath, () => null),
      ).toBe(jarPath);
    } finally {
      fs.rmSync(tempDir, { recursive: true, force: true });
    }
  });

  it("should compare semver versions", () => {
    expect(javaUtilsTesting.compareSemVer("1.8", "1.8")).toBe(0);
    expect(javaUtilsTesting.compareSemVer("1.8", "21")).toBeLessThan(0);
    expect(javaUtilsTesting.compareSemVer("21.0.1", "21")).toBeGreaterThan(0);
  });
});
