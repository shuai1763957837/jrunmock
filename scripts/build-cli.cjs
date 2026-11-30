const { spawnSync } = require("node:child_process");
const fs = require("node:fs");
const path = require("node:path");

function run(command, args) {
  const result = spawnSync(command, args, { stdio: "inherit", shell: process.platform === "win32" });
  if (result.status !== 0) {
    process.exit(result.status ?? 1);
  }
}

function hasMavenWrapper() {
  return false;
}

function mvnCommand() {
  return process.env.MAVEN_CMD
    || (process.platform === "win32" ? "mvn.cmd" : "mvn");
}

function buildJava() {
  const modules = ["mock-agent"];
  if (fs.existsSync(path.join("jrunmock-plugin-vip", "pom.xml"))) {
    modules.push("jrunmock-plugin-vip");
  }
  const args = ["-q", "-f", "pom.xml", "-pl", modules.join(","), "-am", "package", "-DskipTests"];
  run(mvnCommand(), args);
}

function buildNode() {
  run("npx", ["tsup", "src/cli.ts", "--format", "cjs", "--target", "node20", "--out-dir", "dist", "--clean"]);
  const pluginEntry = path.join("jrunmock-plugin-vip", "cli", "index.ts");
  if (fs.existsSync(pluginEntry)) {
    fs.mkdirSync(path.join("dist", "plugins"), { recursive: true });
    run("npx", ["tsup", pluginEntry, "--format", "cjs", "--target", "node20", "--out-dir", "dist/plugins", "--out-extension", ".js=js"]);
    const built = fs.readdirSync(path.join("dist", "plugins")).filter((name) => name.endsWith(".js"));
    const indexJs = path.join("dist", "plugins", "index.js");
    if (fs.existsSync(indexJs)) {
      fs.copyFileSync(indexJs, path.join("dist", "plugins", "vip.js"));
    } else if (built.length === 1) {
      fs.copyFileSync(path.join("dist", "plugins", built[0]), path.join("dist", "plugins", "vip.js"));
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
