import { useEffect, useMemo } from 'react'
import {
  Background,
  BaseEdge,
  Controls,
  EdgeLabelRenderer,
  Handle,
  MarkerType,
  Panel,
  Position,
  ReactFlow,
  useReactFlow,
  type Connection,
  type Edge,
  type EdgeProps,
  type Node,
  type NodeProps
} from '@xyflow/react'
import '@xyflow/react/dist/style.css'
import { Database, Diamond, Layers, ShieldCheck } from 'lucide-react'
import { useDocumentDarkTheme } from '@/hooks/theme/use-document-dark-theme'
import {
  TBOX_NODE_WIDTH,
  autoLayoutConceptScene,
  computeParallelEdgeOffsets,
  diffBadgeClass,
  diffBadgeLabel,
  estimateNodeHeight,
  formatCardinality,
  type ConceptEdge,
  type ConceptNode
} from './modeler-types'

type ClassNodeData = {
  concept: ConceptNode
  chinese: boolean
}

type ConceptFlowNode = Node<ClassNodeData, 'entityClass' | 'reifiedRelation'>

type ConceptFlowEdgeData = {
  edge: ConceptEdge
  offset: number
  chinese: boolean
}

type ConceptFlowEdge = Edge<ConceptFlowEdgeData, 'conceptRelation'>

function cardBorderClass(status: ConceptNode['diffStatus'], selected: boolean, reified: boolean): string {
  if (status === 'REMOVED') {
    return `border-2 border-dashed border-destructive/75 opacity-65 ${selected ? 'ring-2 ring-destructive/40' : ''}`
  }
  if (status === 'ADDED') {
    return `border-emerald-500/70 ${selected ? 'ring-2 ring-emerald-500/40' : ''}`
  }
  if (status === 'MODIFIED') {
    return `border-amber-500/70 ${selected ? 'ring-2 ring-amber-500/40' : ''}`
  }
  if (reified) {
    return `border-2 border-indigo-500/60 dark:border-indigo-400/60 ${selected ? 'ring-2 ring-indigo-500/45' : ''}`
  }
  return `border-border ${selected ? 'border-primary ring-2 ring-primary/35' : ''}`
}

function NodeHeaderBadges({ concept, chinese }: { concept: ConceptNode; chinese: boolean }): React.JSX.Element {
  const diffLabel = diffBadgeLabel(concept.diffStatus, chinese)
  const hasLens = concept.mappingBadge.sourceTypes.includes('ONTOP_LENS')
  const hasBase = concept.mappingBadge.sourceTypes.includes('BASE_TABLE')

  return (
    <div className="flex flex-wrap items-center gap-1 pt-1">
      {concept.mappingBadge.mappingCount > 0 ? (
        <span
          className={`inline-flex items-center gap-1 rounded border px-1.5 py-0.5 text-[9px] font-medium ${
            hasLens
              ? 'border-sky-500/40 bg-sky-500/12 text-sky-700 dark:text-sky-300'
              : 'border-border bg-muted text-muted-foreground'
          }`}
        >
          {hasLens ? <Layers size={9} /> : <Database size={9} />}
          {hasLens && hasBase
            ? `${concept.mappingBadge.mappingCount} · Lens/Table`
            : hasLens
              ? `${concept.mappingBadge.mappingCount} · Lens`
              : `${concept.mappingBadge.mappingCount} · Table`}
        </span>
      ) : (
        <span className="rounded border border-dashed border-border px-1.5 py-0.5 text-[9px] text-muted-foreground">
          {chinese ? '未映射' : 'Unmapped'}
        </span>
      )}
      {concept.shaclShapeIris.length > 0 ? (
        <span className="inline-flex items-center gap-0.5 rounded border border-emerald-500/35 bg-emerald-500/10 px-1.5 py-0.5 text-[9px] font-medium text-emerald-700 dark:text-emerald-300">
          <ShieldCheck size={9} />
          SHACL
        </span>
      ) : null}
      {diffLabel ? (
        <span className={`ml-auto rounded border px-1 py-0.5 text-[9px] font-semibold ${diffBadgeClass(concept.diffStatus)}`}>
          {diffLabel}
        </span>
      ) : null}
    </div>
  )
}

function EntityClassNode({ data, selected }: NodeProps<ConceptFlowNode>): React.JSX.Element {
  const { concept, chinese } = data
  const visibleAttrs = concept.attributes.slice(0, 4)
  const extraCount = Math.max(0, concept.attributes.length - visibleAttrs.length)

  return (
    <div
      data-tbox-node={concept.iri}
      data-tbox-kind="ENTITY_CLASS"
      data-diff-status={concept.diffStatus}
      className={`relative flex h-full w-full flex-col overflow-hidden rounded-xl border bg-card text-card-foreground shadow-sm ${cardBorderClass(concept.diffStatus, Boolean(selected), false)}`}
    >
      <Handle type="target" position={Position.Left} isConnectable={true} className="!h-2.5 !w-2.5 !border-background !bg-muted-foreground hover:!bg-primary" />
      <div className="border-b border-border/70 bg-muted/40 px-3 py-1.5">
        <div className="truncate font-mono text-[9px] text-muted-foreground">{concept.prefixedName}</div>
        <div className={`truncate text-[13px] font-semibold leading-tight ${concept.diffStatus === 'REMOVED' ? 'line-through' : ''}`}>
          {concept.label}
        </div>
      </div>
      <div className="flex flex-1 flex-col justify-between px-3 py-1.5">
        {visibleAttrs.length > 0 ? (
          <div className="space-y-0.5">
            {visibleAttrs.map(attr => {
              const card = formatCardinality(attr.minCount, attr.maxCount)
              return (
                <div key={attr.propertyIri} className="flex items-center gap-1.5 text-[10px]">
                  <span className={`h-1.5 w-1.5 shrink-0 rounded-full ${attr.mapped ? 'bg-emerald-500' : 'bg-muted-foreground/40'}`} />
                  <span className="truncate font-medium">{attr.label}</span>
                  <span className="ml-auto shrink-0 font-mono text-[9px] text-muted-foreground">
                    {attr.datatypeLabel.replace('xsd:', '')}{card ? ` [${card}]` : ''}
                  </span>
                </div>
              )
            })}
            {extraCount > 0 ? (
              <div className="text-[9px] text-muted-foreground">
                +{extraCount} {chinese ? '更多属性' : 'more'}
              </div>
            ) : null}
          </div>
        ) : (
          <div className="truncate text-[10px] text-muted-foreground">
            {concept.description || (chinese ? '无数据属性' : 'No data attributes')}
          </div>
        )}
        <NodeHeaderBadges concept={concept} chinese={chinese} />
      </div>
      <Handle type="source" position={Position.Right} isConnectable={true} className="!h-2.5 !w-2.5 !border-background !bg-primary hover:!scale-125" />
    </div>
  )
}

function ReifiedRelationNode({ data, selected }: NodeProps<ConceptFlowNode>): React.JSX.Element {
  const { concept, chinese } = data
  const visibleAttrs = concept.attributes.slice(0, 3)

  return (
    <div
      data-tbox-node={concept.iri}
      data-tbox-kind="REIFIED_RELATION_CLASS"
      data-diff-status={concept.diffStatus}
      className={`relative flex h-full w-full flex-col overflow-hidden rounded-lg bg-card p-[2px] text-card-foreground shadow-sm border ${cardBorderClass(concept.diffStatus, Boolean(selected), true)}`}
    >
      <Handle type="target" position={Position.Left} isConnectable={true} className="!h-2.5 !w-2.5 !border-background !bg-indigo-500 hover:!scale-125" />
      <div className="flex h-full w-full flex-col overflow-hidden rounded-md border border-indigo-500/35">
        <div className="flex items-center gap-1.5 border-b border-indigo-500/25 bg-indigo-500/12 px-2.5 py-1.5">
          <span className="inline-flex h-5 w-5 shrink-0 items-center justify-center rounded border border-indigo-500/50 bg-background text-indigo-600 dark:text-indigo-300">
            <Diamond size={11} />
          </span>
          <div className="min-w-0 flex-1">
            <div className="truncate text-[9px] font-semibold uppercase tracking-wide text-indigo-700 dark:text-indigo-300">
              {chinese ? '多元关系' : 'N-ary Relation'}
            </div>
            <div className={`truncate text-[12px] font-semibold leading-tight ${concept.diffStatus === 'REMOVED' ? 'line-through' : ''}`}>
              {concept.label}
            </div>
          </div>
        </div>
        <div className="flex flex-1 flex-col justify-between px-2.5 py-1.5">
          {visibleAttrs.length > 0 ? (
            <div className="space-y-0.5">
              {visibleAttrs.map(attr => {
                const card = formatCardinality(attr.minCount, attr.maxCount)
                return (
                  <div key={attr.propertyIri} className="flex items-center gap-1 text-[10px]">
                    <span className={`h-1.5 w-1.5 shrink-0 rounded-full ${attr.mapped ? 'bg-indigo-500' : 'bg-muted-foreground/40'}`} />
                    <span className="truncate">{attr.label}</span>
                    <span className="ml-auto shrink-0 font-mono text-[9px] text-muted-foreground">
                      {card || attr.datatypeLabel.replace('xsd:', '')}
                    </span>
                  </div>
                )
              })}
            </div>
          ) : (
            <div className="truncate text-[10px] text-muted-foreground">{concept.prefixedName}</div>
          )}
          <NodeHeaderBadges concept={concept} chinese={chinese} />
        </div>
      </div>
      <Handle type="source" position={Position.Right} isConnectable={true} className="!h-2.5 !w-2.5 !border-background !bg-indigo-500 hover:!scale-125" />
    </div>
  )
}

function ConceptRelationEdge({
  id,
  sourceX,
  sourceY,
  targetX,
  targetY,
  data,
  selected,
  markerEnd
}: EdgeProps<ConceptFlowEdge>): React.JSX.Element {
  const offset = data?.offset ?? 0
  const edge = data?.edge
  const isSubclass = edge?.edgeKind === 'SUBCLASS_OF'
  const isRole = edge?.edgeKind === 'REIFIED_ROLE'
  const status = edge?.diffStatus ?? 'UNCHANGED'

  const dx = targetX - sourceX
  const dy = targetY - sourceY
  const dist = Math.hypot(dx, dy) || 1
  const nx = -dy / dist
  const ny = dx / dist
  const midX = (sourceX + targetX) / 2
  const midY = (sourceY + targetY) / 2
  const ctrlX = midX + nx * offset * 1.4
  const ctrlY = midY + ny * offset * 1.4
  const labelX = 0.25 * sourceX + 0.5 * ctrlX + 0.25 * targetX
  const labelY = 0.25 * sourceY + 0.5 * ctrlY + 0.25 * targetY
  const path = `M ${sourceX},${sourceY} Q ${ctrlX},${ctrlY} ${targetX},${targetY}`

  const stroke =
    status === 'REMOVED'
      ? 'var(--destructive)'
      : status === 'ADDED'
        ? '#10b981'
        : status === 'MODIFIED'
          ? '#f59e0b'
          : isRole
            ? '#6366f1'
            : isSubclass
              ? 'var(--muted-foreground)'
              : selected
                ? 'var(--primary)'
                : 'var(--foreground)'

  const card = edge ? formatCardinality(edge.minCount, edge.maxCount) : ''
  const edgeTitle = edge
    ? `${isSubclass ? (data?.chinese ? '继承' : 'is a') : edge.label}${card ? ` [${card}]` : ''}`
    : ''

  return (
    <>
      <BaseEdge
        id={id}
        path={path}
        markerEnd={markerEnd}
        style={{
          stroke,
          strokeWidth: selected ? 2.4 : 1.5,
          strokeDasharray: status === 'REMOVED' || isSubclass ? '6 4' : undefined,
          opacity: status === 'REMOVED' ? 0.65 : 0.9
        }}
      />
      {edgeTitle ? (
        <EdgeLabelRenderer>
          <div
            data-tbox-edge={edge?.id}
            data-diff-status={status}
            style={{
              position: 'absolute',
              transform: `translate(-50%, -50%) translate(${labelX}px,${labelY}px)`,
              pointerEvents: 'all'
            }}
            className={`nodrag nopan inline-flex items-center gap-1 rounded-full border bg-card px-2 py-0.5 text-[10px] font-medium shadow-xs ${
              status === 'REMOVED'
                ? 'border-destructive/60 text-destructive line-through'
                : status === 'ADDED'
                  ? 'border-emerald-500/50 text-emerald-700 dark:text-emerald-300'
                  : selected
                    ? 'border-primary text-foreground ring-1 ring-primary/40'
                    : isRole
                      ? 'border-indigo-500/45 text-indigo-700 dark:text-indigo-300'
                      : 'border-border text-foreground'
            }`}
          >
            {!isSubclass ? (
              <span className={`h-1.5 w-1.5 rounded-full ${edge?.mapped ? 'bg-emerald-500' : 'bg-muted-foreground/45'}`} />
            ) : null}
            <span>{edgeTitle}</span>
          </div>
        </EdgeLabelRenderer>
      ) : null}
    </>
  )
}

const nodeTypes = {
  entityClass: EntityClassNode,
  reifiedRelation: ReifiedRelationNode
}

const edgeTypes = {
  conceptRelation: ConceptRelationEdge
}

function FitOnLayoutChange({ triggerKey }: { triggerKey: string }): null {
  const { fitView } = useReactFlow()
  useEffect(() => {
    const raf = window.requestAnimationFrame(() => {
      void fitView({ padding: 0.16, minZoom: 0.25, maxZoom: 1.05, duration: 0 })
    })
    const timer = window.setTimeout(() => {
      void fitView({ padding: 0.16, minZoom: 0.25, maxZoom: 1.05, duration: 0 })
    }, 120)
    return () => {
      window.cancelAnimationFrame(raf)
      window.clearTimeout(timer)
    }
  }, [fitView, triggerKey])
  return null
}

export function ConceptTBoxCanvas({
  nodes: conceptNodes,
  edges: conceptEdges,
  layout: savedLayout,
  selectedNodeIri,
  selectedEdgeId,
  showRemoved,
  chinese,
  layoutSeq,
  onSelectNode,
  onSelectEdge,
  onNodeMoved,
  onConnectRequest,
  onDeleteSelected
}: {
  nodes: ConceptNode[]
  edges: ConceptEdge[]
  layout: Record<string, { x: number; y: number }>
  selectedNodeIri: string | null
  selectedEdgeId: string | null
  showRemoved: boolean
  chinese: boolean
  layoutSeq: number
  onSelectNode: (iri: string) => void
  onSelectEdge: (edgeId: string) => void
  onNodeMoved: (iri: string, pos: { x: number; y: number }) => void
  onConnectRequest?: (sourceIri: string, targetIri: string) => void
  onDeleteSelected?: () => void
}): React.JSX.Element {
  const dark = useDocumentDarkTheme()

  useEffect(() => {
    if (!onDeleteSelected) return
    const handleKeyDown = (ev: KeyboardEvent): void => {
      if (ev.key !== 'Delete' && ev.key !== 'Backspace') return
      if (!selectedNodeIri && !selectedEdgeId) return
      const target = ev.target as HTMLElement | null
      if (
        target &&
        (target.tagName === 'INPUT' ||
          target.tagName === 'TEXTAREA' ||
          target.tagName === 'SELECT' ||
          target.isContentEditable ||
          target.closest('.monaco-editor') ||
          target.closest('[role="dialog"]'))
      ) {
        return
      }
      ev.preventDefault()
      onDeleteSelected()
    }
    window.addEventListener('keydown', handleKeyDown)
    return () => window.removeEventListener('keydown', handleKeyDown)
  }, [onDeleteSelected, selectedEdgeId, selectedNodeIri])

  const handleConnect = (conn: Connection): void => {
    if (!onConnectRequest || !conn.source || !conn.target || conn.source === conn.target) return
    onConnectRequest(conn.source, conn.target)
  }

  const visibleNodes = useMemo(
    () => (showRemoved ? conceptNodes : conceptNodes.filter(n => n.diffStatus !== 'REMOVED')),
    [conceptNodes, showRemoved]
  )
  const visibleNodeIds = useMemo(() => new Set(visibleNodes.map(n => n.iri)), [visibleNodes])
  const visibleEdges = useMemo(
    () =>
      conceptEdges.filter(
        e =>
          visibleNodeIds.has(e.source) &&
          visibleNodeIds.has(e.target) &&
          (showRemoved || e.diffStatus !== 'REMOVED')
      ),
    [conceptEdges, showRemoved, visibleNodeIds]
  )

  const computedLayout = useMemo(
    () => autoLayoutConceptScene(visibleNodes, visibleEdges),
    [visibleNodes, visibleEdges, layoutSeq]
  )

  const edgeOffsets = useMemo(() => computeParallelEdgeOffsets(visibleEdges), [visibleEdges])

  const flowNodes: ConceptFlowNode[] = useMemo(
    () =>
      visibleNodes.map(concept => ({
        id: concept.iri,
        type: concept.nodeKind === 'REIFIED_RELATION_CLASS' ? 'reifiedRelation' : 'entityClass',
        data: { concept, chinese },
        position: savedLayout[concept.iri] ?? computedLayout[concept.iri] ?? { x: 40, y: 40 },
        width: TBOX_NODE_WIDTH,
        height: estimateNodeHeight(concept),
        selected: selectedNodeIri === concept.iri,
        ariaLabel: concept.label
      })),
    [chinese, computedLayout, savedLayout, selectedNodeIri, visibleNodes]
  )

  const flowEdges: ConceptFlowEdge[] = useMemo(
    () =>
      visibleEdges.map(edge => ({
        id: edge.id,
        source: edge.source,
        target: edge.target,
        type: 'conceptRelation',
        data: { edge, offset: edgeOffsets.get(edge.id) ?? 0, chinese },
        selected: selectedEdgeId === edge.id,
        markerEnd: {
          type: edge.edgeKind === 'SUBCLASS_OF' ? MarkerType.Arrow : MarkerType.ArrowClosed,
          width: 14,
          height: 14
        }
      })),
    [chinese, edgeOffsets, selectedEdgeId, visibleEdges]
  )

  return (
    <div className="relative h-full min-h-[280px] w-full flex-1" data-tbox-canvas="">
      <ReactFlow
        style={{ width: '100%', height: '100%' }}
        nodeTypes={nodeTypes}
        edgeTypes={edgeTypes}
        nodes={flowNodes}
        edges={flowEdges}
        fitView
        fitViewOptions={{ minZoom: 0.25, maxZoom: 1.05, padding: 0.16 }}
        minZoom={0.25}
        nodesConnectable={Boolean(onConnectRequest)}
        onConnect={handleConnect}
        onNodeClick={(_ev, node) => onSelectNode(node.id)}
        onEdgeClick={(_ev, edge) => onSelectEdge(edge.id)}
        onNodeDragStop={(_ev, node) => onNodeMoved(node.id, { x: Math.round(node.position.x), y: Math.round(node.position.y) })}
        colorMode={dark ? 'dark' : 'light'}
        className="bg-muted/25"
      >
        <FitOnLayoutChange triggerKey={`${visibleNodes.length}:${visibleEdges.length}:${layoutSeq}`} />
        <Background gap={20} size={1} color="var(--muted-foreground)" className="opacity-25" />
        <Controls showInteractive={false} position="bottom-left" />
        <Panel position="bottom-right" className="pointer-events-none rounded border border-border/70 bg-card/85 px-2 py-0.5 text-[10px] text-muted-foreground backdrop-blur-xs">
          {chinese ? '拖拽圆点连接建关系 · Delete 删除选中' : 'Drag handle to connect · Delete removes selected'}
        </Panel>
      </ReactFlow>
      {visibleNodes.length === 0 ? (
        <div className="pointer-events-none absolute inset-0 flex items-center justify-center px-6 text-center text-sm text-muted-foreground">
          {chinese
            ? '当前本体尚无概念类。可点击上方「新建实体类」或「新建多元关系」开始建模。'
            : 'No ontology classes declared yet. Use New Entity Class or New N-ary Relation above to begin.'}
        </div>
      ) : null}
    </div>
  )
}
