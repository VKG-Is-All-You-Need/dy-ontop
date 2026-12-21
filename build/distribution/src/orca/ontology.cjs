const { BrowserWindow, dialog, ipcMain } = require('electron');
const { execFile } = require('node:child_process');
const { mkdir, mkdtemp, rm, writeFile } = require('node:fs/promises');
const { basename, delimiter, extname, isAbsolute, join } = require('node:path');
const { pathToFileURL } = require('node:url');
const { promisify } = require('node:util');
const { deploymentKey, launch } = require('./runtime.cjs');

const runProcess = promisify(execFile);

function launchFile(option, extension) {
  const flag = `--${option}=`;
  const path = process.argv.find(arg => arg.startsWith(flag))?.slice(flag.length);
  return path && isAbsolute(path) && extname(path).toLowerCase() === extension ? path : null;
}

function registerOntologyWorkbench({ engine, profile, dataHome, sample }) {
  const java = join(engine, 'runtime', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
  const launcher = join(engine, 'workspace-cli.jar');
  const studioUrl = pathToFileURL(join(__dirname, 'out', 'renderer', 'index.html')).href;
  const initialWorkspace = launchFile('dyontop-workspace', '.zip');
  const initialDeployment = launchFile('dyontop-deployment', '.properties');
  const sessions = new WeakMap();
  const sampleWorkspace = join(sample, 'Maintenance graph.zip');
  const runtimeData = join(dataHome, 'runtime');

  async function runtimeFolder(prefix) {
    await mkdir(runtimeData, { recursive: true, mode: 0o700 });
    return mkdtemp(join(runtimeData, prefix));
  }

  function sessionFor(contents) {
    if (!sessions.has(contents)) {
      sessions.set(contents, {
        archive: initialWorkspace ?? sampleWorkspace,
        service: null, review: null, applying: false, reads: new Map(), jdbcPassword: undefined,
        sparql: null, deployed: null, deployment: initialDeployment, startingSparql: false, importDirectory: null
      });
      contents.once('destroyed', () => {
        const state = sessions.get(contents);
        state.sparql?.stop();
        state.deployed?.stop();
        for (const request of state.reads.values()) request.abort();
      });
    }
    return sessions.get(contents);
  }

  async function workspace(state, command, options = [], service = null, signal) {
    const argv = [
      `-Ddyontop.home=${engine}`, `-Ddyontop.data=${join(profile, 'engine-data')}`,
      `-Dlogback.configurationFile=${join(engine, 'log', 'logback.xml')}`, '-jar', launcher,
      'workspace', command, ...(state.archive ? ['--workspace', state.archive] : []), ...options
    ];
    if (service) argv.push('--endpoint', service.endpoint);
    const env = { ...process.env };
    delete env.DYONTOP_ACTION_TOKEN;
    if (service) env.DYONTOP_ACTION_TOKEN = service.token;
    if (state.jdbcPassword !== undefined) env.DYONTOP_JDBC_PASSWORD = state.jdbcPassword;
    try {
      const { stdout } = await runProcess(java, argv, {
        env, signal, windowsHide: true, timeout: 45000, maxBuffer: 2 * 1024 * 1024, encoding: 'utf8'
      });
      return JSON.parse(stdout);
    } catch (error) {
      try {
        return JSON.parse(error.stdout);
      } catch {
        return { ok: false, message: 'The Dy-Ontop engine could not finish this request.' };
      }
    }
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
    const state = sessionFor(event.sender);
    if (state.applying) return { ok: false, message: 'Wait for the current Action to finish.' };

    switch (operation) {
      case 'open': {
        const choice = await dialog.showOpenDialog(window, {
          title: 'Open a Dy-Ontop workspace', properties: ['openFile'],
          filters: [{ name: 'Dy-Ontop workspace', extensions: ['zip'] }]
        });
        if (!choice.canceled) {
          const archive = choice.filePaths[0];
          const checked = await workspace({ archive }, 'info');
          if (!checked.ok) return checked;
          state.sparql?.stop();
          state.archive = archive;
          state.jdbcPassword = undefined;
          state.service = null;
          state.review = null;
        }
        return { ok: true, canceled: choice.canceled };
      }
      case 'sample':
        state.sparql?.stop();
        state.archive = sampleWorkspace;
        state.jdbcPassword = undefined;
        state.service = null;
        state.review = null;
        return { ok: true };
      case 'preview-import': {
        if (!input.sources) {
          const choice = await dialog.showOpenDialog(window, {
            title: 'Choose a folder of ontology or source files', properties: ['openDirectory']
          });
          if (choice.canceled) return { ok: true, canceled: true };
          state.importDirectory = choice.filePaths[0];
        }
        if (!state.importDirectory) return { ok: false, message: 'Choose a source folder.' };
        const args = ['--import-dir', state.importDirectory];
        if (input.sources) args.push('--sources', JSON.stringify(input.sources));
        return workspace({}, 'import-preview', args);
      }
      case 'import-workspace': {
        const folder = state.importDirectory;
        if (!folder) return { ok: false, message: 'Preview a source folder first.' };
        const target = await dialog.showSaveDialog(window, {
          title: 'Save the new Dy-Ontop workspace', defaultPath: join(folder, 'workspace.zip'),
          filters: [{ name: 'Dy-Ontop workspace', extensions: ['zip'] }]
        });
        if (target.canceled) return { ok: true, canceled: true };
        const result = await workspace({}, 'import', [
          '--import-dir', folder, '--sources', JSON.stringify(input.sources ?? {}), '--out', target.filePath
        ]);
        if (result.ok) {
          state.sparql?.stop();
          state.archive = target.filePath;
          state.service = null;
          state.review = null;
          state.jdbcPassword = undefined;
        }
        return result;
      }
      case 'database-password':
        if (typeof input.password !== 'string' || input.password.length > 4096 || input.password.includes('\0')) {
          return { ok: false, message: 'Enter a valid database password.' };
        }
        state.jdbcPassword = input.password;
        state.sparql?.stop();
        state.review = null;
        return { ok: true };
      case 'graph': {
        const search = typeof input.search === 'string' ? input.search.trim().slice(0, 256) : '';
        if (search.startsWith('--')) return { ok: false, message: 'Search for an object name or IRI.' };
        const result = await readLatest(state, 'graph', search ? ['--search', search] : []);
        return { ...result, name: basename(state.archive, '.zip'), sample: state.archive === sampleWorkspace,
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
          deployment: state.deployment ? basename(state.deployment) : '' };
      case 'start-sparql': {
        if (state.sparql?.running) return state.sparql.ready;
        if (state.startingSparql) return { ok: false, message: 'The SPARQL service is starting.' };
        state.startingSparql = true;
        let folder;
        try {
          folder = await runtimeFolder('sparql-');
          const archive = state.archive;
          const files = await workspace(state, 'portal-files', ['--out-dir', folder]);
          if (!files.ok || archive !== state.archive || event.sender.isDestroyed()) {
            await rm(folder, { recursive: true, force: true });
            return files.ok ? { ok: false, message: 'The workspace changed.' } : files;
          }
          const classpath = [join(engine, 'lib', '*'), join(profile, 'engine-data', 'drivers', '*')].join(delimiter);
          const args = ['-cp', classpath, 'it.unibz.inf.ontop.cli.Ontop',
            'endpoint', '--host', '127.0.0.1', '--port', '0', '--disable-portal-page',
            '--mapping', files.mapping, '--properties', files.properties];
          if (files.ontology) args.push('--ontology', files.ontology);
          if (files.facts) args.push('--facts', files.facts);
          state.sparql = launch(java, args, { env: process.env, ready: /Tomcat started on port(?:\(s\))?[: ]+(\d+)/,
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
        return { ok: true };
      case 'choose-deployment': {
        const choice = await dialog.showOpenDialog(window, {
          title: 'Open a Dy-Ontop deployment', properties: ['openFile'],
          filters: [{ name: 'Dy-Ontop deployment', extensions: ['properties'] }]
        });
        if (!choice.canceled) state.deployment = choice.filePaths[0];
        return { ok: true, canceled: choice.canceled, deployment: state.deployment ? basename(state.deployment) : '' };
      }
      case 'start-actions': {
        if (state.deployed?.running) return state.deployed.ready;
        if (!state.deployment) return { ok: false, message: 'Select an Action deployment file.' };
        const key = await deploymentKey(profile, state.deployment, input.key);
        if (event.sender.isDestroyed()) return { ok: false, message: 'The Studio window closed.' };
        if (state.deployed?.running) return state.deployed.ready;
        const password = input.password || state.jdbcPassword || process.env.DY_ACTION_JDBC_PASSWORD || '';
        state.deployed = launch(java, ['-jar', join(engine, 'action', 'server.jar'),
          '--config', state.deployment, '--host', '127.0.0.1', '--port', '0'], {
          env: { ...process.env, DY_ACTION_HMAC_KEY: key, DY_ACTION_JDBC_PASSWORD: password },
          ready: /Dy-Ontop Action API listening on .*127\.0\.0\.1:(\d+)/,
          secrets: [key, password]
        });
        return state.deployed.ready;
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
        const result = await workspace(state, 'catalog', [], service);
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
            title: 'Dy-Ontop Studio', message: 'Apply the reviewed Action?',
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
