import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  Activity,
  ChevronDown,
  ChevronRight,
  Database,
  EyeOff,
  FileSpreadsheet,
  FileText,
  KeyRound,
  Network,
  Plus,
  RefreshCw,
  RotateCcw,
  Send,
  ShieldAlert,
  Sparkles,
  Trash2
} from 'lucide-react'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from '@/components/ui/collapsible'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue
} from '@/components/ui/select'
import { Switch } from '@/components/ui/switch'
import { JdbcConnectionForm, type JdbcFormValue } from '../common/JdbcConnectionForm'
import { ProjectFilePicker } from '../common/ProjectFilePicker'
import type { Request } from '../OntologyWorkspace'
import type { WorkbenchContextCapsule } from '../context-bus/workbench-context-bus'

export type SourceCategory = 'vkg-jdbc' | 'structured-file' | 'kg-source' | 'unstructured-doc'
export type SecretRefKind = 'session' | 'env'

function slugifySourceId(input: string, fallback = 'source'): string {
  const cleaned = (input || '')
    .normalize('NFKD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9._-]+/g, '-')
    .replace(/^[-._]+|[-._]+$/g, '')
    .slice(0, 60)
  return cleaned || fallback
}

export type SourceSecretRef = {
  kind: SecretRefKind
  alias: string
}

export type DataSourceEntry = {
  id: string
  label: string
  category: SourceCategory
  adapter: string
  enabled: boolean
  autoDiscovered: boolean
  pushdownCapable: boolean
  origin: string
  status: string
  hasSessionSecret?: boolean
  config: Record<string, unknown>
  secretRef: SourceSecretRef | null
}

type SourceHealthResult = {
  ok: boolean
  status?: string
  latencyMs?: number
  summary?: string
  pushdownCapable?: boolean
  metrics?: Record<string, unknown>
  message?: string
}

type SourceCatalogResult = {
  ok: boolean
  sourceId?: string
  category?: SourceCategory
  adapter?: string
  pushdownCapable?: boolean
  summary?: string
  items?: Record<string, unknown>[]
  metrics?: Record<string, unknown>
  message?: string
}

type SourceSampleResult = {
  ok: boolean
  sourceId?: string
  category?: SourceCategory
  columns?: string[]
  rows?: unknown[][]
  totalRows?: number
  truncated?: boolean
  quality?: Record<string, unknown>[]
  message?: string
}

const CATEGORIES: readonly {
  id: 'all' | SourceCategory
  en: string
  zh: string
}[] = [
  { id: 'all', en: 'All Sources', zh: '全部' },
  { id: 'vkg-jdbc', en: 'VKG Relational', zh: 'VKG 关系虚拟源' },
  { id: 'structured-file', en: 'Structured Files (DuckDB)', zh: '结构化文件 (DuckDB)' },
  { id: 'kg-source', en: 'KG Sources', zh: 'KG 图谱源' },
  { id: 'unstructured-doc', en: 'Document Corpus', zh: '非结构化文档集' }
]

const ADAPTER_OPTIONS: Record<SourceCategory, readonly { value: string; en: string; zh: string }[]> = {
  'vkg-jdbc': [{ value: 'jdbc', en: 'JDBC Relational Database', zh: 'JDBC 关系数据库' }],
  'structured-file': [{ value: 'duckdb-file', en: 'DuckDB CSV / Parquet / JSON', zh: 'DuckDB CSV / Parquet / JSON' }],
  'kg-source': [
    { value: 'rdf-file', en: 'Local RDF / Turtle / OWL', zh: '本地 RDF / Turtle / OWL' },
    { value: 'sparql-http', en: 'Remote SPARQL Endpoint', zh: '远端 SPARQL 端点' },
    { value: 'neo4j-http', en: 'Neo4j Query API', zh: 'Neo4j Query API' }
  ],
  'unstructured-doc': [{ value: 'document-text', en: 'PDF / DOCX / Markdown / TXT', zh: 'PDF / DOCX / Markdown / TXT' }]
}

function categoryIcon(category: SourceCategory): React.ComponentType<{ size?: number; className?: string }> {
  if (category === 'vkg-jdbc') return Database
  if (category === 'structured-file') return FileSpreadsheet
  if (category === 'kg-source') return Network
  return FileText
}

function categoryLabel(category: SourceCategory, chinese: boolean): string {
  const found = CATEGORIES.find((item) => item.id === category)
  return found ? (chinese ? found.zh : found.en) : category
}

function formatStatValue(val: unknown): string {
  if (val === null || val === undefined || val === '') return '—'
  if (typeof val === 'number') {
    if (!Number.isFinite(val)) return '—'
    return Number.isInteger(val) ? String(val) : val.toFixed(2)
  }
  return String(val)
}

function cellText(val: unknown): string {
  if (val === null || val === undefined) return 'NULL'
  if (typeof val === 'object') return JSON.stringify(val)
  return String(val)
}

function parseNullPercent(item: Record<string, unknown>): number {
  const raw = item.null_percentage ?? item.nullPercentage ?? 0
  const n = typeof raw === 'number' ? raw : Number.parseFloat(String(raw))
  if (!Number.isFinite(n)) return 0
  return Math.max(0, Math.min(100, n))
}

function summarizeSourceForCapsule(
  source: DataSourceEntry,
  health?: SourceHealthResult,
  catalog?: SourceCatalogResult,
  sample?: SourceSampleResult
): Record<string, unknown> {
  const out: Record<string, unknown> = {}
  if (source.config.path) out.path = String(source.config.path)
  if (source.config.jdbcUrl) out.jdbcUrl = String(source.config.jdbcUrl)
  if (source.config.endpointUrl) out.endpointUrl = String(source.config.endpointUrl)
  if (source.config.endpoint) out.endpointUrl = String(source.config.endpoint)
  out.pushdownCapable = source.pushdownCapable
  if (health) {
    out.healthStatus = health.status ?? (health.ok ? 'healthy' : 'error')
    if (health.latencyMs !== undefined) out.latencyMs = health.latencyMs
  }
  if (catalog?.ok) {
    if (catalog.summary) out.catalogSummary = catalog.summary
    if (catalog.metrics) out.metrics = catalog.metrics
    if (catalog.items && catalog.items.length > 0) {
      out.itemNames = catalog.items
        .slice(0, 12)
        .map((item) => String(item.columnName ?? item.column ?? item.name ?? item.table ?? item.iri ?? item.location ?? item.anchor ?? ''))
        .filter(Boolean)
    }
  }
  if (sample?.ok) {
    out.totalRows = sample.totalRows
    if (sample.columns && sample.columns.length > 0) {
      out.columns = sample.columns.slice(0, 16)
    }
  }
  return out
}

export function DataSourcesPanel({
  projectId,
  projectName,
  request,
  chinese,
  onSendCapsule,
  onCountChanged
}: {
  projectId: string
  projectName: string
  request: Request
  chinese: boolean
  onSendCapsule: (capsule: WorkbenchContextCapsule, instruction: string) => Promise<void>
  onCountChanged?: (count: number) => void
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const [sources, setSources] = useState<DataSourceEntry[]>([])
  const [ignoredPaths, setIgnoredPaths] = useState<string[]>([])
  const [ignoredOpen, setIgnoredOpen] = useState(false)
  const [counts, setCounts] = useState<Record<SourceCategory, number>>({
    'vkg-jdbc': 0,
    'structured-file': 0,
    'kg-source': 0,
    'unstructured-doc': 0
  })
  const [manifestExists, setManifestExists] = useState(false)
  const [revision, setRevision] = useState('')
  const [filter, setFilter] = useState<'all' | SourceCategory>('all')
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [selectedTable, setSelectedTable] = useState('')
  const [loading, setLoading] = useState(false)
  const [profiling, setProfiling] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [healthById, setHealthById] = useState<Record<string, SourceHealthResult>>({})
  const [catalogById, setCatalogById] = useState<Record<string, SourceCatalogResult>>({})
  const [sampleById, setSampleById] = useState<Record<string, SourceSampleResult>>({})
  const [editorOpen, setEditorOpen] = useState(false)
  const [editingOriginalId, setEditingOriginalId] = useState<string | null>(null)
  const [formId, setFormId] = useState('')
  const [formLabel, setFormLabel] = useState('')
  const [formCategory, setFormCategory] = useState<SourceCategory>('structured-file')
  const [formAdapter, setFormAdapter] = useState('duckdb-file')
  const [formPath, setFormPath] = useState('')
  const [formJdbcUrl, setFormJdbcUrl] = useState('')
  const [formJdbcDriver, setFormJdbcDriver] = useState('')
  const [formEndpoint, setFormEndpoint] = useState('')
  const [formUsername, setFormUsername] = useState('')
  const [formSecretKind, setFormSecretKind] = useState<SecretRefKind>('session')
  const [formSecretAlias, setFormSecretAlias] = useState('')
  const [formSessionSecret, setFormSessionSecret] = useState('')
  const [formIdManual, setFormIdManual] = useState(false)
  const [formAdvancedOpen, setFormAdvancedOpen] = useState(false)
  const [saving, setSaving] = useState(false)
  const [formError, setFormError] = useState('')
  const panelRef = useRef<HTMLDivElement | null>(null)
  const [isWidePane, setIsWidePane] = useState(false)

  useEffect(() => {
    const el = panelRef.current
    if (!el) return
    const update = (): void => {
      setIsWidePane(el.getBoundingClientRect().width >= 700)
    }
    update()
    if (typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(update)
    observer.observe(el)
    return () => observer.disconnect()
  }, [])

  const loadSources = useCallback(async () => {
    setLoading(true)
    setError('')
    try {
      const res = (await request('sources-list' as never)) as unknown as {
        ok: boolean
        manifestExists?: boolean
        revision?: string
        ignoredPaths?: string[]
        counts?: Record<SourceCategory, number>
        sources?: DataSourceEntry[]
        message?: string
      }
      if (!res.ok) {
        setError(res.message ?? t('Could not list data sources.', '无法读取数据源清单。'))
        return
      }
      const nextSources = res.sources ?? []
      setSources(nextSources)
      setIgnoredPaths(res.ignoredPaths ?? [])
      setManifestExists(Boolean(res.manifestExists))
      setRevision(res.revision ?? '')
      if (res.counts) {
        setCounts(res.counts)
      }
      onCountChanged?.(nextSources.length)
      setSelectedId((prev) =>
        prev && nextSources.some((item) => item.id === prev) ? prev : (nextSources[0]?.id ?? null)
      )
    } finally {
      setLoading(false)
    }
  }, [onCountChanged, request, t])

  useEffect(() => {
    void loadSources()
  }, [loadSources])

  const filteredSources = useMemo(
    () => (filter === 'all' ? sources : sources.filter((item) => item.category === filter)),
    [filter, sources]
  )

  const selected = useMemo(
    () => filteredSources.find((item) => item.id === selectedId) ?? filteredSources[0] ?? null,
    [filteredSources, selectedId]
  )

  const selectedHealth = selected ? healthById[selected.id] : undefined
  const selectedCatalog = selected ? catalogById[selected.id] : undefined
  const selectedSample = selected ? sampleById[selected.id] : undefined

  async function runProfile(source: DataSourceEntry, tableOverride?: string): Promise<void> {
    setProfiling(true)
    setError('')
    setNotice('')
    try {
      const targetTable = tableOverride ?? selectedTable
      const probeRes = (await request('source-probe' as never, { sourceId: source.id })) as unknown as SourceHealthResult
      setHealthById((prev) => ({ ...prev, [source.id]: probeRes }))

      const catalogRes = (await request('source-catalog' as never, { sourceId: source.id })) as unknown as SourceCatalogResult
      setCatalogById((prev) => ({ ...prev, [source.id]: catalogRes }))

      let sampleTable = targetTable
      if (!sampleTable && source.category === 'vkg-jdbc' && catalogRes.items?.length) {
        const firstTable = catalogRes.items[0]?.name ?? catalogRes.items[0]?.table
        if (typeof firstTable === 'string') {
          sampleTable = firstTable
          setSelectedTable(firstTable)
        }
      }
      const sampleRes = (await request('source-sample' as never, {
        sourceId: source.id,
        limit: 25,
        ...(sampleTable ? { table: sampleTable } : {})
      })) as unknown as SourceSampleResult
      setSampleById((prev) => ({ ...prev, [source.id]: sampleRes }))
      if (!probeRes.ok && probeRes.message) {
        setError(probeRes.message)
      } else if (!catalogRes.ok && catalogRes.message) {
        setError(catalogRes.message)
      } else {
        setNotice(
          t(
            `Profile completed for ${source.label}.`,
            `已完成「${source.label}」的探活与质量剖析。`
          )
        )
      }
    } finally {
      setProfiling(false)
    }
  }

  function openAddDialog(): void {
    setEditingOriginalId(null)
    setFormId('')
    setFormLabel('')
    setFormCategory('structured-file')
    setFormAdapter('duckdb-file')
    setFormPath('')
    setFormJdbcUrl('')
    setFormJdbcDriver('')
    setFormEndpoint('')
    setFormUsername('')
    setFormSecretKind('session')
    setFormSecretAlias('')
    setFormSessionSecret('')
    setFormIdManual(false)
    setFormAdvancedOpen(false)
    setFormError('')
    setEditorOpen(true)
  }

  function openEditDialog(source: DataSourceEntry): void {
    const isAuto = source.autoDiscovered
    setEditingOriginalId(isAuto ? null : source.id)
    const derivedAutoId = isAuto
      ? slugifySourceId(String(source.config.path ?? source.label).replace(/\.[^.]+$/, ''), 'data-source')
      : source.id
    setFormId(derivedAutoId)
    setFormLabel(source.label)
    setFormCategory(source.category)
    setFormAdapter(source.adapter)
    setFormPath(String(source.config.path ?? ''))
    setFormJdbcUrl(String(source.config.jdbcUrl ?? ''))
    setFormJdbcDriver(String(source.config.driver ?? ''))
    setFormEndpoint(String(source.config.endpointUrl ?? source.config.endpoint ?? ''))
    setFormUsername(String(source.config.username ?? ''))
    const safeKind: SecretRefKind = source.secretRef?.kind === 'env' ? 'env' : 'session'
    setFormSecretKind(safeKind)
    setFormSecretAlias(source.secretRef?.alias ?? '')
    setFormSessionSecret('')
    setFormIdManual(!isAuto)
    setFormAdvancedOpen(false)
    setFormError('')
    setEditorOpen(true)
  }

  async function saveManifestState(
    nextSources: DataSourceEntry[],
    nextIgnored: string[],
    successMsg?: string
  ): Promise<boolean> {
    const manifestSources = nextSources
      .filter((item) => !item.autoDiscovered)
      .map((item) => ({
        id: item.id,
        label: item.label,
        category: item.category,
        adapter: item.adapter,
        enabled: item.enabled !== false,
        status: item.status,
        config: item.config,
        secretRef: item.secretRef
      }))
    const res = (await request('sources-save' as never, {
      revision,
      manifest: { schemaVersion: 1, sources: manifestSources, ignoredPaths: nextIgnored }
    })) as unknown as {
      ok: boolean
      revision?: string
      ignoredPaths?: string[]
      sources?: DataSourceEntry[]
      counts?: Record<SourceCategory, number>
      manifestExists?: boolean
      message?: string
    }
    if (!res.ok) {
      setError(res.message ?? t('Could not update dyontop-sources.json.', '更新 dyontop-sources.json 失败。'))
      return false
    }
    setSources(res.sources ?? [])
    setIgnoredPaths(res.ignoredPaths ?? nextIgnored)
    setRevision(res.revision ?? '')
    setManifestExists(Boolean(res.manifestExists))
    if (res.counts) setCounts(res.counts)
    onCountChanged?.((res.sources ?? []).length)
    if (successMsg) setNotice(successMsg)
    return true
  }

  async function toggleSourceEnabled(source: DataSourceEntry, enabled: boolean): Promise<void> {
    if (source.autoDiscovered) {
      const rel = String(source.config.path ?? '').trim()
      if (!enabled && rel) {
        await muteAutoDiscovered(rel)
      }
      return
    }
    const nextList = sources.map((item) => (item.id === source.id ? { ...item, enabled } : item))
    await saveManifestState(
      nextList,
      ignoredPaths,
      enabled ? t(`Enabled ${source.label}.`, `已启用「${source.label}」。`) : t(`Disabled ${source.label}.`, `已停用「${source.label}」。`)
    )
  }

  async function muteAutoDiscovered(relPath: string): Promise<void> {
    if (!relPath) return
    const nextIgnored = [...new Set([...ignoredPaths, relPath])].sort()
    await saveManifestState(
      sources,
      nextIgnored,
      t(`Ignored auto-discovered file: ${relPath}`, `已忽略自动发现文件：${relPath}`)
    )
  }

  async function unmuteIgnoredPath(relPath: string): Promise<void> {
    const nextIgnored = ignoredPaths.filter((p) => p !== relPath)
    await saveManifestState(
      sources,
      nextIgnored,
      t(`Restored auto-discovered file: ${relPath}`, `已恢复自动发现文件：${relPath}`)
    )
  }

  async function saveSourceForm(event: React.FormEvent): Promise<void> {
    event.preventDefault()
    setFormError('')
    setSaving(true)
    try {
      const config: Record<string, unknown> = {}
      if (formAdapter === 'duckdb-file' || formAdapter === 'rdf-file' || formAdapter === 'document-text') {
        if (!formPath.trim()) {
          setFormError(t('Enter a project-relative file path.', '请填写项目内相对文件路径。'))
          return
        }
        config.path = formPath.trim()
      } else if (formAdapter === 'jdbc') {
        if (!formJdbcUrl.trim()) {
          setFormError(t('Enter a JDBC URL.', '请填写 JDBC 连接串。'))
          return
        }
        config.jdbcUrl = formJdbcUrl.trim()
        if (formJdbcDriver.trim()) config.driver = formJdbcDriver.trim()
        if (formUsername.trim()) config.username = formUsername.trim()
      } else {
        if (!formEndpoint.trim()) {
          setFormError(t('Enter an HTTP/HTTPS endpoint URL.', '请填写端点地址。'))
          return
        }
        config.endpointUrl = formEndpoint.trim()
        if (formUsername.trim()) config.username = formUsername.trim()
      }

      const effectiveId = formId.trim() || slugifySourceId(formLabel || formPath || formJdbcUrl, 'source')
      const trimmedAlias = formSecretAlias.trim() || (formSessionSecret ? effectiveId : '')
      const secretRef = trimmedAlias ? { kind: formSecretKind, alias: trimmedAlias } : null
      const entry = {
        id: effectiveId,
        label: formLabel.trim() || effectiveId,
        category: formCategory,
        adapter: formAdapter,
        enabled: true,
        status: 'untested',
        config,
        secretRef
      }

      const existingManifest = sources
        .filter((item) => !item.autoDiscovered && item.id !== editingOriginalId && item.id !== entry.id)
        .map((item) => ({
          id: item.id,
          label: item.label,
          category: item.category,
          adapter: item.adapter,
          enabled: item.enabled,
          status: item.status,
          config: item.config,
          secretRef: item.secretRef
        }))

      const res = (await request('sources-save' as never, {
        revision,
        manifest: { schemaVersion: 1, sources: [...existingManifest, entry], ignoredPaths }
      })) as unknown as {
        ok: boolean
        revision?: string
        ignoredPaths?: string[]
        sources?: DataSourceEntry[]
        counts?: Record<SourceCategory, number>
        manifestExists?: boolean
        message?: string
      }
      if (!res.ok) {
        setFormError(res.message ?? t('Could not save data source.', '保存数据源失败。'))
        return
      }

      if (trimmedAlias && formSecretKind === 'session' && formSessionSecret) {
        const secretRes = (await request('source-secret' as never, {
          alias: trimmedAlias,
          secret: formSessionSecret
        })) as unknown as { ok: boolean; message?: string }
        if (!secretRes.ok) {
          setFormError(secretRes.message ?? t('Source saved, but session secret failed.', '数据源已保存，但会话凭据写入失败。'))
          return
        }
      }

      setSources(res.sources ?? [])
      setIgnoredPaths(res.ignoredPaths ?? ignoredPaths)
      setManifestExists(Boolean(res.manifestExists))
      setRevision(res.revision ?? '')
      if (res.counts) setCounts(res.counts)
      onCountChanged?.((res.sources ?? []).length)
      setSelectedId(entry.id)
      setFormSessionSecret('')
      setEditorOpen(false)
      setNotice(
        t(
          'Saved to dyontop-sources.json (without plaintext credentials).',
          '已写入 dyontop-sources.json（未存储任何明文凭据）。'
        )
      )
    } finally {
      setSaving(false)
    }
  }

  async function removeManifestSource(source: DataSourceEntry): Promise<void> {
    if (source.autoDiscovered) return
    const remaining = sources
      .filter((item) => !item.autoDiscovered && item.id !== source.id)
      .map((item) => ({
        id: item.id,
        label: item.label,
        category: item.category,
        adapter: item.adapter,
        enabled: item.enabled,
        status: item.status,
        config: item.config,
        secretRef: item.secretRef
      }))
    const res = (await request('sources-save' as never, {
      revision,
      manifest: { schemaVersion: 1, sources: remaining, ignoredPaths }
    })) as unknown as {
      ok: boolean
      revision?: string
      ignoredPaths?: string[]
      sources?: DataSourceEntry[]
      counts?: Record<SourceCategory, number>
      manifestExists?: boolean
      message?: string
    }
    if (!res.ok) {
      setError(res.message ?? t('Could not remove data source.', '移除数据源失败。'))
      return
    }
    setSources(res.sources ?? [])
    setIgnoredPaths(res.ignoredPaths ?? ignoredPaths)
    setRevision(res.revision ?? '')
    setManifestExists(Boolean(res.manifestExists))
    if (res.counts) setCounts(res.counts)
    onCountChanged?.((res.sources ?? []).length)
  }

  async function sendSourceAgentAction(
    action: 'structure' | 'mapping' | 'risk',
    source: DataSourceEntry
  ): Promise<void> {
    const capsule: WorkbenchContextCapsule = {
      projectId,
      projectName,
      module: 'sources',
      kind: selectedCatalog?.ok ? 'profile' : 'source',
      sourceId: source.id,
      label: source.label,
      category: source.category,
      adapter: source.adapter,
      ...(selectedTable ? { table: selectedTable } : {}),
      summary: summarizeSourceForCapsule(source, selectedHealth, selectedCatalog, selectedSample)
    }
    const instruction =
      action === 'structure'
        ? t(
            'Explain the schema structure, column completeness, cardinality, and key data quality findings for this source. Call workspace_source_catalog or workspace_source_sample (falling back to workspace_sources_list if sourceId changes) for additional detail.',
            '请解读该数据源的结构、字段完整度、基数分布与关键质量特征。如需补充细节，请调用 workspace_source_catalog 或 workspace_source_sample（若 sourceId 变更，先调用 workspace_sources_list）。'
          )
        : action === 'mapping'
          ? t(
              'First call workspace_ontology_inspect(view="mappings") and workspace_source_catalog, then stage an OBDA mapping and OWL 2 QL alignment draft via workspace_ontology_propose(ops[], save-as: plain draft label). Do not publish or execute writes.',
              '请先调用 workspace_ontology_inspect(view="mappings") 与 workspace_source_catalog，再调用 workspace_ontology_propose（传入 ops[] 与纯草稿标签 save-as）暂存 OBDA 映射与 OWL 2 QL 类/属性对齐草稿，不要直接发布或写入。'
            )
          : t(
              'Call workspace_source_catalog, workspace_source_sample, and workspace_pipeline_inspect (if a pipeline references this source) to audit primary key uniqueness gaps, null-percentage hazards, type mismatches, and cross-source join risks.',
              '请调用 workspace_source_catalog 与 workspace_source_sample（如已接入管道则一并调用 workspace_pipeline_inspect），排查主键唯一性隐患、高空值率字段、类型不一致以及跨源连接风险，并输出治理建议。'
            )
    await onSendCapsule(capsule, instruction)
  }

  return (
    <div ref={panelRef} data-data-sources-panel="" className="flex min-h-0 flex-1 flex-col overflow-hidden">
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-border px-4 py-2.5">
        <div className="flex flex-wrap items-center gap-1.5" role="group" aria-label={t('Source categories', '数据源分类')}>
          {CATEGORIES.map(({ id, en, zh }) => {
            const count = id === 'all' ? sources.length : (counts[id] ?? 0)
            const active = filter === id
            return (
              <button
                key={id}
                type="button"
                data-source-filter={id}
                aria-pressed={active}
                onClick={() => setFilter(id)}
                className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 text-xs font-medium transition-colors ${
                  active
                    ? 'border-primary bg-primary text-primary-foreground'
                    : 'border-border bg-card text-foreground hover:bg-accent'
                }`}
              >
                <span>{t(en, zh)}</span>
                <span className={`tabular-nums text-[10px] ${active ? 'opacity-90' : 'text-muted-foreground'}`}>
                  {count}
                </span>
              </button>
            )
          })}
        </div>
        <div className="flex items-center gap-1.5">
          <Button type="button" size="sm" variant="outline" disabled={loading} onClick={() => void loadSources()}>
            <RefreshCw size={14} className={loading ? 'animate-spin' : undefined} />
            {t('Refresh', '刷新')}
          </Button>
          <Button type="button" size="sm" onClick={openAddDialog}>
            <Plus size={14} />
            {t('Add Data Source', '新增数据源')}
          </Button>
        </div>
      </div>

      {(error || notice) && (
        <div className="border-b border-border px-4 py-2 text-xs">
          {error ? (
            <p role="alert" className="text-destructive">
              {error}
            </p>
          ) : (
            <p role="status" className="text-muted-foreground">
              {notice}
            </p>
          )}
        </div>
      )}

      <div
        className={`grid min-h-0 flex-1 ${
          isWidePane
            ? 'grid-cols-[208px_minmax(0,1fr)] overflow-hidden'
            : 'grid-cols-1 overflow-y-auto'
        }`}
      >
        <aside
          className={`min-w-0 space-y-2 border-border bg-card/40 p-3 ${
            isWidePane
              ? 'overflow-y-auto border-r'
              : 'max-h-60 overflow-y-auto border-b'
          }`}
        >
          <div className="flex items-center justify-between px-1 text-[11px] text-muted-foreground">
            <span>dyontop-sources.json</span>
            <span>{manifestExists ? t('Active', '已启用') : t('Auto-discovery', '自动发现')}</span>
          </div>
          {filteredSources.length === 0 ? (
            <p className="rounded-lg border border-dashed border-border p-4 text-center text-xs text-muted-foreground">
              {t('No sources in this category yet.', '当前分类下暂无数据源。')}
            </p>
          ) : (
            <ul className="space-y-1.5" role="list">
              {filteredSources.map((src) => {
                const Icon = categoryIcon(src.category)
                const isSelected = selected?.id === src.id
                const health = healthById[src.id]
                return (
                  <li key={src.id}>
                    <button
                      type="button"
                      data-source-item={src.id}
                      onClick={() => {
                        setSelectedId(src.id)
                        setSelectedTable('')
                      }}
                      className={`w-full rounded-lg border p-2.5 text-left transition-colors ${
                        isSelected
                          ? 'border-primary/60 bg-accent/60'
                          : 'border-border bg-card hover:bg-accent/40'
                      }`}
                    >
                      <div className="flex items-start gap-2">
                        <Icon size={15} className="mt-0.5 shrink-0 text-muted-foreground" />
                        <div className="min-w-0 flex-1">
                          <div className="flex items-center justify-between gap-1.5">
                            <span className="truncate text-xs font-semibold text-foreground">
                              {src.label}
                            </span>
                            {health ? (
                              <span
                                className={`shrink-0 rounded px-1.5 py-0.5 text-[10px] font-medium ${
                                  health.ok
                                    ? 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300'
                                    : 'bg-destructive/15 text-destructive'
                                }`}
                              >
                                {health.ok ? `${health.latencyMs ?? 0}ms` : t('Error', '异常')}
                              </span>
                            ) : null}
                          </div>
                          <p className="mt-0.5 truncate font-mono text-[10px] text-muted-foreground">
                            {String(src.config.path ?? src.config.jdbcUrl ?? src.config.endpointUrl ?? src.config.endpoint ?? src.adapter)}
                          </p>
                          <div className="mt-1.5 flex flex-wrap gap-1">
                            <span className="rounded bg-muted px-1.5 py-0.5 text-[10px] text-muted-foreground">
                              {src.adapter}
                            </span>
                            {src.pushdownCapable && (
                              <span className="rounded bg-sky-500/15 px-1.5 py-0.5 text-[10px] text-sky-700 dark:text-sky-300">
                                {t('SQL Pushdown', 'SQL 下推')}
                              </span>
                            )}
                            <span className="rounded bg-muted px-1.5 py-0.5 text-[10px] text-muted-foreground">
                              {src.autoDiscovered ? t('Discovered', '自动发现') : t('Registered', '已登记')}
                            </span>
                          </div>
                        </div>
                      </div>
                    </button>
                  </li>
                )
              })}
            </ul>
          )}
          {ignoredPaths.length > 0 && (
            <Collapsible open={ignoredOpen} onOpenChange={setIgnoredOpen} className="mt-2 border-t border-border pt-2">
              <CollapsibleTrigger asChild>
                <button
                  type="button"
                  className="flex w-full items-center gap-1 px-1 text-[11px] text-muted-foreground hover:text-foreground"
                >
                  {ignoredOpen ? <ChevronDown className="size-3" /> : <ChevronRight className="size-3" />}
                  {t(`Ignored files (${ignoredPaths.length})`, `已忽略文件 (${ignoredPaths.length})`)}
                </button>
              </CollapsibleTrigger>
              <CollapsibleContent className="mt-1.5 space-y-1">
                {ignoredPaths.map((rel) => (
                  <div key={rel} className="flex items-center justify-between gap-1 rounded border bg-muted/30 px-2 py-1 text-[10px]">
                    <span className="truncate font-mono text-muted-foreground" title={rel}>{rel}</span>
                    <button
                      type="button"
                      className="shrink-0 text-primary hover:underline"
                      onClick={() => void unmuteIgnoredPath(rel)}
                      title={t('Restore auto-discovered file', '恢复显示该文件')}
                    >
                      <RotateCcw className="size-3" />
                    </button>
                  </div>
                ))}
              </CollapsibleContent>
            </Collapsible>
          )}
        </aside>

        <section className="min-w-0 space-y-4 overflow-y-auto p-3">
          {selected ? (
            <>
              <header className="flex flex-wrap items-start justify-between gap-3 rounded-xl border border-border bg-card p-4">
                <div className="min-w-0 space-y-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <h3 className="break-words text-base font-semibold">{selected.label}</h3>
                    <span className="rounded-md border border-border bg-muted/50 px-2 py-0.5 text-[11px] font-medium">
                      {categoryLabel(selected.category, chinese)}
                    </span>
                  </div>
                  <p className="break-all font-mono text-xs text-muted-foreground">
                    id: {selected.id} · adapter: {selected.adapter}
                    {selected.config.path ? ` · ${String(selected.config.path)}` : ''}
                    {selected.config.jdbcUrl ? ` · ${String(selected.config.jdbcUrl)}` : ''}
                    {selected.config.endpointUrl || selected.config.endpoint ? ` · ${String(selected.config.endpointUrl ?? selected.config.endpoint)}` : ''}
                  </p>
                  <div className="flex flex-wrap items-center gap-2 pt-1 text-[11px] text-muted-foreground">
                    {selected.secretRef ? (
                      <span className="inline-flex items-center gap-1 rounded bg-muted px-1.5 py-0.5">
                        <KeyRound size={11} />
                        {selected.secretRef.kind}:{selected.secretRef.alias}
                        {selected.hasSessionSecret ? ` (${t('in session', '会话已载入')})` : ''}
                      </span>
                    ) : (
                      <span>{t('No secretRef bound', '未绑定凭据引用')}</span>
                    )}
                    {selectedHealth?.summary ? <span>· {selectedHealth.summary}</span> : null}
                  </div>
                </div>
                <div className="flex flex-wrap items-center gap-2">
                  {!selected.autoDiscovered && (
                    <label className="flex items-center gap-1.5 text-[11px] text-muted-foreground">
                      <Switch
                        checked={selected.enabled !== false}
                        onCheckedChange={(checked) => void toggleSourceEnabled(selected, checked)}
                      />
                      {selected.enabled !== false ? t('Enabled', '已启用') : t('Disabled', '已停用')}
                    </label>
                  )}
                  <Button
                    type="button"
                    size="sm"
                    data-source-probe-button=""
                    disabled={profiling}
                    onClick={() => void runProfile(selected)}
                  >
                    <Activity size={14} className={profiling ? 'animate-pulse' : undefined} />
                    {profiling ? t('Profiling…', '正在剖析…') : t('Probe & Profile', '探活与质量剖析')}
                  </Button>
                  <Button type="button" size="sm" variant="outline" onClick={() => openEditDialog(selected)}>
                    {selected.autoDiscovered ? t('Register', '纳入清单') : t('Edit', '编辑')}
                  </Button>
                  {selected.autoDiscovered && Boolean(selected.config.path) && (
                    <Button
                      type="button"
                      size="sm"
                      variant="ghost"
                      title={t('Ignore auto-discovered file', '忽略此自动发现文件')}
                      onClick={() => void muteAutoDiscovered(String(selected.config.path))}
                    >
                      <EyeOff size={14} />
                    </Button>
                  )}
                  {!selected.autoDiscovered && (
                    <Button
                      type="button"
                      size="sm"
                      variant="ghost"
                      aria-label={t('Remove source', '移除数据源')}
                      onClick={() => void removeManifestSource(selected)}
                    >
                      <Trash2 size={14} />
                    </Button>
                  )}
                </div>
              </header>

              <div className="flex flex-wrap items-center gap-2 rounded-xl border border-border bg-muted/30 p-3">
                <span className="mr-1 inline-flex items-center gap-1 text-xs font-medium text-muted-foreground">
                  <Sparkles size={13} />
                  {t('AI Co-pilot Actions:', 'AI 协同分析：')}
                </span>
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  data-source-agent-action="structure"
                  onClick={() => void sendSourceAgentAction('structure', selected)}
                >
                  <Send size={13} />
                  {t('Ask Agent: Structure & Quality', '让 Agent 解读结构与质量')}
                </Button>
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  data-source-agent-action="mapping"
                  onClick={() => void sendSourceAgentAction('mapping', selected)}
                >
                  <Network size={13} />
                  {t('Ask Agent: Draft Virtual Mapping', '让 Agent 设计虚拟映射草稿')}
                </Button>
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  data-source-agent-action="risk"
                  onClick={() => void sendSourceAgentAction('risk', selected)}
                >
                  <ShieldAlert size={13} />
                  {t('Ask Agent: Audit Keys & Join Risks', '让 Agent 排查主键与连接风险')}
                </Button>
              </div>

              {selected.category === 'structured-file' && (selectedCatalog?.ok || selectedSample?.ok) && (
                <div data-duckdb-profile-panel="" className="space-y-4">
                  <div className="rounded-xl border border-border bg-card p-4">
                    <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
                      <h4 className="text-sm font-semibold">
                        {t('DuckDB SUMMARIZE Quality Profile', 'DuckDB SUMMARIZE 质量剖析')}
                      </h4>
                      <span className="rounded bg-muted px-2 py-0.5 font-mono text-xs tabular-nums">
                        {t('Rows', '总行数')}: {String(selectedSample?.totalRows ?? selectedCatalog?.metrics?.rowCount ?? selectedCatalog?.metrics?.totalRows ?? '—')}
                      </span>
                    </div>
                    {selectedCatalog?.items && selectedCatalog.items.length > 0 ? (
                      <>
                        <div className="mb-4 grid gap-2 sm:grid-cols-2">
                          {selectedCatalog.items.map((col, idx) => {
                            const nullPct = parseNullPercent(col)
                            const completePct = Math.max(0, Math.min(100, 100 - nullPct))
                            const colName = String(col.columnName ?? col.column ?? col.column_name ?? col.name ?? `col_${idx}`)
                            return (
                              <div key={colName} className="space-y-1 rounded-lg border border-border bg-muted/25 p-2.5">
                                <div className="flex items-center justify-between gap-2 text-xs">
                                  <span className="truncate font-mono font-medium">{colName}</span>
                                  <span className="shrink-0 tabular-nums text-[11px] text-muted-foreground">
                                    {completePct.toFixed(1)}% {t('complete', '非空')}
                                  </span>
                                </div>
                                <div className="h-1.5 overflow-hidden rounded-full bg-muted">
                                  <div
                                    className={`h-full rounded-full ${
                                      completePct >= 95
                                        ? 'bg-emerald-500'
                                        : completePct >= 75
                                          ? 'bg-amber-500'
                                          : 'bg-destructive'
                                    }`}
                                    style={{ width: `${completePct}%` }}
                                  />
                                </div>
                              </div>
                            )
                          })}
                        </div>
                        <div className="overflow-x-auto rounded-lg border border-border">
                          <table className="w-full table-fixed text-left text-[11px]">
                            <thead className="bg-muted/70 text-[10px] text-muted-foreground">
                              <tr>
                                <th className="w-[18%] truncate px-1.5 py-1.5 font-medium">{t('Column', '列名')}</th>
                                <th className="w-[14%] truncate px-1.5 py-1.5 font-medium">{t('Type', '类型')}</th>
                                <th className="w-[9%] whitespace-nowrap px-1.5 py-1.5 font-medium">null %</th>
                                <th className="w-[16%] whitespace-nowrap px-1.5 py-1.5 font-medium">approx_unique</th>
                                <th className="w-[13%] truncate px-1.5 py-1.5 font-medium">min</th>
                                <th className="w-[13%] truncate px-1.5 py-1.5 font-medium">max</th>
                                <th className="w-[9%] truncate px-1.5 py-1.5 font-medium">avg</th>
                                <th className="w-[8%] truncate px-1.5 py-1.5 font-medium">q50</th>
                              </tr>
                            </thead>
                            <tbody>
                              {selectedCatalog.items.map((col, idx) => {
                                const colName = formatStatValue(col.columnName ?? col.column ?? col.column_name)
                                const colType = formatStatValue(col.columnType ?? col.type ?? col.column_type)
                                const minVal = formatStatValue(col.min)
                                const maxVal = formatStatValue(col.max)
                                const avgVal = formatStatValue(col.avg)
                                const q50Val = formatStatValue(col.q50)
                                return (
                                  <tr key={idx} className="border-t border-border/70 hover:bg-muted/40">
                                    <td className="truncate px-1.5 py-1.5 font-mono font-medium" title={colName}>{colName}</td>
                                    <td className="truncate px-1.5 py-1.5 font-mono text-muted-foreground" title={colType}>{colType}</td>
                                    <td className="whitespace-nowrap px-1.5 py-1.5 tabular-nums">{formatStatValue(col.nullPercentage ?? col.null_percentage)}%</td>
                                    <td className="whitespace-nowrap px-1.5 py-1.5 tabular-nums">{formatStatValue(col.approxUnique ?? col.approx_unique)}</td>
                                    <td className="truncate px-1.5 py-1.5 font-mono" title={minVal}>{minVal}</td>
                                    <td className="truncate px-1.5 py-1.5 font-mono" title={maxVal}>{maxVal}</td>
                                    <td className="truncate px-1.5 py-1.5 tabular-nums" title={avgVal}>{avgVal}</td>
                                    <td className="truncate px-1.5 py-1.5 tabular-nums" title={q50Val}>{q50Val}</td>
                                  </tr>
                                )
                              })}
                            </tbody>
                          </table>
                        </div>
                      </>
                    ) : null}
                  </div>
                  {selectedSample?.columns && selectedSample.columns.length > 0 && (
                    <SampleRowsTable columns={selectedSample.columns} rows={selectedSample.rows ?? []} chinese={chinese} />
                  )}
                </div>
              )}

              {selected.category === 'vkg-jdbc' && (selectedCatalog?.ok || selectedSample?.ok) && (
                <div className="space-y-4">
                  <div className="rounded-xl border border-border bg-card p-4">
                    <h4 className="mb-3 text-sm font-semibold">{t('Relational Tables, PK & FK', '关系表结构与主外键元数据')}</h4>
                    <div className="space-y-2.5">
                      {(selectedCatalog?.items ?? []).map((table, idx) => {
                        const tableName = String(table.name ?? table.table ?? `table_${idx}`)
                        const pks = Array.isArray(table.primaryKey)
                          ? table.primaryKey.map(String)
                          : Array.isArray(table.primaryKeys)
                            ? table.primaryKeys.map(String)
                            : []
                        const fks = Array.isArray(table.foreignKeys) ? table.foreignKeys : []
                        const cols = Array.isArray(table.columns) ? (table.columns as Record<string, unknown>[]) : []
                        return (
                          <div key={tableName} className="rounded-lg border border-border p-3">
                            <div className="flex flex-wrap items-center justify-between gap-2">
                              <span className="font-mono text-xs font-semibold">{tableName}</span>
                              <div className="flex items-center gap-1.5">
                                {pks.length > 0 && (
                                  <span className="rounded bg-amber-500/15 px-1.5 py-0.5 font-mono text-[10px] text-amber-700 dark:text-amber-300">
                                    PK: {pks.join(', ')}
                                  </span>
                                )}
                                {fks.length > 0 && (
                                  <span className="rounded bg-violet-500/15 px-1.5 py-0.5 font-mono text-[10px] text-violet-700 dark:text-violet-300">
                                    FK: {fks.length}
                                  </span>
                                )}
                                <Button
                                  type="button"
                                  size="sm"
                                  variant="ghost"
                                  onClick={() => {
                                    setSelectedTable(tableName)
                                    void runProfile(selected, tableName)
                                  }}
                                >
                                  {t('Sample', '采样')}
                                </Button>
                              </div>
                            </div>
                            {cols.length > 0 && (
                              <div className="mt-2 flex flex-wrap gap-1">
                                {cols.map((col, cIdx) => (
                                  <span key={cIdx} className="rounded bg-muted px-1.5 py-0.5 font-mono text-[10px]">
                                    {String(col.name ?? '')}:{String(col.typeName ?? col.type ?? '')}
                                  </span>
                                ))}
                              </div>
                            )}
                          </div>
                        )
                      })}
                    </div>
                  </div>
                  {selectedSample?.columns && selectedSample.columns.length > 0 && (
                    <SampleRowsTable columns={selectedSample.columns} rows={selectedSample.rows ?? []} chinese={chinese} />
                  )}
                </div>
              )}

              {selected.category === 'kg-source' && (selectedCatalog?.ok || selectedSample?.ok) && (
                <div className="space-y-4">
                  <div className="rounded-xl border border-border bg-card p-4">
                    <h4 className="mb-2 text-sm font-semibold">{t('Knowledge Graph Summary', '知识图谱摘要')}</h4>
                    <p className="mb-3 text-xs text-muted-foreground">{selectedCatalog?.summary}</p>
                    <div className="grid gap-2 sm:grid-cols-2">
                      {(selectedCatalog?.items ?? []).map((item, idx) => (
                        <div key={idx} className="flex items-center justify-between gap-2 rounded-lg border border-border bg-muted/25 px-3 py-2 text-xs">
                          <span className="truncate font-mono">{String(item.entryType ?? item.kind ?? item.type ?? 'term')}: {String(item.prefix ? `${item.prefix} → ` : '')}{String(item.iri ?? item.name ?? '')}</span>
                          <span className="shrink-0 tabular-nums text-muted-foreground">{item.count !== undefined ? formatStatValue(item.count) : ''}</span>
                        </div>
                      ))}
                    </div>
                  </div>
                  {selectedSample?.columns && selectedSample.columns.length > 0 && (
                    <SampleRowsTable columns={selectedSample.columns} rows={selectedSample.rows ?? []} chinese={chinese} />
                  )}
                </div>
              )}

              {selected.category === 'unstructured-doc' && (selectedCatalog?.ok || selectedSample?.ok) && (
                <div className="space-y-4">
                  <div className="rounded-xl border border-border bg-card p-4">
                    <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
                      <h4 className="text-sm font-semibold">{t('Document Corpus Anchors', '文档语料定位锚点')}</h4>
                      {selectedCatalog?.metrics?.sha256 ? (
                        <span className="max-w-64 truncate rounded bg-muted px-2 py-0.5 font-mono text-[10px]">
                          sha256: {String(selectedCatalog.metrics.sha256)}
                        </span>
                      ) : null}
                    </div>
                    <p className="mb-3 text-xs text-muted-foreground">{selectedCatalog?.summary}</p>
                    <div className="space-y-2">
                      {(selectedCatalog?.items ?? []).map((anchor, idx) => (
                        <div key={idx} className="rounded-lg border border-border bg-muted/25 p-2.5 text-xs">
                          <div className="mb-1 flex items-center justify-between gap-2">
                            <span className="font-mono font-medium">{String(anchor.location ?? anchor.anchor ?? anchor.section ?? `#${idx + 1}`)}</span>
                            <span className="text-[10px] text-muted-foreground">{anchor.chars !== undefined ? `${anchor.chars} chars` : String(anchor.kind ?? '')}</span>
                          </div>
                          <p className="break-words text-muted-foreground">{String(anchor.excerpt ?? anchor.text ?? '')}</p>
                        </div>
                      ))}
                    </div>
                  </div>
                </div>
              )}

              {!selectedHealth && !selectedCatalog && !profiling && (
                <div className="rounded-xl border border-dashed border-border p-8 text-center text-sm text-muted-foreground">
                  {t(
                    'Click "Probe & Profile" to inspect connectivity, schema metadata, DuckDB SUMMARIZE statistics, or document anchors.',
                    '点击「探活与质量剖析」以检查连通性、表结构、DuckDB SUMMARIZE 质量统计或文档定位锚点。'
                  )}
                </div>
              )}
            </>
          ) : (
            <div className="rounded-xl border border-dashed border-border p-8 text-center text-sm text-muted-foreground">
              {t('Select a source on the left or register a new source.', '从左侧选择数据源，或登记一个新的数据源。')}
            </div>
          )}
        </section>
      </div>

      <Dialog open={editorOpen} onOpenChange={setEditorOpen}>
        <DialogContent className="sm:max-w-lg">
          <DialogHeader>
            <DialogTitle>{editingOriginalId ? t('Edit Data Source', '编辑数据源') : t('Register Data Source', '登记数据源')}</DialogTitle>
            <DialogDescription>
              {t(
                'dyontop-sources.json stores declarative metadata and symbolic secretRef aliases only. Session secrets remain in memory and are never written to Git.',
                'dyontop-sources.json 仅保存声明式元数据与符号化 secretRef 别名。会话凭据仅保留在内存中，不会写入项目文件或 Git。'
              )}
            </DialogDescription>
          </DialogHeader>
          <form className="space-y-3" onSubmit={(event) => void saveSourceForm(event)}>
            <label className="block space-y-1 text-xs">
              {t('Display label', '显示名称')}
              <Input
                required
                value={formLabel}
                onChange={(e) => {
                  const val = e.target.value
                  setFormLabel(val)
                  if (!formIdManual) {
                    setFormId(slugifySourceId(val, 'data-source'))
                  }
                }}
                placeholder={t('Pump telemetry CSV', '泵站遥测 CSV')}
              />
            </label>
            <div className="grid gap-3 sm:grid-cols-2">
              <label className="block space-y-1 text-xs">
                {t('Category', '数据源分类')}
                <Select
                  value={formCategory}
                  onValueChange={(value) => {
                    const nextCat = value as SourceCategory
                    setFormCategory(nextCat)
                    setFormAdapter(ADAPTER_OPTIONS[nextCat][0].value)
                  }}
                >
                  <SelectTrigger aria-label={t('Category', '数据源分类')}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    {CATEGORIES.filter((c) => c.id !== 'all').map((c) => (
                      <SelectItem key={c.id} value={c.id}>{t(c.en, c.zh)}</SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              </label>
              <label className="block space-y-1 text-xs">
                {t('Adapter', '适配器')}
                <Select value={formAdapter} onValueChange={setFormAdapter}>
                  <SelectTrigger aria-label={t('Adapter', '适配器')}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    {ADAPTER_OPTIONS[formCategory].map((opt) => (
                      <SelectItem key={opt.value} value={opt.value}>{t(opt.en, opt.zh)}</SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              </label>
            </div>
            {(formAdapter === 'duckdb-file' || formAdapter === 'rdf-file' || formAdapter === 'document-text') && (
              <div className="space-y-1 text-xs">
                <span className="font-medium">{t('Project file (pick or upload)', '项目文件（选择或上传）')}</span>
                <ProjectFilePicker
                  projectId={projectId}
                  request={request}
                  value={formPath}
                  chinese={chinese}
                  role={formAdapter === 'rdf-file' ? 'ontology' : 'documents'}
                  extensions={
                    formAdapter === 'duckdb-file'
                      ? ['.csv', '.tsv', '.parquet', '.json', '.jsonl', '.ndjson']
                      : formAdapter === 'rdf-file'
                        ? ['.ttl', '.owl', '.rdf', '.nt', '.nq', '.trig', '.jsonld']
                        : ['.pdf', '.docx', '.md', '.txt']
                  }
                  onChange={(rel) => setFormPath(rel)}
                  onUploaded={(meta) => {
                    if (!formLabel && meta.suggestedLabel) {
                      setFormLabel(meta.suggestedLabel)
                      if (!formIdManual) setFormId(slugifySourceId(meta.suggestedLabel, 'data-source'))
                    }
                  }}
                />
              </div>
            )}
            {formAdapter === 'jdbc' && (
              <JdbcConnectionForm
                projectId={projectId}
                request={request}
                chinese={chinese}
                secretAlias={formSecretAlias.trim() || formId.trim() || 'project-jdbc'}
                sourceIdForProbe={editingOriginalId || undefined}
                value={{
                  jdbcUrl: formJdbcUrl,
                  driver: formJdbcDriver,
                  username: formUsername,
                  extraProperties: {}
                } as JdbcFormValue}
                onChange={(next) => {
                  setFormJdbcUrl(next.jdbcUrl)
                  setFormJdbcDriver(next.driver)
                  setFormUsername(next.username)
                }}
              />
            )}
            {(formAdapter === 'sparql-http' || formAdapter === 'neo4j-http') && (
              <>
                <label className="block space-y-1 text-xs">
                  {t('Endpoint URL', '端点 URL')}
                  <Input required type="url" value={formEndpoint} onChange={(e) => setFormEndpoint(e.target.value)} placeholder="https://..." />
                </label>
                <label className="block space-y-1 text-xs">
                  {t('Username (optional)', '用户名（可选）')}
                  <Input value={formUsername} onChange={(e) => setFormUsername(e.target.value)} />
                </label>
              </>
            )}
            {formAdapter !== 'jdbc' && (formAdapter === 'sparql-http' || formAdapter === 'neo4j-http') && (
              <label className="block space-y-1 text-xs">
                {t('Session password / token (memory only)', '会话密码 / 令牌（仅内存保存）')}
                <Input
                  type="password"
                  autoComplete="off"
                  value={formSessionSecret}
                  onChange={(e) => setFormSessionSecret(e.target.value)}
                />
              </label>
            )}
            <Collapsible open={formAdvancedOpen} onOpenChange={setFormAdvancedOpen} className="border-t border-border pt-2">
              <CollapsibleTrigger asChild>
                <button
                  type="button"
                  className="flex items-center gap-1 text-[11px] font-medium text-muted-foreground hover:text-foreground"
                >
                  {formAdvancedOpen ? <ChevronDown className="size-3.5" /> : <ChevronRight className="size-3.5" />}
                  {t('Advanced ID & Credentials', '高级标识与凭据')}
                  <Badge variant="outline" className="ml-1 font-mono text-[10px]">
                    {formId || 'auto'}
                  </Badge>
                </button>
              </CollapsibleTrigger>
              <CollapsibleContent className="space-y-2.5 pt-2.5">
                <label className="block space-y-1 text-xs">
                  {t('Source ID (auto-derived)', '数据源 ID（自动生成）')}
                  <Input
                    value={formId}
                    onChange={(e) => {
                      setFormIdManual(true)
                      setFormId(e.target.value)
                    }}
                    placeholder="pump-telemetry"
                    className="font-mono text-xs"
                  />
                </label>
                <div className="grid gap-3 sm:grid-cols-2">
                  <label className="block space-y-1 text-xs">
                    {t('secretRef kind', '凭据引用类型')}
                    <Select value={formSecretKind} onValueChange={(v) => setFormSecretKind(v as SecretRefKind)}>
                      <SelectTrigger aria-label={t('secretRef kind', '凭据引用类型')}><SelectValue /></SelectTrigger>
                      <SelectContent>
                        <SelectItem value="session">{t('Session memory', '会话内存')}</SelectItem>
                        <SelectItem value="env">{t('Environment variable', '环境变量')}</SelectItem>
                      </SelectContent>
                    </Select>
                  </label>
                  <label className="block space-y-1 text-xs">
                    {t('secretRef alias (optional)', '凭据别名（可选）')}
                    <Input value={formSecretAlias} onChange={(e) => setFormSecretAlias(e.target.value)} placeholder="prod-db-pass" className="font-mono text-xs" />
                  </label>
                </div>
              </CollapsibleContent>
            </Collapsible>
            {formError && <p role="alert" className="text-xs text-destructive">{formError}</p>}
            <DialogFooter>
              <Button type="button" variant="outline" onClick={() => setEditorOpen(false)}>
                {t('Cancel', '取消')}
              </Button>
              <Button type="submit" disabled={saving}>
                {saving ? t('Saving…', '正在保存…') : t('Save Source', '保存数据源')}
              </Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
    </div>
  )
}

function SampleRowsTable({
  columns,
  rows,
  chinese
}: {
  columns: string[]
  rows: unknown[][]
  chinese: boolean
}): React.JSX.Element {
  return (
    <div className="rounded-xl border border-border bg-card p-4">
      <div className="mb-2 flex items-center justify-between">
        <h4 className="text-sm font-semibold">{chinese ? `样本预览（${rows.length} 行）` : `Sample Preview (${rows.length} rows)`}</h4>
      </div>
      <div className="max-h-72 overflow-auto rounded-lg border border-border">
        <table className="w-full text-left text-xs">
          <thead className="sticky top-0 bg-muted text-[11px] text-muted-foreground">
            <tr>
              {columns.map((col) => (
                <th key={col} className="whitespace-nowrap px-3 py-2 font-mono font-medium">
                  {col}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.map((row, rIdx) => (
              <tr key={rIdx} className="border-t border-border/70 hover:bg-muted/40">
                {row.map((cell, cIdx) => (
                  <td key={cIdx} className="max-w-60 truncate px-3 py-1.5 font-mono">
                    {cellText(cell)}
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  )
}
