const { app } = require('electron');
const { copyFileSync, constants, mkdirSync, readdirSync, writeFileSync } = require('node:fs');
const { isAbsolute, join } = require('node:path');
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
const tools = {
  servers: [
    {
      name: 'dyontop',
      command: java,
      args: [
        `-Ddyontop.home=${engine}`,
        `-Ddyontop.data=${join(profile, 'engine-data')}`,
        '-jar', join(engine, 'workspace-cli.jar'),
        'agent', 'mcp', '--workspace', join(example, 'Maintenance.zip'), '--import-dir', example
      ]
    }
  ]
};
createOnce(() => writeFileSync(join(registry, 'bot-tools.json'), JSON.stringify(tools, null, 2), {
  flag: 'wx',
  mode: 0o600
}));

registerOntologyWorkbench({ engine, profile, dataHome, sample: example });
require('./out/main/index.js');
