import fs from "node:fs";
import os from "node:os";
import path from "node:path";

import { afterEach, describe, expect, it, vi } from "vitest";

import { settings } from "../src/config";
import {
  __testing,
  listRemoteMockSessions,
  loadRemoteMockRules,
  prepareHelper,
  remoteMockErrorPayload,
  showRemoteMockSession,
  writeHelperConfig,
} from "../src/remote-mock";
import { REMOTE_MOCK_HELPER_SOURCE } from "../src/remote-mock-helper-source";

function makeTempDir(): string {
  return fs.mkdtempSync(path.join(os.tmpdir(), "jmock-remote-mock-"));
}

afterEach(() => {
  vi.restoreAllMocks();
});

describe("remote-mock rules", () => {
  it("should parse unified .mock.json multi-rule documents", () => {
    const tempDir = makeTempDir();
    const rulesPath = path.join(tempDir, "remote.mock.json");
    fs.writeFileSync(
      rulesPath,
      `[
        {
          "id": "mock-query-name",
          "className": "com.example.UserService",
          "method": "queryName",
          "parameterTypes": ["java.lang.Long"],
          "returns": "mock-user"
        },
        {
          "id": "mock-order-detail",
          "className": "com.example.OrderService",
          "method": "detail",
          "parameterTypes": ["java.lang.String"],
          "script": { "mvel": "['action':'return', 'value':['id': args[0]]]" }
        },
        {
          "id": "mock-null",
          "className": "com.example.NullableService",
          "method": "find",
          "parameterTypes": ["java.lang.String"],
          "returns": null
        }
      ]`,
      "utf8",
    );

    const rules = loadRemoteMockRules(rulesPath, { timeoutMs: 2000, maxHits: 3 });

    expect(rules).toHaveLength(3);
    expect(rules[0]).toMatchObject({
      id: "mock-query-name",
      className: "com.example.UserService",
      method: "queryName",
      parameterTypes: ["java.lang.Long"],
      maxHits: 3,
      timeoutMs: 2000,
      returns: "mock-user",
    });
    expect(rules[1]).toMatchObject({
      id: "mock-order-detail",
      script: { mvel: "['action':'return', 'value':['id': args[0]]]" },
      maxHits: 3,
    });
    expect(rules[2]).toMatchObject({
      id: "mock-null",
      maxHits: 3,
      returns: null,
    });
  });

  it("should write unified helper config lines for all rules", () => {
    const tempDir = makeTempDir();
    const configPath = path.join(tempDir, "remote-mock.conf");
    writeHelperConfig(
      {
        host: "10.190.132.20",
        port: 10188,
        ttlSeconds: 300,
        timeoutMs: 3000,
        rules: [
          {
            id: "mock-query-name",
            className: "com.example.UserService",
            method: "queryName",
            parameterTypes: ["java.lang.Long"],
            when: "args[0] == 7",
            enabled: true,
            priority: 5,
            maxHits: 2,
            timeoutMs: 3000,
            returns: "mock-user",
          },
        ],
      },
      configPath,
    );

    const text = fs.readFileSync(configPath, "utf8");

    expect(text).toContain("host=10.190.132.20");
    expect(text).toContain("port=10188");
    expect(text).toContain("ttlMs=300000");
    const ruleLine = text.split("\n").find((line) => line.startsWith("rule\t"));
    expect(ruleLine).toBeTruthy();
    const wire = JSON.parse(ruleLine!.slice("rule\t".length));
    expect(wire).toMatchObject({
      id: "mock-query-name",
      when: "args[0] == 7",
      enabled: true,
      priority: 5,
      returns: JSON.stringify("mock-user"),
      parameterTypes: ["java.lang.Long"],
    });
    expect(wire).not.toHaveProperty("returnType");
    expect(wire).not.toHaveProperty("returnValue");
  });

  it("should serialize explicit null returns as a behavior", () => {
    const tempDir = makeTempDir();
    const configPath = path.join(tempDir, "remote-mock.conf");
    writeHelperConfig(
      {
        host: "h",
        port: 1,
        ttlSeconds: 1,
        timeoutMs: 1000,
        rules: [
          {
            id: "null-rule",
            className: "com.example.A",
            method: "nullable",
            parameterTypes: [],
            when: "",
            enabled: true,
            priority: 0,
            maxHits: 1,
            timeoutMs: 1000,
            returns: null,
          },
        ],
      },
      configPath,
    );

    const wire = JSON.parse(fs.readFileSync(configPath, "utf8").split("\n").find((line) => line.startsWith("rule\t"))!.slice("rule\t".length));

    expect(wire).toHaveProperty("returns", "null");
  });

  it("should serialize throws and MVEL script rules to unified wire fields", () => {
    const tempDir = makeTempDir();
    const configPath = path.join(tempDir, "remote-mock.conf");
    writeHelperConfig(
      {
        host: "h",
        port: 1,
        ttlSeconds: 1,
        timeoutMs: 1000,
        rules: [
          {
            id: "throw-rule",
            className: "com.example.A",
            method: "fail",
            parameterTypes: [],
            when: "",
            enabled: true,
            priority: 0,
            maxHits: 1,
            timeoutMs: 1000,
            throws: { className: "java.lang.IllegalStateException", message: "boom" },
          },
          {
            id: "script-rule",
            className: "com.example.B",
            method: "detail",
            parameterTypes: [],
            when: "",
            enabled: true,
            priority: 0,
            maxHits: 1,
            timeoutMs: 1000,
            script: { mvel: "['action':'continue']" },
          },
        ],
      },
      configPath,
    );

    const wires = fs
      .readFileSync(configPath, "utf8")
      .split("\n")
      .filter((line) => line.startsWith("rule\t"))
      .map((line) => JSON.parse(line.slice("rule\t".length)));

    expect(wires[0]).toMatchObject({ throws: { className: "java.lang.IllegalStateException", message: "boom" } });
    expect(wires[1]).toMatchObject({ script: { mvel: "['action':'continue']" } });
  });

  it("should parse throws and object return rules and enforce single behavior", () => {
    const tempDir = makeTempDir();
    const rulesPath = path.join(tempDir, "remote.mock.json");
    fs.writeFileSync(
      rulesPath,
      JSON.stringify([
        {
          id: "throw-rule",
          className: "com.example.A",
          method: "fail",
          parameterTypes: [],
          throws: { className: "java.lang.IllegalStateException", message: "boom" },
        },
        {
          id: "object-rule",
          className: "com.example.B",
          method: "detail",
          parameterTypes: ["java.lang.String"],
          returns: { id: 1 },
        },
      ]),
      "utf8",
    );

    const rules = loadRemoteMockRules(rulesPath);

    expect(rules[0].throws).toEqual({ className: "java.lang.IllegalStateException", message: "boom" });
    expect(rules[1].returns).toEqual({ id: 1 });
  });

  it("should reject rules defining more than one behavior", () => {
    const tempDir = makeTempDir();
    const rulesPath = path.join(tempDir, "bad.json");
    fs.writeFileSync(
      rulesPath,
      JSON.stringify([
        {
          id: "bad",
          className: "com.example.A",
          method: "fail",
          parameterTypes: [],
          returns: 1,
          throws: { className: "java.lang.IllegalStateException" },
        },
      ]),
      "utf8",
    );

    expect(() => loadRemoteMockRules(rulesPath)).toThrow(/exactly one of returns, throws, script, or observe/);
  });

  it("should reject non-positive maxHits", () => {
    const tempDir = makeTempDir();
    const rulesPath = path.join(tempDir, "bad-max-hits.mock.json");
    fs.writeFileSync(
      rulesPath,
      JSON.stringify({
        id: "bad",
        className: "com.example.A",
        method: "detail",
        parameterTypes: [],
        maxHits: 0,
        returns: "x",
      }),
      "utf8",
    );

    expect(() => loadRemoteMockRules(rulesPath)).toThrow(/maxHits must be a positive integer/);
  });

  it("should reject the old remote-mock return protocol", () => {
    const tempDir = makeTempDir();
    const rulesPath = path.join(tempDir, "bad-returns.mock.json");
    fs.writeFileSync(
      rulesPath,
      JSON.stringify([
        {
          id: "bad",
          className: "com.example.A",
          method: "detail",
          parameterTypes: [],
          returns: { type: "com.example.OrderVO", value: "x" },
        },
      ]),
      "utf8",
    );

    expect(() => loadRemoteMockRules(rulesPath)).toThrow(/old remote-mock returns protocol/);
  });

  it("should decode helper applied and failed events", () => {
    const applied = __testing.decodeHelperLine(
      ["applied", Buffer.from("r1").toString("base64"), "return", "1"].join("\t"),
    );
    const failed = __testing.decodeHelperLine(
      ["failed", Buffer.from("r1").toString("base64"), Buffer.from("bad type").toString("base64")].join("\t"),
    );

    const thrown = __testing.decodeHelperLine(
      ["applied", Buffer.from("r1").toString("base64"), "throw", "2"].join("\t"),
    );

    expect(applied).toEqual({ type: "applied", ruleId: "r1", action: "return", hit: 1 });
    expect(thrown).toEqual({ type: "applied", ruleId: "r1", action: "throw", hit: 2 });
    expect(failed).toEqual({ type: "failed", ruleId: "r1", message: "bad type" });
  });

  it("should produce error payloads with remote-mock context", () => {
    const payload = remoteMockErrorPayload(new Error("bad jdwp port"));

    expect(payload).toMatchObject({
      success: false,
      message: "bad jdwp port",
    });
  });

  it("should resolve session snapshot paths under state directory", () => {
    const tempDir = makeTempDir();
    const stateFile = path.join(tempDir, "daemon", "state.json");
    vi.spyOn(settings, "resolveStateDir").mockReturnValue(path.dirname(stateFile));

    expect(__testing.resolveRemoteMockSnapshotDir()).toBe(path.join(tempDir, "daemon", "remote-mock"));
    expect(__testing.remoteMockSnapshotPath("abc_123-Z")).toBe(
      path.join(tempDir, "daemon", "remote-mock", "abc_123-Z.json"),
    );
    expect(() => __testing.remoteMockSnapshotPath("../bad")).toThrow(/unsafe characters/);
  });

  it("should build deterministic filename-safe session ids from finished time and stats", () => {
    const rule = {
      id: "mock-query-name",
      className: "com.example.UserService",
      method: "queryName",
      parameterTypes: ["java.lang.Long"],
      when: "",
      enabled: true,
      priority: 0,
      maxHits: 1,
      timeoutMs: 3000,
      returns: "mock-user",
    };
    const stats = {
      ready: true,
      applied: [{ rule_id: rule.id, action: "return", hit: 1 }],
      failures: [],
      timeouts: [],
      observations: [],
    };

    const first = __testing.buildRemoteMockSessionId("2026-06-08T10:00:00.000Z", [rule], stats);
    const second = __testing.buildRemoteMockSessionId("2026-06-08T10:00:00.000Z", [rule], stats);

    expect(first).toBe(second);
    expect(first).toMatch(/^[a-z0-9_-]+$/i);
  });

  it("should write, list, and show remote-mock snapshots newest first", () => {
    const tempDir = makeTempDir();
    vi.spyOn(settings, "resolveStateDir").mockReturnValue(path.join(tempDir, "session"));
    const olderRule = {
      id: "mock-one",
      className: "com.example.A",
      method: "one",
      parameterTypes: [],
      when: "",
      enabled: true,
      priority: 0,
      maxHits: 1,
      timeoutMs: 100,
      returns: 1,
    };
    const newerRule = {
      id: "mock-two",
      className: "com.example.B",
      method: "two",
      parameterTypes: ["java.lang.String"],
      when: "",
      enabled: true,
      priority: 0,
      maxHits: 1,
      timeoutMs: 100,
      throws: { className: "java.lang.IllegalStateException", message: "boom" },
    };
    const older = __testing.buildRemoteMockSnapshot(
      { host: "127.0.0.1", port: 5005, ttlSeconds: 1, timeoutMs: 100, rules: [olderRule] },
      { ready: true, applied: [{ rule_id: olderRule.id, action: "return", hit: 1 }], failures: [], timeouts: [], observations: [] },
      "2026-06-08T09:00:00.000Z",
      "2026-06-08T09:01:00.000Z",
    );
    const newer = __testing.buildRemoteMockSnapshot(
      { host: "10.0.0.2", port: 6006, ttlSeconds: 1, timeoutMs: 100, rules: [newerRule] },
      {
        ready: true,
        applied: [],
        failures: [{ rule_id: newerRule.id, message: "bad type" }],
        timeouts: [{ rule_id: newerRule.id }],
        observations: [],
      },
      "2026-06-08T10:00:00.000Z",
      "2026-06-08T10:01:00.000Z",
    );

    __testing.writeRemoteMockSnapshot(older);
    __testing.writeRemoteMockSnapshot(newer);

    expect(listRemoteMockSessions()).toEqual([
      {
        session_id: newer.session_id,
        host: "10.0.0.2",
        port: 6006,
        rule_count: 1,
        started_at: "2026-06-08T10:00:00.000Z",
        finished_at: "2026-06-08T10:01:00.000Z",
        applied_count: 0,
        timeout_count: 1,
        failure_count: 1,
      },
      {
        session_id: older.session_id,
        host: "127.0.0.1",
        port: 5005,
        rule_count: 1,
        started_at: "2026-06-08T09:00:00.000Z",
        finished_at: "2026-06-08T09:01:00.000Z",
        applied_count: 1,
        timeout_count: 0,
        failure_count: 0,
      },
    ]);
    expect(showRemoteMockSession(newer.session_id)).toMatchObject({
      session_id: newer.session_id,
      host: "10.0.0.2",
      rules: [{ id: newerRule.id, className: "com.example.B", method: "two", parameterTypes: ["java.lang.String"] }],
    });
  });

  it("should return empty list for missing snapshot directory", () => {
    const tempDir = makeTempDir();
    vi.spyOn(settings, "resolveStateDir").mockReturnValue(path.join(tempDir, "missing"));

    expect(listRemoteMockSessions()).toEqual([]);
  });

  it("should throw when showing missing or invalid snapshots", () => {
    const tempDir = makeTempDir();
    vi.spyOn(settings, "resolveStateDir").mockReturnValue(path.join(tempDir, "session"));
    fs.mkdirSync(__testing.resolveRemoteMockSnapshotDir(), { recursive: true });
    fs.writeFileSync(__testing.remoteMockSnapshotPath("bad"), "{}", "utf8");

    expect(() => showRemoteMockSession("missing")).toThrow(/not found/);
    expect(() => showRemoteMockSession("bad")).toThrow(/Invalid remote-mock session snapshot/);
  });

  it("should compile the Java helper source when javac and the mock-agent jar are available", () => {
    const agentJar = path.resolve(__dirname, "..", "mock-agent", "target", "jmock-agent.jar");
    if (!fs.existsSync(agentJar)) {
      return;
    }
    const tempDir = makeTempDir();
    try {
      const helper = prepareHelper(tempDir);

      expect(fs.existsSync(path.join(helper.classDir, "JmRemoteMockHelper.class"))).toBe(true);
      expect(path.basename(helper.agentJar)).toBe("jrunmock-agent.jar");
    } catch (error) {
      const message = String((error as Error).message ?? error);
      if (/Unable to resolve (java|javac) executable/.test(message)) {
        return;
      }
      throw error;
    } finally {
      fs.rmSync(tempDir, { recursive: true, force: true });
    }
  });

  it("should mirror void return type via mirrorOfVoid in the helper source", () => {
    expect(REMOTE_MOCK_HELPER_SOURCE).toContain('"void".equals(decision.type)');
    expect(REMOTE_MOCK_HELPER_SOURCE).toContain("vm.mirrorOfVoid()");
  });

  it("should serialize a void rule (explicit null returns) without a type field", () => {
    const tempDir = makeTempDir();
    writeHelperConfig(
      {
        host: "127.0.0.1",
        port: 5005,
        ttlSeconds: 60,
        timeoutMs: 3000,
        rules: [
          {
            id: "void-rule",
            className: "com.example.AuditService",
            method: "record",
            parameterTypes: ["java.lang.String"],
            when: "",
            enabled: true,
            priority: 0,
            maxHits: 1,
            timeoutMs: 3000,
            returns: null,
          },
        ],
      },
      path.join(tempDir, "remote-mock.conf"),
    );

    const config = fs.readFileSync(path.join(tempDir, "remote-mock.conf"), "utf8");
    const ruleLine = config.split("\n").find((line) => line.startsWith("rule\t"));
    const wire = JSON.parse(ruleLine!.slice("rule\t".length));
    expect(wire).toHaveProperty("returns", "null");
    expect(wire).not.toHaveProperty("type");
    fs.rmSync(tempDir, { recursive: true, force: true });
  });

  it("should parse observe rules from .mock.json", () => {
    const tempDir = makeTempDir();
    const rulesPath = path.join(tempDir, "observe.mock.json");
    fs.writeFileSync(
      rulesPath,
      JSON.stringify([
        {
          id: "watch-query",
          className: "com.example.UserService",
          method: "queryName",
          parameterTypes: ["java.lang.Long"],
          observe: true,
        },
      ]),
      "utf8",
    );

    const rules = loadRemoteMockRules(rulesPath, { timeoutMs: 2000, maxHits: 1 });
    expect(rules).toHaveLength(1);
    expect(rules[0]).toMatchObject({
      id: "watch-query",
      className: "com.example.UserService",
      method: "queryName",
      parameterTypes: ["java.lang.Long"],
      observe: true,
      maxHits: 1,
    });
  });

  it("should serialize observe rules with observe=true in wire", () => {
    const tempDir = makeTempDir();
    const configPath = path.join(tempDir, "remote-mock.conf");
    writeHelperConfig(
      {
        host: "10.0.0.1",
        port: 5005,
        ttlSeconds: 60,
        timeoutMs: 3000,
        rules: [
          {
            id: "watch-query",
            className: "com.example.UserService",
            method: "queryName",
            parameterTypes: ["java.lang.Long"],
            when: "",
            enabled: true,
            priority: 0,
            maxHits: 1,
            timeoutMs: 3000,
            observe: true,
          },
        ],
      },
      configPath,
    );

    const text = fs.readFileSync(configPath, "utf8");
    const ruleLine = text.split("\n").find((line) => line.startsWith("rule\t"));
    expect(ruleLine).toBeTruthy();
    const wire = JSON.parse(ruleLine!.slice("rule\t".length));
    expect(wire).toHaveProperty("observe", true);
    expect(wire).not.toHaveProperty("returns");
    expect(wire).not.toHaveProperty("throws");
    expect(wire).not.toHaveProperty("script");
    fs.rmSync(tempDir, { recursive: true, force: true });
  });

  it("should reject observe rules that also define returns/throws/script", () => {
    const tempDir = makeTempDir();
    const rulesPath = path.join(tempDir, "bad-observe.mock.json");
    fs.writeFileSync(
      rulesPath,
      JSON.stringify([
        {
          id: "bad",
          className: "com.example.A",
          method: "detail",
          parameterTypes: [],
          observe: true,
          returns: 1,
        },
      ]),
      "utf8",
    );

    expect(() => loadRemoteMockRules(rulesPath)).toThrow(/exactly one of returns, throws, script, or observe/);
  });

  it("should decode observing and observed helper events", () => {
    const observing = __testing.decodeHelperLine(
      ["observing", Buffer.from("r1").toString("base64"), "1"].join("\t"),
    );
    expect(observing).toEqual({ type: "observing", ruleId: "r1", hit: 1 });

    const snapshot = { rule_id: "r1", class_name: "com.example.A", method: "detail", return_value: 42, cost_ms: 5, hit: 1 };
    const observed = __testing.decodeHelperLine(
      ["observed", Buffer.from("r1").toString("base64"), Buffer.from(JSON.stringify(snapshot)).toString("base64")].join("\t"),
    );
    expect(observed).toEqual({ type: "observed", ruleId: "r1", snapshot });
  });

  it("should include observe support in the Java helper source", () => {
    expect(REMOTE_MOCK_HELPER_SOURCE).toContain("MethodExitEvent");
    expect(REMOTE_MOCK_HELPER_SOURCE).toContain("MethodExitRequest");
    expect(REMOTE_MOCK_HELPER_SOURCE).toContain("ExceptionEvent");
    expect(REMOTE_MOCK_HELPER_SOURCE).toContain("ExceptionRequest");
    expect(REMOTE_MOCK_HELPER_SOURCE).toContain("pendingObservations");
    expect(REMOTE_MOCK_HELPER_SOURCE).toContain("PendingObservation");
    expect(REMOTE_MOCK_HELPER_SOURCE).toContain("handleMethodExit");
    expect(REMOTE_MOCK_HELPER_SOURCE).toContain("handleException");
  });
});
