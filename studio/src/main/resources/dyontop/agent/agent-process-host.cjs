// Bundled Orca MIT sources at a7598f09b34db8dd3cad55acf69f08fe23e69cb0. See third-party/ORCA-LICENSE.txt.

// stdio-bridge.ts
var import_node_fs5 = require("node:fs");

// orca-source/src/packages/process-host/src/windows-command-line.ts
function quoteWindows(value, escapePercent) {
  if (!(escapePercent ? /[\\"%]/ : /[\\"]/).test(value)) {
    return `"${value}"`;
  }
  let quoted = '"';
  let backslashes = 0;
  for (const char of value) {
    if (char === "\\") {
      backslashes += 1;
      continue;
    }
    if (char === '"') {
      quoted += `${"\\".repeat(backslashes * 2)}""`;
      backslashes = 0;
      continue;
    }
    if (escapePercent && char === "%") {
      quoted += `${"\\".repeat(backslashes * 2)}"^%"`;
      backslashes = 0;
      continue;
    }
    quoted += `${"\\".repeat(backslashes)}${char}`;
    backslashes = 0;
  }
  return `${quoted}${"\\".repeat(backslashes * 2)}"`;
}
function quoteWindowsArgumentLikeLibuv(value) {
  if (value === "") {
    return '""';
  }
  if (!/[ \t"]/.test(value)) {
    return value;
  }
  if (!/["\\]/.test(value)) {
    return `"${value}"`;
  }
  let quoted = '"';
  let backslashes = 0;
  for (const char of value) {
    if (char === "\\") {
      backslashes += 1;
      continue;
    }
    quoted += char === '"' ? `${"\\".repeat(backslashes * 2 + 1)}"` : `${"\\".repeat(backslashes)}${char}`;
    backslashes = 0;
  }
  return `${quoted}${"\\".repeat(backslashes * 2)}"`;
}
var CMD_ACTIVE_OR_NON_ASCII = /[^!-~]|[&|<>^%!(),;=]/;
function quoteWindowsCmdArgument(value) {
  const quotes = value.split('"').length - 1;
  if (quotes > 0 && quotes % 2 === 0 && !CMD_ACTIVE_OR_NON_ASCII.test(value)) {
    return quoteWindowsArgumentLikeLibuv(value);
  }
  return quoteWindows(value, true);
}
var WindowsCmdLineBreakError = class extends Error {
  constructor() {
    super("cmd.exe cannot receive an argument containing a line break");
    this.name = "WindowsCmdLineBreakError";
  }
};
function validateWindowsCmdArguments(values) {
  for (const value of values) {
    if (/[\r\n]/.test(value)) {
      throw new WindowsCmdLineBreakError();
    }
  }
}
function buildWindowsCmdShimCommandLine(program, args) {
  validateWindowsCmdArguments([program, ...args]);
  const inner = [program, ...args].map(quoteWindowsCmdArgument).join(" ");
  return `/d /v:off /s /c "${inner}"`;
}
var CMD_INTERPRETED_EXTENSIONS = [".cmd", ".bat"];
function isCmdInterpretedProgram(program) {
  const lower = program.toLowerCase();
  return CMD_INTERPRETED_EXTENSIONS.some((extension) => lower.endsWith(extension));
}

// orca-source/src/packages/process-host/src/windows-cmd-shim-resolution.ts
var import_node_fs = require("node:fs");
var import_node_path = require("node:path");
var DISABLE_FLAG = "ORCA_DISABLE_CMD_SHIM_RESOLUTION";
var MAX_SHIM_BYTES = 64 * 1024;
var DP0 = String.raw`(?:%~dp0|%dp0%)\\?`;
var DP0_NODE_EXE = `"${DP0}node\\.exe"`;
var dp0Path = (group) => `"${DP0}(?<${group}>[^"\\r\\n]+)"`;
var ECHO_OFF = String.raw`@echo off\n`;
var FIND_DP0 = String.raw`GOTO start\n:find_dp0\nSET dp0=%~dp0\nEXIT /b\n:start\nSETLOCAL\nCALL :find_dp0\n`;
var NODE_PATH_BLOCK = String.raw`(?:@IF NOT DEFINED NODE_PATH \(\n@SET "NODE_PATH=(?<nodePath>[^"\r\n]*)"\n\) ELSE \(\n@SET "NODE_PATH=(?<nodePathElse>[^"\r\n]*)"\n\)\n)?`;
var PATHEXT_STRIP = String.raw`SET PATHEXT=%PATHEXT:;\.JS;=;%`;
var NPM_PROG_NODE_SHIM = new RegExp(
  String.raw`^${ECHO_OFF}${FIND_DP0}IF EXIST ${DP0_NODE_EXE} \(\nSET "_prog=${DP0}node\.exe"\n\) ELSE \(\nSET "_prog=node"\n${PATHEXT_STRIP}\n\)\nendLocal & goto #_undefined_# 2>NUL \|\| title %COMSPEC% & "%_prog%" +${dp0Path("script")} +%\*$`,
  "i"
);
var BRANCHED_NODE_SHIM = new RegExp(
  String.raw`^(?:@SETLOCAL\n)?${NODE_PATH_BLOCK}@?IF EXIST ${DP0_NODE_EXE} \(\n${DP0_NODE_EXE} +${dp0Path("script")} +%\*\n\) ELSE \(\n(?:@?SETLOCAL\n)?@?${PATHEXT_STRIP}\nnode +${dp0Path("scriptElse")} +%\*\n\)$`,
  "i"
);
var NPM_DIRECT_SHIM = new RegExp(
  String.raw`^${ECHO_OFF}(?:${FIND_DP0})?${dp0Path("target")} +%\*$`,
  "i"
);
var PNPM_DIRECT_SHIM = new RegExp(String.raw`^(?:@SETLOCAL\n)?@?${dp0Path("target")} +%\*$`, "i");
var UNSAFE_SHIM_PATH = /[%^&|<>":\r\n]/;
var DIRECT_TARGET_EXTENSIONS = [".exe", ".com"];
function isPlainRelativePath(spelled) {
  return !UNSAFE_SHIM_PATH.test(spelled) && !import_node_path.win32.isAbsolute(spelled);
}
function canonicalize(contents) {
  return contents.replace(/^\uFEFF/, "").split(/\r?\n/).map((line) => line.trim()).filter((line) => line.length > 0).join("\n");
}
function parseWindowsCmdShim(contents) {
  const canonical = canonicalize(contents);
  const prog = NPM_PROG_NODE_SHIM.exec(canonical)?.groups;
  if (prog?.script) {
    return isPlainRelativePath(prog.script) ? { kind: "node", script: prog.script } : null;
  }
  const branched = BRANCHED_NODE_SHIM.exec(canonical)?.groups;
  if (branched?.script) {
    if (branched.script !== branched.scriptElse || !isPlainRelativePath(branched.script)) {
      return null;
    }
    const nodePath = branched.nodePath;
    if (nodePath === void 0) {
      return { kind: "node", script: branched.script };
    }
    if (nodePath.includes("%") || branched.nodePathElse !== `${nodePath};%NODE_PATH%`) {
      return null;
    }
    return { kind: "node", script: branched.script, nodePathPrefix: nodePath };
  }
  for (const pattern of [NPM_DIRECT_SHIM, PNPM_DIRECT_SHIM]) {
    const target = pattern.exec(canonical)?.groups?.target;
    if (target) {
      return isPlainRelativePath(target) ? { kind: "direct", target } : null;
    }
  }
  return null;
}
var parseCache = /* @__PURE__ */ new Map();
var PARSE_CACHE_LIMIT = 256;
var nodeCache = /* @__PURE__ */ new Map();
var NODE_CACHE_LIMIT = 256;
function statFile(path) {
  try {
    const stats = (0, import_node_fs.statSync)(path);
    return stats.isFile() ? stats : null;
  } catch {
    return null;
  }
}
function readParsedShim(program) {
  const stats = statFile(program);
  if (!stats || stats.size > MAX_SHIM_BYTES) {
    return null;
  }
  const cached = parseCache.get(program);
  if (cached && cached.mtimeMs === stats.mtimeMs && cached.size === stats.size) {
    return cached.parsed;
  }
  let contents;
  try {
    contents = (0, import_node_fs.readFileSync)(program, "utf8");
  } catch {
    return null;
  }
  const parsed = parseWindowsCmdShim(contents);
  if (parseCache.size >= PARSE_CACHE_LIMIT) {
    parseCache.clear();
  }
  parseCache.set(program, { mtimeMs: stats.mtimeMs, size: stats.size, parsed });
  return parsed;
}
function firstEnvKey(env, name) {
  const lower = name.toLowerCase();
  return Object.keys(env).find((key) => key.toLowerCase() === lower && env[key] !== void 0);
}
var DEFAULT_PATHEXT = ".COM;.EXE;.BAT;.CMD;.VBS;.VBE;.JS;.JSE;.WSF;.WSH;.MSC";
function resolveShimNode(directory, env) {
  const pathKey = firstEnvKey(env, "PATH");
  const pathValue = (pathKey ? env[pathKey] : void 0) ?? "";
  const pathExtKey = firstEnvKey(env, "PATHEXT");
  const pathExtValue = (pathExtKey ? env[pathExtKey] : void 0) || DEFAULT_PATHEXT;
  const key = `${directory}
${pathValue}
${pathExtValue}`;
  const cached = nodeCache.get(key);
  if (cached !== void 0 && (cached === null || statFile(cached))) {
    return cached;
  }
  const resolved = probeShimNode(directory, pathValue, pathExtValue);
  if (nodeCache.size >= NODE_CACHE_LIMIT) {
    nodeCache.clear();
  }
  nodeCache.set(key, resolved);
  return resolved;
}
function probeShimNode(directory, pathValue, pathExtValue) {
  const sibling = import_node_path.win32.join(directory, "node.exe");
  if (statFile(sibling)) {
    return sibling;
  }
  const extensions = pathExtValue.split(";").map((extension) => extension.trim().toLowerCase()).filter((extension) => extension.startsWith("."));
  for (const entry of pathValue.split(";")) {
    const trimmed = entry.trim().replace(/^"(.*)"$/, "$1");
    if (!trimmed || !import_node_path.win32.isAbsolute(trimmed)) {
      continue;
    }
    for (const extension of extensions) {
      const candidate = import_node_path.win32.join(trimmed, `node${extension}`);
      if (!statFile(candidate)) {
        continue;
      }
      return extension === ".exe" ? candidate : null;
    }
  }
  return null;
}
function withNodePath(env, prefix) {
  const key = firstEnvKey(env, "NODE_PATH") ?? "NODE_PATH";
  const existing = env[key];
  return { ...env, [key]: existing ? `${prefix};${existing}` : prefix };
}
function resolveWindowsCmdShim(program, env) {
  const disableKey = firstEnvKey(env, DISABLE_FLAG);
  if (disableKey && env[disableKey]) {
    return null;
  }
  if (!import_node_path.win32.isAbsolute(program)) {
    return null;
  }
  const parsed = readParsedShim(program);
  if (!parsed) {
    return null;
  }
  const directory = import_node_path.win32.dirname(program);
  if (parsed.kind === "direct") {
    const target = import_node_path.win32.resolve(directory, parsed.target);
    const lower = target.toLowerCase();
    if (!DIRECT_TARGET_EXTENSIONS.some((extension) => lower.endsWith(extension))) {
      return null;
    }
    return statFile(target) ? { program: target, prefixArgs: [] } : null;
  }
  const script = import_node_path.win32.resolve(directory, parsed.script);
  if (!statFile(script)) {
    return null;
  }
  const node = resolveShimNode(directory, env);
  if (!node) {
    return null;
  }
  return {
    program: node,
    prefixArgs: [script],
    ...parsed.nodePathPrefix ? { env: withNodePath(env, parsed.nodePathPrefix) } : {}
  };
}

// orca-source/src/packages/process-host/src/windows-path-executable.ts
var import_node_fs2 = require("node:fs");
var import_node_path3 = require("node:path");

// orca-source/src/packages/process-host/src/windows-system-binary.ts
var import_node_path2 = require("node:path");
var WINDOWS_DRIVE_PREFIX = /^[a-z]:[\\/]/i;
function readCaseInsensitiveEnv(env, lowerKey) {
  if (!env) {
    return void 0;
  }
  for (const [key, value] of Object.entries(env)) {
    if (key.toLowerCase() === lowerKey && typeof value === "string") {
      const trimmed = value.trim();
      if (trimmed) {
        return trimmed;
      }
    }
  }
  return void 0;
}
function driveRootedOrUndefined(value) {
  const trimmed = value?.trim();
  return trimmed && WINDOWS_DRIVE_PREFIX.test(trimmed) ? trimmed : void 0;
}
function windowsSystemRoot(env = process.env, fallbackEnv) {
  return driveRootedOrUndefined(readCaseInsensitiveEnv(env, "systemroot")) ?? driveRootedOrUndefined(readCaseInsensitiveEnv(env, "windir")) ?? driveRootedOrUndefined(readCaseInsensitiveEnv(fallbackEnv, "systemroot")) ?? driveRootedOrUndefined(readCaseInsensitiveEnv(fallbackEnv, "windir")) ?? "C:\\Windows";
}
function windowsComSpec(env = process.env, fallbackEnv) {
  const candidate = readCaseInsensitiveEnv(env, "comspec") ?? readCaseInsensitiveEnv(fallbackEnv, "comspec");
  if (candidate && WINDOWS_DRIVE_PREFIX.test(candidate)) {
    return candidate;
  }
  return import_node_path2.win32.join(windowsSystemRoot(env, fallbackEnv), "System32", "cmd.exe");
}
function windowsSystem32Binary(fileName, env = process.env) {
  return import_node_path2.win32.join(windowsSystemRoot(env), "System32", fileName);
}

// orca-source/src/packages/process-host/src/windows-path-executable.ts
var LIBUV_WINDOWS_EXTENSIONS = [".com", ".exe"];
var CMD_SHIM_EXTENSIONS = [".cmd", ".bat"];
var CACHE_LIMIT = 256;
var POSITIVE_CACHE_TTL_MS = 5e3;
var NEGATIVE_CACHE_TTL_MS = 5e3;
var executableCache = /* @__PURE__ */ new Map();
function pruneExecutableCache(now) {
  for (const [key, entry] of executableCache) {
    if (now >= entry.expiresAt) {
      executableCache.delete(key);
    }
  }
  if (executableCache.size >= CACHE_LIMIT) {
    executableCache.clear();
  }
}
function firstEnvKey2(env, name) {
  const lower = name.toLowerCase();
  return Object.keys(env).find((key) => key.toLowerCase() === lower && env[key] !== void 0);
}
function defaultIsFile(filePath) {
  try {
    return (0, import_node_fs2.statSync)(filePath).isFile();
  } catch (error) {
    const code = error instanceof Error && "code" in error ? error.code : void 0;
    if (code === "ENOENT" || code === "ENOTDIR") {
      return false;
    }
    try {
      return !(0, import_node_fs2.lstatSync)(filePath).isDirectory();
    } catch {
      return false;
    }
  }
}
function isBareWindowsExecutable(program) {
  return program.length > 0 && !program.includes("/") && !program.includes("\\") && !program.includes(":") && !program.includes("\0");
}
function candidateNames(program) {
  const lower = program.toLowerCase();
  if ([...LIBUV_WINDOWS_EXTENSIONS, ...CMD_SHIM_EXTENSIONS].some((ext) => lower.endsWith(ext))) {
    return [program];
  }
  return LIBUV_WINDOWS_EXTENSIONS.map((ext) => `${program}${ext}`);
}
function probeWindowsPath(program, pathValue, env, isFile) {
  const names = candidateNames(program);
  for (const rawEntry of pathValue.split(";")) {
    const trimmed = rawEntry.trim().replace(/^"(.*)"$/, "$1");
    if (!trimmed || !import_node_path3.win32.isAbsolute(trimmed)) {
      continue;
    }
    for (const name of names) {
      const candidate = import_node_path3.win32.join(trimmed, name);
      if (isFile(candidate)) {
        return candidate;
      }
    }
  }
  for (const name of names) {
    const candidate = windowsSystem32Binary(name, env);
    if (isFile(candidate)) {
      return candidate;
    }
  }
  return null;
}
function resolveWindowsPathExecutableIfPresent(program, env = process.env, platform = process.platform, isFile = defaultIsFile, options) {
  if (platform !== "win32" || !isBareWindowsExecutable(program)) {
    return program;
  }
  const pathKey = firstEnvKey2(env, "PATH");
  const fallbackPathKey = pathKey ? void 0 : firstEnvKey2(process.env, "PATH");
  const pathValue = (pathKey ? env[pathKey] : fallbackPathKey ? process.env[fallbackPathKey] : void 0) ?? "";
  const systemRootValue = windowsSystemRoot(env);
  const useCache = options?.cache ?? isFile === defaultIsFile;
  const now = useCache ? options?.now ? options.now() : Date.now() : 0;
  const cacheKey = useCache ? `${program}\0${pathValue}\0${systemRootValue}` : "";
  if (useCache) {
    const cached = executableCache.get(cacheKey);
    if (cached !== void 0) {
      if (now < cached.expiresAt) {
        if (cached.resolved === null) {
          return null;
        }
        if (isFile(cached.resolved)) {
          return cached.resolved;
        }
      }
      executableCache.delete(cacheKey);
    }
  }
  const resolved = probeWindowsPath(program, pathValue, env, isFile);
  if (useCache) {
    if (executableCache.size >= CACHE_LIMIT) {
      pruneExecutableCache(now);
    }
    executableCache.set(cacheKey, {
      resolved,
      expiresAt: now + (resolved !== null ? POSITIVE_CACHE_TTL_MS : NEGATIVE_CACHE_TTL_MS)
    });
  }
  return resolved;
}
function resolveWindowsPathExecutable(program, env = process.env, platform = process.platform, isFile = defaultIsFile, options) {
  const resolved = resolveWindowsPathExecutableIfPresent(program, env, platform, isFile, options);
  return resolved ?? windowsSystem32Binary(program, env);
}

// orca-source/src/packages/process-host/src/wsl-distro-allowlist.ts
var WSL_DISTRO_ALLOWLIST_ENV = "ORCA_INTERNAL_WSL_DISTRO_ALLOWLIST";
var WSL_DISTRO_NOT_ALLOWLISTED_CODE = "ORCA_WSL_DISTRO_NOT_ALLOWLISTED";
var EXEMPT_FLAGS = /* @__PURE__ */ new Set([
  "-l",
  "--list",
  "-v",
  "--verbose",
  "-q",
  "--quiet",
  "--running",
  "--all",
  "-o",
  "--online",
  "--status",
  "--version",
  "--help"
]);
var DISTRO_FLAGS = /* @__PURE__ */ new Set([
  "-d",
  "--distribution",
  "--distribution-id",
  "-t",
  "--terminate",
  "--unregister"
]);
var VALUE_FLAGS = /* @__PURE__ */ new Set(["-u", "--user", "--cd", "--shell-type"]);
var COMMAND_START = /* @__PURE__ */ new Set(["--exec", "-e", "--"]);
var DISTRO_NAME = /^[A-Za-z0-9._-]+$/;
var parsedFor;
var parsedAllowlist = null;
var warnedMalformed = false;
function parseWslDistroAllowlist(value) {
  const names = value.split(",").map((name) => name.trim());
  if (names.some((name) => !DISTRO_NAME.test(name))) {
    return null;
  }
  return new Set(names.map((name) => name.toLowerCase()));
}
function isWslProgram(program) {
  const base = program.slice(Math.max(program.lastIndexOf("/"), program.lastIndexOf("\\")) + 1);
  const lower = base.toLowerCase();
  return lower === "wsl" || lower === "wsl.exe";
}
function refusalReason(args, allowlist) {
  const targets = [];
  let exemptOnly = true;
  for (let index = 0; index < args.length; index++) {
    const arg = args[index];
    if (COMMAND_START.has(arg) || !arg.startsWith("-")) {
      exemptOnly = false;
      break;
    }
    if (DISTRO_FLAGS.has(arg)) {
      exemptOnly = false;
      const name = args[index + 1];
      targets.push(arg === "--distribution-id" ? "" : name ?? "");
      index++;
      continue;
    }
    if (arg === "--shutdown") {
      return "wsl --shutdown stops every distro";
    }
    if (VALUE_FLAGS.has(arg)) {
      index++;
    }
    if (!EXEMPT_FLAGS.has(arg)) {
      exemptOnly = false;
    }
  }
  if (exemptOnly) {
    return null;
  }
  if (allowlist === null) {
    return `${WSL_DISTRO_ALLOWLIST_ENV} is malformed, so no distro is allowed`;
  }
  if (targets.length === 0) {
    return "the call does not name a distro";
  }
  const refused = targets.find((name) => !allowlist.has(name.toLowerCase()));
  return refused === void 0 ? null : `distro "${refused}" is not on the allowlist`;
}
function readAllowlist(value) {
  if (parsedFor !== value) {
    parsedFor = value;
    parsedAllowlist = parseWslDistroAllowlist(value);
    if (parsedAllowlist === null && !warnedMalformed) {
      warnedMalformed = true;
      console.warn(
        `[process-host] ${WSL_DISTRO_ALLOWLIST_ENV} is malformed; refusing every WSL distro exec`
      );
    }
  }
  return parsedAllowlist;
}
function assertWslDistroAllowed(program, args) {
  const value = process.env[WSL_DISTRO_ALLOWLIST_ENV];
  if (value === void 0) {
    return;
  }
  if (!isWslProgram(program)) {
    return;
  }
  const argv = typeof args === "string" ? args.split(/\s+/).filter(Boolean) : args;
  const reason = refusalReason(argv, readAllowlist(value));
  if (reason !== null) {
    throw Object.assign(new Error(`WSL exec refused: ${reason}`), {
      code: WSL_DISTRO_NOT_ALLOWLISTED_CODE
    });
  }
}

// orca-source/src/packages/process-host/src/wsl-not-installed-latch.ts
var WSL_NOT_INSTALLED_CODE = "ENOENT";
var wslNotInstalled = false;
function isWslProgram2(program) {
  const base = program.slice(Math.max(program.lastIndexOf("/"), program.lastIndexOf("\\")) + 1);
  const lower = base.toLowerCase();
  return lower === "wsl" || lower === "wsl.exe";
}
function assertWslNotLatchedAbsent(program) {
  if (wslNotInstalled && isWslProgram2(program)) {
    throw Object.assign(new Error("wsl.exe not spawned: WSL is not installed"), {
      code: WSL_NOT_INSTALLED_CODE
    });
  }
}

// orca-source/src/packages/process-host/src/spawn-resolution.ts
function resolveSpawn(spec, platform) {
  const args = spec.args ?? [];
  assertWslNotLatchedAbsent(spec.program);
  assertWslDistroAllowed(spec.program, args);
  const base = {
    cwd: spec.cwd,
    env: spec.env,
    stdio: spec.stdio ?? ["pipe", "pipe", "pipe"],
    serialization: spec.serialization,
    // GUI-subsystem parents otherwise spawn visible consoles that steal foreground input.
    windowsHide: true,
    detached: spec.detached,
    windowsVerbatimArguments: spec.windowsVerbatimArguments,
    // shell:true loses argument escaping and disables windowsHide.
    shell: false,
    ...spec.terminationBarrier && platform !== "win32" ? { detached: true } : {}
  };
  const program = resolveWindowsPathExecutable(spec.program, spec.env ?? process.env, platform);
  if (platform !== "win32" || !isCmdInterpretedProgram(program)) {
    return { file: program, args, options: base };
  }
  const shim = resolveWindowsCmdShim(program, spec.env ?? process.env);
  if (shim) {
    return {
      file: shim.program,
      args: [...shim.prefixArgs, ...args],
      options: {
        ...base,
        ...shim.env ? { env: shim.env } : {},
        // Node must quote argv normally after replacing the caller-owned cmd line.
        windowsVerbatimArguments: void 0
      }
    };
  }
  const comSpec = windowsComSpec(spec.env ?? process.env, process.env);
  return {
    file: comSpec,
    args: [buildWindowsCmdShimCommandLine(program, args)],
    options: { ...base, windowsVerbatimArguments: true }
  };
}

// orca-source/src/packages/process-host/src/spawn-observer.ts
var import_node_fs3 = require("node:fs");
var syncSpawnBoundary;
var observer = null;
var E2E_SPAWN_LOG_ENV = "ORCA_E2E_SPAWN_LOG";
var E2E_USER_DATA_DIR_ENV = "ORCA_E2E_USER_DATA_DIR";
function e2eSpawnLog() {
  return process.env[E2E_USER_DATA_DIR_ENV] && process.env[E2E_SPAWN_LOG_ENV] || void 0;
}
function notifySpawnObserver(command, args, blockMs) {
  observer?.(command, args, blockMs);
  const log = e2eSpawnLog();
  if (log) {
    try {
      const limit = Error.stackTraceLimit;
      Error.stackTraceLimit = 60;
      const raw = new Error("spawn-log caller").stack ?? "";
      Error.stackTraceLimit = limit;
      const stack = raw.split("\n").slice(2).map((line) => line.trim()).filter((line) => !/\((node:|<anonymous>)|^at (new Promise|process\.)/.test(line)).slice(0, 30);
      (0, import_node_fs3.appendFileSync)(log, `${JSON.stringify({ file: command, args, at: Date.now(), stack })}
`);
    } catch {
    }
  }
}
function hasSpawnObserver() {
  return observer !== null || e2eSpawnLog() !== void 0;
}

// orca-source/src/packages/process-host/src/native-process-spawn.ts
var import_node_child_process = require("node:child_process");
var import_node_os = require("node:os");

// orca-source/src/packages/process-host/src/native-executable-resolution.ts
var import_node_fs4 = require("node:fs");
var import_promises = require("node:fs/promises");
var import_node_path4 = require("node:path");
var NATIVE_LOOKUP = /* @__PURE__ */ Symbol("native lookup required");
function stamp(stats) {
  return [stats.dev, stats.ino, stats.size, stats.mtimeMs, stats.ctimeMs, stats.mode].join(":");
}
function statFailure(error) {
  return error && typeof error === "object" && "code" in error && (error.code === "ENOENT" || error.code === "ENOTDIR") ? null : NATIVE_LOOKUP;
}
function probeSync(file) {
  let stats;
  try {
    stats = (0, import_node_fs4.statSync)(file);
  } catch (error) {
    return statFailure(error);
  }
  if (!stats.isFile()) {
    return NATIVE_LOOKUP;
  }
  try {
    (0, import_node_fs4.accessSync)(file, import_node_fs4.constants.X_OK);
    return stamp(stats);
  } catch {
    return NATIVE_LOOKUP;
  }
}
async function probeAsync(file) {
  let stats;
  try {
    stats = await (0, import_promises.stat)(file);
  } catch (error) {
    return statFailure(error);
  }
  if (!stats.isFile()) {
    return NATIVE_LOOKUP;
  }
  try {
    await (0, import_promises.access)(file, import_node_fs4.constants.X_OK);
    return stamp(stats);
  } catch {
    return NATIVE_LOOKUP;
  }
}
var NativeExecutableResolver = class {
  constructor(platform = process.platform, now = () => performance.now()) {
    this.platform = platform;
    this.now = now;
  }
  platform;
  now;
  entries = /* @__PURE__ */ new Map();
  pending = /* @__PURE__ */ new Map();
  key(program, env) {
    const path = env.PATH;
    return this.platform === "darwin" && program.length > 0 && !program.includes("/") && !program.includes("\0") && typeof path === "string" && path.length > 0 && path.split(":").every((entry) => import_node_path4.posix.isAbsolute(entry)) ? JSON.stringify([program, path]) : null;
  }
  store(key, entry) {
    if (!this.entries.has(key) && this.entries.size >= 512) {
      const oldest = this.entries.keys().next().value;
      if (oldest !== void 0) {
        this.entries.delete(oldest);
      }
    }
    this.entries.set(key, entry);
  }
  *lookup(program, path, key) {
    const native = { program, file: program };
    if (key === null) {
      return native;
    }
    let previous = this.entries.get(key);
    if (previous && previous.expiresAt <= this.now()) {
      this.entries.delete(key);
      previous = void 0;
    }
    if (previous?.file === null) {
      return native;
    }
    if (previous?.file) {
      const validated = yield previous.file;
      if (this.entries.get(key) !== previous || previous.file === null) {
        return native;
      }
      if (validated === previous.stamp) {
        return { program, file: previous.file, key, entry: previous };
      }
      this.entries.delete(key);
      previous = void 0;
    }
    for (const directory of path.split(":")) {
      const file = `${directory}/${program}`;
      const found = yield file;
      if (found === NATIVE_LOOKUP) {
        return native;
      }
      if (found !== null) {
        if (this.entries.get(key) !== previous) {
          return native;
        }
        const entry = { file, stamp: found, expiresAt: this.now() + 3e4 };
        this.store(key, entry);
        return { program, file, key, entry };
      }
    }
    if (this.entries.get(key) === previous) {
      this.entries.delete(key);
    }
    return native;
  }
  resolve(program, env = process.env) {
    const walk = this.lookup(program, env.PATH, this.key(program, env));
    let step = walk.next();
    while (!step.done) {
      step = walk.next(probeSync(step.value));
    }
    return step.value;
  }
  resolveAsync(program, env = process.env) {
    const key = this.key(program, env);
    const path = env.PATH;
    if (key !== null) {
      const pending = this.pending.get(key);
      if (pending) {
        return pending;
      }
    }
    const lookup = async () => {
      const walk = this.lookup(program, path, key);
      let step = walk.next();
      while (!step.done) {
        step = walk.next(await probeAsync(step.value));
      }
      return step.value;
    };
    const result = lookup();
    if (key !== null) {
      if (this.pending.size >= 512) {
        const oldest = this.pending.keys().next().value;
        if (oldest !== void 0) {
          this.pending.delete(oldest);
        }
      }
      this.pending.set(key, result);
      const cleanup = () => {
        if (this.pending.get(key) === result) {
          this.pending.delete(key);
        }
      };
      void result.then(cleanup, cleanup);
    }
    return result;
  }
  file(selection, env = process.env) {
    const { key, entry } = selection;
    return key && entry && (key !== JSON.stringify([selection.program, env.PATH]) || entry.expiresAt <= this.now() || this.entries.get(key) !== entry || entry.file === null) ? selection.program : selection.file;
  }
  nativeFallbackStarted(selection) {
    if (selection.key && this.entries.get(selection.key) === selection.entry && selection.entry) {
      selection.entry.file = null;
    }
  }
};
var nativeExecutableResolver = new NativeExecutableResolver();

// orca-source/src/packages/process-host/src/native-process-spawn.ts
function eligible(options) {
  const stdio = options.stdio;
  return !options.shell && options.uid === void 0 && options.gid === void 0 && (stdio === void 0 || typeof stdio === "string" || stdio.every(
    (value) => value == null || typeof value === "number" || value === "pipe" || value === "ignore" || value === "inherit" || value === "overlapped"
  ));
}
function spawnFailure(error) {
  return error instanceof Error && "syscall" in error && typeof error.syscall === "string" && /^spawn(?:Sync)?(?: |$)/.test(error.syscall);
}
var CHROMIUM_UI_THREAD_NICE = -8;
function dropInheritedNiceBoost(pid) {
  if (process.platform !== "linux" || !pid) {
    return;
  }
  try {
    if ((0, import_node_os.getPriority)(pid) === CHROMIUM_UI_THREAD_NICE) {
      (0, import_node_os.setPriority)(pid, import_node_os.constants.priority.PRIORITY_NORMAL);
    }
  } catch {
  }
}
function spawnNativeProcess(program, args, options, selection, observe) {
  let startedAt = performance.now();
  const safeProgram = options.shell ? program : resolveWindowsPathExecutable(program, options.env);
  const selected = eligible(options) && options.timeout === void 0 && options.signal === void 0 ? selection ?? nativeExecutableResolver.resolve(safeProgram, options.env) : { program: safeProgram, file: safeProgram };
  const file = nativeExecutableResolver.file(selected, options.env);
  const launch = (binary) => {
    const boundary = syncSpawnBoundary;
    const start = boundary?.enter("child_process.spawn", options.shell ? "<shell>" : binary);
    try {
      const child2 = (0, import_node_child_process.spawn)(binary, [...args], {
        ...options,
        ...binary !== safeProgram ? { argv0: options.argv0 || safeProgram } : {}
      });
      dropInheritedNiceBoost(child2.pid);
      return child2;
    } finally {
      if (start !== void 0) {
        boundary?.exit(start, "child_process.spawn", options.shell ? "<shell>" : binary);
      }
      observe?.(binary, args, performance.now() - startedAt);
      startedAt = performance.now();
    }
  };
  let child;
  try {
    child = launch(file);
  } catch (error) {
    if (file === safeProgram || !spawnFailure(error)) {
      throw error;
    }
    const fallback2 = launch(safeProgram);
    if (fallback2.pid && fallback2.pid > 0) {
      nativeExecutableResolver.nativeFallbackStarted(selected);
    }
    return fallback2;
  }
  if (file === safeProgram || child.pid && child.pid > 0) {
    return child;
  }
  child.on("error", () => {
  });
  const fallback = launch(safeProgram);
  if (fallback.pid && fallback.pid > 0) {
    nativeExecutableResolver.nativeFallbackStarted(selected);
  }
  return fallback;
}

// orca-source/src/packages/process-host/src/spawn-process.ts
function spawnProcess(spec, selection) {
  const resolved = resolveSpawn(spec, process.platform);
  return spawnNativeProcess(
    resolved.file,
    resolved.args,
    resolved.options,
    selection?.program === resolved.file ? selection : void 0,
    hasSpawnObserver() ? notifySpawnObserver : void 0
  );
}
var defaultLauncher = null;
function launchWithDefaultProcessLauncher(spec, outputCapture = "head") {
  return spec.launch ? spec.launch(spec, outputCapture) : defaultLauncher?.(spec, outputCapture) ?? null;
}
function terminateChild(child, signal) {
  try {
    child.kill(signal);
  } catch {
  }
}

// orca-source/src/packages/process-host/src/posix-group-termination.ts
var import_promises2 = require("node:timers/promises");

// orca-source/src/packages/process-host/src/process-tree-termination.ts
var import_node_child_process3 = require("node:child_process");

// orca-source/src/packages/process-host/src/process-tree-kill-gate.ts
var gate = null;
function admitProcessTreeKill(kill) {
  try {
    return gate?.(kill) ?? true;
  } catch {
    return true;
  }
}

// orca-source/src/packages/process-host/src/windows-tree-kill.ts
var import_node_child_process2 = require("node:child_process");
var import_node_os2 = require("node:os");
var WINDOWS_TASKKILL_WAIT_MS = 5e3;
var WINDOWS_TASKKILL_DEADLINE_MS = 3e4;
var WINDOWS_TASKKILL_AFTER_ROOT_EXIT_MS = 2e3;
var launchSystemTaskkill = (rootPid) => (0, import_node_child_process2.spawn)(windowsSystem32Binary("taskkill.exe"), ["/pid", String(rootPid), "/t", "/f"], {
  stdio: "ignore",
  windowsHide: true,
  shell: false
});
var launchTaskkill = launchSystemTaskkill;
var treeKills = /* @__PURE__ */ new WeakMap();
function trackedWindowsTreeKill(child) {
  const kill = treeKills.get(child);
  return kill && kill.verdict() !== "unverifiable" ? kill : void 0;
}
function inFlightWindowsTreeKill(child) {
  const kill = treeKills.get(child);
  return kill?.verdict() === "live" ? kill.settled : void 0;
}
function startWindowsTreeKill(child, rootPid, killRoot2) {
  const existing = trackedWindowsTreeKill(child);
  if (existing) {
    return existing;
  }
  let verdict = "live";
  let resolveSettled = () => {
  };
  const settled = new Promise((resolve) => {
    resolveSettled = resolve;
  });
  const kill = { verdict: () => verdict, settled };
  treeKills.set(child, kill);
  let killer;
  let deadline;
  let afterRootExit;
  const abandon = () => {
    try {
      killer?.kill();
    } catch {
    }
    finish("unverifiable");
  };
  const onRootExit = () => {
    killer?.cancelPendingSpawn?.();
    afterRootExit ??= setTimeout(abandon, WINDOWS_TASKKILL_AFTER_ROOT_EXIT_MS);
    afterRootExit.unref?.();
  };
  function finish(next) {
    if (verdict !== "live") {
      return;
    }
    verdict = next;
    clearTimeout(deadline);
    clearTimeout(afterRootExit);
    child.off("exit", onRootExit);
    if (next === "unverifiable") {
      if (killer?.fallback) {
        killer.fallback();
      } else {
        killRoot2();
      }
    }
    resolveSettled(next);
  }
  try {
    killer = launchTaskkill(rootPid, child);
  } catch {
    finish("unverifiable");
    return kill;
  }
  const prioritize = () => {
    if (process.platform !== "win32" || killer?.pid === void 0) {
      return;
    }
    try {
      if ((0, import_node_os2.getPriority)(killer.pid) > import_node_os2.constants.priority.PRIORITY_NORMAL) {
        (0, import_node_os2.setPriority)(killer.pid, import_node_os2.constants.priority.PRIORITY_NORMAL);
      }
    } catch {
    }
  };
  const watch = (walk) => {
    killer = walk;
    if (walk.pid === void 0) {
      walk.once("spawn", prioritize);
    } else {
      prioritize();
    }
    const onClose = (code) => finish(code === 0 ? "exited" : "unverifiable");
    walk.once("close", onClose);
    walk.once("error", (error) => {
      walk.off("close", onClose);
      if (verdict !== "live" || !walk.recover) {
        finish("unverifiable");
        return;
      }
      void walk.recover(error).then((retry) => {
        const replacement = verdict === "live" ? retry?.() : void 0;
        if (replacement) {
          watch(replacement);
        } else {
          finish("unverifiable");
        }
      }).catch(() => finish("unverifiable"));
    });
  };
  watch(killer);
  deadline = setTimeout(abandon, WINDOWS_TASKKILL_DEADLINE_MS);
  deadline.unref?.();
  child.once("exit", onRootExit);
  if (childProcessExited(child)) {
    onRootExit();
  }
  return kill;
}
function waitForWindowsTreeKill(kill, waitMs = WINDOWS_TASKKILL_WAIT_MS) {
  if (kill.verdict() !== "live") {
    return Promise.resolve(kill.verdict() === "exited");
  }
  return new Promise((resolve) => {
    const timer = setTimeout(() => resolve(false), waitMs);
    timer.unref?.();
    void kill.settled.then((verdict) => {
      clearTimeout(timer);
      resolve(verdict === "exited");
    });
  });
}
function childProcessExited(child) {
  return (child.exitCode ?? null) !== null || (child.signalCode ?? null) !== null;
}

// orca-source/src/packages/process-host/src/process-tree-termination.ts
var PROBE_INTERVAL_MS = 25;
var SUBPROCESS_TIMEOUT_MS = 2e3;
var MAX_PS_OUTPUT_BYTES = 8 * 1024 * 1024;
var GROUP_PS_ARGS = ["-axo", "pgid=,state="];
var processTableReader = null;
function signalProcessTree(child, signal) {
  if (!child.pid) {
    killRoot(child, signal);
    return Promise.resolve(true);
  }
  if (process.platform === "win32") {
    const tracked = trackedWindowsTreeKill(child);
    if (tracked) {
      return waitForWindowsTreeKill(tracked);
    }
    if (childProcessHasExited(child)) {
      killRoot(child, signal);
      return Promise.resolve(false);
    }
    return taskkillTree(child, child.pid, signal);
  }
  if (!admitProcessTreeKill({
    pid: child.pid,
    site: "run-process-tree",
    scope: "posix-process-group"
  })) {
    killRoot(child, signal);
    return Promise.resolve(false);
  }
  try {
    process.kill(-child.pid, signal);
    return Promise.resolve(true);
  } catch {
    return Promise.resolve(!processGroupExists(child.pid));
  }
}
async function forceTerminateProcessTree(child) {
  const signaled = await signalProcessTree(child, "SIGKILL");
  if (!signaled) {
    return false;
  }
  if (process.platform !== "win32" && child.pid) {
    return waitForPosixProcessGroupQuiescence(child.pid);
  }
  return true;
}
function childProcessHasExited(child) {
  return (child.exitCode ?? null) !== null || (child.signalCode ?? null) !== null;
}
function taskkillTree(child, rootPid, signal) {
  if (!admitProcessTreeKill({ pid: rootPid, site: "run-process-tree", scope: "win-taskkill-tree" })) {
    killRoot(child, signal);
    return Promise.resolve(false);
  }
  return waitForWindowsTreeKill(startWindowsTreeKill(child, rootPid, () => killRoot(child, signal)));
}
async function posixProcessGroupQuiet(processGroupId) {
  if (!processGroupExists(processGroupId)) {
    return true;
  }
  const states = await readPosixProcessGroupStates(processGroupId);
  return states !== null && states.every((state) => state.startsWith("Z"));
}
async function waitForPosixProcessGroupQuiescence(processGroupId) {
  const deadline = Date.now() + SUBPROCESS_TIMEOUT_MS;
  while (true) {
    if (!processGroupExists(processGroupId)) {
      return true;
    }
    const states = await readPosixProcessGroupStates(processGroupId);
    if (states ? states.every((state) => state.startsWith("Z")) : !processGroupExists(processGroupId)) {
      return true;
    }
    if (Date.now() >= deadline) {
      return false;
    }
    await new Promise((resolve) => setTimeout(resolve, PROBE_INTERVAL_MS));
  }
}
var runningTableRead;
var queuedTableRead;
function indexGroupStates(output) {
  if (output === null) {
    return null;
  }
  const groups = /* @__PURE__ */ new Map();
  for (const line of output.split("\n")) {
    const row = line.trim();
    if (!row) {
      continue;
    }
    const match = row.match(/^(\d+)\s+(\S+)$/);
    if (!match) {
      return null;
    }
    const id = Number(match[1]);
    const states = groups.get(id);
    if (states) {
      states.push(match[2]);
    } else {
      groups.set(id, [match[2]]);
    }
  }
  return groups.size ? groups : null;
}
function startTableRead() {
  runningTableRead = readPosixProcessTable().then(indexGroupStates).finally(() => {
    runningTableRead = void 0;
  });
  return runningTableRead;
}
function readTableAfterNow() {
  if (!runningTableRead) {
    return startTableRead();
  }
  queuedTableRead ??= runningTableRead.then(() => {
    queuedTableRead = void 0;
    return startTableRead();
  });
  return queuedTableRead;
}
function readPosixProcessGroupStates(processGroupId) {
  return readTableAfterNow().then((groups) => groups ? groups.get(processGroupId) ?? [] : null);
}
async function readPosixProcessTable() {
  if (processTableReader) {
    try {
      return await processTableReader(GROUP_PS_ARGS, SUBPROCESS_TIMEOUT_MS, MAX_PS_OUTPUT_BYTES);
    } catch {
      return null;
    }
  }
  return new Promise((resolve) => {
    let probe;
    try {
      probe = (0, import_node_child_process3.spawn)("ps", GROUP_PS_ARGS, {
        stdio: ["ignore", "pipe", "ignore"],
        windowsHide: true,
        shell: false
      });
    } catch {
      resolve(null);
      return;
    }
    let output = "";
    let truncated = false;
    let settled = false;
    const finish = (table) => {
      if (settled) {
        return;
      }
      settled = true;
      clearTimeout(timer);
      resolve(table);
    };
    probe.stdout?.on("data", (chunk) => {
      const text = chunk.toString();
      if (output.length + text.length > MAX_PS_OUTPUT_BYTES) {
        truncated = true;
        return;
      }
      output += text;
    });
    probe.stdout?.on("error", () => {
    });
    probe.once("error", () => finish(null));
    probe.once("close", (code) => {
      if (code !== 0 || truncated) {
        finish(null);
        return;
      }
      finish(output);
    });
    const timer = setTimeout(() => {
      probe.kill();
      finish(null);
    }, SUBPROCESS_TIMEOUT_MS);
    timer.unref?.();
  });
}
function processGroupExists(processGroupId) {
  try {
    process.kill(-processGroupId, 0);
    return true;
  } catch (error) {
    return !(typeof error === "object" && error !== null && "code" in error && error.code === "ESRCH");
  }
}
function killRoot(child, signal) {
  try {
    child.kill(signal);
  } catch {
  }
}

// orca-source/src/packages/process-host/src/posix-group-termination.ts
var PROCESS_EXIT_GRACE_MS = 2e3;
function createPosixGroupTermination(child, onTerminated, waitForGroup = false) {
  let stopping = false;
  let reported = false;
  let attempt;
  let grace;
  let resolveAttempt;
  const report = () => {
    if (reported) {
      return;
    }
    reported = true;
    clearTimeout(grace);
    onTerminated();
    resolveAttempt?.(true);
  };
  const absent = () => !child.pid || !processGroupExists(child.pid);
  return {
    stop() {
      if (attempt) {
        return attempt;
      }
      stopping = true;
      attempt = new Promise((resolve) => {
        resolveAttempt = resolve;
      });
      if (reported || absent()) {
        report();
        resolveAttempt?.(true);
        return attempt;
      }
      void signalProcessTree(child).catch(() => false);
      if (absent()) {
        report();
        return attempt;
      }
      grace = setTimeout(() => {
        void forceTerminateProcessTree(child).catch(() => false).then(async (verified) => {
          if (verified) {
            report();
          } else {
            try {
              child.kill("SIGKILL");
            } catch {
            }
            if (waitForGroup && child.pid) {
              while (!reported && !await posixProcessGroupQuiet(child.pid)) {
                await (0, import_promises2.setTimeout)(1e3);
              }
              report();
            }
          }
          resolveAttempt?.(verified);
        });
      }, PROCESS_EXIT_GRACE_MS);
      if (!waitForGroup) {
        grace.unref?.();
      }
      return attempt;
    },
    close() {
      if (!stopping || absent()) {
        report();
      }
    }
  };
}

// orca-source/src/packages/process-host/src/bounded-output-sink.ts
var import_node_buffer = require("node:buffer");

// orca-source/src/packages/process-host/src/growing-byte-buffer.ts
var GrowingByteBuffer = class {
  storage = Buffer.alloc(0);
  // Live bytes are storage[start, start + length); the head offset keeps prefix discards O(1).
  start = 0;
  length = 0;
  get byteLength() {
    return this.length;
  }
  append(bytes) {
    if (bytes.byteLength === 0) {
      return;
    }
    const required = this.length + bytes.byteLength;
    if (this.start + required > this.storage.byteLength) {
      this.reclaimHeadRoom(required);
    }
    const source = Buffer.isBuffer(bytes) ? bytes : Buffer.from(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    source.copy(this.storage, this.start + this.length);
    this.length = required;
  }
  appendRetainedSuffix(bytes, maxBytes) {
    if (!Number.isSafeInteger(maxBytes) || maxBytes < 0) {
      throw new RangeError("Retained suffix limit must be a non-negative safe integer");
    }
    if (maxBytes === 0) {
      this.clear();
      return;
    }
    const source = Buffer.isBuffer(bytes) ? bytes : Buffer.from(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    if (source.byteLength >= maxBytes) {
      this.storage = Buffer.from(source.subarray(source.byteLength - maxBytes));
      this.start = 0;
      this.length = maxBytes;
      return;
    }
    this.retainSuffix(maxBytes - source.byteLength);
    this.append(source);
  }
  indexOfByte(value, byteOffset = 0) {
    return this.storage.subarray(this.start, this.start + this.length).indexOf(value, byteOffset);
  }
  takePrefixString(byteLength, encoding = "utf8") {
    if (!Number.isSafeInteger(byteLength) || byteLength < 0 || byteLength > this.length) {
      throw new RangeError("Prefix length exceeds retained bytes");
    }
    const value = this.storage.toString(encoding, this.start, this.start + byteLength);
    this.discardPrefix(byteLength);
    return value;
  }
  discardPrefix(byteLength) {
    if (!Number.isSafeInteger(byteLength) || byteLength < 0 || byteLength > this.length) {
      throw new RangeError("Prefix length exceeds retained bytes");
    }
    this.start += byteLength;
    this.length -= byteLength;
    if (this.length === 0) {
      this.start = 0;
    }
  }
  retainSuffix(maxBytes) {
    if (!Number.isSafeInteger(maxBytes) || maxBytes < 0) {
      throw new RangeError("Suffix limit must be a non-negative safe integer");
    }
    if (this.length <= maxBytes) {
      return;
    }
    this.start += this.length - maxBytes;
    this.length = maxBytes;
    if (this.length === 0) {
      this.start = 0;
    }
  }
  toString(encoding = "utf8") {
    return this.storage.toString(encoding, this.start, this.start + this.length);
  }
  toBuffer() {
    return Buffer.from(this.storage.subarray(this.start, this.start + this.length));
  }
  takeString(encoding = "utf8") {
    const value = this.toString(encoding);
    this.clear();
    return value;
  }
  // Returns a view over the released storage, not a copy; the buffer never writes to it again.
  takeBuffer() {
    const value = this.storage.subarray(this.start, this.start + this.length);
    this.clear();
    return value;
  }
  clear() {
    this.storage = Buffer.alloc(0);
    this.start = 0;
    this.length = 0;
  }
  reclaimHeadRoom(required) {
    if (required * 2 <= this.storage.byteLength) {
      this.storage.copy(this.storage, 0, this.start, this.start + this.length);
    } else {
      const capacity = Math.max(required, Math.max(256, this.storage.byteLength * 2));
      const next = Buffer.allocUnsafe(capacity);
      this.storage.copy(next, 0, this.start, this.start + this.length);
      this.storage = next;
    }
    this.start = 0;
  }
};

// orca-source/src/packages/process-host/src/bounded-output-sink.ts
function createOutputSink(maxBytes, outputCapture = "head") {
  const chunks = [];
  const tail = outputCapture === "tail" ? new GrowingByteBuffer() : void 0;
  let bytes = 0;
  const buffer = () => tail ? tail.toBuffer() : chunks.length === 0 ? import_node_buffer.Buffer.alloc(0) : chunks.length === 1 ? chunks[0] : import_node_buffer.Buffer.concat(chunks);
  return {
    buffer,
    write(raw) {
      const chunk = import_node_buffer.Buffer.isBuffer(raw) ? raw : import_node_buffer.Buffer.from(raw);
      const remaining = maxBytes - bytes;
      bytes += chunk.length;
      if (tail) {
        tail.appendRetainedSuffix(chunk, maxBytes);
        return;
      }
      if (remaining <= 0) {
        return;
      }
      chunks.push(chunk.length > remaining ? chunk.subarray(0, remaining) : chunk);
    },
    text: () => tail?.toString() ?? buffer().toString("utf8"),
    // Truncated JSONL can still parse as a valid, incomplete result.
    truncated: () => bytes > maxBytes
  };
}

// orca-source/src/packages/process-host/src/child-termination-reporter.ts
function createChildTerminationReporter(callback, secondary) {
  let reported = false;
  const report = () => {
    if (reported) {
      return;
    }
    reported = true;
    callback?.();
    secondary?.();
  };
  return { report, reportIf: (confirmed) => confirmed ? report() : void 0 };
}

// orca-source/src/packages/process-host/src/process-spec.ts
var DEFAULT_PROCESS_TIMEOUT_MS = 3e4;
var DEFAULT_MAX_OUTPUT_BYTES = 8 * 1024 * 1024;

// orca-source/src/packages/process-host/src/run-process.ts
var BARRIER_UNVERIFIED_EXIT_GRACE_MS = 1e4;
function runProcess(spec, outputCapture = "head") {
  if (spec.signal?.aborted) {
    spec.onChildTerminated?.();
    spec.onTreeTerminationVerified?.();
    return Promise.resolve({ code: null, signal: null, stdout: "", stderr: "", timedOut: false });
  }
  const waitForPosixGroup = spec.terminationBarrier === "wait-for-posix-group";
  const maxOutputBytes = spec.maxOutputBytes ?? DEFAULT_MAX_OUTPUT_BYTES;
  return new Promise((resolve, reject) => {
    const terminationReporter = createChildTerminationReporter(spec.onChildTerminated);
    const treeTerminationReporter = createChildTerminationReporter(
      spec.onTreeTerminationVerified,
      terminationReporter.report
    );
    let child;
    let launched = null;
    try {
      launched = launchWithDefaultProcessLauncher(spec, outputCapture);
      child = launched?.child ?? spawnProcess(spec);
    } catch (error) {
      treeTerminationReporter.report();
      return reject(error);
    }
    const stdout = createOutputSink(maxOutputBytes, outputCapture);
    const stderr = createOutputSink(maxOutputBytes, outputCapture);
    let timedOut = false;
    let settled = false;
    let barrierStopping = false;
    let barrierAttemptComplete = false;
    let barrierTerminationVerified = false;
    let initialBarrierTermination;
    let deferredExit = null;
    let deferredClose = null;
    let deferredError = null;
    let rootExitedBeforeBarrier = false;
    const onGroupTerminated = () => {
      treeTerminationReporter.report();
      if (barrierStopping) {
        markBarrierTerminationVerified();
      }
    };
    launched?.ownedGroup?.onTerminated(onGroupTerminated);
    const nativeGroupTermination = launched?.ownedGroup ?? ((spec.terminationBarrier === true || waitForPosixGroup) && process.platform !== "win32" ? createPosixGroupTermination(child, onGroupTerminated, waitForPosixGroup) : void 0);
    const settle = (act) => {
      if (settled) {
        return;
      }
      settled = true;
      clearTimeout(timer);
      clearTimeout(graceTimer);
      clearTimeout(barrierDeadlineTimer);
      spec.signal?.removeEventListener("abort", onAbort);
      act();
    };
    child.stdout?.on("data", (chunk) => {
      stdout.write(chunk);
      if (spec.killOnOutputLimit && stdout.truncated()) {
        stopAndSettle();
      }
    });
    child.stderr?.on("data", (chunk) => {
      stderr.write(chunk);
      spec.onStderr?.(chunk);
      if (spec.killOnOutputLimit && stderr.truncated()) {
        stopAndSettle();
      }
      if (typeof spec.terminationBarrier === "object") {
        spec.terminationBarrier.observeStderr?.(chunk);
      }
    });
    for (const stream of [child.stdin, child.stdout, child.stderr]) {
      stream?.on("error", () => {
      });
    }
    let graceTimer;
    let barrierDeadlineTimer;
    const signalBarrierTree = (signal) => (typeof spec.terminationBarrier === "object" ? spec.terminationBarrier.signal(child, signal) : signalProcessTree(child, signal)).catch(() => false);
    const forceBarrierTree = () => (typeof spec.terminationBarrier === "object" ? spec.terminationBarrier.force(child) : forceTerminateProcessTree(child)).catch(() => false);
    const resolveFromClose = (code, signal) => settle(
      () => resolve({
        code,
        signal,
        stdout: spec.captureStdoutAsBytes ? "" : stdout.text(),
        ...spec.captureStdoutAsBytes ? { stdoutBytes: stdout.buffer() } : {},
        stderr: spec.captureStderrAsBytes ? "" : stderr.text(),
        ...spec.captureStderrAsBytes ? { stderrBytes: stderr.buffer() } : {},
        timedOut,
        outputTruncated: stdout.truncated() || stderr.truncated(),
        stdoutTruncated: stdout.truncated(),
        stderrTruncated: stderr.truncated()
      })
    );
    const settleBarrierOutcome = () => {
      const rootExit = deferredClose ?? deferredExit;
      if (deferredError) {
        return settle(() => reject(deferredError));
      }
      resolveFromClose(rootExit?.code ?? null, rootExit?.signal ?? null);
    };
    const markBarrierTerminationVerified = () => {
      barrierAttemptComplete = true;
      barrierTerminationVerified = true;
      treeTerminationReporter.report();
      resolveBarrierIfSafe();
    };
    const killRootUnlessTreeKillInFlight = () => {
      if (!inFlightWindowsTreeKill(child)) {
        terminateChild(child, "SIGKILL");
      }
    };
    const resolveBarrierIfSafe = () => {
      const rootExit = deferredClose ?? deferredExit;
      if (barrierTerminationVerified || !nativeGroupTermination && rootExitedBeforeBarrier && rootExit) {
        return settleBarrierOutcome();
      }
      if (!barrierAttemptComplete) {
        return;
      }
      barrierDeadlineTimer ??= setTimeout(settleBarrierOutcome, BARRIER_UNVERIFIED_EXIT_GRACE_MS);
      barrierDeadlineTimer.unref?.();
    };
    const stopAndSettle = () => {
      if (nativeGroupTermination) {
        if (barrierStopping) {
          return;
        }
        barrierStopping = true;
        void nativeGroupTermination.stop().then((verified) => {
          barrierAttemptComplete = true;
          barrierTerminationVerified = verified;
          resolveBarrierIfSafe();
        });
        return;
      }
      if (spec.terminationBarrier) {
        barrierStopping = true;
        initialBarrierTermination ??= signalBarrierTree();
        if (process.platform === "win32") {
          void inFlightWindowsTreeKill(child)?.then(
            (verdict) => verdict === "exited" && markBarrierTerminationVerified()
          );
          void initialBarrierTermination.then(
            (terminated) => terminated && markBarrierTerminationVerified()
          );
        }
      } else {
        terminateChild(child);
      }
      graceTimer ??= setTimeout(() => {
        if (spec.terminationBarrier) {
          const initialTermination = initialBarrierTermination ?? Promise.resolve(false);
          if (process.platform === "win32") {
            if (typeof spec.terminationBarrier === "object") {
              void Promise.all([initialTermination, forceBarrierTree()]).then(
                ([initialTerminated, forceTerminated]) => {
                  barrierAttemptComplete = true;
                  barrierTerminationVerified = initialTerminated || forceTerminated;
                  treeTerminationReporter.reportIf(barrierTerminationVerified);
                  if (!barrierTerminationVerified) {
                    killRootUnlessTreeKillInFlight();
                  }
                  resolveBarrierIfSafe();
                }
              );
              return;
            }
            void initialTermination.then((terminated) => {
              if (!terminated) {
                killRootUnlessTreeKillInFlight();
              }
              barrierAttemptComplete = true;
              barrierTerminationVerified = terminated;
              treeTerminationReporter.reportIf(barrierTerminationVerified);
              resolveBarrierIfSafe();
            });
            return;
          }
          void Promise.all([initialTermination, forceBarrierTree()]).then(
            ([_initialTerminated, forceTerminated]) => {
              barrierAttemptComplete = true;
              barrierTerminationVerified = forceTerminated;
              treeTerminationReporter.reportIf(barrierTerminationVerified);
              if (!barrierTerminationVerified) {
                terminateChild(child, "SIGKILL");
              }
              resolveBarrierIfSafe();
            }
          );
          return;
        }
        terminateChild(child, "SIGKILL");
        resolveFromClose(null, null);
      }, PROCESS_EXIT_GRACE_MS);
      graceTimer.unref?.();
    };
    let awaitingPid = launched !== null && child.pid === void 0;
    let stopDeferred = false;
    const requestStop = () => {
      if (!awaitingPid) {
        stopAndSettle();
        return;
      }
      if (stopDeferred) {
        return;
      }
      stopDeferred = true;
      launched?.withdrawPendingLaunch();
      graceTimer ??= setTimeout(() => resolveFromClose(null, null), PROCESS_EXIT_GRACE_MS);
      graceTimer.unref?.();
    };
    if (awaitingPid) {
      child.once("spawn", () => {
        awaitingPid = false;
        if (stopDeferred) {
          clearTimeout(graceTimer);
          graceTimer = void 0;
          stopAndSettle();
        }
      });
    }
    const timer = spec.timeoutMs === null ? void 0 : setTimeout(() => {
      timedOut = true;
      requestStop();
    }, spec.timeoutMs ?? DEFAULT_PROCESS_TIMEOUT_MS);
    timer?.unref?.();
    const onAbort = () => requestStop();
    spec.signal?.addEventListener("abort", onAbort, { once: true });
    if (spec.signal?.aborted) {
      onAbort();
    }
    child.once("error", (error) => {
      treeTerminationReporter.reportIf(!child.pid);
      if (barrierStopping) {
        deferredError = error;
        resolveBarrierIfSafe();
        return;
      }
      settle(() => reject(error));
    });
    child.once("exit", (code, signal) => {
      if (!barrierStopping) {
        rootExitedBeforeBarrier = true;
      }
      deferredExit = { code, signal };
      if (barrierStopping) {
        resolveBarrierIfSafe();
      }
    });
    child.once("close", (code, signal) => {
      deferredClose = { code, signal };
      if (nativeGroupTermination) {
        nativeGroupTermination.close();
      } else {
        ;
        (barrierStopping ? terminationReporter : treeTerminationReporter).report();
      }
      if (!barrierStopping) {
        rootExitedBeforeBarrier = true;
        return resolveFromClose(code, signal);
      }
      resolveBarrierIfSafe();
    });
    child.stdin?.end(spec.input);
  });
}

// orca-source/src/cli/bot-orchestration-eval/bot-orchestration-eval-agent-stream.ts
function isStreamEvent(value) {
  return typeof value === "object" && value !== null && "type" in value;
}
function events(stdout) {
  return stdout.split("\n").flatMap((line) => {
    try {
      const parsed = JSON.parse(line);
      return isStreamEvent(parsed) ? [parsed] : [];
    } catch {
      return [];
    }
  });
}
function parseCodex(stdout) {
  const all = events(stdout);
  const items = all.flatMap(
    (event) => event.type === "item.completed" && event.item ? [event.item] : []
  );
  const shell = items.filter((item) => item.type === "command_execution").map((item) => String(item.command));
  const tools = items.flatMap(
    (item) => item.type === "agent_message" || item.type === "reasoning" || item.type === "todo_list" ? [] : [item.type === "command_execution" ? "shell" : String(item.type)]
  );
  return {
    reply: String(items.findLast((item) => item.type === "agent_message")?.text ?? ""),
    shell,
    tools,
    steps: shell.map((command) => `  [shell] ${command}`),
    sessionId: all.find((event) => event.type === "thread.started")?.thread_id
  };
}

// stdio-bridge.ts
async function main() {
  const { command, input, outputFormat, codex, timeoutMs, maxOutputBytes } = JSON.parse((0, import_node_fs5.readFileSync)(0, "utf8"));
  const useCodexJsonl = outputFormat ? outputFormat === "codex-jsonl" : Boolean(codex);
  const [program, ...args] = command;
  const result = await runProcess({
    program,
    args,
    cwd: process.cwd(),
    env: process.env,
    input,
    timeoutMs,
    maxOutputBytes,
    killOnOutputLimit: true,
    detached: process.platform !== "win32",
    terminationBarrier: true
  });
  if (result.timedOut) return write({ error: "timeout" });
  if (result.outputTruncated) return write({ error: "output" });
  if (result.code !== 0) return write({ error: "provider", exitCode: result.code });
  write({ reply: useCodexJsonl ? parseCodex(result.stdout).reply : result.stdout });
}
function write(result) {
  process.stdout.write(JSON.stringify(result));
}
void main().catch(() => write({ error: "launch" }));
