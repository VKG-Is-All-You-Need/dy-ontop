import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { once } from 'node:events';
import { mkdir, mkdtemp, open, readFile, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { chromium } from 'playwright-core';

const app = resolve(process.argv[2]);
const linux = process.platform === 'linux';
const scratch = await mkdtemp(join(process.env.DYONTOP_SMOKE_PARENT || tmpdir(), 'dyontop-desktop-smoke-'));
const home = join(scratch, 'home');
const config = join(scratch, 'config');
const profile = join(config, 'Dy-Ontop Studio');
const registry = join(profile, 'mcp-servers', '.orca', 'bot-tools.json');
const desktopLog = join(scratch, 'desktop.log');
const personal = join(home, '.codex', 'config.toml');
const savedConfig = '# Existing Codex preferences\nmodel = "gpt-5"\n';
const environment = {
  ...process.env,
  HOME: home, USERPROFILE: home, CODEX_HOME: dirname(personal),
  ...(linux ? { XDG_CONFIG_HOME: config } : { APPDATA: config }),
  XDG_CACHE_HOME: join(scratch, 'cache'), LOCALAPPDATA: join(scratch, 'local'),
  XDG_DATA_HOME: join(scratch, 'data'), ORCA_BACKGROUND_LAUNCH: '1'
};
await mkdir(dirname(personal), { recursive: true });
await writeFile(personal, savedConfig);

const running = child => child.exitCode === null && child.signalCode === null;

function cli(args, input) {
  const script = join(dirname(app), 'resources', 'app.asar.unpacked', 'out', 'cli', 'index.js');
  const result = spawnSync(app, [script, ...args], {
    input, encoding: 'utf8', timeout: 45000,
    env: {
      ...environment, ELECTRON_RUN_AS_NODE: '1', ORCA_USER_DATA_PATH: profile,
      ORCA_APP_EXECUTABLE: app, DYONTOP_STUDIO: '1'
    }
  });
  assert.equal(result.status, 0, result.error?.message || result.stderr);
  return result.stdout;
}

function verifyTools() {
  const registered = JSON.parse(cli(['mcp', 'list', '--json'])).result.servers;
  const dyontop = registered.find(server => server.name === 'dyontop');
  assert.ok(dyontop, 'Orca should discover the packaged server');
  const calls = [
    ['initialize', {
      protocolVersion: '2024-11-05', capabilities: {}, clientInfo: { name: 'studio-smoke', version: '1' }
    }],
    ['tools/list', {}],
    ['tools/call', { name: 'workspace_graph', arguments: {} }],
    ['tools/call', { name: 'workspace_document_review', arguments: {} }]
  ];
  const input = calls.map(([method, params], id) => JSON.stringify({ jsonrpc: '2.0', id, method, params })).join('\n');
  const output = cli(['mcp', 'exec', dyontop.id, '--agent', 'codex', '--outside-workspace'], input + '\n');
  const [hello, tools, graph, documents] = output.trim().split('\n').map(line => JSON.parse(line));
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

async function openDesktop() {
  const portReservation = createServer();
  portReservation.listen(0, '127.0.0.1');
  await once(portReservation, 'listening');
  const { port } = portReservation.address();
  await new Promise(resolve => portReservation.close(resolve));
  const output = await open(desktopLog, 'a');
  let child;
  try {
    child = spawn(app, [
      `--remote-debugging-port=${port}`, '--lang=en-US', ...(linux ? ['--ozone-platform=x11', '--no-sandbox'] : [])
    ], { cwd: dirname(app), env: environment, stdio: ['ignore', output.fd, output.fd] });
  } finally {
    await output.close();
  }
  try {
    const deadline = Date.now() + 60000;
    for (;;) {
      if (!running(child) || Date.now() > deadline) throw new Error('Orca desktop did not start');
      try {
        const response = await fetch(`http://127.0.0.1:${port}/json/list`, { signal: AbortSignal.timeout(3000) });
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
    return { child, browser, page };
  } catch (error) {
    child.kill();
    throw error;
  }
}

async function closeDesktop({ child, browser, page }) {
  const exited = once(child, 'exit');
  void page.evaluate(() => { void window.api.app.quit(); }).catch(() => {});
  await Promise.race([exited, delay(12000, undefined, { ref: false })]);
  if (running(child)) {
    child.kill();
    await Promise.race([exited, delay(5000, undefined, { ref: false })]);
  }
  await Promise.race([browser.close(), delay(5000, undefined, { ref: false })]);
}

let desktop;
try {
  desktop = await openDesktop();
  console.log('The packaged Orca desktop opened.');
  const skip = desktop.page.getByRole('button', { name: 'Set up later' });
  await skip.click({ timeout: 15000 });
  await desktop.page.getByText('Start a chat with Codex', { exact: true }).waitFor();
  const tour = desktop.page.getByRole('button', { name: 'Skip tour' });
  if (await tour.isVisible()) await tour.click();
  const composer = desktop.page.locator('[data-native-chat-prompt-editor="true"]');
  await composer.pressSequentially('/');
  await desktop.page.getByText('/clear', { exact: true }).waitFor();
  await desktop.page.getByText('/model', { exact: true }).waitFor();
  await composer.press('Escape');
  await composer.press('Backspace');
  await desktop.page.getByRole('button', { name: 'New bot', exact: true }).last().click();
  const dialog = desktop.page.getByRole('dialog', { name: 'New bot' });
  await dialog.getByRole('textbox', { name: 'Name', exact: true }).fill('Dy-Ontop test bot');
  await dialog.getByRole('button', { name: /^Create/ }).click();
  await dialog.waitFor({ state: 'hidden' });
  await desktop.page.getByText('Dy-Ontop test bot', { exact: true }).first().waitFor();
  console.log('Created a native Orca Bot after checking Codex commands.');
  verifyTools();
  console.log('The bundled MCP server returned the ontology and both document sources.');
  const initialRegistry = await readFile(registry, 'utf8');
  await closeDesktop(desktop);
  console.log('The first desktop instance closed.');
  desktop = await openDesktop();
  await desktop.page.getByText('Dy-Ontop test bot', { exact: true }).first().waitFor();
  assert.equal(await readFile(registry, 'utf8'), initialRegistry);
  assert.equal(await readFile(personal, 'utf8'), savedConfig);
  await new Promise(resolve => process.stdout.write(
    'Orca desktop, native Bot persistence, real Dy-Ontop tools, and CLI profile isolation passed.\n',
    resolve
  ));
} catch (error) {
  const log = await readFile(desktopLog, 'utf8').catch(() => '');
  if (log) console.error(log.slice(-6000));
  throw error;
} finally {
  if (desktop && running(desktop.child)) await closeDesktop(desktop);
  await rm(scratch, { recursive: true, force: true, maxRetries: 10, retryDelay: 250 });
}
// A detached native Agent daemon may keep a renderer connection open across app quits.
process.exit(0);
