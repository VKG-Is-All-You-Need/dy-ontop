const $ = id => document.getElementById(id);
const editor = $('source');
const files = [
  { id: 'ontology', name: 'orders.ttl', type: 'TTL', group: 'model', title: 'purposeOntology' },
  { id: 'mapping', name: 'orders.obda', type: 'OBDA', group: 'model', title: 'purposeMapping' },
  { id: 'jdbc', name: 'orders.properties', type: 'CFG', group: 'model', title: 'purposeJdbc' },
  { id: 'definitions', name: 'order-actions.ttl', type: 'TTL', group: 'behavior', title: 'purposeDefinitions' },
  { id: 'writes', name: 'order-actions.yaml', type: 'YAML', group: 'behavior', title: 'purposeWrites' },
  { id: 'workflows', name: 'workflows.yaml', type: 'YAML', group: 'behavior', title: 'purposeWorkflows' },
  { id: 'server', name: 'server.properties', type: 'CFG', group: 'behavior', title: 'purposeServer' },
  { id: 'query', name: 'orders.rq', type: 'RQ', group: 'tests', title: 'purposeQuery' },
];

const dictionary = {
  en: {
    workspace: 'Workspace', history: 'Run history', export: 'Export ZIP', sample: 'Order sample', modified: 'Edited workspace',
    title: 'Ontology workspace', lead: 'Edit your model and test the current draft against a live engine.', ontology: 'Ontology',
    class: 'Object model', mapping: 'Mapping', automation: 'Automation', eventAction: 'Event → Action', files: 'Project files',
    restore: 'Restore sample', restoreQuestion: 'Replace the current draft with the order sample?', copy: 'Copy', save: 'Save file',
    runner: 'Run checks', runnerLead: 'Uses the current files in the editor.', actionLead: 'Uses the configuration published to the Action service.', validate: 'Validate', connection: 'JDBC URL',
    listOrders: 'List orders', pendingOrder: 'Check order 42', validateLead: 'Check ontology terms, read and write mappings, workflow references and JDBC metadata.',
    token: 'Bearer token', parameters: 'Parameters', execute: 'Execute Action…', confirmTitle: 'Execute against the live service',
    confirm: 'Confirm execution', cancel: 'Cancel', output: 'Execution console', initialOutput: 'Results and trace events appear here.',
    trace: 'Live trace', results: 'Results', copyJson: 'Copy JSON', sourceCode: 'Source on GitHub',
    model: 'Ontology & data', behavior: 'Actions & workflows', tests: 'Tests', purposeOntology: 'OWL ontology',
    purposeMapping: 'Virtual graph read mapping', purposeJdbc: 'Read engine connection', purposeDefinitions: 'Action definitions in RDF',
    purposeWrites: 'Parameterized write mappings', purposeWorkflows: 'Agents and automation rules', purposeServer: 'Action server settings',
    purposeQuery: 'SPARQL test query', ready: 'Ready', running: 'Running', passed: 'Passed', failed: 'Failed', local: 'Local engine',
    connecting: 'Connecting', offline: 'Offline', runQuery: 'Run SPARQL', runValidate: 'Validate workspace', runAction: 'Preflight Action',
    runningAction: 'Executing Action', draft: 'Draft changes', copied: 'Copied', downloaded: 'Download started', noResults: 'No results yet.',
    noHistory: 'Run a check to start your session history.', row: 'row', rows: 'rows', omitted: 'Preview limited to 100 rows.',
    rejected: 'Action rejected', committed: 'Action committed', criteriaPassed: 'Preflight passed', execution: 'Execution ID',
    validated: 'Ontology, mapping and connection are ready.',
    unreachable: 'Unable to load the Studio workspace.', interrupted: 'The engine stopped before returning a result.',
    config: 'Read JDBC configuration', actions: 'Validate Actions and workflows', modelStep: 'Load ontology and mapping',
    source: 'Compile mapping against JDBC', reuse: 'Reuse compiled mapping', sparql: 'Parse SPARQL', result: 'Evaluate SPARQL', parametersStep: 'Prepare Action request',
    action: 'Call the Action service', kindBoolean: 'ASK result', importCount: 'Files imported', noImports: 'No matching configuration files found.',
    badParams: 'Action parameters must be a JSON object.', confirmText: 'This will send the current parameters to the live Action service.',
  },
  zh: {
    workspace: '工作台', history: '运行历史', export: '导出 ZIP', sample: '订单样例', modified: '已编辑工作区',
    title: '动态本体工作台', lead: '编辑模型配置，用真实引擎检验当前草稿。', ontology: '本体', class: '对象模型', mapping: '映射',
    automation: '自动化', eventAction: '事件 → Action', files: '项目文件', restore: '恢复样例', restoreQuestion: '用订单样例替换当前草稿？',
    copy: '复制', save: '下载文件', runner: '现场测试', runnerLead: '使用编辑器里的当前文件。', actionLead: '使用 Action 服务中已发布的配置。', validate: '配置校验', connection: 'JDBC URL',
    listOrders: '列出订单', pendingOrder: '检查订单 42', validateLead: '检查本体词汇、读写映射、工作流引用及 JDBC 元数据。',
    token: 'Bearer 令牌', parameters: '执行参数', execute: '执行 Action…', confirmTitle: '执行真实 Action', confirm: '确认执行',
    cancel: '取消', output: '执行控制台', initialOutput: '执行轨迹和查询结果会出现在这里。', trace: '实时轨迹', results: '执行结果',
    copyJson: '复制 JSON', sourceCode: 'GitHub 源码', model: '本体与数据', behavior: 'Action 与工作流', tests: '测试',
    purposeOntology: 'OWL 业务本体', purposeMapping: '虚拟图谱读映射', purposeJdbc: '查询服务连接配置', purposeDefinitions: 'RDF Action 定义',
    purposeWrites: '参数化写映射', purposeWorkflows: 'Agent 和自动化规则', purposeServer: 'Action 服务启动配置', purposeQuery: 'SPARQL 测试查询',
    ready: '就绪', running: '运行中', passed: '已通过', failed: '失败', local: '本地引擎', connecting: '正在连接', offline: '离线',
    runQuery: '运行 SPARQL', runValidate: '校验工作区', runAction: '预检 Action', runningAction: '正在执行 Action', draft: '草稿已修改',
    copied: '已复制', downloaded: '已开始下载', noResults: '暂无结果。', noHistory: '运行一次检查后将显示会话历史。', row: '行', rows: '行',
    omitted: '仅显示前 100 行。', rejected: 'Action 未通过', committed: 'Action 已提交', criteriaPassed: '预检通过', execution: '执行 ID',
    validated: '本体、映射和连接校验已通过。',
    unreachable: '工作区加载失败。', interrupted: '引擎在返回结果前中断。', config: '读取 JDBC 配置', actions: '校验 Action 与工作流',
    modelStep: '加载本体与读映射', source: '连接 JDBC 并编译映射', reuse: '复用已编译映射', sparql: '解析 SPARQL', result: '执行 SPARQL',
    parametersStep: '准备 Action 请求', action: '调用 Action 服务', kindBoolean: 'ASK 结果', importCount: '个文件已导入',
    noImports: '没有找到匹配的配置文件。', badParams: 'Action 参数必须是 JSON 对象。', confirmText: '当前参数会提交到正在运行的 Action 服务。',
  },
};

const state = {
  locale: navigator.language.toLowerCase().startsWith('zh') ? 'zh' : 'en',
  originals: {}, documents: {}, format: 'obda', active: 'query', mode: 'query', connected: false,
  busy: false, steps: new Map(), result: null, history: [], actionPort: 8090, keys: new Map(), test: 'query',
};
const t = key => dictionary[state.locale][key] ?? key;
const node = (tag, text, className) => {
  const result = document.createElement(tag);
  if (text !== undefined) result.textContent = text;
  if (className) result.className = className;
  return result;
};
const fileName = file => file.id === 'mapping' && state.format === 'r2rml' ? 'orders.r2rml.ttl' : file.name;
const fileType = file => file.id === 'mapping' && state.format === 'r2rml' ? 'R2RML' : file.type;
const dirty = id => state.documents[id] !== state.originals[id];
const workspace = () => ({ format: state.format, documents: state.documents });
const post = (path, payload) => fetch(path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(payload) });

function showStatus(message) { $('runner-note').textContent = message; }

function drawLocale() {
  document.documentElement.lang = state.locale === 'zh' ? 'zh-CN' : 'en';
  $('locale').textContent = state.locale === 'zh' ? 'EN' : '中文';
  document.querySelectorAll('[data-i18n]').forEach(element => { element.textContent = t(element.dataset.i18n); });
  $('engine-status').textContent = t(state.connected ? 'local' : 'offline');
  drawFiles();
  drawEditorHeading();
  drawRunner();
  drawRun();
}

function fileBadge(file) {
  const badge = node('span', fileType(file), 'file-type');
  badge.dataset.type = fileType(file);
  return badge;
}

function drawFiles() {
  let group;
  const list = $('file-list');
  list.replaceChildren();
  for (const file of files) {
    if (group !== file.group) {
      group = file.group;
      list.append(node('div', t(group), 'file-group'));
    }
    const button = node('button', undefined, 'file-row');
    button.type = 'button';
    button.dataset.openFile = file.id;
    button.title = `${fileName(file)} · ${t(file.title)}`;
    button.setAttribute('aria-current', String(file.id === state.active));
    const mark = node('span', undefined, 'draft-dot');
    mark.hidden = !dirty(file.id);
    button.append(fileBadge(file), node('span', fileName(file)), mark);
    list.append(button);
  }
}

function drawEditorHeading() {
  const file = files.find(item => item.id === state.active);
  $('active-file').textContent = fileName(file);
  $('file-purpose').textContent = t(file.title);
  $('editor-type').textContent = fileType(file);
  $('editor-type').dataset.type = fileType(file);
  $('format-field').hidden = file.id !== 'mapping';
  $('mapping-format').value = state.format;
  const modified = files.some(item => dirty(item.id));
  $('workspace-kind').textContent = t(modified ? 'modified' : 'sample');
  $('draft-status').textContent = dirty(file.id) ? t('draft') : '';
  $('draft-status').dataset.dirty = String(dirty(file.id));
}

const escape = value => value.replace(/[&<>]/g, character => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' })[character]);
const tokens = /(#.*$)|(<[^<>\n]+>)|("(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*')|(\?[\w-]+)|(^\s*[\w.-]+(?=\s*[:=]))|(\b(?:SELECT|PREFIX|ASK|WHERE|FILTER|OPTIONAL|GRAPH|CONSTRUCT|DESCRIBE|ORDER BY|LIMIT|OFFSET|GROUP BY|HAVING|VALUES|FROM|DISTINCT|AS|ON|CONFLICT|INSERT|UPDATE|DELETE|CREATE|TRUE|FALSE|NULL)\b)|(\b\d+(?:\.\d+)?\b)/gmi;
const colors = ['comment', 'uri', 'string', 'variable', 'key', 'keyword', 'number'];

function highlight(text) {
  if (text.length > 100_000) return escape(text);
  let output = '';
  let position = 0;
  for (const match of text.matchAll(tokens)) {
    const style = colors[match.slice(1).findIndex(value => value !== undefined)];
    output += escape(text.slice(position, match.index)) + `<span class="tok-${style}">${escape(match[0])}</span>`;
    position = match.index + match[0].length;
  }
  return output + escape(text.slice(position));
}

function positionCursor() {
  const before = editor.value.slice(0, editor.selectionStart);
  const lines = before.split('\n');
  $('cursor-info').textContent = `Ln ${lines.length}, Col ${lines.at(-1).length + 1}`;
}

function syncScroll() {
  $('highlight').scrollTop = editor.scrollTop;
  $('highlight').scrollLeft = editor.scrollLeft;
  $('gutter').scrollTop = editor.scrollTop;
}

function drawSource() {
  const source = editor.value;
  $('gutter').textContent = Array.from({ length: source.split('\n').length }, (_, i) => i + 1).join('\n') + '\n';
  $('highlight').innerHTML = `${highlight(source)}\n `;
  syncScroll();
  positionCursor();
}

function openFile(id, focus = false) {
  if (!files.some(file => file.id === id)) return;
  state.active = id;
  editor.value = state.documents[id] ?? '';
  editor.scrollTop = 0;
  editor.scrollLeft = 0;
  editor.setSelectionRange(0, 0);
  drawFiles();
  drawEditorHeading();
  drawSource();
  if (focus) editor.focus({ preventScroll: true });
}

function updateDocument(id, value) {
  const wasDirty = dirty(id);
  state.documents[id] = value;
  if (id === 'jdbc') syncJdbc();
  if (dirty(id) !== wasDirty) drawFiles();
  drawEditorHeading();
}

function syncJdbc() {
  $('jdbc-url').value = (state.documents.jdbc ?? '').match(/^\s*jdbc\.url\s*[:=]\s*(.*)$/m)?.[1]?.trim() ?? '';
}

function drawRunner() {
  document.querySelectorAll('[data-mode]').forEach(button => button.setAttribute('aria-pressed', String(button.dataset.mode === state.mode)));
  $('query-options').hidden = state.mode !== 'query';
  $('validation-options').hidden = state.mode !== 'validate';
  $('action-options').hidden = state.mode !== 'action';
  $('runner-subtitle').textContent = t(state.mode === 'action' ? 'actionLead' : 'runnerLead');
  $('action-address').textContent = `http://127.0.0.1:${state.actionPort}`;
  $('run-label').textContent = t(state.busy ? 'running' : { query: 'runQuery', validate: 'runValidate', action: 'runAction' }[state.mode]);
  for (const id of ['run', 'action-execute', 'export']) $(id).disabled = state.busy || !state.connected;
}

const actionLabels = { config: 'config', actions: 'actions', model: 'modelStep', source: 'source', reuse: 'reuse', sparql: 'sparql',
  result: 'result', parameters: 'parametersStep', action: 'action' };
const milliseconds = value => value >= 1000 ? `${(value / 1000).toFixed(2)} s` : `${value} ms`;
const modes = () => ({ query: t('runQuery'), validate: t('runValidate'), action: t('runAction'), execute: t('runningAction') });
const status = () => state.busy ? 'running' : state.result ? state.result.ok ? 'passed' : 'failed' : 'ready';

function drawRun() {
  const label = status();
  document.querySelector('.run-output').dataset.status = label;
  $('run-status').dataset.status = label;
  $('run-status').textContent = t(label);
  $('run-time').textContent = state.result?.milliseconds != null ? milliseconds(state.result.milliseconds) : '';
  $('output-detail').textContent = state.busy || state.result ? modes()[state.test] : t('initialOutput');
  const trace = $('trace');
  trace.replaceChildren();
  for (const step of state.steps.values()) {
    const row = node('li', undefined, 'trace-item');
    row.dataset.status = step.status;
    row.append(node('i'), node('span', actionLabels[step.id] ? t(actionLabels[step.id]) : step.label), node('small',
      step.milliseconds == null ? '…' : milliseconds(step.milliseconds)));
    if (step.detail) row.append(node('p', step.detail));
    trace.append(row);
  }
  if (!state.steps.size) trace.append(node('li', t('noResults'), 'empty'));
  drawResult();
}

function drawResult() {
  const view = $('result');
  const data = state.result;
  view.replaceChildren();
  $('copy-result').hidden = !data;
  if (!data) {
    view.append(node('p', t(state.busy ? 'running' : 'noResults'), 'empty'));
  } else if (data.kind === 'table') {
    const wrapper = node('div', undefined, 'result-table');
    wrapper.tabIndex = 0;
    const table = node('table');
    const header = table.createTHead().insertRow();
    data.columns.forEach(column => {
      const cell = node('th', column);
      cell.scope = 'col';
      header.append(cell);
    });
    const body = table.createTBody();
    data.rows.forEach(row => {
      const line = body.insertRow();
      row.forEach(term => {
        const cell = line.insertCell();
        cell.textContent = term?.value ?? '—';
        if (term) cell.dataset.kind = term.kind;
      });
    });
    wrapper.append(table);
    view.append(node('p', `${data.rows.length} ${t(data.rows.length === 1 ? 'row' : 'rows')}${data.truncated ? ` · ${t('omitted')}` : ''}`, 'result-message'), wrapper);
  } else if (data.kind === 'boolean') {
    const line = node('p', `${t('kindBoolean')} `, 'result-message');
    line.append(node('strong', String(data.value)));
    view.append(line);
  } else if (data.kind === 'action') {
    const message = data.ok ? data.executionId ? 'committed' : 'criteriaPassed' : 'rejected';
    view.append(node('p', [t(message), `HTTP ${data.status}`, data.executionId].filter(Boolean).join(' · '), `result-message${data.ok ? '' : ' error'}`));
    view.append(node('pre', JSON.stringify(data.response, null, 2), 'response-json'));
  } else if (data.kind === 'validation') {
    view.append(node('p', t('validated'), 'result-message'));
  } else {
    view.append(node('p', data.message ?? t(data.ok ? 'passed' : 'failed'), `result-message${data.ok ? '' : ' error'}`));
  }
}

async function events(response, accept) {
  if (!response.ok) {
    const error = await response.json();
    throw new Error(error.message || `HTTP ${response.status}`);
  }
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  try {
    for (;;) {
      const { value, done } = await reader.read();
      buffer += done ? decoder.decode() : decoder.decode(value, { stream: true });
      const lines = buffer.split('\n');
      buffer = lines.pop();
      for (const line of lines) if (line.trim()) accept(JSON.parse(line));
      if (done) break;
    }
    if (buffer.trim()) accept(JSON.parse(buffer));
  } finally {
    reader.releaseLock();
  }
}

function ordered(value) {
  if (Array.isArray(value)) return value.map(ordered);
  if (!value || typeof value !== 'object') return value;
  return Object.fromEntries(Object.keys(value).sort().map(key => [key, ordered(value[key])]));
}

function actionInput(execute) {
  let parameters;
  try {
    parameters = JSON.parse($('action-parameters').value);
  } catch {
    throw new Error(t('badParams'));
  }
  if (!parameters || Array.isArray(parameters) || typeof parameters !== 'object') throw new Error(t('badParams'));
  const ontology = $('action-ontology').value.trim();
  const action = $('action-name').value.trim();
  const token = $('action-token').value.trim();
  const identity = JSON.stringify([ontology, action, ordered(parameters)]);
  if (execute && !state.keys.has(identity)) state.keys.set(identity, crypto.randomUUID());
  return { ontology, action, parameters, token, execute, key: execute ? state.keys.get(identity) : undefined };
}

async function run(execute = false) {
  if (state.busy || !state.connected) return;
  const mode = state.mode;
  let input;
  try {
    input = mode === 'action' ? actionInput(execute) : { mode, ...workspace() };
  } catch (error) {
    showStatus(error.message);
    return;
  }
  state.test = execute ? 'execute' : mode;
  state.busy = true;
  state.result = null;
  state.steps = new Map();
  showStatus('');
  drawRunner();
  drawRun();
  const started = performance.now();
  try {
    await events(await post(mode === 'action' ? '/api/action' : '/api/run', input), event => {
      if (event.type === 'step') state.steps.set(event.id, event);
      if (event.type === 'result') state.result = event;
      drawRun();
    });
    if (!state.result) throw new Error(t('interrupted'));
  } catch (error) {
    state.result = { ok: false, message: error.message, milliseconds: Math.floor(performance.now() - started) };
  } finally {
    state.busy = false;
    state.history.unshift({ time: new Date(), steps: new Map(state.steps), result: state.result, test: state.test });
    state.history.splice(16);
    drawRunner();
    drawRun();
  }
}

function selectMode(mode) {
  if (state.busy) return;
  state.mode = mode;
  drawRunner();
}

function history() {
  const list = $('history-list');
  list.replaceChildren();
  if (!state.history.length) list.append(node('p', t('noHistory')));
  const format = new Intl.DateTimeFormat(state.locale, { timeStyle: 'medium' });
  state.history.forEach(entry => {
    const item = node('button', undefined, 'history-item');
    item.type = 'button';
    item.append(node('span', modes()[entry.test]), node('time', format.format(entry.time)),
      node('span', t(entry.result.ok ? 'passed' : 'failed'), 'status'));
    item.addEventListener('click', () => {
      if (state.busy) return;
      state.steps = new Map(entry.steps);
      state.result = entry.result;
      state.test = entry.test;
      $('history-dialog').close();
      drawRun();
      $('output-title').scrollIntoView({ block: 'nearest' });
    });
    list.append(item);
  });
  $('history-dialog').showModal();
}

function download(name, blob) {
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.download = name;
  link.href = url;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
  showStatus(t('downloaded'));
}

async function copy(text) {
  try {
    await navigator.clipboard.writeText(text);
    showStatus(t('copied'));
  } catch (error) {
    showStatus(error.message);
  }
}

function identify(name, text, single) {
  const exact = files.find(file => fileName(file) === name || file.name === name);
  if (exact) return exact.id;
  if (/^\s*\[MappingDeclaration\]/m.test(text) || /\.(obda|r2rml\.(ttl|trig))$/i.test(name) || /rr:TriplesMap|rr:logicalTable/.test(text)) return 'mapping';
  if (/\.(rq|sparql)$/i.test(name)) return 'query';
  if (/\.properties$/i.test(name)) return /^\s*(listen\.port|actions\.file|action-mappings\.file)\s*[:=]/m.test(text) ? 'server' : 'jdbc';
  if (/\.(yaml|yml|json)$/i.test(name)) return /workflows|actionTypes|automations/i.test(name + text) ? 'workflows' : 'writes';
  if (/\.(ttl|owl)$/i.test(name)) return /order-actions|\bdy:Action\b|action#Action/.test(name + text) ? 'definitions' : 'ontology';
  return single ? state.active : null;
}

async function importFiles(selected) {
  let first;
  let count = 0;
  for (const file of selected) {
    if (file.size > 1024 * 1024) continue;
    const text = await file.text();
    const id = identify(file.name, text, selected.length === 1);
    if (!id) continue;
    state.documents[id] = text;
    if (id === 'mapping') state.format = /\.obda$/i.test(file.name) || /\[MappingDeclaration\]/.test(text) ? 'obda' : 'r2rml';
    first ??= id;
    count++;
  }
  if (first) openFile(first);
  syncJdbc();
  showStatus(count ? `${count} ${t('importCount')}` : t('noImports'));
}

document.addEventListener('click', event => {
  const file = event.target.closest('[data-open-file]');
  if (file) openFile(file.dataset.openFile, true);
  const mode = event.target.closest('[data-mode]');
  if (mode) selectMode(mode.dataset.mode);
  const preset = event.target.closest('[data-query]');
  if (preset) {
    updateDocument('query', preset.dataset.query === 'select' ? state.originals.query
      : 'PREFIX ex: <https://example.org/orders/>\nASK { <https://example.org/orders/instance/north/42> ex:status "PENDING" }\n');
    openFile('query', true);
  }
  const close = event.target.closest('[data-close]');
  if (close) $(close.dataset.close).close();
});

editor.addEventListener('input', () => { updateDocument(state.active, editor.value); drawSource(); });
editor.addEventListener('scroll', syncScroll);
for (const event of ['click', 'keyup', 'select']) editor.addEventListener(event, positionCursor);
$('mapping-format').addEventListener('change', event => { state.format = event.target.value; drawFiles(); drawEditorHeading(); });
$('jdbc-url').addEventListener('change', event => {
  const source = state.documents.jdbc;
  const line = `jdbc.url=${event.target.value.trim()}`;
  const match = /^\s*jdbc\.url\s*[:=][^\n]*/m;
  const next = match.test(source) ? source.replace(match, () => line) : line + '\n' + source;
  updateDocument('jdbc', next);
  if (state.active === 'jdbc') openFile('jdbc');
});
$('run').addEventListener('click', () => run());
$('action-execute').addEventListener('click', () => {
  $('write-detail').textContent = `${t('confirmText')} ${$('action-name').value} · ${$('action-address').textContent}`;
  $('write-dialog').showModal();
});
$('confirm-execute').addEventListener('click', () => { $('write-dialog').close(); run(true); });
$('history-open').addEventListener('click', history);
$('locale').addEventListener('click', () => { state.locale = state.locale === 'en' ? 'zh' : 'en'; drawLocale(); });
$('copy-file').addEventListener('click', () => copy(editor.value));
$('copy-result').addEventListener('click', () => copy(JSON.stringify(state.result, null, 2)));
$('save-file').addEventListener('click', () => download(fileName(files.find(file => file.id === state.active)), new Blob([editor.value], { type: 'text/plain' })));
$('export').addEventListener('click', async () => {
  try {
    const response = await post('/api/export', workspace());
    if (!response.ok) throw new Error((await response.json()).message);
    download('dyontop-workspace.zip', await response.blob());
  } catch (error) {
    showStatus(error.message);
  }
});
$('import').addEventListener('click', () => $('file-picker').click());
$('file-picker').addEventListener('change', async event => {
  try {
    await importFiles(Array.from(event.target.files));
  } catch (error) {
    showStatus(error.message);
  } finally {
    event.target.value = '';
  }
});
$('restore').addEventListener('click', () => {
  if (files.some(file => dirty(file.id)) && !window.confirm(t('restoreQuestion'))) return;
  state.documents = { ...state.originals };
  state.format = 'obda';
  syncJdbc();
  openFile('query');
  showStatus('');
});
window.addEventListener('keydown', event => {
  if (!(event.ctrlKey || event.metaKey) || document.querySelector('dialog[open]')) return;
  if (event.key === 'Enter') { event.preventDefault(); run(); }
  if (event.key.toLowerCase() === 's') { event.preventDefault(); $('save-file').click(); }
});

async function start() {
  drawLocale();
  $('engine-status').textContent = t('connecting');
  try {
    const response = await fetch('/api/workspace');
    if (!response.ok) throw new Error(t('unreachable'));
    const data = await response.json();
    state.originals = data.documents;
    state.documents = { ...state.originals };
    state.format = data.format;
    state.actionPort = data.actionPort;
    state.connected = true;
    $('engine-state').dataset.state = 'ready';
    drawLocale();
    syncJdbc();
    openFile('query');
    await run();
  } catch (error) {
    $('engine-state').dataset.state = 'error';
    $('engine-status').textContent = t('offline');
    showStatus(error.message);
  }
}

start();
