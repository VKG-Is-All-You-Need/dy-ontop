import { graphlib, layout } from '@dagrejs/dagre'

export type PipelineNodeKind =
  | 'source'
  | 'rule-transform'
  | 'llm-extract'
  | 'human-review'
  | 'ontology-output'

export type PipelineTrack = 'sql-relation' | 'rdf-facts'
export type RuleOperator = 'project-filter' | 'join' | 'flatten' | 'union' | 'sql'

export type PipelineNodeSpec = {
  id: string
  kind: PipelineNodeKind
  track: PipelineTrack
  label: string
  config: Record<string, unknown>
}

export type PipelineEdgeSpec = {
  id: string
  source: string
  target: string
  track: PipelineTrack
}

export type PipelineSpec = {
  schemaVersion: 1
  id: string
  name: string
  description?: string
  nodes: PipelineNodeSpec[]
  edges: PipelineEdgeSpec[]
  layout: Record<string, { x: number; y: number }>
}

export type PipelineSummary = {
  id: string
  name: string
  revision: string
  semanticDigest: string
  nodeCount: number
  edgeCount: number
  synthesized: boolean
  hasDraft: boolean
}

export type PipelineNodeStat = {
  track: PipelineTrack
  primaryCount?: number
  errorCount?: number
  filteredCount?: number
  originalCount?: number
}

export type ColumnQuality = {
  column: string
  type: string
  nonNullRatio: number
  validRatio: number
  errorCount: number
  totalRows: number
}

export type DataWindowDiagnostic = {
  code: string
  column: string
  message: string
  severity: string
}

export type DataWindowRow = {
  rowAnchorKey: string
  originTrack: 'sql-relation' | 'doc-extract'
  nodeId: string
  keyDisplay: string
  baseValueHash?: string
  status: string
  overrideState?: string
  reasonCode?: string
  diagnosticMessage?: string
  choiceId?: string
  reviewId?: string
  requires?: string[]
  subjectIri?: string
  predicateOrClass?: string
  sourceFile?: string
  anchorLocation?: string
  sectionIri?: string
  verbatimQuote?: string
  excludedByNodeId?: string
  excludedByNodeLabel?: string
  filterCondition?: string
  keyValues?: Record<string, string>
  originalCells?: Record<string, string | null>
  cells: Record<string, string | null>
  diagnostics?: DataWindowDiagnostic[]
}

export type ProvSummaryEntry = {
  entity: string
  derivedFrom: string
  quote?: string
  activity?: string
}

export type PipelinePreviewPayload = {
  ok: boolean
  message?: string
  pipelineId?: string
  pipelineName?: string
  semanticDigest?: string
  activeNodeId?: string
  activeTrack?: PipelineTrack
  limit?: number
  overridesRevision?: string
  ontopValidated?: boolean
  ontopError?: string
  sqlPlan?: string
  lensesJson?: Record<string, unknown>
  lensesText?: string
  obdaMapping?: string
  shapesTurtle?: string
  warnings?: string[]
  nodeStats?: Record<string, PipelineNodeStat>
  columns?: string[]
  columnQuality?: ColumnQuality[]
  primary?: DataWindowRow[]
  errorReview?: DataWindowRow[]
  filtered?: DataWindowRow[]
  originalShadow?: DataWindowRow[]
  provSummary?: ProvSummaryEntry[]
  counts?: {
    primary: number
    errorReview: number
    filtered: number
    originalShadow: number
  }
}

export const PIPELINE_NODE_WIDTH = 212
export const PIPELINE_NODE_HEIGHT = 76

export function nodeKindLabel(kind: PipelineNodeKind, chinese: boolean): string {
  switch (kind) {
    case 'source':
      return chinese ? '数据源' : 'Source'
    case 'rule-transform':
      return chinese ? '规则变换' : 'Rule Lens'
    case 'llm-extract':
      return chinese ? '证据抽取' : 'Extract'
    case 'human-review':
      return chinese ? '人工审阅' : 'Review Gate'
    case 'ontology-output':
      return chinese ? '本体输出' : 'Ontology Out'
  }
}

export function trackLabel(track: PipelineTrack, chinese: boolean): string {
  return track === 'sql-relation'
    ? (chinese ? 'SQL 虚拟轨道' : 'SQL Lens')
    : (chinese ? 'RDF + PROV-O' : 'RDF + PROV-O')
}

export function autoLayoutPipeline(spec: PipelineSpec): Record<string, { x: number; y: number }> {
  const g = new graphlib.Graph({ multigraph: false })
  g.setGraph({ rankdir: 'LR', ranksep: 64, nodesep: 32, marginx: 16, marginy: 16 })
  g.setDefaultEdgeLabel(() => ({}))
  for (const node of spec.nodes) {
    g.setNode(node.id, { width: PIPELINE_NODE_WIDTH, height: PIPELINE_NODE_HEIGHT })
  }
  for (const edge of spec.edges) {
    g.setEdge(edge.source, edge.target)
  }
  layout(g)
  const out: Record<string, { x: number; y: number }> = {}
  for (const node of spec.nodes) {
    const pos = g.node(node.id)
    if (pos) {
      out[node.id] = {
        x: Math.round(pos.x - PIPELINE_NODE_WIDTH / 2),
        y: Math.round(pos.y - PIPELINE_NODE_HEIGHT / 2)
      }
    }
  }
  return out
}

export function isValidPipelineConnection(
  sourceNode: PipelineNodeSpec | undefined,
  targetNode: PipelineNodeSpec | undefined
): boolean {
  if (!sourceNode || !targetNode || sourceNode.id === targetNode.id) return false
  if (sourceNode.track !== targetNode.track) return false
  if (targetNode.kind === 'source' || sourceNode.kind === 'ontology-output') return false
  if (sourceNode.track === 'sql-relation') {
    if (targetNode.kind === 'llm-extract' || targetNode.kind === 'human-review') return false
  }
  return true
}
