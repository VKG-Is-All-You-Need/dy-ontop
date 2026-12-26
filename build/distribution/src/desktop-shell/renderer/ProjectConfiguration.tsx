import { useEffect, useMemo, useState } from 'react'
import Editor from '@monaco-editor/react'
import { ChevronDown, ChevronRight, ExternalLink, FileCode2, Plus, Save, Trash2 } from 'lucide-react'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from '@/components/ui/collapsible'
import { Input } from '@/components/ui/input'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue
} from '@/components/ui/select'
import { Switch } from '@/components/ui/switch'
import { useMonacoTheme } from '@/lib/editor/appearance/use-monaco-theme'
import '@/lib/editor/monaco/monaco-setup'
import {
  JdbcConnectionForm,
  parseJdbcPropertiesText,
  serializeJdbcPropertiesText
} from './common/JdbcConnectionForm'
import { ProjectFilePicker } from './common/ProjectFilePicker'
import type { Request, Result } from './OntologyWorkspace'

const roles = [
  ['ontology', 'Ontology', '本体', '.ttl', 'ontology/model.ttl', ['modeler']],
  ['mapping', 'Read mapping', '读取映射', '.obda', 'ontology/read.obda', ['modeler']],
  ['lenses', 'Ontop Lenses', '虚拟视图 (Lenses)', '.json', 'lenses.json', ['pipeline']],
  ['shapes', 'SHACL shapes', 'SHACL 约束形状', '.ttl', 'ontology/shapes.ttl', ['modeler']],
  ['functions', 'Ontology functions', '本体函数 (Functions)', '.json', 'ontology/functions.json', ['actions']],
  ['jdbc', 'JDBC connection', 'JDBC 连接', '.properties', 'jdbc.properties', []],
  ['facts', 'RDF facts', 'RDF 事实', '.nq', 'facts.nq', ['pipeline']],
  ['definitions', 'Action definitions', '动作定义', '.ttl', 'ontology/actions.ttl', ['actions']],
  ['writes', 'Write mapping', '写入映射', '.yaml', 'ontology/writes.yaml', ['actions']],
  ['workflows', 'Workflows and automations', '工作流与自动化', '.yaml', 'workflows.yaml', []],
  ['server', 'Action deployment', 'Action 部署', '.properties', 'deployment.properties', []],
  ['identities', 'Action caller roles', 'Action 调用者角色', '.yaml', 'identities.yaml', []],
  ['query', 'Default SPARQL query', '默认 SPARQL 查询', '.rq', 'ontology/default.rq', ['query']],
  ['business', 'Business object settings', '业务对象设置', '.json', 'business.json', []]
] as const

export type ConfigRole = typeof roles[number][0]

export type ProjectConfig = {
  schemaVersion: 1
  workspace?: string
  actionEndpoint?: string
  files: Partial<Record<ConfigRole, string>>
}

type BusinessForm = {
  name: string
  classIri: string
  objectLabel: string
  titleProperty: string
  action: string
  actionLabel: string
  ontology: string
  endpoint: string
  jdbcPasswordRequired: boolean
  readOnly: boolean
}

const DEFAULT_BUSINESS: BusinessForm = {
  name: '',
  classIri: '',
  objectLabel: '',
  titleProperty: '',
  action: '',
  actionLabel: '',
  ontology: '',
  endpoint: '',
  jdbcPasswordRequired: false,
  readOnly: false
}

const VISUAL_ROLE_SET = new Set<ConfigRole>([
  'ontology', 'mapping', 'shapes', 'lenses', 'facts', 'functions', 'definitions', 'writes', 'query'
])

function roleExtensions(role: ConfigRole): string[] {
  if (role === 'ontology' || role === 'shapes' || role === 'definitions') return ['.ttl', '.owl', '.rdf']
  if (role === 'mapping') return ['.obda', '.r2rml', '.ttl']
  if (role === 'lenses' || role === 'functions' || role === 'business') return ['.json']
  if (role === 'jdbc' || role === 'server') return ['.properties']
  if (role === 'facts') return ['.nq', '.nt', '.trig', '.ttl']
  if (role === 'writes' || role === 'workflows' || role === 'identities') return ['.yaml', '.yml']
  if (role === 'query') return ['.rq', '.sparql']
  return []
}

function parseBusinessJson(raw: string): BusinessForm {
  try {
    const obj = JSON.parse(raw || '{}') as Record<string, unknown>
    return {
      name: String(obj.name ?? ''),
      classIri: String(obj.classIri ?? ''),
      objectLabel: String(obj.objectLabel ?? ''),
      titleProperty: String(obj.titleProperty ?? ''),
      action: String(obj.action ?? ''),
      actionLabel: String(obj.actionLabel ?? ''),
      ontology: String(obj.ontology ?? ''),
      endpoint: String(obj.endpoint ?? ''),
      jdbcPasswordRequired: Boolean(obj.jdbcPasswordRequired),
      readOnly: Boolean(obj.readOnly)
    }
  } catch {
    return { ...DEFAULT_BUSINESS }
  }
}

function serializeBusinessJson(form: BusinessForm): string {
  const payload: Record<string, unknown> = {
    schemaVersion: 1,
    name: form.name,
    classIri: form.classIri,
    objectLabel: form.objectLabel,
    titleProperty: form.titleProperty,
    action: form.readOnly ? '' : form.action,
    actionLabel: form.readOnly ? '' : form.actionLabel,
    ontology: form.readOnly ? '' : form.ontology,
    endpoint: form.readOnly ? '' : form.endpoint,
    jdbcPasswordRequired: form.jdbcPasswordRequired
  }
  if (form.readOnly) payload.readOnly = true
  return JSON.stringify(payload, null, 2) + '\n'
}

function parsePropertiesRows(text: string): Array<{ key: string; value: string }> {
  const rows: Array<{ key: string; value: string }> = []
  for (const rawLine of (text || '').split(/\r?\n/)) {
    const line = rawLine.trim()
    if (!line || line.startsWith('#') || line.startsWith('!')) continue
    const sep = line.search(/[=:]/)
    if (sep < 0) continue
    rows.push({ key: line.slice(0, sep).trim(), value: line.slice(sep + 1).trim() })
  }
  return rows
}

function serializePropertiesRows(rows: Array<{ key: string; value: string }>): string {
  return rows
    .filter(r => r.key.trim())
    .map(r => `${r.key.trim()}=${r.value}`)
    .join('\n') + (rows.length ? '\n' : '')
}

function monacoLanguageForRole(role: ConfigRole): string {
  if (role === 'lenses' || role === 'functions' || role === 'business') return 'json'
  if (role === 'writes' || role === 'workflows' || role === 'identities') return 'yaml'
  if (role === 'query') return 'sparql'
  if (role === 'jdbc' || role === 'server') return 'ini'
  return 'plaintext'
}

export function ProjectConfiguration({
  projectId,
  request,
  chinese,
  project,
  onChanged,
  onNavigateToWorkbench
}: {
  projectId: string
  request: Request
  chinese: boolean
  project: Result
  onChanged: (result?: Result) => void
  onNavigateToWorkbench?: (role: ConfigRole) => void
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const monacoTheme = useMonacoTheme()
  const saved = project.config!
  const [draft, setDraft] = useState(saved)
  const [role, setRole] = useState<ConfigRole>('business')
  const [file, setFile] = useState<Result>()
  const [content, setContent] = useState('')
  const [advancedOpen, setAdvancedOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState<Result>()
  const [vocabClasses, setVocabClasses] = useState<Array<{ iri: string; label: string }>>([])
  const [vocabProps, setVocabProps] = useState<Array<{ iri: string; label: string }>>([])
  const [actionNames, setActionNames] = useState<string[]>([])

  const fileMeta = roles.find(([key]) => key === role)
  const defaultRel = fileMeta?.[4] ?? ''
  const activePath = draft.files[role] ?? saved.files[role] ?? defaultRel
  const dirty = JSON.stringify(draft) !== JSON.stringify(saved)
  const fileDirty = Boolean(file?.ok && content !== (file.content ?? ''))

  useEffect(() => {
    setDraft(saved)
  }, [saved])

  useEffect(() => {
    let active = true
    void request('modeler-scene', {}).then(res => {
      if (!active || !res.ok) return
      const anyRes = res as unknown as {
        nodes?: Array<{ iri: string; label?: string }>
        dataProperties?: Array<{ iri: string; label?: string }>
      }
      if (Array.isArray(anyRes.nodes)) {
        setVocabClasses(anyRes.nodes.map(n => ({ iri: n.iri, label: n.label || n.iri })))
      }
      if (Array.isArray(anyRes.dataProperties)) {
        setVocabProps(anyRes.dataProperties.map(p => ({ iri: p.iri, label: p.label || p.iri })))
      }
    })
    void request('actions-scene', {}).then(res => {
      if (!active || !res.ok) return
      const anyRes = res as unknown as { actions?: Array<{ actionIri: string }> }
      if (Array.isArray(anyRes.actions)) {
        setActionNames(anyRes.actions.map(a => a.actionIri.split(/[#/]/).pop() || a.actionIri))
      }
    })
    return () => {
      active = false
    }
  }, [project.revision, request])

  useEffect(() => {
    let current = true
    let retryTimer: number | undefined
    setFile(undefined)
    const loadRoleFile = (attempt: number): void => {
      void request('read-config-file', { role }).then(result => {
        if (!current) return
        if (!result.ok && result.message === 'Wait for the project operation to finish.' && attempt < 4) {
          retryTimer = window.setTimeout(() => loadRoleFile(attempt + 1), 350)
          return
        }
        setFile(result)
        setContent(result.content ?? '')
      })
    }
    loadRoleFile(0)
    return () => {
      current = false
      if (retryTimer !== undefined) window.clearTimeout(retryTimer)
    }
  }, [project.revision, request, role])

  async function savePaths(): Promise<void> {
    setBusy(true)
    setNotice(undefined)
    const config: ProjectConfig = {
      schemaVersion: 1,
      workspace: draft.workspace?.trim() || undefined,
      actionEndpoint: draft.actionEndpoint?.trim() || undefined,
      files: Object.fromEntries(
        Object.entries(draft.files)
          .filter(([, path]) => path?.trim())
          .map(([key, path]) => [key, path!.trim()])
      )
    }
    const result = await request('save-config', { config, revision: project.revision })
    setBusy(false)
    setNotice(result)
    if (result.ok && result.config) {
      setDraft(result.config)
      onChanged(result)
    }
  }

  async function saveRoleAtomically(targetRole: ConfigRole, nextPath: string, nextContent: string): Promise<void> {
    setBusy(true)
    setNotice(undefined)
    const cleanPath = nextPath.trim() || roles.find(([k]) => k === targetRole)?.[4] || ''
    const result = (await request('save-role-file', {
      role: targetRole,
      path: cleanPath,
      content: nextContent,
      revision: file?.revision ?? '',
      configRevision: project.revision ?? '',
      ignoreFileRevision: !saved.files[targetRole]
    })) as Result & { status?: Result }
    setBusy(false)
    setNotice(result)
    if (result.ok) {
      setFile({ ok: true, content: result.content ?? nextContent, revision: result.revision, inherited: false })
      setContent(result.content ?? nextContent)
      if (result.status?.config) {
        setDraft(result.status.config)
        onChanged(result.status)
      } else {
        onChanged()
      }
    }
  }

  const businessForm = useMemo(() => parseBusinessJson(content), [content])
  const jdbcForm = useMemo(() => parseJdbcPropertiesText(content), [content])
  const kvRows = useMemo(() => parsePropertiesRows(content), [content])

  return (
    <div
      className="mx-auto grid max-w-6xl gap-5 p-4 lg:grid-cols-[minmax(0,1.05fr)_minmax(0,1.15fr)]"
      data-project-configuration=""
    >
      <form
        className="min-w-0 space-y-3"
        onSubmit={event => {
          event.preventDefault()
          void savePaths()
        }}
      >
        <div className="flex items-center justify-between gap-2">
          <h3 className="text-sm font-semibold">dyontop.json</h3>
          <Badge variant="outline" className="text-[10px]">
            {t('Zero-Raw-Text Mode', '可视化配置模式')}
          </Badge>
        </div>
        <p className="text-xs text-muted-foreground">
          {t(
            'Pick or upload project files below. Saving any role file writes the file first and updates dyontop.json atomically.',
            '从下方选择或上传项目文件。保存任一角色文件时会先原子写入文件再更新 dyontop.json，不会出现文件缺失死锁。'
          )}
        </p>

        <div className="space-y-1 text-xs">
          <span className="font-medium">{t('Workspace ZIP', '工作区 ZIP')}</span>
          <ProjectFilePicker
            projectId={projectId}
            request={request}
            value={draft.workspace ?? ''}
            chinese={chinese}
            role="archives"
            extensions={['.zip']}
            compact
            onChange={rel => setDraft({ ...draft, workspace: rel })}
          />
        </div>

        <label className="block space-y-1 text-xs">
          {t('Action service URL', 'Action 服务地址')}
          <Input
            type="url"
            value={draft.actionEndpoint ?? ''}
            onChange={event => setDraft({ ...draft, actionEndpoint: event.target.value })}
            placeholder="https://127.0.0.1:8080"
            className="h-8 text-xs"
          />
        </label>

        <div className="space-y-2 border-t border-border pt-2">
          {roles.map(([key, en, zh, , fallback, targets]) => {
            const isBound = Boolean(saved.files[key])
            const isSelected = key === role
            const isVisual = VISUAL_ROLE_SET.has(key)
            return (
              <div
                key={key}
                className={`rounded-md border p-2 transition-colors ${
                  isSelected ? 'border-primary/60 bg-accent/30' : 'border-border bg-card'
                }`}
              >
                <div className="mb-1 flex items-center justify-between gap-2">
                  <button
                    type="button"
                    className="flex min-w-0 items-center gap-1.5 text-left text-xs font-medium hover:text-primary"
                    onClick={() => {
                      setNotice(undefined)
                      setRole(key)
                    }}
                  >
                    <span className="truncate">{t(en, zh)}</span>
                    <Badge variant={isBound ? 'secondary' : 'outline'} className="text-[10px]">
                      {isBound ? t('Bound', '已绑定') : t('Unbound', '未绑定')}
                    </Badge>
                  </button>
                  <div className="flex shrink-0 items-center gap-1">
                    {isVisual && targets.length > 0 && onNavigateToWorkbench ? (
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        className="h-6 px-2 text-[10px]"
                        data-config-open-workbench={key}
                        onClick={() => onNavigateToWorkbench(key)}
                      >
                        <ExternalLink className="mr-1 size-3" />
                        {t('Workbench', '可视化工作台')}
                      </Button>
                    ) : null}
                    <Button
                      type="button"
                      variant={isSelected ? 'secondary' : 'ghost'}
                      size="sm"
                      className="h-6 px-2 text-[10px]"
                      aria-label={t(`Edit ${en}`, `编辑${zh}`)}
                      onClick={() => {
                        setNotice(undefined)
                        setRole(key)
                      }}
                    >
                      <FileCode2 className="mr-1 size-3" />
                      {t('Configure', '配置')}
                    </Button>
                  </div>
                </div>
                <ProjectFilePicker
                  projectId={projectId}
                  request={request}
                  value={draft.files[key] ?? ''}
                  chinese={chinese}
                  extensions={roleExtensions(key)}
                  placeholder={fallback}
                  compact
                  onChange={rel => setDraft({ ...draft, files: { ...draft.files, [key]: rel } })}
                />
              </div>
            )
          })}
        </div>

        <Button type="submit" disabled={busy || (!dirty && Boolean(project.revision))}>
          <Save className="mr-1.5 size-4" />
          {t('Save manifest bindings', '保存项目清单绑定')}
        </Button>
      </form>

      <section className="min-w-0 space-y-3 rounded-xl border border-border bg-card p-4" data-role-editor-panel={role}>
        {fileMeta ? (
          <>
            <div className="flex flex-wrap items-start justify-between gap-2">
              <div>
                <h3 className="text-sm font-semibold">{t(fileMeta[1], fileMeta[2])}</h3>
                <p className="break-all font-mono text-[11px] text-muted-foreground">{activePath}</p>
              </div>
              {VISUAL_ROLE_SET.has(role) && fileMeta[5].length > 0 && onNavigateToWorkbench ? (
                <Button
                  type="button"
                  size="sm"
                  data-role-jump-workbench={role}
                  onClick={() => onNavigateToWorkbench(role)}
                >
                  <ExternalLink className="mr-1.5 size-3.5" />
                  {t('Open in Visual Workbench', '在可视化工作台中打开')}
                </Button>
              ) : null}
            </div>

            {file?.inherited ? (
              <p className="rounded border border-border bg-muted/40 px-2.5 py-1.5 text-xs text-muted-foreground">
                {t(
                  'Loaded from the workspace ZIP. Saving creates a project file atomically and binds it in dyontop.json.',
                  '内容继承自工作区 ZIP。点击保存后会原子写入项目文件并自动绑定到 dyontop.json。'
                )}
              </p>
            ) : null}

            {role === 'jdbc' && file?.ok ? (
              <JdbcConnectionForm
                projectId={projectId}
                request={request}
                chinese={chinese}
                secretAlias="project-jdbc"
                value={jdbcForm}
                onChange={next => setContent(serializeJdbcPropertiesText(next))}
              />
            ) : null}

            {role === 'business' && file?.ok ? (
              <div className="space-y-3" data-business-json-form="">
                <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                  <label className="block space-y-1 text-xs">
                    {t('Workspace Name', '工作区名称')}
                    <Input
                      value={businessForm.name}
                      onChange={e => setContent(serializeBusinessJson({ ...businessForm, name: e.target.value }))}
                      placeholder={t('Equipment Operations', '设备运维工作台')}
                      className="h-8 text-xs"
                    />
                  </label>
                  <label className="block space-y-1 text-xs">
                    {t('Object Display Label', '对象类型显示名')}
                    <Input
                      value={businessForm.objectLabel}
                      onChange={e => setContent(serializeBusinessJson({ ...businessForm, objectLabel: e.target.value }))}
                      placeholder={t('Equipment', '设备')}
                      className="h-8 text-xs"
                    />
                  </label>
                </div>

                <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                  <label className="block space-y-1 text-xs">
                    {t('Primary Class (classIri)', '主业务类 (classIri)')}
                    <Select
                      value={businessForm.classIri || '__none__'}
                      onValueChange={v =>
                        setContent(serializeBusinessJson({ ...businessForm, classIri: v === '__none__' ? '' : v }))
                      }
                    >
                      <SelectTrigger className="h-8 text-xs">
                        <SelectValue placeholder={t('Select class…', '选择本体类…')} />
                      </SelectTrigger>
                      <SelectContent>
                        <SelectItem value="__none__">—</SelectItem>
                        {vocabClasses.map(c => (
                          <SelectItem key={c.iri} value={c.iri}>
                            {c.label}
                          </SelectItem>
                        ))}
                        {businessForm.classIri && !vocabClasses.some(c => c.iri === businessForm.classIri) ? (
                          <SelectItem value={businessForm.classIri}>{businessForm.classIri}</SelectItem>
                        ) : null}
                      </SelectContent>
                    </Select>
                  </label>

                  <label className="block space-y-1 text-xs">
                    {t('Title Property (titleProperty)', '标题属性 (titleProperty)')}
                    <Select
                      value={businessForm.titleProperty || '__none__'}
                      onValueChange={v =>
                        setContent(serializeBusinessJson({ ...businessForm, titleProperty: v === '__none__' ? '' : v }))
                      }
                    >
                      <SelectTrigger className="h-8 text-xs">
                        <SelectValue placeholder={t('Select property…', '选择数据属性…')} />
                      </SelectTrigger>
                      <SelectContent>
                        <SelectItem value="__none__">—</SelectItem>
                        {vocabProps.map(p => (
                          <SelectItem key={p.iri} value={p.iri}>
                            {p.label}
                          </SelectItem>
                        ))}
                        {businessForm.titleProperty && !vocabProps.some(p => p.iri === businessForm.titleProperty) ? (
                          <SelectItem value={businessForm.titleProperty}>{businessForm.titleProperty}</SelectItem>
                        ) : null}
                      </SelectContent>
                    </Select>
                  </label>
                </div>

                <div className="flex flex-wrap items-center gap-6 rounded border bg-muted/20 px-3 py-2">
                  <label className="flex items-center gap-2 text-xs">
                    <Switch
                      checked={businessForm.readOnly}
                      onCheckedChange={checked =>
                        setContent(serializeBusinessJson({ ...businessForm, readOnly: checked }))
                      }
                    />
                    {t('Read-only workspace', '只读工作区')}
                  </label>
                  <label className="flex items-center gap-2 text-xs">
                    <Switch
                      checked={businessForm.jdbcPasswordRequired}
                      onCheckedChange={checked =>
                        setContent(serializeBusinessJson({ ...businessForm, jdbcPasswordRequired: checked }))
                      }
                    />
                    {t('Require JDBC password per session', '每会话要求输入 JDBC 密码')}
                  </label>
                </div>

                {!businessForm.readOnly ? (
                  <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                    <label className="block space-y-1 text-xs">
                      {t('Primary Action (action)', '主动作 (action)')}
                      <Select
                        value={businessForm.action || '__none__'}
                        onValueChange={v =>
                          setContent(serializeBusinessJson({ ...businessForm, action: v === '__none__' ? '' : v }))
                        }
                      >
                        <SelectTrigger className="h-8 text-xs">
                          <SelectValue placeholder={t('Select action…', '选择动作…')} />
                        </SelectTrigger>
                        <SelectContent>
                          <SelectItem value="__none__">—</SelectItem>
                          {actionNames.map(name => (
                            <SelectItem key={name} value={name}>
                              {name}
                            </SelectItem>
                          ))}
                          {businessForm.action && !actionNames.includes(businessForm.action) ? (
                            <SelectItem value={businessForm.action}>{businessForm.action}</SelectItem>
                          ) : null}
                        </SelectContent>
                      </Select>
                    </label>
                    <label className="block space-y-1 text-xs">
                      {t('Action Button Label', '动作按钮文案')}
                      <Input
                        value={businessForm.actionLabel}
                        onChange={e => setContent(serializeBusinessJson({ ...businessForm, actionLabel: e.target.value }))}
                        className="h-8 text-xs"
                      />
                    </label>
                    <label className="block space-y-1 text-xs sm:col-span-2">
                      {t('Action Service Endpoint', 'Action 服务地址')}
                      <Input
                        type="url"
                        value={businessForm.endpoint}
                        onChange={e => setContent(serializeBusinessJson({ ...businessForm, endpoint: e.target.value }))}
                        placeholder="https://127.0.0.1:8080"
                        className="h-8 text-xs"
                      />
                    </label>
                  </div>
                ) : null}
              </div>
            ) : null}

            {(role === 'server' || role === 'identities' || role === 'workflows') && file?.ok ? (
              <div className="space-y-2 rounded-md border bg-muted/20 p-3">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-medium">
                    {t('Structured Entries', '结构化配置项')}
                  </span>
                  {role === 'server' ? (
                    <Button
                      type="button"
                      size="sm"
                      variant="outline"
                      className="h-6 px-2 text-[11px]"
                      onClick={() => setContent(serializePropertiesRows([...kvRows, { key: 'new.key', value: '' }]))}
                    >
                      <Plus className="mr-1 size-3" />
                      {t('Add Row', '新增条目')}
                    </Button>
                  ) : null}
                </div>
                {role === 'server' ? (
                  <div className="space-y-1.5">
                    {kvRows.map((row, idx) => (
                      <div key={idx} className="flex items-center gap-1.5">
                        <Input
                          value={row.key}
                          onChange={e => {
                            const next = [...kvRows]
                            next[idx] = { ...row, key: e.target.value }
                            setContent(serializePropertiesRows(next))
                          }}
                          className="h-7 w-44 font-mono text-xs"
                        />
                        <Input
                          value={row.value}
                          onChange={e => {
                            const next = [...kvRows]
                            next[idx] = { ...row, value: e.target.value }
                            setContent(serializePropertiesRows(next))
                          }}
                          className="h-7 flex-1 font-mono text-xs"
                        />
                        <Button
                          type="button"
                          size="sm"
                          variant="ghost"
                          className="h-7 px-2"
                          onClick={() => setContent(serializePropertiesRows(kvRows.filter((_, i) => i !== idx)))}
                        >
                          <Trash2 className="size-3.5" />
                        </Button>
                      </div>
                    ))}
                    {kvRows.length === 0 ? (
                      <p className="text-[11px] text-muted-foreground">
                        {t('No deployment keys yet. Click Add Row to configure server properties.', '暂无部署属性，点击「新增条目」添加。')}
                      </p>
                    ) : null}
                  </div>
                ) : (
                  <p className="text-xs text-muted-foreground">
                    {t(
                      'Role identities and workflow automations are validated on deployment; inspect or edit YAML below in Advanced Source.',
                      '角色与工作流定义在部署时校验；可在下方「高级源码 (Monaco)」中展开编辑 YAML。'
                    )}
                  </p>
                )}
              </div>
            ) : null}

            {file?.ok ? (
              <Collapsible open={advancedOpen} onOpenChange={setAdvancedOpen} className="border-t border-border pt-2">
                <CollapsibleTrigger asChild>
                  <button
                    type="button"
                    className="flex items-center gap-1 text-xs font-medium text-muted-foreground hover:text-foreground"
                  >
                    {advancedOpen ? <ChevronDown className="size-3.5" /> : <ChevronRight className="size-3.5" />}
                    {t('Advanced Source (Monaco)', '高级源码 (Monaco)')}
                  </button>
                </CollapsibleTrigger>
                <CollapsibleContent className="pt-2">
                  <div className="overflow-hidden rounded-md border border-border">
                    <Editor
                      height="240px"
                      language={monacoLanguageForRole(role)}
                      theme={monacoTheme}
                      value={content}
                      onChange={value => setContent(value ?? '')}
                      options={{
                        minimap: { enabled: false },
                        wordWrap: 'on',
                        scrollBeyondLastLine: false,
                        automaticLayout: true
                      }}
                    />
                  </div>
                </CollapsibleContent>
              </Collapsible>
            ) : null}

            {file?.ok ? (
              <div className="flex flex-wrap gap-2 pt-1">
                <Button
                  type="button"
                  disabled={busy || (!fileDirty && Boolean(saved.files[role]))}
                  data-role-save-button={role}
                  onClick={() => void saveRoleAtomically(role, activePath, content)}
                >
                  <Save className="mr-1.5 size-4" />
                  {saved.files[role]
                    ? t('Save file', '保存文件')
                    : t('Write & bind file atomically', '原子写入并绑定文件')}
                </Button>
                {fileDirty ? (
                  <Button type="button" variant="ghost" disabled={busy} onClick={() => setContent(file.content ?? '')}>
                    {t('Discard edits', '放弃修改')}
                  </Button>
                ) : null}
              </div>
            ) : null}

            {file && !file.ok ? <p role="alert" className="text-sm text-destructive">{file.message}</p> : null}
          </>
        ) : null}

        {notice ? (
          <p role={notice.ok ? 'status' : 'alert'} className={notice.ok ? 'text-sm text-muted-foreground' : 'text-sm text-destructive'}>
            {notice.ok ? t('Saved atomically in this project.', '已原子保存到当前项目。') : notice.message}
          </p>
        ) : null}
      </section>
    </div>
  )
}
