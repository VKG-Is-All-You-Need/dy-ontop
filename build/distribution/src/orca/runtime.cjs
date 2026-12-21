const { spawn } = require('node:child_process');
const { randomBytes, createHash } = require('node:crypto');
const { mkdir, readFile, realpath, rm, writeFile } = require('node:fs/promises');
const { join } = require('node:path');
const { createInterface } = require('node:readline');

async function deploymentKey(profile, configuration, supplied) {
  if (supplied) return supplied;
  const directory = join(profile, 'action-keys');
  await mkdir(directory, { recursive: true, mode: 0o700 });
  const id = createHash('sha256').update(await realpath(configuration)).digest('hex');
  const file = join(directory, `${id}.key`);
  try {
    await writeFile(file, randomBytes(32).toString('base64'), { flag: 'wx', mode: 0o600 });
  } catch (error) {
    if (error.code !== 'EEXIST') throw error;
  }
  return readFile(file, 'utf8');
}

function launch(java, args, { env, ready, cleanup, secrets = [] }) {
  const child = spawn(java, args, { env, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] });
  const runtime = {
    url: '',
    get running() { return !child.killed && child.exitCode === null && child.signalCode === null; },
    stop() { if (this.running) child.kill(); }
  };
  let message = '';
  runtime.ready = new Promise(resolve => {
    const timer = setTimeout(() => {
      runtime.stop();
      resolve({ ok: false, message: 'The service did not start in time.' });
    }, 60000);
    timer.unref();
    for (const stream of [child.stdout, child.stderr]) {
      const lines = createInterface({ input: stream });
      lines.on('line', line => {
        const port = line.match(ready)?.[1];
        if (port && runtime.running && !runtime.url) {
          runtime.url = `http://127.0.0.1:${port}`;
          clearTimeout(timer);
          resolve({ ok: true, url: runtime.url });
        } else if (line.includes('Error:') || /Exception:/.test(line)) {
          message = secrets.filter(Boolean).reduce((line, secret) => line.replaceAll(secret, '[hidden]'), line).slice(0, 320);
        }
      });
    }
    child.once('error', () => resolve({ ok: false, message: 'Could not launch the bundled Java runtime.' }));
    child.once('close', () => {
      clearTimeout(timer);
      if (cleanup) void rm(cleanup, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 }).catch(() => {});
      resolve({ ok: false, message: message || 'The service stopped before it was ready.' });
    });
  });
  return runtime;
}

module.exports = { deploymentKey, launch };
