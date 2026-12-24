import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { once } from 'node:events';
import { mkdir, mkdtemp, open, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { chromium } from 'playwright-core';

const app = resolve(process.argv[2]);
const linux = process.platform === 'linux';
const runtime = linux ? app : join(dirname(app), 'runtime', 'Dynamic Ontop Studio.exe');
const resources = join(dirname(runtime), 'resources');
const scratch = await mkdtemp(join(process.env.DYONTOP_SMOKE_PARENT || tmpdir(), 'dyontop-desktop-smoke-'));
const home = join(scratch, 'home');
const config = join(scratch, 'config');
const profile = join(config, 'Dy-Ontop Studio');
const sampleProject = join(linux ? join(scratch, 'data', 'dyontop-studio') : profile, 'Maintenance example');
const unconfiguredProject = join(scratch, 'second-project');
const registry = join(profile, 'mcp-servers', '.orca', 'bot-tools.json');
const desktopLog = join(scratch, 'desktop.log');
const personal = join(home, '.codex', 'config.toml');
const stockProfile = join(config, 'Orca');
const stockConfig = join(home, '.orca');
const stockCache = join(scratch, 'local', 'Orca');
const savedConfig = '# Existing Codex preferences\nmodel = "gpt-5"\n';
const existingOrca = '{"existingOrcaConfiguration":true}\n';
const environment = {
  ...process.env,
  HOME: home, USERPROFILE: home, CODEX_HOME: dirname(personal),
  ...(linux ? { XDG_CONFIG_HOME: config } : { APPDATA: config }),
  XDG_CACHE_HOME: join(scratch, 'cache'), LOCALAPPDATA: join(scratch, 'local'),
  XDG_DATA_HOME: join(scratch, 'data'), ORCA_BACKGROUND_LAUNCH: '1',
  ORCA_USER_DATA_PATH: stockProfile
};
await mkdir(dirname(personal), { recursive: true });
await writeFile(personal, savedConfig);
for (const directory of [stockProfile, stockConfig, stockCache]) {
  await mkdir(directory, { recursive: true });
  await writeFile(join(directory, 'keybindings.json'), existingOrca);
}

const oldEngine = join(scratch, 'previous-build', 'dyontop-engine');
const javaName = linux ? 'java' : 'java.exe';
const customServer = {
  id: '643ea941-0dd5-4ef1-a35d-5f399b41e228',
  name: 'custom', command: process.execPath, args: ['--version']
};
await mkdir(dirname(registry), { recursive: true });
await writeFile(registry, JSON.stringify({
  servers: [
    {
      name: 'dyontop',
      command: join(oldEngine, 'runtime', 'bin', javaName),
      args: [
        `-Ddyontop.home=${oldEngine}`, `-Ddyontop.data=${join(profile, 'engine-data')}`,
        '-jar', join(oldEngine, 'workspace-cli.jar'),
        'agent', 'mcp', '--project', '.', '--import-dir', '.'
      ]
    },
    customServer
  ]
}));

const running = child => child.exitCode === null && child.signalCode === null;

function cli(args, input, cwd) {
  const script = join(resources, 'app.asar.unpacked', 'out', 'cli', 'index.js');
  const executable = linux ? runtime : join(resources, 'bin', 'orca.exe');
  const result = spawnSync(executable, linux ? [script, ...args] : args, {
    input, cwd, encoding: 'utf8', timeout: 45000,
    env: {
      ...environment, ELECTRON_RUN_AS_NODE: '1', ORCA_USER_DATA_PATH: profile,
      ORCA_APP_EXECUTABLE: runtime, DYONTOP_STUDIO: '1'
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
  const output = cli(['mcp', 'exec', dyontop.id, '--agent', 'codex', '--outside-workspace'], input + '\n', sampleProject);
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

async function openDesktop(extraArgs = []) {
  const portReservation = createServer();
  portReservation.listen(0, '127.0.0.1');
  await once(portReservation, 'listening');
  const { port } = portReservation.address();
  await new Promise(resolve => portReservation.close(resolve));
  const output = await open(desktopLog, 'a');
  let child;
  try {
    child = spawn(app, [
      `--remote-debugging-port=${port}`, '--lang=en-US', ...extraArgs,
      ...(linux ? ['--ozone-platform=x11', '--no-sandbox'] : [])
    ], { cwd: dirname(app), env: environment, stdio: ['ignore', output.fd, output.fd] });
  } finally {
    await output.close();
  }
  try {
    const deadline = Date.now() + 60000;
    for (;;) {
      if (!running(child) || Date.now() > deadline) throw new Error('Dynamic Ontop Studio did not start');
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
    assert.equal(await page.title(), 'Dynamic Ontop Studio');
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
  console.log('The packaged Dynamic Ontop Studio desktop opened.');
  await desktop.page.getByRole('dialog', { name: 'Dynamic Ontop Studio' }).waitFor();
  const skip = desktop.page.getByRole('button', { name: 'Set up later' });
  await skip.click({ timeout: 15000 });
  await desktop.page.getByText('Start a chat with Codex', { exact: true }).waitFor();
  const tour = desktop.page.getByRole('button', { name: 'Skip tour' });
  if (await tour.isVisible()) await tour.click();
  await desktop.page.getByText('Dyn Ontop Studio', { exact: true }).first().waitFor();
  const icon = desktop.page.locator('img.titlebar-logo:visible').first();
  await icon.waitFor();
  assert.equal(await icon.evaluate(img => img.naturalWidth), 256);
  const shortcutFile = await desktop.page.evaluate(() => window.api.keybindings.ensureFile());
  assert.equal(resolve(shortcutFile.path), join(profile, 'keybindings.json'));
  await mkdir(unconfiguredProject);
  for (const [path, displayName] of [[sampleProject, 'Maintenance example'], [unconfiguredProject, 'Second project']]) {
    const added = await desktop.page.evaluate(
      args => window.api.repos.add(args), { path, displayName, kind: 'folder' }
    );
    assert.ok(added.repo, added.error);
  }
  const ontologyButton = desktop.page.getByRole('button', { name: 'Ontology · Maintenance example', exact: true }).first();
  await ontologyButton.click();
  const ontology = desktop.page.getByRole('dialog', { name: 'Maintenance example · Dynamic ontology' });
  await ontology.getByText('Pump P-17', { exact: true }).first().waitFor();
  await ontology.getByLabel('Riverside Plant', { exact: true }).click();
  await ontology.getByRole('heading', { name: 'Riverside Plant', exact: true }).waitFor();
  await ontology.getByRole('button', { name: 'Explore neighbors' }).click();
  await ontology.getByText('Reading the ontology…', { exact: true }).waitFor({ state: 'hidden' });
  await ontology.getByLabel('Pump P-17', { exact: true }).waitFor();
  await ontology.getByText('Actions on this object', { exact: true }).waitFor();
  if (process.env.DYONTOP_SMOKE_SCREENSHOT) await desktop.page.screenshot({ path: process.env.DYONTOP_SMOKE_SCREENSHOT });
  await ontology.getByRole('tab', { name: 'SPARQL' }).click();
  await ontology.locator('.monaco-editor').getByText(/SELECT.*\?item.*\?type/).first().waitFor();
  await ontology.getByRole('button', { name: 'Run query' }).click();
  await ontology.getByRole('columnheader', { name: 'item' }).waitFor();
  await ontology.getByRole('button', { name: 'SQL plan' }).click();
  await ontology.getByLabel('Query result').locator('pre').waitFor();
  await ontology.getByRole('tab', { name: 'Services' }).click();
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
  await ontology.getByRole('button', { name: 'Close', exact: true }).click();
  const secondButton = desktop.page.getByRole('button', { name: 'Ontology · Second project', exact: true }).first();
  await secondButton.click();
  const second = desktop.page.getByRole('dialog', { name: 'Second project · Dynamic ontology' });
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
  await second.getByRole('button', { name: 'Close', exact: true }).click();
  await ontologyButton.click();
  await ontology.getByText('Pump P-17', { exact: true }).first().waitFor();
  await ontology.getByRole('button', { name: 'Close', exact: true }).click();
  console.log('Two project rows opened separate ontologies and saved changes only in the second project.');
  const composer = desktop.page.locator('[data-native-chat-prompt-editor="true"]');
  await composer.pressSequentially('/');
  await desktop.page.getByText('/clear', { exact: true }).waitFor();
  await desktop.page.getByText('/model', { exact: true }).waitFor();
  await composer.press('Escape');
  await composer.press('Backspace');
  await desktop.page.getByRole('button', { name: 'New bot', exact: true }).last().click();
  const dialog = desktop.page.getByRole('dialog', { name: 'New bot' });
  await dialog.getByRole('textbox', { name: 'Name', exact: true }).fill('Dynamic Ontop test bot');
  await dialog.getByRole('button', { name: /^Create/ }).click();
  await dialog.waitFor({ state: 'hidden' });
  await desktop.page.getByText('Dynamic Ontop test bot', { exact: true }).first().waitFor();
  console.log('Created a native Orca Bot after checking Codex commands.');
  verifyTools();
  console.log('The bundled MCP server returned the ontology and both document sources.');
  const initialRegistry = await readFile(registry, 'utf8');
  const savedServers = JSON.parse(initialRegistry).servers;
  assert.equal(savedServers[0].command, join(resources, 'dyontop-engine', 'runtime', 'bin', javaName));
  assert.deepEqual(savedServers[1], customServer);
  await closeDesktop(desktop);
  console.log('The first desktop instance closed.');
  desktop = await openDesktop();
  await desktop.page.getByText('Dynamic Ontop test bot', { exact: true }).first().waitFor();
  await desktop.page.getByRole('button', { name: 'Ontology · Second project', exact: true }).first().click();
  await desktop.page.getByRole('dialog', { name: 'Second project · Dynamic ontology' }).getByText('dyontop.json', { exact: true }).first().waitFor();
  assert.equal(await readFile(registry, 'utf8'), initialRegistry);
  assert.equal(await readFile(personal, 'utf8'), savedConfig);
  for (const directory of [stockProfile, stockConfig, stockCache]) {
    assert.deepEqual(await readdir(directory), ['keybindings.json']);
    assert.equal(await readFile(join(directory, 'keybindings.json'), 'utf8'), existingOrca);
  }
  await new Promise(resolve => process.stdout.write(
    'Dynamic Ontop Studio identity, ontology, Bot persistence, and Orca profile isolation passed.\n',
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
