const { BrowserWindow, dialog, ipcMain } = require('electron');
const { execFile } = require('node:child_process');
const { mkdir, mkdtemp, realpath, rm, writeFile } = require('node:fs/promises');
const { basename, delimiter, dirname, isAbsolute, join, relative, sep } = require('node:path');
const { pathToFileURL } = require('node:url');
const { promisify } = require('node:util');
const { deploymentKey, launch } = require('./runtime.cjs');

const runProcess = promisify(execFile);

const FOREIGN_ENV_KEY_RE = /^(?:ORCA|STABLY)_/i;

function cleanStudioSubprocessEnv(extra = {}) {
  const env = { ...process.env };
  for (const key of Object.keys(env)) {
    if (FOREIGN_ENV_KEY_RE.test(key)) delete env[key];
  }
  return { ...env, ...extra };
}

function relativeProjectFile(root, file) {
  const path = relative(root, file);
  if (!path || isAbsolute(path) || path.split(sep).some(part => ['..', '.git'].includes(part.toLowerCase()))) {
    throw new Error('Choose a file within this project.');
  }
  return path.split(sep).join('/');
}

function registerOntologyWorkbench({ engine, profile, dataHome, sample }) {
  const java = join(engine, 'runtime', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
  const launcher = join(engine, 'workspace-cli.jar');
  const studioUrl = pathToFileURL(join(__dirname, 'out', 'renderer', 'index.html')).href;
  const sessions = new WeakMap();
  const editing = new Set();
  const sampleWorkspace = join(sample, 'Maintenance graph.zip');
  const runtimeData = join(dataHome, 'runtime');

  async function runtimeFolder(prefix) {
    await mkdir(runtimeData, { recursive: true, mode: 0o700 });
    return mkdtemp(join(runtimeData, prefix));
  }

  function resetRuntime(state) {
    state.sparql?.stop();
    state.deployed?.stop();
    for (const request of state.reads.values()) request.abort();
    state.sparql = null;
    state.deployed = null;
    state.service = null;
    state.review = null;
    state.generation++;
  }

  function sessionFor(contents, root) {
    if (!sessions.has(contents)) {
      const projects = new Map();
      sessions.set(contents, projects);
      contents.once('destroyed', () => {
        for (const state of projects.values()) resetRuntime(state);
      });
    }
    const projects = sessions.get(contents);
    if (!projects.has(root)) {
      projects.set(root, {
        root, service: null, review: null, applying: false, reads: new Map(), jdbcPassword: undefined,
        sparql: null, deployed: null, startingSparql: false, importDirectory: null,
        config: null, configUpdate: false, generation: 0
      });
    }
    return projects.get(root);
  }

  async function workspace(state, command, options = [], service = null, signal, input) {
    const argv = [
      `-Ddyontop.home=${engine}`, `-Ddyontop.data=${join(profile, 'engine-data')}`,
      `-Dlogback.configurationFile=${join(engine, 'log', 'logback.xml')}`, '-jar', launcher,
      'workspace', command, ...(state.root ? ['--project', state.root] : []),
      ...(state.archive ? ['--workspace', state.archive] : []), ...options
    ];
    if (service) argv.push('--endpoint', service.endpoint);
    const env = cleanStudioSubprocessEnv();
    delete env.DYONTOP_ACTION_TOKEN;
    delete env.DYONTOP_JDBC_PASSWORD;
    if (service) env.DYONTOP_ACTION_TOKEN = service.token;
    if (state.jdbcPassword !== undefined) env.DYONTOP_JDBC_PASSWORD = state.jdbcPassword;
    try {
      const processResult = runProcess(java, argv, {
        cwd: state.root, env, signal, windowsHide: true, timeout: 45000, maxBuffer: 8 * 1024 * 1024, encoding: 'utf8'
      });
      if (input) {
        processResult.child.stdin.on('error', () => {});
        processResult.child.stdin.end(JSON.stringify(input));
      }
      const { stdout } = await processResult;
      return JSON.parse(stdout);
    } catch (error) {
      try {
        return JSON.parse(error.stdout);
      } catch {
        return { ok: false, message: 'The Dynamic Ontop engine could not finish this request.' };
      }
    }
  }

  async function configuration(state, operation, input) {
    const result = await workspace({ root: state.root }, 'project-ontology', [], null, undefined, { ...input, operation });
    if (!result.ok && operation === 'read' && state.config) {
      resetRuntime(state);
      state.config = null;
      state.jdbcPassword = undefined;
    }
    if (result.ok && result.config) {
      if (state.config && JSON.stringify(state.config) !== JSON.stringify(result)) {
        resetRuntime(state);
        state.jdbcPassword = undefined;
      }
      state.config = result;
    }
    if (result.ok && operation === 'save-file') {
      resetRuntime(state);
      if (input.role === 'jdbc') state.jdbcPassword = undefined;
    }
    return result;
  }

  async function readLatest(state, command, options, service) {
    state.reads.get(command)?.abort();
    const controller = new AbortController();
    state.reads.set(command, controller);
    try {
      return await workspace(state, command, options, service, controller.signal);
    } finally {
      if (state.reads.get(command) === controller) state.reads.delete(command);
    }
  }

  ipcMain.handle('dyontop:ontology', async (event, operation, input = {}) => {
    const window = BrowserWindow.fromWebContents(event.sender);
    const sender = event.senderFrame;
    if (!window || sender !== event.sender.mainFrame || sender?.url.split(/[?#]/, 1)[0] !== studioUrl) {
      throw new Error('The ontology workbench is available only in the Studio application window.');
    }
    const project = typeof input.projectId === 'string' && event.sender.resolveDyOntopProject?.(input.projectId);
    if (!project) return { ok: false, message: 'Open a local Studio project to use its dynamic ontology.' };
    let root;
    try {
      root = await realpath(project);
    } catch {
      return { ok: false, message: 'The selected project folder is unavailable.' };
    }
    if (event.sender.isDestroyed()) return { ok: false, message: 'The Studio window closed.' };
    const state = sessionFor(event.sender, root);
    if (state.applying || state.configUpdate || editing.has(root)) return { ok: false, message: 'Wait for the project operation to finish.' };

    if (['project-config', 'save-config', 'read-config-file', 'save-config-file', 'open', 'import-workspace'].includes(operation)) {
      state.configUpdate = true;
      const writes = !['project-config', 'read-config-file'].includes(operation);
      if (writes) editing.add(root);
      try {
        switch (operation) {
          case 'project-config':
            return await configuration(state, 'read');
          case 'save-config':
            return await configuration(state, 'save', { config: input.config, revision: input.revision });
          case 'read-config-file':
            return await configuration(state, 'read-file', { role: input.role });
          case 'save-config-file':
            return await configuration(state, 'save-file', {
              role: input.role, content: input.content, revision: input.revision, configRevision: input.configRevision
            });
          case 'open': {
            const before = await configuration(state, 'read');
            if (!before.ok) return before;
            const choice = await dialog.showOpenDialog(window, {
              title: 'Open a workspace in this project', defaultPath: root, properties: ['openFile'],
              filters: [{ name: 'Dynamic Ontop workspace', extensions: ['zip'] }]
            });
            if (choice.canceled) return { ok: true, canceled: true };
            const archive = await realpath(choice.filePaths[0]);
            const workspacePath = relativeProjectFile(root, archive);
            const checked = await workspace({ archive }, 'info');
            if (!checked.ok) return checked;
            return await configuration(state, 'save', {
              config: { ...before.config, workspace: workspacePath }, revision: before.revision
            });
          }
          case 'import-workspace': {
            const folder = state.importDirectory;
            if (!folder) return { ok: false, message: 'Preview a source folder first.' };
            const before = await configuration(state, 'read');
            if (!before.ok) return before;
            const target = await dialog.showSaveDialog(window, {
              title: 'Save the workspace in this project', defaultPath: join(root, 'workspace.zip'),
              filters: [{ name: 'Dynamic Ontop workspace', extensions: ['zip'] }]
            });
            if (target.canceled) return { ok: true, canceled: true };
            const parent = await realpath(dirname(target.filePath));
            const archive = join(parent, basename(target.filePath));
            const workspacePath = relativeProjectFile(root, archive);
            const result = await workspace({}, 'import', [
              '--import-dir', folder, '--sources', JSON.stringify(input.sources ?? {}), '--out', archive
            ]);
            if (!result.ok) return result;
            return await configuration(state, 'save', {
              config: { ...before.config, workspace: workspacePath }, revision: before.revision
            });
          }
        }
      } catch (error) {
        return { ok: false, message: error.message };
      } finally {
        state.configUpdate = false;
        if (writes) editing.delete(root);
      }
    }

    switch (operation) {
      case 'preview-import': {
        if (!input.sources) {
          const choice = await dialog.showOpenDialog(window, {
            title: 'Choose a folder of ontology or source files', defaultPath: root, properties: ['openDirectory']
          });
          if (choice.canceled) return { ok: true, canceled: true };
          state.importDirectory = choice.filePaths[0];
        }
        if (!state.importDirectory) return { ok: false, message: 'Choose a source folder.' };
        const args = ['--import-dir', state.importDirectory];
        if (input.sources) args.push('--sources', JSON.stringify(input.sources));
        return workspace({}, 'import-preview', args);
      }
      case 'database-password':
        if (typeof input.password !== 'string' || input.password.length > 4096 || input.password.includes('\0')) {
          return { ok: false, message: 'Enter a valid database password.' };
        }
        state.jdbcPassword = input.password;
        state.sparql?.stop();
        state.generation++;
        state.review = null;
        return { ok: true };
      case 'graph': {
        const search = typeof input.search === 'string' ? input.search.trim().slice(0, 256) : '';
        if (search.startsWith('--')) return { ok: false, message: 'Search for an object name or IRI.' };
        const result = await readLatest(state, 'graph', search ? ['--search', search] : []);
        return { ...result, sample: join(root, state.config?.config.workspace ?? '') === sampleWorkspace,
          connected: state.service !== null };
      }
      case 'object':
      case 'neighbors':
        return readLatest(state, operation, ['--class', input.type, '--iri', input.iri]);
      case 'query':
      case 'plan':
        if (typeof input.query !== 'string' || !input.query.trim() || input.query.length > 120000) {
          return { ok: false, message: 'Enter a SPARQL query.' };
        }
        return readLatest(state, operation, ['--query', input.query]);
      case 'runtime-status':
        return { ok: true, sparql: state.sparql?.running ? state.sparql.url : '',
          actionUrl: state.deployed?.running ? state.deployed.url : '',
          deployment: state.config?.config.files.server ?? '' };
      case 'start-sparql': {
        if (state.sparql?.running) return state.sparql.ready;
        if (state.startingSparql) return { ok: false, message: 'The SPARQL service is starting.' };
        state.startingSparql = true;
        let folder;
        try {
          folder = await runtimeFolder('sparql-');
          const generation = state.generation;
          const files = await workspace(state, 'portal-files', ['--out-dir', folder]);
          if (!files.ok || generation !== state.generation || event.sender.isDestroyed()) {
            await rm(folder, { recursive: true, force: true });
            return files.ok ? { ok: false, message: 'The workspace changed.' } : files;
          }
          const classpath = [join(engine, 'lib', '*'), join(profile, 'engine-data', 'drivers', '*')].join(delimiter);
          const args = ['-cp', classpath, 'it.unibz.inf.ontop.cli.Ontop',
            'endpoint', '--host', '127.0.0.1', '--port', '0', '--disable-portal-page',
            '--mapping', files.mapping, '--properties', files.properties];
          if (files.ontology) args.push('--ontology', files.ontology);
          if (files.facts) args.push('--facts', files.facts);
          state.sparql = launch(java, args, { env: cleanStudioSubprocessEnv(), ready: /Tomcat started on port(?:\(s\))?[: ]+(\d+)/,
            cleanup: folder, secrets: [state.jdbcPassword, process.env.DYONTOP_JDBC_PASSWORD] });
          return await state.sparql.ready;
        } catch {
          if (folder) await rm(folder, { recursive: true, force: true });
          return { ok: false, message: 'Could not prepare the SPARQL endpoint.' };
        } finally {
          state.startingSparql = false;
        }
      }
      case 'stop-sparql':
        state.sparql?.stop();
        state.generation++;
        return { ok: true };
      case 'start-actions': {
        if (state.deployed?.running) return state.deployed.ready;
        const deploymentPath = state.config?.config.files.server;
        if (!deploymentPath) return { ok: false, message: 'Set an Action deployment file in project configuration.' };
        if (state.startingActions) return { ok: false, message: 'The Action service is starting.' };
        state.startingActions = true;
        const generation = state.generation;
        let folder;
        try {
          const deployment = await realpath(join(root, deploymentPath));
          relativeProjectFile(root, deployment);
          const key = await deploymentKey(profile, deployment, input.key);
          folder = await runtimeFolder('deployment-');
          const prepared = await configuration(state, 'prepare-deployment', { directory: folder });
          if (!prepared.ok) return prepared;
          if (event.sender.isDestroyed() || generation !== state.generation || state.configUpdate) {
            return { ok: false, message: 'The project configuration changed.' };
          }
          const password = input.password || state.jdbcPassword || '';
          state.deployed = launch(java, ['-jar', join(engine, 'action', 'server.jar'),
            '--config', prepared.deployment, '--host', '127.0.0.1', '--port', '0'], {
            env: cleanStudioSubprocessEnv({ DY_ACTION_HMAC_KEY: key, DY_ACTION_JDBC_PASSWORD: password }),
            ready: /(?:Dynamic Ontop|Dy-Ontop) Action API listening on .*127\.0\.0\.1:(\d+)/,
            cleanup: folder, secrets: [key, password]
          });
          folder = undefined;
          return await state.deployed.ready;
        } catch (error) {
          return { ok: false, message: error.message };
        } finally {
          if (folder) await rm(folder, { recursive: true, force: true });
          state.startingActions = false;
        }
      }
      case 'stop-actions':
        if (state.service?.endpoint === state.deployed?.url) {
          state.service = null;
          state.review = null;
        }
        state.deployed?.stop();
        return { ok: true, connected: state.service !== null };
      case 'connect': {
        const service = { endpoint: input.endpoint, token: input.token };
        const generation = state.generation;
        const result = await workspace(state, 'catalog', [], service);
        if (generation !== state.generation) return { ok: false, message: 'The project configuration changed.' };
        if (result.ok) {
          state.service = service;
          state.review = null;
        }
        return result;
      }
      case 'suggest':
        return state.service ? readLatest(state, 'suggest', ['--iri', input.iri], state.service)
          : { ok: false, message: 'Connect the published Action service for this workspace.' };
      case 'preflight': {
        state.review = null;
        const service = state.service;
        if (!service) return { ok: false, message: 'Connect the published Action service first.' };
        const result = await workspace(state, 'preflight', [
          '--ontology', input.ontology, '--action', input.action, '--parameters', JSON.stringify(input.parameters)
        ], service);
        if (result.ok && result.review && service === state.service) {
          state.review = result.review;
          // The form must apply exactly the review it displayed, even if another review finishes late.
          const { review, ...feedback } = result;
          return { ...feedback, reviewId: review.key };
        }
        return { ...result, review: undefined, ok: false };
      }
      case 'apply': {
        if (!state.review || !state.service || input.reviewId !== state.review.key) {
          return { ok: false, message: 'Review the current Action before applying it.' };
        }
        state.applying = true;
        let temporary;
        try {
          const decision = await dialog.showMessageBox(window, {
            type: 'question', buttons: ['Cancel', 'Apply Action'], defaultId: 0, cancelId: 0,
            title: 'Dynamic Ontop Studio', message: 'Apply the reviewed Action?',
            detail: `${state.review.action} · ${state.review.ontology}\n${state.review.endpoint}` +
              (state.review.reviewedVersion ? `\nReviewed object version: ${state.review.reviewedVersion}` : '')
          });
          if (decision.response !== 1) return { ok: true, canceled: true };
          temporary = await runtimeFolder('action-review-');
          const file = join(temporary, 'review.json');
          await writeFile(file, JSON.stringify(state.review), { mode: 0o600, flag: 'wx' });
          const result = await workspace(state, 'apply', ['--review', file, '--confirm'], state.service);
          if (result.ok) state.review = null;
          return result;
        } finally {
          state.applying = false;
          if (temporary) await rm(temporary, { recursive: true, force: true });
        }
      }
      default:
        throw new Error('Unknown ontology workbench operation.');
    }
  });
}

module.exports = { registerOntologyWorkbench };
