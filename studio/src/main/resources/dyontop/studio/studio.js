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
    token: 'Bearer token', parameters: 'JSON parameters', execute: 'Review execution…', confirmTitle: 'Confirm this Action',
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
    inspectSql: 'Inspect SQL', plan: 'Reformulate SPARQL to SQL', nativePlan: 'Ontop plan · query not executed',
    loadActions: 'Load Actions', publishedActions: 'Published Actions', customAction: 'Enter Action manually',
    catalog: 'Load published Actions', catalogLoaded: 'Published Actions available for this token', noActions: 'This token has access to zero published Actions.',
    form: 'Use form', editJson: 'Edit JSON', required: 'required', needsValue: 'Enter a value for',
    reviewedVersion: 'Reviewed row version', reviewedCreate: 'Ready to create an object',
    reviewStale: 'Run preflight to review the current parameters.', updateService: 'Update the Action service to confirm reviewed executions.',
    retryAction: 'Retry submission…', unknownOutcome: 'The outcome is uncertain. Retry the same submission to recover its receipt.',
    revisedConflict: 'The target or Action changed. Run preflight again.', rawResponse: 'Service response', uncertain: 'Outcome uncertain',
    archiveOpened: 'Workspace opened', oneArchive: 'Open one Studio ZIP at a time.',
    replaceDraft: 'Replace your current draft with this workspace?', duplicateImport: 'Multiple files match',
    selectedObject: 'Selected object', clearObject: 'Clear', findActions: 'Find Actions', refreshActions: 'Refresh Actions',
    inspectObject: 'Select an IRI to find Actions for that object.', objectActions: 'Actions for',
    configuredToken: 'Using the token from Studio launch settings.', enterToken: 'Enter a service token to check this object.',
    changeToken: 'Change token', resetToken: 'Use configured token',
    suggestions: 'Suggested Actions', noSuggestions: 'No published Action matched this object for the current identity.',
    suggestionReady: 'Ready to review', needsInputs: 'More inputs needed', blocked: 'Precondition failed',
    fromObject: 'from object', fromDefaults: 'default', refreshQuery: 'Refresh query results',
    startupWorkspace: 'Loaded workspace', restoreWorkspace: 'Reset workspace', resetQuestion: 'Replace the draft with the startup workspace?',
  },
  zh: {
    workspace: '工作台', history: '运行历史', export: '导出 ZIP', sample: '订单样例', modified: '已编辑工作区',
    title: '动态本体工作台', lead: '编辑模型配置，用真实引擎检验当前草稿。', ontology: '本体', class: '对象模型', mapping: '映射',
    automation: '自动化', eventAction: '事件 → Action', files: '项目文件', restore: '恢复样例', restoreQuestion: '用订单样例替换当前草稿？',
    copy: '复制', save: '下载文件', runner: '现场测试', runnerLead: '使用编辑器里的当前文件。', actionLead: '使用 Action 服务中已发布的配置。', validate: '配置校验', connection: 'JDBC URL',
    listOrders: '列出订单', pendingOrder: '检查订单 42', validateLead: '检查本体词汇、读写映射、工作流引用及 JDBC 元数据。',
    token: 'Bearer 令牌', parameters: 'JSON 参数', execute: '核对并执行…', confirmTitle: '确认执行此 Action', confirm: '确认执行',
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
    noImports: '没有找到匹配的配置文件。',
    inspectSql: '查看 SQL', plan: '将 SPARQL 改写为 SQL', nativePlan: 'Ontop 执行计划 · 尚未执行查询',
    loadActions: '加载 Action', publishedActions: '已发布的 Action', customAction: '手动填写 Action',
    catalog: '加载已发布的 Action', catalogLoaded: '当前令牌可使用的已发布 Action', noActions: '当前令牌可使用的已发布 Action 为零。',
    form: '使用表单', editJson: '编辑 JSON', required: '必填', needsValue: '请输入参数',
    reviewedVersion: '已预检的行版本', reviewedCreate: '可创建对象',
    reviewStale: '请先预检当前参数。', updateService: '请更新 Action 服务，以启用预检后确认。',
    retryAction: '重试本次提交…', unknownOutcome: '提交结果尚未确认。可重试同一次提交以获取回执。',
    revisedConflict: '目标数据或 Action 已变化，请重新预检。', rawResponse: '服务响应', uncertain: '结果待核对',
    archiveOpened: '已打开工作区', oneArchive: '每次可打开一个 Studio ZIP。',
    replaceDraft: '用此工作区替换当前草稿？', duplicateImport: '多个文件匹配',
    selectedObject: '已选对象', clearObject: '清除', findActions: '查找可用 Action', refreshActions: '刷新建议',
    inspectObject: '点击对象 IRI，查看适用的 Action。', objectActions: '查看对象的 Action',
    configuredToken: '已使用启动配置中的服务令牌。', enterToken: '填入服务令牌即可检查此对象。',
    changeToken: '更换令牌', resetToken: '使用启动令牌',
    suggestions: 'Action 建议', noSuggestions: '当前身份没有与此对象匹配的已发布 Action。',
    suggestionReady: '预检通过', needsInputs: '还需补充参数', blocked: '前置条件未通过',
    fromObject: '来自对象', fromDefaults: '配置默认值', refreshQuery: '刷新查询结果',
    startupWorkspace: '已载入工作区', restoreWorkspace: '重置工作区', resetQuestion: '用启动时载入的工作区替换草稿？',
  },
};

const state = {
  locale: navigator.language.toLowerCase().startsWith('zh') ? 'zh' : 'en',
  originals: {}, documents: {}, format: 'obda', originalFormat: 'obda', active: 'query', mode: 'query', connected: false,
  busy: false, steps: new Map(), result: null, history: [], actionPort: 8090, test: 'query',
  catalog: null, schema: null, rawParameters: true, review: null, pending: null, confirmation: null,
  targetIri: null, suggestions: null, configuredToken: false, showToken: false, startupWorkspace: false,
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
const dirty = id => state.documents[id] !== state.originals[id] || (id === 'mapping' && state.format !== state.originalFormat);
const workspace = () => ({ format: state.format, documents: state.documents });
const post = (path, payload) => fetch(path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(payload) });

function showStatus(message) { $('runner-note').textContent = message; }

function drawLocale() {
  document.documentElement.lang = state.locale === 'zh' ? 'zh-CN' : 'en';
  $('locale').textContent = state.locale === 'zh' ? 'EN' : '中文';
  document.querySelectorAll('[data-i18n]').forEach(element => { element.textContent = t(element.dataset.i18n); });
  $('engine-status').textContent = t(state.connected ? 'local' : 'offline');
  $('restore').textContent = t(state.startupWorkspace ? 'restoreWorkspace' : 'restore');
  document.querySelectorAll('[data-query]').forEach(button => { button.hidden = state.startupWorkspace; });
  drawFiles();
  drawEditorHeading();
  drawActionFields();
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
  $('workspace-kind').textContent = t(modified ? 'modified' : state.startupWorkspace ? 'startupWorkspace' : 'sample');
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
  $('action-object').hidden = !state.targetIri;
  $('action-target').textContent = state.targetIri ?? '';
  $('load-actions').hidden = !!state.targetIri && !state.schema;
  $('load-actions').textContent = t(state.targetIri ? 'refreshActions' : 'loadActions');
  $('configured-token').hidden = !state.configuredToken || !!$('action-token').value;
  $('token-entry').hidden = state.configuredToken && !state.showToken;
  $('change-token').hidden = !state.configuredToken;
  $('change-token').textContent = t(state.showToken ? 'resetToken' : 'changeToken');
  const test = defaultTest();
  $('run-label').textContent = state.busy ? t('running') : test === 'suggest' ? t('findActions') : modes()[test];
  const disabled = state.busy || !state.connected;
  for (const id of ['run', 'export', 'inspect-plan', 'load-actions', 'action-retry', 'clear-object']) $(id).disabled = disabled;
  $('action-execute').disabled = disabled || !state.review || !!state.pending;
  const contextualReview = !!(state.mode === 'action' && state.targetIri && state.review && !state.pending);
  $('action-execute').classList.toggle('primary-review', contextualReview);
  $('run').hidden = contextualReview;
  $('action-retry').hidden = !state.pending;
  $('action-review').hidden = !!state.targetIri && !state.schema && !state.pending;
  $('action-review').textContent = state.pending ? t('unknownOutcome')
    : state.review ? reviewVersion(state.review) : t('reviewStale');
  $('action-review').dataset.ready = String(!!state.review && !state.pending);
}

const actionLabels = { config: 'config', actions: 'actions', model: 'modelStep', source: 'source', reuse: 'reuse', sparql: 'sparql',
  result: 'result', parameters: 'parametersStep', action: 'action', catalog: 'catalog', plan: 'plan', suggest: 'findActions' };
const milliseconds = value => value >= 1000 ? `${(value / 1000).toFixed(2)} s` : `${value} ms`;
const modes = () => ({ query: t('runQuery'), validate: t('runValidate'), plan: t('inspectSql'), catalog: t('catalog'),
  action: t('runAction'), suggest: t('suggestions'), execute: t('runningAction') });
const defaultTest = () => state.mode === 'action' && state.targetIri && !state.schema ? 'suggest' : state.mode;
const outcome = result => result.uncertain ? 'uncertain' : result.ok ? 'passed' : 'failed';
const status = () => state.busy ? 'running' : state.result ? outcome(state.result) : 'ready';
const reviewVersion = review => review.reviewedVersion === undefined ? t('reviewedCreate')
  : `${t('reviewedVersion')} ${review.reviewedVersion}`;

function drawRun() {
  const label = status();
  document.querySelector('.run-output').dataset.status = label;
  $('run-status').dataset.status = label;
  $('run-status').textContent = t(label);
  $('run-time').textContent = state.result?.milliseconds != null ? milliseconds(state.result.milliseconds) : '';
  $('output-detail').textContent = state.busy || state.result ? modes()[state.test] : t('initialOutput');
  const trace = $('trace');
  trace.replaceChildren();
  const longest = Math.max(1, ...Array.from(state.steps.values(), step => step.milliseconds ?? 0));
  for (const step of state.steps.values()) {
    const row = node('li', undefined, 'trace-item');
    row.dataset.status = step.status;
    row.append(node('i'), node('span', actionLabels[step.id] ? t(actionLabels[step.id]) : step.label), node('small',
      step.milliseconds == null ? '…' : milliseconds(step.milliseconds)));
    if (step.milliseconds > 0) {
      const meter = node('progress', undefined, 'trace-meter');
      meter.max = longest;
      meter.value = step.milliseconds;
      meter.setAttribute('aria-hidden', 'true');
      row.append(meter);
    }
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
    let hasIri = false;
    data.rows.forEach(row => {
      const line = body.insertRow();
      row.forEach(term => {
        const cell = line.insertCell();
        if (term?.kind === 'iri') {
          hasIri = true;
          const object = node('button', term.value, 'object-link');
          object.type = 'button';
          object.title = `${t('objectActions')} ${term.value}`;
          object.disabled = state.busy;
          object.addEventListener('click', () => selectTarget(term.value));
          cell.append(object);
        } else cell.textContent = term?.value ?? '—';
        if (term) cell.dataset.kind = term.kind;
      });
    });
    wrapper.append(table);
    view.append(node('p', `${data.rows.length} ${t(data.rows.length === 1 ? 'row' : 'rows')}${data.truncated ? ` · ${t('omitted')}` : ''}`, 'result-message'));
    if (hasIri) view.append(node('p', t('inspectObject'), 'result-hint'));
    view.append(wrapper);
  } else if (data.kind === 'boolean') {
    const line = node('p', `${t('kindBoolean')} `, 'result-message');
    const value = node('strong', String(data.value));
    value.dataset.value = String(data.value);
    line.append(value);
    view.append(line);
  } else if (data.kind === 'plan') {
    const plan = node('pre', data.plan, 'response-json native-plan');
    plan.tabIndex = 0;
    view.append(node('p', t('nativePlan'), 'result-message'), plan);
  } else if (data.kind === 'suggestions' && data.ok) {
    drawSuggestions(view, data.response);
  } else if (data.kind === 'action' || data.kind === 'catalog' || data.kind === 'suggestions') {
    drawServiceResult(view, data);
  } else if (data.kind === 'validation') {
    view.append(node('p', t('validated'), 'result-message'));
  } else {
    view.append(node('p', data.message ?? t(data.ok ? 'passed' : 'failed'), `result-message${data.ok ? '' : ' error'}`));
  }
}

function drawSuggestions(view, response) {
  view.append(node('p', response.targetIri, 'suggestion-target'));
  const available = response.suggestions ?? [];
  if (!available.length) {
    view.append(node('p', t('noSuggestions'), 'result-message'));
    return;
  }
  const rank = { READY: 0, INPUT_REQUIRED: 1, BLOCKED: 2 };
  const cards = node('div', undefined, 'suggestion-list');
  for (const suggestion of [...available].sort((a, b) => rank[a.status] - rank[b.status])) {
    const card = node('div', undefined, 'suggestion');
    const blocked = suggestion.status === 'BLOCKED';
    const ready = suggestion.status === 'READY';
    const title = node(blocked ? 'strong' : 'button', suggestion.actionType.apiName, 'suggestion-name');
    if (!blocked) {
      title.type = 'button';
      title.disabled = state.busy || response !== state.suggestions;
      title.setAttribute('aria-pressed', String(response === state.suggestions && state.schema === suggestion.actionType));
      title.addEventListener('click', () => chooseSuggestion(suggestion));
    }
    const label = node('span', t(ready ? 'suggestionReady' : blocked ? 'blocked' : 'needsInputs'), 'status');
    label.dataset.status = ready ? 'passed' : blocked ? 'failed' : 'uncertain';
    card.append(title, label);
    if (suggestion.message) card.append(node('p', suggestion.message));
    if (suggestion.missingInputs) card.append(node('p', suggestion.missingInputs.join(', ')));
    if (ready) card.append(node('p', reviewVersion(suggestion)));
    cards.append(card);
  }
  view.append(cards);
}

function drawServiceResult(view, data) {
  let message;
  if (!data.ok) message = data.uncertain ? 'uncertain' : 'rejected';
  else if (data.kind === 'catalog') message = data.response.actionTypes?.length ? 'catalogLoaded' : 'noActions';
  else message = data.executionId ? 'committed' : 'criteriaPassed';
  view.append(node('p', [t(message), `HTTP ${data.status}`, data.executionId].filter(Boolean).join(' · '),
    `result-message${data.ok ? '' : ' error'}`));
  if (data.kind === 'action' && data.ok && data.actionRevision) {
    view.append(node('p', reviewVersion(data), 'result-detail'));
  }
  if (data.executionId) {
    const refresh = node('button', t('refreshQuery'), 'button quiet small');
    refresh.type = 'button';
    refresh.disabled = state.busy;
    refresh.addEventListener('click', () => { selectMode('query'); run('query'); });
    view.append(refresh);
  }
  const detail = data.validationCode === 'WRITE_CONFLICT' ? t('revisedConflict')
    : data.response.validation?.submissionCriteria?.[0]?.configuredFailureMessage
      ?? data.response.parameters?.message ?? data.response.message;
  if (detail) view.append(node('p', detail, 'result-message error'));
  const raw = node('details', undefined, 'service-response');
  raw.append(node('summary', t('rawResponse')), node('pre', JSON.stringify(data.response, null, 2), 'response-json'));
  view.append(raw);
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

function drawActionFields() {
  $('action-choice').hidden = !!state.targetIri || !state.catalog?.actionTypes?.length;
  $('action-names').hidden = !!state.targetIri || !!state.schema;
  $('action-schema').hidden = !state.schema;
  $('action-version').textContent = state.schema ?
    `${state.targetIri ? state.schema.apiName : state.schema.objectType} · v${state.schema.actionVersion}` : '';
  $('action-fields').hidden = state.rawParameters;
  $('action-json').hidden = !state.rawParameters || !!state.targetIri;
  $('action-parameter-mode').hidden = !!state.targetIri || !state.schema?.parameters?.length;
  $('action-parameter-mode').textContent = t(state.rawParameters ? 'form' : 'editJson');
  const manual = $('action-catalog').querySelector('option[value=""]');
  if (manual) manual.textContent = t('customAction');
  for (const hint of $('action-fields').querySelectorAll('[data-parameter-type]')) {
    hint.textContent = [hint.dataset.parameterType, hint.dataset.required === 'true' ? t('required') : '',
      hint.dataset.source ? t(hint.dataset.source) : ''].filter(Boolean).join(' · ');
  }
}

function chooseAction() {
  const schema = state.catalog?.actionTypes?.find(action => action.apiName === $('action-catalog').value) ?? null;
  const useSample = !state.startupWorkspace && state.catalog?.ontology === 'orders' && schema?.apiName === 'approveOrder';
  const sample = useSample ? { order: '42' } : {};
  drawForm(schema, sample);
}

function drawForm(schema, proposed = {}) {
  state.schema = schema;
  state.rawParameters = !schema?.parameters?.length;
  state.review = null;
  const fields = $('action-fields');
  fields.replaceChildren();
  if (state.schema) {
    for (const parameter of state.schema.parameters ?? []) {
      const type = parameter.datatype?.split('#').at(-1) ?? 'IRI';
      const label = node('label', undefined, 'parameter-field');
      const name = node('span', parameter.name);
      const hint = node('small');
      hint.dataset.parameterType = type;
      hint.dataset.required = String(parameter.required);
      const preset = Object.hasOwn(proposed, parameter.name);
      const presetValue = preset ? String(proposed[parameter.name]) : '';
      const control = node(type === 'boolean' ? 'select' : /[\r\n]/.test(presetValue) ? 'textarea' : 'input');
      control.dataset.parameter = parameter.name;
      control.dataset.datatype = type;
      control.required = parameter.required;
      control.autocomplete = 'off';
      if (type === 'boolean') {
        for (const value of ['', 'true', 'false']) {
          const option = node('option', value || '—');
          option.value = value;
          control.append(option);
        }
      } else {
        control.spellcheck = false;
        if (type === 'integer' || type === 'decimal') control.inputMode = type === 'integer' ? 'numeric' : 'decimal';
        if (control.tagName === 'TEXTAREA') control.rows = 2;
      }
      if (preset) control.value = presetValue;
      if (state.targetIri && preset) {
        const target = parameter.name === schema.targetParameter;
        hint.dataset.source = target ? 'fromObject' : 'fromDefaults';
        control.dataset.proposedValue = JSON.stringify(proposed[parameter.name]);
        if (target && type === 'boolean') control.disabled = true;
        else if (target) control.readOnly = true;
      }
      label.append(name, hint, control);
      fields.append(label);
    }
    if (!state.targetIri) $('action-parameters').value = JSON.stringify(formParameters(false), null, 2);
  }
  drawActionFields();
  drawRunner();
}

function showCatalog(catalog) {
  state.catalog = catalog;
  const select = $('action-catalog');
  const manual = node('option', t('customAction'));
  manual.value = '';
  select.replaceChildren(manual);
  for (const action of catalog?.actionTypes ?? []) {
    const option = node('option', action.apiName);
    option.value = action.apiName;
    select.append(option);
  }
  const actions = catalog?.actionTypes ?? [];
  select.value = actions.find(action => action.apiName === $('action-name').value.trim())?.apiName ?? actions[0]?.apiName ?? '';
  chooseAction();
}

function formParameters(requireValues) {
  const parameters = Object.create(null);
  for (const input of $('action-fields').querySelectorAll('[data-parameter]')) {
    const name = input.dataset.parameter;
    if (input.dataset.proposedValue !== undefined) {
      parameters[name] = JSON.parse(input.dataset.proposedValue);
      continue;
    }
    if (!input.value) {
      if (requireValues && input.required) throw new Error(`${t('needsValue')} ${name}`);
      continue;
    }
    parameters[name] = input.dataset.datatype === 'boolean' ? input.value === 'true' : input.value;
  }
  return parameters;
}

function actionInput() {
  return {
    ontology: state.schema ? (state.suggestions ?? state.catalog).ontology : $('action-ontology').value.trim(),
    action: state.schema?.apiName ?? $('action-name').value.trim(),
    parametersText: state.rawParameters ? $('action-parameters').value : JSON.stringify(formParameters(true), null, 2),
    token: $('action-token').value.trim(),
    ...(state.targetIri ? { targetIri: state.targetIri } : {}),
  };
}

function selectTarget(iri) {
  if (state.busy) return;
  state.targetIri = iri;
  state.suggestions = null;
  state.catalog = null;
  state.mode = 'action';
  drawForm(null);
  if (state.configuredToken || $('action-token').value.trim()) run('suggest');
  else {
    showStatus(t('enterToken'));
    $('action-token').focus();
  }
}

function reviewedAction(input, reviewed) {
  return { ...input, key: crypto.randomUUID(), actionRevision: reviewed.actionRevision, reviewedVersion: reviewed.reviewedVersion };
}

function chooseSuggestion(suggestion) {
  if (state.busy) return;
  selectMode('action');
  drawForm(suggestion.actionType, suggestion.parameters);
  if (suggestion.status === 'READY') {
    state.review = reviewedAction(actionInput(), suggestion);
    drawRunner();
    drawRun();
    if (!$('action-execute').disabled) $('action-execute').focus();
  } else {
    drawRun();
    $('action-fields').querySelector('[required]:not([readonly]):not([disabled])')?.focus();
  }
}

async function run(test = defaultTest(), confirmation = null) {
  if (state.busy || !state.connected) return;
  const action = ['action', 'catalog', 'execute', 'suggest'].includes(test);
  let input;
  try {
    if (test === 'execute') input = { ...confirmation, execute: true };
    else if (test === 'catalog') input = { catalog: true, token: $('action-token').value.trim() };
    else if (test === 'suggest') input = { suggestTarget: state.targetIri, token: $('action-token').value.trim() };
    else if (test === 'action') input = actionInput();
    else input = { mode: test, ...workspace() };
  } catch (error) {
    showStatus(error.message);
    return;
  }
  if (action) state.review = null;
  state.test = test;
  state.busy = true;
  state.result = null;
  state.steps = new Map();
  if (test === 'suggest') {
    state.suggestions = null;
    drawForm(null);
  }
  showStatus('');
  drawRunner();
  drawRun();
  const started = performance.now();
  try {
    await events(await post(action ? '/api/action' : '/api/run', input), event => {
      if (event.type === 'step') state.steps.set(event.id, event);
      if (event.type === 'result') state.result = event;
      drawRun();
    });
    if (!state.result) throw new Error(t('interrupted'));
  } catch (error) {
    state.result = { ok: false, message: error.message, milliseconds: Math.floor(performance.now() - started) };
  } finally {
    state.busy = false;
    if (test === 'catalog' && input.token === $('action-token').value.trim()) {
      showCatalog(state.result.ok ? state.result.response : null);
    }
    if (test === 'suggest' && state.result.ok && input.suggestTarget === state.targetIri
      && input.token === $('action-token').value.trim()) {
      state.suggestions = state.result.response;
    }
    if (test === 'action' && state.result.ok) {
      if (!state.result.actionRevision) showStatus(t('updateService'));
      else if (sameActionInput(input)) {
        state.review = reviewedAction(input, state.result);
      }
    }
    if (test === 'execute') {
      const uncertain = !state.result.kind || state.result.status >= 500;
      state.result.uncertain = uncertain;
      state.pending = uncertain ? confirmation : null;
      if (uncertain) showStatus(t('unknownOutcome'));
    }
    state.history.unshift({ time: new Date(), steps: new Map(state.steps), result: state.result, test: state.test });
    state.history.splice(16);
    drawRunner();
    drawRun();
  }
}

function sameActionInput(input) {
  try {
    const current = actionInput();
    return Object.entries(current).every(([name, value]) => value === input[name]);
  } catch {
    return false;
  }
}

function invalidateReview() {
  state.review = null;
  drawRunner();
}

function confirmAction(review) {
  if (!review || state.busy) return;
  state.confirmation = review;
  $('write-detail').textContent = [`${review.ontology} / ${review.action}`, $('action-address').textContent,
    review.targetIri, reviewVersion(review)].filter(Boolean).join(' · ');
  $('write-parameters').textContent = review.parametersText;
  $('write-dialog').showModal();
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
    const label = outcome(entry.result);
    const status = node('span', t(label), 'status');
    status.dataset.status = label;
    item.append(node('span', modes()[entry.test]), node('time', format.format(entry.time)), status);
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
  const archive = selected.find(file => /\.zip$/i.test(file.name));
  if (archive) {
    if (selected.length !== 1) throw new Error(t('oneArchive'));
    const response = await fetch('/api/import', { method: 'POST', headers: { 'Content-Type': 'application/zip' }, body: archive });
    const data = await response.json();
    if (!response.ok) throw new Error(data.message);
    if (files.some(file => dirty(file.id)) && !window.confirm(t('replaceDraft'))) return;
    state.documents = Object.fromEntries(files.map(file => [file.id, data.documents[file.id] ?? '']));
    state.format = data.format;
    openFile(Object.keys(data.documents)[0]);
    syncJdbc();
    showStatus(t('archiveOpened'));
    return;
  }
  const documents = new Map();
  let format = state.format;
  for (const file of selected) {
    if (file.size > 1024 * 1024) continue;
    const text = await file.text();
    const id = identify(file.name, text, selected.length === 1);
    if (!id) continue;
    if (documents.has(id)) throw new Error(`${t('duplicateImport')} ${fileName(files.find(item => item.id === id))}`);
    documents.set(id, text);
    if (id === 'mapping') format = /\.obda$/i.test(file.name) || /\[MappingDeclaration\]/.test(text) ? 'obda' : 'r2rml';
  }
  for (const [id, text] of documents) state.documents[id] = text;
  state.format = format;
  if (documents.size) openFile(documents.keys().next().value);
  syncJdbc();
  showStatus(documents.size ? `${documents.size} ${t('importCount')}` : t('noImports'));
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
$('inspect-plan').addEventListener('click', () => run('plan'));
$('load-actions').addEventListener('click', () => run(state.targetIri ? 'suggest' : 'catalog'));
$('clear-object').addEventListener('click', () => {
  state.targetIri = null;
  state.suggestions = null;
  showCatalog(null);
  drawRun();
  showStatus('');
});
$('action-catalog').addEventListener('change', chooseAction);
$('action-token').addEventListener('input', () => {
  state.suggestions = null;
  showCatalog(null);
  drawRun();
});
$('change-token').addEventListener('click', () => {
  state.showToken = !state.showToken;
  if (!state.showToken && $('action-token').value) {
    $('action-token').value = '';
    $('action-token').dispatchEvent(new Event('input'));
  } else drawRunner();
  if (state.showToken) $('action-token').focus();
});
for (const id of ['action-name', 'action-ontology', 'action-parameters']) {
  $(id).addEventListener('input', invalidateReview);
}
$('action-fields').addEventListener('input', event => {
  if (event.target.dataset.proposedValue !== undefined) {
    delete event.target.dataset.proposedValue;
    delete event.target.closest('label').querySelector('small').dataset.source;
    drawActionFields();
  }
  invalidateReview();
});
$('action-parameter-mode').addEventListener('click', () => {
  if (!state.rawParameters) $('action-parameters').value = JSON.stringify(formParameters(false), null, 2);
  state.rawParameters = !state.rawParameters;
  drawActionFields();
  invalidateReview();
});
$('action-execute').addEventListener('click', () => {
  if (state.review && sameActionInput(state.review)) confirmAction(state.review);
  else invalidateReview();
});
$('action-retry').addEventListener('click', () => confirmAction(state.pending));
$('confirm-execute').addEventListener('click', () => {
  const confirmed = state.confirmation;
  $('write-dialog').close();
  if (confirmed) run('execute', confirmed);
});
$('write-dialog').addEventListener('close', () => { state.confirmation = null; });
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
  if (files.some(file => dirty(file.id)) && !window.confirm(t(state.startupWorkspace ? 'resetQuestion' : 'restoreQuestion'))) return;
  state.documents = { ...state.originals };
  state.format = state.originalFormat;
  syncJdbc();
  openFile('query');
  showStatus('');
});
window.addEventListener('keydown', event => {
  if (!(event.ctrlKey || event.metaKey) || document.querySelector('dialog[open]')) return;
  if (event.key === 'Enter') {
    event.preventDefault();
    if ($('run').hidden) $('action-execute').click();
    else run();
  }
  if (event.key.toLowerCase() === 's') { event.preventDefault(); $('save-file').click(); }
});

async function start() {
  drawLocale();
  $('engine-status').textContent = t('connecting');
  try {
    const response = await fetch('/api/workspace');
    if (!response.ok) throw new Error(t('unreachable'));
    const data = await response.json();
    state.originals = Object.fromEntries(files.map(file => [file.id, data.documents[file.id] ?? '']));
    state.documents = { ...state.originals };
    state.format = data.format;
    state.originalFormat = data.format;
    state.actionPort = data.actionPort;
    state.configuredToken = data.configuredActionToken === true;
    state.startupWorkspace = data.startupWorkspace === true;
    if (state.startupWorkspace) {
      $('action-ontology').value = '';
      $('action-name').value = '';
      $('action-parameters').value = '{}';
    }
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
