const { app } = require('electron');
const { copyFileSync, constants, mkdirSync, readFileSync, readdirSync, renameSync, rmSync, writeFileSync } = require('node:fs');
const { basename, dirname, isAbsolute, join } = require('node:path');
const { registerOntologyWorkbench } = require('./ontology.cjs');
const { desktopName } = require('./package.json');

const engine = join(process.resourcesPath, 'dyontop-engine');
const roaming = process.platform === 'win32' ? process.env.APPDATA : undefined;
const profile = join(roaming && isAbsolute(roaming) ? roaming : app.getPath('appData'), 'Dy-Ontop Studio');
const xdgData = process.env.XDG_DATA_HOME;
const dataHome = process.platform === 'linux'
  ? join(xdgData && isAbsolute(xdgData) ? xdgData : join(app.getPath('home'), '.local', 'share'), 'dyontop-studio')
  : profile;
const example = join(dataHome, 'Maintenance example');
const registry = join(profile, 'mcp-servers', '.orca');

process.env.DYONTOP_STUDIO = '1';
process.env.DYONTOP_STUDIO_PROFILE = profile;
process.env.DYONTOP_STUDIO_DATA = dataHome;
process.env.ORCA_USER_DATA_PATH = profile;
mkdirSync(profile, { recursive: true, mode: 0o700 });
app.setPath('userData', profile);
app.setPath('sessionData', profile);
app.commandLine.appendSwitch('user-data-dir', profile);
if (process.platform === 'linux') app.setDesktopName(desktopName);
if (process.platform === 'win32') {
  const appId = 'DyOntop.Studio';
  const executable = join(dirname(dirname(process.execPath)), 'Dynamic Ontop Studio.exe');
  app.setAppUserModelId(appId);
  app.on('browser-window-created', (_event, window) => {
    window.setAppDetails({
      appId, appIconPath: executable,
      relaunchCommand: `"${executable}"`, relaunchDisplayName: app.getName()
    });
  });
}

function createOnce(create) {
  try {
    create();
  } catch (error) {
    if (error.code !== 'EEXIST') throw error;
  }
}

mkdirSync(example, { recursive: true, mode: 0o700 });
for (const file of readdirSync(join(engine, 'starter'))) {
  createOnce(() => copyFileSync(join(engine, 'starter', file), join(example, file), constants.COPYFILE_EXCL));
}

mkdirSync(registry, { recursive: true, mode: 0o700 });
const java = join(engine, 'runtime', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
const bundledServer = {
  name: 'dyontop',
  command: java,
  args: [
    `-Ddyontop.home=${engine}`,
    `-Ddyontop.data=${join(profile, 'engine-data')}`,
    '-jar', join(engine, 'workspace-cli.jar'),
    'agent', 'mcp', '--project', '.', '--import-dir', '.'
  ]
};
const registryFile = join(registry, 'bot-tools.json');
createOnce(() => writeFileSync(registryFile, JSON.stringify({ servers: [bundledServer] }, null, 2), {
  flag: 'wx',
  mode: 0o600
}));

// Refresh Studio-managed registrations when an upgrade moves the bundled runtime.
let saved;
try {
  saved = JSON.parse(readFileSync(registryFile, 'utf8'));
} catch (error) {
  console.warn('Could not read the Studio MCP registry:', error.code ?? error.name);
}
const projectScope = JSON.stringify(bundledServer.args.slice(4));
const legacySampleScope = JSON.stringify([
  'agent', 'mcp', '--workspace', join(example, 'Maintenance.zip'), '--import-dir', example
]);
const previousServer = Array.isArray(saved?.servers) && saved.servers.find(server =>
  server?.name === 'dyontop' && Array.isArray(server.args) && server.args.length === 10 &&
  typeof server.args[0] === 'string' && server.args[0].startsWith('-Ddyontop.home=') &&
  server.args[1] === bundledServer.args[1] &&
  server.args[2] === '-jar' &&
  server.args[3] === join(server.args[0].slice('-Ddyontop.home='.length), 'workspace-cli.jar') &&
  server.command === join(dirname(server.args[3]), 'runtime', 'bin', basename(java)) &&
  [projectScope, legacySampleScope].includes(JSON.stringify(server.args.slice(4)))
);
if (previousServer && (previousServer.command !== java || JSON.stringify(previousServer.args.slice(4)) !== projectScope)) {
  Object.assign(previousServer, bundledServer);
  const temporary = `${registryFile}.${process.pid}.tmp`;
  try {
    writeFileSync(temporary, JSON.stringify(saved, null, 2), { flag: 'wx', mode: 0o600 });
    renameSync(temporary, registryFile);
  } finally {
    rmSync(temporary, { force: true });
  }
}

registerOntologyWorkbench({ engine, profile, dataHome, sample: example });
require('./out/main/index.js');
