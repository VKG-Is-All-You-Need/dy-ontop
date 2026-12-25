const {
  copyFileSync,
  constants,
  existsSync,
  lstatSync,
  mkdirSync,
  readFileSync,
  readdirSync,
  renameSync,
  rmSync,
  writeFileSync
} = require('node:fs');
const { homedir } = require('node:os');
const { basename, dirname, isAbsolute, join } = require('node:path');

function createOnce(create) {
  try {
    create();
  } catch (error) {
    if (error.code !== 'EEXIST') throw error;
  }
}

function resolveStudioPaths({
  env = process.env,
  resourcesPath = process.resourcesPath,
  appDataDir,
  homeDir,
  platform = process.platform
} = {}) {
  const home = homeDir || homedir();
  const engine = env.DYONTOP_ENGINE_DIR?.trim() || (resourcesPath ? join(resourcesPath, 'dyontop-engine') : '');
  const profileOverride = env.DYONTOP_STUDIO_PROFILE?.trim();
  let profile;
  if (profileOverride) {
    profile = profileOverride;
  } else if (platform === 'win32') {
    const roaming = env.APPDATA && isAbsolute(env.APPDATA) ? env.APPDATA : undefined;
    profile = join(roaming || appDataDir || join(home, 'AppData', 'Roaming'), 'Dy-Ontop Studio');
  } else if (platform === 'darwin') {
    profile = join(appDataDir || join(home, 'Library', 'Application Support'), 'Dy-Ontop Studio');
  } else {
    const xdgConfig = env.XDG_CONFIG_HOME && isAbsolute(env.XDG_CONFIG_HOME) ? env.XDG_CONFIG_HOME : undefined;
    profile = join(xdgConfig || appDataDir || join(home, '.config'), 'Dy-Ontop Studio');
  }
  const dataOverride = env.DYONTOP_STUDIO_DATA?.trim();
  let dataHome;
  if (dataOverride) {
    dataHome = dataOverride;
  } else if (platform === 'linux') {
    const xdgData = env.XDG_DATA_HOME && isAbsolute(env.XDG_DATA_HOME) ? env.XDG_DATA_HOME : undefined;
    dataHome = join(xdgData || join(home, '.local', 'share'), 'dyontop-studio');
  } else {
    dataHome = profile;
  }
  const sample = join(dataHome, 'Maintenance example');
  return { engine, profile, dataHome, sample };
}

function migrateLegacyMcpRegistry(profile, registry) {
  const legacyRegistry = join(profile, 'mcp-servers', '.orca');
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
}

function seedStarterExample(engine, sample) {
  const starterDir = engine ? join(engine, 'starter') : '';
  if (!starterDir || !existsSync(starterDir)) return;
  mkdirSync(sample, { recursive: true, mode: 0o700 });
  for (const file of readdirSync(starterDir)) {
    createOnce(() => copyFileSync(join(starterDir, file), join(sample, file), constants.COPYFILE_EXCL));
  }
}

function initializeStudioEngine(options = {}) {
  const platform = options.platform || process.platform;
  const { engine, profile, dataHome, sample } = resolveStudioPaths({ ...options, platform });
  mkdirSync(profile, { recursive: true, mode: 0o700 });

  const registry = join(profile, 'mcp-servers', '.dyontop');
  // One-time migration strictly inside Studio's own profile directory (never touches host ~/.orca).
  migrateLegacyMcpRegistry(profile, registry);
  seedStarterExample(engine, sample);

  const javaName = platform === 'win32' ? 'java.exe' : 'java';
  const java = engine ? join(engine, 'runtime', 'bin', javaName) : '';
  const launcher = engine ? join(engine, 'workspace-cli.jar') : '';
  const engineAvailable = Boolean(engine && existsSync(java) && existsSync(launcher));

  if (engineAvailable) {
    mkdirSync(registry, { recursive: true, mode: 0o700 });
    const bundledServer = {
      name: 'dyontop',
      command: java,
      args: [
        `-Ddyontop.home=${engine}`,
        `-Ddyontop.data=${join(profile, 'engine-data')}`,
        '-jar', launcher,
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
      'agent', 'mcp', '--workspace', join(sample, 'Maintenance.zip'), '--import-dir', sample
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
  }

  return { engine, engineAvailable, profile, dataHome, sample };
}

module.exports = { resolveStudioPaths, initializeStudioEngine };
