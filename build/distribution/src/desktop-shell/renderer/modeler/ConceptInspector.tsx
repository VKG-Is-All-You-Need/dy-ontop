import { useEffect, useState } from 'react'
import Editor from '@monaco-editor/react'
import {
  Braces,
  CheckCircle2,
  Compass,
  Database,
  Layers,
  Plus,
  RotateCcw,
  Save,
  Trash2,
  TriangleAlert
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Textarea } from '@/components/ui/textarea'
import { useMonacoTheme } from '@/lib/editor/appearance/use-monaco-theme'
import '@/lib/editor/monaco/monaco-setup'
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
  label: string
  datatypeIri: string
  cardinality: string
  minInclusive: string
  maxInclusive: string
  pattern: string
}

type RoleDraft = {
  propertyIri: string
  label: string
  targetClassIri: string
  cardinality: string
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

  // Class / N-ary Relation form state
  const [label, setLabel] = useState('')
  const [description, setDescription] = useState('')
  const [nodeKind, setNodeKind] = useState<'ENTITY_CLASS' | 'REIFIED_RELATION_CLASS'>('ENTITY_CLASS')
  const [superClassIris, setSuperClassIris] = useState('')
  const [attributes, setAttributes] = useState<AttributeDraft[]>([])
  const [roles, setRoles] = useState<RoleDraft[]>([])

  // Mapping binding form state
  const [selectedRelationId, setSelectedRelationId] = useState('')
  const [mappingId, setMappingId] = useState('')
  const [subjectTemplate, setSubjectTemplate] = useState('')
  const [columnBindings, setColumnBindings] = useState<Record<string, string>>({})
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
    if (!selectedNode) return
    setLabel(selectedNode.label)
    setDescription(selectedNode.description ?? '')
    setNodeKind(selectedNode.nodeKind)
    setSuperClassIris(selectedNode.superClassIris.join(', '))
    setAttributes(
      selectedNode.attributes.map(a => ({
        propertyIri: a.propertyIri,
        label: a.label,
        datatypeIri: a.datatypeIri,
        cardinality: cardinalityPresetFromCounts(a.minCount, a.maxCount),
        minInclusive: a.minInclusive !== undefined ? String(a.minInclusive) : '',
        maxInclusive: a.maxInclusive !== undefined ? String(a.maxInclusive) : '',
        pattern: a.pattern ?? ''
      }))
    )
    const nodeRoles = scene.edges
      .filter(e => e.source === selectedNode.iri && e.edgeKind === 'REIFIED_ROLE' && e.diffStatus !== 'REMOVED')
      .map(e => ({
        propertyIri: e.propertyIri,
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
    const binds: Record<string, string> = {}
    for (const b of existingMapping?.propertyBindings ?? []) {
      if (!b.objectProperty && b.column) binds[b.propertyIri] = b.column
    }
    setColumnBindings(binds)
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
      superClassIris: superClassIris.split(',').map(s => s.trim()).filter(Boolean),
      attributes: attributes
        .filter(a => a.propertyIri.trim())
        .map(a => {
          const card = parseCardinalityPreset(a.cardinality)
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
    const propertyBindings = attributes
      .filter(a => a.propertyIri.trim() && columnBindings[a.propertyIri]?.trim())
      .map(a => {
        const col = columnBindings[a.propertyIri].trim()
        cols.add(col)
        return {
          propertyIri: a.propertyIri.trim(),
          column: col,
          datatypeIri: a.datatypeIri,
          objectProperty: false
        }
      })
    const selectList = cols.size > 0 ? Array.from(cols).join(', ') : '*'
    const sql = `SELECT ${selectList} FROM ${selectedRelationId}`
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

  if (selectedEdge) {
    return (
      <aside className={`flex flex-col gap-3 bg-card/50 p-3.5 text-xs ${stacked ? '' : 'h-full min-h-0 overflow-y-auto border-l border-border'}`} data-modeler-inspector="">
        <div>
          <div className="text-[10px] font-medium uppercase tracking-wide text-muted-foreground">
            {selectedEdge.edgeKind === 'SUBCLASS_OF'
              ? t('Subclass Hierarchy', '继承关系')
              : selectedEdge.edgeKind === 'REIFIED_ROLE'
                ? t('Reified Role Link', '多元关系角色边')
                : t('Object Relationship', '对象关系')}
          </div>
          <h3 className="mt-0.5 break-words text-sm font-semibold">{selectedEdge.label}</h3>
          <p className="break-all font-mono text-[10px] text-muted-foreground">{selectedEdge.propertyIri}</p>
        </div>

        <div className="space-y-1 rounded-lg border border-border bg-background/60 p-2.5 text-[11px]">
          <div className="flex justify-between gap-2">
            <span className="text-muted-foreground">{t('From', '源类')}</span>
            <span className="truncate font-mono">{shortIri(selectedEdge.source)}</span>
          </div>
          <div className="flex justify-between gap-2">
            <span className="text-muted-foreground">{t('To', '目标类')}</span>
            <span className="truncate font-mono">{shortIri(selectedEdge.target)}</span>
          </div>
        </div>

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
        ) : selectedEdge.edgeKind !== 'SUBCLASS_OF' ? (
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
        ) : null}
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
            <label className="block space-y-1 text-[11px]">
              <span className="text-muted-foreground">{t('Superclasses (IRIs, comma-separated)', '父类 IRI（逗号分隔）')}</span>
              <Input className="h-7 font-mono text-[10px]" value={superClassIris} onChange={e => setSuperClassIris(e.target.value)} />
            </label>

            {/* Attributes + Dual OWL/SHACL Cardinality */}
            <div className="space-y-1.5 border-t border-border/70 pt-2">
              <div className="flex items-center justify-between">
                <span className="text-[11px] font-semibold">{t('Data attributes (OWL + SHACL)', '数据属性（OWL + SHACL 双轨）')}</span>
                <Button
                  type="button"
                  size="sm"
                  variant="ghost"
                  className="h-6 px-1.5 text-[10px]"
                  onClick={() =>
                    setAttributes(prev => [
                      ...prev,
                      {
                        propertyIri: `${defaultBaseNamespace(scene.prefixes)}attr_${prev.length + 1}`,
                        label: `attr_${prev.length + 1}`,
                        datatypeIri: XSD_DATATYPES[0].iri,
                        cardinality: '0..*',
                        minInclusive: '',
                        maxInclusive: '',
                        pattern: ''
                      }
                    ])
                  }
                >
                  <Plus size={11} />
                  {t('Add', '添加')}
                </Button>
              </div>
              {attributes.map((attr, idx) => (
                <div key={`${attr.propertyIri}-${idx}`} className="space-y-1 rounded border border-border/80 bg-card p-2">
                  <div className="flex gap-1">
                    <Input
                      className="h-6 flex-1 text-[11px]"
                      value={attr.label}
                      placeholder={t('Label', '名称')}
                      onChange={e => {
                        const next = [...attributes]
                        next[idx] = { ...attr, label: e.target.value }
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
                  </div>
                  <div className="flex gap-1">
                    <Input
                      className="h-6 flex-1 font-mono text-[9px]"
                      value={attr.propertyIri}
                      onChange={e => {
                        const next = [...attributes]
                        next[idx] = { ...attr, propertyIri: e.target.value }
                        setAttributes(next)
                      }}
                    />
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
                  </div>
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
                    onClick={() =>
                      setRoles(prev => [
                        ...prev,
                        {
                          propertyIri: `${defaultBaseNamespace(scene.prefixes)}role_${prev.length + 1}`,
                          label: `role_${prev.length + 1}`,
                          targetClassIri: scene.nodes.find(n => n.iri !== selectedNode.iri)?.iri ?? '',
                          cardinality: '1..1'
                        }
                      ])
                    }
                  >
                    <Plus size={11} />
                    {t('Add role', '添加角色')}
                  </Button>
                </div>
                {roles.map((role, idx) => (
                  <div key={`${role.propertyIri}-${idx}`} className="space-y-1 rounded border border-indigo-500/30 bg-indigo-500/5 p-2">
                    <div className="flex gap-1">
                      <Input
                        className="h-6 flex-1 text-[11px]"
                        value={role.label}
                        onChange={e => {
                          const next = [...roles]
                          next[idx] = { ...role, label: e.target.value }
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
                      {scene.nodes
                        .filter(n => n.diffStatus !== 'REMOVED' && n.iri !== selectedNode.iri)
                        .map(n => (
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

            <label className="block space-y-1 text-[11px]">
              <span className="text-muted-foreground">{t('Source relation', '源关系（物理表 / Ontop Lens）')}</span>
              <select
                className="block h-7 w-full rounded-md border border-border bg-card px-2 text-[11px]"
                value={selectedRelationId}
                onChange={e => setSelectedRelationId(e.target.value)}
                disabled={scene.mappingFormat === 'r2rml'}
              >
                <option value="">{t('Choose a table or Lens…', '选择物理表或虚拟视图…')}</option>
                {catalog?.relations.some(r => r.sourceType === 'ONTOP_LENS') ? (
                  <optgroup label={t('Phase 2 Ontop Lenses', '阶段二 Ontop Lenses 视图')}>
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
              </select>
            </label>

            <label className="block space-y-1 text-[11px]">
              <span className="text-muted-foreground">{t('Mapping ID', '映射规则 ID')}</span>
              <Input className="h-7 font-mono text-[10px]" value={mappingId} onChange={e => setMappingId(e.target.value)} disabled={scene.mappingFormat === 'r2rml'} />
            </label>

            <label className="block space-y-1 text-[11px]">
              <span className="text-muted-foreground">{t('Subject IRI template ({col})', '主体复合 IRI 模板')}</span>
              <Input
                className="h-7 font-mono text-[10px]"
                value={subjectTemplate}
                onChange={e => setSubjectTemplate(e.target.value)}
                disabled={scene.mappingFormat === 'r2rml'}
              />
            </label>

            {activeRelation && activeRelation.columns.length > 0 ? (
              <div className="flex flex-wrap gap-1">
                {activeRelation.columns.map(col => (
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

            {attributes.length > 0 && scene.mappingFormat !== 'r2rml' ? (
              <div className="space-y-1 border-t border-border/70 pt-1.5">
                <div className="text-[10px] font-medium text-muted-foreground">
                  {t('Property-to-column bindings', '属性列绑定')}
                </div>
                {attributes.map(attr => (
                  <div key={attr.propertyIri} className="grid grid-cols-[minmax(0,1fr)_minmax(0,1fr)] items-center gap-1.5">
                    <span className="truncate text-[10px]" title={attr.propertyIri}>{attr.label}</span>
                    <Input
                      className="h-6 font-mono text-[9px]"
                      placeholder={t('column', '列名')}
                      value={columnBindings[attr.propertyIri] ?? ''}
                      onChange={e =>
                        setColumnBindings(prev => ({ ...prev, [attr.propertyIri]: e.target.value }))
                      }
                    />
                  </div>
                ))}
              </div>
            ) : null}

            <Button
              type="button"
              size="sm"
              variant="outline"
              className="w-full"
              disabled={busy || scene.mappingFormat === 'r2rml' || !selectedRelationId.trim()}
              onClick={() => void saveMappingBinding()}
            >
              <Save size={13} />
              {t('Stage OBDA mapping', '暂存 OBDA 映射规则')}
            </Button>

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

function slugify(value: string): string {
  const clean = value.toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_|_$/g, '')
  return clean || 'concept'
}

function shortIri(iri: string): string {
  const idx = Math.max(iri.lastIndexOf('#'), iri.lastIndexOf('/'))
  return idx >= 0 && idx + 1 < iri.length ? iri.substring(idx + 1) : iri
}
