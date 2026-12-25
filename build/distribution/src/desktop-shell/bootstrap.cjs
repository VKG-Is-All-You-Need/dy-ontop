const { app } = require('electron');
const { delimiter, dirname, join } = require('node:path');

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

const { initializeStudioEngine } = require('./studio-engine-init.cjs');
const { registerOntologyWorkbench } = require('./workbench-ipc.cjs');
const { desktopName } = require('./package.json');

const { engine, profile, dataHome, sample } = initializeStudioEngine({
  env: {
    ...process.env,
    ...(studioProfileOverride ? { DYONTOP_STUDIO_PROFILE: studioProfileOverride } : {}),
    ...(studioDataOverride ? { DYONTOP_STUDIO_DATA: studioDataOverride } : {})
  },
  resourcesPath: process.resourcesPath,
  appDataDir: app.getPath('appData'),
  homeDir: app.getPath('home')
});

process.env.DYONTOP_STUDIO = '1';
process.env.DYONTOP_STUDIO_PROFILE = profile;
process.env.DYONTOP_STUDIO_DATA = dataHome;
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

registerOntologyWorkbench({ engine, profile, dataHome, sample });
require('./out/main/index.js');
