const { BrowserWindow, dialog, ipcMain } = require('electron');
const { execFile } = require('node:child_process');
const { mkdtemp, rm, writeFile } = require('node:fs/promises');
const { basename, extname, isAbsolute, join } = require('node:path');
const { pathToFileURL } = require('node:url');
const { promisify } = require('node:util');

const runProcess = promisify(execFile);

function registerOntologyWorkbench({ engine, profile, sample }) {
  const java = join(engine, 'runtime', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
  const launcher = join(engine, 'workspace-cli.jar');
  const studioUrl = pathToFileURL(join(__dirname, 'out', 'renderer', 'index.html')).href;
  const workspaceFlag = '--dyontop-workspace=';
  const initial = process.argv.find(arg => arg.startsWith(workspaceFlag))?.slice(workspaceFlag.length);
  const sessions = new WeakMap();
  const sampleWorkspace = join(sample, 'Maintenance graph.zip');

  function sessionFor(contents) {
    if (!sessions.has(contents)) {
      sessions.set(contents, {
          archive: initial && isAbsolute(initial) && extname(initial).toLowerCase() === '.zip'
          ? initial : sampleWorkspace,
        service: null, review: null, applying: false, reads: new Map(), jdbcPassword: undefined
      });
    }
    return sessions.get(contents);
  }

  async function workspace(state, command, options = [], service = null, signal) {
    const argv = [
      `-Ddyontop.home=${engine}`, `-Ddyontop.data=${join(profile, 'engine-data')}`,
      `-Dlogback.configurationFile=${join(engine, 'log', 'logback.xml')}`, '-jar', launcher,
      'workspace', command, '--workspace', state.archive, ...options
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
          state.archive = archive;
          state.jdbcPassword = undefined;
          state.service = null;
          state.review = null;
        }
        return { ok: true, canceled: choice.canceled };
      }
      case 'sample':
        state.archive = sampleWorkspace;
        state.jdbcPassword = undefined;
        state.service = null;
        state.review = null;
        return { ok: true };
      case 'database-password':
        if (typeof input.password !== 'string' || input.password.length > 4096 || input.password.includes('\0')) {
          return { ok: false, message: 'Enter a valid database password.' };
        }
        state.jdbcPassword = input.password;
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
          temporary = await mkdtemp(join(profile, 'action-review-'));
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
