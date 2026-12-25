const { app } = require('electron');
const {
  copyFileSync,
  constants,
  lstatSync,
  mkdirSync,
  readFileSync,
  readdirSync,
  renameSync,
  rmSync,
  writeFileSync
} = require('node:fs');
const { basename, delimiter, dirname, isAbsolute, join } = require('node:path');

// Capture Studio-owned overrides before the ingress firewall scrubs foreign Orca/Stably state.
const studioProfileOverride = process.env.DYONTOP_STUDIO_PROFILE?.trim() || '';
const studioDataOverride = process.env.DYONTOP_STUDIO_DATA?.trim() || '';
const studioBackgroundLaunch = process.env.DYONTOP_STUDIO_BACKGROUND_LAUNCH?.trim() || '';
const studioAppExecutable = process.env.DYONTOP_STUDIO_APP_EXECUTABLE?.trim() || '';

const FOREIGN_ENV_KEY_RE = /^(?:ORCA|STABLY)_/i;
const POISONED_PATH_VALUE_RE = new RegExp('(?:^|[\\\\/])(?:\\.[o]rca|[o]rca|opt[\\\\/][o]rca|linux-[o]rca-cli-shim)(?:[\\\\/]|$)', 'i');
const FOREIGN_SHIM_SEGMENT_RE = new RegExp('(?:linux-[o]rca-cli-shim|[\\\\/]opt[\\\\/][o]rca(?:[\\\\/]|$))', 'i');
const PATH_SCOPED_ENV_KEYS = new Set([
  'CLAUDE_CODE_PLUGIN_DIRS',
  'CODEX_HOME',
  'ANTIGRAVITY_APP_DATA_DIR',
  'ANTIGRAVITY_CONVERSATION_ID'
]);

for (const key of Object.keys(process.env)) {
  if (FOREIGN_ENV_KEY_RE.test(key)) {
    delete process.env[key];
    continue;
  }
  const upper = key.toUpperCase();
  const value = process.env[key];
  if (PATH_SCOPED_ENV_KEYS.has(upper) && typeof value === 'string' && POISONED_PATH_VALUE_RE.test(value)) {
    delete process.env[key];
    continue;
  }
  if (upper === 'PATH' && typeof value === 'string') {
    const filtered = value
      .split(delimiter)
      .filter(segment => segment.length > 0 && !FOREIGN_SHIM_SEGMENT_RE.test(segment));
    process.env[key] = filtered.join(delimiter);
  }
}

if (studioBackgroundLaunch) {
  process.env.DYONTOP_STUDIO_BACKGROUND_LAUNCH = studioBackgroundLaunch;
}
if (studioAppExecutable) {
  process.env.DYONTOP_STUDIO_APP_EXECUTABLE = studioAppExecutable;
}

const { registerOntologyWorkbench } = require('./workbench-ipc.cjs');
const { desktopName } = require('./package.json');

const engine = join(process.resourcesPath, 'dyontop-engine');
const roaming = process.platform === 'win32' ? process.env.APPDATA : undefined;
const profile = studioProfileOverride
  ? studioProfileOverride
  : join(roaming && isAbsolute(roaming) ? roaming : app.getPath('appData'), 'Dy-Ontop Studio');
const xdgData = process.env.XDG_DATA_HOME;
const dataHome = studioDataOverride
  ? studioDataOverride
  : process.platform === 'linux'
    ? join(xdgData && isAbsolute(xdgData) ? xdgData : join(app.getPath('home'), '.local', 'share'), 'dyontop-studio')
    : profile;
const example = join(dataHome, 'Maintenance example');
const mcpRoot = join(profile, 'mcp-servers');
const legacyRegistry = join(mcpRoot, '.orca');
const registry = join(mcpRoot, '.dyontop');

process.env.DYONTOP_STUDIO = '1';
process.env.DYONTOP_STUDIO_PROFILE = profile;
process.env.DYONTOP_STUDIO_DATA = dataHome;
mkdirSync(profile, { recursive: true, mode: 0o700 });
app.setName('Dynamic Ontop Studio');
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

// One-time migration strictly inside Studio's own profile directory (never touches host ~/.orca).
try {
  const legacyStat = lstatSync(legacyRegistry);
  if (!legacyStat.isSymbolicLink() && legacyStat.isDirectory()) {
    let targetExists = false;
    try {
      lstatSync(registry);
      targetExists = true;
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
    }
    if (!targetExists) {
      renameSync(legacyRegistry, registry);
    }
  }
} catch (error) {
  if (error.code !== 'ENOENT') {
    console.warn('Could not migrate Studio MCP registry directory:', error.code ?? error.name);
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
