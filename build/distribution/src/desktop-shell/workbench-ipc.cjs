const { BrowserWindow, dialog, ipcMain } = require('electron');
const { join } = require('node:path');
const { pathToFileURL } = require('node:url');
const { createOntologyWorkbenchService } = require('./workbench-service.cjs');

function registerOntologyWorkbench({ engine, profile, dataHome, sample }) {
  const studioUrl = pathToFileURL(join(__dirname, 'out', 'renderer', 'index.html')).href;
  const sessionKeys = new WeakMap();
  const service = createOntologyWorkbenchService({
    engine,
    profile,
    dataHome,
    sample,
    uiHooks: {
      async openWorkspaceFile({ root, uiContext }) {
        const choice = await dialog.showOpenDialog(uiContext.window, {
          title: 'Open a workspace in this project', defaultPath: root, properties: ['openFile'],
          filters: [{ name: 'Dynamic Ontop workspace', extensions: ['zip'] }]
        });
        return choice.canceled ? null : choice.filePaths[0];
      },
      async saveWorkspaceFile({ root, uiContext }) {
        const target = await dialog.showSaveDialog(uiContext.window, {
          title: 'Save the workspace in this project', defaultPath: join(root, 'workspace.zip'),
          filters: [{ name: 'Dynamic Ontop workspace', extensions: ['zip'] }]
        });
        return target.canceled ? null : target.filePath;
      },
      async openImportDirectory({ root, uiContext }) {
        const choice = await dialog.showOpenDialog(uiContext.window, {
          title: 'Choose a folder of ontology or source files', defaultPath: root, properties: ['openDirectory']
        });
        return choice.canceled ? null : choice.filePaths[0];
      },
      async confirmApplyAction({ review, uiContext }) {
        const decision = await dialog.showMessageBox(uiContext.window, {
          type: 'question', buttons: ['Cancel', 'Apply Action'], defaultId: 0, cancelId: 0,
          title: 'Dynamic Ontop Studio', message: 'Apply the reviewed Action?',
          detail: `${review.action} · ${review.ontology}\n${review.endpoint}` +
            (review.reviewedVersion ? `\nReviewed object version: ${review.reviewedVersion}` : '')
        });
        return decision.response === 1;
      }
    }
  });

  function sessionKeyFor(contents) {
    if (!sessionKeys.has(contents)) {
      const key = Symbol('desktop-webcontents');
      sessionKeys.set(contents, key);
      contents.once('destroyed', () => service.disposeSession(key, { stopProjectServices: true }));
    }
    return sessionKeys.get(contents);
  }

  ipcMain.handle('dyontop:ontology', async (event, operation, input = {}) => {
    const window = BrowserWindow.fromWebContents(event.sender);
    const sender = event.senderFrame;
    if (!window || sender !== event.sender.mainFrame || sender?.url.split(/[?#]/, 1)[0] !== studioUrl) {
      throw new Error('The ontology workbench is available only in the Studio application window.');
    }
    const key = sessionKeyFor(event.sender);
    return service.handle(key, operation, input, {
      isDisposed: () => event.sender.isDestroyed(),
      resolveProject: projectId => event.sender.resolveDyOntopProject?.(projectId),
      uiContext: { window }
    });
  });

  return service;
}

module.exports = { registerOntologyWorkbench };
