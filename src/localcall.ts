import type { CommandResult } from "./cli";
import { EXIT_CODE_EXEC_ERROR } from "./constants";
import { renderResult } from "./output";
import { loadCliPlugins } from "./plugin-loader";

export type LocalcallIntercept = {
  className: string;
  method: string;
  parameterTypes?: string[];
};

export async function handleLocalcall(args: string[]): Promise<CommandResult> {
  const plugins = loadCliPlugins();
  for (const plugin of plugins) {
    if (plugin.handleLocalcall) {
      return plugin.handleLocalcall(args);
    }
  }
  return {
    exitCode: EXIT_CODE_EXEC_ERROR,
    output: renderResult({
      success: false,
      message:
        "localcall --domain / --channel requires the jrunmock-vip plugin. Install jrunmock-plugin-vip or place its CLI module in dist/plugins or JRUNMOCK_PLUGIN_DIR.",
    }),
  };
}

const vip = loadCliPlugins().find((plugin) => plugin.testing);
export const __testing = (vip?.testing ?? {}) as Record<string, unknown>;
