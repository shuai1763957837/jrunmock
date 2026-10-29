import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";

const style = readFileSync(resolve(__dirname, "../src/web/style.css"), "utf8");
const index = readFileSync(resolve(__dirname, "../src/web/index.html"), "utf8");
const app = readFileSync(resolve(__dirname, "../src/web/app.js"), "utf8");

describe("web UI visual system", () => {
  it("uses the single light pristine theme", () => {
    expect(style).toMatch(/color-scheme:\s*light/);
    expect(style).toMatch(/--bg:\s*#F8F9FA/i);
    expect(style).toMatch(/--panel(?:-solid)?:\s*#ffffff/i);
    expect(style).toMatch(/--shadow-sm:\s*0 8px 30px rgb\(0 0 0 \/ 0\.02\)/);
  });

  it("renders primary controls as rounded pills", () => {
    expect(style).toMatch(/\.btn[\s\S]*?border-radius:\s*999px/);
    expect(style).toMatch(/\.tab[\s\S]*?border-radius:\s*999px/);
    expect(style).toMatch(/\.pill,\s*\.badge[\s\S]*?border-radius:\s*999px/);
  });

  it("does not add theme switching behavior", () => {
    expect(style + index + app).not.toMatch(/isDarkMode|themeToggle|darkMode/i);
  });
});
