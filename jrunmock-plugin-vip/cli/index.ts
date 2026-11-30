import path from "node:path";
import fs from "node:fs";

import type { JrunmockCliPlugin } from "../../src/plugin-api";
import { handleLocalcall, __testing } from "./localcall";

function pluginJarCandidates(): string[] {
  const root = path.resolve(__dirname, "..", "..");
  return [
    path.join(root, "jrunmock-plugin-vip", "target", "jrunmock-plugin-vip.jar"),
    path.join(root, "jrunmock-plugin-vip.jar"),
  ];
}

export const plugin: JrunmockCliPlugin = {
  name: "jrunmock-plugin-vip",
  handleLocalcall,
  testing: __testing,
  resolvePluginJars() {
    return pluginJarCandidates().filter((candidate) => fs.existsSync(candidate));
  },
};

export { handleLocalcall, __testing };
