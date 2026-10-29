import { describe, expect, it } from "vitest";

import * as cli from "../src/cli";
import * as cliBridge from "../src/cli-bridge-service";
import * as webServer from "../src/web-server";

describe("smoke-imports", () => {
  it("should import core jmock modules", () => {
    expect(typeof cli.executeCli).toBe("function");
    expect(typeof cliBridge.startCliBridge).toBe("function");
    expect(typeof webServer.startWebServer).toBe("function");
  });
});
