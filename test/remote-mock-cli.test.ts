import { describe, expect, it, vi } from "vitest";

const runRemoteMockMock = vi.fn();
const loadRemoteMockRulesMock = vi.fn();

vi.mock("../src/remote-mock", () => ({
  runRemoteMock: runRemoteMockMock,
  loadRemoteMockRules: loadRemoteMockRulesMock,
  remoteMockErrorPayload: vi.fn((error: unknown) => ({
    success: false,
    message: String((error as Error).message),
    exit_code: 5,
    error_type: "RemoteMockError",
    error_code: "remote_mock_failed",
    category: "runtime",
    retryable: true,
    suggested_next_actions: [],
    details: {},
  })),
}));

async function importCli(): Promise<typeof import("../src/cli")> {
  vi.resetModules();
  return await import("../src/cli");
}

describe("remote-mock cli", () => {
  it("should load multiple rules from a rules file", async () => {
    loadRemoteMockRulesMock.mockReturnValueOnce([
      {
        id: "mock-query-name",
        className: "com.example.UserService",
        method: "queryName",
        parameterTypes: ["java.lang.Long"],
        maxHits: 1,
        timeoutMs: 3000,
        returns: "mock-user",
      },
    ]);
    runRemoteMockMock.mockResolvedValueOnce({
      success: true,
      message: "remote mock session finished",
      data: { host: "10.190.132.20", port: 10188, rule_count: 1 },
    });
    const { executeCli } = await importCli();

    const result = await executeCli([
      "remote-mock",
      "--host",
      "10.190.132.20",
      "--port",
      "10188",
      "--rules",
      "./remote.mock.json",
      "--max-hits",
      "2",
    ]);
    const payload = JSON.parse(result.output);

    expect(result.exitCode).toBe(0);
    expect(loadRemoteMockRulesMock).toHaveBeenCalledWith("./remote.mock.json", { timeoutMs: 3000, maxHits: 2 });
    expect(runRemoteMockMock).toHaveBeenCalledWith(
      expect.objectContaining({
        host: "10.190.132.20",
        port: 10188,
        ttlSeconds: 300,
        timeoutMs: 3000,
      }),
    );
    expect(payload.data.rule_count).toBe(1);
  });

  it("should reject old single-rule return flags", async () => {
    const { executeCli } = await importCli();
    const result = await executeCli([
      "remote-mock",
      "--host",
      "h",
      "--port",
      "1",
      "--return-type",
      "int",
    ]);
    const payload = JSON.parse(result.output);

    expect(result.exitCode).toBe(5);
    expect(payload.message).toContain("Unknown option");
  });

  it("should validate required remote-mock options", async () => {
    const { executeCli } = await importCli();
    const result = await executeCli(["remote-mock", "--port", "10188"]);
    const payload = JSON.parse(result.output);

    expect(result.exitCode).toBe(5);
    expect(payload.message).toContain("--host");
  });

  it("should require a unified .mock.json rules file", async () => {
    const { executeCli } = await importCli();
    const result = await executeCli(["remote-mock", "--host", "h", "--port", "1"]);
    const payload = JSON.parse(result.output);

    expect(result.exitCode).toBe(5);
    expect(payload.message).toContain("--rules");
    expect(runRemoteMockMock).not.toHaveBeenCalled();
  });

  it("should reject non-positive max-hits values", async () => {
    const { executeCli } = await importCli();
    const result = await executeCli(["remote-mock", "--host", "h", "--port", "1", "--rules", "./remote.mock.json", "--max-hits", "1.5"]);
    const payload = JSON.parse(result.output);

    expect(result.exitCode).toBe(5);
    expect(payload.message).toContain("--max-hits");
    expect(loadRemoteMockRulesMock).not.toHaveBeenCalled();
    expect(runRemoteMockMock).not.toHaveBeenCalled();
  });
});
