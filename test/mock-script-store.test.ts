import fs from "node:fs";
import os from "node:os";
import path from "node:path";

import { describe, expect, it } from "vitest";

import {
  deleteMockScript,
  listMockScripts,
  readMockScript,
  validateMockScriptContent,
  writeMockScript,
} from "../src/mock-script-store";

function makeTempDir(): string {
  return fs.mkdtempSync(path.join(os.tmpdir(), "jmock-script-store-"));
}

describe("mock-script-store", () => {
  it("validates rule documents like the Java RuleLoader core contract", () => {
    expect(validateMockScriptContent(JSON.stringify({
      id: "r1",
      className: "A",
      method: "m",
      parameterTypes: ["java.lang.String"],
      when: "args[0] == 'vip'",
      returns: "ok",
    }))).toMatchObject({ ok: true, ruleCount: 1 });
    expect(validateMockScriptContent(JSON.stringify({
      id: "script",
      className: "A",
      method: "m",
      script: { mvel: "['action':'return', 'value':'ok']" },
    }))).toMatchObject({ ok: true, ruleCount: 1 });
    expect(validateMockScriptContent(JSON.stringify({
      id: "null-return",
      className: "A",
      method: "m",
      maxHits: 1,
      returns: null,
    }))).toMatchObject({ ok: true, ruleCount: 1 });

    const invalid = validateMockScriptContent(JSON.stringify([
      { id: "same", className: "A", method: "m", returns: 1 },
      { id: "same", className: "A", method: "m", returns: 1, script: { mvel: "['action':'continue']" } },
      { id: "badWhen", className: "A", method: "m", when: "args[0] != 1", returns: 1 },
    ]));

    expect(invalid.ok).toBe(false);
    expect(invalid.errors.map((entry) => entry.message).join("\n")).toContain("duplicate id");
    expect(invalid.errors.map((entry) => entry.message).join("\n")).toContain("mutually exclusive");
    expect(invalid.errors.map((entry) => entry.message).join("\n")).toContain("unsupported when expression");
  });

  it("lists, reads, writes, and deletes valid mock scripts", () => {
    const root = makeTempDir();
    const content = JSON.stringify({ id: "r1", className: "A", method: "m", returns: 1 }, null, 2);

    const written = writeMockScript("nested/ok.mock.json", content, root);

    expect(written.validation.ok).toBe(true);
    expect(listMockScripts(root)).toEqual([
      expect.objectContaining({ file: "nested/ok.mock.json", ruleCount: 1 }),
    ]);
    expect(readMockScript("nested/ok.mock.json", root)).toMatchObject({
      file: "nested/ok.mock.json",
      content,
      validation: { ok: true, ruleCount: 1 },
    });
    expect(deleteMockScript("nested/ok.mock.json", root)).toEqual({ file: "nested/ok.mock.json", deleted: true });
    expect(listMockScripts(root)).toEqual([]);
  });

  it("does not write invalid rule documents", () => {
    const root = makeTempDir();
    const invalid = "{ \"id\": \"broken\", \"className\": \"A\", \"method\": \"m\" }";

    const result = writeMockScript("bad.mock.json", invalid, root);

    expect(result.validation.ok).toBe(false);
    expect(fs.existsSync(path.join(root, "bad.mock.json"))).toBe(false);
  });

  it("rejects path traversal and symlink escape", () => {
    const root = makeTempDir();
    const outside = makeTempDir();
    fs.symlinkSync(outside, path.join(root, "escape"), "dir");

    expect(() => writeMockScript("../bad.mock.json", "{}", root)).toThrow(/escapes/);
    expect(() => writeMockScript("bad.json", "{}", root)).toThrow(/\.mock\.json/);
    expect(() => writeMockScript("escape/leak.mock.json", "{}", root)).toThrow(/escapes/);
  });
});

describe("composite when expressions", () => {
  it("accepts &&, ||, parentheses, whenAll, and whenAny", () => {
    const rule = {
      id: "combo",
      className: "A",
      method: "m",
      when: "args[0] == 1 && args[1] == 'x'",
      whenAll: ["args[2] == 2"],
      whenAny: ["args[3] == 3", "args[3] == 4"],
      returns: 1,
    };
    const result = validateMockScriptContent(JSON.stringify(rule));
    expect(result.ok).toBe(true);
  });

  it("rejects unsupported atoms inside whenAll", () => {
    const rule = {
      id: "bad",
      className: "A",
      method: "m",
      whenAll: ["args[0] != 1"],
      returns: 1,
    };
    const result = validateMockScriptContent(JSON.stringify(rule));
    expect(result.ok).toBe(false);
    expect(result.errors[0].message).toContain("whenAll");
  });
});
