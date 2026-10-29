const fs = require("node:fs");
const path = require("node:path");

const root = path.resolve(__dirname, "..");
const src = path.join(root, "src", "web");
const dest = path.join(root, "dist", "web");

fs.rmSync(dest, { recursive: true, force: true });
fs.mkdirSync(dest, { recursive: true });

for (const entry of fs.readdirSync(src, { withFileTypes: true })) {
  if (!entry.isFile()) {
    continue;
  }
  fs.copyFileSync(path.join(src, entry.name), path.join(dest, entry.name));
}
