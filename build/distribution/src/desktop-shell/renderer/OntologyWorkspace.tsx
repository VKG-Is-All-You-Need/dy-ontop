import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { ArrowDownRight, CircleCheck, FolderOpen, Play, Search } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs'
import { OntologyGraph, type ObjectNode, type Scene } from './OntologyGraph'
import { ImportPanel, QueryPanel, RuntimePanel } from './OntologyTools'
import { ProjectConfiguration, type ConfigRole, type ProjectConfig } from './ProjectConfiguration'
import { ProjectFilePicker } from './common/ProjectFilePicker'
import { setOntologyWorkbenchRoute } from './ontology-ui-bridge'
import { OntologyModelerPane } from './modeler/OntologyModelerPane'
import type { WorkbenchContextCapsule } from './context-bus/workbench-context-bus'

type Value = string | boolean
type Parameter = { name: string; datatype: string; required: boolean }
type Suggestion = {
  status: 'READY' | 'INPUT_REQUIRED' | 'BLOCKED'
  message?: string
  actionType: { apiName: string; targetParameter: string; parameters: Parameter[] }
  parameters: Record<string, Value>
}
type Field = { iri: string; label: string; value: string; kind: string }
export type ProjectFileRole = 'ontology' | 'mappings' | 'queries' | 'archives' | 'databases' | 'configs' | 'documents'
export type ProjectOverview = {
  manifest: { exists: boolean; valid: boolean; workspace?: string; queryFile?: string }
  counts: Record<ProjectFileRole, number>
  filesByRole: Record<ProjectFileRole, string[]>
  services: { sparqlRunning: boolean; sparqlUrl: string; actionRunning: boolean; actionUrl: string }
}
export type Result = Partial<Scene> & {
  ok: boolean
  message?: string
  canceled?: boolean
  configured?: boolean
  graphAvailable?: boolean
  config?: ProjectConfig
  revision?: string
  content?: string
  inherited?: boolean
  sample?: boolean
  connected?: boolean
  fields?: Field[]
  reviewId?: string
  reviewAction?: string
  reviewOntology?: string
  reviewEndpoint?: string
  reviewedVersion?: string
  confirmationRequired?: boolean
  validationCode?: string
  executionId?: string
  kind?: string
  plan?: string
  value?: boolean
  columns?: string[]
  rows?: ({ value?: string } | null)[][]
  truncated?: boolean
  url?: string
  sparql?: string
  actionUrl?: string
  deployment?: string
  ready?: boolean
  selected?: Record<string, string | string[]>
  choose?: { role: string; options: string[] }[]
  archives?: string[]
  directories?: string[]
  overview?: ProjectOverview
  response?: { ontology?: string; suggestions?: Suggestion[]; message?: string }
}
type Operation = 'project-config' | 'save-config' | 'read-config-file' | 'save-config-file' | 'save-role-file' | 'create-starter-workspace' | 'list-project-files' | 'open' | 'graph' | 'object' | 'neighbors' | 'database-password' | 'connect' | 'suggest' | 'preflight' | 'apply' |
  'upload-project-file-begin' | 'upload-project-file-chunk' | 'upload-project-file-commit' | 'upload-project-file-abort' |
  'query' | 'plan' | 'runtime-status' | 'start-sparql' | 'stop-sparql' | 'start-actions' | 'stop-actions' |
  'preview-import' | 'import-workspace' |
  'sources-list' | 'sources-save' | 'source-secret' | 'source-probe' | 'source-catalog' | 'source-sample' |
  'pipeline-list' | 'pipeline-load' | 'pipeline-save' | 'pipeline-create' | 'pipeline-rename' | 'pipeline-delete' | 'pipeline-override-save' | 'pipeline-draft-read' |
  'pipeline-draft-accept' | 'pipeline-compile' | 'pipeline-preview' | 'pipeline-materialize' |
  'modeler-scene' | 'modeler-catalog' | 'modeler-apply-ops' | 'modeler-save-raw' |
  'modeler-validate' | 'modeler-diff' | 'modeler-publish' | 'modeler-discard' | 'modeler-sql-preview' |
  'actions-scene' | 'actions-eval-function' | 'actions-apply-ops' | 'actions-load-starter' |
  'actions-run-suite' | 'actions-preflight-sandbox' | 'actions-diff' | 'actions-publish' | 'actions-discard'

export type Request = (operation: Operation, input?: Record<string, unknown>) => Promise<Result>

declare global {
  interface Window {
    dyontop?: { mode?: 'desktop' | 'web'; nativeDialogs?: boolean; ontology: Request }
  }
}

const empty: Scene = { nodes: [], edges: [] }
const isEvidence = (node: ObjectNode): boolean =>
  node.type.startsWith('https://example.org/dy-ontop/source/model/')
const displayName = (identifier: string): string =>
  identifier.replace(/([a-z])([A-Z])/g, '$1 $2').replace(/[_-]+/g, ' ').replace(/^./, first => first.toUpperCase())

async function ask(projectId: string, operation: Operation, input?: Record<string, unknown>): Promise<Result> {
  try {
    return await window.dyontop!.ontology(operation, { ...input, projectId })
  } catch (error) {
    return { ok: false, message: error instanceof Error ? error.message : String(error) }
  }
}

function canSelectTab(tab: string, result: Result | undefined): boolean {
  if (!result) return tab === 'config'
  if (tab === 'config' || tab === 'modeler') return true
  if (tab === 'import') return Boolean(result.ok)
  if (tab === 'runtime') return Boolean(result.graphAvailable || result.config?.files.server)
  return Boolean(result.graphAvailable)
}

export default function OntologyWorkspace({
  projectId,
  projectName,
  chinese,
  initialTab = null,
  openSeq,
  embedded = false,
  onProjectLoaded,
  onSendCapsule
}: {
  projectId: string
  projectName?: string
  chinese: boolean
  initialTab?: 'graph' | 'modeler' | 'import' | 'query' | 'runtime' | 'config' | null
  openSeq?: number
  embedded?: boolean
  onProjectLoaded?: (result: Result) => void
  onSendCapsule?: (capsule: WorkbenchContextCapsule, instruction: string) => Promise<void>
}): React.JSX.Element {
  const request = useCallback<Request>((operation, input) => ask(projectId, operation, input), [projectId])
  const t = (en: string, zh: string): string => chinese ? zh : en
  const [scene, setScene] = useState<Scene>(empty)
  const [selection, select] = useState<string | null>(null)
  const [project, setProject] = useState<Result>()
  const [example, setExample] = useState(true)
  const [search, setSearch] = useState('')
  const [pending, setPending] = useState(false)
  const [failure, setFailure] = useState('')
  const [service, setService] = useState(0)
  const [settingsKey, setSettingsKey] = useState(0)
  const [graphKey, setGraphKey] = useState(0)
  const [active, setActive] = useState('config')
  const tabChosenRef = useRef(false)
  const [showEvidence, setShowEvidence] = useState(false)
  const [openDialog, setOpenDialog] = useState(false)
  const [workspacePath, setWorkspacePath] = useState('')
  const [projectArchives, setProjectArchives] = useState<string[]>([])
  const nativeDialogs = window.dyontop?.nativeDialogs !== false
  const hasEvidence = scene.nodes.some(isEvidence)
  const visible = useMemo(() => {
    if (showEvidence || !hasEvidence) return scene
    const nodes = scene.nodes.filter(node => !isEvidence(node))
    if (nodes.length === 0) return scene
    const ids = new Set(nodes.map(node => node.iri))
    return { ...scene, nodes, edges: scene.edges.filter(edge => ids.has(edge.source) && ids.has(edge.target)) }
  }, [scene, showEvidence, hasEvidence])
  const selected = visible.nodes.find(node => node.iri === selection)

  const refresh = useCallback(async (query = '', preserveSelection = false) => {
    setPending(true)
    setFailure('')
    const result = await request('graph', { search: query })
    setExample(result.sample === true)
    if (result.ok && result.nodes && result.edges) {
      setService(current => result.connected ? Math.max(1, current) : 0)
      setScene({ nodes: result.nodes, edges: result.edges, limited: result.limited })
      const first = (result.nodes.find(node => node.type && !isEvidence(node)) ?? result.nodes[0])?.iri ?? null
      select(previous => preserveSelection && result.nodes?.some(node => node.iri === previous) ? previous : first)
      setGraphKey(key => key + 1)
    } else {
      setFailure(result.message ?? 'Could not load the ontology.')
    }
    setPending(false)
  }, [request])

  const load = useCallback(async (attempt = 0) => {
    const result = await request('project-config')
    if (!result.ok && result.message === 'Wait for the project operation to finish.' && attempt < 4) {
      window.setTimeout(() => void load(attempt + 1), 350)
      return
    }
    setProject(result)
    onProjectLoaded?.(result)
    if (!tabChosenRef.current) {
      if (initialTab && canSelectTab(initialTab, result)) {
        setActive(initialTab)
      } else if (result.graphAvailable) {
        setActive('graph')
      } else {
        setActive('config')
      }
    }
    if (result.graphAvailable) {
      void refresh()
    }
  }, [request, refresh, initialTab, openSeq, onProjectLoaded])

  useEffect(() => {
    tabChosenRef.current = false
  }, [openSeq])

  useEffect(() => { void load() }, [load])

  function changed(result?: Result): void {
    if (result) setProject(result)
    setScene(empty)
    setSettingsKey(key => key + 1)
    select(null)
    setService(0)
    setFailure('')
    if ((result ?? project)?.graphAvailable) void refresh()
  }

  async function submitOpen(path?: string): Promise<void> {
    setPending(true)
    setFailure('')
    const result = await request('open', path ? { workspacePath: path } : undefined)
    if (result.ok && !result.canceled) {
      setOpenDialog(false)
      setSearch('')
      changed(result)
      setActive('graph')
      return
    } else if (!result.ok) {
      setFailure(result.message ?? t('Could not open the workspace.', '无法打开工作区。'))
    }
    setPending(false)
  }

  async function choose(): Promise<void> {
    if (nativeDialogs) {
      await submitOpen()
      return
    }
    setFailure('')
    setWorkspacePath(project?.config?.workspace ?? 'workspace.zip')
    setOpenDialog(true)
    const listing = await request('list-project-files')
    if (listing.ok && listing.archives) setProjectArchives(listing.archives)
  }

  async function follow(node: ObjectNode): Promise<void> {
    setPending(true)
    setFailure('')
    const result = await request('neighbors', { type: node.type, iri: node.iri })
    if (result.ok && result.nodes && result.edges) {
      setScene({ nodes: result.nodes, edges: result.edges, limited: result.limited })
      setGraphKey(key => key + 1)
    } else {
      setFailure(result.message ?? t('Could not load relationships.', '无法加载该对象的关系。'))
    }
    setPending(false)
  }

  return (
    <div className="flex min-h-0 flex-1 flex-col">
      <div className="flex flex-wrap items-center gap-2 border-b border-border px-4 py-2.5">
        <span className="mr-auto max-w-52 truncate text-xs text-muted-foreground" title={project?.config?.workspace}>
          {project?.config?.workspace ?? (project?.configured ? 'dyontop.json' : '')}
        </span>
        {active === 'graph' && <form className="flex gap-1" onSubmit={event => { event.preventDefault(); void refresh(search) }}>
          <Input value={search} onChange={event => setSearch(event.target.value)} aria-label={t('Find an object', '查找对象')} placeholder={t('Find an object', '查找对象')} />
          <Button type="submit" size="icon" variant="outline" disabled={pending} aria-label={t('Search', '搜索')}><Search size={15} /></Button>
        </form>}
        <Button variant="outline" disabled={!project?.ok || pending} onClick={() => void choose()}><FolderOpen size={15} />{t('Link workspace ZIP', '关联工作区 ZIP')}</Button>
      </div>
      <Tabs value={active} onValueChange={v => { tabChosenRef.current = true; setActive(v) }} className="min-h-0 flex-1 gap-0">
        <div className="border-b border-border px-4">
          <TabsList variant="line" size="header" className="h-9">
            <TabsTrigger value="graph" disabled={!project?.graphAvailable}>{t('Objects and Actions', '对象与动作')}</TabsTrigger>
            <TabsTrigger value="modeler" data-ontology-subtab="modeler" disabled={!project?.ok}>{t('Concept Modeler (2D TBox)', '概念建模 (2D TBox)')}</TabsTrigger>
            {!embedded && <TabsTrigger value="import" disabled={!project?.ok}>{t('Import', '资料导入')}</TabsTrigger>}
            <TabsTrigger value="query" disabled={!project?.graphAvailable}>{t('SPARQL', 'SPARQL 查询')}</TabsTrigger>
            {!embedded && <TabsTrigger value="runtime" disabled={!project?.graphAvailable && !project?.config?.files.server}>{t('Services', '服务管理')}</TabsTrigger>}
            <TabsTrigger value="config" onClick={() => { tabChosenRef.current = true }}>{t('Project configuration', '项目配置')}</TabsTrigger>
          </TabsList>
        </div>
        {failure && <p role="alert" className="border-b border-destructive/40 px-4 py-2 text-sm text-destructive">{failure}</p>}
        <TabsContent value="graph" forceMount className="flex min-h-0 flex-col data-[state=inactive]:hidden">
          <div className="grid min-h-0 flex-1 grid-cols-1 overflow-auto md:grid-cols-[minmax(0,1fr)_minmax(290px,340px)] md:overflow-hidden">
        <section aria-label={t('Business relationships', '业务关系')} className="relative min-h-[310px] overflow-hidden md:min-h-0">
          {visible.nodes.length ? <OntologyGraph key={`${graphKey}-${showEvidence}`} scene={visible} selected={selection} onSelect={select} />
            : !pending && <p className="absolute inset-x-5 top-16 text-center text-sm text-muted-foreground">{t('No objects matched. Clear the search to see the workspace.', '没有匹配的对象。清空搜索可查看整个工作区。')}</p>}
          {pending && <span role="status" className="absolute left-4 top-4 rounded-md border border-border bg-card px-3 py-1.5 text-xs">{t('Reading the ontology…', '正在读取本体…')}</span>}
          {hasEvidence && <Button
            size="sm" variant="outline" aria-pressed={showEvidence}
            className="absolute right-4 top-4 bg-card"
            onClick={() => {
              if (showEvidence && selected && isEvidence(selected)) {
                select(scene.nodes.find(node => !isEvidence(node))?.iri ?? null)
              }
              setShowEvidence(value => !value)
            }}
          >{t('Source evidence', '来源证据')}</Button>}
          {visible.nodes.length > 0 && (
            <div className="pointer-events-none absolute bottom-3 right-3 rounded-md border border-border bg-card px-2 py-1 text-xs text-muted-foreground">
              {visible.nodes.length} {t('objects', '个对象')} · {visible.edges.length} {t('relationships', '条关系')}{visible.limited && t(' · partial view', ' · 部分结果')}
            </div>
          )}
        </section>
        <aside className="min-w-0 space-y-5 overflow-auto border-t border-border bg-card/55 p-4 md:border-l md:border-t-0">
          {selected && <ObjectInspector key={selected.iri} request={request} node={selected} chinese={chinese} service={service}
            related={visible.edges.filter(edge => edge.source === selection || edge.target === selection)
              .map(edge => ({ label: edge.label, node: visible.nodes.find(node => node.iri === (edge.source === selection ? edge.target : edge.source)) }))}
            onFollow={() => void follow(selected)} onSelect={select} onApplied={() => void refresh(search, true)} />}
          <ActionConnection key={project?.revision} request={request} defaultEndpoint={project?.config?.actionEndpoint} chinese={chinese} connected={service > 0} onConnect={() => setService(current => current + 1)} />
          {!example && <DatabaseAccess request={request} chinese={chinese} onConnect={() => void refresh(search, true)} />}
        </aside>
          </div>
        </TabsContent>
        <TabsContent value="modeler" className="flex min-h-0 flex-1 flex-col overflow-hidden data-[state=inactive]:hidden">
          <OntologyModelerPane
            projectId={projectId}
            projectName={projectName || project?.config?.workspace || projectId}
            request={request}
            chinese={chinese}
            graphAvailable={Boolean(project?.graphAvailable)}
            onSendCapsule={onSendCapsule}
            onExploreInstances={label => {
              setSearch(label)
              setActive('graph')
              if (project?.graphAvailable) void refresh(label)
            }}
            onPublished={() => {
              void load()
            }}
          />
        </TabsContent>
        <TabsContent value="import" className="min-h-0 overflow-auto">
          <ImportPanel request={request} chinese={chinese} onImported={result => { setSearch(''); setActive('graph'); changed(result) }} />
        </TabsContent>
        <TabsContent value="query" className="min-h-0 overflow-auto">
          <QueryPanel key={settingsKey} projectId={projectId} request={request} chinese={chinese} configRevision={project?.revision} />
        </TabsContent>
        <TabsContent value="runtime" className="min-h-0 overflow-auto">
          <RuntimePanel request={request} chinese={chinese} onConfigure={() => setActive('config')}
            onConnectionChange={connected => setService(current => connected ? current + 1 : 0)} />
        </TabsContent>
        <TabsContent value="config" className="min-h-0 overflow-auto">
          {project?.config && <ProjectConfiguration key={projectId} projectId={projectId} request={request} chinese={chinese}
            project={project} onChanged={changed} onNavigateToWorkbench={(targetRole: ConfigRole) => {
              if (targetRole === 'query') {
                setActive('query')
                setOntologyWorkbenchRoute(projectId, { module: 'ontology', innerTab: 'query' })
              } else if (targetRole === 'ontology' || targetRole === 'mapping' || targetRole === 'shapes') {
                setActive('modeler')
                setOntologyWorkbenchRoute(projectId, { module: 'ontology', innerTab: 'modeler' })
              } else if (targetRole === 'lenses' || targetRole === 'facts') {
                setOntologyWorkbenchRoute(projectId, { module: 'pipeline' })
              } else if (targetRole === 'functions' || targetRole === 'definitions' || targetRole === 'writes') {
                setOntologyWorkbenchRoute(projectId, { module: 'actions' })
              } else {
                setActive('config')
              }
            }} />}
          {project && !project.ok && <div className="space-y-3 p-6">
            <p role="alert" className="text-sm text-destructive">{project.message}</p>
            <Button variant="outline" onClick={() => void load()}>{t('Reload project', '重新读取项目')}</Button>
          </div>}
          {!project && <p role="status" className="p-6 text-sm">{t('Reading project configuration…', '正在读取项目配置…')}</p>}
        </TabsContent>
      </Tabs>
      <Dialog open={openDialog} onOpenChange={setOpenDialog}>
        <DialogContent className="sm:max-w-lg">
          <DialogHeader>
            <DialogTitle>{t('Open a workspace in this project', '打开项目内的工作区')}</DialogTitle>
            <DialogDescription>{t('Upload a Studio .zip, pick an existing archive below, or initialize a starter project.', '上传 Studio .zip 工作区、选择下方已有归档，或一键初始化示例/空白项目。')}</DialogDescription>
          </DialogHeader>
          <form className="space-y-3" onSubmit={event => { event.preventDefault(); void submitOpen(workspacePath) }}>
            <ProjectFilePicker
              projectId={projectId}
              request={request}
              value={workspacePath}
              onChange={setWorkspacePath}
              chinese={chinese}
              role="archives"
              extensions={['.zip']}
              placeholder="workspace.zip"
              dataTestId="workspace-zip-picker"
            />
            {projectArchives.length > 0 && (
              <div className="max-h-36 space-y-1 overflow-auto rounded-md border border-border p-1.5">
                {projectArchives.map(item => (
                  <button key={item} type="button" onClick={() => setWorkspacePath(item)}
                    className={`block w-full rounded px-2 py-1 text-left font-mono text-xs hover:bg-accent ${workspacePath === item ? 'bg-accent font-medium' : ''}`}>
                    {item}
                  </button>
                ))}
              </div>
            )}
            <div className="flex flex-wrap gap-2 border-t border-border pt-2.5">
              <Button type="button" size="sm" variant="secondary" disabled={pending} onClick={async () => {
                setPending(true)
                const res = await request('create-starter-workspace', { kind: 'maintenance' })
                setPending(false)
                if (res.ok) {
                  setOpenDialog(false)
                  changed(res)
                  setActive('graph')
                } else {
                  setFailure(res.message ?? t('Could not load starter workspace.', '无法加载示例工作区。'))
                }
              }}>{t('Load Maintenance Starter', '加载设备维护示例')}</Button>
              <Button type="button" size="sm" variant="outline" disabled={pending} onClick={async () => {
                setPending(true)
                const res = await request('create-starter-workspace', { kind: 'blank' })
                setPending(false)
                if (res.ok) {
                  setOpenDialog(false)
                  const st = (res as Result & { status?: Result }).status ?? res
                  changed(st)
                  setActive('modeler')
                } else {
                  setFailure(res.message ?? t('Could not initialize blank ontology.', '无法初始化空白本体项目。'))
                }
              }}>{t('Initialize Blank Project', '创建空白本体项目')}</Button>
            </div>
            <DialogFooter>
              <Button type="button" variant="outline" onClick={() => setOpenDialog(false)}>{t('Cancel', '取消')}</Button>
              <Button type="submit" disabled={pending || !workspacePath.trim()}>{t('Open workspace', '打开工作区')}</Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
    </div>
  )
}

function DatabaseAccess({ request, chinese, onConnect }: { request: Request; chinese: boolean; onConnect: () => void }): React.JSX.Element {
  const [password, setPassword] = useState('')
  return (
    <details className="rounded-lg border border-border px-3 py-2">
      <summary className="cursor-pointer text-sm font-medium">{chinese ? '数据库密码' : 'Database password'}</summary>
      <form className="mt-3 space-y-2" onSubmit={async event => {
        event.preventDefault()
        const result = await request('database-password', { password })
        if (result.ok) {
          setPassword('')
          onConnect()
        }
      }}>
        <Input value={password} type="password" autoComplete="off" aria-label={chinese ? '数据库密码' : 'Database password'}
          onChange={event => setPassword(event.target.value)} />
        <Button type="submit" size="sm" variant="outline">{chinese ? '重新连接' : 'Reconnect'}</Button>
      </form>
    </details>
  )
}

function ActionConnection({ request, defaultEndpoint, chinese, connected, onConnect }: {
  request: Request
  defaultEndpoint?: string
  chinese: boolean; connected: boolean; onConnect: () => void
}): React.JSX.Element {
  const [endpoint, setEndpoint] = useState(defaultEndpoint ?? '')
  const [token, setToken] = useState('')
  const [feedback, setFeedback] = useState('')
  const [busy, setBusy] = useState(false)
  return (
    <details className="rounded-lg border border-border px-3 py-2">
      <summary className="cursor-pointer text-sm font-medium">{connected
        ? chinese ? 'Action 服务已连接' : 'Action service connected'
        : chinese ? '连接 Action 服务' : 'Connect an Action service'}</summary>
      <form className="mt-3 space-y-2" onSubmit={async event => {
        event.preventDefault()
        setFeedback('')
        setBusy(true)
        const result = await request('connect', { endpoint, token })
        setBusy(false)
        if (result.ok) {
          onConnect()
          setToken('')
          setFeedback(chinese ? '已连接' : 'Connected')
        } else {
          setFeedback(result.message ?? result.response?.message ?? (chinese ? '连接失败，请检查服务和令牌。' : 'Could not connect. Check the address and token.'))
        }
      }}>
        <label className="block space-y-1 text-xs">{chinese ? '服务地址' : 'Service URL'}
          <Input required value={endpoint} onChange={event => setEndpoint(event.target.value)} type="url" placeholder="https://…" />
        </label>
        <label className="block space-y-1 text-xs">{chinese ? '访问令牌' : 'Access token'}
          <Input required value={token} onChange={event => setToken(event.target.value)} type="password" autoComplete="off" />
        </label>
        <Button type="submit" size="sm" variant="outline" disabled={busy}>{chinese ? '连接' : 'Connect'}</Button>
        <p role="status" className="break-words text-xs text-muted-foreground">{feedback}</p>
      </form>
    </details>
  )
}

function ObjectInspector({ request, node, related, service, chinese, onFollow, onSelect, onApplied }: {
  request: Request
  node: ObjectNode
  related: { label: string; node?: ObjectNode }[]
  service: number
  chinese: boolean
  onFollow: () => void
  onSelect: (iri: string) => void
  onApplied: () => void
}): React.JSX.Element {
  const [details, setDetails] = useState<Result>()
  const [actions, setActions] = useState<Result>()
  const [action, setAction] = useState<Suggestion>()
  const [receipt, setReceipt] = useState('')
  const [revision, setRevision] = useState(0)
  const t = (en: string, zh: string): string => chinese ? zh : en
  const connected = service > 0

  useEffect(() => {
    let current = true
    setActions(undefined)
    setAction(undefined)
    if (node.type) void request('object', { type: node.type, iri: node.iri }).then(result => {
      if (current) setDetails(result)
    })
    if (service) void request('suggest', { iri: node.iri }).then(result => {
      if (current) setActions(result)
    })
    return () => { current = false }
  }, [node.iri, node.type, request, service, revision])

  return (
    <div className="space-y-5">
      <div>
        <p className="text-xs font-medium text-violet-500 dark:text-violet-300">{node.typeLabel}</p>
        <h3 className="break-words text-xl font-semibold" title={node.iri}>{node.label}</h3>
        {node.state && <p className="mt-1 text-sm text-muted-foreground">{node.state}</p>}
      </div>
      {receipt && <p role="status" className="break-words rounded-lg border border-emerald-600/40 p-3 text-sm"><CircleCheck size={15} className="mr-1 inline text-emerald-600" />{t('Action applied. Receipt', '动作已执行。回执')} {receipt}</p>}
      <section className="space-y-2">
        <h4 className="text-sm font-semibold">{t('Actions on this object', '此对象的动作')}</h4>
        {!connected && <p className="text-sm text-muted-foreground">{t('Connect a published Action service to check what can run here.', '连接已发布的 Action 服务，查看此对象可执行的动作。')}</p>}
        {connected && !actions && <p role="status" className="text-sm">{t('Checking permissions and conditions…', '正在检查权限和前置条件…')}</p>}
        {connected && actions?.ok && !actions.response?.suggestions?.length && <p className="text-sm text-muted-foreground">{t('No published Actions for this object.', '这个对象没有已发布的动作。')}</p>}
        {connected && actions && !actions.ok && <p role="alert" className="text-sm text-destructive">{actions.message ?? t('Action availability could not be checked.', '无法检查动作可用性。')}</p>}
        {actions?.response?.suggestions?.map(item => (
          <div key={item.actionType.apiName} className="space-y-1 rounded-lg border border-border p-2.5">
            <Button variant="ghost" size="sm" className="max-w-full" disabled={item.status === 'BLOCKED'} onClick={() => setAction(item)}>
              <Play size={13} /> <span className="truncate">{displayName(item.actionType.apiName)}</span>
            </Button>
            <p className="break-words px-2 text-xs text-muted-foreground">{item.status === 'READY'
              ? t('Ready to review', '可预检') : item.status === 'INPUT_REQUIRED'
                ? t('Needs input', '需要填写') : item.message ?? t('Blocked', '前置条件未通过')}</p>
          </div>
        ))}
        {action && actions?.response?.ontology && <ActionForm request={request} key={action.actionType.apiName} action={action}
          ontology={actions.response.ontology} chinese={chinese}
          onApplied={id => { setReceipt(id); setAction(undefined); setRevision(n => n + 1); onApplied() }} />}
      </section>
      <section className="space-y-2">
        <h4 className="text-sm font-semibold">{t('Relationships', '业务关系')}</h4>
        {related.map(({ label, node: neighbor }) => neighbor && (
          <button key={`${label}-${neighbor.iri}`} type="button" onClick={() => onSelect(neighbor.iri)}
            className="flex w-full items-start gap-1.5 rounded-md border border-border p-2 text-left text-sm hover:bg-muted">
            <ArrowDownRight size={14} className="mt-0.5 shrink-0 text-muted-foreground" />
            <span className="min-w-0 break-words"><span className="block text-xs text-muted-foreground">{label}</span>{neighbor.label}</span>
          </button>
        ))}
        {node.type && <Button variant="outline" size="sm" onClick={onFollow}>{t('Explore neighbors', '查看相邻对象')}</Button>}
      </section>
      {details?.fields?.some(field => field.kind === 'literal') && <section className="space-y-2">
        <h4 className="text-sm font-semibold">{t('Properties', '属性')}</h4>
        <dl className="space-y-2">{details.fields.filter(field => field.kind === 'literal').map(field => (
          <div key={`${field.iri}-${field.value}`} className="text-sm">
            <dt className="text-xs text-muted-foreground">{field.label}</dt>
            <dd className="break-words">{field.value}</dd>
          </div>
        ))}</dl>
      </section>}
    </div>
  )
}

function ActionForm({ request, action, ontology, chinese, onApplied }: {
  request: Request
  action: Suggestion; ontology: string; chinese: boolean; onApplied: (id: string) => void
}): React.JSX.Element {
  const [values, setValues] = useState<Record<string, Value>>(action.parameters)
  const [review, setReview] = useState<Result>()
  const [confirmOpen, setConfirmOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  const [feedback, setFeedback] = useState('')
  const nativeDialogs = window.dyontop?.nativeDialogs !== false
  const t = (en: string, zh: string): string => chinese ? zh : en

  async function executeApply(confirmed?: boolean): Promise<void> {
    if (!review?.reviewId) return
    setBusy(true)
    const result = await request('apply', confirmed ? { reviewId: review.reviewId, confirmed: true } : { reviewId: review.reviewId })
    setBusy(false)
    setConfirmOpen(false)
    if (result.ok && result.executionId) onApplied(result.executionId)
    else if (!result.canceled) setFeedback(result.message ?? result.response?.message ?? result.validationCode ?? t('Action failed to finish.', '动作未执行完成。'))
  }

  function change(name: string, value: Value): void {
    setReview(undefined)
    setFeedback('')
    setValues(current => ({ ...current, [name]: value }))
  }

  return (
    <form className="space-y-2 rounded-lg border border-border bg-muted/45 p-3" onSubmit={async event => {
      event.preventDefault()
      setBusy(true)
      setFeedback('')
      setReview(await request('preflight', {
        ontology, action: action.actionType.apiName,
        parameters: Object.fromEntries(Object.entries(values).filter(([, value]) => value !== ''))
      }))
      setBusy(false)
    }}>
      <h5 className="text-sm font-semibold">{displayName(action.actionType.apiName)}</h5>
      {action.actionType.parameters.filter(parameter => parameter.name !== action.actionType.targetParameter).map(parameter => (
        <label key={parameter.name} className="block space-y-1 text-xs">
          {displayName(parameter.name)}{parameter.required ? ' *' : ''}
          {parameter.datatype.endsWith('#boolean')
            ? <select className="block w-full rounded-md border border-border bg-card px-2 py-1.5 text-sm" required={parameter.required} value={String(values[parameter.name] ?? '')} onChange={event => change(parameter.name, event.target.value === '' ? '' : event.target.value === 'true')}>
              <option value="">{t('Choose…', '请选择…')}</option><option value="true">{t('Yes', '是')}</option><option value="false">{t('No', '否')}</option>
            </select>
            : <Input required={parameter.required} value={String(values[parameter.name] ?? '')} onChange={event => change(parameter.name, event.target.value)} />}
        </label>
      ))}
      <Button type="submit" variant="outline" size="sm" disabled={busy}>{t('Review Action', '预检动作')}</Button>
      {review && <p role="status" className={`break-words text-xs ${review.ok ? 'text-emerald-600 dark:text-emerald-300' : 'text-destructive'}`}>{review.ok
        ? `${t('Checks passed', '预检通过')}${review.reviewedVersion ? ` · ${t('object version', '对象版本')} ${review.reviewedVersion}` : ''}`
        : review.message ?? review.response?.message ?? review.validationCode ?? t('Checks failed', '预检未通过')}</p>}
      {review?.ok && <Button type="button" size="sm" disabled={busy} onClick={() => {
        if (nativeDialogs) {
          void executeApply()
        } else {
          setConfirmOpen(true)
        }
      }}>{t('Apply Action', '执行动作')}</Button>}
      {feedback && <p role="alert" className="break-words text-xs text-destructive">{feedback}</p>}
      <Dialog open={confirmOpen} onOpenChange={setConfirmOpen}>
        <DialogContent className="sm:max-w-md">
          <DialogHeader>
            <DialogTitle>{t('Apply the reviewed Action?', '确认执行已预检的动作？')}</DialogTitle>
            <DialogDescription>
              {`${review?.reviewAction ?? action.actionType.apiName} · ${review?.reviewOntology ?? ontology}`}
              {review?.reviewEndpoint ? `\n${review.reviewEndpoint}` : ''}
              {review?.reviewedVersion ? `\n${t('Reviewed object version', '已预检对象版本')}: ${review.reviewedVersion}` : ''}
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button type="button" variant="outline" disabled={busy} onClick={() => setConfirmOpen(false)}>{t('Cancel', '取消')}</Button>
            <Button type="button" disabled={busy} onClick={() => void executeApply(true)}>{t('Confirm Apply Action', '确认执行')}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </form>
  )
}
