import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { once } from 'node:events';
import { existsSync, readdirSync } from 'node:fs';
import { lstat, mkdir, mkdtemp, open, readFile, readdir, rm, symlink, writeFile } from 'node:fs/promises';
import http from 'node:http';
import { createServer } from 'node:net';
import { homedir, tmpdir } from 'node:os';
import { delimiter, dirname, join, relative, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { chromium } from 'playwright-core';

function argValue(flag, fallback) {
  const index = process.argv.indexOf(flag);
  return index === -1 ? fallback : process.argv[index + 1];
}

function findChromiumExecutable() {
  if (process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE && existsSync(process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE)) {
    return process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE;
  }
  const cacheRoot = join(homedir(), '.cache', 'ms-playwright');
  if (existsSync(cacheRoot)) {
    const dirs = readdirSync(cacheRoot)
      .filter(name => /^chromium-\d+$/.test(name))
      .sort()
      .reverse();
    for (const dir of dirs) {
      for (const sub of ['chrome-linux64/chrome', 'chrome-linux/chrome']) {
        const candidate = join(cacheRoot, dir, sub);
        if (existsSync(candidate)) return candidate;
      }
    }
  }
  return undefined;
}

async function pickFreePort() {
  const server = createServer();
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const { port } = server.address();
  await new Promise(resolveClose => server.close(resolveClose));
  return port;
}

const orcadDir = resolve(argValue('--orcad-dir', ''));
const webRoot = resolve(argValue('--web-root', ''));
const engineDir = resolve(argValue('--engine-dir', ''));
const shellDir = resolve(argValue('--shell-dir', dirname(new URL(import.meta.url).pathname)));
const nodeBin = resolve(argValue('--node-bin', process.execPath));
const screenshotPath = argValue('--screenshot', '');
const guideScreenshots = process.argv.includes('--guide-screenshots');
const p1Screenshots = process.argv.includes('--p1-screenshots');
const p2Screenshots = process.argv.includes('--p2-screenshots');
const p3Screenshots = process.argv.includes('--p3-screenshots');
const p4Screenshots = process.argv.includes('--p4-screenshots');
const p5Screenshots = process.argv.includes('--p5-screenshots');
const guideZhLightPath = argValue(
  '--guide-zh-light',
  '/mnt/data1/home/renlin/.local/share/dyontop-studio/web-verified-guide-chat-and-sidebar-zh.png'
);
const guideDarkPath = argValue(
  '--guide-dark',
  '/mnt/data1/home/renlin/.local/share/dyontop-studio/web-verified-guide-filled-dark.png'
);
const p1SplitZhLightPath = argValue(
  '--p1-split-zh-light',
  '/mnt/data1/home/renlin/.local/share/dyontop-studio/web-verified-p1-split-sources-zh-light.png'
);
const p1DuckDbDarkPath = argValue(
  '--p1-duckdb-dark',
  '/mnt/data1/home/renlin/.local/share/dyontop-studio/web-verified-p1-duckdb-profile-dark.png'
);
const p2ZhLightPath = argValue(
  '--p2-zh-light',
  '/mnt/data1/home/renlin/.local/share/dyontop-studio/web-verified-p2-pipeline-datawindow-zh-light.png'
);
const p2DarkPath = argValue(
  '--p2-dark',
  '/mnt/data1/home/renlin/.local/share/dyontop-studio/web-verified-p2-primary-lenses-dark.png'
);
const p3ZhLightPath = argValue(
  '--p3-zh-light',
  '/mnt/data1/home/renlin/.local/share/dyontop-studio/web-verified-p3-tbox-modeler-zh-light.png'
);
const p3DarkPath = argValue(
  '--p3-dark',
  '/mnt/data1/home/renlin/.local/share/dyontop-studio/web-verified-p3-diff-shacl-dark.png'
);
const p4ZhLightPath = argValue(
  '--p4-zh-light',
  '/mnt/data1/home/renlin/.local/share/dyontop-studio/web-verified-p4-actions-matrix-zh-light.png'
);
const p4DarkPath = argValue(
  '--p4-dark',
  '/mnt/data1/home/renlin/.local/share/dyontop-studio/web-verified-p4-functions-diff-dark.png'
);
const p5ZhLightPath = argValue(
  '--p5-zh-light',
  '/mnt/data1/home/renlin/.local/share/dyontop-studio/web-verified-p5-visual-action-suite-zh-light.png'
);
const p5DarkPath = argValue(
  '--p5-dark',
  '/mnt/data1/home/renlin/.local/share/dyontop-studio/web-verified-p5-pipeline-filepicker-dark.png'
);

function listStudioJavaPids() {
  const res = spawnSync('ps', ['-eo', 'pid=,comm=,args='], { encoding: 'utf8' });
  if (res.status !== 0) return [];
  return res.stdout
    .split('\n')
    .filter(line => /\bjava\b/.test(line) && (line.includes('workspace-cli.jar') || line.includes('dyontop')))
    .map(line => line.trim().split(/\s+/)[0])
    .filter(Boolean)
    .sort();
}

assert.ok(orcadDir && existsSync(join(orcadDir, 'orcad-server.js')), `Missing orcad-server.js in ${orcadDir}`);
assert.ok(webRoot && existsSync(join(webRoot, 'web-index.html')), `Missing web-index.html in ${webRoot}`);
assert.ok(engineDir && existsSync(join(engineDir, 'workspace-cli.jar')), `Missing workspace-cli.jar in ${engineDir}`);
assert.ok(existsSync(join(shellDir, 'workbench-service.cjs')), `Missing workbench-service.cjs in ${shellDir}`);

const scratch = await mkdtemp(join(process.env.DYONTOP_SMOKE_PARENT || tmpdir(), 'dyontop-web-smoke-'));
const home = join(scratch, 'home');
const config = join(scratch, 'config');
const cache = join(scratch, 'cache');
const data = join(scratch, 'data');
const state = join(scratch, 'state');
const local = join(scratch, 'local');
const tmp = join(scratch, 'tmp');
const profile = join(config, 'Dy-Ontop Studio');
const dataHome = join(data, 'dyontop-studio');
const sampleProject = join(dataHome, 'Maintenance example');
const secondProject = join(scratch, 'second-project');
const legacyRegistry = join(profile, 'mcp-servers', '.orca', 'bot-tools.json');
const registry = join(profile, 'mcp-servers', '.dyontop', 'bot-tools.json');
const serverLog = join(scratch, 'orcad.log');
const ptyReport = join(scratch, 'pty-report.txt');
const ptyDone = join(scratch, 'pty-done.txt');
const uid = typeof process.getuid === 'function' ? process.getuid() : 1000;

const fakeHostBin = join(scratch, 'host-bin');
const fakePoisonShimDir = join(scratch, 'poison-shims', 'linux-orca-cli-shim');
await Promise.all([
  mkdir(home, { recursive: true, mode: 0o700 }),
  mkdir(config, { recursive: true, mode: 0o700 }),
  mkdir(cache, { recursive: true, mode: 0o700 }),
  mkdir(data, { recursive: true, mode: 0o700 }),
  mkdir(state, { recursive: true, mode: 0o700 }),
  mkdir(local, { recursive: true, mode: 0o700 }),
  mkdir(tmp, { recursive: true, mode: 0o700 }),
  mkdir(profile, { recursive: true, mode: 0o700 }),
  mkdir(dataHome, { recursive: true, mode: 0o700 }),
  mkdir(secondProject, { recursive: true, mode: 0o700 }),
  mkdir(fakeHostBin, { recursive: true }),
  mkdir(fakePoisonShimDir, { recursive: true })
]);

await writeFile(join(fakeHostBin, 'orca'), '#!/bin/sh\necho REAL_HOST_ORCA_OK\n', { mode: 0o755 });
await writeFile(join(fakePoisonShimDir, 'orca'), '#!/bin/sh\necho POISON_SHIM_RAN\nexit 99\n', { mode: 0o755 });
// Expose only the codex executable itself (never its parent directory) so host `orca` stays isolated.
// If the host `codex` is a `$HOME`-relative wrapper, invoke the real `@openai/codex` entry directly so redirected HOME works.
// Keep app-server state out of the guarded personal `home/.codex` fixture directory so Guardrail 2 verifies Studio never touches it.
const codexTestHome = join(scratch, 'codex-test-home');
await mkdir(codexTestHome, { recursive: true, mode: 0o700 });
const codexLookup = spawnSync('which', ['codex'], { encoding: 'utf8' });
const codexPath = codexLookup.status === 0 ? codexLookup.stdout.trim() : '';
const realCodexJs = join(homedir(), '.npm-global', 'lib', 'node_modules', '@openai', 'codex', 'bin', 'codex.js');
if (codexPath && existsSync(codexPath)) {
  const rawShim = await readFile(codexPath, 'utf8').catch(() => '');
  if (rawShim.startsWith('#!') && rawShim.includes('$HOME') && existsSync(realCodexJs)) {
    await writeFile(
      join(fakeHostBin, 'codex'),
      `#!/bin/sh\nCODEX_HOME="${codexTestHome}" exec "${nodeBin}" "${realCodexJs}" "$@"\n`,
      { mode: 0o755 }
    );
  } else {
    await symlink(codexPath, join(fakeHostBin, 'codex'));
  }
}

const stockOrcaHome = join(home, '.orca');
const stockOrcaConfigLower = join(config, 'orca');
const stockOrcaConfigUpper = join(config, 'Orca');
const stockOrcaCache = join(cache, 'orca');
const stockOrcaData = join(data, 'orca');
const stockLocalOrca = join(local, 'Orca');
const stockTmpDaemon = join(tmp, `.orca-daemon-${uid}`);
const codexHome = join(home, '.codex');
const claudeJson = join(home, '.claude.json');
const claudeSkills = join(home, '.claude', 'skills');
const cursorDir = join(home, '.cursor');
const agentsSkills = join(home, '.agents', 'skills');
const geminiDir = join(home, '.gemini');

const seededFiles = [
  [join(stockOrcaHome, 'keybindings.json'), '{"existingOrcaConfiguration":true}\n'],
  [join(stockOrcaHome, 'orca-runtime.json'), '{"runtimeId":"host-real-orca","authToken":"do-not-touch"}\n'],
  [join(stockOrcaHome, 'orchestration.db'), 'sqlite-sentinel-host-orca'],
  [join(stockOrcaConfigLower, 'theme.toml'), 'name = "HostTheme"\n'],
  [join(stockOrcaConfigUpper, 'keybindings.json'), '{"existingOrcaConfiguration":true}\n'],
  [join(stockOrcaCache, 'appimage', 'marker.txt'), 'host-appimage-cache\n'],
  [join(stockOrcaData, 'codex-accounts', 'acc.json'), '{"account":"host"}\n'],
  [join(stockLocalOrca, 'keybindings.json'), '{"existingOrcaConfiguration":true}\n'],
  [join(stockTmpDaemon, 'terminals', 'host-1.json'), '{"pid":999999,"count":1}\n'],
  [join(codexHome, 'config.toml'), '# Existing Codex preferences\nmodel = "gpt-5"\n'],
  [join(codexHome, 'AGENTS.md'), '# Personal Codex instructions\n'],
  [claudeJson, '{"projects":{},"hasCompletedOnboarding":true}\n'],
  [join(claudeSkills, 's1', 'SKILL.md'), '---\nname: s1\n---\nPersonal skill\n'],
  [join(cursorDir, 'mcp.json'), '{"mcpServers":{}}\n'],
  [join(agentsSkills, 'a1', 'SKILL.md'), '---\nname: a1\n---\nPersonal agent skill\n'],
  [join(geminiDir, 'settings.json'), '{"theme":"default"}\n']
];
for (const [filePath, content] of seededFiles) {
  await mkdir(dirname(filePath), { recursive: true });
  await writeFile(filePath, content);
}

const guardedRoots = [
  stockOrcaHome, stockOrcaConfigLower, stockOrcaConfigUpper, stockOrcaCache,
  stockOrcaData, stockLocalOrca, stockTmpDaemon, codexHome, claudeJson,
  join(home, '.claude'), cursorDir, join(home, '.agents'), geminiDir
];

async function snapshotPath(target, base, map) {
  const info = await lstat(target);
  const rel = relative(base, target);
  if (info.isFile()) {
    const content = await readFile(target);
    map.set(rel, `file:${info.size}:${createHash('sha256').update(content).digest('hex')}`);
    return;
  }
  if (info.isDirectory()) {
    map.set(rel, 'dir');
    for (const name of (await readdir(target)).sort()) {
      await snapshotPath(join(target, name), base, map);
    }
  }
}

async function captureSnapshot() {
  const entries = new Map();
  for (const root of guardedRoots) {
    await snapshotPath(root, scratch, entries);
  }
  return Object.fromEntries([...entries.entries()].sort(([a], [b]) => a.localeCompare(b)));
}

const beforeSnapshot = await captureSnapshot();

// Legacy Studio-internal MCP registry migration fixture.
const oldEngine = join(scratch, 'previous-build', 'dyontop-engine');
const customServer = { id: '643ea941-0dd5-4ef1-a35d-5f399b41e228', name: 'custom', command: process.execPath, args: ['--version'] };
await mkdir(dirname(legacyRegistry), { recursive: true });
await writeFile(legacyRegistry, JSON.stringify({
  servers: [
    {
      name: 'dyontop',
      command: join(oldEngine, 'runtime', 'bin', 'java'),
      args: [
        `-Ddyontop.home=${oldEngine}`, `-Ddyontop.data=${join(profile, 'engine-data')}`,
        '-jar', join(oldEngine, 'workspace-cli.jar'), 'agent', 'mcp', '--project', '.', '--import-dir', '.'
      ]
    },
    customServer
  ]
}));

const outboundRequests = [];
const proxyServer = http.createServer((req, res) => {
  outboundRequests.push(req.url || '');
  res.writeHead(403, { 'Content-Type': 'text/plain' });
  res.end('Blocked by web smoke proxy');
});
proxyServer.on('connect', (req, socket) => {
  outboundRequests.push(`CONNECT ${req.url || ''}`);
  socket.write('HTTP/1.1 403 Forbidden\r\n\r\n');
  socket.destroy();
});
proxyServer.listen(0, '127.0.0.1');
await once(proxyServer, 'listening');
const proxyUrl = `http://127.0.0.1:${proxyServer.address().port}`;

const poisonedEnv = {
  ORCA_USER_DATA_PATH: stockOrcaConfigUpper,
  ORCA_USER_DATA: stockOrcaHome,
  ORCA_E2E_USER_DATA_DIR: join(scratch, 'poison-e2e-ud'),
  ORCA_E2E_HOME_DIR: join(scratch, 'poison-e2e-home'),
  ORCA_DEV_USER_DATA_PATH: join(scratch, 'poison-dev-ud'),
  ORCA_CLI_BIN_DIR: fakePoisonShimDir,
  ORCA_CLI_COMMAND: join(fakePoisonShimDir, 'orca'),
  ORCA_CLI_APP_ROOT: '/opt/Orca',
  ORCA_CLI_CWD: stockOrcaHome,
  ORCA_APP_EXECUTABLE: '/opt/Orca/orca-ide',
  ORCA_CODEX_HOME: join(stockOrcaConfigUpper, 'codex-runtime-home', 'home'),
  ORCA_CLAUDE_AGENT_VIEW_PLUGIN_DIR: join(stockOrcaHome, 'claude-plugin'),
  ORCA_CLAUDE_CONFIG_DIR: join(stockOrcaHome, 'claude-config'),
  CLAUDE_CODE_PLUGIN_DIRS: join(stockOrcaHome, 'claude-plugins'),
  ANTIGRAVITY_APP_DATA_DIR: join(stockOrcaConfigLower, 'agy'),
  ANTIGRAVITY_CONVERSATION_ID: 'poison-conversation-id',
  ORCA_TERMINAL_HANDLE: 'poison-handle',
  ORCA_PANE_KEY: 'poison-pane',
  ORCA_AGENT_SESSION_ID: 'poison-session',
  ORCA_BOT_TOOLS_TOKEN: 'poison-bot-token',
  ORCA_MCP_TOKEN: 'poison-mcp-token',
  ORCA_ENVIRONMENT: 'poison-env',
  ORCA_PAIRING_CODE: 'poison-pairing',
  ORCA_BACKGROUND_LAUNCH: '0',
  ORCA_PLUGIN_INSTALL_STATS: '1',
  ORCA_STARTUP_DIAGNOSTICS: '1',
  ORCA_STARTUP_DIAGNOSTICS_FILE: join(stockOrcaConfigLower, 'poison-diag.log'),
  STABLY_API_KEY: 'poison-stably-key'
};

const basePath = [fakePoisonShimDir, fakeHostBin, '/usr/local/bin', '/usr/bin', '/bin'].join(delimiter);
const env = {
  ...process.env,
  ...poisonedEnv,
  PATH: basePath,
  HOME: home,
  USERPROFILE: home,
  CODEX_HOME: codexHome,
  XDG_CONFIG_HOME: config,
  XDG_CACHE_HOME: cache,
  XDG_DATA_HOME: data,
  XDG_STATE_HOME: state,
  LOCALAPPDATA: local,
  TMPDIR: tmp,
  TEMP: tmp,
  TMP: tmp,
  HTTP_PROXY: proxyUrl,
  HTTPS_PROXY: proxyUrl,
  ALL_PROXY: proxyUrl,
  NO_PROXY: '127.0.0.1,localhost',
  http_proxy: proxyUrl,
  https_proxy: proxyUrl,
  all_proxy: proxyUrl,
  no_proxy: '127.0.0.1,localhost',
  DYONTOP_STUDIO: '1',
  DYONTOP_STUDIO_PROFILE: profile,
  DYONTOP_STUDIO_DATA: dataHome,
  DYONTOP_ENGINE_DIR: engineDir,
  DYONTOP_SHELL_DIR: shellDir
};

const port = await pickFreePort();
const logHandle = await open(serverLog, 'a');
let server;
let browser;

async function cleanupDaemons() {
  const daemonDir = join(profile, 'daemon');
  const names = await readdir(daemonDir).catch(() => []);
  for (const name of names) {
    if (!/^daemon-v\d+\.pid$/.test(name)) continue;
    try {
      const raw = (await readFile(join(daemonDir, name), 'utf8')).trim();
      const pid = /^\d+$/.test(raw) ? Number(raw) : Number(JSON.parse(raw)?.pid);
      if (!Number.isInteger(pid) || pid <= 1) continue;
      const envBytes = await readFile(`/proc/${pid}/environ`, 'utf8').catch(() => '');
      if (envBytes.includes(scratch)) process.kill(pid, 'SIGTERM');
    } catch {}
  }
  const runtimeHash = createHash('sha256').update(daemonDir).digest('hex').slice(0, 12);
  await rm(join(tmp, `.dyontop-daemon-${uid}`, runtimeHash), { recursive: true, force: true }).catch(() => {});
  await rm(join(`/tmp/.dyontop-daemon-${uid}`, runtimeHash), { recursive: true, force: true }).catch(() => {});
}

try {
  server = spawn(
    nodeBin,
    [
      join(orcadDir, 'orcad-server.js'),
      '--bind', '127.0.0.1',
      '--port', String(port),
      '--refuse-public',
      '--web-client-root', webRoot
    ],
    { cwd: orcadDir, env, stdio: ['ignore', logHandle.fd, logHandle.fd] }
  );
  await logHandle.close();

  const deadline = Date.now() + 45000;
  for (;;) {
    assert.ok(server.exitCode === null && server.signalCode === null, 'orcad exited before becoming ready');
    try {
      const res = await fetch(`http://127.0.0.1:${port}/web-index.html`, { signal: AbortSignal.timeout(2000) });
      if (res.status === 200 && existsSync(join(profile, 'orca-runtime.json'))) break;
    } catch {}
    assert.ok(Date.now() < deadline, 'orcad did not become ready in time');
    await delay(250);
  }

  // Verify legacy MCP migration & starter seeding happened in orcad startup.
  assert.ok(existsSync(registry), 'Expected .dyontop/bot-tools.json in isolated profile');
  assert.ok(!existsSync(legacyRegistry), 'Expected legacy .orca/bot-tools.json to be migrated');
  assert.ok(existsSync(join(sampleProject, 'Maintenance graph.zip')), 'Expected starter Maintenance graph.zip');
  const savedServers = JSON.parse(await readFile(registry, 'utf8')).servers;
  assert.equal(savedServers[0].command, join(engineDir, 'runtime', 'bin', 'java'));
  assert.deepEqual(savedServers[1], customServer);

  // Mint bare base64url pairing offer via bundled CLI (never invoking orca://).
  const pairRun = spawnSync(
    nodeBin,
    [join(orcadDir, 'out', 'cli', 'index.js'), 'pair', '--address', `127.0.0.1:${port}`, '--rotate', '--json'],
    { cwd: orcadDir, env, encoding: 'utf8', timeout: 30000 }
  );
  assert.equal(pairRun.status, 0, pairRun.stderr || pairRun.stdout);
  const pairEnvelope = JSON.parse(pairRun.stdout);
  assert.equal(pairEnvelope.ok, true, pairRun.stdout);
  const offer = pairEnvelope.result.pairingUrl;
  assert.ok(offer && !offer.includes('://'), `Expected bare base64url offer, got: ${offer}`);

  const executablePath = findChromiumExecutable();
  browser = await chromium.launch({
    headless: true,
    ...(executablePath ? { executablePath } : {}),
    args: [
      '--no-sandbox',
      '--host-resolver-rules=MAP studio-lan.internal 127.0.0.1',
      `--proxy-server=${proxyUrl}`,
      '--proxy-bypass-list=127.0.0.1;localhost;studio-lan.internal'
    ]
  });
  const baseUrl = `http://studio-lan.internal:${port}/web-index.html`;
  const webUrl = `${baseUrl}#pairing=${encodeURIComponent(offer)}`;
  const context = await browser.newContext({ viewport: { width: 1600, height: 960 } });
  const page = await context.newPage();
  page.setDefaultTimeout(30000);
  await page.goto(webUrl, { waitUntil: 'domcontentloaded' });
  await page.getByRole('button', { name: 'Settings', exact: true }).waitFor({ timeout: 30000 });
  assert.equal(await page.title(), 'Dynamic Ontop Studio');
  const isSecure = await page.evaluate(() => window.isSecureContext);
  assert.equal(isSecure, false, 'Expected non-secure plain-HTTP LAN origin');
  const webMeta = await page.evaluate(() => ({ mode: window.dyontop?.mode, nativeDialogs: window.dyontop?.nativeDialogs }));
  assert.deepEqual(webMeta, { mode: 'web', nativeDialogs: false });

  async function dismissTransientTips(p) {
    for (const label of ['Set up later', 'Skip tour', 'Got it', '稍后设置', '跳过导览', '知道了']) {
      const btn = p.getByRole('button', { name: label, exact: true });
      if (await btn.isVisible({ timeout: 500 }).catch(() => false)) {
        await btn.click().catch(() => {});
      }
    }
    const tipClose = p.getByRole('dialog').filter({ hasText: 'Tip' }).getByRole('button', { name: 'Close', exact: true });
    if (await tipClose.isVisible({ timeout: 500 }).catch(() => false)) {
      await tipClose.click().catch(() => {});
    }
  }

  await page.getByText('Start a chat with Codex', { exact: true }).waitFor({ timeout: 15000 }).catch(() => {});
  await dismissTransientTips(page);

  const bodyText = await page.locator('body').innerText();
  assert.ok(bodyText.includes('Dynamic Ontop Studio'), `Expected Dynamic Ontop Studio empty canvas branding: ${bodyText.slice(0, 400)}`);
  assert.ok(!/\bORCA\b|\bOrca\b/.test(bodyText), `Visible web UI leaked Orca/ORCA copy: ${bodyText.slice(0, 400)}`);

  // Wait for plain-HTTP tweetnacl device key migration to persist before reload/new-tab checks.
  await page.waitForFunction(() => {
    const rawKeys = window.localStorage.getItem('dyontop-studio:web-device-keys');
    const rawEnv = window.localStorage.getItem('orca.web.runtimeEnvironment.v1');
    if (!rawKeys || !rawEnv) return false;
    try {
      const keys = Object.values(JSON.parse(rawKeys));
      const envObj = JSON.parse(rawEnv);
      const hasActive = keys.some(entry => entry && entry.state === 'active' && typeof entry.deviceId === 'string' && entry.deviceId.length > 0);
      const migrated = Array.isArray(envObj?.endpoints) && envObj.endpoints.some(ep => typeof ep?.deviceToken === 'string' && ep.deviceToken.startsWith('migrated:'));
      return hasActive && migrated;
    } catch {
      return false;
    }
  }, { timeout: 20000 });

  // Default agent launches to structured chat so selecting Codex in the + menu opens an empty chat pane.
  await page.evaluate(async () => {
    await window.api.settings.set({ agentDefaultSurface: 'chat' });
  });

  // Navigate to bare URL + full reload, then open a second tab — both must reconnect without #pairing=.
  await page.goto(baseUrl, { waitUntil: 'domcontentloaded' });
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.getByRole('button', { name: 'Settings', exact: true }).waitFor({ timeout: 30000 });
  assert.equal(await page.evaluate(() => window.isSecureContext), false, 'Expected non-secure context after reload');
  await dismissTransientTips(page);

  const page2 = await context.newPage();
  page2.setDefaultTimeout(30000);
  await page2.goto(baseUrl, { waitUntil: 'domcontentloaded' });
  await page2.getByRole('button', { name: 'Settings', exact: true }).waitFor({ timeout: 30000 });
  await page2.close();

  const sampleAdded = await page.evaluate(
    args => window.api.repos.add(args),
    { path: sampleProject, displayName: 'Maintenance example', kind: 'folder' }
  );
  assert.ok(sampleAdded.repo, sampleAdded.error);
  const secondAdded = await page.evaluate(
    args => window.api.repos.add(args),
    { path: secondProject, displayName: 'Second project', kind: 'folder' }
  );
  assert.ok(secondAdded.repo, secondAdded.error);

  await delay(1200);
  await dismissTransientTips(page);

  // Seed a sample structured CSV inside the isolated scratch project to verify real DuckDB SUMMARIZE.
  const csvPath = join(sampleProject, 'pump_telemetry.csv');
  await writeFile(
    csvPath,
    'equipment_id,reading_ts,temperature_c,vibration_mm_s,status\n' +
    'P-17,2026-12-20T08:00:00Z,68.4,2.1,normal\n' +
    'P-17,2026-12-20T09:00:00Z,71.2,2.8,normal\n' +
    'P-22,2026-12-20T09:00:00Z,,4.9,warning\n' +
    'P-22,2026-12-20T10:00:00Z,84.5,6.2,alert\n',
    'utf8'
  );
  const outsideFile = join(scratch, 'outside-secret.csv');
  await writeFile(outsideFile, 'id,val\n1,secret\n', 'utf8');
  await symlink(outsideFile, join(sampleProject, 'outside-link.csv')).catch(() => {});

  const ontologyButton = page.getByRole('button', { name: 'Ontology · Maintenance example', exact: true }).first();
  await ontologyButton.click();
  await dismissTransientTips(page);
  const ontology = page.getByRole('region', { name: 'Maintenance example · Dynamic ontology' });
  await ontology.waitFor({ timeout: 15000 });
  assert.equal(await page.locator('[data-ontology-workbench-tab]').count(), 1, 'Expected single center workbench tab');
  await ontology.locator('[data-data-sources-panel]').waitFor({ timeout: 10000 });
  for (const cat of ['vkg-jdbc', 'structured-file', 'kg-source', 'unstructured-doc']) {
    await ontology.locator(`[data-source-filter="${cat}"]`).waitFor({ timeout: 5000 });
  }

  // Test DuckDB SUMMARIZE profiling on real CSV + TTL RDF stats + PDF anchors.
  await ontology.locator('[data-source-filter="structured-file"]').click();
  await ontology.locator('[data-source-item]', { hasText: 'pump_telemetry.csv' }).first().click();
  await ontology.locator('[data-source-probe-button]').click();
  const duckProfile = ontology.locator('[data-duckdb-profile-panel]');
  await duckProfile.waitFor({ timeout: 30000 });
  const duckText = await duckProfile.innerText();
  assert.ok(duckText.includes('temperature_c'), `Expected temperature_c in DuckDB profile: ${duckText.slice(0, 300)}`);
  assert.ok(duckText.includes('approx_unique'), `Expected approx_unique stats header: ${duckText.slice(0, 300)}`);
  assert.ok(/25(\.0+)?%/.test(duckText), `Expected 25% null_percentage on temperature_c: ${duckText.slice(0, 400)}`);
  assert.ok(duckText.includes('P-17'), `Expected sample rows containing P-17: ${duckText.slice(0, 400)}`);

  await ontology.locator('[data-source-filter="kg-source"]').click();
  await ontology.locator('[data-source-item]', { hasText: 'maintenance.ttl' }).first().click();
  await ontology.locator('[data-source-probe-button]').click();
  await ontology.getByText('Knowledge Graph Summary', { exact: true }).waitFor({ timeout: 30000 });

  await ontology.locator('[data-source-filter="unstructured-doc"]').click();
  await ontology.locator('[data-source-item]', { hasText: 'Site installation.pdf' }).first().click();
  await ontology.locator('[data-source-probe-button]').click();
  await ontology.getByText('Document Corpus Anchors', { exact: true }).waitFor({ timeout: 30000 });

  // Switch to Ontology & SPARQL module and verify legacy graph, ZIP modal, and SPARQL/SQL Plan.
  await ontology.locator('[data-workbench-module="ontology"]').click();
  await ontology.getByText('Pump P-17', { exact: true }).first().waitFor({ timeout: 20000 });
  await ontology.getByLabel('Riverside Plant', { exact: true }).click();
  await ontology.getByRole('heading', { name: 'Riverside Plant', exact: true }).waitFor();

  // Verify Web dialog fallback for "Link workspace ZIP".
  await ontology.getByRole('button', { name: 'Link workspace ZIP' }).click();
  const openModal = page.getByRole('dialog', { name: 'Open a workspace in this project' });
  await openModal.getByRole('button', { name: 'Maintenance.zip', exact: true }).click();
  await openModal.getByRole('button', { name: 'Open workspace', exact: true }).click();
  await openModal.waitFor({ state: 'hidden' });
  await ontology.getByText('Pump P-17', { exact: true }).first().waitFor();

  await ontology.getByRole('button', { name: 'Link workspace ZIP' }).click();
  const openModal2 = page.getByRole('dialog', { name: 'Open a workspace in this project' });
  await openModal2.getByRole('button', { name: 'Maintenance graph.zip', exact: true }).click();
  await openModal2.getByRole('button', { name: 'Open workspace', exact: true }).click();
  await openModal2.waitFor({ state: 'hidden' });
  await ontology.getByText('Pump P-17', { exact: true }).first().waitFor();

  // Verify Web dialog fallback for Import -> Choose source folder inside Pipeline & DataWindow.
  await ontology.locator('[data-workbench-module="pipeline"]').click();
  await ontology.getByRole('button', { name: 'Choose source folder' }).click();
  const importModal = page.getByRole('dialog', { name: 'Choose a source folder' });
  await importModal.getByRole('button', { name: '.', exact: true }).click();
  await importModal.getByRole('button', { name: 'Preview folder', exact: true }).click();
  await importModal.waitFor({ state: 'hidden' });
  await ontology.getByText('maintenance.ttl', { exact: true }).waitFor();

  // Verify SPARQL query + SQL plan.
  await ontology.locator('[data-workbench-module="ontology"]').click();
  await ontology.getByRole('tab', { name: 'SPARQL' }).click();
  await ontology.locator('.monaco-editor').getByText(/SELECT.*\?item.*\?type/).first().waitFor();
  await ontology.getByRole('button', { name: 'Run query' }).click();
  await ontology.getByRole('columnheader', { name: 'item' }).waitFor();
  await ontology.getByRole('button', { name: 'SQL plan' }).click();
  await ontology.getByLabel('Query result').locator('pre').waitFor();

  if (screenshotPath) {
    await ontology.getByRole('tab', { name: 'Objects and Actions' }).click();
    await ontology.getByText('Pump P-17', { exact: true }).first().waitFor();
    await page.screenshot({ path: screenshotPath });
  }

  async function waitVisible(locator, timeout) {
    return locator.waitFor({ state: 'visible', timeout }).then(() => true, () => false);
  }

  async function ensureWorkspaceAndEmptyChat(p, repoId) {
    const overview = p.locator('[data-ontology-sidebar-overview]');
    if (!(await waitVisible(overview, 2000))) {
      const sampleRow = p.locator(`[data-worktree-id*="${repoId}"]`).first();
      await sampleRow.waitFor({ state: 'visible', timeout: 15000 });
      await sampleRow.click();
      await overview.waitFor({ state: 'visible', timeout: 15000 });
    }
    const emptyGuide = p.locator('[data-ontology-empty-guide]');
    if (!(await waitVisible(emptyGuide, 2000))) {
      const existingCodexTab = p.locator('[role="tab"]', { hasText: 'Codex' }).first();
      if (await waitVisible(existingCodexTab, 1500)) {
        await existingCodexTab.click();
      }
    }
    if (!(await waitVisible(emptyGuide, 1500))) {
      const createBtn = p.locator('[data-contextual-tour-target="tab-create-menu"]').first();
      await createBtn.waitFor({ state: 'visible', timeout: 10000 });
      await createBtn.click();
      const menu = p.locator('[role="menu"]').first();
      await menu.waitFor({ state: 'visible', timeout: 10000 });
      await delay(400);
      const menuDump = await menu.innerText().catch(() => '<unreadable>');
      const launchBtn = menu.locator('[data-agent-launch-row] button', { hasText: 'Codex' }).first();
      const codexItem = menu.getByRole('menuitem', { name: /Codex/ }).first();
      const codexText = menu.getByText('Codex', { exact: true }).first();
      if (await waitVisible(launchBtn, 8000)) {
        await launchBtn.click();
      } else if (await waitVisible(codexItem, 2000)) {
        await codexItem.click();
      } else if (await waitVisible(codexText, 2000)) {
        await codexText.click();
      } else {
        throw new Error(`Could not find Codex chat launch option in + menu:\n${menuDump}`);
      }
      await emptyGuide.waitFor({ state: 'visible', timeout: 15000 }).catch(async err => {
        const tabs = await p.locator('[role="tab"]').allInnerTexts().catch(() => []);
        const body = await p.locator('body').innerText().catch(() => '<unreadable>');
        const startCount = await p.getByText(/Start a chat with|开始与/).count().catch(() => -1);
        throw new Error(`${err.message}\nmenuDump=${JSON.stringify(menuDump.slice(0, 600))}\ntabs=${JSON.stringify(tabs)}\nstartCount=${startCount}\nbody=${body.slice(0, 1000)}`);
      });
    }
  }

  // Verify right-sidebar Dynamic Ontology ('ontology') tab, pure-Node overview (zero Java spawn), shared modal, copy fallback, and reload persistence.
  const javaBefore = listStudioJavaPids();
  const sidebarOpenAttr = await page.locator('[data-right-sidebar-open]').count();
  if (sidebarOpenAttr === 0) {
    await page.getByRole('button', { name: 'Toggle right sidebar', exact: true }).click();
  }
  const ontologyTabBtn = page.locator('[data-activity-item-id="ontology"]');
  await ontologyTabBtn.waitFor({ timeout: 10000 });
  await ontologyTabBtn.click();
  const sidebarPanel = page.locator('[data-ontology-sidebar-panel]');
  await sidebarPanel.waitFor({ timeout: 10000 });
  assert.equal(await ontologyTabBtn.getAttribute('aria-current'), 'page', 'Expected ontology sidebar tab active');
  const overviewCard = sidebarPanel.locator('[data-ontology-sidebar-overview]');
  if (!(await overviewCard.isVisible({ timeout: 1500 }).catch(() => false))) {
    // On the initial welcome canvas, no worktree/chat tab is active yet; verify plain-HTTP copy fallback first.
    await sidebarPanel.locator('[data-ontology-sidebar-insert="inspection-overview"]').click();
    await sidebarPanel.locator('[data-ontology-sidebar-feedback="copied-fallback"]').waitFor({ timeout: 5000 });
    // Now select the Maintenance example workspace row.
    const sampleCard = page.locator(`[data-worktree-id*="${sampleAdded.repo.id}"]`).first();
    await sampleCard.waitFor({ timeout: 10000 });
    await sampleCard.click();
  }
  await overviewCard.waitFor({ timeout: 10000 });
  await overviewCard.getByText('Maintenance graph.zip', { exact: true }).first().waitFor({ timeout: 10000 });
  await overviewCard.getByText('maintenance.rq', { exact: true }).first().waitFor({ timeout: 10000 });
  await overviewCard.getByText('maintenance.ttl', { exact: true }).waitFor({ timeout: 10000 });
  await overviewCard.getByText('Site installation.pdf', { exact: true }).first().waitFor({ timeout: 10000 });
  await overviewCard.getByText('Service handover.docx', { exact: true }).first().waitFor({ timeout: 10000 });
  await sidebarPanel.getByRole('button', { name: 'Refresh overview', exact: true }).click();
  await delay(500);
  const javaAfter = listStudioJavaPids();
  assert.deepEqual(javaAfter, javaBefore, `Opening/refreshing ontology sidebar spawned Java process(es): before=${javaBefore.join(',')} after=${javaAfter.join(',')}`);

  // Verify en-US chat empty-state guide (4 cards) + plain-HTTP copy + non-submitting insert + composer drawer inside Maintenance example.
  if (codexPath) {
    await ensureWorkspaceAndEmptyChat(page, sampleAdded.repo.id);
    await page.getByText('Start a chat with Codex', { exact: true }).waitFor({ timeout: 15000 });
    const emptyGuide = page.locator('[data-ontology-empty-guide]');
    await emptyGuide.waitFor({ state: 'visible', timeout: 15000 });
    const cardCount = await emptyGuide.locator('[data-ontology-guide-card]').count();
    assert.equal(cardCount, 4, `Expected 4 empty-state Dynamic Ontology guide cards, got ${cardCount}`);
    const copyBtn = emptyGuide.locator('[data-ontology-guide-copy="inspection-overview"]');
    await copyBtn.click();
    await copyBtn.getByText('Copied', { exact: true }).waitFor({ timeout: 5000 });
    await emptyGuide.locator('[data-ontology-guide-insert="inspection-overview"]').click();
    const promptEditor = page.locator('[data-native-chat-prompt-editor="true"]').first();
    await promptEditor.waitFor({ timeout: 5000 });
    const draftAfterInsert = await promptEditor.innerText();
    assert.ok(draftAfterInsert.includes('dyontop workspace tools'), `Expected preset prompt inserted into draft, got: ${draftAfterInsert.slice(0, 160)}`);
    await page.locator('[data-ontology-composer-prompts-trigger]').first().click();
    const drawer = page.locator('[data-ontology-composer-prompts-drawer]').first();
    await drawer.waitFor({ timeout: 5000 });
    assert.equal(await drawer.locator('[data-ontology-drawer-insert]').count(), 8, 'Expected 8 presets in composer drawer');
    await drawer.locator('[data-ontology-drawer-insert="sparql-plan"]').click();
    await drawer.waitFor({ state: 'hidden', timeout: 5000 });
    const draftAfterDrawer = await promptEditor.innerText();
    assert.ok(draftAfterDrawer.includes('SQL reformulation plan'), `Expected drawer prompt appended into draft, got: ${draftAfterDrawer.slice(0, 200)}`);
    await promptEditor.click();
    await page.keyboard.press('Control+A');
    await page.keyboard.press('Backspace');
  }

  // Verify cross-pane insert from right sidebar (inserts into active chat or falls back to copy when no chat tab is open).
  await sidebarPanel.locator('[data-ontology-sidebar-insert="inspection-overview"]').click();
  const sidebarFeedback = sidebarPanel.locator('[data-ontology-sidebar-feedback]').first();
  await sidebarFeedback.waitFor({ timeout: 5000 });
  const feedbackKind = await sidebarFeedback.getAttribute('data-ontology-sidebar-feedback');
  assert.ok(feedbackKind === 'inserted' || feedbackKind === 'copied-fallback', `Unexpected sidebar insert feedback: ${feedbackKind}`);
  const enEditorAfterSidebar = page.locator('[data-native-chat-prompt-editor="true"]').first();
  if (await waitVisible(enEditorAfterSidebar, 1500)) {
    await enEditorAfterSidebar.click();
    await page.keyboard.press('Control+A');
    await page.keyboard.press('Backspace');
  }

  // Verify shared single-instance center workbench tab from right sidebar & quick tab routing.
  await sidebarPanel.getByRole('button', { name: 'Open Dynamic Ontology Workbench', exact: true }).click();
  const wbRegion = page.getByRole('region', { name: 'Maintenance example · Dynamic ontology' });
  await wbRegion.waitFor({ timeout: 10000 });
  assert.equal(await page.locator('[data-ontology-workbench-tab]').count(), 1, 'Expected exactly one singleton ontology workbench center tab');

  await sidebarPanel.locator('[data-ontology-quick-tab="query"]').click();
  await wbRegion.locator('[data-workbench-module="ontology"][aria-pressed="true"]').waitFor({ timeout: 10000 });
  await wbRegion.getByRole('tab', { name: 'SPARQL', selected: true }).waitFor({ timeout: 10000 });

  // Verify reload persistence keeps BOTH right sidebar on 'ontology' AND the center workbench tab persisted on orcad!
  await delay(800);
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.getByRole('button', { name: 'Settings', exact: true }).waitFor({ timeout: 30000 });
  await dismissTransientTips(page);
  await page.locator('[data-activity-item-id="ontology"][aria-current="page"]').waitFor({ timeout: 15000 });
  await page.locator('[data-ontology-sidebar-panel]').waitFor({ timeout: 15000 });
  if (!(await waitVisible(page.locator('[data-ontology-workbench-tab]').first(), 3000))) {
    const sampleRow = page.locator(`[data-worktree-id*="${sampleAdded.repo.id}"]`).first();
    await sampleRow.waitFor({ state: 'visible', timeout: 15000 });
    await sampleRow.click();
  }
  await page.locator('[data-ontology-workbench-tab]').first().waitFor({ timeout: 15000 });
  const reloadedText = await page.locator('body').innerText();
  assert.ok(!/\bORCA\b|\bOrca\b/.test(reloadedText), `Reloaded web UI leaked Orca/ORCA copy: ${reloadedText.slice(0, 400)}`);

  // Verify zh-CN + Light/Dark modes and optionally capture visual verification screenshots.
  await page.evaluate(async () => {
    await window.api.settings.set({ uiLanguage: 'zh', theme: 'light', agentDefaultSurface: 'chat' });
  });
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.getByRole('button', { name: '设置', exact: true }).waitFor({ timeout: 30000 });
  await page.waitForFunction(() => document.documentElement.lang.startsWith('zh') && !document.documentElement.classList.contains('dark'), { timeout: 15000 });
  await dismissTransientTips(page);
  await page.locator('[data-activity-item-id="ontology"][aria-current="page"]').waitFor({ timeout: 15000 });
  await page.locator('[data-ontology-sidebar-panel]').waitFor({ timeout: 15000 });

  // Reload persistence keeps the active workspace & center workbench tab across language/theme reload.
  if (await waitVisible(page.locator('[data-ontology-sidebar-panel]').getByText('未选中本地项目', { exact: true }), 2000)) {
    await page.locator('[data-ontology-sidebar-insert="inspection-overview"]').click();
    await page.locator('[data-ontology-sidebar-feedback="copied-fallback"]').waitFor({ timeout: 5000 });
  } else {
    await page.locator('[data-ontology-workbench-tab]').first().waitFor({ timeout: 10000 });
  }

  // Activate Maintenance example workspace and an empty Codex chat tab.
  await ensureWorkspaceAndEmptyChat(page, sampleAdded.repo.id);
  await page.locator('[data-ontology-sidebar-panel]').getByText('打开动态本体工作台', { exact: true }).waitFor({ timeout: 15000 });
  await page.locator('[data-ontology-sidebar-overview]').getByText('Maintenance graph.zip', { exact: true }).first().waitFor({ timeout: 10000 });
  await page.locator('[data-ontology-sidebar-overview]').getByText('maintenance.rq', { exact: true }).first().waitFor({ timeout: 10000 });
  assert.equal(await page.locator('[data-ontology-empty-guide] [data-ontology-guide-card]').count(), 4, 'Expected 4 zh-CN empty-state guide cards');
  await page.locator('[data-ontology-empty-guide]').getByText('本体模型与映射检视', { exact: true }).waitFor({ timeout: 10000 });
  await page.locator('[data-ontology-composer-prompts-trigger]').first().getByText('动态本体提示', { exact: true }).waitFor({ timeout: 10000 });
  const zhLightText = await page.locator('body').innerText();
  assert.ok(!/\bORCA\b|\bOrca\b/.test(zhLightText), `zh-CN light UI leaked Orca/ORCA copy: ${zhLightText.slice(0, 400)}`);
  if (guideScreenshots) {
    await delay(400);
    await page.screenshot({ path: guideZhLightPath });
    console.log(`[guide-shot] zh-light emptyGuideVisible=${await page.locator('[data-ontology-empty-guide]').isVisible().catch(() => false)}`);
  }

  // Verify cross-pane insert populates the active chat draft, then clear it so the @ContextCapsule split shot stays clean.
  await page.locator('[data-ontology-sidebar-insert="inspection-overview"]').click();
  await page.locator('[data-ontology-sidebar-feedback="inserted"]').waitFor({ timeout: 5000 });
  const zhEditor = page.locator('[data-native-chat-prompt-editor="true"]').first();
  const zhInsertedDraft = await zhEditor.innerText();
  assert.ok(zhInsertedDraft.includes('请调用当前项目的 dyontop 工作区工具'), `Expected zh-CN cross-pane insert text, got: ${zhInsertedDraft.slice(0, 200)}`);
  await zhEditor.click();
  await page.keyboard.press('Control+A');
  await page.keyboard.press('Backspace');

  // Activate Maintenance example workspace and verify the persisted center workbench tab survives reload.
  if (!(await waitVisible(page.locator('[data-ontology-workbench-tab]').first(), 2000))) {
    const sampleRow = page.locator(`[data-worktree-id*="${sampleAdded.repo.id}"]`).first();
    await sampleRow.waitFor({ state: 'visible', timeout: 15000 });
    await sampleRow.click();
  }
  // Re-surface the singleton center workbench tab (even if Codex chat was just focused) and verify side-by-side split-pane AI Agent pairing + @ContextCapsule draft injection in zh-CN Light mode.
  await page.locator('[data-ontology-sidebar-panel]').getByRole('button', { name: '打开动态本体工作台', exact: true }).click();
  const zhWb = page.locator('[data-ontology-workbench-tab]').first();
  await zhWb.waitFor({ state: 'visible', timeout: 15000 });
  assert.equal(await page.locator('[data-ontology-workbench-tab]').count(), 1, 'Expected singleton ontology workbench tab in zh-CN mode');
  await zhWb.locator('[data-workbench-module="sources"]').click();
  await zhWb.locator('[data-source-filter="all"]').click();
  await zhWb.locator('[data-source-item]', { hasText: 'pump_telemetry.csv' }).first().click();
  await zhWb.locator('[data-source-agent-action="structure"]').click();
  await delay(600);
  const capsuleDraft = await page.locator('[data-native-chat-prompt-editor="true"]').first().innerText().catch(() => '');
  assert.ok(capsuleDraft.includes('@ContextCapsule[dyontop v1]'), `Expected @ContextCapsule[dyontop v1] in side-by-side Agent draft, got: ${capsuleDraft.slice(0, 300)}`);
  assert.equal(await zhWb.isVisible(), true, 'Workbench must remain visible on the left when Agent chat opens side-by-side');
  const zhLightSplitText = await page.locator('body').innerText();
  assert.ok(!/\bORCA\b|\bOrca\b/.test(zhLightSplitText), `zh-CN split UI leaked Orca/ORCA copy: ${zhLightSplitText.slice(0, 400)}`);
  if (p1Screenshots) {
    await delay(400);
    await page.screenshot({ path: p1SplitZhLightPath });
    console.log(`[p1-shot] saved ${p1SplitZhLightPath}`);
  }

  // Phase 2 E2E (zh-CN Light): dual-track @xyflow/react DAG + 4-buffer Semantic DataWindow + inline edit/re-pipe + @ContextCapsule diagnostic handoff.
  await zhWb.locator('[data-workbench-module="pipeline"]').click();
  await zhWb.locator('[data-pipeline-builder]').waitFor({ timeout: 15000 });
  await zhWb.locator('[data-pipeline-node]').first().waitFor({ timeout: 15000 });
  const dagNodeCount = await zhWb.locator('[data-pipeline-node]').count();
  assert.ok(dagNodeCount >= 5, `Expected multi-node dual-track DAG (>=5 nodes), got ${dagNodeCount}`);
  await zhWb.locator('[data-pipeline-run-preview]').click();
  await zhWb.locator('[data-pipeline-ontop-badge="validated"]').waitFor({ timeout: 45000 });
  await zhWb.locator('[data-dw-panel="errorReview"]').waitFor({ timeout: 15000 });
  const initialPrimaryCount = Number((await zhWb.locator('[data-dw-count="primary"]').innerText()).trim());
  const initialErrCount = Number((await zhWb.locator('[data-dw-count="errorReview"]').innerText()).trim());
  const initialFilterCount = Number((await zhWb.locator('[data-dw-count="filtered"]').innerText()).trim());
  assert.equal(initialPrimaryCount, 2, `Expected 2 initial Primary rows (P-17), got ${initialPrimaryCount}`);
  assert.ok(initialErrCount >= 1, `Expected >=1 Error/Review row, got ${initialErrCount}`);
  assert.equal(initialFilterCount, 1, `Expected 1 Filtered row (P-22 alert), got ${initialFilterCount}`);

  // Clear previous chat draft so the datawindow-diagnostic capsule shot is crisp.
  const clearBeforeP2 = page.locator('[data-native-chat-prompt-editor="true"]').first();
  if (await waitVisible(clearBeforeP2, 2000)) {
    await clearBeforeP2.click();
    await page.keyboard.press('Control+A');
    await page.keyboard.press('Backspace');
  }
  await zhWb.locator('[data-dw-agent-diagnose]').click();
  await delay(600);
  const diagDraft = await page.locator('[data-native-chat-prompt-editor="true"]').first().innerText().catch(() => '');
  assert.ok(diagDraft.includes('@ContextCapsule[dyontop v1]') && diagDraft.includes('datawindow-diagnostic'),
    `Expected datawindow-diagnostic @ContextCapsule in Agent draft, got: ${diagDraft.slice(0, 400)}`);
  assert.equal(await zhWb.isVisible(), true, 'Workbench must stay visible beside Agent chat');
  const p2ZhText = await page.locator('body').innerText();
  assert.ok(!/\bORCA\b|\bOrca\b/.test(p2ZhText), `Phase 2 zh-CN UI leaked Orca/ORCA copy: ${p2ZhText.slice(0, 400)}`);
  if (p2Screenshots) {
    await delay(400);
    await page.screenshot({ path: p2ZhLightPath });
    console.log(`[p2-shot] saved ${p2ZhLightPath}`);
  }

  // Verify Filter buffer shows excluded P-22 alert row.
  await zhWb.locator('[data-dw-tab="filtered"]').click();
  await zhWb.locator('[data-dw-panel="filtered"]').getByText(/P-22.*alert|alert.*P-22/).first().waitFor({ timeout: 5000 });

  // Inline edit offending P-22 temperature_c -> 76.5 and re-validate into Primary!
  await zhWb.locator('[data-dw-tab="errorReview"]').click();
  const tempErrCard = zhWb.locator('[data-dw-error-row]').filter({ has: page.locator('[data-dw-inline-input="temperature_c"]') }).first();
  await tempErrCard.waitFor({ timeout: 10000 });
  await tempErrCard.locator('[data-dw-inline-input="temperature_c"]').fill('76.5');
  await tempErrCard.locator('[data-dw-accept-row]').click();
  await page.waitForFunction(
    () => {
      const el = document.querySelector('[data-dw-count="primary"]');
      return el && el.textContent && el.textContent.trim() === '3';
    },
    { timeout: 45000 }
  );
  assert.ok(existsSync(join(sampleProject, '.dyontop', 'pipelines', 'starter-dual-track.overrides.json')),
    'Expected .dyontop/pipelines/starter-dual-track.overrides.json to persist on disk');

  // Compile & Apply -> writes lenses.json and verifies live Ontop SPARQL query!
  await zhWb.locator('[data-pipeline-materialize]').click();
  const lensDiskFile = join(sampleProject, 'lenses.json');
  const matDeadline = Date.now() + 45000;
  while (!existsSync(lensDiskFile) && Date.now() < matDeadline) await delay(250);
  assert.ok(existsSync(lensDiskFile), 'Expected lenses.json written by Compile & Apply');
  const lensDiskText = await readFile(lensDiskFile, 'utf8');
  const lensDiskJson = JSON.parse(lensDiskText);
  assert.ok(
    Array.isArray(lensDiskJson.relations) &&
      lensDiskJson.relations.some(r => r.type === 'BasicLens' && r.uniqueConstraints?.added?.some(uc => uc.isPrimaryKey === false)),
    `Unexpected lenses.json output: ${lensDiskText.slice(0, 400)}`
  );
  const matCheck = await page.evaluate(async pid => {
    const materialize = await window.dyontop.ontology('pipeline-materialize', { projectId: pid, pipelineId: 'starter-dual-track' });
    const maintQuery = await window.dyontop.ontology('query', {
      projectId: pid,
      query: 'SELECT ?item ?type WHERE { ?item a ?type } LIMIT 10'
    });
    return { materialize, maintQuery };
  }, sampleAdded.repo.id);
  console.log(`[p2-materialize] ok=${matCheck.materialize.ok} ontopValidated=${matCheck.materialize.ontopValidated} ontopTripleCount=${matCheck.materialize.ontopTripleCount} manifestLensesBound=${matCheck.materialize.manifestLensesBound} maintQueryOk=${matCheck.maintQuery.ok}`);
  assert.equal(matCheck.materialize.ok, true, `pipeline-materialize failed: ${JSON.stringify(matCheck.materialize)}`);
  assert.equal(matCheck.materialize.ontopValidated, true, `Expected ontopValidated=true: ${JSON.stringify(matCheck.materialize)}`);
  assert.ok(matCheck.materialize.ontopTripleCount >= 12,
    `Expected ontopTripleCount >= 12 from real Ontop SPARQL query over compiled lenses.json, got ${matCheck.materialize.ontopTripleCount}`);
  assert.equal(matCheck.maintQuery.ok, true,
    `Expected Maintenance example query to remain healthy after pipeline-materialize: ${JSON.stringify(matCheck.maintQuery).slice(0, 300)}`);

  // Phase 3 E2E (zh-CN Light): read-only 2D TBox (zero write), N-ary reified relation draft, Validate, @ContextCapsule handoff.
  await zhWb.locator('[data-workbench-module="ontology"]').click();
  await zhWb.locator('[data-ontology-subtab="modeler"]').click();
  await zhWb.locator('[data-tbox-canvas]').waitFor({ timeout: 20000 });
  await delay(600);
  assert.equal(existsSync(join(sampleProject, '.dyontop', 'modeler')), false,
    'Read-only 2D TBox load must not create .dyontop/modeler directory');
  await zhWb.locator('[data-modeler-add-reified]').click();
  const p3CreateDialog = page.locator('[data-modeler-create-dialog]');
  await p3CreateDialog.waitFor({ timeout: 5000 });
  await p3CreateDialog.locator('[data-modeler-create-label]').fill('ServiceOrderLink');
  await p3CreateDialog.locator('[data-modeler-create-submit]').click();
  await zhWb.locator('[data-tbox-kind="REIFIED_RELATION_CLASS"]').first().waitFor({ timeout: 20000 });
  assert.equal(existsSync(join(sampleProject, '.dyontop', 'modeler', 'session.json')), true,
    'Expected staged draft session.json after creating N-ary relation');
  await zhWb.locator('[data-modeler-validate]').click();
  await zhWb.locator('[data-modeler-status-bar]').getByText(/校验通过|发现/).first().waitFor({ timeout: 45000 });
  const clearBeforeP3 = page.locator('[data-native-chat-prompt-editor="true"]').first();
  if (await waitVisible(clearBeforeP3, 2000)) {
    await clearBeforeP3.click();
    await page.keyboard.press('Control+A');
    await page.keyboard.press('Backspace');
  }
  await zhWb.locator('[data-modeler-agent="evolve"]').click();
  await delay(600);
  const p3CapsuleDraft = await page.locator('[data-native-chat-prompt-editor="true"]').first().innerText().catch(() => '');
  assert.ok(p3CapsuleDraft.includes('@ContextCapsule[dyontop v1]') && p3CapsuleDraft.includes('ontology-model'),
    `Expected ontology-model @ContextCapsule in side-by-side Agent draft, got: ${p3CapsuleDraft.slice(0, 400)}`);
  const p3ZhText = await page.locator('body').innerText();
  assert.ok(!/\bORCA\b|\bOrca\b/.test(p3ZhText), `Phase 3 zh-CN light UI leaked Orca/ORCA copy: ${p3ZhText.slice(0, 400)}`);
  if (p3Screenshots) {
    await delay(500);
    await page.screenshot({ path: p3ZhLightPath });
    console.log(`[p3-shot] saved ${p3ZhLightPath}`);
  }

  // Phase 4 E2E (zh-CN Light): read-only actions module preserves <RuntimePanel /> with zero write,
  // starter draft stages KEY_AND_MODIFIED_ORIGINALS matrix, runs 5-case DuckDB rollback suite, @ContextCapsule handoff.
  await zhWb.locator('[data-workbench-module="actions"]').click();
  await zhWb.locator('[data-actions-functions-pane]').waitFor({ timeout: 15000 });
  await zhWb.getByRole('button', { name: '启动 SPARQL 服务', exact: true }).waitFor({ state: 'visible', timeout: 15000 });
  assert.equal(existsSync(join(sampleProject, '.dyontop', 'actions')), false,
    'Read-only Actions & Functions browse must not create .dyontop/actions');
  await zhWb.locator('[data-actions-load-starter]').click();
  await zhWb.locator('[data-action-update-matrix]').waitFor({ timeout: 30000 });
  assert.equal(existsSync(join(sampleProject, '.dyontop', 'actions', 'session.json')), true,
    'Expected staged draft session.json in .dyontop/actions after loading starter draft');
  const p4SqlText = await zhWb.locator('[data-action-sql-preview]').innerText();
  assert.ok(p4SqlText.includes('IS NOT DISTINCT FROM'),
    `Expected ANSI NULL-safe IS NOT DISTINCT FROM predicate in SQL preview: ${p4SqlText}`);
  await zhWb.locator('[data-actions-run-suite]').click();
  await zhWb.locator('[data-suite-all-passed="true"]').waitFor({ timeout: 60000 });
  const p4SuiteText = await zhWb.locator('[data-action-suite-table]').innerText();
  assert.ok(p4SuiteText.includes('5 / 5 PASS'), `Expected 5 / 5 PASS in DuckDB boundary suite: ${p4SuiteText.slice(0, 400)}`);
  assert.ok(p4SuiteText.includes('temperature_c') && p4SuiteText.includes('status'),
    `Expected conflict columns temperature_c & status in suite diagnostics: ${p4SuiteText.slice(0, 500)}`);
  const clearBeforeP4 = page.locator('[data-native-chat-prompt-editor="true"]').first();
  if (await waitVisible(clearBeforeP4, 2000)) {
    await clearBeforeP4.click();
    await page.keyboard.press('Control+A');
    await page.keyboard.press('Backspace');
  }
  await zhWb.locator('[data-actions-agent="diagnose"]').click();
  await delay(600);
  const p4CapsuleDraft = await page.locator('[data-native-chat-prompt-editor="true"]').first().innerText().catch(() => '');
  assert.ok(p4CapsuleDraft.includes('@ContextCapsule[dyontop v1]') && p4CapsuleDraft.includes('action-contract'),
    `Expected action-contract @ContextCapsule in side-by-side Agent draft, got: ${p4CapsuleDraft.slice(0, 400)}`);
  const p4ZhText = await page.locator('body').innerText();
  assert.ok(!/\bORCA\b|\bOrca\b/.test(p4ZhText), `Phase 4 zh-CN light UI leaked Orca/ORCA copy: ${p4ZhText.slice(0, 400)}`);
  if (p4Screenshots) {
    await zhWb.locator('[data-action-update-matrix]').scrollIntoViewIfNeeded();
    await delay(400);
    await page.screenshot({ path: p4ZhLightPath });
    console.log(`[p4-shot] saved ${p4ZhLightPath}`);
  }

  await page.evaluate(async () => {
    await window.api.settings.set({ uiLanguage: 'zh', theme: 'dark', agentDefaultSurface: 'chat' });
  });
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.getByRole('button', { name: '设置', exact: true }).waitFor({ timeout: 30000 });
  await page.waitForFunction(() => document.documentElement.lang.startsWith('zh') && document.documentElement.classList.contains('dark'), { timeout: 15000 });
  await dismissTransientTips(page);
  if (!(await waitVisible(page.locator('[data-ontology-workbench-tab]').first(), 2000))) {
    const sampleRow = page.locator(`[data-worktree-id*="${sampleAdded.repo.id}"]`).first();
    await sampleRow.waitFor({ state: 'visible', timeout: 15000 });
    await sampleRow.click();
  }
  const darkWb = page.locator('[data-ontology-workbench-tab]').first();
  await darkWb.waitFor({ timeout: 15000 });
  await darkWb.locator('[data-workbench-module="sources"]').click();
  await darkWb.locator('[data-source-filter="structured-file"]').click();
  await darkWb.locator('[data-source-item]', { hasText: 'pump_telemetry.csv' }).first().click();
  await darkWb.locator('[data-source-probe-button]').click();
  await darkWb.locator('[data-duckdb-profile-panel]').waitFor({ timeout: 30000 });
  const zhDarkText = await page.locator('body').innerText();
  assert.ok(!/\bORCA\b|\bOrca\b/.test(zhDarkText), `zh-CN dark UI leaked Orca/ORCA copy: ${zhDarkText.slice(0, 400)}`);
  if (p1Screenshots) {
    await delay(400);
    await page.screenshot({ path: p1DuckDbDarkPath });
    console.log(`[p1-shot] saved ${p1DuckDbDarkPath}`);
  }
  if (guideScreenshots) {
    await delay(400);
    await page.screenshot({ path: guideDarkPath });
  }

  // Phase 2 Dark mode persistence + Primary quality bars + Monaco DiffEditor verification.
  await darkWb.locator('[data-workbench-module="pipeline"]').click();
  await darkWb.locator('[data-pipeline-builder]').waitFor({ timeout: 15000 });
  await darkWb.locator('[data-pipeline-run-preview]').click();
  await darkWb.locator('[data-pipeline-ontop-badge="validated"]').waitFor({ timeout: 45000 });
  await darkWb.locator('[data-dw-tab="primary"]').click();
  await darkWb.locator('[data-dw-panel="primary"]').waitFor({ timeout: 10000 });
  assert.equal((await darkWb.locator('[data-dw-count="primary"]').innerText()).trim(), '3',
    'Expected human override to persist across reload and keep Primary count at 3');
  await darkWb.locator('[data-dw-panel="primary"]').getByText('HumanModified', { exact: true }).first().waitFor({ timeout: 5000 });
  await darkWb.locator('[data-dw-quality-bar="temperature_c"]').waitFor({ timeout: 5000 });
  await darkWb.locator('[data-pipeline-open-diff]').click();
  await page.locator('.monaco-diff-editor').first().waitFor({ timeout: 15000 });
  const p2DarkText = await page.locator('body').innerText();
  assert.ok(!/\bORCA\b|\bOrca\b/.test(p2DarkText), `Phase 2 dark UI leaked Orca/ORCA copy: ${p2DarkText.slice(0, 400)}`);
  if (p2Screenshots) {
    await delay(500);
    await page.screenshot({ path: p2DarkPath });
    console.log(`[p2-shot] saved ${p2DarkPath}`);
  }
  await page.getByRole('button', { name: '关闭', exact: true }).first().click();

  // Phase 3 Dark mode: Monaco DiffEditor preserving # comments & @prefix, then clean Discard + Second project CAS Publish.
  await darkWb.locator('[data-workbench-module="ontology"]').click();
  await darkWb.locator('[data-ontology-subtab="modeler"]').click();
  await darkWb.locator('[data-tbox-canvas]').waitFor({ timeout: 20000 });
  await darkWb.locator('[data-modeler-open-diff]').click();
  const p3DiffDialog = page.locator('[data-modeler-diff-drawer]');
  await p3DiffDialog.waitFor({ timeout: 15000 });
  await p3DiffDialog.locator('.monaco-diff-editor').first().waitFor({ timeout: 15000 });
  await delay(500);
  const p3DarkText = await page.locator('body').innerText();
  assert.ok(!/\bORCA\b|\bOrca\b/.test(p3DarkText), `Phase 3 zh-CN dark UI leaked Orca/ORCA copy: ${p3DarkText.slice(0, 400)}`);
  if (p3Screenshots) {
    await page.screenshot({ path: p3DarkPath });
    console.log(`[p3-shot] saved ${p3DarkPath}`);
  }
  await p3DiffDialog.getByRole('button', { name: '关闭', exact: true }).first().click();
  await darkWb.locator('[data-modeler-discard]').click();
  await darkWb.locator('[data-modeler-status-bar]').getByText(/只读基线/).first().waitFor({ timeout: 15000 });
  assert.equal(existsSync(join(sampleProject, '.dyontop', 'modeler')), false,
    'Discard must cleanly remove .dyontop/modeler');

  // Phase 4 Dark mode: Ontology Function trial evaluation + SQL CASE WHEN / SPARQL BIND pushdown + Monaco DiffEditor + clean Discard.
  await darkWb.locator('[data-workbench-module="actions"]').click();
  await darkWb.locator('[data-actions-functions-pane]').waitFor({ timeout: 15000 });
  await darkWb.locator('[data-actions-fn-item="thermal_risk_score"]').click();
  await darkWb.locator('[data-function-run-eval]').click();
  await darkWb.locator('[data-function-eval-panel]').getByText(/CASE WHEN/).first().waitFor({ timeout: 30000 });
  const evalPanelText = await darkWb.locator('[data-function-eval-panel]').innerText();
  assert.ok(evalPanelText.includes('CASE WHEN') && evalPanelText.includes('BIND('),
    `Expected SQL CASE WHEN and SPARQL BIND( pushdown preview, got: ${evalPanelText.slice(0, 400)}`);
  await darkWb.locator('[data-actions-open-diff]').click();
  const p4DiffDialog = page.locator('[data-actions-diff-drawer]');
  await p4DiffDialog.waitFor({ timeout: 15000 });
  await p4DiffDialog.locator('.monaco-diff-editor').first().waitFor({ timeout: 15000 });
  await delay(500);
  const p4DarkText = await page.locator('body').innerText();
  assert.ok(!/\bORCA\b|\bOrca\b/.test(p4DarkText), `Phase 4 zh-CN dark UI leaked Orca/ORCA copy: ${p4DarkText.slice(0, 400)}`);
  if (p4Screenshots) {
    await page.screenshot({ path: p4DarkPath });
    console.log(`[p4-shot] saved ${p4DarkPath}`);
  }
  await p4DiffDialog.getByRole('button', { name: '关闭', exact: true }).first().click();
  await darkWb.locator('[data-actions-discard]').click();
  await darkWb.locator('[data-actions-status-badge]').getByText(/只读基线/).first().waitFor({ timeout: 15000 });
  assert.equal(existsSync(join(sampleProject, '.dyontop', 'actions')), false,
    'Discard must cleanly remove .dyontop/actions');

  // Verify real CAS Publish + reload persistence on isolated secondProject.
  const p3PubCheck = await page.evaluate(async pid => {
    const applied = await window.dyontop.ontology('modeler-apply-ops', {
      projectId: pid,
      ops: [{
        op: 'UPSERT_CLASS',
        iri: 'https://example.org/p3/Turbine',
        nodeKind: 'ENTITY_CLASS',
        label: 'Turbine'
      }]
    });
    if (!applied.ok) return { step: 'apply', applied };
    const validated = await window.dyontop.ontology('modeler-validate', { projectId: pid });
    if (!validated.ok || !validated.valid) return { step: 'validate', validated };
    const published = await window.dyontop.ontology('modeler-publish', {
      projectId: pid,
      expectedDraftRevision: applied.draftRevision,
      expectedBaseDigests: applied.baseDigests
    });
    const afterScene = await window.dyontop.ontology('modeler-scene', { projectId: pid });
    return { step: 'done', published, afterScene };
  }, secondAdded.repo.id);
  assert.equal(p3PubCheck.step, 'done', `Phase 3 CAS publish failed: ${JSON.stringify(p3PubCheck).slice(0, 400)}`);
  assert.equal(p3PubCheck.published.ok, true, `Phase 3 publish failed: ${JSON.stringify(p3PubCheck.published)}`);
  assert.equal(p3PubCheck.afterScene.hasDraft, false, 'Expected hasDraft=false after CAS publish');
  assert.ok(p3PubCheck.afterScene.nodes.some(n => n.iri === 'https://example.org/p3/Turbine'),
    'Expected published Turbine class in reloaded TBox scene');
  assert.ok(existsSync(join(secondProject, 'ontology', 'model.ttl')), 'Expected ontology/model.ttl on disk after unbound publish');

  // Verify real Phase 4 CAS Publish + reload persistence on isolated secondProject.
  const p4PubCheck = await page.evaluate(async pid => {
    const starter = await window.dyontop.ontology('actions-load-starter', { projectId: pid });
    if (!starter.ok) return { step: 'starter', starter };
    const suite = await window.dyontop.ontology('actions-run-suite', { projectId: pid });
    if (!suite.ok || !suite.allPassed) return { step: 'suite', suite };
    const published = await window.dyontop.ontology('actions-publish', {
      projectId: pid,
      expectedDraftRevision: starter.draftRevision,
      expectedBaseDigests: starter.baseDigests
    });
    const afterScene = await window.dyontop.ontology('actions-scene', { projectId: pid });
    return { step: 'done', published, afterScene };
  }, secondAdded.repo.id);
  assert.equal(p4PubCheck.step, 'done', `Phase 4 CAS publish failed: ${JSON.stringify(p4PubCheck).slice(0, 500)}`);
  assert.equal(p4PubCheck.published.ok, true, `Phase 4 publish failed: ${JSON.stringify(p4PubCheck.published)}`);
  assert.equal(p4PubCheck.afterScene.hasDraft, false, 'Expected hasDraft=false after Phase 4 CAS publish');
  assert.ok(p4PubCheck.afterScene.functions.length >= 2, 'Expected >=2 published ontology functions after reload');
  assert.ok(p4PubCheck.afterScene.actions.length >= 1, 'Expected >=1 published action contract after reload');
  assert.ok(existsSync(join(secondProject, 'ontology', 'functions.json')), 'Expected ontology/functions.json on disk');
  assert.ok(existsSync(join(secondProject, 'ontology', 'actions.ttl')), 'Expected ontology/actions.ttl on disk');
  assert.ok(existsSync(join(secondProject, 'ontology', 'writes.yaml')), 'Expected ontology/writes.yaml on disk');

  // Phase 5 E2E: Human No-Code Visual Editors, Chunked E2EE Upload, Atomic save-role-file,
  // FlattenLens & Track B facts.nq, OBDA ObjectProperty preservation, Real Visual Action & DuckDB Seed Grid.
  const p5RpcChecks = await page.evaluate(async pid => {
    // 5.1 Multi-chunk upload (>300 KiB CSV split into 256 KiB binary chunks) + flatten_items.csv + FILE_EXISTS + .html/.svg reject
    const row = 'id,label,val\n';
    const body = 'P-1,Alpha,10\n'.repeat(24000); // ~312 KiB
    const raw = new TextEncoder().encode(row + body);
    const CHUNK = 256 * 1024;
    const toB64 = bytes => {
      let s = '';
      for (let i = 0; i < bytes.length; i++) s += String.fromCharCode(bytes[i]);
      return btoa(s);
    };
    const begin1 = await window.dyontop.ontology('upload-project-file-begin', {
      projectId: pid,
      targetDir: 'data',
      fileName: 'sensor_bulk.csv',
      totalBytes: raw.length,
      overwrite: false
    });
    if (!begin1.ok) return { step: 'upload-begin1', begin1 };
    let idx = 0;
    for (let off = 0; off < raw.length; off += CHUNK) {
      const slice = raw.subarray(off, Math.min(off + CHUNK, raw.length));
      const ch = await window.dyontop.ontology('upload-project-file-chunk', {
        projectId: pid,
        uploadId: begin1.uploadId,
        index: idx++,
        dataBase64: toB64(slice)
      });
      if (!ch.ok) return { step: 'upload-chunk', ch };
    }
    const commit1 = await window.dyontop.ontology('upload-project-file-commit', {
      projectId: pid,
      uploadId: begin1.uploadId
    });

    const flatBytes = new TextEncoder().encode('id,tags\n1,"[""a"",""b""]"\n');
    const fb = await window.dyontop.ontology('upload-project-file-begin', {
      projectId: pid,
      targetDir: 'data',
      fileName: 'flatten_items.csv',
      totalBytes: flatBytes.length,
      overwrite: true
    });
    const fc = fb.ok
      ? await window.dyontop.ontology('upload-project-file-chunk', {
          projectId: pid,
          uploadId: fb.uploadId,
          index: 0,
          dataBase64: toB64(flatBytes)
        })
      : fb;
    const fcommit = fc.ok
      ? await window.dyontop.ontology('upload-project-file-commit', { projectId: pid, uploadId: fb.uploadId })
      : fc;

    const conflict = await window.dyontop.ontology('upload-project-file-begin', {
      projectId: pid,
      targetDir: 'data',
      fileName: 'sensor_bulk.csv',
      totalBytes: 10,
      overwrite: false
    });
    const badHtml = await window.dyontop.ontology('upload-project-file-begin', {
      projectId: pid,
      targetDir: 'data',
      fileName: 'xss.html',
      totalBytes: 10,
      overwrite: false
    });
    const badSvg = await window.dyontop.ontology('upload-project-file-begin', {
      projectId: pid,
      targetDir: 'data',
      fileName: 'icon.svg',
      totalBytes: 10,
      overwrite: false
    });

    // 5.2 Atomic save-role-file on a brand-new path (no "Project file is missing" deadlock)
    const statusBefore = await window.dyontop.ontology('project-config', { projectId: pid });
    const atomicQuerySave = await window.dyontop.ontology('save-role-file', {
      projectId: pid,
      role: 'query',
      path: 'queries/default_check.rq',
      content: 'SELECT ?s WHERE { ?s a ?t } LIMIT 5\n',
      configRevision: statusBefore.revision || '',
      ignoreFileRevision: true
    });

    // 5.3 FlattenLens visual preview (zero IllegalArgumentException)
    const srcStatus = await window.dyontop.ontology('sources-list', { projectId: pid });
    const srcSave = await window.dyontop.ontology('sources-save', {
      projectId: pid,
      revision: srcStatus.revision || '',
      manifest: {
        schemaVersion: 1,
        sources: [
          ...((srcStatus.manifest && Array.isArray(srcStatus.manifest.sources)) ? srcStatus.manifest.sources : []),
          {
            id: 'flatten-items-csv',
            label: 'Flatten Items CSV',
            category: 'structured-file',
            adapter: 'duckdb-file',
            enabled: true,
            config: { path: 'data/flatten_items.csv' },
            secretRef: null
          }
        ]
      }
    });
    const flatPipeline = {
      schemaVersion: 1,
      id: 'p5-flatten',
      name: 'P5 Visual Flatten Check',
      nodes: [
        {
          id: 'src_flat',
          kind: 'source',
          track: 'sql-relation',
          label: 'Flatten Items',
          config: { sourceId: 'flatten-items-csv', keyColumns: ['id'] }
        },
        {
          id: 'op_flat',
          kind: 'rule-transform',
          track: 'sql-relation',
          label: 'Flatten Tags',
          config: {
            operator: 'flatten',
            flattenedColumn: { name: 'tags', datatype: 'JSON' },
            newColumn: 'tag',
            keptColumns: ['id']
          }
        },
        {
          id: 'out_flat',
          kind: 'ontology-output',
          track: 'sql-relation',
          label: 'Flat Output',
          config: { targetClassIri: 'https://example.org/p3/Turbine', iriTemplate: 'https://example.org/p5/item/{id}' }
        }
      ],
      edges: [
        { id: 'e1', source: 'src_flat', target: 'op_flat', track: 'sql-relation' },
        { id: 'e2', source: 'op_flat', target: 'out_flat', track: 'sql-relation' }
      ],
      layout: {}
    };
    const flatSave = await window.dyontop.ontology('pipeline-save', { projectId: pid, pipeline: flatPipeline });
    const flatPreview = flatSave.ok
      ? await window.dyontop.ontology('pipeline-preview', { projectId: pid, pipelineId: 'p5-flatten', pipeline: flatPipeline, nodeId: 'op_flat', limit: 20 })
      : flatSave;

    // 5.4 OBDA mapping save preserving objectProperty: true bindings
    const opApply = await window.dyontop.ontology('modeler-apply-ops', {
      projectId: pid,
      ops: [
        {
          op: 'UPSERT_CLASS',
          iri: 'https://example.org/p5/Plant',
          nodeKind: 'ENTITY_CLASS',
          label: 'Plant'
        },
        {
          op: 'UPSERT_OBJECT_PROPERTY',
          iri: 'https://example.org/p5/locatedAt',
          label: 'locatedAt',
          domainIri: 'https://example.org/p3/Turbine',
          rangeIri: 'https://example.org/p5/Plant'
        },
        {
          op: 'UPSERT_MAPPING',
          mappingId: 'map_p5_turbine',
          classIri: 'https://example.org/p3/Turbine',
          subjectTemplate: 'https://example.org/p5/turbine/{id}',
          sourceSql: 'SELECT id, plant_id, name FROM public.turbines',
          propertyBindings: [
            { propertyIri: 'https://example.org/p5/name', column: 'name', datatypeIri: 'http://www.w3.org/2001/XMLSchema#string', objectProperty: false },
            { propertyIri: 'https://example.org/p5/locatedAt', column: '', datatypeIri: '', objectProperty: true, targetIriTemplate: 'https://example.org/p5/plant/{plant_id}' }
          ]
        }
      ]
    });

    // 5.5 Real UPSERT_VISUAL_ACTION targeting already-published Equipment / ops.equipment on secondProject
    const visAct = await window.dyontop.ontology('actions-apply-ops', {
      projectId: pid,
      ops: [{
        op: 'UPSERT_VISUAL_ACTION',
        spec: {
          actionIri: 'https://example.org/maintenance/updateEquipmentNote',
          actionVersion: '1.0.0',
          dataSource: 'maintenance',
          dialect: 'duckdb',
          targetClassIri: 'https://example.org/maintenance/Equipment',
          targetRelation: 'ops.equipment',
          tenantColumn: 'tenant_id',
          tenantPredicate: 'https://example.org/maintenance/tenant',
          keyColumn: 'equipment_id',
          keyPredicate: 'https://example.org/maintenance/equipmentId',
          concurrencyMode: 'KEY_AND_MODIFIED_ORIGINALS',
          allowedRoles: ['maintenance_engineer'],
          functionGuards: [],
          columns: [
            {
              column: 'last_note',
              propertyIri: 'https://example.org/maintenance/lastNote',
              datatypeIri: 'http://www.w3.org/2001/XMLSchema#string',
              updatable: true,
              originalLock: true,
              required: true
            },
            {
              column: 'status',
              propertyIri: 'https://example.org/maintenance/status',
              datatypeIri: 'http://www.w3.org/2001/XMLSchema#string',
              updatable: false,
              originalLock: true,
              required: false
            }
          ]
        }
      }]
    });

    // 5.6 Structured ActionTestSuiteSpec (zero raw SQL!) for updateEquipmentNote
    const p5SuiteSave = await window.dyontop.ontology('actions-apply-ops', {
      projectId: pid,
      testSuite: {
        schemaVersion: 1,
        id: 'p5_visual_note_suite',
        actionIri: 'https://example.org/maintenance/updateEquipmentNote',
        actionVersion: '1.0.0',
        dataSource: 'maintenance',
        targetTable: 'ops.equipment',
        fixtureColumns: [
          { name: 'tenant_id', sqlType: 'VARCHAR', primaryKey: true },
          { name: 'equipment_id', sqlType: 'VARCHAR', primaryKey: true },
          { name: 'temperature_c', sqlType: 'DECIMAL(10, 2)', primaryKey: false },
          { name: 'last_note', sqlType: 'VARCHAR', primaryKey: false },
          { name: 'status', sqlType: 'VARCHAR', primaryKey: false }
        ],
        cases: [
          {
            id: 'p5_happy',
            label: 'Visual seed happy path',
            targetIri: 'https://example.org/maintenance/eq/north/P-17',
            tenantId: 'north',
            actorId: 'sandbox-tester',
            roles: ['maintenance_engineer'],
            inputs: { nextLastNote: 'checked' },
            seedRows: [{ tenant_id: 'north', equipment_id: 'P-17', temperature_c: '72.0', last_note: 'initial', status: 'READY' }],
            expectedOutcome: 'HAPPY_PATH',
            expectedViolationCode: '',
            expectedConflictColumns: []
          },
          {
            id: 'p5_conflict',
            label: 'Visual concurrent note edit conflict',
            targetIri: 'https://example.org/maintenance/eq/north/P-17',
            tenantId: 'north',
            actorId: 'sandbox-tester',
            roles: ['maintenance_engineer'],
            inputs: { nextLastNote: 'mine' },
            seedRows: [{ tenant_id: 'north', equipment_id: 'P-17', temperature_c: '72.0', last_note: 'initial', status: 'READY' }],
            concurrentRowPatch: { last_note: 'theirs' },
            expectedOutcome: 'CONCURRENT_MODIFICATION_CONFLICT',
            expectedViolationCode: '',
            expectedConflictColumns: ['last_note']
          }
        ]
      }
    });

    return {
      step: 'done',
      chunksUploaded: idx,
      commit1,
      fcommit,
      conflict,
      badHtml,
      badSvg,
      atomicQuerySave,
      srcSave,
      flatSave,
      flatPreview,
      opApply,
      visAct,
      p5SuiteSave
    };
  }, secondAdded.repo.id);
  assert.equal(p5RpcChecks.step, 'done', `Phase 5 RPC setup failed: ${JSON.stringify(p5RpcChecks).slice(0, 500)}`);
  assert.equal(p5RpcChecks.chunksUploaded, 2, 'Expected >300 KiB CSV to split into 2 chunks at 256 KiB each');
  assert.equal(p5RpcChecks.commit1.ok, true, `Multi-chunk upload commit failed: ${JSON.stringify(p5RpcChecks.commit1)}`);
  assert.equal(p5RpcChecks.fcommit.ok, true, `flatten_items.csv upload failed: ${JSON.stringify(p5RpcChecks.fcommit)}`);
  assert.ok(existsSync(join(secondProject, 'data', 'sensor_bulk.csv')), 'Expected uploaded sensor_bulk.csv on disk');
  assert.equal(p5RpcChecks.conflict.code, 'FILE_EXISTS', `Expected FILE_EXISTS conflict, got ${JSON.stringify(p5RpcChecks.conflict)}`);
  assert.ok(p5RpcChecks.conflict.suggestedName, 'Expected suggestedName on FILE_EXISTS');
  assert.equal(p5RpcChecks.badHtml.ok, false, 'Expected .html upload rejected');
  assert.equal(p5RpcChecks.badSvg.ok, false, 'Expected .svg upload rejected');
  assert.equal(p5RpcChecks.atomicQuerySave.ok, true, `Atomic save-role-file failed: ${JSON.stringify(p5RpcChecks.atomicQuerySave)}`);
  assert.ok(existsSync(join(secondProject, 'queries', 'default_check.rq')), 'Expected queries/default_check.rq created atomically');
  assert.equal(p5RpcChecks.srcSave.ok, true, `flatten_items source save failed: ${JSON.stringify(p5RpcChecks.srcSave)}`);
  assert.equal(p5RpcChecks.flatSave.ok, true, `p5-flatten pipeline save failed: ${JSON.stringify(p5RpcChecks.flatSave)}`);
  assert.equal(p5RpcChecks.flatPreview.ok, true, `FlattenLens preview failed (IllegalArgumentException check): ${JSON.stringify(p5RpcChecks.flatPreview).slice(0, 500)}`);
  assert.equal(p5RpcChecks.opApply.ok, true, `Phase 5 OBDA mapping apply failed: ${JSON.stringify(p5RpcChecks.opApply).slice(0, 400)}`);
  const p5Map = (p5RpcChecks.opApply.mappings || []).find(m => m.mappingId === 'map_p5_turbine');
  assert.ok(p5Map && p5Map.propertyBindings.some(b => b.objectProperty === true), 'Expected objectProperty: true binding persisted');
  assert.equal(p5RpcChecks.visAct.ok, true, `UPSERT_VISUAL_ACTION failed: ${JSON.stringify(p5RpcChecks.visAct).slice(0, 400)}`);
  const createdAct = (p5RpcChecks.visAct.actions || []).find(a => a.actionIri === 'https://example.org/maintenance/updateEquipmentNote');
  assert.ok(createdAct && createdAct.sqlPreview.includes('IS NOT DISTINCT FROM'), 'Expected compiled visual action SQL with IS NOT DISTINCT FROM');
  assert.equal(p5RpcChecks.p5SuiteSave.ok, true, `Structured ActionTestSuiteSpec save failed: ${JSON.stringify(p5RpcChecks.p5SuiteSave).slice(0, 400)}`);

  // 5.3b Track B PATCH_AND_ACCEPT doc-extract approval -> facts.nq materialization on sampleProject
  const trackBCheck = await page.evaluate(async pid => {
    const prev = await window.dyontop.ontology('pipeline-preview', {
      projectId: pid,
      pipelineId: 'starter-dual-track',
      limit: 50
    });
    if (!prev.ok) return { step: 'preview', prev };
    const docRow = (prev.errorReview || []).find(r =>
      r.track === 'rdf-facts' || r.sourceTrack === 'rdf-facts' ||
      (typeof r.rowAnchorKey === 'string' && (r.rowAnchorKey.includes('doc') || r.rowAnchorKey.includes('choice'))) ||
      r.choiceId
    ) || (prev.errorReview || [])[0];
    if (!docRow) return { step: 'no-doc-row', count: (prev.errorReview || []).length };
    const patchRes = await window.dyontop.ontology('pipeline-override-save', {
      projectId: pid,
      pipelineId: 'starter-dual-track',
      nodeId: docRow.nodeId || 'human-review',
      rowAnchorKey: docRow.rowAnchorKey || docRow.anchorKey,
      overridesRevision: prev.overridesRevision || '',
      keyDisplay: docRow.keyDisplay || docRow.rowAnchorKey || docRow.anchorKey,
      keyValues: docRow.keyValues || {},
      expectedOriginalValues: docRow.originalValues || docRow.values || {},
      cellPatches: {},
      decision: 'PATCH_AND_ACCEPT'
    });
    const matRes = await window.dyontop.ontology('pipeline-materialize', {
      projectId: pid,
      pipelineId: 'starter-dual-track'
    });
    return { step: 'done', docRowKeys: Object.keys(docRow), patchRes, matRes };
  }, sampleAdded.repo.id);
  console.log(`[p5-trackb] step=${trackBCheck.step} approvedChoiceCount=${trackBCheck.matRes?.approvedChoiceCount} factsUpdated=${trackBCheck.matRes?.factsUpdated}`);
  assert.equal(trackBCheck.step, 'done', `Track B check failed: ${JSON.stringify(trackBCheck).slice(0, 500)}`);
  assert.equal(trackBCheck.patchRes.ok, true, `Track B PATCH_AND_ACCEPT failed: ${JSON.stringify(trackBCheck.patchRes).slice(0, 400)}`);
  assert.equal(trackBCheck.matRes.ok, true, `Track B pipeline-materialize failed: ${JSON.stringify(trackBCheck.matRes).slice(0, 400)}`);
  const factsPath = join(sampleProject, 'facts.nq');
  assert.ok(existsSync(factsPath), 'Expected facts.nq materialized on disk after Track B PATCH_AND_ACCEPT');
  const factsText = await readFile(factsPath, 'utf8');
  assert.ok(factsText.includes('http://www.w3.org/ns/prov#'), `Expected W3C PROV-O triples in facts.nq, got: ${factsText.slice(0, 400)}`);

  // Phase 5 Interactive UI Checks & Screenshots (zh-CN Light + Dark @ 1600x960)
  const p5OrigSize = page.viewportSize();
  await page.setViewportSize({ width: 1600, height: 960 });

  // Switch to Light zh-CN and inspect Actions & Functions interactive matrix + visual Test Suite runner on secondProject
  await page.evaluate(async () => {
    await window.api.settings.set({ uiLanguage: 'zh', theme: 'light', agentDefaultSurface: 'chat' });
  });
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.getByRole('button', { name: '设置', exact: true }).waitFor({ timeout: 30000 });
  await dismissTransientTips(page);
  const secondRow = page.locator(`[data-worktree-id*="${secondAdded.repo.id}"]`).first();
  await secondRow.waitFor({ state: 'visible', timeout: 15000 });
  await secondRow.click();
  const p5Wb = page.locator(`[data-ontology-workbench-tab="${secondAdded.repo.id}"]`);
  if (!(await waitVisible(p5Wb, 1500))) {
    if (!(await waitVisible(page.locator('[data-ontology-sidebar-panel]'), 1500))) {
      await page.locator('[data-activity-item-id="ontology"]').click();
    }
    await page.locator('[data-ontology-sidebar-panel]').getByRole('button', { name: '打开动态本体工作台', exact: true }).click();
  }
  await p5Wb.waitFor({ state: 'visible', timeout: 15000 });

  // Interactive ActionUpdateMatrixEditor checkbox toggle + apply + visual Test Suite runner (2 / 2 PASS)
  await p5Wb.locator('[data-workbench-module="actions"]').click();
  await p5Wb.locator('[data-actions-functions-pane]').waitFor({ timeout: 15000 });
  await p5Wb.locator('[data-actions-act-item="https://example.org/maintenance/updateEquipmentNote"]').click();
  await p5Wb.locator('[data-action-update-matrix]').waitFor({ timeout: 15000 });
  const statusLockBox = p5Wb.locator('[data-matrix-lock="status"]');
  await statusLockBox.waitFor({ timeout: 10000 });
  await statusLockBox.click();
  await page.waitForFunction(
    () => {
      const el = document.querySelector('[data-action-sql-preview]');
      return el && el.textContent && !el.textContent.includes('status IS NOT DISTINCT FROM');
    },
    { timeout: 10000 }
  );
  await statusLockBox.click();
  await page.waitForFunction(
    () => {
      const el = document.querySelector('[data-action-sql-preview]');
      return el && el.textContent && el.textContent.includes('status IS NOT DISTINCT FROM');
    },
    { timeout: 10000 }
  );
  await p5Wb.locator('[data-matrix-apply]').click();
  await page.waitForFunction(
    () => {
      const b = document.querySelector('[data-matrix-apply]');
      return b && b.hasAttribute('disabled');
    },
    { timeout: 30000 }
  );

  await p5Wb.locator('[data-actions-run-suite-inline]').click();
  await p5Wb.locator('[data-suite-all-passed="true"]').waitFor({ timeout: 60000 });
  const p5SuiteUiText = await p5Wb.locator('[data-action-suite-table]').innerText();
  assert.ok(p5SuiteUiText.includes('2 / 2 PASS') && p5SuiteUiText.includes('last_note'),
    `Expected 2 / 2 PASS with last_note conflict column in visual suite runner, got: ${p5SuiteUiText.slice(0, 400)}`);
  const configJsonRe = /(?:^|\/)(?:dyontop\.json|dyontop-sources\.json|lenses\.json|business\.json|functions\.json|.*\.(?:pipeline|overrides|testsuite|functions|draft)\.json)$/i;
  async function assertCleanSidebarOverview(label) {
    const ov = page.locator('[data-ontology-sidebar-overview]');
    await ov.locator('[data-ontology-role-group="configs"]').waitFor({ state: 'visible', timeout: 10000 });
    const cfgChips = (await ov.locator('[data-ontology-role-group="configs"] [data-ontology-file-chip]').allTextContents()).map(s => s.trim());
    assert.ok(cfgChips.length > 0 && cfgChips.length === new Set(cfgChips).size,
      `Duplicate or missing config badges on ${label}: ${JSON.stringify(cfgChips)}`);
    const docChips = (await ov.locator('[data-ontology-role-group="documents"] [data-ontology-file-chip]').allTextContents()).map(s => s.trim());
    assert.equal(docChips.length, new Set(docChips).size,
      `Duplicate document badges on ${label}: ${JSON.stringify(docChips)}`);
    assert.deepEqual(docChips.filter(c => configJsonRe.test(c)), [],
      `Config JSON leaked into Documents on ${label}: ${JSON.stringify(docChips)}`);
  }
  await assertCleanSidebarOverview('Second project');

  const p5LightBody = await page.locator('body').innerText();
  assert.ok(!/\bORCA\b|\bOrca\b/.test(p5LightBody), `Phase 5 light UI leaked Orca/ORCA copy: ${p5LightBody.slice(0, 400)}`);
  if (p5Screenshots) {
    await p5Wb.locator('[data-action-update-matrix]').scrollIntoViewIfNeeded();
    await delay(400);
    await page.screenshot({ path: p5ZhLightPath });
    console.log(`[p5-shot] saved ${p5ZhLightPath}`);
  }

  // Test real New Action Contract dialog & Add Case dialog render cleanly
  await p5Wb.locator('[data-actions-new-action]').click();
  const newActDlg = page.locator('[data-actions-new-contract-dialog]');
  await newActDlg.waitFor({ timeout: 5000 });
  await newActDlg.getByRole('button', { name: '取消', exact: true }).first().click();

  await p5Wb.locator('[data-suite-add-case]').click();
  const addCaseDlg = page.locator('[data-suite-case-dialog]');
  await addCaseDlg.waitFor({ timeout: 5000 });
  await addCaseDlg.getByRole('button', { name: '取消', exact: true }).first().click();

  // Check ProjectConfiguration visual business.json / jdbc forms + jump-to-workbench -> QueryPanel Build & Run
  await p5Wb.locator('[data-workbench-module="ontology"]').click();
  await p5Wb.locator('[data-ontology-subtab="modeler"]:not([disabled])').waitFor({ timeout: 20000 });
  await p5Wb.getByRole('tab', { name: '项目配置' }).click();
  await p5Wb.locator('[data-project-configuration]').waitFor({ timeout: 25000 });
  await p5Wb.locator('[data-role-editor-panel="business"]').waitFor({ timeout: 10000 });
  await p5Wb.getByRole('button', { name: '编辑JDBC 连接' }).click();
  await p5Wb.locator('[data-role-editor-panel="jdbc"]').waitFor({ timeout: 10000 });
  await p5Wb.locator('[data-config-open-workbench="query"]').click();
  await p5Wb.locator('[data-visual-sparql-builder]').waitFor({ timeout: 10000 });
  await p5Wb.locator('[data-sparql-build-run]').click();
  await delay(600);

  // Check ConceptInspector OBDA save preserves objectProperty: true via UI button
  await p5Wb.locator('[data-ontology-subtab="modeler"]').click();
  await p5Wb.locator('[data-tbox-node="https://example.org/p3/Turbine"]').click();
  await p5Wb.locator('[data-modeler-object-bindings]').waitFor({ timeout: 10000 });
  const obText = await p5Wb.locator('[data-modeler-object-bindings]').innerText();
  assert.ok(obText.includes('locatedAt') || obText.includes('plant_id'), `Expected preserved object-property binding in ConceptInspector, got: ${obText}`);
  await p5Wb.locator('[data-modeler-save-mapping]').click();
  await p5Wb.locator('[data-modeler-status-bar]').getByText(/已暂存至草稿/).first().waitFor({ timeout: 30000 });
  await delay(400);
  const sceneAfterUiSave = await page.evaluate(async pid =>
    window.dyontop.ontology('modeler-scene', { projectId: pid }), secondAdded.repo.id);
  const mapAfterUiSave = (sceneAfterUiSave.mappings || []).find(m => m.mappingId === 'map_p5_turbine');
  assert.ok(mapAfterUiSave && mapAfterUiSave.propertyBindings.some(b => b.objectProperty === true),
    'UI ConceptInspector OBDA save stripped objectProperty: true binding!');

  // Switch to Dark zh-CN and capture PipelineNodeInspector + Choose Source Folder ProjectFilePicker screenshot
  await page.evaluate(async () => {
    await window.api.settings.set({ uiLanguage: 'zh', theme: 'dark', agentDefaultSurface: 'chat' });
  });
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.getByRole('button', { name: '设置', exact: true }).waitFor({ timeout: 30000 });
  await dismissTransientTips(page);
  const darkRow2 = page.locator(`[data-worktree-id*="${sampleAdded.repo.id}"]`).first();
  await darkRow2.waitFor({ state: 'visible', timeout: 15000 });
  await darkRow2.click();
  const p5DarkWb = page.locator(`[data-ontology-workbench-tab="${sampleAdded.repo.id}"]`);
  if (!(await waitVisible(p5DarkWb, 1500))) {
    if (!(await waitVisible(page.locator('[data-ontology-sidebar-panel]'), 1500))) {
      await page.locator('[data-activity-item-id="ontology"]').click();
    }
    await page.locator('[data-ontology-sidebar-panel]').getByRole('button', { name: '打开动态本体工作台', exact: true }).click();
  }
  await p5DarkWb.waitFor({ state: 'visible', timeout: 15000 });
  await p5DarkWb.locator('[data-workbench-module="pipeline"]').click();
  await p5DarkWb.locator('[data-pipeline-builder]').waitFor({ timeout: 15000 });
  await p5DarkWb.locator('[data-pipeline-node]').first().waitFor({ timeout: 15000 });
  // Verify Choose source folder dialog opens cleanly with '.' (no '!' artifact) and closes before screenshot.
  await p5DarkWb.getByRole('button', { name: '选择资料文件夹' }).click();
  const darkFolderDlg = page.getByRole('dialog', { name: '选择资料文件夹' });
  await page.locator('[data-file-picker-trigger="pipeline-folder-upload"]').waitFor({ timeout: 10000 });
  const darkFolderVal = await darkFolderDlg.getByRole('textbox', { name: '资料文件夹路径' }).inputValue();
  assert.equal(darkFolderVal, '.', `Expected folder input default '.', got: ${JSON.stringify(darkFolderVal)}`);
  await darkFolderDlg.getByRole('button', { name: '取消', exact: true }).first().click();
  await darkFolderDlg.waitFor({ state: 'hidden', timeout: 5000 });

  // Run preview so Dual-Track DAG shows Ontop Lenses badge + populated Primary DataWindow, then open visual inspector unobstructed.
  await p5DarkWb.locator('[data-pipeline-run-preview]').click();
  await p5DarkWb.locator('[data-pipeline-ontop-badge="validated"]').waitFor({ timeout: 45000 });
  await p5DarkWb.locator('[data-dw-tab="primary"]').click();
  await p5DarkWb.locator('[data-dw-panel="primary"]').waitFor({ timeout: 10000 });
  const ruleNode = p5DarkWb.locator('[data-pipeline-node]').filter({ hasText: /Filter Alert|rule_clean/ }).first();
  if (await ruleNode.isVisible().catch(() => false)) {
    await ruleNode.click();
  } else {
    const fallbackRule = p5DarkWb.locator('[data-pipeline-node]').nth(1);
    if (await fallbackRule.isVisible().catch(() => false)) {
      await fallbackRule.click();
    } else {
      await p5DarkWb.locator('[data-pipeline-node]').first().click();
    }
  }
  await p5DarkWb.locator('[data-pipeline-node-inspector]').waitFor({ timeout: 10000 });
  assert.equal(await page.locator('[role="dialog"]').count(), 0, 'Expected no open modal backdrop during dark pipeline screenshot');
  await assertCleanSidebarOverview('Maintenance example');
  const p5DarkBody = await page.locator('body').innerText();
  assert.ok(!/\bORCA\b|\bOrca\b/.test(p5DarkBody), `Phase 5 dark UI leaked Orca/ORCA copy: ${p5DarkBody.slice(0, 400)}`);
  if (p5Screenshots) {
    await delay(500);
    await page.screenshot({ path: p5DarkPath });
    console.log(`[p5-shot] saved ${p5DarkPath}`);
  }
  if (p5OrigSize) await page.setViewportSize(p5OrigSize);

  // Security assertions: traversal + external import + unconfirmed apply + plaintext secret + symlink escape fail closed.
  const projectId = sampleAdded.repo.id;
  const securityChecks = await page.evaluate(async pid => {
    const traversalOpen = await window.dyontop.ontology('open', { projectId: pid, workspacePath: '../outside.zip' });
    const outsideImport = await window.dyontop.ontology('preview-import', { projectId: pid, importDir: '/tmp' });
    const unconfirmedApply = await window.dyontop.ontology('apply', { projectId: pid, reviewId: 'unreviewed' });
    const plaintextSecretSave = await window.dyontop.ontology('sources-save', {
      projectId: pid,
      revision: '',
      manifest: {
        schemaVersion: 1,
        sources: [{
          id: 'bad-secret',
          label: 'Bad Secret',
          category: 'vkg-jdbc',
          adapter: 'jdbc',
          config: { jdbcUrl: 'jdbc:postgresql://localhost/test', password: 'leak' },
          secretRef: null
        }]
      }
    });
    const symlinkEscapeSave = await window.dyontop.ontology('sources-save', {
      projectId: pid,
      revision: '',
      manifest: {
        schemaVersion: 1,
        sources: [{
          id: 'bad-symlink',
          label: 'Bad Symlink',
          category: 'structured-file',
          adapter: 'duckdb-file',
          config: { path: 'outside-link.csv' },
          secretRef: null
        }]
      }
    });
    return { traversalOpen, outsideImport, unconfirmedApply, plaintextSecretSave, symlinkEscapeSave };
  }, projectId);
  assert.equal(securityChecks.traversalOpen.ok, false, 'Path traversal open must fail');
  assert.equal(securityChecks.outsideImport.ok, false, 'External importDir without allowlist must fail');
  assert.equal(securityChecks.unconfirmedApply.ok, false, 'Unconfirmed apply must fail');
  assert.equal(securityChecks.plaintextSecretSave.ok, false, 'Plaintext password in dyontop-sources.json must fail');
  assert.equal(securityChecks.symlinkEscapeSave.ok, false, 'Symlink escaping projectRoot in dyontop-sources.json must fail');

  // Verify PTY env scrubbing and daemon isolation inside orcad via bundled CLI.
  const command =
    `which orca > "${ptyReport}" 2>&1; ` +
    `orca >> "${ptyReport}" 2>&1; ` +
    `echo "---ENV---" >> "${ptyReport}"; ` +
    `env >> "${ptyReport}"; ` +
    `echo __PTY_DONE__ > "${ptyDone}"`;
  const termCreate = spawnSync(
    nodeBin,
    [
      join(orcadDir, 'out', 'cli', 'index.js'),
      'terminal', 'create',
      '--worktree', `id:${sampleAdded.repo.id}::${sampleProject}`,
      '--command', command,
      '--json'
    ],
    { cwd: orcadDir, env, encoding: 'utf8', timeout: 30000 }
  );
  assert.equal(termCreate.status, 0, termCreate.stderr || termCreate.stdout);
  const termEnvelope = JSON.parse(termCreate.stdout);
  const termHandle = termEnvelope?.result?.terminal?.handle;
  assert.ok(termHandle, `orcad terminal create returned no handle: ${termCreate.stdout}`);
  const ptyDeadline = Date.now() + 20000;
  while (!existsSync(ptyDone) && Date.now() < ptyDeadline) await delay(150);
  assert.ok(existsSync(ptyDone), 'PTY command did not finish');
  spawnSync(
    nodeBin,
    [join(orcadDir, 'out', 'cli', 'index.js'), 'terminal', 'close', '--terminal', termHandle, '--json'],
    { cwd: orcadDir, env, encoding: 'utf8', timeout: 15000 }
  );

  const report = await readFile(ptyReport, 'utf8');
  assert.ok(!report.includes('POISON_SHIM_RAN'), `Foreign shim ran:\n${report}`);
  assert.ok(report.includes(join(fakeHostBin, 'orca')), `which orca wrong:\n${report}`);
  assert.ok(report.includes('REAL_HOST_ORCA_OK'), `Host orca missing:\n${report}`);
  const envLines = (report.split('\n---ENV---\n')[1] || '').split('\n').filter(Boolean);
  assert.deepEqual(envLines.filter(line => /^(?:ORCA|STABLY)_/i.test(line)), []);
  assert.equal(envLines.find(line => line.startsWith('TERM_PROGRAM=')), 'TERM_PROGRAM=Dynamic Ontop Studio');

  const daemonDir = join(profile, 'daemon');
  const pidFiles = (await readdir(daemonDir)).filter(name => /^daemon-v\d+\.pid$/.test(name));
  assert.ok(pidFiles.length > 0, 'Expected daemon PID file');
  const rawPid = (await readFile(join(daemonDir, pidFiles[0]), 'utf8')).trim();
  const daemonPid = /^\d+$/.test(rawPid) ? Number(rawPid) : Number(JSON.parse(rawPid)?.pid);
  assert.equal((await readFile(`/proc/${daemonPid}/comm`, 'utf8')).trim(), 'dyontop-agents');

  await browser.close();
  browser = undefined;

  const exited = once(server, 'exit');
  server.kill('SIGTERM');
  await Promise.race([exited, delay(15000)]);
  assert.equal(server.exitCode, 0, `orcad exited with ${server.exitCode}`);

  const serverLogText = await readFile(serverLog, 'utf8');
  assert.ok(serverLogText.includes('Dynamic Ontop Studio server ready'), 'Expected Dynamic Ontop Studio server ready banner in orcad log');
  assert.ok(!serverLogText.includes('Orca server ready'), 'Unexpected legacy Orca server ready banner in orcad log');
  assert.ok(!serverLogText.includes('[agent-cli-update]'), `Unexpected [agent-cli-update] activity in orcad log:\n${serverLogText.slice(-2000)}`);

  const afterSnapshot = await captureSnapshot();
  assert.deepEqual(afterSnapshot, beforeSnapshot, 'Host Orca or personal AI CLI files changed!');

  const forbiddenTraffic = outboundRequests.filter(entry => /(?:orca\.dev|onorca\.dev|posthog\.com|stablyai\/orca)/i.test(entry));
  assert.deepEqual(forbiddenTraffic, [], `Forbidden outbound traffic: ${forbiddenTraffic.join(', ')}`);

  console.log(
    `[smoke-web] PASS: bare base64url pairing, plain-HTTP non-secure reload + 2nd-tab persistence, ` +
    `Dynamic Ontop Studio web UI & empty canvas, clean readiness banner & zero [agent-cli-update], ` +
    `Ontology graph/ZIP/import/SPARQL, security checks, PTY/daemon isolation, ${Object.keys(beforeSnapshot).length} host paths untouched, zero forbidden traffic.`
  );
} catch (error) {
  const log = await readFile(serverLog, 'utf8').catch(() => '');
  if (log) console.error(log.slice(-6000));
  throw error;
} finally {
  if (browser) await browser.close().catch(() => {});
  if (server && server.exitCode === null && server.signalCode === null) {
    const exited = once(server, 'exit');
    server.kill('SIGTERM');
    await Promise.race([exited, delay(5000)]);
    if (server.exitCode === null && server.signalCode === null) server.kill('SIGKILL');
  }
  await cleanupDaemons();
  proxyServer.close();
  await rm(scratch, { recursive: true, force: true, maxRetries: 10, retryDelay: 250 });
}
process.exit(0);
