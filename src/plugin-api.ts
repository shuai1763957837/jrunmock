import type { CommandResult } from "./cli";

/**
 * CLI plugin contract. Java-side plugins use ServiceLoader; the CLI loads JS modules
 * from well-known directories (see plugin-loader.ts and docs/plugins.md).
 */
export type JrunmockCliPlugin = {
  name: string;
  handleLocalcall?: (args: string[]) => Promise<CommandResult>;
  /** Optional extra help text keyed by topic, e.g. { localcall: "..." }. */
  helpTopics?: Record<string, string>;
  /** Plugin jars the CLI should pass to the agent on attach. */
  resolvePluginJars?: () => string[];
  /** Test hooks re-exported by the core dispatcher when the plugin is present. */
  testing?: Record<string, unknown>;
};
