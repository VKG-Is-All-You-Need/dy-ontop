import { useMemo, useState } from 'react'
import Editor from '@monaco-editor/react'
import { ChevronDown, ChevronRight, Plus, Trash2 } from 'lucide-react'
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
import { AutoIriInput } from '../common/AutoIriInput'
import { ColumnMultiSelectChips, type ColumnOption } from '../common/ColumnMultiSelectChips'
import {
  nodeKindLabel,
  trackLabel,
  type PipelineNodeSpec,
  type RuleOperator
} from './pipeline-types'

type SourceOption = { id: string; label: string; category: string }
type VocabItem = { iri: string; label: string }
type FilterRow = { joiner: 'AND' | 'OR'; column: string; op: string; value: string }
type AddedCol = { name: string; expression: string }
type AlignedCol = { name: string; castType: string; branchExpressions: Record<string, string> }
type PropertyMapping = {
  column: string
  propertyIri: string
  datatype?: string
  isObjectProperty?: boolean
  targetIriTemplate?: string
}
type ShaclRule = {
  column: string
  propertyIri: string
  datatype?: string
  minCount?: number
  minInclusive?: number
  maxInclusive?: number
  pattern?: string
}

const FILTER_OPS = ['=', '<>', '>', '>=', '<', '<=', 'IS NOT NULL', 'IS NULL', 'LIKE', 'IN'] as const
const XSD_TYPES = [
  ['http://www.w3.org/2001/XMLSchema#string', 'string'],
  ['http://www.w3.org/2001/XMLSchema#double', 'double'],
  ['http://www.w3.org/2001/XMLSchema#decimal', 'decimal'],
  ['http://www.w3.org/2001/XMLSchema#integer', 'integer'],
  ['http://www.w3.org/2001/XMLSchema#boolean', 'boolean'],
  ['http://www.w3.org/2001/XMLSchema#date', 'date'],
  ['http://www.w3.org/2001/XMLSchema#dateTime', 'dateTime']
] as const
const SQL_FUNC_CHIPS = ['COALESCE(col, 0)', 'UPPER(col)', 'TRIM(col)', 'CAST(col AS DOUBLE)', 'CASE WHEN col > 0 THEN col ELSE 0 END']
const CAST_TYPES = ['', 'VARCHAR', 'DOUBLE', 'INTEGER', 'DECIMAL(10, 2)', 'BOOLEAN', 'DATE', 'TIMESTAMPTZ'] as const
const FLATTEN_TYPES = [
  ['json', 'JSON'],
  ['VARCHAR ARRAY', 'VARCHAR ARRAY'],
  ['TEXT[]', 'TEXT[]'],
  ['INTEGER[]', 'INTEGER[]']
] as const

function asStringArray(val: unknown): string[] {
  return Array.isArray(val) ? val.map(String).filter(Boolean) : []
}

function asAddedCols(val: unknown): AddedCol[] {
  if (!Array.isArray(val)) return []
  return val
    .filter((item): item is Record<string, unknown> => Boolean(item && typeof item === 'object'))
    .map(item => ({ name: String(item.name ?? ''), expression: String(item.expression ?? '') }))
}

function asAlignedCols(val: unknown): AlignedCol[] {
  if (!Array.isArray(val)) return []
  return val
    .filter((item): item is Record<string, unknown> => Boolean(item && typeof item === 'object'))
    .map(item => ({
      name: String(item.name ?? ''),
      castType: String(item.castType ?? ''),
      branchExpressions:
        item.branchExpressions && typeof item.branchExpressions === 'object'
          ? Object.fromEntries(
              Object.entries(item.branchExpressions as Record<string, unknown>).map(([k, v]) => [k, String(v ?? '')])
            )
          : {}
    }))
}

function asPropMappings(val: unknown): PropertyMapping[] {
  if (!Array.isArray(val)) return []
  return val
    .filter((item): item is Record<string, unknown> => Boolean(item && typeof item === 'object'))
    .map(item => ({
      column: String(item.column ?? ''),
      propertyIri: String(item.propertyIri ?? ''),
      datatype: item.datatype ? String(item.datatype) : undefined,
      isObjectProperty: Boolean(item.isObjectProperty),
      targetIriTemplate: item.targetIriTemplate ? String(item.targetIriTemplate) : undefined
    }))
}

function asShaclRules(val: unknown): ShaclRule[] {
  if (!Array.isArray(val)) return []
  return val
    .filter((item): item is Record<string, unknown> => Boolean(item && typeof item === 'object'))
    .map(item => ({
      column: String(item.column ?? ''),
      propertyIri: String(item.propertyIri ?? ''),
      datatype: item.datatype ? String(item.datatype) : undefined,
      minCount: typeof item.minCount === 'number' ? item.minCount : undefined,
      minInclusive: typeof item.minInclusive === 'number' ? item.minInclusive : undefined,
      maxInclusive: typeof item.maxInclusive === 'number' ? item.maxInclusive : undefined,
      pattern: item.pattern ? String(item.pattern) : undefined
    }))
}

function compileFilterRows(rows: FilterRow[]): string {
  const parts: string[] = []
  for (let i = 0; i < rows.length; i++) {
    const r = rows[i]
    if (!r.column.trim()) continue
    let clause = ''
    if (r.op === 'IS NULL' || r.op === 'IS NOT NULL') {
      clause = `${r.column} ${r.op}`
    } else if (r.op === 'IN') {
      const items = r.value
        .split(',')
        .map(v => v.trim())
        .filter(Boolean)
        .map(v => (/^-?\d+(\.\d+)?$/.test(v) ? v : `'${v.replace(/'/g, "''")}'`))
      clause = `${r.column} IN (${items.join(', ')})`
    } else {
      const raw = r.value.trim()
      const lit =
        r.op === 'LIKE' || !/^-?\d+(\.\d+)?$/.test(raw)
          ? `'${raw.replace(/'/g, "''")}'`
          : raw
      clause = `${r.column} ${r.op} ${lit}`
    }
    if (parts.length === 0) parts.push(clause)
    else parts.push(`${r.joiner} ${clause}`)
  }
  return parts.join(' ')
}

function parseSimpleFilterRows(expr: string): FilterRow[] | null {
  const trimmed = (expr || '').trim()
  if (!trimmed) return []
  const tokens = trimmed.split(/\s+(AND|OR)\s+/i)
  const rows: FilterRow[] = []
  let nextJoiner: 'AND' | 'OR' = 'AND'
  for (const tok of tokens) {
    if (/^AND$/i.test(tok)) { nextJoiner = 'AND'; continue }
    if (/^OR$/i.test(tok)) { nextJoiner = 'OR'; continue }
    const nullMatch = /^([A-Za-z_][A-Za-z0-9_]*)\s+(IS\s+NOT\s+NULL|IS\s+NULL)$/i.exec(tok.trim())
    if (nullMatch) {
      rows.push({ joiner: nextJoiner, column: nullMatch[1], op: nullMatch[2].toUpperCase().replace(/\s+/g, ' '), value: '' })
      continue
    }
    const binMatch = /^([A-Za-z_][A-Za-z0-9_]*)\s*(=|<>|!=|>=|<=|>|<|LIKE)\s*(.+)$/i.exec(tok.trim())
    if (!binMatch) return null
    const op = binMatch[2] === '!=' ? '<>' : binMatch[2].toUpperCase()
    const rawVal = binMatch[3].trim().replace(/^'(.*)'$/, '$1').replace(/''/g, "'")
    rows.push({ joiner: nextJoiner, column: binMatch[1], op, value: rawVal })
  }
  return rows
}

export function PipelineNodeInspector({
  node,
  sources,
  sourceTables = [],
  upstreamColumns = [],
  upstreamInputs = [],
  branchColumnsByNodeId = {},
  vocabClasses = [],
  vocabProperties = [],
  primaryNamespace = 'https://example.org/maintenance#',
  chinese,
  onUpdateNode,
  onDeleteNode,
  onClose
}: {
  node: PipelineNodeSpec
  sources: SourceOption[]
  sourceTables?: string[]
  upstreamColumns?: ColumnOption[]
  upstreamInputs?: Array<{ id: string; label: string }>
  branchColumnsByNodeId?: Record<string, ColumnOption[]>
  vocabClasses?: VocabItem[]
  vocabProperties?: VocabItem[]
  primaryNamespace?: string
  chinese: boolean
  onUpdateNode: (next: PipelineNodeSpec) => void
  onDeleteNode: (nodeId: string) => void
  onClose: () => void
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const monacoTheme = useMonacoTheme()
  const cfg = node.config || {}
  const setCfg = (patch: Record<string, unknown>): void => {
    onUpdateNode({ ...node, config: { ...cfg, ...patch } })
  }

  const operator = String(cfg.operator ?? 'project-filter') as RuleOperator
  const [customSqlFilterOpen, setCustomSqlFilterOpen] = useState(false)
  const [customTable, setCustomTable] = useState('')
  const [joinPairs, setJoinPairs] = useState<Array<{ left: string; right: string }>>([{ left: '', right: '' }])
  const [newClassLabel, setNewClassLabel] = useState('')

  const filteredSources = sources.filter(s =>
    node.track === 'sql-relation'
      ? s.category === 'structured-file' || s.category === 'vkg-jdbc'
      : s.category === 'unstructured-doc' || s.category === 'kg-source'
  )
  const selectedSource = sources.find(s => s.id === String(cfg.sourceId ?? ''))
  const filterExpr = String(cfg.filterExpression ?? '')
  const parsedFilterRows = useMemo(() => parseSimpleFilterRows(filterExpr), [filterExpr])
  const addedCols = useMemo(() => asAddedCols(cfg.addedColumns), [cfg.addedColumns])
  const alignedCols = useMemo(() => asAlignedCols(cfg.alignedColumns), [cfg.alignedColumns])
  const propMappings = useMemo(() => asPropMappings(cfg.propertyMappings), [cfg.propertyMappings])
  const shaclRules = useMemo(() => asShaclRules(cfg.shaclRules), [cfg.shaclRules])
  const flatObj = (cfg.flattenedColumn && typeof cfg.flattenedColumn === 'object'
    ? cfg.flattenedColumn
    : {}) as { name?: string; datatype?: string }

  const colNames = useMemo(() => upstreamColumns.map(c => c.name), [upstreamColumns])
  const colPrefixes = asStringArray(cfg.columnPrefixes)
  const leftPrefix = colPrefixes[0] || 't1_'
  const rightPrefix = colPrefixes[1] || 't2_'
  const leftBranch = upstreamInputs[0]
  const rightBranch = upstreamInputs[1]
  const leftCols = leftBranch ? (branchColumnsByNodeId[leftBranch.id] ?? upstreamColumns) : upstreamColumns
  const rightCols = rightBranch ? (branchColumnsByNodeId[rightBranch.id] ?? upstreamColumns) : upstreamColumns

  const applyJoinPairs = (nextPairs: Array<{ left: string; right: string }>, p0 = leftPrefix, p1 = rightPrefix): void => {
    setJoinPairs(nextPairs)
    const clauses = nextPairs
      .filter(p => p.left && p.right)
      .map(p => `${p0}${p.left} = ${p1}${p.right}`)
    setCfg({ columnPrefixes: [p0, p1], filterExpression: clauses.join(' AND ') })
  }

  return (
    <aside
      data-pipeline-node-inspector={node.id}
      className="flex h-full w-[22rem] shrink-0 flex-col gap-2.5 overflow-y-auto border-l border-border bg-card/90 p-3 text-xs"
    >
      <div className="flex items-start justify-between gap-2 border-b border-border pb-2">
        <div className="min-w-0">
          <div className="flex items-center gap-1.5">
            <span className="rounded bg-muted px-1.5 py-0.5 text-[10px] font-medium">
              {nodeKindLabel(node.kind, chinese)}
            </span>
            <span className="rounded bg-primary/10 px-1.5 py-0.5 text-[10px] font-medium text-foreground">
              {trackLabel(node.track, chinese)}
            </span>
          </div>
          <p className="mt-1 truncate font-mono text-[10px] text-muted-foreground">{node.id}</p>
        </div>
        <button
          type="button"
          onClick={onClose}
          className="rounded px-1.5 py-0.5 text-[11px] text-muted-foreground hover:bg-accent hover:text-foreground"
        >
          {t('Close', '收起')}
        </button>
      </div>

      <label className="space-y-1">
        <span className="text-[11px] font-medium text-muted-foreground">{t('Label', '节点名称')}</span>
        <Input
          className="h-7 text-xs"
          value={node.label}
          onChange={e => onUpdateNode({ ...node, label: e.target.value })}
        />
      </label>

      {node.kind === 'source' ? (
        <>
          <label className="space-y-1">
            <span className="text-[11px] font-medium text-muted-foreground">{t('Bound source', '绑定数据源')}</span>
            <Select
              value={String(cfg.sourceId ?? '')}
              onValueChange={value => setCfg({ sourceId: value })}
            >
              <SelectTrigger className="h-7 text-xs">
                <SelectValue placeholder={t('Choose source', '选择数据源')} />
              </SelectTrigger>
              <SelectContent>
                {(filteredSources.length ? filteredSources : sources).map(src => (
                  <SelectItem key={src.id} value={src.id}>
                    {src.label}
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
          </label>
          {node.track === 'sql-relation' && selectedSource?.category === 'vkg-jdbc' ? (
            <div className="space-y-1">
              <span className="text-[11px] font-medium text-muted-foreground">{t('Physical Table', '物理表')}</span>
              {sourceTables.length > 0 ? (
                <Select
                  value={String(cfg.table ?? '')}
                  onValueChange={val => setCfg({ table: val })}
                >
                  <SelectTrigger className="h-7 font-mono text-[11px]">
                    <SelectValue placeholder={t('Select table…', '选择表…')} />
                  </SelectTrigger>
                  <SelectContent>
                    {sourceTables.map(tbl => (
                      <SelectItem key={tbl} value={tbl}>
                        {tbl}
                      </SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              ) : (
                <div className="flex gap-1">
                  <Input
                    className="h-7 flex-1 font-mono text-[11px]"
                    value={String(cfg.table ?? customTable)}
                    placeholder="schema.table"
                    onChange={e => {
                      setCustomTable(e.target.value)
                      setCfg({ table: e.target.value })
                    }}
                  />
                </div>
              )}
            </div>
          ) : null}
          {node.track === 'sql-relation' ? (
            <div className="space-y-1">
              <span className="text-[11px] font-medium text-muted-foreground">{t('Key columns', '主键列')}</span>
              <ColumnMultiSelectChips
                availableColumns={upstreamColumns}
                selected={asStringArray(cfg.keyColumns)}
                onChange={next => setCfg({ keyColumns: next })}
                chinese={chinese}
                dataTestId="src-key-cols"
              />
            </div>
          ) : null}
        </>
      ) : null}

      {node.kind === 'rule-transform' ? (
        <>
          <label className="space-y-1">
            <span className="text-[11px] font-medium text-muted-foreground">{t('Operator', 'Ontop Lens 算子')}</span>
            <Select
              value={operator}
              onValueChange={val => setCfg({ operator: val as RuleOperator })}
            >
              <SelectTrigger className="h-7 text-xs" data-pipeline-operator-select="">
                <SelectValue />
              </SelectTrigger>
              <SelectContent>
                <SelectItem value="project-filter">BasicLens (project-filter)</SelectItem>
                <SelectItem value="join">JoinLens (join)</SelectItem>
                <SelectItem value="flatten">FlattenLens (flatten)</SelectItem>
                <SelectItem value="union">UnionLens (union)</SelectItem>
                <SelectItem value="sql">SQLLens (Level-1 sql)</SelectItem>
              </SelectContent>
            </Select>
          </label>

          {operator === 'project-filter' ? (
            <div className="space-y-2.5">
              <div className="space-y-1.5 rounded border bg-muted/20 p-2">
                <div className="flex items-center justify-between">
                  <span className="text-[11px] font-medium">{t('Filter Conditions', '过滤条件构建器')}</span>
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    className="h-5 px-1.5 text-[10px]"
                    onClick={() => {
                      const base = parsedFilterRows ?? []
                      const nextCol = colNames[0] ?? 'status'
                      setCfg({ filterExpression: compileFilterRows([...base, { joiner: 'AND', column: nextCol, op: '<>', value: '' }]) })
                    }}
                  >
                    <Plus className="mr-0.5 size-3" />
                    {t('Rule', '条件')}
                  </Button>
                </div>
                {(parsedFilterRows ?? []).map((row, idx) => (
                  <div key={idx} className="space-y-1 rounded border bg-background p-1.5">
                    <div className="flex items-center gap-1">
                      {idx > 0 ? (
                        <Select
                          value={row.joiner}
                          onValueChange={j => {
                            const next = [...(parsedFilterRows ?? [])]
                            next[idx] = { ...row, joiner: j as 'AND' | 'OR' }
                            setCfg({ filterExpression: compileFilterRows(next) })
                          }}
                        >
                          <SelectTrigger className="h-6 w-14 text-[10px]"><SelectValue /></SelectTrigger>
                          <SelectContent>
                            <SelectItem value="AND">AND</SelectItem>
                            <SelectItem value="OR">OR</SelectItem>
                          </SelectContent>
                        </Select>
                      ) : null}
                      <Select
                        value={row.column || '__none__'}
                        onValueChange={c => {
                          const next = [...(parsedFilterRows ?? [])]
                          next[idx] = { ...row, column: c === '__none__' ? '' : c }
                          setCfg({ filterExpression: compileFilterRows(next) })
                        }}
                      >
                        <SelectTrigger className="h-6 min-w-0 flex-1 font-mono text-[10px]">
                          <SelectValue />
                        </SelectTrigger>
                        <SelectContent>
                          {upstreamColumns.map(c => (
                            <SelectItem key={c.name} value={c.name}>{c.name}</SelectItem>
                          ))}
                          {row.column && !colNames.includes(row.column) ? (
                            <SelectItem value={row.column}>{row.column}</SelectItem>
                          ) : null}
                        </SelectContent>
                      </Select>
                      <button
                        type="button"
                        className="text-muted-foreground hover:text-destructive"
                        onClick={() => {
                          const next = (parsedFilterRows ?? []).filter((_, i) => i !== idx)
                          setCfg({ filterExpression: compileFilterRows(next) })
                        }}
                      >
                        <Trash2 className="size-3" />
                      </button>
                    </div>
                    <div className="flex items-center gap-1">
                      <Select
                        value={row.op}
                        onValueChange={op => {
                          const next = [...(parsedFilterRows ?? [])]
                          next[idx] = { ...row, op }
                          setCfg({ filterExpression: compileFilterRows(next) })
                        }}
                      >
                        <SelectTrigger className="h-6 w-24 font-mono text-[10px]"><SelectValue /></SelectTrigger>
                        <SelectContent>
                          {FILTER_OPS.map(op => <SelectItem key={op} value={op}>{op}</SelectItem>)}
                        </SelectContent>
                      </Select>
                      {row.op !== 'IS NULL' && row.op !== 'IS NOT NULL' ? (
                        <Input
                          className="h-6 flex-1 font-mono text-[10px]"
                          value={row.value}
                          placeholder={t('value', '值')}
                          onChange={e => {
                            const next = [...(parsedFilterRows ?? [])]
                            next[idx] = { ...row, value: e.target.value }
                            setCfg({ filterExpression: compileFilterRows(next) })
                          }}
                        />
                      ) : null}
                    </div>
                  </div>
                ))}
                <Collapsible open={customSqlFilterOpen || parsedFilterRows === null} onOpenChange={setCustomSqlFilterOpen}>
                  <CollapsibleTrigger asChild>
                    <button type="button" className="flex items-center gap-0.5 text-[10px] text-muted-foreground hover:text-foreground">
                      {customSqlFilterOpen ? <ChevronDown className="size-3" /> : <ChevronRight className="size-3" />}
                      {t('Custom SQL filter', '自定义 SQL 条件')}
                    </button>
                  </CollapsibleTrigger>
                  <CollapsibleContent className="pt-1">
                    <Input
                      className="h-7 font-mono text-[10px]"
                      placeholder="status <> 'alert'"
                      value={filterExpr}
                      onChange={e => setCfg({ filterExpression: e.target.value })}
                    />
                  </CollapsibleContent>
                </Collapsible>
              </div>

              <div className="space-y-1.5 rounded border bg-muted/20 p-2">
                <div className="flex items-center justify-between">
                  <span className="text-[11px] font-medium">{t('Computed Columns (addedColumns)', '派生计算列')}</span>
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    className="h-5 px-1.5 text-[10px]"
                    onClick={() => setCfg({ addedColumns: [...addedCols, { name: `calc_${addedCols.length + 1}`, expression: '' }] })}
                  >
                    <Plus className="mr-0.5 size-3" />
                    {t('Add', '添加')}
                  </Button>
                </div>
                {addedCols.map((col, idx) => (
                  <div key={idx} className="space-y-1 rounded border bg-background p-1.5">
                    <div className="flex items-center gap-1">
                      <Input
                        className="h-6 flex-1 font-mono text-[10px]"
                        value={col.name}
                        placeholder="new_col"
                        onChange={e => {
                          const next = [...addedCols]
                          next[idx] = { ...col, name: e.target.value }
                          setCfg({ addedColumns: next })
                        }}
                      />
                      <button
                        type="button"
                        className="text-muted-foreground hover:text-destructive"
                        onClick={() => setCfg({ addedColumns: addedCols.filter((_, i) => i !== idx) })}
                      >
                        <Trash2 className="size-3" />
                      </button>
                    </div>
                    <Input
                      className="h-6 font-mono text-[10px]"
                      value={col.expression}
                      placeholder="COALESCE(temperature_c, 0)"
                      onChange={e => {
                        const next = [...addedCols]
                        next[idx] = { ...col, expression: e.target.value }
                        setCfg({ addedColumns: next })
                      }}
                    />
                    <div className="flex flex-wrap gap-1">
                      {SQL_FUNC_CHIPS.slice(0, 3).map(chip => (
                        <button
                          key={chip}
                          type="button"
                          onClick={() => {
                            const next = [...addedCols]
                            next[idx] = { ...col, expression: col.expression ? `${col.expression} ${chip}` : chip }
                            setCfg({ addedColumns: next })
                          }}
                        >
                          <Badge variant="outline" className="cursor-pointer font-mono text-[9px]">{chip.split('(')[0]}</Badge>
                        </button>
                      ))}
                      {colNames.slice(0, 4).map(cName => (
                        <button
                          key={cName}
                          type="button"
                          onClick={() => {
                            const next = [...addedCols]
                            next[idx] = { ...col, expression: `${col.expression}${cName}` }
                            setCfg({ addedColumns: next })
                          }}
                        >
                          <Badge variant="secondary" className="cursor-pointer font-mono text-[9px]">{cName}</Badge>
                        </button>
                      ))}
                    </div>
                  </div>
                ))}
              </div>
            </div>
          ) : null}

          {operator === 'join' ? (
            <div className="space-y-2 rounded border bg-muted/20 p-2">
              <div className="grid grid-cols-2 gap-1.5">
                <label className="space-y-0.5 text-[10px]">
                  <span className="text-muted-foreground">{t('Left prefix', '左表前缀')}</span>
                  <Input
                    className="h-6 font-mono text-[10px]"
                    value={leftPrefix}
                    onChange={e => applyJoinPairs(joinPairs, e.target.value, rightPrefix)}
                  />
                </label>
                <label className="space-y-0.5 text-[10px]">
                  <span className="text-muted-foreground">{t('Right prefix', '右表前缀')}</span>
                  <Input
                    className="h-6 font-mono text-[10px]"
                    value={rightPrefix}
                    onChange={e => applyJoinPairs(joinPairs, leftPrefix, e.target.value)}
                  />
                </label>
              </div>
              <div className="flex items-center justify-between">
                <span className="text-[11px] font-medium">{t('Join Keys (Left = Right)', '连接键映射')}</span>
                <Button
                  type="button"
                  size="sm"
                  variant="ghost"
                  className="h-5 px-1.5 text-[10px]"
                  onClick={() => applyJoinPairs([...joinPairs, { left: '', right: '' }])}
                >
                  <Plus className="mr-0.5 size-3" />
                  {t('Key', '添加')}
                </Button>
              </div>
              {joinPairs.map((pair, idx) => (
                <div key={idx} className="flex items-center gap-1">
                  <Select
                    value={pair.left || '__none__'}
                    onValueChange={v => {
                      const next = [...joinPairs]
                      next[idx] = { ...pair, left: v === '__none__' ? '' : v }
                      applyJoinPairs(next)
                    }}
                  >
                    <SelectTrigger className="h-6 min-w-0 flex-1 font-mono text-[10px]"><SelectValue placeholder="left" /></SelectTrigger>
                    <SelectContent>
                      {leftCols.map(c => <SelectItem key={c.name} value={c.name}>{c.name}</SelectItem>)}
                    </SelectContent>
                  </Select>
                  <span className="text-[10px]">=</span>
                  <Select
                    value={pair.right || '__none__'}
                    onValueChange={v => {
                      const next = [...joinPairs]
                      next[idx] = { ...pair, right: v === '__none__' ? '' : v }
                      applyJoinPairs(next)
                    }}
                  >
                    <SelectTrigger className="h-6 min-w-0 flex-1 font-mono text-[10px]"><SelectValue placeholder="right" /></SelectTrigger>
                    <SelectContent>
                      {rightCols.map(c => <SelectItem key={c.name} value={c.name}>{c.name}</SelectItem>)}
                    </SelectContent>
                  </Select>
                </div>
              ))}
            </div>
          ) : null}

          {operator === 'flatten' ? (
            <div className="space-y-2 rounded border border-sky-500/30 bg-sky-500/5 p-2" data-flatten-lens-form="">
              <label className="space-y-0.5 text-[10px]">
                <span className="font-medium text-foreground">{t('Flattened column (required)', '展开源列（必填）')}</span>
                <div className="flex gap-1">
                  {upstreamColumns.length > 0 ? (
                    <Select
                      value={flatObj.name || '__none__'}
                      onValueChange={v =>
                        setCfg({ flattenedColumn: { name: v === '__none__' ? '' : v, datatype: flatObj.datatype || 'json' } })
                      }
                    >
                      <SelectTrigger className="h-7 flex-1 font-mono text-[11px]" data-flatten-source-col="">
                        <SelectValue placeholder={t('Select column…', '选择列名…')} />
                      </SelectTrigger>
                      <SelectContent>
                        {upstreamColumns.map(c => <SelectItem key={c.name} value={c.name}>{c.name}</SelectItem>)}
                        {flatObj.name && !colNames.includes(flatObj.name) ? (
                          <SelectItem value={flatObj.name}>{flatObj.name}</SelectItem>
                        ) : null}
                      </SelectContent>
                    </Select>
                  ) : (
                    <Input
                      className="h-7 flex-1 font-mono text-[11px]"
                      data-flatten-source-col-input=""
                      value={flatObj.name ?? ''}
                      placeholder="tags_json"
                      onChange={e =>
                        setCfg({ flattenedColumn: { name: e.target.value, datatype: flatObj.datatype || 'json' } })
                      }
                    />
                  )}
                </div>
              </label>
              <label className="space-y-0.5 text-[10px]">
                <span className="font-medium text-foreground">{t('Source datatype', '源列数据类型')}</span>
                <Select
                  value={flatObj.datatype || 'json'}
                  onValueChange={dt =>
                    setCfg({ flattenedColumn: { name: flatObj.name || '', datatype: dt } })
                  }
                >
                  <SelectTrigger className="h-7 font-mono text-[11px]" data-flatten-datatype="">
                    <SelectValue />
                  </SelectTrigger>
                  <SelectContent>
                    {FLATTEN_TYPES.map(([val, label]) => (
                      <SelectItem key={val} value={val}>{label}</SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              </label>
              <label className="space-y-0.5 text-[10px]">
                <span className="font-medium text-foreground">{t('New element column (new)', '展开元素列名 (required)')}</span>
                <Input
                  className="h-7 font-mono text-[11px]"
                  data-flatten-new-col=""
                  value={String(cfg.newColumn ?? '')}
                  placeholder="tag_item"
                  onChange={e => setCfg({ newColumn: e.target.value })}
                />
              </label>
              <label className="space-y-0.5 text-[10px]">
                <span className="text-muted-foreground">{t('Position column (optional)', '序号列名（可选）')}</span>
                <Input
                  className="h-7 font-mono text-[11px]"
                  value={String(cfg.positionColumn ?? '')}
                  placeholder="tag_pos"
                  onChange={e => setCfg({ positionColumn: e.target.value })}
                />
              </label>
              <div className="space-y-0.5 text-[10px]">
                <span className="text-muted-foreground">{t('Kept columns', '保留列')}</span>
                <ColumnMultiSelectChips
                  availableColumns={upstreamColumns}
                  selected={asStringArray(cfg.keptColumns)}
                  onChange={next => setCfg({ keptColumns: next })}
                  chinese={chinese}
                  dataTestId="flatten-kept-cols"
                />
              </div>
            </div>
          ) : null}

          {operator === 'union' ? (
            <div className="space-y-2 rounded border bg-muted/20 p-2" data-union-lens-form="">
              <label className="flex items-center justify-between text-[11px]">
                <span>{t('Deduplicate rows (makeDistinct)', '去除重复行 (makeDistinct)')}</span>
                <Switch
                  checked={Boolean(cfg.makeDistinct)}
                  onCheckedChange={checked => setCfg({ makeDistinct: checked })}
                />
              </label>
              <label className="space-y-0.5 text-[10px]">
                <span className="text-muted-foreground">{t('Provenance column (optional)', '来源标记列（可选）')}</span>
                <Input
                  className="h-7 font-mono text-[11px]"
                  value={String(cfg.provenanceColumn ?? '')}
                  placeholder="source_branch"
                  onChange={e => setCfg({ provenanceColumn: e.target.value })}
                />
              </label>
              <div className="space-y-1.5">
                <div className="flex items-center justify-between">
                  <span className="text-[11px] font-medium">{t('Aligned Columns', '对齐列定义')}</span>
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    className="h-5 px-1.5 text-[10px]"
                    onClick={() =>
                      setCfg({
                        alignedColumns: [...alignedCols, { name: `col_${alignedCols.length + 1}`, castType: '', branchExpressions: {} }]
                      })
                    }
                  >
                    <Plus className="mr-0.5 size-3" />
                    {t('Add', '添加')}
                  </Button>
                </div>
                {alignedCols.map((ac, idx) => (
                  <div key={idx} className="space-y-1 rounded border bg-background p-1.5">
                    <div className="flex items-center gap-1">
                      <Input
                        className="h-6 flex-1 font-mono text-[10px]"
                        value={ac.name}
                        onChange={e => {
                          const next = [...alignedCols]
                          next[idx] = { ...ac, name: e.target.value }
                          setCfg({ alignedColumns: next })
                        }}
                      />
                      <Select
                        value={ac.castType || '__none__'}
                        onValueChange={ct => {
                          const next = [...alignedCols]
                          next[idx] = { ...ac, castType: ct === '__none__' ? '' : ct }
                          setCfg({ alignedColumns: next })
                        }}
                      >
                        <SelectTrigger className="h-6 w-20 font-mono text-[9px]"><SelectValue placeholder="type" /></SelectTrigger>
                        <SelectContent>
                          {CAST_TYPES.map(ct => (
                            <SelectItem key={ct || '__none__'} value={ct || '__none__'}>{ct || 'auto'}</SelectItem>
                          ))}
                        </SelectContent>
                      </Select>
                      <button
                        type="button"
                        className="text-muted-foreground hover:text-destructive"
                        onClick={() => setCfg({ alignedColumns: alignedCols.filter((_, i) => i !== idx) })}
                      >
                        <Trash2 className="size-3" />
                      </button>
                    </div>
                    {upstreamInputs.map(inp => (
                      <div key={inp.id} className="flex items-center gap-1 text-[10px]">
                        <span className="w-16 truncate text-muted-foreground">{inp.label}</span>
                        <Input
                          className="h-5 flex-1 font-mono text-[10px]"
                          value={ac.branchExpressions[inp.id] ?? ac.name}
                          onChange={e => {
                            const next = [...alignedCols]
                            next[idx] = {
                              ...ac,
                              branchExpressions: { ...ac.branchExpressions, [inp.id]: e.target.value }
                            }
                            setCfg({ alignedColumns: next })
                          }}
                        />
                      </div>
                    ))}
                  </div>
                ))}
              </div>
            </div>
          ) : null}

          {operator === 'sql' ? (
            <div className="space-y-1.5">
              <span className="text-[11px] font-medium text-muted-foreground">{t('Level-1 SQL query', 'Level-1 SQL 查询')}</span>
              <div className="overflow-hidden rounded border border-border">
                <Editor
                  height="130px"
                  language="sql"
                  theme={monacoTheme}
                  value={String(cfg.query ?? '')}
                  onChange={val => setCfg({ query: val ?? '' })}
                  options={{ minimap: { enabled: false }, lineNumbers: 'off', wordWrap: 'on', fontSize: 11, scrollBeyondLastLine: false, automaticLayout: true }}
                />
              </div>
              {colNames.length > 0 ? (
                <div className="flex flex-wrap gap-1">
                  {colNames.slice(0, 10).map(c => (
                    <button key={c} type="button" onClick={() => setCfg({ query: `${String(cfg.query ?? '')} ${c}` })}>
                      <Badge variant="secondary" className="cursor-pointer font-mono text-[9px]">{c}</Badge>
                    </button>
                  ))}
                </div>
              ) : null}
              <p className="rounded border bg-muted/40 p-1.5 text-[10px] text-muted-foreground">
                {t('Note: Ontop 5 omits foreignKeys on SQLLens; declare foreign keys on upstream BasicLens/JoinLens nodes instead.', '提示：Ontop 5 在 SQLLens 中会忽略 foreignKeys，请在上游 BasicLens/JoinLens 上声明外键。')}
              </p>
            </div>
          ) : null}

          <div className="space-y-1">
            <span className="text-[11px] font-medium text-muted-foreground">{t('Non-null columns', '非空约束列')}</span>
            <ColumnMultiSelectChips availableColumns={upstreamColumns} selected={asStringArray(cfg.nonNullColumns)} onChange={next => setCfg({ nonNullColumns: next })} chinese={chinese} />
          </div>
          <div className="space-y-1">
            <span className="text-[11px] font-medium text-muted-foreground">{t('Unique key columns', '唯一键列')}</span>
            <ColumnMultiSelectChips availableColumns={upstreamColumns} selected={asStringArray(cfg.keyColumns)} onChange={next => setCfg({ keyColumns: next })} chinese={chinese} />
          </div>
          <div className="space-y-1">
            <span className="text-[11px] font-medium text-muted-foreground">{t('Hidden columns', '隐藏列')}</span>
            <ColumnMultiSelectChips availableColumns={upstreamColumns} selected={asStringArray(cfg.hiddenColumns)} onChange={next => setCfg({ hiddenColumns: next })} chinese={chinese} />
          </div>
          <div className="space-y-1">
            <span className="text-[11px] font-medium text-muted-foreground">{t('IRI-safe columns', 'IRI 安全列')}</span>
            <ColumnMultiSelectChips availableColumns={upstreamColumns} selected={asStringArray(cfg.iriSafeColumns)} onChange={next => setCfg({ iriSafeColumns: next })} chinese={chinese} />
          </div>
        </>
      ) : null}

      {node.kind === 'ontology-output' ? (
        <div className="space-y-2.5">
          <div className="space-y-1">
            <span className="text-[11px] font-medium text-muted-foreground">{t('Target Class', '目标本体类')}</span>
            <Select
              value={String(cfg.targetClassIri ?? '__custom__')}
              onValueChange={v => {
                if (v !== '__custom__') setCfg({ targetClassIri: v })
              }}
            >
              <SelectTrigger className="h-7 text-xs">
                <SelectValue placeholder={t('Select class…', '选择本体类…')} />
              </SelectTrigger>
              <SelectContent>
                {vocabClasses.map(c => (
                  <SelectItem key={c.iri} value={c.iri}>{c.label}</SelectItem>
                ))}
                {String(cfg.targetClassIri ?? '') && !vocabClasses.some(c => c.iri === String(cfg.targetClassIri)) ? (
                  <SelectItem value={String(cfg.targetClassIri)}>{String(cfg.targetClassIri).split(/[#/]/).pop()}</SelectItem>
                ) : null}
                <SelectItem value="__custom__">{t('Custom / New Class…', '自定义/新建类…')}</SelectItem>
              </SelectContent>
            </Select>
            <AutoIriInput
              labelValue={newClassLabel}
              onLabelChange={setNewClassLabel}
              iriValue={String(cfg.targetClassIri ?? '')}
              onIriChange={iri => setCfg({ targetClassIri: iri })}
              namespace={primaryNamespace}
              casing="PascalCase"
              chinese={chinese}
              labelPlaceholder={t('Or type new class label…', '或输入新类名称自动生成 IRI…')}
            />
          </div>

          {node.track === 'sql-relation' ? (
            <>
              <div className="space-y-1">
                <span className="text-[11px] font-medium text-muted-foreground">{t('IRI template', '对象 IRI 模板')}</span>
                <Input
                  className="h-7 font-mono text-[10px]"
                  value={String(cfg.iriTemplate ?? '')}
                  placeholder={`${primaryNamespace}item/{id}`}
                  onChange={e => setCfg({ iriTemplate: e.target.value })}
                />
                {colNames.length > 0 ? (
                  <div className="flex flex-wrap gap-1">
                    {colNames.slice(0, 10).map(c => (
                      <button
                        key={c}
                        type="button"
                        onClick={() => setCfg({ iriTemplate: `${String(cfg.iriTemplate ?? '')}{${c}}` })}
                      >
                        <Badge variant="outline" className="cursor-pointer font-mono text-[9px]">{`{${c}}`}</Badge>
                      </button>
                    ))}
                  </div>
                ) : null}
              </div>

              <div className="space-y-1.5 rounded border bg-muted/20 p-2">
                <div className="flex items-center justify-between">
                  <span className="text-[11px] font-medium">{t('Property Mappings', '属性映射')}</span>
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    className="h-5 px-1.5 text-[10px]"
                    onClick={() =>
                      setCfg({
                        propertyMappings: [
                          ...propMappings,
                          { column: colNames[0] ?? '', propertyIri: vocabProperties[0]?.iri ?? `${primaryNamespace}prop`, isObjectProperty: false }
                        ]
                      })
                    }
                  >
                    <Plus className="mr-0.5 size-3" />
                    {t('Map', '添加')}
                  </Button>
                </div>
                {propMappings.map((pm, idx) => (
                  <div key={idx} className="space-y-1 rounded border bg-background p-1.5">
                    <div className="flex items-center gap-1">
                      <Select
                        value={pm.column || '__none__'}
                        onValueChange={c => {
                          const next = [...propMappings]
                          next[idx] = { ...pm, column: c === '__none__' ? '' : c }
                          setCfg({ propertyMappings: next })
                        }}
                      >
                        <SelectTrigger className="h-6 w-24 font-mono text-[10px]"><SelectValue placeholder="col" /></SelectTrigger>
                        <SelectContent>
                          {upstreamColumns.map(c => <SelectItem key={c.name} value={c.name}>{c.name}</SelectItem>)}
                          {pm.column && !colNames.includes(pm.column) ? <SelectItem value={pm.column}>{pm.column}</SelectItem> : null}
                        </SelectContent>
                      </Select>
                      <Select
                        value={pm.propertyIri || '__none__'}
                        onValueChange={p => {
                          const next = [...propMappings]
                          next[idx] = { ...pm, propertyIri: p === '__none__' ? '' : p }
                          setCfg({ propertyMappings: next })
                        }}
                      >
                        <SelectTrigger className="h-6 min-w-0 flex-1 text-[10px]"><SelectValue placeholder="property" /></SelectTrigger>
                        <SelectContent>
                          {vocabProperties.map(p => <SelectItem key={p.iri} value={p.iri}>{p.label}</SelectItem>)}
                          {pm.propertyIri && !vocabProperties.some(p => p.iri === pm.propertyIri) ? (
                            <SelectItem value={pm.propertyIri}>{pm.propertyIri.split(/[#/]/).pop()}</SelectItem>
                          ) : null}
                        </SelectContent>
                      </Select>
                      <button type="button" className="text-muted-foreground hover:text-destructive" onClick={() => setCfg({ propertyMappings: propMappings.filter((_, i) => i !== idx) })}>
                        <Trash2 className="size-3" />
                      </button>
                    </div>
                    <div className="flex items-center justify-between gap-1 text-[10px]">
                      <label className="flex items-center gap-1">
                        <Switch
                          checked={Boolean(pm.isObjectProperty)}
                          onCheckedChange={checked => {
                            const next = [...propMappings]
                            next[idx] = { ...pm, isObjectProperty: checked }
                            setCfg({ propertyMappings: next })
                          }}
                        />
                        {t('Object IRI', '对象关系')}
                      </label>
                      {pm.isObjectProperty ? (
                        <Input
                          className="h-5 flex-1 font-mono text-[9px]"
                          value={pm.targetIriTemplate ?? `{${pm.column}}`}
                          onChange={e => {
                            const next = [...propMappings]
                            next[idx] = { ...pm, targetIriTemplate: e.target.value }
                            setCfg({ propertyMappings: next })
                          }}
                        />
                      ) : (
                        <Select
                          value={pm.datatype || '__str__'}
                          onValueChange={dt => {
                            const next = [...propMappings]
                            next[idx] = { ...pm, datatype: dt === '__str__' ? undefined : dt }
                            setCfg({ propertyMappings: next })
                          }}
                        >
                          <SelectTrigger className="h-5 w-24 text-[9px]"><SelectValue /></SelectTrigger>
                          <SelectContent>
                            <SelectItem value="__str__">string</SelectItem>
                            {XSD_TYPES.map(([iri, lbl]) => <SelectItem key={iri} value={iri}>{lbl}</SelectItem>)}
                          </SelectContent>
                        </Select>
                      )}
                    </div>
                  </div>
                ))}
              </div>

              <div className="space-y-1.5 rounded border bg-muted/20 p-2">
                <div className="flex items-center justify-between">
                  <span className="text-[11px] font-medium">{t('SHACL Rules', 'SHACL 质量规则')}</span>
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    className="h-5 px-1.5 text-[10px]"
                    onClick={() =>
                      setCfg({
                        shaclRules: [
                          ...shaclRules,
                          { column: colNames[0] ?? '', propertyIri: vocabProperties[0]?.iri ?? '', minCount: 1 }
                        ]
                      })
                    }
                  >
                    <Plus className="mr-0.5 size-3" />
                    {t('Rule', '添加')}
                  </Button>
                </div>
                {shaclRules.map((sr, idx) => (
                  <div key={idx} className="space-y-1 rounded border bg-background p-1.5">
                    <div className="flex items-center gap-1">
                      <Select
                        value={sr.column || '__none__'}
                        onValueChange={c => {
                          const next = [...shaclRules]
                          next[idx] = { ...sr, column: c === '__none__' ? '' : c }
                          setCfg({ shaclRules: next })
                        }}
                      >
                        <SelectTrigger className="h-6 flex-1 font-mono text-[10px]"><SelectValue placeholder="col" /></SelectTrigger>
                        <SelectContent>
                          {upstreamColumns.map(c => <SelectItem key={c.name} value={c.name}>{c.name}</SelectItem>)}
                          {sr.column && !colNames.includes(sr.column) ? <SelectItem value={sr.column}>{sr.column}</SelectItem> : null}
                        </SelectContent>
                      </Select>
                      <label className="flex items-center gap-1 text-[9px]">
                        <Switch
                          checked={(sr.minCount ?? 0) > 0}
                          onCheckedChange={checked => {
                            const next = [...shaclRules]
                            next[idx] = { ...sr, minCount: checked ? 1 : undefined }
                            setCfg({ shaclRules: next })
                          }}
                        />
                        {t('Req', '必填')}
                      </label>
                      <button type="button" className="text-muted-foreground hover:text-destructive" onClick={() => setCfg({ shaclRules: shaclRules.filter((_, i) => i !== idx) })}>
                        <Trash2 className="size-3" />
                      </button>
                    </div>
                    <div className="grid grid-cols-3 gap-1">
                      <Input
                        type="number"
                        className="h-5 text-[9px]"
                        placeholder="min"
                        value={sr.minInclusive ?? ''}
                        onChange={e => {
                          const next = [...shaclRules]
                          next[idx] = { ...sr, minInclusive: e.target.value === '' ? undefined : Number(e.target.value) }
                          setCfg({ shaclRules: next })
                        }}
                      />
                      <Input
                        type="number"
                        className="h-5 text-[9px]"
                        placeholder="max"
                        value={sr.maxInclusive ?? ''}
                        onChange={e => {
                          const next = [...shaclRules]
                          next[idx] = { ...sr, maxInclusive: e.target.value === '' ? undefined : Number(e.target.value) }
                          setCfg({ shaclRules: next })
                        }}
                      />
                      <Input
                        className="h-5 font-mono text-[9px]"
                        placeholder="regex"
                        value={sr.pattern ?? ''}
                        onChange={e => {
                          const next = [...shaclRules]
                          next[idx] = { ...sr, pattern: e.target.value || undefined }
                          setCfg({ shaclRules: next })
                        }}
                      />
                    </div>
                  </div>
                ))}
              </div>
            </>
          ) : (
            <p className="rounded border border-border bg-muted/40 p-2 text-[11px] text-muted-foreground">
              {t(
                'Approved document extractions (PATCH_AND_ACCEPT in OverrideStore) materialize into facts.nq with W3C PROV-O statements when Compile & Apply runs.',
                '审核通过的文档抽取候选（OverrideStore 中的 PATCH_AND_ACCEPT）会在点击「编译应用」时自动以 W3C PROV-O 三元组物化至 facts.nq。'
              )}
            </p>
          )}
        </div>
      ) : null}

      {node.kind === 'llm-extract' || node.kind === 'human-review' ? (
        <div className="space-y-2 rounded border border-border bg-muted/30 p-2">
          <div className="space-y-1">
            <span className="text-[11px] font-medium text-muted-foreground">{t('Target Class', '目标本体类')}</span>
            <Select
              value={String(cfg.targetClassIri ?? '__none__')}
              onValueChange={v => setCfg({ targetClassIri: v === '__none__' ? '' : v })}
            >
              <SelectTrigger className="h-7 text-xs"><SelectValue placeholder={t('Any class', '任意类')} /></SelectTrigger>
              <SelectContent>
                <SelectItem value="__none__">—</SelectItem>
                {vocabClasses.map(c => <SelectItem key={c.iri} value={c.iri}>{c.label}</SelectItem>)}
              </SelectContent>
            </Select>
          </div>
          {node.kind === 'llm-extract' ? (
            <label className="space-y-1">
              <span className="text-[11px] font-medium text-muted-foreground">{t('Extraction hint', '抽取提示')}</span>
              <Input
                className="h-7 text-xs"
                value={String(cfg.extractionHint ?? '')}
                placeholder={t('e.g. inspection limits, pump IDs', '例如 巡检阈值、设备编号')}
                onChange={e => setCfg({ extractionHint: e.target.value })}
              />
            </label>
          ) : (
            <div className="space-y-2 pt-1">
              <label className="flex items-center justify-between text-[11px]">
                <span>{t('Require verbatim quote', '要求原文逐字引述')}</span>
                <Switch
                  checked={cfg.requireVerbatimQuote !== false}
                  onCheckedChange={checked => setCfg({ requireVerbatimQuote: checked })}
                />
              </label>
              <label className="flex items-center justify-between text-[11px]">
                <span>{t('Auto property shapes', '自动生成属性约束')}</span>
                <Switch
                  checked={cfg.autoPropertyShapes !== false}
                  onCheckedChange={checked => setCfg({ autoPropertyShapes: checked })}
                />
              </label>
            </div>
          )}
        </div>
      ) : null}

      <div className="mt-auto border-t border-border pt-2">
        <Button
          type="button"
          size="sm"
          variant="ghost"
          className="h-7 w-full justify-center text-xs text-destructive hover:text-destructive"
          onClick={() => onDeleteNode(node.id)}
        >
          <Trash2 size={12} />
          {t('Delete node', '删除节点')}
        </Button>
      </div>
    </aside>
  )
}
