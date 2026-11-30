import fs from "node:fs";
import path from "node:path";

import { settings } from "./config";

export type MockScriptValidationError = {
  file: string;
  id?: string | null;
  message: string;
};

export type MockScriptValidation = {
  ok: boolean;
  ruleCount: number;
  errors: MockScriptValidationError[];
};

export type MockScriptSummary = {
  file: string;
  ruleCount: number;
  size: number;
  mtime: string;
};

export type MockScriptDocument = {
  file: string;
  content: string;
  validation: MockScriptValidation;
};

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value != null && !Array.isArray(value);
}

function hasOwn(value: Record<string, unknown>, field: string): boolean {
  return Object.prototype.hasOwnProperty.call(value, field);
}

function scriptRoot(scriptDir?: string | null): string {
  return path.resolve(scriptDir?.trim() || settings.resolveMockScriptDir());
}

function ensureDirRealPath(dir: string): string {
  fs.mkdirSync(dir, { recursive: true });
  return fs.realpathSync(dir);
}

function normalizeRelativePath(input: string): string {
  const normalized = input.replace(/\\/g, "/").replace(/^\/+/, "");
  if (!normalized || normalized.endsWith("/")) {
    throw new Error("script path is required");
  }
  if (!normalized.endsWith(".mock.json")) {
    throw new Error("script path must end with .mock.json");
  }
  return normalized;
}

function assertInside(rootReal: string, targetReal: string): void {
  const relative = path.relative(rootReal, targetReal);
  if (relative === "") {
    return;
  }
  if (relative.startsWith("..") || path.isAbsolute(relative)) {
    throw new Error("script path escapes mock script directory");
  }
}

function resolveScriptPath(file: string, options?: { scriptDir?: string | null; mustExist?: boolean }): { root: string; rootReal: string; file: string; fullPath: string } {
  const root = scriptRoot(options?.scriptDir);
  const rootReal = ensureDirRealPath(root);
  const relative = normalizeRelativePath(file);
  const fullPath = path.resolve(root, relative);
  const lexicalRelative = path.relative(root, fullPath);
  if (lexicalRelative.startsWith("..") || path.isAbsolute(lexicalRelative)) {
    throw new Error("script path escapes mock script directory");
  }
  const parent = path.dirname(fullPath);
  const nearestExistingParent = fs.existsSync(parent) ? parent : nearestExistingDirectory(parent, root);
  assertInside(rootReal, fs.realpathSync(nearestExistingParent));
  if (options?.mustExist === false) {
    fs.mkdirSync(parent, { recursive: true });
    assertInside(rootReal, fs.realpathSync(parent));
  }
  if (options?.mustExist !== false) {
    if (!fs.existsSync(fullPath)) {
      throw new Error(`mock script not found: ${relative}`);
    }
    const fileReal = fs.realpathSync(fullPath);
    assertInside(rootReal, fileReal);
  } else if (fs.existsSync(fullPath)) {
    const fileReal = fs.realpathSync(fullPath);
    assertInside(rootReal, fileReal);
  }
  return { root, rootReal, file: relative, fullPath };
}

function nearestExistingDirectory(target: string, root: string): string {
  let current = target;
  const resolvedRoot = path.resolve(root);
  while (!fs.existsSync(current)) {
    const parent = path.dirname(current);
    if (current === parent) {
      return resolvedRoot;
    }
    current = parent;
  }
  return current;
}

function relativeFromRoot(rootReal: string, filePath: string): string {
  const fileReal = fs.realpathSync(filePath);
  assertInside(rootReal, fileReal);
  return path.relative(rootReal, fileReal).replace(/\\/g, "/");
}

function supportedWhen(expression: unknown): boolean {
  if (expression == null) {
    return true;
  }
  const text = String(expression).trim();
  if (!text || text.toLowerCase() === "true") {
    return true;
  }
  return parseWhen(text) != null;
}

function parseWhen(text: string): unknown {
  const parser = new WhenParser(text);
  const node = parser.parseOr();
  parser.skipWs();
  if (node == null || !parser.done()) {
    return null;
  }
  return node;
}

class WhenParser {
  text: string;
  index = 0;

  constructor(text: string) {
    this.text = text;
  }

  parseOr(): unknown {
    let left = this.parseAnd();
    if (left == null) {
      return null;
    }
    while (this.match("||")) {
      const right = this.parseAnd();
      if (right == null) {
        return null;
      }
      left = { op: "or", left, right };
    }
    return left;
  }

  parseAnd(): unknown {
    let left = this.parsePrimary();
    if (left == null) {
      return null;
    }
    while (this.match("&&")) {
      const right = this.parsePrimary();
      if (right == null) {
        return null;
      }
      left = { op: "and", left, right };
    }
    return left;
  }

  parsePrimary(): unknown {
    this.skipWs();
    if (this.done()) {
      return null;
    }
    if (this.text[this.index] === "(") {
      this.index += 1;
      const inner = this.parseOr();
      this.skipWs();
      if (this.done() || this.text[this.index] !== ")") {
        return null;
      }
      this.index += 1;
      return inner;
    }
    const atom = this.takeAtom();
    return atom != null && supportedAtom(atom) ? { op: "atom", atom } : null;
  }

  takeAtom(): string | null {
    this.skipWs();
    const start = this.index;
    let inSingle = false;
    let inDouble = false;
    while (this.index < this.text.length) {
      const c = this.text[this.index];
      if (inSingle) {
        if (c === "'") inSingle = false;
        this.index += 1;
        continue;
      }
      if (inDouble) {
        if (c === '"') inDouble = false;
        this.index += 1;
        continue;
      }
      if (c === "'") {
        inSingle = true;
        this.index += 1;
        continue;
      }
      if (c === '"') {
        inDouble = true;
        this.index += 1;
        continue;
      }
      if (c === "(" || c === ")") {
        break;
      }
      if (this.startsWith("&&") || this.startsWith("||")) {
        break;
      }
      this.index += 1;
    }
    if (this.index === start) {
      return null;
    }
    return this.text.slice(start, this.index).trim();
  }

  match(operator: string): boolean {
    this.skipWs();
    if (this.startsWith(operator)) {
      this.index += operator.length;
      return true;
    }
    return false;
  }

  startsWith(operator: string): boolean {
    return this.text.startsWith(operator, this.index);
  }

  skipWs(): void {
    while (this.index < this.text.length && /\s/.test(this.text[this.index])) {
      this.index += 1;
    }
  }

  done(): boolean {
    return this.index >= this.text.length;
  }
}

function supportedAtom(expression: string): boolean {
  const text = expression.trim();
  if (!text || text.toLowerCase() === "true") {
    return true;
  }
  const argsMatch = /^args\[(\d+)]\s*==\s*(.+)$/.exec(text);
  if (argsMatch) {
    return literalSupported(argsMatch[2]);
  }
  const instanceMatch = /^instance\.(\w+)\s*==\s*(.+)$/.exec(text);
  if (instanceMatch) {
    return literalSupported(instanceMatch[2]);
  }
  return false;
}

function literalSupported(raw: string): boolean {
  const value = raw.trim();
  if (value === "null" || value.toLowerCase() === "true" || value.toLowerCase() === "false") {
    return true;
  }
  if ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'"))) {
    return true;
  }
  return /^-?\d+(\.\d+)?$/.test(value);
}

function textField(rule: Record<string, unknown>, field: string): string {
  const value = rule[field];
  return value == null ? "" : String(value).trim();
}

function validateParameterTypes(rule: Record<string, unknown>, messages: string[]): void {
  const value = rule.parameterTypes;
  if (value == null) {
    return;
  }
  if (!Array.isArray(value)) {
    messages.push("parameterTypes must be an array");
    return;
  }
  for (const entry of value) {
    if (typeof entry !== "string" || !entry.trim()) {
      messages.push("parameterTypes entries must be non-empty strings");
      return;
    }
  }
}

function validateForwardRule(rule: Record<string, unknown>, file: string, suffix: string | null, ids: Set<string>, errors: MockScriptValidationError[]): number {
  const messages: string[] = [];
  const id = textField(rule, "id");
  if (!id) messages.push("id is required");
  if (id && ids.has(id)) messages.push(`duplicate id: ${id}`);
  if (id) ids.add(id);

  const domain = textField(rule, "domain");
  const className = textField(rule, "className");
  if (!domain && !className) messages.push("forward rule requires domain or className");
  if (className && !textField(rule, "method")) messages.push("method is required");

  const forward = rule.forward;
  if (!isPlainObject(forward)) {
    messages.push("forward is required and must be an object");
  } else {
    const forwardObj = forward as Record<string, unknown>;
    if (!forwardObj.port || typeof forwardObj.port !== "number" || forwardObj.port <= 0) {
      messages.push("forward.port is required and must be positive");
    }
    const channel = forwardObj.channel;
    if (channel != null && typeof channel === "string") {
      if (!["bean", "local"].includes(channel)) {
        messages.push("forward.channel must be 'bean' or 'local'");
      }
    }
    const onError = forwardObj.onError;
    if (onError != null && typeof onError === "string") {
      if (!["fallback", "throw"].includes(onError)) {
        messages.push("forward.onError must be 'fallback' or 'throw'");
      }
    }
  }

  if (messages.length > 0) {
    errors.push({ file, id: id || suffix, message: messages.join("; ") });
    return 0;
  }
  return 1;
}

function validateRule(rule: unknown, file: string, suffix: string | null, ids: Set<string>, errors: MockScriptValidationError[]): number {
  if (!isPlainObject(rule)) {
    errors.push({ file, id: suffix, message: "rule must be an object" });
    return 0;
  }
  const kind = textField(rule, "kind") || "mock";
  if (kind === "forward") {
    return validateForwardRule(rule, file, suffix, ids, errors);
  }
  const messages: string[] = [];
  const id = textField(rule, "id");
  const className = textField(rule, "className");
  const method = textField(rule, "method");
  if (!id) messages.push("id is required");
  if (!className) messages.push("className is required");
  if (!method) messages.push("method is required");
  if (id && ids.has(id)) messages.push(`duplicate id: ${id}`);
  if (id) ids.add(id);
  validateParameterTypes(rule, messages);
  if (
    rule.priority != null &&
    (typeof rule.priority !== "number" ||
      !Number.isInteger(rule.priority) ||
      rule.priority < -2147483648 ||
      rule.priority > 2147483647)
  ) {
    messages.push("priority must be an integer");
  }
  if (
    rule.maxHits != null &&
    (typeof rule.maxHits !== "number" || !Number.isInteger(rule.maxHits) || rule.maxHits <= 0)
  ) {
    messages.push("maxHits must be a positive integer");
  }
  if (rule.throws != null && !isPlainObject(rule.throws)) {
    messages.push("throws must be an object");
  }
  if (isPlainObject(rule.throws) && !textField(rule.throws, "className")) {
    messages.push("throws.className is required");
  }
  if (rule.script != null && !isPlainObject(rule.script)) {
    messages.push("script must be an object");
  }
  if (isPlainObject(rule.script) && !textField(rule.script, "mvel")) {
    messages.push("script.mvel is required");
  }
  if (rule.cli != null && !isPlainObject(rule.cli)) {
    messages.push("cli must be an object");
  }
  if (isPlainObject(rule.cli)) {
    const cliObj = rule.cli as Record<string, unknown>;
    if (!textField(cliObj, "command")) {
      messages.push("cli.command is required");
    }
    const cliOnError = cliObj.onError;
    if (cliOnError != null && typeof cliOnError === "string") {
      if (!["fallback", "throw"].includes(cliOnError)) {
        messages.push("cli.onError must be 'fallback' or 'throw'");
      }
    }
  }
  const behaviorCount = (hasOwn(rule, "returns") ? 1 : 0) + (rule.throws == null ? 0 : 1) + (rule.script == null ? 0 : 1) + (rule.cli == null ? 0 : 1) + (rule.forward == null ? 0 : 1);
  if (behaviorCount > 1) {
    messages.push("returns, throws, script, cli, and forward are mutually exclusive");
  }
  if (behaviorCount === 0) {
    messages.push("one of returns, throws, script, cli, or forward is required");
  }
  if (!supportedWhen(rule.when)) {
    messages.push(`unsupported when expression: ${String(rule.when ?? "")}`);
  }
  for (const field of ["whenAll", "whenAny"] as const) {
    const value = rule[field];
    if (value == null) {
      continue;
    }
    if (!Array.isArray(value) || value.some((item) => typeof item !== "string")) {
      messages.push(`${field} must be an array of strings`);
      continue;
    }
    for (const expr of value as string[]) {
      if (!supportedWhen(expr)) {
        messages.push(`unsupported ${field} expression: ${expr}`);
      }
    }
  }
  if (messages.length > 0) {
    errors.push({ file, id: id || suffix, message: messages.join("; ") });
    return 0;
  }
  return 1;
}

export function validateMockScriptContent(content: string, file = "<memory>"): MockScriptValidation {
  const errors: MockScriptValidationError[] = [];
  let document: unknown;
  try {
    document = JSON.parse(content);
  } catch (error) {
    return {
      ok: false,
      ruleCount: 0,
      errors: [{ file, id: null, message: `failed to parse json: ${String((error as Error).message)}` }],
    };
  }
  const ids = new Set<string>();
  let ruleCount = 0;
  if (Array.isArray(document)) {
    document.forEach((rule, index) => {
      ruleCount += validateRule(rule, file, `[${index}]`, ids, errors);
    });
  } else if (isPlainObject(document)) {
    ruleCount += validateRule(document, file, null, ids, errors);
  } else {
    errors.push({ file, id: null, message: "rule document must be an object or array" });
  }
  return { ok: errors.length === 0, ruleCount, errors };
}

export function listMockScripts(scriptDir?: string | null): MockScriptSummary[] {
  const root = scriptRoot(scriptDir);
  const rootReal = ensureDirRealPath(root);
  const results: MockScriptSummary[] = [];
  const visit = (dir: string): void => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const fullPath = path.join(dir, entry.name);
      if (entry.isDirectory()) {
        visit(fullPath);
        continue;
      }
      if (!entry.isFile() || !entry.name.endsWith(".mock.json")) {
        continue;
      }
      const file = relativeFromRoot(rootReal, fullPath);
      const content = fs.readFileSync(fullPath, "utf8");
      const stat = fs.statSync(fullPath);
      results.push({
        file,
        ruleCount: validateMockScriptContent(content, file).ruleCount,
        size: stat.size,
        mtime: stat.mtime.toISOString(),
      });
    }
  };
  visit(rootReal);
  return results.sort((left, right) => left.file.localeCompare(right.file));
}

export function readMockScript(file: string, scriptDir?: string | null): MockScriptDocument {
  const resolved = resolveScriptPath(file, { scriptDir, mustExist: true });
  const content = fs.readFileSync(resolved.fullPath, "utf8");
  return {
    file: resolved.file,
    content,
    validation: validateMockScriptContent(content, resolved.file),
  };
}

export function writeMockScript(file: string, content: string, scriptDir?: string | null): MockScriptDocument {
  const resolved = resolveScriptPath(file, { scriptDir, mustExist: false });
  const validation = validateMockScriptContent(content, resolved.file);
  if (!validation.ok) {
    return { file: resolved.file, content, validation };
  }
  fs.writeFileSync(resolved.fullPath, content, "utf8");
  return { file: resolved.file, content, validation };
}

export function deleteMockScript(file: string, scriptDir?: string | null): { file: string; deleted: true } {
  const resolved = resolveScriptPath(file, { scriptDir, mustExist: true });
  fs.unlinkSync(resolved.fullPath);
  return { file: resolved.file, deleted: true };
}

export const __testing = {
  resolveScriptPath,
  validateMockScriptContent,
};
