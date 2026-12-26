const { createHash, randomUUID } = require('node:crypto');
const { execFile } = require('node:child_process');
const { existsSync } = require('node:fs');
const { copyFile, lstat, mkdir, mkdtemp, open: openFile, readdir, readFile, realpath, rename, rm, stat, writeFile } = require('node:fs/promises');
const { basename, delimiter, dirname, isAbsolute, join, relative, resolve, sep } = require('node:path');
const { promisify } = require('node:util');
const { deploymentKey, launch } = require('./runtime.cjs');

const runProcess = promisify(execFile);

const FOREIGN_ENV_KEY_RE = /^(?:ORCA|STABLY)_/i;
const SESSION_IDLE_TTL_MS = 60 * 60 * 1000;
const SESSION_SWEEP_INTERVAL_MS = 5 * 60 * 1000;
const LIST_MAX_DEPTH = 4;
const LIST_MAX_ITEMS = 500;
const LIST_MAX_ROLE_FILES = 200;
const LIST_MAX_SCANNED_FILES = 2000;
const MAX_UPLOAD_BYTES = 32 * 1024 * 1024;
const MAX_RAW_CHUNK_BYTES = 384 * 1024;
const CLIENT_UPLOAD_CHUNK_BYTES = 256 * 1024;
const MAX_CONCURRENT_UPLOADS_PER_ROOT = 3;
const UPLOAD_STALE_MS = 5 * 60 * 1000;
const UPLOAD_ALLOWED_EXTS = new Set([
  '.csv', '.tsv', '.parquet', '.json', '.jsonl', '.ndjson',
  '.duckdb', '.db', '.sqlite',
  '.pdf', '.docx', '.md', '.txt',
  '.ttl', '.owl', '.rdf', '.nt', '.nq', '.trig', '.jsonld',
  '.obda', '.r2rml', '.rq', '.sparql',
  '.yaml', '.yml', '.properties', '.zip'
]);
const UPLOAD_DENIED_EXTS = new Set([
  '.html', '.htm', '.svg', '.js', '.cjs', '.mjs',
  '.sh', '.bat', '.cmd', '.ps1', '.exe', '.jar', '.war'
]);
const WINDOWS_RESERVED_BASENAME_RE = /^(?:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\..*)?$/i;
const PROTECTED_UPLOAD_NAMES = new Set(['dyontop.json', 'dyontop-sources.json']);
const MANIFEST_MAX_BYTES = 16384;
const SOURCES_MANIFEST = 'dyontop-sources.json';
const SOURCES_MANIFEST_MAX_BYTES = 65536;
const FORBIDDEN_SECRET_KEY_RE = /(?:password|passwd|pwd|secret|token|apikey|api_key|hmac|credential|private_key)/i;
const SECRET_IN_URL_RE = /[?&;](?:password|pwd|sslpassword|token)=|\/\/[^/?#;]*@/i;
const SOURCE_CATEGORIES = ['vkg-jdbc', 'structured-file', 'kg-source', 'unstructured-doc'];
const STUDIO_CONFIG_JSON_NAMES = new Set([
  'dyontop.json', 'dyontop-sources.json', 'lenses.json', 'business.json',
  'functions.json', 'testsuite.json', 'workflows.json', 'identities.json',
  'pipelines.json', 'overrides.json', 'session.json',
  'package.json', 'package-lock.json', 'tsconfig.json'
]);
const STUDIO_CONFIG_JSON_SUFFIXES = [
  '.pipeline.json', '.pipeline.draft.json',
  '.overrides.json',
  '.testsuite.json', '.testsuite.draft.json',
  '.functions.json', '.functions.draft.json',
  '.lenses.json', '.lenses.draft.json',
  '.draft.json'
];

function isStudioConfigJsonFile(nameLower, relLower = '', manifestConfigPaths = null) {
  if (!nameLower.endsWith('.json')) return false;
  if (STUDIO_CONFIG_JSON_NAMES.has(nameLower)) return true;
  if (STUDIO_CONFIG_JSON_SUFFIXES.some(suffix => nameLower.endsWith(suffix))) return true;
  if (manifestConfigPaths && relLower && manifestConfigPaths.has(relLower)) return true;
  return false;
}

const STRUCTURED_SOURCE_EXTS = new Set(['.csv', '.tsv', '.parquet', '.json', '.jsonl', '.ndjson']);
const KG_SOURCE_EXTS = new Set(['.ttl', '.owl', '.rdf', '.nt', '.nq', '.trig', '.jsonld']);
const DOC_SOURCE_EXTS = new Set(['.pdf', '.docx', '.doc', '.md', '.txt']);
const DB_SOURCE_EXTS = new Set(['.duckdb', '.db', '.sqlite']);
const SKIP_LIST_DIRS = new Set([
  '.git', 'node_modules', '.dyontop-studio', '.dyontop',
  '.orca', '.claude', '.agents', '.codex', '.cursor', '.gemini',
  'target', 'build', 'dist', '.venv', 'venv', '__pycache__'
]);

function shouldSkipProjectDirEntry(entryName) {
  if (!entryName) return true;
  const lower = entryName.toLowerCase();
  return entryName.startsWith('.') || SKIP_LIST_DIRS.has(lower) || lower.endsWith('.part');
}

const ROLE_EXTENSIONS = [
  ['ontology', new Set(['.ttl', '.owl', '.rdf', '.nt', '.nq', '.trig', '.jsonld'])],
  ['mappings', new Set(['.obda', '.r2rml', '.mapping'])],
  ['queries', new Set(['.rq', '.sparql'])],
  ['archives', new Set(['.zip'])],
  ['databases', new Set(['.duckdb', '.db', '.sqlite'])],
  ['configs', new Set(['.yaml', '.yml', '.properties'])],
  ['documents', new Set(['.pdf', '.docx', '.doc', '.md', '.txt', '.csv', '.tsv', '.parquet', '.jsonl', '.ndjson'])]
];

function classifyProjectFileRole(nameLower) {
  if (isStudioConfigJsonFile(nameLower)) return 'configs';
  const dot = nameLower.lastIndexOf('.');
  if (dot < 0) return null;
  const ext = nameLower.slice(dot);
  if (ext === '.json') return 'documents';
  for (const [role, exts] of ROLE_EXTENSIONS) {
    if (exts.has(ext)) return role;
  }
  return null;
}

function classifyUploadMeta(fileName) {
  const lower = fileName.toLowerCase();
  const dot = lower.lastIndexOf('.');
  const ext = dot >= 0 ? lower.slice(dot) : '';
  const stem = dot > 0 ? fileName.slice(0, dot) : fileName;
  const suggestedLabel = stem.replace(/[_-]+/g, ' ').trim() || fileName;
  if (DB_SOURCE_EXTS.has(ext)) {
    return { detectedCategory: 'vkg-jdbc', detectedAdapter: 'jdbc', suggestedLabel };
  }
  if (STRUCTURED_SOURCE_EXTS.has(ext)) {
    return { detectedCategory: 'structured-file', detectedAdapter: 'duckdb-file', suggestedLabel };
  }
  if (KG_SOURCE_EXTS.has(ext)) {
    return { detectedCategory: 'kg-source', detectedAdapter: 'rdf-file', suggestedLabel };
  }
  if (DOC_SOURCE_EXTS.has(ext)) {
    return { detectedCategory: 'unstructured-doc', detectedAdapter: 'document-text', suggestedLabel };
  }
  return { detectedCategory: 'config', detectedAdapter: 'file', suggestedLabel };
}

function sanitizeUploadFileName(rawName) {
  if (typeof rawName !== 'string') throw new Error('Provide a valid file name.');
  const name = rawName.trim();
  if (!name || name.length > 200) throw new Error('File name must be between 1 and 200 characters.');
  if (/[\x00-\x1f\x7f]/.test(name) || name.startsWith('.') || name.includes('/') || name.includes('\\') || name.includes(':')) {
    throw new Error('File name contains unsupported characters or path separators.');
  }
  if (WINDOWS_RESERVED_BASENAME_RE.test(name)) {
    throw new Error('File name uses a reserved device name.');
  }
  const lower = name.toLowerCase();
  if (PROTECTED_UPLOAD_NAMES.has(lower)) {
    throw new Error('Use Project Configuration to edit manifest files.');
  }
  const dot = lower.lastIndexOf('.');
  if (dot <= 0) {
    throw new Error('Uploaded file must include a supported file extension.');
  }
  const ext = lower.slice(dot);
  if (UPLOAD_DENIED_EXTS.has(ext)) {
    throw new Error(`File type '${ext}' is rejected for security reasons.`);
  }
  if (!UPLOAD_ALLOWED_EXTS.has(ext)) {
    throw new Error(`Unsupported file type '${ext}'.`);
  }
  return { fileName: name, ext, stem: name.slice(0, dot) };
}

async function resolveSafeUploadDir(root, rawTargetDir, { create = false } = {}) {
  const relRaw = typeof rawTargetDir === 'string' ? rawTargetDir.trim().replace(/\\/g, '/') : '';
  if (!relRaw || relRaw === '.') return { dir: root, relDir: '' };
  if (relRaw.includes('\0') || isAbsolute(relRaw)) {
    throw new Error('Choose a target folder inside this project.');
  }
  const parts = relRaw.split('/').filter(Boolean);
  for (const part of parts) {
    if (part === '.' || part === '..' || part.startsWith('.') || /[\x00-\x1f\x7f:]/.test(part)
      || SKIP_LIST_DIRS.has(part.toLowerCase())) {
      throw new Error('Choose a valid target folder inside this project.');
    }
  }
  let current = root;
  for (const part of parts) {
    const next = join(current, part);
    try {
      const info = await lstat(next);
      if (info.isSymbolicLink() || !info.isDirectory()) {
        throw new Error('Target folder must be a regular directory inside this project.');
      }
      current = await realpath(next);
    } catch (error) {
      if (error && error.code === 'ENOENT') {
        if (!create) throw new Error('Target folder does not exist.');
        await mkdir(next, { mode: 0o755 });
        current = await realpath(next);
      } else {
        throw error;
      }
    }
    if (!isWithinRoot(root, current)) {
      throw new Error('Target folder escapes project root.');
    }
  }
  return { dir: current, relDir: parts.join('/') };
}

async function ensureSafeUploadsDir(root) {
  const dyDir = join(root, '.dyontop');
  const upDir = join(dyDir, 'uploads');
  for (const dir of [dyDir, upDir]) {
    try {
      const info = await lstat(dir);
      if (info.isSymbolicLink() || !info.isDirectory()) {
        throw new Error('Upload staging directory must be a regular folder inside this project.');
      }
    } catch (error) {
      if (error && error.code === 'ENOENT') {
        await mkdir(dir, { mode: 0o700 });
      } else {
        throw error;
      }
    }
  }
  return upDir;
}

function suggestNonCollidingName(dir, stem, ext) {
  for (let i = 2; i < 1000; i++) {
    const candidate = `${stem}-${i}${ext}`;
    if (!existsSync(join(dir, candidate))) return candidate;
  }
  return `${stem}-${Date.now()}${ext}`;
}

async function inspectProjectManifest(root) {
  const manifestPath = join(root, 'dyontop.json');
  try {
    const info = await lstat(manifestPath);
    if (info.isSymbolicLink() || !info.isFile()) {
      return { exists: false, valid: false };
    }
    if (info.size > MANIFEST_MAX_BYTES) {
      return { exists: true, valid: false };
    }
    const parsed = JSON.parse(await readFile(manifestPath, 'utf8'));
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      return { exists: true, valid: false };
    }
    return {
      exists: true,
      valid: true,
      workspace: typeof parsed.workspace === 'string' ? parsed.workspace.trim() : '',
      queryFile: parsed.files && typeof parsed.files === 'object' && typeof parsed.files.query === 'string'
        ? parsed.files.query.trim()
        : ''
    };
  } catch (error) {
    if (error && error.code === 'ENOENT') {
      return { exists: false, valid: false };
    }
    return { exists: true, valid: false };
  }
}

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

function isWithinRoot(base, target) {
  if (target === base) return true;
  const rel = relative(base, target);
  return Boolean(rel) && !isAbsolute(rel) && !rel.split(sep).some(part => ['..', '.git'].includes(part.toLowerCase()));
}

async function resolveImportDirectory(root, rawDir) {
  if (typeof rawDir !== 'string' || !rawDir.trim() || rawDir.includes('\0')) {
    throw new Error('Choose a source folder within this project.');
  }
  const trimmed = rawDir.trim();
  const candidate = isAbsolute(trimmed) ? resolve(trimmed) : resolve(root, trimmed);
  let target;
  try {
    target = await realpath(candidate);
  } catch {
    throw new Error('The selected source folder is unavailable.');
  }
  const info = await stat(target);
  if (!info.isDirectory()) {
    throw new Error('Choose a source folder within this project.');
  }
  if (isWithinRoot(root, target)) {
    return target;
  }
  const allowedExternal = process.env.DYONTOP_ALLOW_IMPORT_ROOT?.trim();
  if (allowedExternal) {
    try {
      const allowedRoot = await realpath(allowedExternal);
      if (isWithinRoot(allowedRoot, target)) {
        return target;
      }
    } catch {
      // Ignore misconfigured external root and fail closed below.
    }
  }
  throw new Error('Choose a source folder within this project.');
}

async function resolveWorkspaceInputZip(root, rawPath) {
  if (typeof rawPath !== 'string' || !rawPath.trim() || rawPath.includes('\0')) {
    throw new Error('Choose a workspace ZIP within this project.');
  }
  const candidate = resolve(root, rawPath.trim());
  let archive;
  try {
    archive = await realpath(candidate);
  } catch {
    throw new Error('The selected workspace ZIP is unavailable.');
  }
  if (!archive.toLowerCase().endsWith('.zip')) {
    throw new Error('Choose a workspace ZIP file.');
  }
  const workspacePath = relativeProjectFile(root, archive);
  const info = await stat(archive);
  if (!info.isFile()) {
    throw new Error('Choose a workspace ZIP file.');
  }
  return { archive, workspacePath };
}

async function resolveOutputZip(root, rawOutput) {
  if (typeof rawOutput !== 'string' || !rawOutput.trim() || rawOutput.includes('\0')) {
    throw new Error('Choose an output workspace ZIP path within this project.');
  }
  const trimmed = rawOutput.trim();
  if (!trimmed.toLowerCase().endsWith('.zip')) {
    throw new Error('Save the workspace as a .zip file.');
  }
  const candidate = resolve(root, trimmed);
  try {
    const existing = await lstat(candidate);
    if (existing.isSymbolicLink()) {
      throw new Error('Choose a file within this project.');
    }
    if (existing.isDirectory()) {
      throw new Error('Save the workspace as a .zip file.');
    }
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }
  const parentPath = dirname(candidate);
  let parent;
  try {
    parent = await realpath(parentPath);
  } catch {
    throw new Error('The output folder does not exist inside this project.');
  }
  if (!isWithinRoot(root, parent)) {
    throw new Error('Choose a file within this project.');
  }
  const archive = join(parent, basename(candidate));
  const workspacePath = relativeProjectFile(root, archive);
  return { archive, workspacePath };
}

async function readManifestConfigJsonPaths(root) {
  const paths = new Set();
  const manifestPath = join(root, 'dyontop.json');
  try {
    const info = await lstat(manifestPath);
    if (info.isSymbolicLink() || !info.isFile() || info.size > MANIFEST_MAX_BYTES) return paths;
    const parsed = JSON.parse(await readFile(manifestPath, 'utf8'));
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed) && parsed.files && typeof parsed.files === 'object') {
      for (const value of Object.values(parsed.files)) {
        if (typeof value === 'string' && value.trim()) {
          const norm = value.trim().replace(/\\/g, '/').replace(/^\.\//, '').toLowerCase();
          if (norm.endsWith('.json')) paths.add(norm);
        }
      }
    }
  } catch {
    // Ignore missing or invalid manifest here; inspectProjectManifest reports status.
  }
  return paths;
}

async function listProjectFiles(root, projectState = null) {
  const manifestJsonPaths = await readManifestConfigJsonPaths(root);
  const archives = [];
  const directories = ['.'];
  const seenDirs = new Set(['.']);
  const seenFiles = new Set();
  const collectedByRole = {
    ontology: [],
    mappings: [],
    queries: [],
    archives: [],
    databases: [],
    configs: [],
    documents: []
  };
  const counts = {
    ontology: 0,
    mappings: 0,
    queries: 0,
    archives: 0,
    databases: 0,
    configs: 0,
    documents: 0
  };
  const queue = [{ dir: root, depth: 0 }];
  let scannedFiles = 0;

  while (queue.length > 0 && (archives.length + directories.length) < LIST_MAX_ITEMS && scannedFiles < LIST_MAX_SCANNED_FILES) {
    const { dir, depth } = queue.shift();
    let entries;
    try {
      entries = await readdir(dir, { withFileTypes: true });
    } catch {
      continue;
    }
    entries.sort((a, b) => a.name.localeCompare(b.name));
    for (const entry of entries) {
      if ((archives.length + directories.length) >= LIST_MAX_ITEMS || scannedFiles >= LIST_MAX_SCANNED_FILES) break;
      const nameLower = entry.name.toLowerCase();
      if (shouldSkipProjectDirEntry(entry.name)) continue;
      const fullPath = join(dir, entry.name);
      let real;
      try {
        real = await realpath(fullPath);
      } catch {
        continue;
      }
      if (!isWithinRoot(root, real)) continue;
      let rel;
      try {
        rel = relativeProjectFile(root, real);
      } catch {
        continue;
      }
      if (rel.split('/').some(part => shouldSkipProjectDirEntry(part))) continue;
      let info;
      try {
        info = await stat(real);
      } catch {
        continue;
      }
      if (info.isDirectory()) {
        if (shouldSkipProjectDirEntry(entry.name)) continue;
        if (!seenDirs.has(rel)) {
          seenDirs.add(rel);
          directories.push(rel);
          if (depth + 1 < LIST_MAX_DEPTH) {
            queue.push({ dir: real, depth: depth + 1 });
          }
        }
      } else if (info.isFile()) {
        if (seenFiles.has(rel)) continue;
        seenFiles.add(rel);
        scannedFiles++;
        if (nameLower.endsWith('.zip')) {
          archives.push(rel);
        }
        const dot = nameLower.lastIndexOf('.');
        const ext = dot >= 0 ? nameLower.slice(dot) : '';
        if (ext) {
          for (const [role, exts] of ROLE_EXTENSIONS) {
            if (exts.has(ext)) {
              collectedByRole[role].push(rel);
            }
          }
          if (ext === '.json') {
            if (isStudioConfigJsonFile(nameLower, rel.toLowerCase(), manifestJsonPaths)) {
              collectedByRole.configs.push(rel);
            } else {
              collectedByRole.documents.push(rel);
            }
          }
        }
      }
    }
  }
  archives.sort((a, b) => a.localeCompare(b));
  const subdirs = directories.slice(1).sort((a, b) => a.localeCompare(b));
  const filesByRole = {};
  for (const role of Object.keys(collectedByRole)) {
    const unique = Array.from(new Set(collectedByRole[role])).sort((a, b) => a.localeCompare(b));
    counts[role] = unique.length;
    filesByRole[role] = unique.slice(0, LIST_MAX_ROLE_FILES);
  }
  const manifest = await inspectProjectManifest(root);
  const services = {
    sparqlRunning: Boolean(projectState?.sparql?.running),
    sparqlUrl: projectState?.sparql?.running ? projectState.sparql.url : '',
    actionRunning: Boolean(projectState?.deployed?.running),
    actionUrl: projectState?.deployed?.running ? projectState.deployed.url : ''
  };
  return {
    ok: true,
    archives,
    directories: ['.', ...subdirs],
    overview: { manifest, counts, filesByRole, services }
  };
}

function createOntologyWorkbenchService({ engine, profile, dataHome, sample, resolveProject, uiHooks = null }) {
  const java = engine ? join(engine, 'runtime', 'bin', process.platform === 'win32' ? 'java.exe' : 'java') : '';
  const launcher = engine ? join(engine, 'workspace-cli.jar') : '';
  const sampleWorkspace = sample ? join(sample, 'Maintenance graph.zip') : '';
  const runtimeData = join(dataHome || profile, 'runtime');
  const projects = new Map();
  const sessions = new Map();
  const uploads = new Map();
  const rootLocks = new Map();
  let disposed = false;

  async function withRootLock(root, fn) {
    const prev = rootLocks.get(root) || Promise.resolve();
    let release;
    const next = new Promise(r => { release = r; });
    rootLocks.set(root, prev.then(() => next));
    await prev;
    try {
      return await fn();
    } finally {
      release();
      if (rootLocks.get(root) === next) rootLocks.delete(root);
    }
  }

  async function disposeUpload(uploadId, state) {
    uploads.delete(uploadId);
    try { await state.handle?.close(); } catch {}
    if (state.partPath) await rm(state.partPath, { force: true }).catch(() => {});
  }

  function sweepStaleUploads(now = Date.now()) {
    for (const [id, st] of uploads.entries()) {
      if (now - st.updatedAt > UPLOAD_STALE_MS) {
        disposeUpload(id, st).catch(() => {});
      }
    }
  }

  const sweepTimer = setInterval(() => evictExpiredSessions(), SESSION_SWEEP_INTERVAL_MS);
  sweepTimer.unref?.();

  async function runtimeFolder(prefix) {
    await mkdir(runtimeData, { recursive: true, mode: 0o700 });
    return mkdtemp(join(runtimeData, prefix));
  }

  function evictExpiredSessions(now = Date.now()) {
    sweepStaleUploads(now);
    for (const [key, session] of sessions.entries()) {
      if (now - session.lastActiveAt > SESSION_IDLE_TTL_MS) {
        abortSessionReads(session);
        sessions.delete(key);
      }
    }
  }

  function abortSessionReads(session) {
    for (const sp of session.projects.values()) {
      for (const controller of sp.reads.values()) controller.abort();
      sp.reads.clear();
    }
  }

  function projectStateFor(root) {
    if (!projects.has(root)) {
      projects.set(root, {
        root,
        sparql: null,
        deployed: null,
        startingSparql: false,
        startingActions: false,
        config: null,
        configUpdate: false,
        editing: false,
        applying: false,
        generation: 0
      });
    }
    return projects.get(root);
  }

  function sessionProjectFor(sessionKey, root) {
    const now = Date.now();
    evictExpiredSessions(now);
    if (!sessions.has(sessionKey)) {
      sessions.set(sessionKey, { lastActiveAt: now, projects: new Map() });
    }
    const session = sessions.get(sessionKey);
    session.lastActiveAt = now;
    if (!session.projects.has(root)) {
      session.projects.set(root, {
        root,
        jdbcPassword: undefined,
        sourceSecrets: new Map(),
        service: null,
        review: null,
        reads: new Map(),
        importDirectory: null
      });
    }
    return session.projects.get(root);
  }

  function resetProjectRuntime(projectState, { clearPasswords = false } = {}) {
    projectState.sparql?.stop();
    projectState.deployed?.stop();
    projectState.sparql = null;
    projectState.deployed = null;
    projectState.generation++;
    for (const session of sessions.values()) {
      const sp = session.projects.get(projectState.root);
      if (!sp) continue;
      for (const controller of sp.reads.values()) controller.abort();
      sp.reads.clear();
      sp.service = null;
      sp.review = null;
      if (clearPasswords) {
        sp.jdbcPassword = undefined;
        sp.sourceSecrets.clear();
      }
    }
  }

  function disposeSession(sessionKey, { stopProjectServices = false } = {}) {
    const session = sessions.get(sessionKey);
    if (!session) return;
    abortSessionReads(session);
    const touchedRoots = [...session.projects.keys()];
    sessions.delete(sessionKey);
    if (!stopProjectServices) return;
    for (const root of touchedRoots) {
      const stillUsed = [...sessions.values()].some(other => other.projects.has(root));
      if (!stillUsed) {
        const ps = projects.get(root);
        if (ps) resetProjectRuntime(ps, { clearPasswords: true });
      }
    }
  }

  function disposeAll() {
    disposed = true;
    clearInterval(sweepTimer);
    for (const [id, st] of uploads.entries()) disposeUpload(id, st).catch(() => {});
    for (const session of sessions.values()) abortSessionReads(session);
    for (const ps of projects.values()) resetProjectRuntime(ps, { clearPasswords: true });
    sessions.clear();
    projects.clear();
  }

  async function invokeProjectSources(execState, input, sourceSecret) {
    const argv = [
      `-Ddyontop.home=${engine}`, `-Ddyontop.data=${join(profile, 'engine-data')}`,
      `-Dlogback.configurationFile=${join(engine, 'log', 'logback.xml')}`, '-jar', launcher,
      'workspace', 'project-sources', '--project', execState.root
    ];
    const env = cleanStudioSubprocessEnv();
    delete env.DYONTOP_ACTION_TOKEN;
    delete env.DYONTOP_JDBC_PASSWORD;
    delete env.DYONTOP_SOURCE_SECRET;
    if (execState.jdbcPassword !== undefined) env.DYONTOP_JDBC_PASSWORD = execState.jdbcPassword;
    if (typeof sourceSecret === 'string' && sourceSecret.length > 0) env.DYONTOP_SOURCE_SECRET = sourceSecret;
    try {
      const processResult = runProcess(java, argv, {
        cwd: execState.root, env, windowsHide: true, timeout: 45000, maxBuffer: 8 * 1024 * 1024, encoding: 'utf8'
      });
      processResult.child.stdin.on('error', () => {});
      processResult.child.stdin.end(JSON.stringify(input));
      const { stdout } = await processResult;
      return JSON.parse(stdout);
    } catch (error) {
      try {
        return JSON.parse(error.stdout);
      } catch {
        return { ok: false, message: 'The Dynamic Ontop engine could not inspect this data source.' };
      }
    }
  }

  async function invokeProjectPipeline(execState, input) {
    const argv = [
      `-Ddyontop.home=${engine}`, `-Ddyontop.data=${join(profile, 'engine-data')}`,
      `-Dlogback.configurationFile=${join(engine, 'log', 'logback.xml')}`, '-jar', launcher,
      'workspace', 'project-pipeline', '--project', execState.root
    ];
    const env = cleanStudioSubprocessEnv();
    delete env.DYONTOP_ACTION_TOKEN;
    delete env.DYONTOP_JDBC_PASSWORD;
    delete env.DYONTOP_SOURCE_SECRET;
    if (execState.jdbcPassword !== undefined) env.DYONTOP_JDBC_PASSWORD = execState.jdbcPassword;
    try {
      const processResult = runProcess(java, argv, {
        cwd: execState.root, env, windowsHide: true, timeout: 60000, maxBuffer: 16 * 1024 * 1024, encoding: 'utf8'
      });
      processResult.child.stdin.on('error', () => {});
      processResult.child.stdin.end(JSON.stringify(input));
      const { stdout } = await processResult;
      return JSON.parse(stdout);
    } catch (error) {
      try {
        return JSON.parse(error.stdout);
      } catch {
        return { ok: false, message: 'The Dynamic Ontop engine could not finish this pipeline operation.' };
      }
    }
  }

  async function invokeProjectModeler(execState, input) {
    const argv = [
      `-Ddyontop.home=${engine}`, `-Ddyontop.data=${join(profile, 'engine-data')}`,
      `-Dlogback.configurationFile=${join(engine, 'log', 'logback.xml')}`, '-jar', launcher,
      'workspace', 'project-modeler', '--project', execState.root
    ];
    const env = cleanStudioSubprocessEnv();
    delete env.DYONTOP_ACTION_TOKEN;
    delete env.DYONTOP_JDBC_PASSWORD;
    delete env.DYONTOP_SOURCE_SECRET;
    if (execState.jdbcPassword !== undefined) env.DYONTOP_JDBC_PASSWORD = execState.jdbcPassword;
    try {
      const processResult = runProcess(java, argv, {
        cwd: execState.root, env, windowsHide: true, timeout: 60000, maxBuffer: 16 * 1024 * 1024, encoding: 'utf8'
      });
      processResult.child.stdin.on('error', () => {});
      processResult.child.stdin.end(JSON.stringify(input));
      const { stdout } = await processResult;
      return JSON.parse(stdout);
    } catch (error) {
      try {
        return JSON.parse(error.stdout);
      } catch {
        return { ok: false, message: 'The Dynamic Ontop engine could not finish this ontology modeler operation.' };
      }
    }
  }

  async function invokeProjectActions(execState, input) {
    const argv = [
      `-Ddyontop.home=${engine}`, `-Ddyontop.data=${join(profile, 'engine-data')}`,
      `-Dlogback.configurationFile=${join(engine, 'log', 'logback.xml')}`, '-jar', launcher,
      'workspace', 'project-actions', '--project', execState.root
    ];
    const env = cleanStudioSubprocessEnv();
    delete env.DYONTOP_ACTION_TOKEN;
    delete env.DYONTOP_JDBC_PASSWORD;
    delete env.DYONTOP_SOURCE_SECRET;
    if (execState.jdbcPassword !== undefined) env.DYONTOP_JDBC_PASSWORD = execState.jdbcPassword;
    try {
      const processResult = runProcess(java, argv, {
        cwd: execState.root, env, windowsHide: true, timeout: 60000, maxBuffer: 16 * 1024 * 1024, encoding: 'utf8'
      });
      processResult.child.stdin.on('error', () => {});
      processResult.child.stdin.end(JSON.stringify(input));
      const { stdout } = await processResult;
      return JSON.parse(stdout);
    } catch (error) {
      try {
        return JSON.parse(error.stdout);
      } catch {
        return { ok: false, message: 'The Dynamic Ontop engine could not finish this actions/functions operation.' };
      }
    }
  }

  async function workspace(execState, command, options = [], service = null, signal, input) {
    const argv = [
      `-Ddyontop.home=${engine}`, `-Ddyontop.data=${join(profile, 'engine-data')}`,
      `-Dlogback.configurationFile=${join(engine, 'log', 'logback.xml')}`, '-jar', launcher,
      'workspace', command, ...(execState.root ? ['--project', execState.root] : []),
      ...(execState.archive ? ['--workspace', execState.archive] : []), ...options
    ];
    if (service) argv.push('--endpoint', service.endpoint);
    const env = cleanStudioSubprocessEnv();
    delete env.DYONTOP_ACTION_TOKEN;
    delete env.DYONTOP_JDBC_PASSWORD;
    if (service) env.DYONTOP_ACTION_TOKEN = service.token;
    if (execState.jdbcPassword !== undefined) env.DYONTOP_JDBC_PASSWORD = execState.jdbcPassword;
    try {
      const processResult = runProcess(java, argv, {
        cwd: execState.root, env, signal, windowsHide: true, timeout: 45000, maxBuffer: 8 * 1024 * 1024, encoding: 'utf8'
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

  async function configuration(projectState, operation, input) {
    const result = await workspace({ root: projectState.root }, 'project-ontology', [], null, undefined, { ...input, operation });
    if (!result.ok && operation === 'read' && projectState.config) {
      resetProjectRuntime(projectState, { clearPasswords: true });
      projectState.config = null;
    }
    if (result.ok && result.config) {
      if (projectState.config && JSON.stringify(projectState.config) !== JSON.stringify(result)) {
        resetProjectRuntime(projectState, { clearPasswords: true });
      }
      projectState.config = result;
    }
    if (result.ok && (operation === 'save-file' || operation === 'save-role-file')) {
      resetProjectRuntime(projectState, { clearPasswords: input.role === 'jdbc' });
    }
    return result;
  }

  async function readLatest(sessionProject, command, options, service) {
    sessionProject.reads.get(command)?.abort();
    const controller = new AbortController();
    sessionProject.reads.set(command, controller);
    try {
      return await workspace(sessionProject, command, options, service, controller.signal);
    } finally {
      if (sessionProject.reads.get(command) === controller) sessionProject.reads.delete(command);
    }
  }

  async function handle(sessionKey, operation, input = {}, context = {}) {
    if (disposed) return { ok: false, message: 'The Studio workbench is shutting down.' };
    if (!engine || !existsSync(launcher) || !existsSync(java)) {
      return { ok: false, message: 'Dynamic Ontop engine is not configured on this server.' };
    }
    const resolver = context.resolveProject || resolveProject;
    const isDisposed = context.isDisposed || (() => disposed);
    const uiContext = context.uiContext;

    const project = typeof input.projectId === 'string' && resolver?.(input.projectId);
    if (!project) return { ok: false, message: 'Open a local Studio project to use its dynamic ontology.' };
    let root;
    try {
      root = await realpath(project);
    } catch {
      return { ok: false, message: 'The selected project folder is unavailable.' };
    }
    if (isDisposed()) return { ok: false, message: 'The Studio window closed.' };

    if (operation === 'list-project-files') {
      return listProjectFiles(root, projects.get(root));
    }

    const projectState = projectStateFor(root);
    const sessionProject = sessionProjectFor(sessionKey, root);

    if (operation === 'upload-project-file-begin') {
      sweepStaleUploads();
      try {
        const { fileName, ext, stem } = sanitizeUploadFileName(input.fileName);
        const totalBytes = Number(input.totalBytes);
        if (!Number.isInteger(totalBytes) || totalBytes < 0 || totalBytes > MAX_UPLOAD_BYTES) {
          return { ok: false, message: `File size must be between 0 and ${MAX_UPLOAD_BYTES} bytes.` };
        }
        const overwrite = input.overwrite === true;
        const { dir: destDir, relDir } = await resolveSafeUploadDir(root, input.targetDir, { create: true });
        const destPath = join(destDir, fileName);
        const relPath = relDir ? `${relDir}/${fileName}` : fileName;
        try {
          const existing = await lstat(destPath);
          if (existing.isSymbolicLink() || !existing.isFile()) {
            return { ok: false, message: 'Destination path must be a regular file inside this project.' };
          }
          if (!overwrite) {
            const suggestedName = suggestNonCollidingName(destDir, stem, ext);
            return {
              ok: false,
              code: 'FILE_EXISTS',
              error: `A file named '${fileName}' already exists.`,
              message: `A file named '${fileName}' already exists.`,
              suggestedName,
              relativePath: relPath
            };
          }
        } catch (error) {
          if (error.code !== 'ENOENT') throw error;
        }
        let activeCount = 0;
        for (const st of uploads.values()) {
          if (st.sessionKey === sessionKey && st.root === root) activeCount++;
        }
        if (activeCount >= MAX_CONCURRENT_UPLOADS_PER_ROOT) {
          return { ok: false, message: `At most ${MAX_CONCURRENT_UPLOADS_PER_ROOT} concurrent uploads are allowed per project.` };
        }
        const uploadsDir = await ensureSafeUploadsDir(root);
        const uploadId = randomUUID();
        const partPath = join(uploadsDir, `${uploadId}.part`);
        const handle = await openFile(partPath, 'wx', 0o600);
        uploads.set(uploadId, {
          uploadId,
          sessionKey,
          root,
          destDir,
          destPath,
          relPath,
          fileName,
          stem,
          ext,
          totalBytes,
          overwrite,
          expectedIndex: 0,
          receivedBytes: 0,
          partPath,
          handle,
          hash: createHash('sha256'),
          updatedAt: Date.now()
        });
        return { ok: true, uploadId, chunkBytes: CLIENT_UPLOAD_CHUNK_BYTES, relativePath: relPath };
      } catch (error) {
        return { ok: false, message: error.message };
      }
    }

    if (operation === 'upload-project-file-chunk') {
      const uploadId = typeof input.uploadId === 'string' ? input.uploadId : '';
      const state = uploads.get(uploadId);
      if (!state || state.sessionKey !== sessionKey || state.root !== root) {
        return { ok: false, message: 'Upload session not found or expired.' };
      }
      if (!Number.isInteger(input.index) || input.index !== state.expectedIndex) {
        return { ok: false, message: `Unexpected chunk index ${input.index}; expected ${state.expectedIndex}.` };
      }
      if (typeof input.dataBase64 !== 'string') {
        return { ok: false, message: 'Provide Base64 chunk payload.' };
      }
      const chunk = Buffer.from(input.dataBase64, 'base64');
      if (chunk.length > MAX_RAW_CHUNK_BYTES) {
        await disposeUpload(uploadId, state);
        return { ok: false, message: `Chunk exceeds ${MAX_RAW_CHUNK_BYTES} byte limit.` };
      }
      if (state.receivedBytes + chunk.length > state.totalBytes) {
        await disposeUpload(uploadId, state);
        return { ok: false, message: 'Uploaded data exceeds declared totalBytes.' };
      }
      try {
        if (chunk.length > 0) {
          await state.handle.write(chunk, 0, chunk.length, state.receivedBytes);
          state.hash.update(chunk);
        }
        state.receivedBytes += chunk.length;
        state.expectedIndex += 1;
        state.updatedAt = Date.now();
        return { ok: true, uploadId, receivedBytes: state.receivedBytes };
      } catch (error) {
        await disposeUpload(uploadId, state);
        return { ok: false, message: error.message };
      }
    }

    if (operation === 'upload-project-file-commit') {
      const uploadId = typeof input.uploadId === 'string' ? input.uploadId : '';
      const state = uploads.get(uploadId);
      if (!state || state.sessionKey !== sessionKey || state.root !== root) {
        return { ok: false, message: 'Upload session not found or expired.' };
      }
      return withRootLock(root, async () => {
        try {
          if (state.receivedBytes !== state.totalBytes) {
            throw new Error(`Upload incomplete: received ${state.receivedBytes} of ${state.totalBytes} bytes.`);
          }
          const sha256 = state.hash.digest('hex');
          if (typeof input.expectedSha256 === 'string' && input.expectedSha256.trim()) {
            if (input.expectedSha256.trim().toLowerCase() !== sha256.toLowerCase()) {
              throw new Error('Uploaded file SHA-256 checksum mismatch.');
            }
          }
          await state.handle.close();
          state.handle = null;
          const realDir = await realpath(state.destDir);
          if (!isWithinRoot(root, realDir)) {
            throw new Error('Upload destination escapes project root.');
          }
          try {
            const existing = await lstat(state.destPath);
            if (existing.isSymbolicLink() || !existing.isFile()) {
              throw new Error('Destination path must be a regular file inside this project.');
            }
            if (!state.overwrite) {
              const suggestedName = suggestNonCollidingName(realDir, state.stem, state.ext);
              uploads.delete(uploadId);
              await rm(state.partPath, { force: true }).catch(() => {});
              return {
                ok: false,
                code: 'FILE_EXISTS',
                error: `A file named '${state.fileName}' already exists.`,
                message: `A file named '${state.fileName}' already exists.`,
                suggestedName,
                relativePath: state.relPath
              };
            }
          } catch (error) {
            if (error.code !== 'ENOENT') throw error;
          }
          await rename(state.partPath, state.destPath);
          uploads.delete(uploadId);
          const meta = classifyUploadMeta(state.fileName);
          return {
            ok: true,
            relativePath: state.relPath,
            sizeBytes: state.totalBytes,
            sha256,
            ...meta
          };
        } catch (error) {
          await disposeUpload(uploadId, state);
          return { ok: false, message: error.message };
        }
      });
    }

    if (operation === 'upload-project-file-abort') {
      const uploadId = typeof input.uploadId === 'string' ? input.uploadId : '';
      const state = uploads.get(uploadId);
      if (state && state.sessionKey === sessionKey && state.root === root) {
        await disposeUpload(uploadId, state);
      }
      return { ok: true };
    }

    if (operation === 'sources-list') {
      return listProjectSourcesFast(root, sessionProject);
    }
    if (operation === 'source-secret') {
      const alias = typeof input.alias === 'string' ? input.alias.trim() : '';
      const secret = input.secret;
      if (!/^[A-Za-z0-9._-]{1,64}$/.test(alias)) {
        return { ok: false, message: 'Provide a valid secret alias.' };
      }
      if (secret === null || secret === '') {
        sessionProject.sourceSecrets.delete(alias);
        return { ok: true, alias, stored: false };
      }
      if (typeof secret !== 'string' || secret.length > 4096 || secret.includes('\0')) {
        return { ok: false, message: 'Enter a valid credential value.' };
      }
      sessionProject.sourceSecrets.set(alias, secret);
      return { ok: true, alias, stored: true };
    }
    if (operation === 'sources-save') {
      return saveProjectSourcesFast(root, input, sessionProject);
    }
    if (operation === 'pipeline-list') {
      return listPipelinesFast(root, sessionProject);
    }
    if (operation === 'pipeline-load') {
      return loadPipelineFast(root, input, sessionProject);
    }
    if (operation === 'pipeline-save') {
      return savePipelineFast(root, input, sessionProject);
    }
    if (operation === 'pipeline-override-save') {
      return savePipelineOverrideFast(root, input);
    }
    if (operation === 'pipeline-draft-read') {
      return readPipelineDraftFast(root, input, sessionProject);
    }
    if (operation === 'pipeline-draft-accept') {
      return acceptPipelineDraftFast(root, input, sessionProject);
    }
    if (['pipeline-compile', 'pipeline-preview', 'pipeline-materialize', 'pipeline-create', 'pipeline-rename', 'pipeline-delete'].includes(operation)) {
      const opName = operation.slice('pipeline-'.length);
      const payload = {
        ...input,
        operation: opName
      };
      delete payload.projectId;
      const result = await invokeProjectPipeline(sessionProject, payload);
      if (result.ok && operation === 'pipeline-materialize') {
        resetProjectRuntime(projectState, { clearPasswords: false });
      }
      return result;
    }
    if (['modeler-scene', 'modeler-catalog', 'modeler-validate', 'modeler-diff', 'modeler-sql-preview'].includes(operation)) {
      const opName = operation.slice('modeler-'.length);
      const payload = { ...input, operation: opName };
      delete payload.projectId;
      return invokeProjectModeler(sessionProject, payload);
    }
    if (['modeler-apply-ops', 'modeler-save-raw', 'modeler-publish', 'modeler-discard'].includes(operation)) {
      if (projectState.applying || projectState.configUpdate || projectState.editing) {
        return { ok: false, message: 'Wait for the project operation to finish.' };
      }
      projectState.editing = true;
      try {
        const opName = operation.slice('modeler-'.length);
        const payload = { ...input, operation: opName };
        delete payload.projectId;
        const result = await invokeProjectModeler(sessionProject, payload);
        if (result.ok && operation === 'modeler-publish') {
          projectState.config = null;
          resetProjectRuntime(projectState, { clearPasswords: false });
        }
        return result;
      } finally {
        projectState.editing = false;
      }
    }
    if (['actions-scene', 'actions-eval-function', 'actions-run-suite', 'actions-preflight-sandbox', 'actions-diff'].includes(operation)) {
      const opName = operation.slice('actions-'.length);
      const payload = { ...input, operation: opName };
      delete payload.projectId;
      return invokeProjectActions(sessionProject, payload);
    }
    if (['actions-apply-ops', 'actions-load-starter', 'actions-publish', 'actions-discard'].includes(operation)) {
      if (projectState.applying || projectState.configUpdate || projectState.editing) {
        return { ok: false, message: 'Wait for the project operation to finish.' };
      }
      projectState.editing = true;
      try {
        const opName = operation.slice('actions-'.length);
        const payload = { ...input, operation: opName };
        delete payload.projectId;
        const result = await invokeProjectActions(sessionProject, payload);
        if (result.ok && operation === 'actions-publish') {
          projectState.config = null;
          resetProjectRuntime(projectState, { clearPasswords: false });
        }
        return result;
      } finally {
        projectState.editing = false;
      }
    }
    if (['source-probe', 'source-catalog', 'source-sample'].includes(operation)) {
      const sourceId = typeof input.sourceId === 'string' ? input.sourceId.trim() : '';
      if (!sourceId || sourceId.length > 128) {
        return { ok: false, message: 'Select a valid data source.' };
      }
      const listed = await listProjectSourcesFast(root, sessionProject);
      const selected = listed.ok ? listed.sources.find(item => item.id === sourceId) : null;
      let resolvedSecret;
      if (selected?.secretRef?.kind === 'session') {
        resolvedSecret = sessionProject.sourceSecrets.get(selected.secretRef.alias)
          ?? (selected.secretRef.alias === 'project-jdbc' ? sessionProject.jdbcPassword : undefined);
      } else if (selected?.secretRef?.kind === 'env') {
        const envKey = selected.secretRef.alias;
        if (!FOREIGN_ENV_KEY_RE.test(envKey) && /^[A-Z0-9_]{1,64}$/.test(envKey)) {
          resolvedSecret = process.env[envKey];
        }
      } else if (selected?.category === 'vkg-jdbc' && sessionProject.jdbcPassword !== undefined) {
        resolvedSecret = sessionProject.jdbcPassword;
      }
      const opName = operation.slice('source-'.length);
      const payload = {
        operation: opName,
        sourceId,
        ...(typeof input.table === 'string' ? { table: input.table.slice(0, 256) } : {}),
        ...(Number.isInteger(input.limit) ? { limit: Math.max(1, Math.min(input.limit, 50)) } : {})
      };
      return invokeProjectSources(sessionProject, payload, resolvedSecret);
    }

    if (projectState.applying || projectState.configUpdate || projectState.editing) {
      return { ok: false, message: 'Wait for the project operation to finish.' };
    }

    if (['project-config', 'save-config', 'read-config-file', 'save-config-file', 'save-role-file', 'create-starter-workspace', 'open', 'import-workspace'].includes(operation)) {
      const writes = !['project-config', 'read-config-file'].includes(operation);
      if (writes) {
        projectState.configUpdate = true;
        projectState.editing = true;
      }
      try {
        switch (operation) {
          case 'project-config':
            return await configuration(projectState, 'read');
          case 'save-config':
            return await configuration(projectState, 'save', { config: input.config, revision: input.revision });
          case 'read-config-file':
            return await configuration(projectState, 'read-file', { role: input.role });
          case 'save-config-file':
            return await configuration(projectState, 'save-file', {
              role: input.role, content: input.content, revision: input.revision, configRevision: input.configRevision
            });
          case 'save-role-file':
            return await configuration(projectState, 'save-role-file', {
              role: input.role,
              ...(typeof input.path === 'string' ? { path: input.path } : {}),
              ...(typeof input.content === 'string' ? { content: input.content } : {}),
              ...(typeof input.revision === 'string' ? { revision: input.revision } : {}),
              ...(input.useInherited === true ? { useInherited: true } : {}),
              ...(input.ignoreFileRevision === true ? { ignoreFileRevision: true } : {}),
              configRevision: typeof input.configRevision === 'string' ? input.configRevision : ''
            });
          case 'create-starter-workspace': {
            const before = await configuration(projectState, 'read');
            if (!before.ok) return before;
            const kind = input.kind === 'blank' ? 'blank' : 'maintenance';
            if (kind === 'maintenance' && sampleWorkspace && existsSync(sampleWorkspace)) {
              const destName = 'Maintenance graph.zip';
              const destPath = join(root, destName);
              if (!existsSync(destPath)) {
                await copyFile(sampleWorkspace, destPath);
              }
              return await configuration(projectState, 'save', {
                config: { ...before.config, workspace: destName }, revision: before.revision
              });
            }
            return await configuration(projectState, 'save-role-file', {
              role: 'ontology',
              path: 'ontology/model.ttl',
              content: '@prefix ex: <https://example.org/model#> .\n@prefix owl: <http://www.w3.org/2002/07/owl#> .\n@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n\nex:Asset a owl:Class ;\n    rdfs:label "Asset" .\n',
              configRevision: before.revision
            });
          }
          case 'open': {
            const before = await configuration(projectState, 'read');
            if (!before.ok) return before;
            let archive;
            let workspacePath;
            if (typeof input.workspacePath === 'string' && input.workspacePath.trim()) {
              ({ archive, workspacePath } = await resolveWorkspaceInputZip(root, input.workspacePath));
            } else if (uiHooks?.openWorkspaceFile) {
              const selected = await uiHooks.openWorkspaceFile({ root, uiContext });
              if (!selected) return { ok: true, canceled: true };
              archive = await realpath(selected);
              workspacePath = relativeProjectFile(root, archive);
            } else {
              return { ok: false, message: 'Choose a workspace ZIP within this project.' };
            }
            const checked = await workspace({ archive }, 'info');
            if (!checked.ok) return checked;
            return await configuration(projectState, 'save', {
              config: { ...before.config, workspace: workspacePath }, revision: before.revision
            });
          }
          case 'import-workspace': {
            const folder = sessionProject.importDirectory;
            if (!folder) return { ok: false, message: 'Preview a source folder first.' };
            const before = await configuration(projectState, 'read');
            if (!before.ok) return before;
            let archive;
            let workspacePath;
            if (typeof input.outputPath === 'string' && input.outputPath.trim()) {
              ({ archive, workspacePath } = await resolveOutputZip(root, input.outputPath));
            } else if (uiHooks?.saveWorkspaceFile) {
              const selected = await uiHooks.saveWorkspaceFile({ root, uiContext });
              if (!selected) return { ok: true, canceled: true };
              const parent = await realpath(dirname(selected));
              archive = join(parent, basename(selected));
              workspacePath = relativeProjectFile(root, archive);
            } else {
              return { ok: false, message: 'Choose an output workspace ZIP path within this project.' };
            }
            const result = await workspace({}, 'import', [
              '--import-dir', folder, '--sources', JSON.stringify(input.sources ?? {}), '--out', archive
            ]);
            if (!result.ok) return result;
            return await configuration(projectState, 'save', {
              config: { ...before.config, workspace: workspacePath }, revision: before.revision
            });
          }
        }
      } catch (error) {
        return { ok: false, message: error.message };
      } finally {
        if (writes) {
          projectState.configUpdate = false;
          projectState.editing = false;
        }
      }
    }

    switch (operation) {
      case 'preview-import': {
        if (!input.sources) {
          if (typeof input.importDir === 'string' && input.importDir.trim()) {
            try {
              sessionProject.importDirectory = await resolveImportDirectory(root, input.importDir);
            } catch (error) {
              return { ok: false, message: error.message };
            }
          } else if (uiHooks?.openImportDirectory) {
            const selected = await uiHooks.openImportDirectory({ root, uiContext });
            if (!selected) return { ok: true, canceled: true };
            sessionProject.importDirectory = selected;
          } else {
            return { ok: false, message: 'Choose a source folder within this project.' };
          }
        }
        if (!sessionProject.importDirectory) return { ok: false, message: 'Choose a source folder.' };
        const args = ['--import-dir', sessionProject.importDirectory];
        if (input.sources) args.push('--sources', JSON.stringify(input.sources));
        return workspace({}, 'import-preview', args);
      }
      case 'database-password':
        if (typeof input.password !== 'string' || input.password.length > 4096 || input.password.includes('\0')) {
          return { ok: false, message: 'Enter a valid database password.' };
        }
        sessionProject.jdbcPassword = input.password;
        projectState.sparql?.stop();
        projectState.generation++;
        sessionProject.review = null;
        return { ok: true };
      case 'graph': {
        const search = typeof input.search === 'string' ? input.search.trim().slice(0, 256) : '';
        if (search.startsWith('--')) return { ok: false, message: 'Search for an object name or IRI.' };
        const result = await readLatest(sessionProject, 'graph', search ? ['--search', search] : []);
        return {
          ...result,
          sample: Boolean(sampleWorkspace) && join(root, projectState.config?.config.workspace ?? '') === sampleWorkspace,
          connected: sessionProject.service !== null
        };
      }
      case 'object':
      case 'neighbors':
        return readLatest(sessionProject, operation, ['--class', input.type, '--iri', input.iri]);
      case 'query':
      case 'plan':
        if (typeof input.query !== 'string' || !input.query.trim() || input.query.length > 120000) {
          return { ok: false, message: 'Enter a SPARQL query.' };
        }
        return readLatest(sessionProject, operation, ['--query', input.query]);
      case 'runtime-status':
        return {
          ok: true,
          sparql: projectState.sparql?.running ? projectState.sparql.url : '',
          actionUrl: projectState.deployed?.running ? projectState.deployed.url : '',
          deployment: projectState.config?.config.files.server ?? ''
        };
      case 'start-sparql': {
        if (projectState.sparql?.running) return projectState.sparql.ready;
        if (projectState.startingSparql) return { ok: false, message: 'The SPARQL service is starting.' };
        projectState.startingSparql = true;
        let folder;
        try {
          folder = await runtimeFolder('sparql-');
          const generation = projectState.generation;
          const files = await workspace(sessionProject, 'portal-files', ['--out-dir', folder]);
          if (!files.ok || generation !== projectState.generation || isDisposed()) {
            await rm(folder, { recursive: true, force: true });
            return files.ok ? { ok: false, message: 'The workspace changed.' } : files;
          }
          const classpath = [join(engine, 'lib', '*'), join(profile, 'engine-data', 'drivers', '*')].join(delimiter);
          const args = ['-cp', classpath, 'it.unibz.inf.ontop.cli.Ontop',
            'endpoint', '--host', '127.0.0.1', '--port', '0', '--disable-portal-page',
            '--mapping', files.mapping, '--properties', files.properties];
          if (files.ontology) args.push('--ontology', files.ontology);
          if (files.lenses) args.push('--lenses', files.lenses);
          if (files.facts) args.push('--facts', files.facts);
          projectState.sparql = launch(java, args, {
            env: cleanStudioSubprocessEnv(),
            ready: /Tomcat started on port(?:\(s\))?[: ]+(\d+)/,
            cleanup: folder,
            secrets: [sessionProject.jdbcPassword, process.env.DYONTOP_JDBC_PASSWORD]
          });
          return await projectState.sparql.ready;
        } catch {
          if (folder) await rm(folder, { recursive: true, force: true });
          return { ok: false, message: 'Could not prepare the SPARQL endpoint.' };
        } finally {
          projectState.startingSparql = false;
        }
      }
      case 'stop-sparql':
        projectState.sparql?.stop();
        projectState.generation++;
        return { ok: true };
      case 'start-actions': {
        if (projectState.deployed?.running) return projectState.deployed.ready;
        const deploymentPath = projectState.config?.config.files.server;
        if (!deploymentPath) return { ok: false, message: 'Set an Action deployment file in project configuration.' };
        if (projectState.startingActions) return { ok: false, message: 'The Action service is starting.' };
        projectState.startingActions = true;
        const generation = projectState.generation;
        let folder;
        try {
          const deployment = await realpath(join(root, deploymentPath));
          relativeProjectFile(root, deployment);
          const key = await deploymentKey(profile, deployment, input.key);
          folder = await runtimeFolder('deployment-');
          const prepared = await configuration(projectState, 'prepare-deployment', { directory: folder });
          if (!prepared.ok) return prepared;
          if (isDisposed() || generation !== projectState.generation || projectState.configUpdate) {
            return { ok: false, message: 'The project configuration changed.' };
          }
          const password = input.password || sessionProject.jdbcPassword || '';
          projectState.deployed = launch(java, ['-jar', join(engine, 'action', 'server.jar'),
            '--config', prepared.deployment, '--host', '127.0.0.1', '--port', '0'], {
            env: cleanStudioSubprocessEnv({ DY_ACTION_HMAC_KEY: key, DY_ACTION_JDBC_PASSWORD: password }),
            ready: /(?:Dynamic Ontop|Dy-Ontop) Action API listening on .*127\.0\.0\.1:(\d+)/,
            cleanup: folder,
            secrets: [key, password]
          });
          folder = undefined;
          return await projectState.deployed.ready;
        } catch (error) {
          return { ok: false, message: error.message };
        } finally {
          if (folder) await rm(folder, { recursive: true, force: true });
          projectState.startingActions = false;
        }
      }
      case 'stop-actions': {
        const stoppedUrl = projectState.deployed?.url;
        if (stoppedUrl) {
          for (const session of sessions.values()) {
            const sp = session.projects.get(root);
            if (sp && sp.service?.endpoint === stoppedUrl) {
              sp.service = null;
              sp.review = null;
            }
          }
        }
        projectState.deployed?.stop();
        return { ok: true, connected: sessionProject.service !== null };
      }
      case 'connect': {
        const service = { endpoint: input.endpoint, token: input.token };
        const generation = projectState.generation;
        const result = await workspace(sessionProject, 'catalog', [], service);
        if (generation !== projectState.generation) return { ok: false, message: 'The project configuration changed.' };
        if (result.ok) {
          sessionProject.service = service;
          sessionProject.review = null;
        }
        return result;
      }
      case 'suggest':
        return sessionProject.service ? readLatest(sessionProject, 'suggest', ['--iri', input.iri], sessionProject.service)
          : { ok: false, message: 'Connect the published Action service for this workspace.' };
      case 'preflight': {
        sessionProject.review = null;
        const service = sessionProject.service;
        if (!service) return { ok: false, message: 'Connect the published Action service first.' };
        const result = await workspace(sessionProject, 'preflight', [
          '--ontology', input.ontology, '--action', input.action, '--parameters', JSON.stringify(input.parameters)
        ], service);
        if (result.ok && result.review && service === sessionProject.service) {
          sessionProject.review = result.review;
          // The form must apply exactly the review it displayed, even if another review finishes late.
          const { review, ...feedback } = result;
          return {
            ...feedback,
            reviewId: review.key,
            reviewAction: review.action,
            reviewOntology: review.ontology,
            reviewEndpoint: review.endpoint,
            reviewedVersion: review.reviewedVersion ?? feedback.reviewedVersion
          };
        }
        return { ...result, review: undefined, ok: false };
      }
      case 'apply': {
        if (!sessionProject.review || !sessionProject.service || input.reviewId !== sessionProject.review.key) {
          return { ok: false, message: 'Review the current Action before applying it.' };
        }
        projectState.applying = true;
        let temporary;
        try {
          if (uiHooks?.confirmApplyAction) {
            const confirmed = await uiHooks.confirmApplyAction({ review: sessionProject.review, uiContext });
            if (!confirmed) return { ok: true, canceled: true };
          } else if (input.confirmed !== true) {
            return {
              ok: false,
              confirmationRequired: true,
              message: 'Confirm the reviewed Action before applying it.'
            };
          }
          temporary = await runtimeFolder('action-review-');
          const file = join(temporary, 'review.json');
          await writeFile(file, JSON.stringify(sessionProject.review), { mode: 0o600, flag: 'wx' });
          const result = await workspace(sessionProject, 'apply', ['--review', file, '--confirm'], sessionProject.service);
          if (result.ok) sessionProject.review = null;
          return result;
        } finally {
          projectState.applying = false;
          if (temporary) await rm(temporary, { recursive: true, force: true });
        }
      }
      default:
        throw new Error('Unknown ontology workbench operation.');
    }
  }

  return { handle, disposeSession, disposeAll };
}

function rejectPlaintextSourceSecrets(node) {
  if (!node || typeof node !== 'object') return;
  if (Array.isArray(node)) {
    for (const child of node) rejectPlaintextSourceSecrets(child);
    return;
  }
  for (const [key, value] of Object.entries(node)) {
    if (key === 'secretRef') continue;
    if (FORBIDDEN_SECRET_KEY_RE.test(key)) {
      throw new Error(`Plaintext credentials are prohibited in ${SOURCES_MANIFEST} (key '${key}'); use secretRef.`);
    }
    rejectPlaintextSourceSecrets(value);
  }
}

function shortSourceHash(relPath) {
  return createHash('sha256').update(relPath, 'utf8').digest('hex').slice(0, 12);
}

function normalizeSourceRel(relPath) {
  let clean = relPath.replace(/\\/g, '/');
  while (clean.startsWith('./')) clean = clean.slice(2);
  return clean;
}

function classifyDiscoveredSource(rel) {
  const name = basename(rel);
  const nameLower = name.toLowerCase();
  const dot = nameLower.lastIndexOf('.');
  if (dot < 0) return null;
  const ext = nameLower.slice(dot);
  if (ext === '.json' && isStudioConfigJsonFile(nameLower, rel.toLowerCase())) return null;
  if (nameLower.endsWith('.r2rml.ttl')) return null;
  const hash = shortSourceHash(rel);
  if (ext === '.duckdb') {
    return {
      id: `auto-vkg-${hash}`,
      label: name,
      category: 'vkg-jdbc',
      adapter: 'jdbc',
      enabled: true,
      autoDiscovered: true,
      pushdownCapable: true,
      origin: 'auto-discovered',
      status: 'untested',
      config: { driver: 'duckdb', jdbcUrl: `jdbc:duckdb:${rel}`, path: rel },
      secretRef: null
    };
  }
  if (STRUCTURED_SOURCE_EXTS.has(ext)) {
    return {
      id: `auto-file-${hash}`,
      label: name,
      category: 'structured-file',
      adapter: 'duckdb-file',
      enabled: true,
      autoDiscovered: true,
      pushdownCapable: true,
      origin: 'auto-discovered',
      status: 'untested',
      config: { path: rel, format: ext === '.ndjson' ? 'jsonl' : ext.slice(1), header: true },
      secretRef: null
    };
  }
  if (KG_SOURCE_EXTS.has(ext)) {
    return {
      id: `auto-kg-${hash}`,
      label: name,
      category: 'kg-source',
      adapter: 'rdf-file',
      enabled: true,
      autoDiscovered: true,
      pushdownCapable: false,
      origin: 'auto-discovered',
      status: 'untested',
      config: { kind: 'file', path: rel, format: ext.slice(1) },
      secretRef: null
    };
  }
  if (DOC_SOURCE_EXTS.has(ext)) {
    return {
      id: `auto-doc-${hash}`,
      label: name,
      category: 'unstructured-doc',
      adapter: 'document-text',
      enabled: true,
      autoDiscovered: true,
      pushdownCapable: false,
      origin: 'auto-discovered',
      status: 'untested',
      config: { path: rel, format: ext.slice(1) },
      secretRef: null
    };
  }
  return null;
}

async function readSourcesManifestRaw(root) {
  const manifestPath = join(root, SOURCES_MANIFEST);
  try {
    const info = await lstat(manifestPath);
    if (info.isSymbolicLink() || !info.isFile()) {
      throw new Error(`${SOURCES_MANIFEST} must be a regular file inside the project.`);
    }
    if (info.size > SOURCES_MANIFEST_MAX_BYTES) {
      throw new Error(`${SOURCES_MANIFEST} exceeds 64 KiB.`);
    }
    const bytes = await readFile(manifestPath);
    const revision = createHash('sha256').update(bytes).digest('base64');
    const parsed = JSON.parse(bytes.toString('utf8'));
    if (!parsed || typeof parsed !== 'object' || parsed.schemaVersion !== 1 || !Array.isArray(parsed.sources)) {
      throw new Error(`${SOURCES_MANIFEST} requires schemaVersion 1 and a sources array.`);
    }
    return {
      exists: true,
      revision,
      sources: parsed.sources,
      ignoredPaths: Array.isArray(parsed.ignoredPaths)
        ? parsed.ignoredPaths.filter(p => typeof p === 'string' && p.trim()).map(normalizeSourceRel)
        : []
    };
  } catch (error) {
    if (error && error.code === 'ENOENT') {
      return { exists: false, revision: '', sources: [], ignoredPaths: [] };
    }
    throw error;
  }
}

async function listProjectSourcesFast(root, sessionProject) {
  let manifest;
  try {
    manifest = await readSourcesManifestRaw(root);
  } catch (error) {
    return { ok: false, message: error.message };
  }
  const sources = [];
  const coveredPaths = new Set(manifest.ignoredPaths || []);
  const seenIds = new Set();
  for (const item of manifest.sources) {
    if (!item || typeof item !== 'object') continue;
    const category = SOURCE_CATEGORIES.includes(item.category) ? item.category : 'structured-file';
    const relPath = item.config && typeof item.config.path === 'string' ? normalizeSourceRel(item.config.path) : '';
    if (relPath) coveredPaths.add(relPath);
    if (typeof item.id === 'string') seenIds.add(item.id);
    const alias = item.secretRef && typeof item.secretRef.alias === 'string' ? item.secretRef.alias : '';
    sources.push({
      ...item,
      category,
      autoDiscovered: false,
      pushdownCapable: category === 'vkg-jdbc' || category === 'structured-file',
      origin: 'manifest',
      status: item.status || 'untested',
      hasSessionSecret: Boolean(alias && sessionProject?.sourceSecrets?.has(alias))
    });
  }

  // Synthesize auto-discovered entries from disk without spawning Java.
  const queue = [{ dir: root, depth: 0 }];
  const foundFiles = [];
  const seenFiles = new Set();
  while (queue.length > 0 && foundFiles.length < 200) {
    const { dir, depth } = queue.shift();
    let entries;
    try { entries = await readdir(dir, { withFileTypes: true }); } catch { continue; }
    entries.sort((a, b) => a.name.localeCompare(b.name));
    for (const entry of entries) {
      if (foundFiles.length >= 200) break;
      if (shouldSkipProjectDirEntry(entry.name) || entry.isSymbolicLink()) continue;
      const full = join(dir, entry.name);
      let real;
      try { real = await realpath(full); } catch { continue; }
      if (!isWithinRoot(root, real)) continue;
      let rel;
      try { rel = relativeProjectFile(root, real); } catch { continue; }
      if (rel.split('/').some(part => shouldSkipProjectDirEntry(part))) continue;
      let info;
      try { info = await stat(real); } catch { continue; }
      if (info.isDirectory() && depth + 1 < LIST_MAX_DEPTH) {
        queue.push({ dir: real, depth: depth + 1 });
      } else if (info.isFile() && !seenFiles.has(rel)) {
        seenFiles.add(rel);
        foundFiles.push(rel);
      }
    }
  }
  foundFiles.sort((a, b) => a.localeCompare(b));
  for (const rel of foundFiles) {
    if (coveredPaths.has(rel)) continue;
    const discovered = classifyDiscoveredSource(rel);
    if (discovered && !seenIds.has(discovered.id)) {
      seenIds.add(discovered.id);
      sources.push({ ...discovered, hasSessionSecret: false });
    }
  }

  const counts = { 'vkg-jdbc': 0, 'structured-file': 0, 'kg-source': 0, 'unstructured-doc': 0 };
  for (const src of sources) {
    if (Object.hasOwn(counts, src.category)) counts[src.category]++;
  }
  return {
    ok: true,
    manifestExists: manifest.exists,
    revision: manifest.revision,
    ignoredPaths: manifest.ignoredPaths || [],
    counts,
    sources
  };
}

async function saveProjectSourcesFast(root, input, sessionProject) {
  let current;
  try {
    current = await readSourcesManifestRaw(root);
  } catch (error) {
    return { ok: false, message: error.message };
  }
  const expected = typeof input.revision === 'string' ? input.revision : '';
  if (current.revision !== expected) {
    return { ok: false, message: `${SOURCES_MANIFEST} changed on disk. Reload before saving.` };
  }
  const manifestInput = input.manifest && typeof input.manifest === 'object' ? input.manifest : null;
  if (!manifestInput || manifestInput.schemaVersion !== 1 || !Array.isArray(manifestInput.sources)) {
    return { ok: false, message: `${SOURCES_MANIFEST} requires schemaVersion 1 and a sources array.` };
  }
  const cleanSources = [];
  const ids = new Set();
  try {
    for (const raw of manifestInput.sources) {
      if (!raw || typeof raw !== 'object') throw new Error('Each source entry must be an object.');
      rejectPlaintextSourceSecrets(raw);
      const id = typeof raw.id === 'string' ? raw.id.trim() : '';
      const label = typeof raw.label === 'string' ? raw.label.trim() : '';
      const category = typeof raw.category === 'string' ? raw.category.trim() : '';
      const adapter = typeof raw.adapter === 'string' ? raw.adapter.trim() : '';
      if (!/^[A-Za-z0-9._:-]{1,128}$/.test(id)) throw new Error('Invalid source id.');
      if (ids.has(id)) throw new Error(`Duplicate source id: ${id}`);
      if (!label || label.length > 160) throw new Error('Provide a source label up to 160 characters.');
      if (!SOURCE_CATEGORIES.includes(category)) throw new Error(`Unsupported source category: ${category}`);
      if (!/^[a-z0-9-]{2,48}$/.test(adapter)) throw new Error('Invalid source adapter.');
      const config = raw.config && typeof raw.config === 'object' && !Array.isArray(raw.config) ? { ...raw.config } : {};
      if (typeof config.jdbcUrl === 'string' && SECRET_IN_URL_RE.test(config.jdbcUrl)) {
        throw new Error('Do not embed passwords or tokens in jdbcUrl; use secretRef.');
      }
      if (typeof config.path === 'string' && config.path.trim()) {
        const candidate = resolve(root, config.path.trim());
        const target = await realpath(candidate).catch(() => {
          throw new Error(`Source file is unavailable inside this project: ${config.path}`);
        });
        if (!isWithinRoot(root, target)) {
          throw new Error('Choose a source file within this project.');
        }
        config.path = relativeProjectFile(root, target);
      }
      let secretRef = null;
      if (raw.secretRef !== null && raw.secretRef !== undefined) {
        if (typeof raw.secretRef !== 'object' || !['session', 'env'].includes(raw.secretRef.kind)
          || !/^[A-Za-z0-9._-]{1,64}$/.test(raw.secretRef.alias || '')) {
          throw new Error('secretRef must specify kind (session|env) and a safe alias.');
        }
        secretRef = { kind: raw.secretRef.kind, alias: raw.secretRef.alias };
      }
      ids.add(id);
      cleanSources.push({
        id,
        label,
        category,
        adapter,
        enabled: raw.enabled !== false,
        status: typeof raw.status === 'string' ? raw.status : 'untested',
        config,
        secretRef
      });
    }
    const rawIgnored = Array.isArray(manifestInput.ignoredPaths)
      ? manifestInput.ignoredPaths
      : (current.ignoredPaths || []);
    const cleanIgnoredSet = new Set();
    for (const item of rawIgnored) {
      if (typeof item !== 'string' || !item.trim()) continue;
      const candidate = resolve(root, item.trim());
      const target = await realpath(candidate).catch(() => null);
      if (target && isWithinRoot(root, target)) {
        cleanIgnoredSet.add(relativeProjectFile(root, target));
      } else {
        const norm = normalizeSourceRel(item.trim());
        if (norm && !norm.includes('..') && !isAbsolute(norm)) cleanIgnoredSet.add(norm);
      }
    }
    const cleanIgnored = [...cleanIgnoredSet].sort((a, b) => a.localeCompare(b));
    const payload = { schemaVersion: 1, sources: cleanSources };
    if (cleanIgnored.length > 0) payload.ignoredPaths = cleanIgnored;
    const serialized = Buffer.from(JSON.stringify(payload, null, 2) + '\n', 'utf8');
    if (serialized.length > SOURCES_MANIFEST_MAX_BYTES) {
      throw new Error(`${SOURCES_MANIFEST} exceeds 64 KiB.`);
    }
    const target = join(root, SOURCES_MANIFEST);
    const tmp = join(root, `.dyontop-sources-${process.pid}-${Date.now()}.tmp`);
    try {
      await writeFile(tmp, serialized, { mode: 0o600, flag: 'wx' });
      await rename(tmp, target);
    } finally {
      await rm(tmp, { force: true }).catch(() => {});
    }
    return await listProjectSourcesFast(root, sessionProject);
  } catch (error) {
    return { ok: false, message: error.message };
  }
}

const PIPELINES_DIR_REL = '.dyontop/pipelines';
const STARTER_PIPELINE_ID = 'starter-dual-track';
const SAFE_PIPELINE_ID_RE = /^[a-z0-9][a-z0-9_-]{0,62}$/;
const PIPELINE_MAX_BYTES = 256 * 1024;
const OVERRIDES_MAX_BYTES = 512 * 1024;

function sha256Base64(bytes) {
  return createHash('sha256').update(bytes).digest('base64');
}

function sha256Hex(text) {
  return createHash('sha256').update(text, 'utf8').digest('hex');
}

function sortJsonCanonical(node) {
  if (node === null || typeof node !== 'object') return node;
  if (Array.isArray(node)) return node.map(sortJsonCanonical);
  const out = {};
  for (const key of Object.keys(node).sort()) {
    out[key] = sortJsonCanonical(node[key]);
  }
  return out;
}

function computePipelineSemanticDigest(spec) {
  const nodes = Array.isArray(spec.nodes)
    ? [...spec.nodes].sort((a, b) => String(a.id).localeCompare(String(b.id))).map(n => ({
        id: n.id, kind: n.kind, track: n.track, label: n.label, config: sortJsonCanonical(n.config || {})
      }))
    : [];
  const edges = Array.isArray(spec.edges)
    ? [...spec.edges].sort((a, b) => `${a.source}\0${a.target}\0${a.track}`.localeCompare(`${b.source}\0${b.target}\0${b.track}`))
        .map(e => ({ source: e.source, target: e.target, track: e.track }))
    : [];
  return sha256Hex(JSON.stringify({ schemaVersion: 1, id: spec.id, nodes, edges }));
}

function assertSafePipelineId(id) {
  if (typeof id !== 'string' || !SAFE_PIPELINE_ID_RE.test(id)) {
    throw new Error('Provide a valid pipeline id (lowercase letters, digits, "-" or "_").');
  }
  return id;
}

async function ensureSafePipelinesDir(root) {
  const dyDir = join(root, '.dyontop');
  const pipeDir = join(dyDir, 'pipelines');
  for (const dir of [dyDir, pipeDir]) {
    try {
      const info = await lstat(dir);
      if (info.isSymbolicLink() || !info.isDirectory()) {
        throw new Error('Pipeline directory must be a regular folder inside this project.');
      }
    } catch (error) {
      if (error && error.code === 'ENOENT') {
        await mkdir(dir, { mode: 0o700 });
      } else {
        throw error;
      }
    }
  }
  return pipeDir;
}

async function readSafeProjectJson(root, relPath, maxBytes) {
  const full = join(root, relPath);
  try {
    const info = await lstat(full);
    if (info.isSymbolicLink() || !info.isFile()) {
      throw new Error(`${relPath} must be a regular file inside this project.`);
    }
    if (info.size > maxBytes) {
      throw new Error(`${relPath} exceeds size limit.`);
    }
    const real = await realpath(full);
    if (!isWithinRoot(root, real)) {
      throw new Error('Pipeline file escapes project root.');
    }
    const bytes = await readFile(real);
    return { exists: true, bytes, text: bytes.toString('utf8'), revision: sha256Base64(bytes), json: JSON.parse(bytes.toString('utf8')) };
  } catch (error) {
    if (error && error.code === 'ENOENT') {
      return { exists: false, bytes: null, text: '', revision: '', json: null };
    }
    throw error;
  }
}

async function synthesizeStarterPipelineFast(root, sessionProject) {
  const listed = await listProjectSourcesFast(root, sessionProject);
  const sources = listed.ok ? listed.sources : [];
  let sqlSrc = sources.find(s => s.category === 'structured-file' && String(s.label || '').toLowerCase().includes('telemetry'));
  if (!sqlSrc) sqlSrc = sources.find(s => s.category === 'structured-file');
  if (!sqlSrc) sqlSrc = sources.find(s => s.category === 'vkg-jdbc');
  let rdfSrc = sources.find(s => s.category === 'unstructured-doc');
  if (!rdfSrc) rdfSrc = sources.find(s => s.category === 'kg-source');

  const nodes = [];
  const edges = [];
  const layout = {};
  const primaryClass = 'https://example.org/maintenance/Equipment';

  if (sqlSrc) {
    const isTelemetry = String(sqlSrc.label || '').toLowerCase().includes('telemetry');
    nodes.push({
      id: 'src_sql',
      kind: 'source',
      track: 'sql-relation',
      label: sqlSrc.label,
      config: { sourceId: sqlSrc.id, keyColumns: isTelemetry ? ['equipment_id', 'reading_ts'] : [] }
    });
    layout.src_sql = { x: 24, y: 28 };

    nodes.push({
      id: 'rule_clean',
      kind: 'rule-transform',
      track: 'sql-relation',
      label: isTelemetry ? 'Filter Alert & Null Check' : 'Project & Clean',
      config: {
        operator: 'project-filter',
        addedColumns: [],
        hiddenColumns: [],
        filterExpression: isTelemetry ? "status <> 'alert'" : '',
        keyColumns: isTelemetry ? ['equipment_id', 'reading_ts'] : [],
        nonNullColumns: isTelemetry ? ['equipment_id', 'temperature_c'] : []
      }
    });
    layout.rule_clean = { x: 290, y: 28 };

    nodes.push({
      id: 'out_vkg',
      kind: 'ontology-output',
      track: 'sql-relation',
      label: 'Ontop Lenses & SHACL',
      config: {
        track: 'vkg-lenses',
        targetClassIri: primaryClass,
        iriTemplate: isTelemetry
          ? 'https://example.org/maintenance/telemetry/{equipment_id}/{reading_ts}'
          : 'https://example.org/dy-ontop/entity/{id}',
        keyColumns: isTelemetry ? ['equipment_id', 'reading_ts'] : [],
        nonNullColumns: isTelemetry ? ['equipment_id', 'temperature_c'] : [],
        propertyMappings: isTelemetry ? [
          { column: 'equipment_id', propertyIri: 'http://www.w3.org/2000/01/rdf-schema#label' },
          { column: 'temperature_c', propertyIri: 'https://example.org/maintenance/temperatureC', datatype: 'http://www.w3.org/2001/XMLSchema#double' },
          { column: 'vibration_mm_s', propertyIri: 'https://example.org/maintenance/vibrationMmS', datatype: 'http://www.w3.org/2001/XMLSchema#double' },
          { column: 'status', propertyIri: 'https://example.org/maintenance/status' }
        ] : [],
        shaclRules: isTelemetry ? [
          {
            column: 'temperature_c',
            propertyIri: 'https://example.org/maintenance/temperatureC',
            datatype: 'http://www.w3.org/2001/XMLSchema#double',
            minCount: 1,
            minInclusive: -50,
            maxInclusive: 200
          }
        ] : []
      }
    });
    layout.out_vkg = { x: 560, y: 28 };
    edges.push({ id: 'e_sql_1', source: 'src_sql', target: 'rule_clean', track: 'sql-relation' });
    edges.push({ id: 'e_sql_2', source: 'rule_clean', target: 'out_vkg', track: 'sql-relation' });
  }

  if (rdfSrc) {
    nodes.push({
      id: 'src_doc',
      kind: 'source',
      track: 'rdf-facts',
      label: rdfSrc.label,
      config: { sourceId: rdfSrc.id }
    });
    layout.src_doc = { x: 24, y: 150 };
    nodes.push({
      id: 'ext_doc',
      kind: 'llm-extract',
      track: 'rdf-facts',
      label: 'Grounded Extract',
      config: { mode: 'grounded-local' }
    });
    layout.ext_doc = { x: 240, y: 150 };
    nodes.push({
      id: 'rev_doc',
      kind: 'human-review',
      track: 'rdf-facts',
      label: 'Evidence Review Gate',
      config: { requireVerbatimQuote: true, autoPropertyShapes: true }
    });
    layout.rev_doc = { x: 456, y: 150 };
    nodes.push({
      id: 'out_prov',
      kind: 'ontology-output',
      track: 'rdf-facts',
      label: 'facts.nq + PROV-O',
      config: { track: 'prov-facts', targetClassIri: primaryClass, iriTemplate: '' }
    });
    layout.out_prov = { x: 672, y: 150 };
    edges.push({ id: 'e_rdf_1', source: 'src_doc', target: 'ext_doc', track: 'rdf-facts' });
    edges.push({ id: 'e_rdf_2', source: 'ext_doc', target: 'rev_doc', track: 'rdf-facts' });
    edges.push({ id: 'e_rdf_3', source: 'rev_doc', target: 'out_prov', track: 'rdf-facts' });
  }

  if (nodes.length === 0) {
    nodes.push({ id: 'src_empty', kind: 'source', track: 'sql-relation', label: 'Select Data Source', config: { sourceId: '' } });
    layout.src_empty = { x: 24, y: 40 };
    nodes.push({
      id: 'out_vkg',
      kind: 'ontology-output',
      track: 'sql-relation',
      label: 'Ontop Lenses & SHACL',
      config: { track: 'vkg-lenses', targetClassIri: primaryClass, iriTemplate: 'https://example.org/dy-ontop/entity/{id}', propertyMappings: [] }
    });
    layout.out_vkg = { x: 320, y: 40 };
    edges.push({ id: 'e_empty', source: 'src_empty', target: 'out_vkg', track: 'sql-relation' });
  }

  return {
    schemaVersion: 1,
    id: STARTER_PIPELINE_ID,
    name: 'Dual-Track Starter Pipeline',
    description: 'Zero-destruction starter DAG pairing Ontop Lenses (SQL pushdown) with grounded document provenance (PROV-O).',
    nodes,
    edges,
    layout
  };
}

async function listPipelinesFast(root, sessionProject) {
  try {
    const dir = join(root, PIPELINES_DIR_REL);
    const items = [];
    let names = [];
    try {
      const info = await lstat(dir);
      if (info.isSymbolicLink() || !info.isDirectory()) {
        return { ok: false, message: 'Pipeline directory must be a regular folder inside this project.' };
      }
      names = (await readdir(dir)).sort();
    } catch (error) {
      if (!error || error.code !== 'ENOENT') throw error;
    }
    for (const name of names) {
      if (!name.endsWith('.pipeline.json')) continue;
      const id = name.slice(0, -'.pipeline.json'.length);
      if (!SAFE_PIPELINE_ID_RE.test(id)) continue;
      const loaded = await readSafeProjectJson(root, `${PIPELINES_DIR_REL}/${name}`, PIPELINE_MAX_BYTES);
      if (!loaded.exists || !loaded.json) continue;
      const draft = await readSafeProjectJson(root, `${PIPELINES_DIR_REL}/${id}.pipeline.draft.json`, PIPELINE_MAX_BYTES);
      items.push({
        id: loaded.json.id || id,
        name: loaded.json.name || id,
        revision: loaded.revision,
        semanticDigest: computePipelineSemanticDigest(loaded.json),
        nodeCount: Array.isArray(loaded.json.nodes) ? loaded.json.nodes.length : 0,
        edgeCount: Array.isArray(loaded.json.edges) ? loaded.json.edges.length : 0,
        synthesized: false,
        hasDraft: draft.exists
      });
    }
    if (items.length === 0) {
      const starter = await synthesizeStarterPipelineFast(root, sessionProject);
      const draft = await readSafeProjectJson(root, `${PIPELINES_DIR_REL}/${starter.id}.pipeline.draft.json`, PIPELINE_MAX_BYTES);
      items.push({
        id: starter.id,
        name: starter.name,
        revision: '',
        semanticDigest: computePipelineSemanticDigest(starter),
        nodeCount: starter.nodes.length,
        edgeCount: starter.edges.length,
        synthesized: true,
        hasDraft: draft.exists
      });
    }
    return { ok: true, pipelines: items };
  } catch (error) {
    return { ok: false, message: error.message };
  }
}

async function loadPipelineFast(root, input, sessionProject) {
  try {
    const id = assertSafePipelineId(input.pipelineId || STARTER_PIPELINE_ID);
    const main = await readSafeProjectJson(root, `${PIPELINES_DIR_REL}/${id}.pipeline.json`, PIPELINE_MAX_BYTES);
    const draft = await readSafeProjectJson(root, `${PIPELINES_DIR_REL}/${id}.pipeline.draft.json`, PIPELINE_MAX_BYTES);
    const ovr = await readSafeProjectJson(root, `${PIPELINES_DIR_REL}/${id}.overrides.json`, OVERRIDES_MAX_BYTES);
    if (!main.exists) {
      if (id === STARTER_PIPELINE_ID) {
        const starter = await synthesizeStarterPipelineFast(root, sessionProject);
        return {
          ok: true,
          pipeline: starter,
          revision: '',
          synthesized: true,
          hasDraft: draft.exists,
          draftRevision: draft.revision,
          overrideCount: Array.isArray(ovr.json?.overrides) ? ovr.json.overrides.length : 0,
          overridesRevision: ovr.revision
        };
      }
      return { ok: false, message: `Pipeline not found: ${id}` };
    }
    return {
      ok: true,
      pipeline: main.json,
      revision: main.revision,
      synthesized: false,
      hasDraft: draft.exists,
      draftRevision: draft.revision,
      overrideCount: Array.isArray(ovr.json?.overrides) ? ovr.json.overrides.length : 0,
      overridesRevision: ovr.revision
    };
  } catch (error) {
    return { ok: false, message: error.message };
  }
}

async function savePipelineFast(root, input, sessionProject) {
  try {
    const spec = input.pipeline;
    if (!spec || typeof spec !== 'object' || spec.schemaVersion !== 1) {
      throw new Error('Pipeline requires schemaVersion 1.');
    }
    rejectPlaintextSourceSecrets(spec);
    const id = assertSafePipelineId(spec.id);
    if (!Array.isArray(spec.nodes) || !Array.isArray(spec.edges)) {
      throw new Error('Pipeline requires nodes and edges arrays.');
    }
    const relPath = `${PIPELINES_DIR_REL}/${id}.pipeline.json`;
    const current = await readSafeProjectJson(root, relPath, PIPELINE_MAX_BYTES);
    const expected = typeof input.revision === 'string' ? input.revision : '';
    if (current.revision !== expected) {
      throw new Error('Pipeline file changed on disk. Reload before saving.');
    }
    const serialized = Buffer.from(JSON.stringify(spec, null, 2) + '\n', 'utf8');
    if (serialized.length > PIPELINE_MAX_BYTES) {
      throw new Error('Pipeline definition exceeds 256 KiB.');
    }
    const dir = await ensureSafePipelinesDir(root);
    const target = join(dir, `${id}.pipeline.json`);
    const tmp = join(dir, `.${id}-${process.pid}-${Date.now()}.tmp`);
    try {
      await writeFile(tmp, serialized, { mode: 0o600, flag: 'wx' });
      await rename(tmp, target);
    } finally {
      await rm(tmp, { force: true }).catch(() => {});
    }
    return await loadPipelineFast(root, { pipelineId: id }, sessionProject);
  } catch (error) {
    return { ok: false, message: error.message };
  }
}

async function savePipelineOverrideFast(root, input) {
  try {
    const id = assertSafePipelineId(input.pipelineId || STARTER_PIPELINE_ID);
    const rowAnchorKey = typeof input.rowAnchorKey === 'string' ? input.rowAnchorKey.trim() : '';
    if (!rowAnchorKey) {
      throw new Error('Override requires rowAnchorKey.');
    }
    const decision = typeof input.decision === 'string' ? input.decision.trim() : 'PATCH_AND_ACCEPT';
    if (!['PATCH_AND_ACCEPT', 'REJECT_ROW', 'REVERT'].includes(decision)) {
      throw new Error('Unsupported override decision.');
    }
    const relPath = `${PIPELINES_DIR_REL}/${id}.overrides.json`;
    const current = await readSafeProjectJson(root, relPath, OVERRIDES_MAX_BYTES);
    const expected = typeof input.overridesRevision === 'string' ? input.overridesRevision : '';
    if (current.revision !== expected) {
      throw new Error('Overrides file changed on disk. Reload preview before saving.');
    }
    const map = new Map();
    if (Array.isArray(current.json?.overrides)) {
      for (const entry of current.json.overrides) {
        if (entry && typeof entry.rowAnchorKey === 'string') {
          map.set(entry.rowAnchorKey, entry);
        }
      }
    }
    if (decision === 'REVERT') {
      map.delete(rowAnchorKey);
    } else {
      const nextEntry = {
        rowAnchorKey,
        nodeId: typeof input.nodeId === 'string' ? input.nodeId : '',
        keyDisplay: typeof input.keyDisplay === 'string' ? input.keyDisplay : rowAnchorKey,
        keyValues: input.keyValues && typeof input.keyValues === 'object' ? input.keyValues : {},
        expectedOriginalValues: input.expectedOriginalValues && typeof input.expectedOriginalValues === 'object'
          ? input.expectedOriginalValues : {},
        cellPatches: input.cellPatches && typeof input.cellPatches === 'object' ? input.cellPatches : {},
        decision,
        updatedAt: new Date().toISOString()
      };
      rejectPlaintextSourceSecrets(nextEntry);
      map.set(rowAnchorKey, nextEntry);
    }
    const sorted = [...map.entries()].sort(([a], [b]) => a.localeCompare(b)).map(([, val]) => val);
    const serialized = Buffer.from(JSON.stringify({ schemaVersion: 1, pipelineId: id, overrides: sorted }, null, 2) + '\n', 'utf8');
    if (serialized.length > OVERRIDES_MAX_BYTES) {
      throw new Error('Overrides file exceeds 512 KiB.');
    }
    const dir = await ensureSafePipelinesDir(root);
    const target = join(dir, `${id}.overrides.json`);
    const tmp = join(dir, `.ovr-${id}-${process.pid}-${Date.now()}.tmp`);
    try {
      await writeFile(tmp, serialized, { mode: 0o600, flag: 'wx' });
      await rename(tmp, target);
    } finally {
      await rm(tmp, { force: true }).catch(() => {});
    }
    return {
      ok: true,
      pipelineId: id,
      overrideCount: sorted.length,
      overridesRevision: sha256Base64(serialized)
    };
  } catch (error) {
    return { ok: false, message: error.message };
  }
}

async function readPipelineDraftFast(root, input, sessionProject) {
  try {
    const id = assertSafePipelineId(input.pipelineId || STARTER_PIPELINE_ID);
    const main = await loadPipelineFast(root, { pipelineId: id }, sessionProject);
    const draft = await readSafeProjectJson(root, `${PIPELINES_DIR_REL}/${id}.pipeline.draft.json`, PIPELINE_MAX_BYTES);
    return {
      ok: true,
      pipelineId: id,
      hasDraft: draft.exists,
      originalContent: main.ok ? JSON.stringify(main.pipeline, null, 2) + '\n' : '',
      draftContent: draft.exists ? draft.text : '',
      currentRevision: main.ok ? main.revision : '',
      draftRevision: draft.revision
    };
  } catch (error) {
    return { ok: false, message: error.message };
  }
}

async function acceptPipelineDraftFast(root, input, sessionProject) {
  try {
    const id = assertSafePipelineId(input.pipelineId || STARTER_PIPELINE_ID);
    const draftRel = `${PIPELINES_DIR_REL}/${id}.pipeline.draft.json`;
    const draft = await readSafeProjectJson(root, draftRel, PIPELINE_MAX_BYTES);
    if (!draft.exists || !draft.json) {
      throw new Error('No pending pipeline draft to accept.');
    }
    if (typeof input.draftRevision === 'string' && input.draftRevision && draft.revision !== input.draftRevision) {
      throw new Error('Pipeline draft changed on disk. Reopen the diff before accepting.');
    }
    const saved = await savePipelineFast(root, {
      pipeline: draft.json,
      revision: typeof input.currentRevision === 'string' ? input.currentRevision : ''
    }, sessionProject);
    if (!saved.ok) return saved;
    await rm(join(root, draftRel), { force: true }).catch(() => {});
    return await loadPipelineFast(root, { pipelineId: id }, sessionProject);
  } catch (error) {
    return { ok: false, message: error.message };
  }
}

module.exports = { createOntologyWorkbenchService, cleanStudioSubprocessEnv, relativeProjectFile };
