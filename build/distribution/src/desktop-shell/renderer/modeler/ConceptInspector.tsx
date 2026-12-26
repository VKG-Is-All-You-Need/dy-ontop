import { useEffect, useState } from 'react'
import Editor from '@monaco-editor/react'
import {
  Braces,
  Check,
  CheckCircle2,
  Compass,
  Database,
  Layers,
  Link2,
  Plus,
  RotateCcw,
  Save,
  Trash2,
  TriangleAlert,
  X
} from 'lucide-react'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import {
  Command,
  CommandEmpty,
  CommandGroup,
  CommandInput,
  CommandItem,
  CommandList
} from '@/components/ui/command'
import { Input } from '@/components/ui/input'
import { Popover, PopoverContent, PopoverTrigger } from '@/components/ui/popover'
import { Textarea } from '@/components/ui/textarea'
import { useMonacoTheme } from '@/lib/editor/appearance/use-monaco-theme'
import '@/lib/editor/monaco/monaco-setup'
import {
  AutoIriInput,
  deriveIriLocalSlug,
  ensureUniqueIri,
  resolveNamespaceAndPrefix
} from '../common/AutoIriInput'
import {
  XSD_DATATYPES,
  cardinalityPresetFromCounts,
  defaultBaseNamespace,
  extractTemplateSlots,
  parseCardinalityPreset,
  type CatalogRelation,
  type ConceptEdge,
  type ConceptGraphScene,
  type ConceptNode,
  type RelationCatalogPayload,
  type TriplesMapSummary
} from './modeler-types'
import type { Request } from '../OntologyWorkspace'

type AttributeDraft = {
  propertyIri: string
  iriCustomized?: boolean
  label: string
  datatypeIri: string
  cardinality: string
  minInclusive: string
  maxInclusive: string
  minLength: string
  maxLength: string
  inValues: string[]
  message: string
  pattern: string
}

type RoleDraft = {
  propertyIri: string
  iriCustomized?: boolean
  label: string
  targetClassIri: string
  cardinality: string
}

type ObjectBindingDraft = {
  propertyIri: string
  targetIriTemplate: string
}

export function ConceptInspector({
  request,
  scene,
  catalog,
  selectedNode,
  selectedEdge,
  chinese,
  busy,
  graphAvailable,
  stacked = false,
  onApplyOps,
  onSaveRaw,
  onExploreInstances
}: {
  request: Request
  scene: ConceptGraphScene
  catalog: RelationCatalogPayload | null
  selectedNode: ConceptNode | null
  selectedEdge: ConceptEdge | null
  chinese: boolean
  busy: boolean
  graphAvailable: boolean
  stacked?: boolean
  onApplyOps: (ops: Record<string, unknown>[]) => Promise<void>
  onSaveRaw: (role: 'ontology' | 'mapping' | 'shapes', content: string) => Promise<void>
  onExploreInstances: (label: string) => void
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const monacoTheme = useMonacoTheme()
  const { namespace: primaryNs, prefix: primaryPrefix } = resolveNamespaceAndPrefix(
    scene.prefixes,
    defaultBaseNamespace(scene.prefixes)
  )

  // Class / N-ary Relation form state
  const [label, setLabel] = useState('')
  const [description, setDescription] = useState('')
  const [nodeKind, setNodeKind] = useState<'ENTITY_CLASS' | 'REIFIED_RELATION_CLASS'>('ENTITY_CLASS')
  const [superClassList, setSuperClassList] = useState<string[]>([])
  const [superPickerOpen, setSuperPickerOpen] = useState(false)
  const [attributes, setAttributes] = useState<AttributeDraft[]>([])
  const [roles, setRoles] = useState<RoleDraft[]>([])
  const [enumDrafts, setEnumDrafts] = useState<Record<number, string>>({})

  // Edge editor state
  const [edgeLabel, setEdgeLabel] = useState('')
  const [edgeDomain, setEdgeDomain] = useState('')
  const [edgeRange, setEdgeRange] = useState('')
  const [edgeCard, setEdgeCard] = useState('0..*')

  // Mapping binding form state
  const [selectedRelationId, setSelectedRelationId] = useState('')
  const [mappingId, setMappingId] = useState('')
  const [subjectTemplate, setSubjectTemplate] = useState('')
  const [whereClause, setWhereClause] = useState('')
  const [columnBindings, setColumnBindings] = useState<Record<string, string>>({})
  const [extraLiteralBindings, setExtraLiteralBindings] = useState<
    { propertyIri: string; column: string; datatypeIri: string }[]
  >([])
  const [objectBindings, setObjectBindings] = useState<ObjectBindingDraft[]>([])
  const [sqlPreview, setSqlPreview] = useState<string>('')
  const [sqlPreviewError, setSqlPreviewError] = useState('')
  const [sqlPreviewBusy, setSqlPreviewBusy] = useState(false)

  // Advanced raw editor toggle
  const [rawOpen, setRawOpen] = useState(false)
  const [rawRole, setRawRole] = useState<'ontology' | 'mapping' | 'shapes'>('ontology')
  const [rawText, setRawText] = useState('')

  const existingMapping: TriplesMapSummary | undefined = selectedNode
    ? scene.mappings.find(m => m.classIris.includes(selectedNode.iri))
    : undefined

  useEffect(() => {
    if (!selectedEdge) return
    setEdgeLabel(selectedEdge.label)
    setEdgeDomain(selectedEdge.source)
    setEdgeRange(selectedEdge.target)
    setEdgeCard(cardinalityPresetFromCounts(selectedEdge.minCount, selectedEdge.maxCount))
  }, [selectedEdge?.id, selectedEdge?.label, selectedEdge?.source, selectedEdge?.target, selectedEdge?.minCount, selectedEdge?.maxCount])

  useEffect(() => {
    if (!selectedNode) return
    setLabel(selectedNode.label)
    setDescription(selectedNode.description ?? '')
    setNodeKind(selectedNode.nodeKind)
    setSuperClassList(selectedNode.superClassIris ?? [])
    setAttributes(
      selectedNode.attributes.map(a => ({
        propertyIri: a.propertyIri,
        iriCustomized: true,
        label: a.label,
        datatypeIri: a.datatypeIri,
        cardinality: cardinalityPresetFromCounts(a.minCount, a.maxCount),
        minInclusive: a.minInclusive !== undefined ? String(a.minInclusive) : '',
        maxInclusive: a.maxInclusive !== undefined ? String(a.maxInclusive) : '',
        minLength: a.minLength !== undefined && a.minLength !== null ? String(a.minLength) : '',
        maxLength: a.maxLength !== undefined && a.maxLength !== null ? String(a.maxLength) : '',
        inValues: a.inValues ? [...a.inValues] : [],
        message: a.message ?? '',
        pattern: a.pattern ?? ''
      }))
    )
    setEnumDrafts({})
    const nodeRoles = scene.edges
      .filter(e => e.source === selectedNode.iri && e.edgeKind === 'REIFIED_ROLE' && e.diffStatus !== 'REMOVED')
      .map(e => ({
        propertyIri: e.propertyIri,
        iriCustomized: true,
        label: e.label,
        targetClassIri: e.target,
        cardinality: cardinalityPresetFromCounts(e.minCount, e.maxCount)
      }))
    setRoles(nodeRoles)

    setMappingId(existingMapping?.mappingId ?? `map_${slugify(selectedNode.label || 'class')}`)
    setSubjectTemplate(
      existingMapping?.subjectTemplate ??
        `${defaultBaseNamespace(scene.prefixes)}${slugify(selectedNode.label || 'item')}/{id}`
    )
    setSelectedRelationId(existingMapping?.relationRef ?? catalog?.relations[0]?.id ?? '')
    setWhereClause(extractWhereClause(existingMapping?.sourceSql ?? ''))

    const nodeAttrIris = new Set(selectedNode.attributes.map(a => a.propertyIri))
    const binds: Record<string, string> = {}
    const extras: { propertyIri: string; column: string; datatypeIri: string }[] = []
    const objBinds: ObjectBindingDraft[] = []
    for (const b of existingMapping?.propertyBindings ?? []) {
      if (b.objectProperty) {
        objBinds.push({ propertyIri: b.propertyIri, targetIriTemplate: b.targetIriTemplate || '' })
      } else if (b.column) {
        if (nodeAttrIris.has(b.propertyIri)) {
          binds[b.propertyIri] = b.column
        } else {
          extras.push({
            propertyIri: b.propertyIri,
            column: b.column,
            datatypeIri: b.datatypeIri || XSD_DATATYPES[0].iri
          })
        }
      }
    }
    setColumnBindings(binds)
    setExtraLiteralBindings(extras)
    setObjectBindings(objBinds)
    setSqlPreview('')
    setSqlPreviewError('')
  }, [selectedNode?.iri, scene.draftRevision])

  useEffect(() => {
    if (!rawOpen) return
    void request('modeler-diff').then(res => {
      const payload = res as unknown as Record<string, { modified?: string }>
      if (payload?.[rawRole]?.modified !== undefined) {
        setRawText(payload[rawRole].modified ?? '')
      }
    })
  }, [rawOpen, rawRole, request, scene.draftRevision])

  const activeRelation: CatalogRelation | undefined = catalog?.relations.find(
    r => r.id === selectedRelationId || r.id.replace(/"/g, '').toLowerCase() === selectedRelationId.replace(/"/g, '').toLowerCase()
  )
  const templateSlots = extractTemplateSlots(subjectTemplate)
  const missingKeyCols = activeRelation
    ? activeRelation.keyColumns.filter(k => !templateSlots.includes(k))
    : []

  async function saveClassChanges(): Promise<void> {
    if (!selectedNode) return
    const op: Record<string, unknown> = {
      op: 'UPSERT_CLASS',
      iri: selectedNode.iri,
      nodeKind,
      label: label.trim() || selectedNode.label,
      description,
      superClassIris: superClassList,
      attributes: attributes
        .filter(a => a.propertyIri.trim())
        .map(a => {
          const card = parseCardinalityPreset(a.cardinality)
          const minLen = a.minLength.trim() !== '' ? Number.parseInt(a.minLength.trim(), 10) : NaN
          const maxLen = a.maxLength.trim() !== '' ? Number.parseInt(a.maxLength.trim(), 10) : NaN
          return {
            propertyIri: a.propertyIri.trim(),
            label: a.label.trim() || a.propertyIri.trim(),
            datatypeIri: a.datatypeIri,
            minCount: card.minCount,
            maxCount: card.maxCount,
            ...(a.minInclusive.trim() !== '' && Number.isFinite(Number(a.minInclusive))
              ? { minInclusive: Number(a.minInclusive) } : {}),
            ...(a.maxInclusive.trim() !== '' && Number.isFinite(Number(a.maxInclusive))
              ? { maxInclusive: Number(a.maxInclusive) } : {}),
            ...(Number.isFinite(minLen) && minLen >= 0 ? { minLength: minLen } : {}),
            ...(Number.isFinite(maxLen) && maxLen >= 0 ? { maxLength: maxLen } : {}),
            ...(a.inValues.length > 0 ? { inValues: a.inValues } : {}),
            ...(a.message.trim() ? { message: a.message.trim() } : {}),
            ...(a.pattern.trim() ? { pattern: a.pattern.trim() } : {})
          }
        }),
      participantRoles: roles
        .filter(r => r.propertyIri.trim() && r.targetClassIri.trim())
        .map(r => {
          const card = parseCardinalityPreset(r.cardinality)
          return {
            propertyIri: r.propertyIri.trim(),
            label: r.label.trim() || r.propertyIri.trim(),
            targetClassIri: r.targetClassIri.trim(),
            minCount: card.minCount,
            maxCount: card.maxCount
          }
        })
    }
    await onApplyOps([op])
  }

  async function saveMappingBinding(): Promise<void> {
    if (!selectedNode || !selectedRelationId.trim() || !subjectTemplate.trim()) return
    const cols = new Set<string>(templateSlots)
    const propertyBindings: Record<string, unknown>[] = []

    for (const a of attributes) {
      const col = columnBindings[a.propertyIri]?.trim()
      if (!a.propertyIri.trim() || !col) continue
      cols.add(col)
      propertyBindings.push({
        propertyIri: a.propertyIri.trim(),
        column: col,
        datatypeIri: a.datatypeIri,
        objectProperty: false
      })
    }
    for (const extra of extraLiteralBindings) {
      if (!extra.propertyIri.trim() || !extra.column.trim()) continue
      cols.add(extra.column.trim())
      const dt = extra.datatypeIri.trim()
      propertyBindings.push({
        propertyIri: extra.propertyIri.trim(),
        column: extra.column.trim(),
        datatypeIri: dt === 'http://www.w3.org/2000/01/rdf-schema#Literal' ? '' : dt,
        objectProperty: false
      })
    }
    // Preserve & persist all object-property foreign-key target IRI templates losslessly
    for (const ob of objectBindings) {
      const prop = ob.propertyIri.trim()
      const tmpl = ob.targetIriTemplate.trim()
      if (!prop || !tmpl) continue
      for (const slot of extractTemplateSlots(tmpl)) cols.add(slot)
      propertyBindings.push({
        propertyIri: prop,
        column: '',
        datatypeIri: '',
        objectProperty: true,
        targetIriTemplate: tmpl
      })
    }

    const selectList = cols.size > 0 ? Array.from(cols).join(', ') : '*'
    const whereTrim = whereClause.trim()
    const sql = whereTrim
      ? `SELECT ${selectList} FROM ${selectedRelationId} WHERE ${whereTrim}`
      : `SELECT ${selectList} FROM ${selectedRelationId}`
    await onApplyOps([
      {
        op: 'UPSERT_MAPPING',
        mappingId: mappingId.trim() || `map_${slugify(selectedNode.label)}`,
        classIri: selectedNode.iri,
        subjectTemplate: subjectTemplate.trim(),
        sourceSql: sql,
        propertyBindings
      }
    ])
  }

  async function saveEdgeChanges(): Promise<void> {
    if (!selectedEdge || selectedEdge.edgeKind === 'SUBCLASS_OF') return
    const card = parseCardinalityPreset(edgeCard)
    await onApplyOps([
      {
        op: 'UPSERT_OBJECT_PROPERTY',
        iri: selectedEdge.propertyIri,
        label: edgeLabel.trim() || selectedEdge.label,
        domainIri: edgeDomain,
        rangeIri: edgeRange,
        reifiedRole: selectedEdge.edgeKind === 'REIFIED_ROLE',
        minCount: card.minCount,
        maxCount: card.maxCount
      }
    ])
  }

  async function removeSubclassEdge(edge: ConceptEdge): Promise<void> {
    const srcNode = scene.nodes.find(n => n.iri === edge.source)
    if (!srcNode) return
    const nextSupers = (srcNode.superClassIris ?? []).filter(iri => iri !== edge.target)
    await onApplyOps([
      {
        op: 'UPSERT_CLASS',
        iri: srcNode.iri,
        nodeKind: srcNode.nodeKind,
        label: srcNode.label,
        description: srcNode.description ?? '',
        superClassIris: nextSupers
      }
    ])
  }

  async function runSqlPreview(): Promise<void> {
    if (!selectedNode) return
    setSqlPreviewBusy(true)
    setSqlPreviewError('')
    try {
      const res = (await request('modeler-sql-preview', { classIri: selectedNode.iri })) as {
        ok: boolean
        plan?: string
        message?: string
      }
      if (res.ok && res.plan) {
        setSqlPreview(res.plan)
      } else {
        setSqlPreviewError(res.message ?? t('Could not generate SQL plan.', '无法生成 SQL 改写计划。'))
      }
    } finally {
      setSqlPreviewBusy(false)
    }
  }

  const liveClasses = scene.nodes.filter(n => n.diffStatus !== 'REMOVED')

  if (selectedEdge) {
    const isSubclass = selectedEdge.edgeKind === 'SUBCLASS_OF'
    return (
      <aside
        className={`flex flex-col gap-3 bg-card/50 p-3.5 text-xs ${stacked ? '' : 'h-full min-h-0 overflow-y-auto border-l border-border'}`}
        data-modeler-inspector=""
      >
        <div>
          <div className="text-[10px] font-medium uppercase tracking-wide text-muted-foreground">
            {isSubclass
              ? t('Subclass Hierarchy (rdfs:subClassOf)', '继承关系 (rdfs:subClassOf)')
              : selectedEdge.edgeKind === 'REIFIED_ROLE'
                ? t('Reified Role Link', '多元关系角色边')
                : t('Object Relationship', '对象关系')}
          </div>
          <h3 className="mt-0.5 break-words text-sm font-semibold">{selectedEdge.label}</h3>
          <p className="break-all font-mono text-[10px] text-muted-foreground">{selectedEdge.propertyIri}</p>
        </div>

        {isSubclass ? (
          <div className="space-y-1.5 rounded-lg border border-border bg-background/60 p-2.5 text-[11px]">
            <div className="flex justify-between gap-2">
              <span className="text-muted-foreground">{t('Subclass', '子类')}</span>
              <span className="truncate font-mono">{shortIri(selectedEdge.source)}</span>
            </div>
            <div className="flex justify-between gap-2">
              <span className="text-muted-foreground">{t('Superclass', '父类')}</span>
              <span className="truncate font-mono">{shortIri(selectedEdge.target)}</span>
            </div>
          </div>
        ) : (
          <section className="space-y-2 rounded-lg border border-border bg-background/60 p-2.5">
            <label className="block space-y-1 text-[11px]">
              <span className="text-muted-foreground">{t('Display label', '显示名称')}</span>
              <Input
                className="h-7 text-xs"
                value={edgeLabel}
                onChange={e => setEdgeLabel(e.target.value)}
                disabled={selectedEdge.diffStatus === 'REMOVED'}
              />
            </label>
            <label className="block space-y-1 text-[11px]">
              <span className="text-muted-foreground">{t('Domain class', '定义域类')}</span>
              <select
                className="block h-7 w-full rounded-md border border-border bg-card px-2 text-xs"
                value={edgeDomain}
                onChange={e => setEdgeDomain(e.target.value)}
                disabled={selectedEdge.diffStatus === 'REMOVED'}
              >
                {liveClasses.map(c => (
                  <option key={c.iri} value={c.iri}>{c.label} ({c.prefixedName})</option>
                ))}
              </select>
            </label>
            <label className="block space-y-1 text-[11px]">
              <span className="text-muted-foreground">{t('Range class', '值域类')}</span>
              <select
                className="block h-7 w-full rounded-md border border-border bg-card px-2 text-xs"
                value={edgeRange}
                onChange={e => setEdgeRange(e.target.value)}
                disabled={selectedEdge.diffStatus === 'REMOVED'}
              >
                {liveClasses.map(c => (
                  <option key={c.iri} value={c.iri}>{c.label} ({c.prefixedName})</option>
                ))}
              </select>
            </label>
            <label className="block space-y-1 text-[11px]">
              <span className="text-muted-foreground">{t('Cardinality (OWL + SHACL)', '基数约束')}</span>
              <select
                className="block h-7 w-full rounded-md border border-border bg-card px-2 text-xs"
                value={edgeCard}
                onChange={e => setEdgeCard(e.target.value)}
                disabled={selectedEdge.diffStatus === 'REMOVED'}
              >
                <option value="0..*">0..*</option>
                <option value="0..1">0..1</option>
                <option value="1..1">1..1</option>
                <option value="1..*">1..*</option>
              </select>
            </label>
            {selectedEdge.diffStatus !== 'REMOVED' ? (
              <Button type="button" size="sm" className="w-full" disabled={busy} onClick={() => void saveEdgeChanges()}>
                <Save size={13} />
                {t('Stage relationship edit', '暂存关系修改')}
              </Button>
            ) : null}
          </section>
        )}

        {selectedEdge.diffStatus === 'REMOVED' ? (
          <Button
            type="button"
            size="sm"
            variant="outline"
            disabled={busy}
            data-modeler-restore-item=""
            onClick={() =>
              void onApplyOps([{ op: 'RESTORE_EDGE', propertyIri: selectedEdge.propertyIri }])
            }
          >
            <RotateCcw size={13} />
            {t('Restore relationship', '恢复此关系')}
          </Button>
        ) : isSubclass ? (
          <Button
            type="button"
            size="sm"
            variant="outline"
            className="text-destructive hover:text-destructive"
            disabled={busy}
            onClick={() => void removeSubclassEdge(selectedEdge)}
          >
            <Trash2 size={13} />
            {t('Remove inheritance', '移除继承关系')}
          </Button>
        ) : (
          <Button
            type="button"
            size="sm"
            variant="outline"
            className="text-destructive hover:text-destructive"
            disabled={busy}
            onClick={() =>
              void onApplyOps([{ op: 'REMOVE_OBJECT_PROPERTY', iri: selectedEdge.propertyIri }])
            }
          >
            <Trash2 size={13} />
            {t('Remove relationship', '移除对象关系')}
          </Button>
        )}
      </aside>
    )
  }

  if (!selectedNode) {
    return (
      <aside className={`flex flex-col justify-center bg-card/50 p-4 text-center text-xs text-muted-foreground ${stacked ? '' : 'h-full min-h-0 overflow-y-auto border-l border-border'}`} data-modeler-inspector="">
        {t(
          'Select an entity class, N-ary relation, or relationship edge to edit ontology axioms, dual OWL/SHACL cardinalities, or Lens bindings.',
          '请在画布或左侧资产树中选择实体类、多元关系或关系连线，以编辑本体公理、OWL/SHACL 双轨基数约束及虚拟视图映射。'
        )}
      </aside>
    )
  }

  const candidateSupers = liveClasses.filter(c => c.iri !== selectedNode.iri)
  const relColumns = activeRelation?.columns ?? []
  const objectPropOptions = scene.objectProperties ?? []

  return (
    <aside className={`flex flex-col gap-3.5 bg-card/50 p-3.5 text-xs ${stacked ? '' : 'h-full min-h-0 overflow-y-auto border-l border-border'}`} data-modeler-inspector="">
      <div className="space-y-1">
        <div className="flex items-center justify-between gap-2">
          <span className={`rounded border px-1.5 py-0.5 text-[10px] font-medium ${
            selectedNode.nodeKind === 'REIFIED_RELATION_CLASS'
              ? 'border-indigo-500/45 bg-indigo-500/12 text-indigo-700 dark:text-indigo-300'
              : 'border-border bg-muted text-muted-foreground'
          }`}>
            {selectedNode.nodeKind === 'REIFIED_RELATION_CLASS'
              ? t('N-ary Relation Class', '多元关系类')
              : t('Entity Class', '实体类')}
          </span>
          {graphAvailable && selectedNode.diffStatus !== 'REMOVED' ? (
            <Button
              type="button"
              size="sm"
              variant="ghost"
              className="h-6 px-2 text-[11px]"
              data-modeler-explore-instances=""
              onClick={() => onExploreInstances(selectedNode.label)}
            >
              <Compass size={12} />
              {t('Explore Instances', '探索该类实例')}
            </Button>
          ) : null}
        </div>
        <h3 className="break-words text-sm font-semibold">{selectedNode.label}</h3>
        <p className="break-all font-mono text-[10px] text-muted-foreground">{selectedNode.iri}</p>
      </div>

      {selectedNode.diffStatus === 'REMOVED' ? (
        <Button
          type="button"
          size="sm"
          variant="outline"
          disabled={busy}
          data-modeler-restore-item=""
          onClick={() => void onApplyOps([{ op: 'RESTORE_CLASS', iri: selectedNode.iri }])}
        >
          <RotateCcw size={13} />
          {t('Restore concept', '恢复此项')}
        </Button>
      ) : (
        <>
          <section className="space-y-2 rounded-lg border border-border bg-background/60 p-2.5">
            <label className="block space-y-1 text-[11px]">
              <span className="text-muted-foreground">{t('Display label', '显示名称')}</span>
              <Input className="h-7 text-xs" value={label} onChange={e => setLabel(e.target.value)} />
            </label>
            <label className="block space-y-1 text-[11px]">
              <span className="text-muted-foreground">{t('Concept kind', '概念类型')}</span>
              <select
                className="block h-7 w-full rounded-md border border-border bg-card px-2 text-xs"
                value={nodeKind}
                onChange={e => setNodeKind(e.target.value as 'ENTITY_CLASS' | 'REIFIED_RELATION_CLASS')}
              >
                <option value="ENTITY_CLASS">{t('Entity class', '实体类')}</option>
                <option value="REIFIED_RELATION_CLASS">{t('N-ary reified relation', '多元关系类 (Reified)')}</option>
              </select>
            </label>
            <label className="block space-y-1 text-[11px]">
              <span className="text-muted-foreground">{t('Description', '描述说明')}</span>
              <Textarea className="min-h-14 text-xs" value={description} onChange={e => setDescription(e.target.value)} />
            </label>

            {/* Multi-select class chip combobox replacing comma-separated superclass IRIs */}
            <div className="space-y-1 text-[11px]">
              <span className="text-muted-foreground">{t('Superclasses', '继承父类')}</span>
              <div className="flex flex-wrap items-center gap-1">
                {superClassList.map(supIri => {
                  const found = scene.nodes.find(n => n.iri === supIri)
                  return (
                    <Badge key={supIri} variant="secondary" className="gap-1 pr-1 text-[10px]">
                      <span>{found ? found.label : shortIri(supIri)}</span>
                      <button
                        type="button"
                        className="opacity-70 hover:opacity-100"
                        onClick={() => setSuperClassList(prev => prev.filter(item => item !== supIri))}
                        aria-label={`Remove superclass ${supIri}`}
                      >
                        <X size={10} />
                      </button>
                    </Badge>
                  )
                })}
                <Popover open={superPickerOpen} onOpenChange={setSuperPickerOpen}>
                  <PopoverTrigger asChild>
                    <Button type="button" size="sm" variant="outline" className="h-6 px-2 text-[10px]">
                      <Plus size={10} />
                      {t('Pick superclass', '选择父类')}
                    </Button>
                  </PopoverTrigger>
                  <PopoverContent className="w-64 p-0" align="start">
                    <Command>
                      <CommandInput placeholder={t('Search classes…', '检索类…')} />
                      <CommandList>
                        <CommandEmpty>{t('No matching class.', '无匹配类。')}</CommandEmpty>
                        <CommandGroup>
                          {candidateSupers.map(c => {
                            const active = superClassList.includes(c.iri)
                            return (
                              <CommandItem
                                key={c.iri}
                                value={`${c.label} ${c.prefixedName}`}
                                onSelect={() => {
                                  setSuperClassList(prev =>
                                    prev.includes(c.iri) ? prev.filter(x => x !== c.iri) : [...prev, c.iri]
                                  )
                                }}
                              >
                                <Check className={`mr-2 size-3.5 ${active ? 'opacity-100' : 'opacity-0'}`} />
                                <span className="truncate text-xs">{c.label}</span>
                                <span className="ml-auto font-mono text-[9px] text-muted-foreground">{c.prefixedName}</span>
                              </CommandItem>
                            )
                          })}
                        </CommandGroup>
                      </CommandList>
                    </Command>
                  </PopoverContent>
                </Popover>
              </div>
            </div>

            {/* Attributes + Dual OWL/SHACL Cardinality */}
            <div className="space-y-1.5 border-t border-border/70 pt-2">
              <div className="flex items-center justify-between">
                <span className="text-[11px] font-semibold">{t('Data attributes (OWL + SHACL)', '数据属性（OWL + SHACL 双轨）')}</span>
                <Button
                  type="button"
                  size="sm"
                  variant="ghost"
                  className="h-6 px-1.5 text-[10px]"
                  onClick={() => {
                    const ns = primaryNs.endsWith('#') || primaryNs.endsWith('/') ? primaryNs : `${primaryNs}#`
                    const taken = attributes.map(a => a.propertyIri)
                    const draftLabel = `attribute ${attributes.length + 1}`
                    const iri = ensureUniqueIri(`${ns}${deriveIriLocalSlug(draftLabel, 'camelCase')}`, taken)
                    setAttributes(prev => [
                      ...prev,
                      {
                        propertyIri: iri,
                        iriCustomized: false,
                        label: '',
                        datatypeIri: XSD_DATATYPES[0].iri,
                        cardinality: '0..*',
                        minInclusive: '',
                        maxInclusive: '',
                        minLength: '',
                        maxLength: '',
                        inValues: [],
                        message: '',
                        pattern: ''
                      }
                    ])
                  }}
                >
                  <Plus size={11} />
                  {t('Add', '添加')}
                </Button>
              </div>
              {attributes.map((attr, idx) => (
                <div key={`attr-${idx}`} className="space-y-1.5 rounded border border-border/80 bg-card p-2">
                  <div className="flex items-center gap-1">
                    <Input
                      className="h-6 flex-1 text-[11px]"
                      value={attr.label}
                      placeholder={t('Display label (auto IRI)', '属性名称（自动推导 IRI）')}
                      onChange={e => {
                        const val = e.target.value
                        const next = [...attributes]
                        const ns = primaryNs.endsWith('#') || primaryNs.endsWith('/') ? primaryNs : `${primaryNs}#`
                        const otherIris = attributes.filter((_, i) => i !== idx).map(a => a.propertyIri)
                        next[idx] = {
                          ...attr,
                          label: val,
                          propertyIri: attr.iriCustomized
                            ? attr.propertyIri
                            : ensureUniqueIri(`${ns}${deriveIriLocalSlug(val || `attr_${idx + 1}`, 'camelCase')}`, otherIris)
                        }
                        setAttributes(next)
                      }}
                    />
                    <select
                      className="h-6 rounded border border-border bg-background px-1 text-[10px]"
                      value={attr.cardinality}
                      onChange={e => {
                        const next = [...attributes]
                        next[idx] = { ...attr, cardinality: e.target.value }
                        setAttributes(next)
                      }}
                    >
                      <option value="0..*">0..*</option>
                      <option value="0..1">0..1</option>
                      <option value="1..1">1..1</option>
                      <option value="1..*">1..*</option>
                    </select>
                    <select
                      className="h-6 rounded border border-border bg-background px-1 font-mono text-[9px]"
                      value={attr.datatypeIri}
                      onChange={e => {
                        const next = [...attributes]
                        next[idx] = { ...attr, datatypeIri: e.target.value }
                        setAttributes(next)
                      }}
                    >
                      {XSD_DATATYPES.map(dt => (
                        <option key={dt.iri} value={dt.iri}>{dt.label}</option>
                      ))}
                    </select>
                    <button
                      type="button"
                      className="rounded p-1 text-muted-foreground hover:text-destructive"
                      aria-label={t(`Delete attribute ${attr.label || idx + 1}`, `删除属性 ${attr.label || idx + 1}`)}
                      onClick={() => setAttributes(prev => prev.filter((_, i) => i !== idx))}
                    >
                      <Trash2 size={11} />
                    </button>
                  </div>

                  <AutoIriInput
                    labelValue={attr.label}
                    iriValue={attr.propertyIri}
                    onIriChange={nextIri => {
                      const next = [...attributes]
                      next[idx] = { ...attr, propertyIri: nextIri, iriCustomized: true }
                      setAttributes(next)
                    }}
                    namespace={primaryNs}
                    prefix={primaryPrefix}
                    casing="camelCase"
                    chinese={chinese}
                    dataTestId={`attr-${idx}`}
                  />

                  <details className="rounded border border-border/60 bg-background/50 px-1.5 py-1 text-[10px]">
                    <summary className="cursor-pointer text-muted-foreground">
                      {t('SHACL constraints', 'SHACL 约束')}
                    </summary>
                    <div className="mt-1.5 space-y-1">
                      <div className="grid grid-cols-3 gap-1">
                        <Input
                          className="h-6 text-[9px]"
                          placeholder="min"
                          value={attr.minInclusive}
                          onChange={e => {
                            const next = [...attributes]
                            next[idx] = { ...attr, minInclusive: e.target.value }
                            setAttributes(next)
                          }}
                        />
                        <Input
                          className="h-6 text-[9px]"
                          placeholder="max"
                          value={attr.maxInclusive}
                          onChange={e => {
                            const next = [...attributes]
                            next[idx] = { ...attr, maxInclusive: e.target.value }
                            setAttributes(next)
                          }}
                        />
                        <Input
                          className="h-6 text-[9px]"
                          placeholder="regex"
                          value={attr.pattern}
                          onChange={e => {
                            const next = [...attributes]
                            next[idx] = { ...attr, pattern: e.target.value }
                            setAttributes(next)
                          }}
                        />
                      </div>
                      <div className="grid grid-cols-2 gap-1">
                        <Input
                          className="h-6 text-[9px]"
                          placeholder="minLength"
                          value={attr.minLength}
                          onChange={e => {
                            const next = [...attributes]
                            next[idx] = { ...attr, minLength: e.target.value }
                            setAttributes(next)
                          }}
                        />
                        <Input
                          className="h-6 text-[9px]"
                          placeholder="maxLength"
                          value={attr.maxLength}
                          onChange={e => {
                            const next = [...attributes]
                            next[idx] = { ...attr, maxLength: e.target.value }
                            setAttributes(next)
                          }}
                        />
                      </div>
                      <div className="space-y-1">
                        <div className="flex flex-wrap gap-1">
                          {attr.inValues.map((val, vi) => (
                            <Badge key={`${val}-${vi}`} variant="outline" className="gap-0.5 px-1 text-[9px]">
                              {val}
                              <button
                                type="button"
                                onClick={() => {
                                  const next = [...attributes]
                                  next[idx] = { ...attr, inValues: attr.inValues.filter((_, j) => j !== vi) }
                                  setAttributes(next)
                                }}
                              >
                                <X size={8} />
                              </button>
                            </Badge>
                          ))}
                        </div>
                        <div className="flex gap-1">
                          <Input
                            className="h-6 flex-1 text-[9px]"
                            placeholder={t('Add sh:in allowed value…', '添加 sh:in 枚举值…')}
                            value={enumDrafts[idx] ?? ''}
                            onChange={e => setEnumDrafts(prev => ({ ...prev, [idx]: e.target.value }))}
                            onKeyDown={e => {
                              if (e.key === 'Enter') {
                                e.preventDefault()
                                const v = (enumDrafts[idx] ?? '').trim()
                                if (!v || attr.inValues.includes(v)) return
                                const next = [...attributes]
                                next[idx] = { ...attr, inValues: [...attr.inValues, v] }
                                setAttributes(next)
                                setEnumDrafts(prev => ({ ...prev, [idx]: '' }))
                              }
                            }}
                          />
                          <Button
                            type="button"
                            size="sm"
                            variant="outline"
                            className="h-6 px-1.5 text-[9px]"
                            onClick={() => {
                              const v = (enumDrafts[idx] ?? '').trim()
                              if (!v || attr.inValues.includes(v)) return
                              const next = [...attributes]
                              next[idx] = { ...attr, inValues: [...attr.inValues, v] }
                              setAttributes(next)
                              setEnumDrafts(prev => ({ ...prev, [idx]: '' }))
                            }}
                          >
                            +
                          </Button>
                        </div>
                      </div>
                      <Input
                        className="h-6 text-[9px]"
                        placeholder={t('sh:message validation message', 'sh:message 校验错误提示')}
                        value={attr.message}
                        onChange={e => {
                          const next = [...attributes]
                          next[idx] = { ...attr, message: e.target.value }
                          setAttributes(next)
                        }}
                      />
                    </div>
                  </details>
                </div>
              ))}
            </div>

            {/* Participant Roles for N-ary Reified Relation */}
            {nodeKind === 'REIFIED_RELATION_CLASS' ? (
              <div className="space-y-1.5 border-t border-border/70 pt-2">
                <div className="flex items-center justify-between">
                  <span className="text-[11px] font-semibold text-indigo-700 dark:text-indigo-300">
                    {t('Participant roles', '参与角色')}
                  </span>
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    className="h-6 px-1.5 text-[10px]"
                    onClick={() => {
                      const ns = primaryNs.endsWith('#') || primaryNs.endsWith('/') ? primaryNs : `${primaryNs}#`
                      const taken = roles.map(r => r.propertyIri)
                      const draftLabel = `role ${roles.length + 1}`
                      setRoles(prev => [
                        ...prev,
                        {
                          propertyIri: ensureUniqueIri(`${ns}${deriveIriLocalSlug(draftLabel, 'camelCase')}`, taken),
                          iriCustomized: false,
                          label: '',
                          targetClassIri: candidateSupers[0]?.iri ?? '',
                          cardinality: '1..1'
                        }
                      ])
                    }}
                  >
                    <Plus size={11} />
                    {t('Add role', '添加角色')}
                  </Button>
                </div>
                {roles.map((role, idx) => (
                  <div key={`role-${idx}`} className="space-y-1 rounded border border-indigo-500/30 bg-indigo-500/5 p-2">
                    <div className="flex items-center gap-1">
                      <Input
                        className="h-6 flex-1 text-[11px]"
                        placeholder={t('Role label', '角色名称')}
                        value={role.label}
                        onChange={e => {
                          const val = e.target.value
                          const next = [...roles]
                          const ns = primaryNs.endsWith('#') || primaryNs.endsWith('/') ? primaryNs : `${primaryNs}#`
                          const otherIris = roles.filter((_, i) => i !== idx).map(r => r.propertyIri)
                          next[idx] = {
                            ...role,
                            label: val,
                            propertyIri: role.iriCustomized
                              ? role.propertyIri
                              : ensureUniqueIri(`${ns}${deriveIriLocalSlug(val || `role_${idx + 1}`, 'camelCase')}`, otherIris)
                          }
                          setRoles(next)
                        }}
                      />
                      <select
                        className="h-6 rounded border border-border bg-background px-1 text-[10px]"
                        value={role.cardinality}
                        onChange={e => {
                          const next = [...roles]
                          next[idx] = { ...role, cardinality: e.target.value }
                          setRoles(next)
                        }}
                      >
                        <option value="1..1">1..1</option>
                        <option value="0..1">0..1</option>
                        <option value="1..*">1..*</option>
                        <option value="0..*">0..*</option>
                      </select>
                      <button
                        type="button"
                        className="rounded p-1 text-muted-foreground hover:text-destructive"
                        aria-label={t(`Delete role ${role.label || idx + 1}`, `删除角色 ${role.label || idx + 1}`)}
                        onClick={() => setRoles(prev => prev.filter((_, i) => i !== idx))}
                      >
                        <Trash2 size={11} />
                      </button>
                    </div>
                    <select
                      className="block h-6 w-full rounded border border-border bg-background px-1.5 text-[10px]"
                      value={role.targetClassIri}
                      onChange={e => {
                        const next = [...roles]
                        next[idx] = { ...role, targetClassIri: e.target.value }
                        setRoles(next)
                      }}
                    >
                      <option value="">{t('Choose participant class…', '选择参与类…')}</option>
                      {candidateSupers.map(n => (
                        <option key={n.iri} value={n.iri}>{n.label} ({n.prefixedName})</option>
                      ))}
                    </select>
                  </div>
                ))}
              </div>
            ) : null}

            <div className="flex gap-2 pt-1">
              <Button type="button" size="sm" className="flex-1" disabled={busy} data-modeler-save-class="" onClick={() => void saveClassChanges()}>
                <Save size={13} />
                {t('Stage concept', '暂存概念修改')}
              </Button>
              <Button
                type="button"
                size="sm"
                variant="outline"
                className="text-destructive hover:text-destructive"
                disabled={busy}
                onClick={() => void onApplyOps([{ op: 'REMOVE_CLASS', iri: selectedNode.iri }])}
              >
                <Trash2 size={13} />
              </Button>
            </div>
          </section>

          {/* Virtual Mapping Binding Form (Base Tables + Phase 2 Ontop Lenses) */}
          <section className="space-y-2 rounded-lg border border-border bg-background/60 p-2.5" data-modeler-mapping-form="">
            <div className="flex items-center justify-between gap-2">
              <span className="inline-flex items-center gap-1 text-[11px] font-semibold">
                {activeRelation?.sourceType === 'ONTOP_LENS' ? <Layers size={12} className="text-sky-600" /> : <Database size={12} />}
                {t('Virtual Mapping (Tables & Lenses)', '虚拟映射（物理表与 Lenses）')}
              </span>
              <Button
                type="button"
                size="sm"
                variant="ghost"
                className="h-6 px-1.5 text-[10px]"
                disabled={sqlPreviewBusy}
                data-modeler-sql-preview=""
                onClick={() => void runSqlPreview()}
              >
                <Braces size={11} />
                {t('SQL Plan', 'SQL 预览')}
              </Button>
            </div>

            {scene.mappingFormat === 'r2rml' ? (
              <div className="space-y-2 rounded border border-border bg-muted/30 p-2 text-[10px]" data-modeler-r2rml-summary="">
                <p className="text-muted-foreground">
                  {t(
                    'This project uses R2RML mapping format. Review parsed TriplesMaps below or edit raw R2RML in Advanced Source.',
                    '当前项目采用 R2RML 映射格式。下方展示解析摘要，如需修改可在高级源码抽屉编辑。'
                  )}
                </p>
                {scene.mappings.length > 0 ? (
                  <div className="max-h-36 overflow-auto rounded border border-border bg-background">
                    <table className="w-full text-left text-[10px]">
                      <thead className="border-b border-border bg-muted/50 text-muted-foreground">
                        <tr>
                          <th className="px-1.5 py-1">ID</th>
                          <th className="px-1.5 py-1">{t('Relation', '源关系')}</th>
                          <th className="px-1.5 py-1">{t('Bindings', '绑定数')}</th>
                        </tr>
                      </thead>
                      <tbody>
                        {scene.mappings.map(m => (
                          <tr key={m.mappingId} className="border-b border-border/50 last:border-0">
                            <td className="px-1.5 py-1 font-mono">{m.mappingId}</td>
                            <td className="px-1.5 py-1 font-mono">{m.relationRef || '—'}</td>
                            <td className="px-1.5 py-1 font-mono">{m.propertyBindings.length}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                ) : null}
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  className="h-6 w-full text-[10px]"
                  onClick={() => {
                    setRawRole('mapping')
                    setRawOpen(true)
                  }}
                >
                  {t('Open in Advanced Source', '在高级源码中打开')}
                </Button>
              </div>
            ) : (
              <>
                <label className="block space-y-1 text-[11px]">
                  <span className="text-muted-foreground">{t('Source relation', '源关系（物理表 / Ontop Lens）')}</span>
                  <select
                    className="block h-7 w-full rounded-md border border-border bg-card px-2 text-[11px]"
                    value={selectedRelationId}
                    onChange={e => setSelectedRelationId(e.target.value)}
                  >
                    <option value="">{t('Choose a table or Lens…', '选择物理表或虚拟视图…')}</option>
                    {catalog?.relations.some(r => r.sourceType === 'ONTOP_LENS') ? (
                      <optgroup label={t('Ontop Lenses Views', 'Ontop Lenses 视图')}>
                        {catalog.relations
                          .filter(r => r.sourceType === 'ONTOP_LENS')
                          .map(r => (
                            <option key={r.id} value={r.id}>
                              {r.label} ({r.lensType}) · {r.id}
                            </option>
                          ))}
                      </optgroup>
                    ) : null}
                    {catalog?.relations.some(r => r.sourceType === 'BASE_TABLE') ? (
                      <optgroup label={t('Physical JDBC / DuckDB Tables', '物理 JDBC / DuckDB 基表')}>
                        {catalog.relations
                          .filter(r => r.sourceType === 'BASE_TABLE')
                          .map(r => (
                            <option key={r.id} value={r.id}>
                              {r.label} · {r.id}
                            </option>
                          ))}
                      </optgroup>
                    ) : null}
                    {selectedRelationId && !activeRelation ? (
                      <option value={selectedRelationId}>{selectedRelationId}</option>
                    ) : null}
                  </select>
                </label>

                <label className="block space-y-1 text-[11px]">
                  <span className="text-muted-foreground">{t('Mapping ID', '映射规则 ID')}</span>
                  <Input className="h-7 font-mono text-[10px]" value={mappingId} onChange={e => setMappingId(e.target.value)} />
                </label>

                <label className="block space-y-1 text-[11px]">
                  <span className="text-muted-foreground">{t('Subject IRI template ({col})', '主体复合 IRI 模板')}</span>
                  <Input
                    className="h-7 font-mono text-[10px]"
                    value={subjectTemplate}
                    onChange={e => setSubjectTemplate(e.target.value)}
                  />
                </label>

                {relColumns.length > 0 ? (
                  <div className="flex flex-wrap gap-1">
                    {relColumns.map(col => (
                      <button
                        key={col.name}
                        type="button"
                        onClick={() => setSubjectTemplate(prev => `${prev}/{${col.name}}`)}
                        className={`rounded border px-1.5 py-0.5 font-mono text-[9px] hover:bg-accent ${
                          col.key
                            ? 'border-sky-500/45 bg-sky-500/10 text-sky-700 dark:text-sky-300'
                            : 'border-border bg-card text-muted-foreground'
                        }`}
                      >
                        {col.key ? `PK:${col.name}` : col.name}
                      </button>
                    ))}
                  </div>
                ) : null}

                {activeRelation && activeRelation.keyColumns.length > 0 ? (
                  <div
                    data-modeler-key-coverage={missingKeyCols.length === 0 ? 'complete' : 'incomplete'}
                    className={`flex items-start gap-1.5 rounded border px-2 py-1 text-[10px] ${
                      missingKeyCols.length === 0
                        ? 'border-emerald-500/35 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
                        : 'border-amber-500/45 bg-amber-500/10 text-amber-700 dark:text-amber-300'
                    }`}
                  >
                    {missingKeyCols.length === 0 ? (
                      <CheckCircle2 size={12} className="mt-0.5 shrink-0" />
                    ) : (
                      <TriangleAlert size={12} className="mt-0.5 shrink-0" />
                    )}
                    <span>
                      {missingKeyCols.length === 0
                        ? t('All key determinants covered in IRI template.', '主语模板已完整覆盖主键/唯一键决定簇。')
                        : t(
                            `Missing key column(s) in IRI template: ${missingKeyCols.join(', ')}`,
                            `主语模板缺少键列：${missingKeyCols.join('、')}`
                          )}
                    </span>
                  </div>
                ) : null}

                {attributes.length > 0 ? (
                  <div className="space-y-1 border-t border-border/70 pt-1.5">
                    <div className="text-[10px] font-medium text-muted-foreground">
                      {t('Property-to-column bindings', '数据属性列绑定')}
                    </div>
                    {attributes.map(attr => {
                      const currentVal = columnBindings[attr.propertyIri] ?? ''
                      return (
                        <div key={attr.propertyIri} className="grid grid-cols-[minmax(0,1fr)_minmax(0,1fr)] items-center gap-1.5">
                          <span className="truncate text-[10px]" title={attr.propertyIri}>{attr.label || shortIri(attr.propertyIri)}</span>
                          {relColumns.length > 0 ? (
                            <select
                              className="h-6 rounded border border-border bg-card px-1 font-mono text-[9px]"
                              value={currentVal}
                              onChange={e =>
                                setColumnBindings(prev => ({ ...prev, [attr.propertyIri]: e.target.value }))
                              }
                            >
                              <option value="">{t('(unmapped)', '(未绑定)')}</option>
                              {relColumns.map(c => (
                                <option key={c.name} value={c.name}>{c.name}</option>
                              ))}
                              {currentVal && !relColumns.some(c => c.name === currentVal) ? (
                                <option value={currentVal}>{currentVal}</option>
                              ) : null}
                            </select>
                          ) : (
                            <Input
                              className="h-6 font-mono text-[9px]"
                              placeholder={t('column', '列名')}
                              value={currentVal}
                              onChange={e =>
                                setColumnBindings(prev => ({ ...prev, [attr.propertyIri]: e.target.value }))
                              }
                            />
                          )}
                        </div>
                      )
                    })}
                  </div>
                ) : null}

                {/* Preserved & editable Object-Property (Foreign Key) Bindings */}
                <div className="space-y-1.5 border-t border-border/70 pt-1.5" data-modeler-object-bindings="">
                  <div className="flex items-center justify-between">
                    <span className="inline-flex items-center gap-1 text-[10px] font-medium text-muted-foreground">
                      <Link2 size={10} />
                      {t('Object-property (FK) bindings', '对象关系（外键 IRI）绑定')}
                    </span>
                    <Button
                      type="button"
                      size="sm"
                      variant="ghost"
                      className="h-5 px-1.5 text-[10px]"
                      onClick={() =>
                        setObjectBindings(prev => [
                          ...prev,
                          {
                            propertyIri: objectPropOptions[0]?.iri ?? '',
                            targetIriTemplate: `${defaultBaseNamespace(scene.prefixes)}item/{id}`
                          }
                        ])
                      }
                    >
                      <Plus size={10} />
                      {t('Add link', '添加链接')}
                    </Button>
                  </div>
                  {objectBindings.length === 0 ? (
                    <p className="text-[9px] text-muted-foreground">
                      {t('No foreign-key object-property bindings on this mapping.', '当前映射暂无对象关系外键绑定。')}
                    </p>
                  ) : null}
                  {objectBindings.map((ob, oi) => (
                    <div key={`ob-${oi}`} className="space-y-1 rounded border border-border/70 bg-card p-1.5">
                      <div className="flex items-center gap-1">
                        <select
                          className="h-6 flex-1 rounded border border-border bg-background px-1 text-[10px]"
                          value={ob.propertyIri}
                          onChange={e => {
                            const next = [...objectBindings]
                            next[oi] = { ...ob, propertyIri: e.target.value }
                            setObjectBindings(next)
                          }}
                        >
                          <option value="">{t('Select object property…', '选择对象关系…')}</option>
                          {objectPropOptions.map(op => (
                            <option key={op.iri} value={op.iri}>{op.label} ({op.prefixedName})</option>
                          ))}
                          {ob.propertyIri && !objectPropOptions.some(op => op.iri === ob.propertyIri) ? (
                            <option value={ob.propertyIri}>{shortIri(ob.propertyIri)}</option>
                          ) : null}
                        </select>
                        <button
                          type="button"
                          className="rounded p-0.5 text-muted-foreground hover:text-destructive"
                          aria-label={t('Remove object binding', '移除对象关系绑定')}
                          onClick={() => setObjectBindings(prev => prev.filter((_, j) => j !== oi))}
                        >
                          <Trash2 size={10} />
                        </button>
                      </div>
                      <Input
                        className="h-6 font-mono text-[9px]"
                        placeholder="https://example.org/item/{fk_col}"
                        value={ob.targetIriTemplate}
                        onChange={e => {
                          const next = [...objectBindings]
                          next[oi] = { ...ob, targetIriTemplate: e.target.value }
                          setObjectBindings(next)
                        }}
                      />
                      {relColumns.length > 0 ? (
                        <div className="flex flex-wrap gap-1">
                          {relColumns.slice(0, 10).map(col => (
                            <button
                              key={col.name}
                              type="button"
                              onClick={() => {
                                const next = [...objectBindings]
                                next[oi] = { ...ob, targetIriTemplate: `${ob.targetIriTemplate}{${col.name}}` }
                                setObjectBindings(next)
                              }}
                              className="rounded border border-border bg-muted/40 px-1 py-0.5 font-mono text-[8px] hover:bg-accent"
                            >
                              {`{${col.name}}`}
                            </button>
                          ))}
                        </div>
                      ) : null}
                    </div>
                  ))}
                </div>

                {extraLiteralBindings.length > 0 ? (
                  <div className="space-y-1 border-t border-border/70 pt-1.5 text-[9px] text-muted-foreground">
                    <span>
                      {t(
                        `Preserving ${extraLiteralBindings.length} additional mapped literal binding(s).`,
                        `将保留其余 ${extraLiteralBindings.length} 条已映射数据属性绑定。`
                      )}
                    </span>
                  </div>
                ) : null}

                <label className="block space-y-1 border-t border-border/70 pt-1.5 text-[11px]">
                  <span className="text-muted-foreground">{t('Optional SQL WHERE filter', '可选 SQL WHERE 过滤条件')}</span>
                  <Input
                    className="h-6 font-mono text-[9px]"
                    placeholder={t('e.g. status <> \'ARCHIVED\'', '例如 status <> \'ARCHIVED\'')}
                    value={whereClause}
                    onChange={e => setWhereClause(e.target.value)}
                  />
                </label>

                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  className="w-full"
                  disabled={busy || !selectedRelationId.trim()}
                  data-modeler-save-mapping=""
                  onClick={() => void saveMappingBinding()}
                >
                  <Save size={13} />
                  {t('Stage OBDA mapping', '暂存 OBDA 映射规则')}
                </Button>
              </>
            )}

            {sqlPreviewError ? (
              <p className="break-words text-[10px] text-destructive">{sqlPreviewError}</p>
            ) : null}
            {sqlPreview ? (
              <pre className="max-h-36 overflow-auto rounded border border-border bg-muted/40 p-2 font-mono text-[9px] leading-relaxed">
                {sqlPreview}
              </pre>
            ) : null}
          </section>

          {/* Collapsible Advanced Raw Editor */}
          <details
            className="rounded-lg border border-border bg-background/60 p-2"
            open={rawOpen}
            onToggle={e => setRawOpen((e.target as HTMLDetailsElement).open)}
          >
            <summary className="cursor-pointer text-[11px] font-medium">
              {t('Advanced raw editor (.ttl / .obda)', '高级源码编辑（.ttl / .obda）')}
            </summary>
            {rawOpen ? (
              <div className="mt-2 space-y-2">
                <div className="flex gap-1">
                  {(['ontology', 'mapping', 'shapes'] as const).map(r => (
                    <button
                      key={r}
                      type="button"
                      onClick={() => setRawRole(r)}
                      className={`rounded border px-2 py-0.5 text-[10px] ${
                        rawRole === r ? 'border-primary/60 bg-primary/10 font-medium' : 'border-border text-muted-foreground'
                      }`}
                    >
                      {r === 'ontology' ? 'ontology.ttl' : r === 'shapes' ? 'shapes.ttl' : scene.mappingFormat}
                    </button>
                  ))}
                </div>
                <div className="h-44 overflow-hidden rounded border border-border">
                  <Editor
                    height="100%"
                    language="plaintext"
                    theme={monacoTheme}
                    value={rawText}
                    onChange={val => setRawText(val ?? '')}
                    options={{
                      minimap: { enabled: false },
                      wordWrap: 'on',
                      fontSize: 11,
                      scrollBeyondLastLine: false,
                      automaticLayout: true
                    }}
                  />
                </div>
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  className="w-full"
                  disabled={busy}
                  onClick={() => void onSaveRaw(rawRole, rawText)}
                >
                  <Save size={12} />
                  {t('Stage raw document', '暂存源码草稿')}
                </Button>
              </div>
            ) : null}
          </details>
        </>
      )}
    </aside>
  )
}

function extractWhereClause(sql: string): string {
  const m = /\bWHERE\b([\s\S]+)$/i.exec(sql)
  return m ? m[1].trim().replace(/;\s*$/, '') : ''
}

function slugify(value: string): string {
  const clean = value.toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_|_$/g, '')
  return clean || 'concept'
}

function shortIri(iri: string): string {
  const idx = Math.max(iri.lastIndexOf('#'), iri.lastIndexOf('/'))
  return idx >= 0 && idx + 1 < iri.length ? iri.substring(idx + 1) : iri
}
