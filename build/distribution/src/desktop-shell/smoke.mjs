import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { once } from 'node:events';
import { existsSync } from 'node:fs';
import { lstat, mkdir, mkdtemp, open, readFile, readdir, rm, symlink, writeFile } from 'node:fs/promises';
import http from 'node:http';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { delimiter, dirname, join, relative, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { chromium } from 'playwright-core';

const app = resolve(process.argv[2]);
const linux = process.platform === 'linux';
const runtime = linux ? app : join(dirname(app), 'runtime', 'Dynamic Ontop Studio.exe');
const resources = join(dirname(runtime), 'resources');
const scratch = await mkdtemp(join(process.env.DYONTOP_SMOKE_PARENT || tmpdir(), 'dyontop-desktop-smoke-'));
const home = join(scratch, 'home');
const config = join(scratch, 'config');
const cache = join(scratch, 'cache');
const data = join(scratch, 'data');
const state = join(scratch, 'state');
const local = join(scratch, 'local');
const tmp = join(scratch, 'tmp');
const profile = join(config, 'Dy-Ontop Studio');
const sampleProject = join(linux ? join(data, 'dyontop-studio') : profile, 'Maintenance example');
const unconfiguredProject = join(scratch, 'second-project');
const legacyRegistry = join(profile, 'mcp-servers', '.orca', 'bot-tools.json');
const registry = join(profile, 'mcp-servers', '.dyontop', 'bot-tools.json');
const desktopLog = join(scratch, 'desktop.log');
const ghInvokedLog = join(scratch, 'gh-invoked.log');
const ptyReport = join(scratch, 'pty-report.txt');
const ptyDone = join(scratch, 'pty-done.txt');
const uid = typeof process.getuid === 'function' ? process.getuid() : 1000;

// Build an isolated PATH without host ~/.local/bin or /opt/Orca so real host orca can never be invoked.
const fakeHostBin = join(scratch, 'host-bin');
const fakePoisonShimDir = join(scratch, 'poison-shims', 'linux-orca-cli-shim');
await Promise.all([
  mkdir(home, { recursive: true }),
  mkdir(config, { recursive: true }),
  mkdir(cache, { recursive: true }),
  mkdir(data, { recursive: true }),
  mkdir(state, { recursive: true }),
  mkdir(local, { recursive: true }),
  mkdir(tmp, { recursive: true }),
  mkdir(fakeHostBin, { recursive: true }),
  mkdir(fakePoisonShimDir, { recursive: true })
]);

if (linux) {
  await writeFile(join(fakeHostBin, 'orca'), '#!/bin/sh\necho REAL_HOST_ORCA_OK\n', { mode: 0o755 });
  await writeFile(
    join(fakeHostBin, 'gh'),
    `#!/bin/sh\necho "$@" >> "${ghInvokedLog}"\nexit 1\n`,
    { mode: 0o755 }
  );
  await writeFile(
    join(fakePoisonShimDir, 'orca'),
    '#!/bin/sh\necho POISON_SHIM_RAN\nexit 99\n',
    { mode: 0o755 }
  );
  // Symlink only the codex executable itself (never its parent directory) so host `orca` stays isolated.
  const codexLookup = spawnSync('which', ['codex'], { encoding: 'utf8' });
  const codexPath = codexLookup.status === 0 ? codexLookup.stdout.trim() : '';
  if (codexPath && existsSync(codexPath)) {
    await symlink(codexPath, join(fakeHostBin, 'codex'));
  }
}

const basePath = linux
  ? [fakePoisonShimDir, fakeHostBin, '/usr/local/bin', '/usr/bin', '/bin'].join(delimiter)
  : process.env.PATH || '';

// Pre-seed realistic host Orca directories and personal AI CLI directories (Guardrail 2).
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
  [join(stockOrcaHome, 'bots', 'b1', 'SOUL.md'), '# Existing host bot\n'],
  [join(stockOrcaHome, 'daemon', 'daemon-v75.pid'), '999999\n'],
  [join(stockOrcaConfigLower, 'theme.toml'), 'name = "HostTheme"\n'],
  [join(stockOrcaConfigLower, 'orca-profile-index.json'), '{"profiles":[]}\n'],
  [join(stockOrcaConfigUpper, 'keybindings.json'), '{"existingOrcaConfiguration":true}\n'],
  [join(stockOrcaCache, 'appimage', 'marker.txt'), 'host-appimage-cache\n'],
  [join(stockOrcaData, 'codex-accounts', 'acc.json'), '{"account":"host"}\n'],
  [join(stockLocalOrca, 'keybindings.json'), '{"existingOrcaConfiguration":true}\n'],
  [join(stockTmpDaemon, 'terminals', 'host-1.json'), '{"pid":999999,"count":1}\n'],
  [join(codexHome, 'config.toml'), '# Existing Codex preferences\nmodel = "gpt-5"\n'],
  [join(codexHome, 'sessions', 'rollout-1.jsonl'), '{"type":"session","id":"host-rollout"}\n'],
  [join(codexHome, 'state.sqlite'), 'sqlite-sentinel-codex'],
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
  stockOrcaHome,
  stockOrcaConfigLower,
  stockOrcaConfigUpper,
  stockOrcaCache,
  stockOrcaData,
  stockLocalOrca,
  stockTmpDaemon,
  codexHome,
  claudeJson,
  join(home, '.claude'),
  cursorDir,
  join(home, '.agents'),
  geminiDir
];

async function snapshotPath(target, base, map) {
  const info = await lstat(target);
  const rel = relative(base, target);
  if (info.isSymbolicLink()) {
    map.set(rel, `symlink:${createHash('sha256').update(await readFile(target).catch(() => '')).digest('hex')}`);
    return;
  }
  if (info.isFile()) {
    const content = await readFile(target);
    map.set(rel, `file:${info.size}:${createHash('sha256').update(content).digest('hex')}`);
    return;
  }
  if (info.isDirectory()) {
    map.set(rel, 'dir');
    const names = (await readdir(target)).sort();
    for (const name of names) {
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

// Guardrail 4: local HTTP/CONNECT proxy recorder to prove zero traffic to orca.dev/onorca.dev/posthog.com.
const outboundRequests = [];
const proxyServer = http.createServer((req, res) => {
  outboundRequests.push(req.url || '');
  res.writeHead(403, { 'Content-Type': 'text/plain' });
  res.end('Blocked by coexistence smoke proxy');
});
proxyServer.on('connect', (req, socket) => {
  outboundRequests.push(`CONNECT ${req.url || ''}`);
  socket.write('HTTP/1.1 403 Forbidden\r\n\r\n');
  socket.destroy();
});
proxyServer.listen(0, '127.0.0.1');
await once(proxyServer, 'listening');
const { port: proxyPort } = proxyServer.address();
const proxyUrl = `http://127.0.0.1:${proxyPort}`;

// Inject 25+ poisoned ORCA_*/STABLY_* env vars + fake shim PATH (Guardrail 2).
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

const environment = {
  ...process.env,
  ...poisonedEnv,
  PATH: basePath,
  HOME: home,
  USERPROFILE: home,
  CODEX_HOME: codexHome,
  ...(linux ? { XDG_CONFIG_HOME: config } : { APPDATA: config }),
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
  DYONTOP_STUDIO_BACKGROUND_LAUNCH: '1'
};

// Seed legacy Studio-internal <profile>/mcp-servers/.orca/bot-tools.json to test one-time migration to .dyontop/.
const oldEngine = join(scratch, 'previous-build', 'dyontop-engine');
const javaName = linux ? 'java' : 'java.exe';
const customServer = {
  id: '643ea941-0dd5-4ef1-a35d-5f399b41e228',
  name: 'custom',
  command: process.execPath,
  args: ['--version']
};
await mkdir(dirname(legacyRegistry), { recursive: true });
await writeFile(
  legacyRegistry,
  JSON.stringify({
    servers: [
      {
        name: 'dyontop',
        command: join(oldEngine, 'runtime', 'bin', javaName),
        args: [
          `-Ddyontop.home=${oldEngine}`,
          `-Ddyontop.data=${join(profile, 'engine-data')}`,
          '-jar',
          join(oldEngine, 'workspace-cli.jar'),
          'agent',
          'mcp',
          '--project',
          '.',
          '--import-dir',
          '.'
        ]
      },
      customServer
    ]
  })
);

const running = child => child.exitCode === null && child.signalCode === null;

function cli(args, input, cwd) {
  const script = join(resources, 'app.asar.unpacked', 'out', 'cli', 'index.js');
  const executable = linux ? runtime : join(resources, 'bin', 'dyontop-studio-cli.exe');
  const result = spawnSync(executable, linux ? [script, ...args] : args, {
    input,
    cwd,
    encoding: 'utf8',
    timeout: 45000,
    env: {
      ...environment,
      ELECTRON_RUN_AS_NODE: '1',
      DYONTOP_STUDIO_PROFILE: profile,
      DYONTOP_STUDIO_APP_EXECUTABLE: runtime,
      DYONTOP_STUDIO: '1'
    }
  });
  assert.equal(result.status, 0, result.error?.message || result.stderr);
  return result.stdout;
}

function verifyTools() {
  const registered = JSON.parse(cli(['mcp', 'list', '--json'])).result.servers;
  const dyontop = registered.find(server => server.name === 'dyontop');
  assert.ok(dyontop, 'Studio should discover the packaged MCP server');
  const calls = [
    [
      'initialize',
      {
        protocolVersion: '2024-11-05',
        capabilities: {},
        clientInfo: { name: 'studio-smoke', version: '1' }
      }
    ],
    ['tools/list', {}],
    ['tools/call', { name: 'workspace_graph', arguments: {} }],
    ['tools/call', { name: 'workspace_document_review', arguments: {} }]
  ];
  const input = calls
    .map(([method, params], id) => JSON.stringify({ jsonrpc: '2.0', id, method, params }))
    .join('\n');
  const output = cli(
    ['mcp', 'exec', dyontop.id, '--agent', 'codex', '--outside-workspace'],
    input + '\n',
    sampleProject
  );
  const [hello, tools, graph, documents] = output
    .trim()
    .split('\n')
    .map(line => JSON.parse(line));
  assert.equal(hello.result.serverInfo.name, 'dyontop-workspace');
  const names = tools.result.tools.map(tool => tool.name);
  for (const name of ['workspace_build_vkg', 'workspace_draft_action', 'workspace_preflight']) {
    assert.ok(names.includes(name), `Missing MCP tool ${name}`);
  }
  assert.ok(!names.includes('workspace_apply'));
  assert.match(JSON.stringify(graph.result), /Pump P-17/);
  assert.match(JSON.stringify(documents.result), /Site installation\.pdf/);
  assert.match(JSON.stringify(documents.result), /Service handover\.docx/);
}

async function openDesktop(extraArgs = []) {
  const portReservation = createServer();
  portReservation.listen(0, '127.0.0.1');
  await once(portReservation, 'listening');
  const { port } = portReservation.address();
  await new Promise(resolveClose => portReservation.close(resolveClose));
  const output = await open(desktopLog, 'a');
  let child;
  try {
    child = spawn(
      app,
      [
        `--remote-debugging-port=${port}`,
        '--lang=en-US',
        `--proxy-server=${proxyUrl}`,
        '--proxy-bypass-list=127.0.0.1;localhost;<local>',
        ...extraArgs,
        ...(linux ? ['--ozone-platform=x11', '--no-sandbox'] : [])
      ],
      { cwd: dirname(app), env: environment, stdio: ['ignore', output.fd, output.fd] }
    );
  } finally {
    await output.close();
  }
  try {
    const deadline = Date.now() + 60000;
    for (;;) {
      if (!running(child) || Date.now() > deadline) {
        throw new Error('Dynamic Ontop Studio did not start');
      }
      try {
        const response = await fetch(`http://127.0.0.1:${port}/json/list`, {
          signal: AbortSignal.timeout(3000)
        });
        if ((await response.json()).some(target => target.type === 'page')) break;
      } catch {
        // Chromium has yet to publish its debugging endpoint.
      }
      await delay(200);
    }
    const browser = await chromium.connectOverCDP(`http://127.0.0.1:${port}`);
    const [page] = browser.contexts()[0].pages();
    page.setDefaultTimeout(30000);
    await page.getByRole('button', { name: 'Settings', exact: true }).waitFor({ timeout: 30000 });
    assert.equal(await page.title(), 'Dynamic Ontop Studio');
    return { child, browser, page };
  } catch (error) {
    child.kill();
    throw error;
  }
}

async function closeDesktop({ child, browser, page }) {
  const exited = once(child, 'exit');
  void page.evaluate(() => {
    void window.api.app.quit();
  }).catch(() => {});
  await Promise.race([exited, delay(12000, undefined, { ref: false })]);
  if (running(child)) {
    child.kill();
    await Promise.race([exited, delay(5000, undefined, { ref: false })]);
  }
  await Promise.race([browser.close(), delay(5000, undefined, { ref: false })]);
}

async function assertNoOrcaWorktreeArtifacts(dir) {
  let entries;
  try {
    entries = await readdir(dir, { withFileTypes: true });
  } catch {
    return;
  }
  for (const entry of entries) {
    assert.ok(
      !entry.name.toLowerCase().startsWith('.orca'),
      `Forbidden worktree artifact found in ${dir}: ${entry.name}`
    );
    if (entry.isDirectory()) {
      await assertNoOrcaWorktreeArtifacts(join(dir, entry.name));
    }
  }
}

async function cleanupTestDaemons() {
  if (!linux) return;
  const daemonDir = join(profile, 'daemon');
  let names;
  try {
    names = await readdir(daemonDir);
  } catch {
    return;
  }
  for (const name of names) {
    if (!/^daemon-v\d+\.pid$/.test(name)) continue;
    try {
      const raw = (await readFile(join(daemonDir, name), 'utf8')).trim();
      const pid = /^\d+$/.test(raw) ? Number(raw) : Number(JSON.parse(raw)?.pid);
      if (!Number.isInteger(pid) || pid <= 1) continue;
      const envBytes = await readFile(`/proc/${pid}/environ`, 'utf8').catch(() => '');
      if (envBytes.includes(scratch)) {
        process.kill(pid, 'SIGTERM');
      }
    } catch {
      // Daemon already exited.
    }
  }
  const runtimeHash = createHash('sha256').update(daemonDir).digest('hex').slice(0, 12);
  await rm(join(`/tmp/.dyontop-daemon-${uid}`, runtimeHash), { recursive: true, force: true }).catch(() => {});
}

async function verifyPtyAndDaemon(page) {
  if (!linux) return;
  const spawned = await page.evaluate(
    cwd => window.api.pty.spawn({ cols: 120, rows: 32, cwd, shellOverride: '/bin/sh' }),
    sampleProject
  );
  assert.ok(spawned?.id, 'PTY spawn should return a terminal id');
  const command =
    `which orca > "${ptyReport}" 2>&1; ` +
    `orca >> "${ptyReport}" 2>&1; ` +
    `echo "---ENV---" >> "${ptyReport}"; ` +
    `env >> "${ptyReport}"; ` +
    `echo __PTY_DONE__ > "${ptyDone}"\n`;
  await page.evaluate(
    ({ id, data }) => {
      window.api.pty.write(id, data, 'programmatic');
    },
    { id: spawned.id, data: command }
  );
  const deadline = Date.now() + 20000;
  while (!existsSync(ptyDone) && Date.now() < deadline) {
    await delay(150);
  }
  assert.ok(existsSync(ptyDone), 'PTY command did not finish in time');
  await page.evaluate(id => window.api.pty.kill(id), spawned.id).catch(() => {});

  const report = await readFile(ptyReport, 'utf8');
  assert.ok(!report.includes('POISON_SHIM_RAN'), `Foreign linux-orca-cli-shim was executed:\n${report}`);
  assert.ok(report.includes(join(fakeHostBin, 'orca')), `which orca did not resolve to fake host orca:\n${report}`);
  assert.ok(report.includes('REAL_HOST_ORCA_OK'), `Host orca output missing:\n${report}`);
  const envSection = report.split('\n---ENV---\n')[1] || '';
  const envLines = envSection.split('\n').filter(Boolean);
  const leakedVars = envLines.filter(line => /^(?:ORCA|STABLY)_/i.test(line));
  assert.deepEqual(leakedVars, [], `PTY leaked forbidden env vars: ${leakedVars.join(', ')}`);
  const termProgram = envLines.find(line => line.startsWith('TERM_PROGRAM='));
  assert.equal(
    termProgram,
    'TERM_PROGRAM=Dynamic Ontop Studio',
    `Unexpected TERM_PROGRAM: ${termProgram}\nPTY report:\n${report}`
  );

  // Verify daemon /proc/<pid>/comm and socket path isolation.
  const daemonDir = join(profile, 'daemon');
  const pidFiles = (await readdir(daemonDir)).filter(name => /^daemon-v\d+\.pid$/.test(name));
  assert.ok(pidFiles.length > 0, `Expected daemon PID file in ${daemonDir}`);
  const rawPid = (await readFile(join(daemonDir, pidFiles[0]), 'utf8')).trim();
  const daemonPid = /^\d+$/.test(rawPid) ? Number(rawPid) : Number(JSON.parse(rawPid)?.pid);
  assert.ok(Number.isInteger(daemonPid) && daemonPid > 1, `Invalid daemon PID: ${rawPid}`);
  const comm = (await readFile(`/proc/${daemonPid}/comm`, 'utf8')).trim();
  assert.equal(comm, 'dyontop-agents', `Expected daemon comm dyontop-agents, got ${comm}`);

  const expectedSocketPrefix = `${`.dyontop-daemon-${uid}`}`;
  const candidateRoots = [join(tmp, expectedSocketPrefix), `/tmp/${expectedSocketPrefix}`];
  const runtimeHash = createHash('sha256').update(daemonDir).digest('hex').slice(0, 12);
  let foundSocketPath = '';
  // Prefer socketPath from daemon PID record if JSON, otherwise match hashed runtime subdir.
  try {
    const parsed = JSON.parse(rawPid);
    if (typeof parsed?.socketPath === 'string' && parsed.socketPath.includes(expectedSocketPrefix)) {
      if (existsSync(parsed.socketPath)) foundSocketPath = parsed.socketPath;
    }
  } catch {
    // Plain numeric PID file.
  }
  if (!foundSocketPath) {
    for (const root of candidateRoots) {
      if (!existsSync(root)) continue;
      const hashDir = join(root, runtimeHash);
      const searchDirs = existsSync(hashDir)
        ? [hashDir]
        : (await readdir(root).catch(() => [])).map(sub => join(root, sub));
      for (const dir of searchDirs) {
        const items = await readdir(dir).catch(() => []);
        const sock = items.find(item => /^daemon-v\d+\.sock$/.test(item));
        if (sock) {
          foundSocketPath = join(dir, sock);
          break;
        }
      }
      if (foundSocketPath) break;
    }
  }
  assert.ok(foundSocketPath, `Expected daemon-v*.sock inside ${candidateRoots.join(' or ')}`);
  assert.ok(!foundSocketPath.includes('.orca-daemon-'), `Daemon socket used forbidden Orca path: ${foundSocketPath}`);
  console.log(`[guardrail-3] PASS: PTY kept host orca, zero ORCA_* env vars, TERM_PROGRAM=Dynamic Ontop Studio, daemon comm=dyontop-agents, socket=${foundSocketPath}.`);
}

let desktop;
const firstOpenedAt = Date.now();
try {
  desktop = await openDesktop();
  console.log('The packaged Dynamic Ontop Studio desktop opened.');
  // Verify safe one-time migration inside Studio's own profile directory.
  assert.ok(existsSync(registry), 'Expected Studio MCP registry at <profile>/mcp-servers/.dyontop/bot-tools.json');
  assert.ok(!existsSync(legacyRegistry), 'Expected legacy <profile>/mcp-servers/.orca/bot-tools.json to be migrated');
  await desktop.page.getByRole('dialog', { name: 'Dynamic Ontop Studio' }).waitFor();
  const skip = desktop.page.getByRole('button', { name: 'Set up later' });
  await skip.click({ timeout: 15000 });
  await desktop.page.getByText('Start a chat with Codex', { exact: true }).waitFor();
  const tour = desktop.page.getByRole('button', { name: 'Skip tour' });
  if (await tour.isVisible()) await tour.click();
  await desktop.page.getByText('Dyn Ontop Studio', { exact: true }).first().waitFor();
  const bodyText = await desktop.page.locator('body').innerText();
  assert.ok(!/\bOrca\b/.test(bodyText), `Visible main UI leaked Orca copy: ${bodyText.slice(0, 400)}`);
  const icon = desktop.page.locator('img.titlebar-logo:visible').first();
  await icon.waitFor();
  assert.equal(await icon.evaluate(img => img.naturalWidth), 256);
  const shortcutFile = await desktop.page.evaluate(() => window.api.keybindings.ensureFile());
  assert.equal(resolve(shortcutFile.path), join(profile, 'keybindings.json'));
  await mkdir(unconfiguredProject);
  for (const [path, displayName] of [
    [sampleProject, 'Maintenance example'],
    [unconfiguredProject, 'Second project']
  ]) {
    const added = await desktop.page.evaluate(
      args => window.api.repos.add(args),
      { path, displayName, kind: 'folder' }
    );
    assert.ok(added.repo, added.error);
  }
  const ontologyButton = desktop.page.getByRole('button', { name: 'Ontology · Maintenance example', exact: true }).first();
  await ontologyButton.click();
  const ontology = desktop.page.getByRole('region', { name: 'Maintenance example · Dynamic ontology' });
  await ontology.locator('[data-workbench-module="sources"]').waitFor();
  await ontology.locator('[data-workbench-module="ontology"]').click();
  await ontology.getByText('Pump P-17', { exact: true }).first().waitFor();
  await ontology.getByLabel('Riverside Plant', { exact: true }).click();
  await ontology.getByRole('heading', { name: 'Riverside Plant', exact: true }).waitFor();
  await ontology.getByRole('button', { name: 'Explore neighbors' }).click();
  await ontology.getByText('Reading the ontology…', { exact: true }).waitFor({ state: 'hidden' });
  await ontology.getByLabel('Pump P-17', { exact: true }).waitFor();
  await ontology.getByText('Actions on this object', { exact: true }).waitFor();
  if (process.env.DYONTOP_SMOKE_SCREENSHOT) {
    await desktop.page.screenshot({ path: process.env.DYONTOP_SMOKE_SCREENSHOT });
  }
  await ontology.getByRole('tab', { name: 'SPARQL' }).click();
  await ontology.locator('.monaco-editor').getByText(/SELECT.*\?item.*\?type/).first().waitFor();
  await ontology.getByRole('button', { name: 'Run query' }).click();
  await ontology.getByRole('columnheader', { name: 'item' }).waitFor();
  await ontology.getByRole('button', { name: 'SQL plan' }).click();
  await ontology.getByLabel('Query result').locator('pre').waitFor();
  await ontology.locator('[data-workbench-module="actions"]').click();
  await ontology.getByRole('button', { name: 'Start SPARQL endpoint' }).click();
  const address = ontology.getByLabel('SPARQL endpoint URL');
  const startupError = ontology.getByRole('alert').filter({ hasText: /\S/ });
  await address.or(startupError).first().waitFor({ timeout: 70000 });
  if (!await address.isVisible()) assert.fail(await startupError.first().textContent());
  const endpoint = new URL(await address.inputValue());
  endpoint.searchParams.set('query', 'ASK { <https://example.org/maintenance/pump-p17> a <https://example.org/maintenance/Equipment> }');
  const reply = await fetch(endpoint, { headers: { Accept: 'application/sparql-results+json' }, signal: AbortSignal.timeout(10000) });
  assert.equal(reply.status, 200);
  assert.equal((await reply.json()).boolean, true);
  await ontology.getByRole('button', { name: 'Stop SPARQL endpoint' }).click();
  await address.waitFor({ state: 'hidden' });
  for (let attempt = 0; ; attempt++) {
    try {
      await fetch(endpoint, { signal: AbortSignal.timeout(1000) });
    } catch {
      break;
    }
    assert.ok(attempt < 20, 'The Studio endpoint is still serving after Stop');
    await delay(250);
  }
  console.log('The Studio editor ran a real Ontop query and SQL plan, then started and stopped its local endpoint.');
  const secondButton = desktop.page.getByRole('button', { name: 'Ontology · Second project', exact: true }).first();
  await secondButton.click();
  const second = desktop.page.getByRole('region', { name: 'Second project · Dynamic ontology' });
  await second.locator('[data-workbench-module="ontology"]').click();
  await second.getByRole('tab', { name: 'Project configuration' }).waitFor();
  assert.equal(await second.getByRole('tab', { name: 'Objects and Actions' }).isDisabled(), true);
  assert.equal(await second.getByText('Pump P-17', { exact: true }).count(), 0);
  await second.getByRole('textbox', { name: 'Default SPARQL query', exact: true }).fill('ontology/project.rq');
  await second.getByRole('button', { name: 'Save project configuration' }).click();
  await second.getByText('Saved in this project.', { exact: true }).waitFor();
  await second.getByRole('button', { name: 'Edit Default SPARQL query', exact: true }).click();
  await second.getByRole('textbox', { name: 'Default SPARQL query content' }).fill('ASK { <urn:second> ?p ?o }');
  await second.getByRole('button', { name: 'Save file', exact: true }).click();
  await second.getByText('Saved in this project.', { exact: true }).waitFor();
  assert.equal(await readFile(join(unconfiguredProject, 'ontology', 'project.rq'), 'utf8'), 'ASK { <urn:second> ?p ?o }');
  assert.equal(JSON.parse(await readFile(join(sampleProject, 'dyontop.json'), 'utf8')).workspace, 'Maintenance graph.zip');
  await ontologyButton.click();
  await ontology.locator('[data-workbench-module="ontology"]').click();
  await ontology.getByText('Pump P-17', { exact: true }).first().waitFor();
  console.log('Two project rows opened separate ontologies and saved changes only in the second project.');

  const composer = desktop.page.locator('[data-native-chat-prompt-editor="true"]');
  await composer.pressSequentially('/');
  await desktop.page.getByText('/clear', { exact: true }).waitFor();
  await desktop.page.getByText('/model', { exact: true }).waitFor();
  await composer.press('Escape');
  await composer.press('Backspace');

  await composer.pressSequentially('/mcp');
  await composer.press('Enter');
  const mcpTray = desktop.page.locator('[data-native-chat-mcp-tray]');
  if (!(await mcpTray.isVisible({ timeout: 1500 }).catch(() => false))) {
    await composer.press('Enter');
  }
  await mcpTray.waitFor({ timeout: 10000 });
  await delay(600);
  const mcpTrayText = (await mcpTray.textContent()) || '';
  assert.ok(!/\bOrca\b/.test(mcpTrayText), `MCP tray leaked Orca text: ${mcpTrayText}`);
  console.log(`Verified /mcp tray opened without Orca text: ${mcpTrayText.slice(0, 160)}`);
  const mcpClose = mcpTray.getByRole('button', { name: 'Close', exact: true });
  if (await mcpClose.isVisible().catch(() => false)) {
    await mcpClose.click();
  } else {
    await desktop.page.keyboard.press('Escape');
  }
  await mcpTray.waitFor({ state: 'hidden', timeout: 5000 }).catch(() => {});
  console.log('Verified /mcp tray opened without Orca text (compiled badge maps orca source to Studio).');

  await desktop.page.getByRole('button', { name: 'New bot', exact: true }).last().click();
  const dialog = desktop.page.getByRole('dialog', { name: 'New bot' });
  await dialog.getByRole('textbox', { name: 'Name', exact: true }).fill('Dynamic Ontop test bot');
  await dialog.getByRole('button', { name: /^Create/ }).click();
  await dialog.waitFor({ state: 'hidden' });
  await desktop.page.getByText('Dynamic Ontop test bot', { exact: true }).first().waitFor();
  console.log('Created a native Bot after checking Codex commands.');

  await verifyPtyAndDaemon(desktop.page);
  verifyTools();
  console.log('The bundled MCP server returned the ontology and both document sources.');
  const initialRegistry = await readFile(registry, 'utf8');
  const savedServers = JSON.parse(initialRegistry).servers;
  assert.equal(savedServers[0].command, join(resources, 'dyontop-engine', 'runtime', 'bin', javaName));
  assert.deepEqual(savedServers[1], customServer);

  // Stay alive past the 15s deferred plugin marketplace seed timer before closing.
  const remainingMs = 16500 - (Date.now() - firstOpenedAt);
  if (remainingMs > 0) {
    await delay(remainingMs);
  }
  await closeDesktop(desktop);
  console.log('The first desktop instance closed.');

  desktop = await openDesktop();
  await desktop.page.getByText('Dynamic Ontop test bot', { exact: true }).first().waitFor();
  await desktop.page.getByRole('button', { name: 'Ontology · Second project', exact: true }).first().click();
  await desktop.page.getByRole('region', { name: 'Second project · Dynamic ontology' }).getByText('dyontop.json', { exact: true }).first().waitFor();
  assert.equal(await readFile(registry, 'utf8'), initialRegistry);
  await closeDesktop(desktop);
  desktop = undefined;

  // Guardrail 2: exact recursive SHA-256 snapshot equality across all host Orca and personal AI CLI dirs.
  const afterSnapshot = await captureSnapshot();
  assert.deepEqual(afterSnapshot, beforeSnapshot, 'Host Orca or personal AI CLI files changed!');
  await assertNoOrcaWorktreeArtifacts(sampleProject);
  await assertNoOrcaWorktreeArtifacts(unconfiguredProject);
  console.log(`[guardrail-2] PASS: ${Object.keys(beforeSnapshot).length} seeded host Orca & AI CLI paths matched exact SHA-256 snapshot with zero changes.`);

  // Guardrail 4: zero outbound requests to orca.dev / onorca.dev / posthog.com / stablyai/orca and zero Orca gh calls.
  const forbiddenTraffic = outboundRequests.filter(entry => /(?:orca\.dev|onorca\.dev|posthog\.com|stablyai\/orca)/i.test(entry));
  assert.deepEqual(forbiddenTraffic, [], `Forbidden outbound requests observed: ${forbiddenTraffic.join(', ')}`);
  const ghCalls = existsSync(ghInvokedLog)
    ? (await readFile(ghInvokedLog, 'utf8')).split('\n').map(line => line.trim()).filter(Boolean)
    : [];
  const forbiddenGhCalls = ghCalls.filter(line => /(?:stablyai|orca|starred)/i.test(line));
  assert.deepEqual(forbiddenGhCalls, [], `Studio invoked gh for Orca/Star-Nag: ${forbiddenGhCalls.join(' | ')}`);
  console.log(
    `[guardrail-4] PASS: zero forbidden outbound requests (observed ${outboundRequests.length} total) ` +
    `and zero Orca/Star-Nag gh calls (${ghCalls.length} benign local gh probe(s): ${ghCalls.join(' | ') || 'none'}).`
  );

  await new Promise(resolveWrite => process.stdout.write(
    'Dynamic Ontop Studio identity, ontology, Bot persistence, and all 4 Orca isolation guardrails passed.\n',
    resolveWrite
  ));
} catch (error) {
  const log = await readFile(desktopLog, 'utf8').catch(() => '');
  if (log) console.error(log.slice(-6000));
  throw error;
} finally {
  if (desktop && running(desktop.child)) await closeDesktop(desktop);
  await cleanupTestDaemons();
  proxyServer.close();
  await rm(scratch, { recursive: true, force: true, maxRetries: 10, retryDelay: 250 });
}
process.exit(0);
