import * as asar from '@electron/asar';
import { createReadStream } from 'node:fs';
import { copyFile, cp, lstat, mkdir, mkdtemp, readFile, readdir, rename, rm, writeFile } from 'node:fs/promises';
import { basename, dirname, join, relative, sep } from 'node:path';
import { tmpdir } from 'node:os';

const [resources, build, version, desktopName] = process.argv.slice(2);
const original = join(resources, 'app.asar');
const replacement = join(resources, 'studio.asar');
const staging = await mkdtemp(join(tmpdir(), 'dyontop-orca-'));

try {
  const unpacked = new Set();
  for (const archivePath of asar.listPackage(original, {})) {
    const archiveFile = archivePath.slice(1);
    const path = archiveFile.split(sep).join('/');
    if (/^out\/(preload|renderer)(\/|$)/.test(path)) continue;
    const entry = asar.statFile(original, archiveFile, false);
    const destination = join(staging, path);
    if (entry.files) continue;
    await mkdir(dirname(destination), { recursive: true });
    if (entry.unpacked) {
      try {
        await copyFile(join(`${original}.unpacked`, path), destination);
        unpacked.add(path);
      } catch (error) {
        // Orca's afterPack deliberately prunes unused CLI files and foreign-platform icons.
        if (error.code !== 'ENOENT' || !/^(out\/shared\/|resources\/)/.test(path)) throw error;
      }
    } else {
      await writeFile(destination, asar.extractFile(original, archiveFile), { mode: entry.executable ? 0o755 : 0o644 });
    }
  }
  const manifest = join(staging, 'package.json');
  const originalPackage = JSON.parse(await readFile(manifest, 'utf8'));
  if (originalPackage.version !== version || originalPackage.main !== './out/main/index.js') {
    throw new Error('The upstream Orca application package does not match the pinned desktop build.');
  }
  for (const target of ['main', 'preload', 'renderer']) {
    await cp(join(build, target), join(staging, 'out', target), {
      recursive: true,
      filter: path => !path.endsWith('.map') && basename(path) !== '.vite'
    });
  }
  for (const script of ['desktop.cjs', 'ontology.cjs', 'runtime.cjs']) {
    await cp(new URL(script, import.meta.url), join(staging, script));
  }
  await writeFile(manifest, JSON.stringify({
    ...originalPackage,
    name: 'dyontop-studio',
    productName: 'Dynamic Ontop Studio',
    ...(desktopName ? { desktopName } : {}),
    main: './desktop.cjs'
  }, null, 2) + '\n');

  const streams = [];
  for (const entry of await readdir(staging, { recursive: true, withFileTypes: true })) {
    const absolute = join(entry.parentPath, entry.name);
    const path = relative(staging, absolute).split(sep).join('/');
    const chunk = path.startsWith('out/main/chunks/');
    const passthrough = unpacked.has(path) || path.startsWith('out/renderer/') ||
      (chunk && (basename(path).startsWith('node-') || !path.endsWith('.js')));
    if (entry.isDirectory()) {
      streams.push({ type: 'directory', path, unpacked: false });
    } else {
      if (!entry.isFile()) throw new Error(`Unexpected entry in upstream app.asar: ${path}`);
      streams.push({
        type: 'file', path, unpacked: passthrough, stat: await lstat(absolute),
        streamGenerator: () => createReadStream(absolute)
      });
    }
  }
  await asar.createPackageFromStreams(replacement, streams);
  await rm(`${original}.unpacked`, { recursive: true });
  await rename(`${replacement}.unpacked`, `${original}.unpacked`);
  await rename(replacement, original);
} finally {
  await rm(staging, { recursive: true, force: true });
}
