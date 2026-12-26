import { graphlib, layout } from '@dagrejs/dagre'

export type DiffStatus = 'UNCHANGED' | 'ADDED' | 'MODIFIED' | 'REMOVED'
export type ConceptNodeKind = 'ENTITY_CLASS' | 'REIFIED_RELATION_CLASS'
export type ConceptEdgeKind = 'SUBCLASS_OF' | 'OBJECT_PROPERTY' | 'REIFIED_ROLE'
export type MappingSourceType = 'BASE_TABLE' | 'ONTOP_LENS'

export type ConceptAttributeSlot = {
  propertyIri: string
  prefixedName: string
  label: string
  datatypeIri: string
  datatypeLabel: string
  minCount: number | null
  maxCount: number | null
  minInclusive?: number
  maxInclusive?: number
  minLength?: number | null
  maxLength?: number | null
  inValues?: string[]
  message?: string
  pattern?: string
  mapped: boolean
  mappedColumn: string
}

export type MappingBadge = {
  mappingCount: number
  mappingIds: string[]
  sourceTypes: MappingSourceType[]
  primaryIriTemplate?: string
}

export type ConceptNode = {
  iri: string
  prefixedName: string
  nodeKind: ConceptNodeKind
  label: string
  description?: string
  superClassIris: string[]
  attributes: ConceptAttributeSlot[]
  mappingBadge: MappingBadge
  shaclShapeIris: string[]
  diffStatus: DiffStatus
  diffSummary?: string
}

export type ConceptEdge = {
  id: string
  edgeKind: ConceptEdgeKind
  source: string
  target: string
  propertyIri: string
  prefixedName: string
  label: string
  minCount: number | null
  maxCount: number | null
  mapped: boolean
  diffStatus: DiffStatus
}

export type PropertySummary = {
  iri: string
  prefixedName: string
  label: string
  description: string
  domainIri: string
  rangeIri?: string
  datatypeIri?: string
  reifiedRole?: boolean
  mapped: boolean
}

export type MappingPropertyBinding = {
  propertyIri: string
  column: string
  datatypeIri: string
  objectProperty: boolean
  targetIriTemplate: string
}

export type TriplesMapSummary = {
  mappingId: string
  subjectTemplate: string
  sourceSql: string
  rawTarget: string
  relationRef: string
  sourceType: MappingSourceType
  classIris: string[]
  propertyBindings: MappingPropertyBinding[]
}

export type ConceptGraphScene = {
  ok: boolean
  message?: string
  hasDraft: boolean
  topology: 'FILES' | 'ZIP' | 'UNBOUND'
  workspaceZip?: string
  mappingFormat: 'obda' | 'r2rml'
  mappingParseError?: string
  draftRevision: string
  reformattedFallback: boolean
  baseConflict: boolean
  graphAvailable: boolean
  baseDigests: Record<string, string>
  modifiedRoles: string[]
  prefixes: Record<string, string>
  nodes: ConceptNode[]
  edges: ConceptEdge[]
  objectProperties: PropertySummary[]
  dataProperties: PropertySummary[]
  mappings: TriplesMapSummary[]
  shaclShapeCount: number
  diffSummary?: { added: number; modified: number; removed: number; totalChanges: number }
  layout?: Record<string, { x: number; y: number }>
}

export type CatalogColumn = {
  name: string
  typeName: string
  xsdHint: string
  nonNull: boolean
  key: boolean
}

export type CatalogRelation = {
  id: string
  label: string
  sourceType: MappingSourceType
  lensType: string
  pipelineId: string
  nodeId: string
  preferredOverride: boolean
  columns: CatalogColumn[]
  keyColumns: string[]
  nonNullColumns: string[]
  iriSafeColumns: string[]
}

export type RelationCatalogPayload = {
  ok: boolean
  jdbcAvailable: boolean
  jdbcNotice: string
  relations: CatalogRelation[]
}

export type ValidationIssue = {
  severity: 'ERROR' | 'WARNING'
  code: string
  target: string
  message: string
}

export type ModelerValidationResult = {
  ok: boolean
  valid: boolean
  errorCount: number
  warningCount: number
  onlineAttempted: boolean
  onlineValidated: boolean
  issues: ValidationIssue[]
}

export type ModelerDiffPayload = {
  ok: boolean
  hasDraft: boolean
  topology: 'FILES' | 'ZIP' | 'UNBOUND'
  mappingFormat: 'obda' | 'r2rml'
  draftRevision: string
  reformattedFallback: boolean
  ontology: { original: string; modified: string; changed: boolean }
  mapping: { original: string; modified: string; changed: boolean }
  shapes: { original: string; modified: string; changed: boolean }
}

export const TBOX_NODE_WIDTH = 248
export const TBOX_NODE_BASE_HEIGHT = 104

export function estimateNodeHeight(node: ConceptNode): number {
  const attrRows = Math.min(node.attributes.length, 4)
  return TBOX_NODE_BASE_HEIGHT + attrRows * 20 + (node.description ? 16 : 0)
}

export function formatCardinality(min: number | null, max: number | null): string {
  if (min === null && max === null) return ''
  const lo = min === null ? 0 : min
  const hi = max === null ? '*' : String(max)
  return `${lo}..${hi}`
}

export function parseCardinalityPreset(value: string): { minCount: number | null; maxCount: number | null } {
  switch (value) {
    case '0..1': return { minCount: 0, maxCount: 1 }
    case '1..1': return { minCount: 1, maxCount: 1 }
    case '1..*': return { minCount: 1, maxCount: null }
    case '0..*':
    default: return { minCount: 0, maxCount: null }
  }
}

export function cardinalityPresetFromCounts(min: number | null, max: number | null): string {
  if (min === 1 && max === 1) return '1..1'
  if (min === 0 && max === 1) return '0..1'
  if (min === 1 && max === null) return '1..*'
  return '0..*'
}

export function autoLayoutConceptScene(
  nodes: ConceptNode[],
  edges: ConceptEdge[]
): Record<string, { x: number; y: number }> {
  const g = new graphlib.Graph({ multigraph: true })
  g.setGraph({ rankdir: 'LR', ranksep: 136, nodesep: 48, marginx: 24, marginy: 24 })
  g.setDefaultEdgeLabel(() => ({}))
  const nodeIds = new Set(nodes.map(n => n.iri))
  for (const node of nodes) {
    g.setNode(node.iri, { width: TBOX_NODE_WIDTH, height: estimateNodeHeight(node) })
  }
  for (const edge of edges) {
    if (nodeIds.has(edge.source) && nodeIds.has(edge.target) && edge.source !== edge.target) {
      g.setEdge(edge.source, edge.target, {}, edge.id)
    }
  }
  layout(g)
  const out: Record<string, { x: number; y: number }> = {}
  for (const node of nodes) {
    const pos = g.node(node.iri)
    const h = estimateNodeHeight(node)
    if (pos) {
      out[node.iri] = {
        x: Math.round(pos.x - TBOX_NODE_WIDTH / 2),
        y: Math.round(pos.y - h / 2)
      }
    }
  }
  return out
}

/** Groups parallel edges between the same unordered class pair and computes symmetric normal offsets. */
export function computeParallelEdgeOffsets(edges: ConceptEdge[]): Map<string, number> {
  const groups = new Map<string, ConceptEdge[]>()
  for (const edge of edges) {
    const key = edge.source < edge.target
      ? `${edge.source}::${edge.target}`
      : `${edge.target}::${edge.source}`
    const list = groups.get(key) ?? []
    list.push(edge)
    groups.set(key, list)
  }
  const offsets = new Map<string, number>()
  for (const list of groups.values()) {
    list.sort((a, b) => a.id.localeCompare(b.id))
    const count = list.length
    for (let i = 0; i < count; i++) {
      const spread = count === 1 ? 0 : (i - (count - 1) / 2) * 34
      offsets.set(list[i].id, spread)
    }
  }
  return offsets
}

export function extractTemplateSlots(template: string): string[] {
  const slots: string[] = []
  const re = /\{([^{}]+)\}/g
  let m: RegExpExecArray | null
  while ((m = re.exec(template)) !== null) {
    const name = m[1].trim()
    if (name && !slots.includes(name)) slots.push(name)
  }
  return slots
}

export function defaultBaseNamespace(prefixes: Record<string, string>): string {
  for (const key of ['ex', 'model', 'base', '']) {
    if (prefixes[key]) return prefixes[key]
  }
  const firstUser = Object.entries(prefixes).find(
    ([, ns]) => !ns.startsWith('http://www.w3.org/') && !ns.startsWith('https://example.org/dy-ontop/')
  )
  return firstUser ? firstUser[1] : 'https://example.org/dy-ontop/model/'
}

export function diffBadgeLabel(status: DiffStatus, chinese: boolean): string {
  switch (status) {
    case 'ADDED': return chinese ? '新增' : 'NEW'
    case 'MODIFIED': return chinese ? '已改' : 'MOD'
    case 'REMOVED': return chinese ? '已删' : 'DEL'
    default: return ''
  }
}

export function diffBadgeClass(status: DiffStatus): string {
  switch (status) {
    case 'ADDED': return 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300 border-emerald-500/40'
    case 'MODIFIED': return 'bg-amber-500/15 text-amber-700 dark:text-amber-300 border-amber-500/40'
    case 'REMOVED': return 'bg-destructive/15 text-destructive border-destructive/45'
    default: return ''
  }
}

export const XSD_DATATYPES: readonly { iri: string; label: string }[] = [
  { iri: 'http://www.w3.org/2001/XMLSchema#string', label: 'xsd:string' },
  { iri: 'http://www.w3.org/2001/XMLSchema#integer', label: 'xsd:integer' },
  { iri: 'http://www.w3.org/2001/XMLSchema#double', label: 'xsd:double' },
  { iri: 'http://www.w3.org/2001/XMLSchema#decimal', label: 'xsd:decimal' },
  { iri: 'http://www.w3.org/2001/XMLSchema#boolean', label: 'xsd:boolean' },
  { iri: 'http://www.w3.org/2001/XMLSchema#date', label: 'xsd:date' },
  { iri: 'http://www.w3.org/2001/XMLSchema#dateTime', label: 'xsd:dateTime' }
]
