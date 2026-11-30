import { describe, expect, it } from "vitest";

import { handleLocalcall } from "../src/localcall";

describe("localcall", () => {
  it("should fail clearly when no CLI plugin is installed", async () => {
    const result = await handleLocalcall(["enable", "--domain", "example.service"]);
    expect(result.exitCode).not.toBe(0);
    expect(result.output).toContain("requires a jrunmock CLI plugin");
    expect(result.output).toContain("JRUNMOCK_PLUGIN_DIR");
  });
});
