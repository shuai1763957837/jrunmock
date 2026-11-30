import fs from "node:fs";
import path from "node:path";
import { createRequire } from "node:module";

import type { JrunmockCliPlugin } from "./plugin-api";

const require = createRequire(__filename);

function existingFiles(dirOrFile: string | undefined): string[] {
  if (!dirOrFile || !dirOrFile.trim()) {
    return [];
  }
  const resolved = path.resolve(dirOrFile);
  try {
    const stat = fs.statSync(resolved);
    if (stat.isFile()) {
      return [resolved];
    }
    if (stat.isDirectory()) {
      return fs.readdirSync(resolved)
        .filter((name) => name.endsWith(".js"))
        .map((name) => path.join(resolved, name));
    }
  } catch {
    return [];
  }
  return [];
}

function packageRoot(): string {
  return path.resolve(__dirname, "..");
}

export function discoverCliPluginPaths(): string[] {
  const root = packageRoot();
  const paths: string[] = [];
  paths.push(...existingFiles(process.env.JRUNMOCK_PLUGIN_DIR || process.env.JM_PLUGIN_DIR));
  paths.push(...existingFiles(path.join(root, "dist", "plugins")));
  const bundled = path.join(root, "dist", "plugins", "vip.js");
  if (fs.existsSync(bundled)) {
    paths.push(bundled);
  }
  return [...new Set(paths)];
}

function loadOne(file: string): JrunmockCliPlugin | null {
  try {
    const mod = require(file) as { plugin?: JrunmockCliPlugin } & JrunmockCliPlugin;
    const plugin = mod.plugin ?? (mod.name ? mod : null);
    if (!plugin || !plugin.name) {
      return null;
    }
    return plugin;
  } catch {
    return null;
  }
}

let cached: JrunmockCliPlugin[] | null = null;
const extras: JrunmockCliPlugin[] = [];

export function registerCliPluginForTest(plugin: JrunmockCliPlugin): void {
  if (!extras.some((item) => item.name === plugin.name)) {
    extras.push(plugin);
  }
  cached = null;
}

export function resetCliPluginsForTest(): void {
  extras.length = 0;
  cached = null;
}

export function loadCliPlugins(): JrunmockCliPlugin[] {
  if (cached) {
    return cached;
  }
  const found: JrunmockCliPlugin[] = [...extras];
  const seen = new Set<string>(found.map((plugin) => plugin.name));
  for (const file of discoverCliPluginPaths()) {
    const plugin = loadOne(file);
    if (!plugin || seen.has(plugin.name)) {
      continue;
    }
    seen.add(plugin.name);
    found.push(plugin);
  }
  cached = found;
  return found;
}
