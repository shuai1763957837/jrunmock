const { spawnSync } = require("node:child_process");
const fs = require("node:fs");
const path = require("node:path");

function run(command, args) {
  const result = spawnSync(command, args, { stdio: "inherit", shell: process.platform === "win32" });
  if (result.status !== 0) {
    process.exit(result.status ?? 1);
  }
}

function mvnCommand() {
  return process.env.MAVEN_CMD
    || (process.platform === "win32" ? "mvn.cmd" : "mvn");
}

function pluginModuleDirs() {
  return fs.readdirSync(".").filter((entry) => (
    entry.startsWith("jrunmock-plugin-") && fs.existsSync(path.join(entry, "pom.xml"))
  ));
}

function buildJava() {
  const modules = ["mock-agent", ...pluginModuleDirs()];
  const args = ["-q", "-f", "pom.xml", "-pl", modules.join(","), "-am", "package", "-DskipTests"];
  run(mvnCommand(), args);
}

function buildNode() {
  run("npx", ["tsup", "src/cli.ts", "--format", "cjs", "--target", "node20", "--out-dir", "dist", "--clean"]);
  const pluginEntries = fs.readdirSync(".").filter((entry) => (
    entry.startsWith("jrunmock-plugin-") && fs.existsSync(path.join(entry, "cli", "index.ts"))
  ));
  if (pluginEntries.length > 0) {
    fs.mkdirSync(path.join("dist", "plugins"), { recursive: true });
    for (const entry of pluginEntries) {
      const pluginEntry = path.join(entry, "cli", "index.ts");
      const outName = entry.replace(/^jrunmock-plugin-/, "") + ".js";
      // tsup 8.5.x no longer accepts --out-extension on the CLI (CACError).
      // Default cjs output for this package is index.js; copy it to the plugin name.
      run("npx", ["tsup", pluginEntry, "--format", "cjs", "--target", "node20", "--out-dir", "dist/plugins"]);
      const indexJs = path.join("dist", "plugins", "index.js");
      if (!fs.existsSync(indexJs)) {
        console.error("tsup did not write dist/plugins/index.js for " + pluginEntry);
        process.exit(1);
      }
      fs.copyFileSync(indexJs, path.join("dist", "plugins", outName));
    }
  }
  run(process.execPath, [path.join("scripts", "copy-web-assets.cjs")]);
}

const target = process.argv[2] || "all";
if (target === "java" || target === "all") {
  buildJava();
}
if (target === "node" || target === "all") {
  buildNode();
}
