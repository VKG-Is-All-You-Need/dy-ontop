import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  Background,
  Controls,
  Handle,
  MarkerType,
  Position,
  ReactFlow,
  applyEdgeChanges,
  applyNodeChanges,
  type Connection,
  type Edge,
  type EdgeChange,
  type Node,
  type NodeChange,
  type NodeProps
} from '@xyflow/react'
import '@xyflow/react/dist/style.css'
import {
  Bot,
  FileDiff,
  FolderOpen,
  LayoutGrid,
  Pencil,
  Play,
  Plus,
  Rocket,
  Save,
  Sparkles,
  Trash2
} from 'lucide-react'
import { Button } from '@/components/ui/button'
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
import { useDocumentDarkTheme } from '@/hooks/theme/use-document-dark-theme'
import { ProjectFilePicker } from '../common/ProjectFilePicker'
import { resolveNamespaceAndPrefix } from '../common/AutoIriInput'
import type { ColumnOption } from '../common/ColumnMultiSelectChips'
import type { Request, Result } from '../OntologyWorkspace'
import type { WorkbenchContextCapsule } from '../context-bus/workbench-context-bus'
import { PipelineDiffDrawer } from './PipelineDiffDrawer'
import { PipelineNodeInspector } from './PipelineNodeInspector'
import {
  PIPELINE_NODE_HEIGHT,
  PIPELINE_NODE_WIDTH,
  autoLayoutPipeline,
  isValidPipelineConnection,
  nodeKindLabel,
  trackLabel,
  type PipelineEdgeSpec,
  type PipelineNodeKind,
  type PipelineNodeSpec,
  type PipelineNodeStat,
  type PipelinePreviewPayload,
  type PipelineSpec,
  type PipelineSummary,
  type PipelineTrack
} from './pipeline-types'

type StageNodeData = {
  spec: PipelineNodeSpec
  stat?: PipelineNodeStat
  chinese: boolean
}

type StageFlowNode = Node<StageNodeData, 'stage'>

function kindAccent(kind: PipelineNodeKind, track: PipelineTrack): string {
  if (track === 'rdf-facts') {
    if (kind === 'human-review') return 'border-amber-500/50'
    if (kind === 'llm-extract') return 'border-indigo-500/50'
    return 'border-violet-500/50'
  }
  if (kind === 'ontology-output') return 'border-emerald-500/50'
  if (kind === 'rule-transform') return 'border-sky-500/50'
  return 'border-border'
}

function PipelineStageNode({ data, selected }: NodeProps<StageFlowNode>): React.JSX.Element {
  const { spec, stat, chinese } = data
  const isSql = spec.track === 'sql-relation'
  const handleClass = isSql ? '!bg-sky-500 !border-background' : '!bg-violet-500 !border-background'
  const errors = stat?.errorCount ?? 0
  const primary = stat?.primaryCount ?? 0
  const filtered = stat?.filteredCount ?? 0
  const orig = stat?.originalCount ?? 0

  return (
    <div
      data-pipeline-node={spec.id}
      className={`relative flex h-full flex-col justify-between rounded-lg border bg-card px-2.5 py-2 text-card-foreground shadow-sm transition-shadow ${
        kindAccent(spec.kind, spec.track)
      } ${selected ? 'ring-2 ring-primary/50' : ''}`}
    >
      {spec.kind !== 'source' ? (
        <Handle
          id={spec.track}
          type="target"
          position={Position.Left}
          className={`!h-2.5 !w-2.5 !border-2 ${handleClass}`}
        />
      ) : null}

      <div className="flex items-center justify-between gap-1.5">
        <span className="truncate rounded bg-muted px-1.5 py-0.5 text-[9px] font-medium text-muted-foreground">
          {nodeKindLabel(spec.kind, chinese)}
        </span>
        <span
          className={`shrink-0 rounded px-1.5 py-0.5 text-[9px] font-medium ${
            isSql
              ? 'bg-sky-500/12 text-sky-700 dark:text-sky-300'
              : 'bg-violet-500/12 text-violet-700 dark:text-violet-300'
          }`}
        >
          {trackLabel(spec.track, chinese)}
        </span>
      </div>

      <div className="truncate text-xs font-semibold leading-tight" title={spec.label}>
        {spec.label}
      </div>

      <div className="flex items-center gap-1.5 text-[10px] tabular-nums text-muted-foreground">
        {stat ? (
          <>
            {primary > 0 ? <span className="text-emerald-700 dark:text-emerald-300">P:{primary}</span> : null}
            {errors > 0 ? <span className="font-semibold text-destructive">E:{errors}</span> : null}
            {filtered > 0 ? <span>F:{filtered}</span> : null}
            {primary === 0 && errors === 0 && filtered === 0 && orig > 0 ? <span>O:{orig}</span> : null}
            {primary === 0 && errors === 0 && filtered === 0 && orig === 0 ? <span>—</span> : null}
          </>
        ) : (
          <span className="truncate font-mono text-[9px]">{spec.id}</span>
        )}
      </div>

      {spec.kind !== 'ontology-output' ? (
        <Handle
          id={spec.track}
          type="source"
          position={Position.Right}
          className={`!h-2.5 !w-2.5 !border-2 ${handleClass}`}
        />
      ) : null}
    </div>
  )
}

const nodeTypes = { stage: PipelineStageNode }

export function PipelineBuilderPane({
  projectId,
  projectName,
  request,
  chinese,
  pipeline,
  pipelines,
  revision,
  synthesized,
  hasDraft,
  selectedNodeId,
  preview,
  busy,
  onSelectPipeline,
  onReloadPipelines,
  onSelectNode,
  onChangePipeline,
  onSavePipeline,
  onRunPreview,
  onMaterialize,
  onDraftAccepted,
  onSendCapsule,
  onImported
}: {
  projectId: string
  projectName: string
  request: Request
  chinese: boolean
  pipeline: PipelineSpec | null
  pipelines: PipelineSummary[]
  revision: string
  synthesized: boolean
  hasDraft: boolean
  selectedNodeId: string | null
  preview: PipelinePreviewPayload | null
  busy: boolean
  onSelectPipeline: (pipelineId: string) => void
  onReloadPipelines?: (nextPipelineId?: string) => void
  onSelectNode: (nodeId: string | null) => void
  onChangePipeline: (next: PipelineSpec) => void
  onSavePipeline: (overrideSpec?: PipelineSpec) => Promise<void>
  onRunPreview: (nodeIdOverride?: string) => Promise<void>
  onMaterialize: () => Promise<void>
  onDraftAccepted: (loaded: PipelineSpec, nextRevision: string) => void
  onSendCapsule: (capsule: WorkbenchContextCapsule, instruction: string) => Promise<void>
  onImported: (result: Result) => void
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const dark = useDocumentDarkTheme()
  const [inspectorOpen, setInspectorOpen] = useState(false)
  const [diffOpen, setDiffOpen] = useState(false)
  const [savedLensesText, setSavedLensesText] = useState('')
  const [draftOriginal, setDraftOriginal] = useState('')
  const [draftModified, setDraftModified] = useState('')
  const [draftRevision, setDraftRevision] = useState('')
  const [acceptingDraft, setAcceptingDraft] = useState(false)
  const [sources, setSources] = useState<{ id: string; label: string; category: string }[]>([])
  const [sourceColumnsById, setSourceColumnsById] = useState<Record<string, ColumnOption[]>>({})
  const [sourceTablesById, setSourceTablesById] = useState<Record<string, string[]>>({})
  const [vocabClasses, setVocabClasses] = useState<Array<{ iri: string; label: string }>>([])
  const [vocabProperties, setVocabProperties] = useState<Array<{ iri: string; label: string }>>([])
  const [primaryNs, setPrimaryNs] = useState('https://example.org/maintenance#')
  const [newPipeDialog, setNewPipeDialog] = useState(false)
  const [newPipeName, setNewPipeName] = useState('')
  const [renameDialog, setRenameDialog] = useState(false)
  const [renameValue, setRenameValue] = useState('')
  const [deleteDialog, setDeleteDialog] = useState(false)
  const [uploadedImportFile, setUploadedImportFile] = useState('')

  // Preserve direct "Choose source folder" ImportPanel dialog trigger for existing web smoke coverage.
  const [folderDialog, setFolderDialog] = useState(false)
  const [importDir, setImportDir] = useState('.')
  const [projectDirs, setProjectDirs] = useState<string[]>(['.'])
  const [importPreview, setImportPreview] = useState<Result | null>(null)
  const [importSources, setImportSources] = useState<Record<string, string>>({})
  const [importBusy, setImportBusy] = useState(false)
  const [importError, setImportError] = useState('')
  const [saveZipDialog, setSaveZipDialog] = useState(false)
  const [outputZipPath, setOutputZipPath] = useState('workspace.zip')
  const nativeDialogs = typeof window !== 'undefined' && window.dyontop?.nativeDialogs !== false

  useEffect(() => {
    let active = true
    void request('sources-list' as never).then((res) => {
      if (!active || !res.ok) return
      const list = ((res as unknown as { sources?: { id: string; label: string; category: string }[] }).sources) ?? []
      setSources(list)
    })
    void request('modeler-scene').then((res) => {
      if (!active || !res.ok) return
      const anyRes = res as unknown as {
        prefixes?: Record<string, string>
        nodes?: Array<{ iri: string; label?: string }>
        dataProperties?: Array<{ iri: string; label?: string }>
        objectProperties?: Array<{ iri: string; label?: string }>
      }
      if (anyRes.prefixes) setPrimaryNs(resolveNamespaceAndPrefix(anyRes.prefixes).namespace)
      if (Array.isArray(anyRes.nodes)) setVocabClasses(anyRes.nodes.map(n => ({ iri: n.iri, label: n.label || n.iri })))
      const props = [...(anyRes.dataProperties ?? []), ...(anyRes.objectProperties ?? [])]
      setVocabProperties(props.map(p => ({ iri: p.iri, label: p.label || p.iri })))
    })
    return () => {
      active = false
    }
  }, [request])

  // Lazy-probe catalog columns/tables when user opens inspector on a node bound to a source.
  const selectedNodeForSchema = pipeline?.nodes.find((n) => n.id === selectedNodeId) ?? null
  useEffect(() => {
    if (!inspectorOpen || !pipeline || !selectedNodeForSchema) return
    const srcIds = new Set<string>()
    const visit = (id: string, seen: Set<string>): void => {
      if (seen.has(id)) return
      seen.add(id)
      const n = pipeline.nodes.find(x => x.id === id)
      if (!n) return
      if (n.kind === 'source' && typeof n.config?.sourceId === 'string' && n.config.sourceId) {
        srcIds.add(n.config.sourceId)
      }
      for (const e of pipeline.edges) {
        if (e.target === id && e.track === 'sql-relation') visit(e.source, seen)
      }
    }
    visit(selectedNodeForSchema.id, new Set())
    for (const sId of srcIds) {
      if (sourceColumnsById[sId] || sourceTablesById[sId]) continue
      void request('source-catalog', { sourceId: sId }).then((res) => {
        if (!res.ok) return
        const anyRes = res as unknown as {
          category?: string
          items?: Record<string, unknown>[]
        }
        if (anyRes.category === 'vkg-jdbc') {
          const tables = (anyRes.items ?? [])
            .map(it => String(it.name ?? it.table ?? ''))
            .filter(Boolean)
          setSourceTablesById(prev => ({ ...prev, [sId]: tables }))
        } else {
          const cols = (anyRes.items ?? [])
            .map(it => ({
              name: String(it.columnName ?? it.column ?? it.column_name ?? it.name ?? ''),
              type: String(it.columnType ?? it.type ?? '')
            }))
            .filter(c => c.name)
          setSourceColumnsById(prev => ({ ...prev, [sId]: cols }))
        }
      })
    }
  }, [inspectorOpen, pipeline, request, selectedNodeForSchema, sourceColumnsById, sourceTablesById])

  const pipelineRef = useRef(pipeline)
  pipelineRef.current = pipeline

  const flowNodes: StageFlowNode[] = useMemo(() => {
    if (!pipeline) return []
    const fallbackLayout = autoLayoutPipeline(pipeline)
    return pipeline.nodes.map((spec) => {
      const pos = pipeline.layout[spec.id] ?? fallbackLayout[spec.id] ?? { x: 0, y: 0 }
      return {
        id: spec.id,
        type: 'stage',
        width: PIPELINE_NODE_WIDTH,
        height: PIPELINE_NODE_HEIGHT,
        position: pos,
        selected: selectedNodeId === spec.id,
        data: {
          spec,
          stat: preview?.nodeStats?.[spec.id],
          chinese
        }
      }
    })
  }, [chinese, pipeline, preview?.nodeStats, selectedNodeId])

  const flowEdges: Edge[] = useMemo(() => {
    if (!pipeline) return []
    return pipeline.edges.map((edge) => {
      const isSql = edge.track === 'sql-relation'
      return {
        id: edge.id,
        source: edge.source,
        target: edge.target,
        sourceHandle: edge.track,
        targetHandle: edge.track,
        type: 'smoothstep',
        animated: isSql && Boolean(preview?.ontopValidated),
        markerEnd: { type: MarkerType.ArrowClosed, width: 14, height: 14 },
        style: {
          stroke: isSql ? '#0ea5e9' : '#8b5cf6',
          strokeWidth: 1.75
        }
      }
    })
  }, [pipeline, preview?.ontopValidated])

  const onNodesChange = useCallback(
    (changes: NodeChange<StageFlowNode>[]) => {
      const cur = pipelineRef.current
      if (!cur) return
      const updated = applyNodeChanges(changes, flowNodes)
      let layoutChanged = false
      const nextLayout = { ...cur.layout }
      for (const n of updated) {
        const prev = cur.layout[n.id]
        if (!prev || Math.abs(prev.x - n.position.x) > 0.5 || Math.abs(prev.y - n.position.y) > 0.5) {
          nextLayout[n.id] = { x: Math.round(n.position.x), y: Math.round(n.position.y) }
          layoutChanged = true
        }
      }
      if (layoutChanged) {
        onChangePipeline({ ...cur, layout: nextLayout })
      }
    },
    [flowNodes, onChangePipeline]
  )

  const onEdgesChange = useCallback(
    (changes: EdgeChange[]) => {
      const cur = pipelineRef.current
      if (!cur) return
      const removedIds = new Set(
        changes.filter((c) => c.type === 'remove').map((c) => c.id)
      )
      if (removedIds.size > 0) {
        const nextEdges = cur.edges.filter((e) => !removedIds.has(e.id))
        onChangePipeline({ ...cur, edges: nextEdges })
      } else {
        applyEdgeChanges(changes, flowEdges)
      }
    },
    [flowEdges, onChangePipeline]
  )

  const onConnect = useCallback(
    (connection: Connection) => {
      const cur = pipelineRef.current
      if (!cur || !connection.source || !connection.target) return
      const src = cur.nodes.find((n) => n.id === connection.source)
      const tgt = cur.nodes.find((n) => n.id === connection.target)
      if (!isValidPipelineConnection(src, tgt) || !src) return
      if (cur.edges.some((e) => e.source === connection.source && e.target === connection.target)) return
      const edge: PipelineEdgeSpec = {
        id: `e_${Date.now().toString(36)}`,
        source: connection.source,
        target: connection.target,
        track: src.track
      }
      onChangePipeline({ ...cur, edges: [...cur.edges, edge] })
    },
    [onChangePipeline]
  )

  const addNode = (kind: PipelineNodeKind, track: PipelineTrack): void => {
    if (!pipeline) return
    const id = `${kind.replace('-', '_')}_${Math.random().toString(36).slice(2, 6)}`
    const config: Record<string, unknown> =
      kind === 'rule-transform'
        ? { operator: 'project-filter', addedColumns: [], hiddenColumns: [], filterExpression: '', keyColumns: [], nonNullColumns: [] }
        : kind === 'ontology-output'
          ? { track: track === 'sql-relation' ? 'vkg-lenses' : 'prov-facts', targetClassIri: 'https://example.org/maintenance/Equipment', iriTemplate: '' }
          : kind === 'source'
            ? { sourceId: sources.find((s) => (track === 'sql-relation' ? s.category === 'structured-file' || s.category === 'vkg-jdbc' : s.category === 'unstructured-doc'))?.id ?? '' }
            : {}
    const nextNode: PipelineNodeSpec = {
      id,
      kind,
      track,
      label: nodeKindLabel(kind, chinese),
      config
    }
    const next: PipelineSpec = {
      ...pipeline,
      nodes: [...pipeline.nodes, nextNode],
      layout: {
        ...pipeline.layout,
        [id]: { x: 120 + pipeline.nodes.length * 40, y: track === 'sql-relation' ? 40 : 170 }
      }
    }
    onChangePipeline(next)
    onSelectNode(id)
    setInspectorOpen(true)
  }

  const handleOpenDiff = async (): Promise<void> => {
    const lensesRes = await request('read-config-file', { role: 'lenses' })
    setSavedLensesText(lensesRes.ok ? (lensesRes.content ?? '') : '')
    if (pipeline) {
      const draftRes = (await request('pipeline-draft-read' as never, { pipelineId: pipeline.id })) as unknown as {
        ok: boolean
        hasDraft?: boolean
        originalContent?: string
        draftContent?: string
        draftRevision?: string
      }
      if (draftRes.ok && draftRes.hasDraft) {
        setDraftOriginal(draftRes.originalContent ?? '')
        setDraftModified(draftRes.draftContent ?? '')
        setDraftRevision(draftRes.draftRevision ?? '')
      } else {
        setDraftOriginal('')
        setDraftModified('')
        setDraftRevision('')
      }
    }
    setDiffOpen(true)
  }

  const handleAcceptDraft = async (): Promise<void> => {
    if (!pipeline) return
    setAcceptingDraft(true)
    try {
      const res = (await request('pipeline-draft-accept' as never, {
        pipelineId: pipeline.id,
        draftRevision,
        currentRevision: revision
      })) as unknown as { ok: boolean; pipeline?: PipelineSpec; revision?: string }
      if (res.ok && res.pipeline) {
        onDraftAccepted(res.pipeline, res.revision ?? '')
        setDiffOpen(false)
      }
    } finally {
      setAcceptingDraft(false)
    }
  }

  async function inspectImportFolder(selection?: Record<string, string>, chosenDir?: string): Promise<void> {
    if (!selection && !chosenDir && !nativeDialogs) {
      setImportError('')
      setImportDir('.')
      setUploadedImportFile('')
      setFolderDialog(true)
      const listing = await request('list-project-files')
      if (listing.ok && listing.directories) setProjectDirs(listing.directories)
      return
    }
    setImportBusy(true)
    setImportError('')
    const input = selection ? { sources: selection } : chosenDir ? { importDir: chosenDir } : undefined
    const result = await request('preview-import', input)
    setImportBusy(false)
    if (result.ok && !result.canceled) {
      setFolderDialog(false)
      setImportPreview(result)
      setImportSources(selection ?? {})
      const dirSlug = (chosenDir || importDir || 'workspace')
        .replace(/^\.\/?/, '')
        .replace(/[^A-Za-z0-9_-]+/g, '-')
        .replace(/^-|-$/g, '')
      setOutputZipPath(`${dirSlug || 'workspace'}.zip`)
    } else if (!result.ok) {
      setImportError(result.message ?? t('Could not read the source folder.', '无法读取资料目录。'))
    }
  }

  async function saveImportedZip(targetPath?: string): Promise<void> {
    setImportBusy(true)
    setImportError('')
    const result = await request('import-workspace', targetPath ? { sources: importSources, outputPath: targetPath } : { sources: importSources })
    setImportBusy(false)
    if (result.ok && !result.canceled) {
      setSaveZipDialog(false)
      onImported(result)
    } else if (!result.ok) {
      setImportError(result.message ?? t('Could not save the workspace.', '无法保存工作区。'))
    }
  }

  const selectedNode = pipeline?.nodes.find((n) => n.id === selectedNodeId) ?? null

  const computeNodeColumns = useCallback(
    (nodeId: string, seen = new Set<string>()): ColumnOption[] => {
      if (!pipeline || seen.has(nodeId)) return []
      seen.add(nodeId)
      const n = pipeline.nodes.find(x => x.id === nodeId)
      if (!n) return []
      const map = new Map<string, ColumnOption>()
      const addAll = (items: ColumnOption[]): void => {
        for (const it of items) {
          if (it.name && !map.has(it.name)) map.set(it.name, it)
        }
      }
      if (n.kind === 'source') {
        const sid = String(n.config?.sourceId ?? '')
        addAll(sourceColumnsById[sid] ?? [])
        if (preview?.columns) addAll(preview.columns.map(c => ({ name: c })))
        return [...map.values()]
      }
      for (const e of pipeline.edges) {
        if (e.target === nodeId && e.track === 'sql-relation') {
          addAll(computeNodeColumns(e.source, new Set(seen)))
        }
      }
      if (Array.isArray(n.config?.keptColumns) && (n.config.keptColumns as unknown[]).length > 0) {
        const kept = new Set((n.config.keptColumns as unknown[]).map(String))
        for (const k of [...map.keys()]) {
          if (!kept.has(k)) map.delete(k)
        }
      }
      if (typeof n.config?.newColumn === 'string' && n.config.newColumn.trim()) {
        map.set(n.config.newColumn.trim(), { name: n.config.newColumn.trim(), type: 'FLATTENED' })
      }
      if (Array.isArray(n.config?.addedColumns)) {
        for (const ac of n.config.addedColumns as Array<{ name?: string }>) {
          if (ac?.name) map.set(ac.name, { name: ac.name, type: 'COMPUTED' })
        }
      }
      if (Array.isArray(n.config?.alignedColumns)) {
        map.clear()
        for (const ac of n.config.alignedColumns as Array<{ name?: string; castType?: string }>) {
          if (ac?.name) map.set(ac.name, { name: ac.name, type: ac.castType || 'ALIGNED' })
        }
      }
      if (Array.isArray(n.config?.hiddenColumns)) {
        for (const h of n.config.hiddenColumns as unknown[]) map.delete(String(h))
      }
      return [...map.values()]
    },
    [pipeline, preview?.columns, sourceColumnsById]
  )

  const upstreamInputsForSelected = useMemo(() => {
    if (!pipeline || !selectedNode) return []
    return pipeline.edges
      .filter(e => e.target === selectedNode.id && e.track === 'sql-relation')
      .map(e => pipeline.nodes.find(n => n.id === e.source))
      .filter((n): n is PipelineNodeSpec => Boolean(n))
      .map(n => ({ id: n.id, label: n.label }))
  }, [pipeline, selectedNode])

  const branchColsByNodeId = useMemo(() => {
    const out: Record<string, ColumnOption[]> = {}
    for (const inp of upstreamInputsForSelected) {
      out[inp.id] = computeNodeColumns(inp.id)
    }
    return out
  }, [computeNodeColumns, upstreamInputsForSelected])

  const upstreamColsForSelected = useMemo(() => {
    if (!selectedNode) return []
    if (selectedNode.kind === 'source') {
      const sid = String(selectedNode.config?.sourceId ?? '')
      const base = sourceColumnsById[sid] ?? []
      if (base.length > 0) return base
    }
    const cols = computeNodeColumns(selectedNode.id)
    if (cols.length > 0) return cols
    return (preview?.columns ?? []).map(name => ({ name }))
  }, [computeNodeColumns, preview?.columns, selectedNode, sourceColumnsById])

  const handleCreatePipeline = async (): Promise<void> => {
    const label = newPipeName.trim()
    if (!label) return
    const slug = label
      .normalize('NFKD')
      .replace(/[\u0300-\u036f]/g, '')
      .toLowerCase()
      .replace(/[^a-z0-9_-]+/g, '-')
      .replace(/^-+|-+$/g, '')
      .slice(0, 48) || `pipeline-${Date.now().toString(36)}`
    const res = await request('pipeline-create', { pipelineId: slug, name: label })
    if (res.ok) {
      setNewPipeDialog(false)
      setNewPipeName('')
      onReloadPipelines?.(slug)
    }
  }

  const handleRenamePipeline = async (): Promise<void> => {
    if (!pipeline || !renameValue.trim()) return
    const res = await request('pipeline-rename', { pipelineId: pipeline.id, name: renameValue.trim() })
    if (res.ok) {
      setRenameDialog(false)
      onReloadPipelines?.(pipeline.id)
    }
  }

  const handleDeletePipeline = async (): Promise<void> => {
    if (!pipeline) return
    const res = await request('pipeline-delete', { pipelineId: pipeline.id })
    if (res.ok) {
      setDeleteDialog(false)
      onReloadPipelines?.(undefined)
    }
  }

  return (
    <div data-pipeline-builder="" className="flex shrink-0 flex-col border-b border-border bg-background">
      {/* Compact toolbar */}
      <div className="flex flex-wrap items-center gap-1.5 border-b border-border bg-card/60 px-3 py-1.5">
        {pipelines.length > 0 && pipeline ? (
          <div className="flex items-center gap-1">
            <Select value={pipeline.id} onValueChange={onSelectPipeline}>
              <SelectTrigger className="h-7 w-auto min-w-[13rem] max-w-[17rem] text-xs" aria-label={t('Select pipeline', '选择管道')}>
                <SelectValue />
              </SelectTrigger>
              <SelectContent>
                {pipelines.map((p) => (
                  <SelectItem key={p.id} value={p.id}>
                    {p.name}{p.synthesized ? (chinese ? '（引导）' : ' (starter)') : ''}
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
            <Button type="button" size="sm" variant="ghost" className="h-7 px-1.5" data-pipeline-create="" title={t('New Pipeline', '新建管道')} onClick={() => { setNewPipeName(''); setNewPipeDialog(true) }}>
              <Plus size={13} />
            </Button>
            <Button type="button" size="sm" variant="ghost" className="h-7 px-1.5" title={t('Rename Pipeline', '重命名管道')} onClick={() => { setRenameValue(pipeline.name); setRenameDialog(true) }}>
              <Pencil size={12} />
            </Button>
            {!synthesized ? (
              <Button type="button" size="sm" variant="ghost" className="h-7 px-1.5 text-destructive hover:text-destructive" title={t('Delete Pipeline', '删除管道')} onClick={() => setDeleteDialog(true)}>
                <Trash2 size={12} />
              </Button>
            ) : null}
          </div>
        ) : null}

        {synthesized ? (
          <span className="rounded border border-dashed border-border px-1.5 py-0.5 text-[10px] text-muted-foreground">
            {t('Starter', '引导草稿')}
          </span>
        ) : null}

        {hasDraft ? (
          <span className="rounded border border-amber-500/40 bg-amber-500/15 px-1.5 py-0.5 text-[10px] font-medium text-amber-700 dark:text-amber-300">
            {t('Draft pending', '有待审草稿')}
          </span>
        ) : null}

        <Select
          value=""
          onValueChange={(val) => {
            if (!val) return
            const [k, tr] = val.split(':') as [PipelineNodeKind, PipelineTrack]
            addNode(k, tr)
          }}
        >
          <SelectTrigger className="h-7 w-36 text-xs" aria-label={t('Add node', '添加节点')}>
            <Plus size={12} />
            <SelectValue placeholder={t('Add node', '添加节点')} />
          </SelectTrigger>
          <SelectContent>
            <SelectItem value="source:sql-relation">{t('Source (SQL)', '数据源 (SQL)')}</SelectItem>
            <SelectItem value="rule-transform:sql-relation">{t('Rule Lens (SQL)', '规则变换 (Lens)')}</SelectItem>
            <SelectItem value="ontology-output:sql-relation">{t('Output (VKG Lens)', '本体输出 (Lens)')}</SelectItem>
            <SelectItem value="source:rdf-facts">{t('Source (Doc/KG)', '数据源 (文档/KG)')}</SelectItem>
            <SelectItem value="llm-extract:rdf-facts">{t('Extract (Grounded)', '证据抽取节点')}</SelectItem>
            <SelectItem value="human-review:rdf-facts">{t('Review Gate', '人工审阅节点')}</SelectItem>
            <SelectItem value="ontology-output:rdf-facts">{t('Output (PROV-O)', '本体输出 (PROV-O)')}</SelectItem>
          </SelectContent>
        </Select>

        <Button
          type="button"
          size="sm"
          variant="ghost"
          className="h-7 px-2 text-xs"
          onClick={() => {
            if (!pipeline) return
            onChangePipeline({ ...pipeline, layout: autoLayoutPipeline(pipeline) })
          }}
          title={t('Auto-arrange with Dagre', '使用 Dagre 自动排布')}
        >
          <LayoutGrid size={13} />
          {t('Arrange', '排布')}
        </Button>

        <Button
          type="button"
          size="sm"
          variant="outline"
          className="h-7 px-2 text-xs"
          data-pipeline-save=""
          disabled={busy || !pipeline}
          onClick={() => void onSavePipeline()}
        >
          <Save size={12} />
          {t('Save', '保存')}
        </Button>

        <Button
          type="button"
          size="sm"
          className="h-7 px-2.5 text-xs"
          data-pipeline-run-preview=""
          disabled={busy || !pipeline}
          onClick={() => void onRunPreview()}
        >
          <Play size={12} />
          {busy ? t('Running…', '运行中…') : t('Run Preview', '运行预览')}
        </Button>

        <Button
          type="button"
          size="sm"
          variant="outline"
          className="h-7 px-2 text-xs"
          data-pipeline-open-diff=""
          disabled={!pipeline}
          onClick={() => void handleOpenDiff()}
        >
          <FileDiff size={12} />
          {t('Lenses & Diff', '透镜对比')}
        </Button>

        <Button
          type="button"
          size="sm"
          variant="outline"
          className="h-7 px-2 text-xs"
          data-pipeline-materialize=""
          disabled={busy || !pipeline}
          onClick={() => void onMaterialize()}
        >
          <Rocket size={12} />
          {t('Compile & Apply', '编译应用')}
        </Button>

        <div className="ml-auto flex flex-wrap items-center gap-1.5">
          <Button
            type="button"
            size="sm"
            variant="ghost"
            className="h-7 px-2 text-xs"
            data-pipeline-agent-plan=""
            onClick={() =>
              void onSendCapsule(
                {
                  projectId,
                  projectName,
                  module: 'pipeline',
                  kind: 'pipeline',
                  label: pipeline?.name ?? projectName,
                  summary: {
                    pipelineId: pipeline?.id,
                    nodeCount: pipeline?.nodes.length,
                    edgeCount: pipeline?.edges.length,
                    sourceCount: sources.length
                  }
                },
                t(
                  'First call workspace_sources_list, workspace_pipeline_list, and workspace_pipeline_inspect (to read the full spec). Then call workspace_pipeline_propose using upsertNodes/upsertEdges or full nodes/edges with save-as set to a bare slug (e.g. draft) or *.pipeline.draft.json without overwriting saved files.',
                  '请先调用 workspace_sources_list、workspace_pipeline_list 与 workspace_pipeline_inspect 读取完整 spec，再调用 workspace_pipeline_propose（使用 upsertNodes/upsertEdges 增量补丁或完整 nodes/edges，save-as 传纯草稿名如 draft 或 *.pipeline.draft.json）暂存草稿，不要直接覆盖已保存文件。'
                )
              )
            }
          >
            <Sparkles size={12} />
            {t('Agent: Plan Pipeline', '让 Agent 按需求编排管道')}
          </Button>
          <Button
            type="button"
            size="sm"
            variant="ghost"
            className="h-7 px-2 text-xs"
            data-pipeline-agent-boundary=""
            onClick={() =>
              void onSendCapsule(
                {
                  projectId,
                  projectName,
                  module: 'pipeline',
                  kind: 'pipeline',
                  label: pipeline?.name ?? projectName,
                  summary: {
                    pipelineId: pipeline?.id,
                    activeNodeId: selectedNodeId ?? undefined,
                    counts: preview?.counts
                  }
                },
                t(
                  'First call workspace_pipeline_inspect to review columns, rules, and SHACL bounds. Then design synthetic boundary rows (null keys, out-of-range numerics, duplicate keys, alert statuses) and optionally stage an Action rollback suite via workspace_function_action_propose(testSuite, save-as: plain draft label).',
                  '请先调用 workspace_pipeline_inspect 核对字段、规则与 SHACL 约束，再构造边界测试样本（含空主键、数值越界、重复键和异常状态行）；如需固化动作边界回归，可调用 workspace_function_action_propose（传入 testSuite 与纯草稿标签 save-as）。'
                )
              )
            }
          >
            <Bot size={12} />
            {t('Agent: Test Samples', '让 Agent 构造边界测试样本')}
          </Button>
          <Button
            type="button"
            size="sm"
            variant="outline"
            className="h-7 px-2 text-xs"
            disabled={importBusy}
            onClick={() => void inspectImportFolder()}
          >
            <FolderOpen size={12} />
            {t('Choose source folder', '选择资料文件夹')}
          </Button>
        </div>
      </div>

      {/* Inline import preview bar (preserves smoke-web.mjs folder import verification) */}
      {(importPreview || importError) ? (
        <div className="flex flex-wrap items-center gap-3 border-b border-border bg-muted/40 px-3 py-1.5 text-xs">
          {importError ? <span role="alert" className="text-destructive">{importError}</span> : null}
          {importPreview?.selected ? (
            <div className="flex flex-wrap items-center gap-2">
              {Object.entries(importPreview.selected).map(([role, value]) => (
                <span key={role} className="rounded border border-border bg-card px-1.5 py-0.5 text-[11px]">
                  <span className="mr-1 text-muted-foreground">{role}:</span>
                  <span>{Array.isArray(value) ? value.join(', ') : value}</span>
                </span>
              ))}
            </div>
          ) : null}
          {importPreview?.choose?.map(({ role, options }) => (
            <div key={role} className="flex items-center gap-1.5" data-pipeline-import-choose={role}>
              <span className="text-[11px] font-medium text-muted-foreground">{role}:</span>
              <Select
                value={importSources[role]}
                onValueChange={(value) => void inspectImportFolder({ ...importSources, [role]: value })}
                disabled={importBusy}
              >
                <SelectTrigger className="h-6 w-44 text-[11px]" aria-label={role}>
                  <SelectValue placeholder={t('Choose a file', '请选择文件')} />
                </SelectTrigger>
                <SelectContent>
                  {options.map((value) => (
                    <SelectItem key={value} value={value}>
                      {value}
                    </SelectItem>
                  ))}
                </SelectContent>
              </Select>
            </div>
          ))}
          {importPreview?.ready ? (
            <Button
              type="button"
              size="sm"
              className="ml-auto h-6 px-2 text-[11px]"
              disabled={importBusy}
              onClick={() => {
                if (nativeDialogs) void saveImportedZip()
                else setSaveZipDialog(true)
              }}
            >
              {t('Save and open workspace', '保存并打开工作区')}
            </Button>
          ) : null}
          <button
            type="button"
            onClick={() => { setImportPreview(null); setImportError('') }}
            className="text-[11px] text-muted-foreground hover:text-foreground"
          >
            {t('Dismiss', '关闭')}
          </button>
        </div>
      ) : null}

      {/* Upper canvas + optional node inspector */}
      <div className={`flex shrink-0 overflow-hidden ${inspectorOpen && selectedNode ? 'h-[380px] min-h-[340px]' : 'h-[200px] min-h-[180px]'}`}>
        <div className="relative h-full min-w-0 flex-1">
          {pipeline ? (
            <ReactFlow
              nodeTypes={nodeTypes}
              nodes={flowNodes}
              edges={flowEdges}
              onNodesChange={onNodesChange}
              onEdgesChange={onEdgesChange}
              onConnect={onConnect}
              isValidConnection={(conn) => {
                const src = pipeline.nodes.find((n) => n.id === conn.source)
                const tgt = pipeline.nodes.find((n) => n.id === conn.target)
                return isValidPipelineConnection(src, tgt)
              }}
              onNodeClick={(_ev, node) => {
                onSelectNode(node.id)
                setInspectorOpen(true)
              }}
              fitView
              fitViewOptions={{ maxZoom: 1.05, padding: 0.16 }}
              colorMode={dark ? 'dark' : 'light'}
              className="bg-muted/25"
            >
              <Background gap={16} size={1} color="var(--muted-foreground)" className="opacity-25" />
              <Controls showInteractive={false} position="bottom-left" />
            </ReactFlow>
          ) : (
            <p className="p-4 text-xs text-muted-foreground">
              {t('Loading pipeline definition…', '正在加载管道定义…')}
            </p>
          )}
          {preview?.ontopValidated ? (
            <span
              data-pipeline-ontop-badge="validated"
              className="pointer-events-none absolute right-2.5 top-2 rounded border border-emerald-500/40 bg-emerald-500/15 px-2 py-0.5 text-[10px] font-medium text-emerald-700 dark:text-emerald-300"
            >
              {t('Ontop Lenses verified', 'Ontop Lenses 已验证')}
            </span>
          ) : null}
        </div>

        {inspectorOpen && selectedNode && pipeline ? (
          <PipelineNodeInspector
            node={selectedNode}
            sources={sources}
            sourceTables={sourceTablesById[String(selectedNode.config?.sourceId ?? '')] ?? []}
            upstreamColumns={upstreamColsForSelected}
            upstreamInputs={upstreamInputsForSelected}
            branchColumnsByNodeId={branchColsByNodeId}
            vocabClasses={vocabClasses}
            vocabProperties={vocabProperties}
            primaryNamespace={primaryNs}
            chinese={chinese}
            onUpdateNode={(updated) => {
              onChangePipeline({
                ...pipeline,
                nodes: pipeline.nodes.map((n) => (n.id === updated.id ? updated : n))
              })
            }}
            onDeleteNode={(nodeId) => {
              onChangePipeline({
                ...pipeline,
                nodes: pipeline.nodes.filter((n) => n.id !== nodeId),
                edges: pipeline.edges.filter((e) => e.source !== nodeId && e.target !== nodeId)
              })
              onSelectNode(null)
              setInspectorOpen(false)
            }}
            onClose={() => setInspectorOpen(false)}
          />
        ) : null}
      </div>

      <PipelineDiffDrawer
        open={diffOpen}
        onOpenChange={setDiffOpen}
        chinese={chinese}
        pipelineId={pipeline?.id ?? 'starter-dual-track'}
        lensesText={preview?.lensesText ?? ''}
        obdaMapping={preview?.obdaMapping ?? ''}
        shapesTurtle={preview?.shapesTurtle ?? ''}
        savedLensesText={savedLensesText}
        hasDraft={Boolean(draftModified)}
        draftOriginalContent={draftOriginal}
        draftModifiedContent={draftModified}
        acceptingDraft={acceptingDraft}
        onAcceptDraft={handleAcceptDraft}
      />

      {/* Exact folder import dialog preserved for web smoke coverage */}
      <Dialog open={folderDialog} onOpenChange={setFolderDialog}>
        <DialogContent className="sm:max-w-md" onOpenAutoFocus={(event) => event.preventDefault()}>
          <DialogHeader>
            <DialogTitle>{t('Choose a source folder', '选择资料文件夹')}</DialogTitle>
            <DialogDescription>
              {t('Enter a project-relative directory or pick one below.', '输入项目内相对目录，或从下方列表选择。')}
            </DialogDescription>
          </DialogHeader>
          <form className="space-y-3" onSubmit={(event) => { event.preventDefault(); void inspectImportFolder(undefined, importDir) }}>
            <Input
              className="font-mono"
              value={importDir}
              onChange={(event) => setImportDir(event.target.value)}
              aria-label={t('Source folder path', '资料文件夹路径')}
              placeholder="."
              required
            />
            <div className="max-h-40 space-y-1 overflow-auto rounded-md border border-border p-1.5">
              {projectDirs.map((item) => (
                <button
                  key={item}
                  type="button"
                  onClick={() => setImportDir(item)}
                  className={`block w-full rounded px-2 py-1 text-left text-xs hover:bg-accent ${
                    importDir === item ? 'bg-accent font-medium' : ''
                  }`}
                >
                  {item}
                </button>
              ))}
            </div>
            <div className="space-y-1 border-t border-border pt-2">
              <span className="text-[11px] font-medium text-muted-foreground">
                {t('Or upload a file into the selected folder', '或直接上传文件到所选目录')}
              </span>
              <ProjectFilePicker
                projectId={projectId}
                request={request}
                value={uploadedImportFile}
                onChange={setUploadedImportFile}
                targetDir={importDir === '.' ? '' : importDir}
                chinese={chinese}
                allowManualPath={false}
                compact
                dataTestId="pipeline-folder-upload"
              />
            </div>
            <DialogFooter>
              <Button type="button" variant="outline" onClick={() => setFolderDialog(false)}>
                {t('Cancel', '取消')}
              </Button>
              <Button type="submit" disabled={importBusy || !importDir.trim()}>
                {t('Preview folder', '预览目录')}
              </Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>

      <Dialog open={saveZipDialog} onOpenChange={setSaveZipDialog}>
        <DialogContent className="sm:max-w-md">
          <DialogHeader>
            <DialogTitle>{t('Save the workspace in this project', '在当前项目保存工作区')}</DialogTitle>
            <DialogDescription>
              {t('Enter a project-relative .zip filename to save and open.', '输入项目内相对 .zip 文件名以保存并打开。')}
            </DialogDescription>
          </DialogHeader>
          <form className="space-y-3" onSubmit={(event) => { event.preventDefault(); void saveImportedZip(outputZipPath) }}>
            <Input
              value={outputZipPath}
              onChange={(event) => setOutputZipPath(event.target.value)}
              aria-label={t('Output workspace ZIP path', '保存工作区 ZIP 路径')}
              placeholder="workspace.zip"
              required
            />
            <DialogFooter>
              <Button type="button" variant="outline" onClick={() => setSaveZipDialog(false)}>
                {t('Cancel', '取消')}
              </Button>
              <Button type="submit" disabled={importBusy || !outputZipPath.trim()}>
                {t('Save workspace', '保存工作区')}
              </Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
      <Dialog open={newPipeDialog} onOpenChange={setNewPipeDialog}>
        <DialogContent className="sm:max-w-sm">
          <DialogHeader>
            <DialogTitle>{t('New Pipeline', '新建管道')}</DialogTitle>
            <DialogDescription>{t('Enter a name for the new dual-track pipeline.', '输入新双轨管道的名称（ID 将自动生成）。')}</DialogDescription>
          </DialogHeader>
          <form className="space-y-3" onSubmit={e => { e.preventDefault(); void handleCreatePipeline() }}>
            <Input value={newPipeName} onChange={e => setNewPipeName(e.target.value)} placeholder={t('Telemetry Cleanup Pipeline', '遥测清洗管道')} required />
            <DialogFooter>
              <Button type="button" variant="outline" onClick={() => setNewPipeDialog(false)}>{t('Cancel', '取消')}</Button>
              <Button type="submit" disabled={!newPipeName.trim()}>{t('Create', '创建')}</Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>

      <Dialog open={renameDialog} onOpenChange={setRenameDialog}>
        <DialogContent className="sm:max-w-sm">
          <DialogHeader>
            <DialogTitle>{t('Rename Pipeline', '重命名管道')}</DialogTitle>
          </DialogHeader>
          <form className="space-y-3" onSubmit={e => { e.preventDefault(); void handleRenamePipeline() }}>
            <Input value={renameValue} onChange={e => setRenameValue(e.target.value)} required />
            <DialogFooter>
              <Button type="button" variant="outline" onClick={() => setRenameDialog(false)}>{t('Cancel', '取消')}</Button>
              <Button type="submit" disabled={!renameValue.trim()}>{t('Rename', '重命名')}</Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>

      <Dialog open={deleteDialog} onOpenChange={setDeleteDialog}>
        <DialogContent className="sm:max-w-sm">
          <DialogHeader>
            <DialogTitle>{t('Delete Pipeline?', '确认删除管道？')}</DialogTitle>
            <DialogDescription>
              {t(`This removes "${pipeline?.name ?? ''}" and its overrides from .dyontop/pipelines/.`, `将从 .dyontop/pipelines/ 删除「${pipeline?.name ?? ''}」及其覆写记录。`)}
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button type="button" variant="outline" onClick={() => setDeleteDialog(false)}>{t('Cancel', '取消')}</Button>
            <Button type="button" variant="destructive" onClick={() => void handleDeletePipeline()}>{t('Delete', '删除')}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}
