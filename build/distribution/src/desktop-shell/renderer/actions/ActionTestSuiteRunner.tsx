import { useMemo, useState } from 'react'
import {
  createColumnHelper,
  flexRender,
  getCoreRowModel,
  useReactTable
} from '@tanstack/react-table'
import {
  CheckCircle2,
  Copy,
  Pencil,
  Play,
  Plus,
  RotateCcw,
  Save,
  Trash2,
  XCircle
} from 'lucide-react'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Checkbox } from '@/components/ui/checkbox'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { ColumnMultiSelectChips } from '../common/ColumnMultiSelectChips'
import type {
  ActionContractItem,
  ActionSuiteCaseResult,
  ActionSuiteResult,
  ActionTestCaseSpec,
  ActionTestSuiteItem,
  FixtureColumnSpec
} from './actions-types'

type MergedCaseRow = {
  id: string
  label: string
  expectedOutcome: string
  actualOutcome: string
  zeroResidue: boolean | null
  passed: boolean | null
  detail: string
  conflictColumns: string[]
  rawCase: ActionTestCaseSpec | null
}

const columnHelper = createColumnHelper<MergedCaseRow>()
const SQL_TYPES = ['VARCHAR', 'INTEGER', 'DECIMAL(12,2)', 'BOOLEAN', 'DATE', 'TIMESTAMPTZ']
const OUTCOME_OPTIONS: ActionTestCaseSpec['expectedOutcome'][] = [
  'HAPPY_PATH',
  'FUNCTION_GUARD_REJECT',
  'SPARQL_GUARD_REJECT',
  'NULL_ORIGINAL_MATCH',
  'CONCURRENT_MODIFICATION_CONFLICT',
  'SHACL_VIOLATION'
]

function buildDefaultSuiteForAction(action: ActionContractItem): ActionTestSuiteItem {
  const cols: FixtureColumnSpec[] = []
  const seen = new Set<string>()
  const addCol = (name: string, sqlType: string, pk: boolean): void => {
    const clean = name.trim().toLowerCase()
    if (!clean || seen.has(clean)) return
    seen.add(clean)
    cols.push({ name: clean, sqlType, primaryKey: pk })
  }
  addCol(action.tenantColumn || 'tenant_id', 'VARCHAR', true)
  addCol(action.keyColumn || 'id', 'VARCHAR', true)
  if (action.versionColumn) addCol(action.versionColumn, 'INTEGER', false)
  for (const c of action.columns) {
    const sqlType = c.jdbcType === 'INTEGER' ? 'INTEGER'
      : c.jdbcType === 'DECIMAL' ? 'DECIMAL(12,2)'
        : c.jdbcType === 'BOOLEAN' ? 'BOOLEAN'
          : c.jdbcType === 'DATE' ? 'DATE'
            : c.jdbcType === 'TIMESTAMP_WITH_TIMEZONE' ? 'TIMESTAMPTZ'
              : 'VARCHAR'
    addCol(c.column, sqlType, Boolean(c.isKey || c.isTenant))
  }
  const slug = action.actionIri.replace(/^.*[#/:]/, '').replace(/[^A-Za-z0-9_]/g, '_') || 'action'
  return {
    schemaVersion: 1,
    id: `${slug}_suite`,
    actionIri: action.actionIri,
    actionVersion: action.actionVersion,
    dataSource: action.dataSource,
    targetTable: action.targetRelation || action.table || 'main.items',
    fixtureColumns: cols,
    cases: []
  }
}

export function ActionTestSuiteRunner({
  action,
  suite,
  result,
  chinese,
  busy,
  onRunSuite,
  onSaveSuite
}: {
  action?: ActionContractItem | null
  suite: ActionTestSuiteItem | null
  result: ActionSuiteResult | null
  chinese: boolean
  busy: boolean
  onRunSuite: () => Promise<void>
  onSaveSuite?: (next: ActionTestSuiteItem) => Promise<void>
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)

  const [caseEditorOpen, setCaseEditorOpen] = useState(false)
  const [editingIndex, setEditingIndex] = useState<number | null>(null)
  const [draftCase, setDraftCase] = useState<ActionTestCaseSpec | null>(null)
  const [patchEntries, setPatchEntries] = useState<{ column: string; value: string; isNull: boolean }[]>([])
  const [roleDraft, setRoleDraft] = useState('')
  const [newFixtureColName, setNewFixtureColName] = useState('')
  const [newFixtureColType, setNewFixtureColType] = useState('VARCHAR')

  const effectiveSuite = suite
  const fixtureColumns = effectiveSuite?.fixtureColumns ?? []
  const fixtureColNames = fixtureColumns.map(c => c.name)

  const persistSuite = async (next: ActionTestSuiteItem): Promise<void> => {
    if (!onSaveSuite) return
    await onSaveSuite(next)
  }

  const openNewCase = (): void => {
    const baseSuite = effectiveSuite ?? (action ? buildDefaultSuiteForAction(action) : null)
    if (!baseSuite) return
    const seedRow: Record<string, string | null> = {}
    for (const col of baseSuite.fixtureColumns ?? []) {
      if (col.name === (action?.tenantColumn || 'tenant_id')) seedRow[col.name] = 'north'
      else if (col.name === (action?.keyColumn || 'id')) seedRow[col.name] = 'ROW-1'
      else if (col.name === action?.versionColumn) seedRow[col.name] = '1'
      else seedRow[col.name] = ''
    }
    const inputs: Record<string, string> = {}
    for (const p of action?.parameters ?? []) {
      inputs[p.name] = ''
    }
    setEditingIndex(null)
    setDraftCase({
      id: `case_${baseSuite.cases.length + 1}`,
      label: t('New boundary case', '新边界用例'),
      targetIri: `https://example.org/item/ROW-1`,
      tenantId: 'north',
      actorId: 'sandbox-tester',
      roles: action?.allowedRoles?.length ? [...action.allowedRoles] : ['maintenance_engineer'],
      inputs,
      seedRows: Object.keys(seedRow).length ? [seedRow] : [],
      concurrentRowPatch: {},
      expectedOutcome: 'HAPPY_PATH',
      expectedViolationCode: '',
      expectedConflictColumns: []
    })
    setPatchEntries([])
    setRoleDraft('')
    setCaseEditorOpen(true)
  }

  const openEditCase = (idx: number, tc: ActionTestCaseSpec): void => {
    setEditingIndex(idx)
    const copy: ActionTestCaseSpec = {
      ...tc,
      roles: [...(tc.roles ?? [])],
      inputs: { ...(tc.inputs ?? {}) },
      seedRows: (tc.seedRows ?? []).map(r => ({ ...r })),
      concurrentRowPatch: { ...(tc.concurrentRowPatch ?? {}) },
      expectedConflictColumns: [...(tc.expectedConflictColumns ?? [])]
    }
    setDraftCase(copy)
    setPatchEntries(
      Object.entries(tc.concurrentRowPatch ?? {}).map(([column, val]) => ({
        column,
        value: val ?? '',
        isNull: val === null
      }))
    )
    setRoleDraft('')
    setCaseEditorOpen(true)
  }

  const duplicateCase = async (tc: ActionTestCaseSpec): Promise<void> => {
    if (!effectiveSuite || !onSaveSuite) return
    const copy: ActionTestCaseSpec = {
      ...tc,
      id: `${tc.id}_copy`,
      label: `${tc.label} (copy)`
    }
    await persistSuite({ ...effectiveSuite, cases: [...effectiveSuite.cases, copy] })
  }

  const deleteCase = async (idx: number): Promise<void> => {
    if (!effectiveSuite || !onSaveSuite) return
    await persistSuite({
      ...effectiveSuite,
      cases: effectiveSuite.cases.filter((_, i) => i !== idx)
    })
  }

  const commitCase = async (): Promise<void> => {
    if (!draftCase || !onSaveSuite) return
    const baseSuite = effectiveSuite ?? (action ? buildDefaultSuiteForAction(action) : null)
    if (!baseSuite) return
    const patchMap: Record<string, string | null> = {}
    for (const p of patchEntries) {
      if (!p.column.trim()) continue
      patchMap[p.column.trim().toLowerCase()] = p.isNull ? null : p.value
    }
    const cleanCase: ActionTestCaseSpec = {
      ...draftCase,
      id: draftCase.id.trim() || `case_${baseSuite.cases.length + 1}`,
      label: draftCase.label.trim() || draftCase.id.trim(),
      concurrentRowPatch: patchMap,
      // When structured seedRows are populated, clear legacy seedSql so structured grid takes effect cleanly
      ...(draftCase.seedRows && draftCase.seedRows.length > 0 ? { seedSql: [] } : {}),
      ...(Object.keys(patchMap).length > 0 ? { concurrentMutationSql: '' } : {})
    }
    const nextCases = [...baseSuite.cases]
    if (editingIndex !== null && editingIndex >= 0 && editingIndex < nextCases.length) {
      nextCases[editingIndex] = cleanCase
    } else {
      nextCases.push(cleanCase)
    }
    const nextSuite: ActionTestSuiteItem = {
      ...baseSuite,
      ...(baseSuite.fixtureColumns && baseSuite.fixtureColumns.length > 0 ? { fixtureSchemaSql: [] } : {}),
      cases: nextCases
    }
    setCaseEditorOpen(false)
    await persistSuite(nextSuite)
  }

  const addFixtureColumn = async (): Promise<void> => {
    if (!effectiveSuite || !onSaveSuite) return
    const col = newFixtureColName.trim().toLowerCase().replace(/[^a-z0-9_]/g, '_')
    if (!col || fixtureColNames.includes(col)) return
    setNewFixtureColName('')
    await persistSuite({
      ...effectiveSuite,
      fixtureColumns: [...fixtureColumns, { name: col, sqlType: newFixtureColType, primaryKey: false }],
      fixtureSchemaSql: []
    })
  }

  const rows = useMemo<MergedCaseRow[]>(() => {
    const byId = new Map<string, ActionSuiteCaseResult>()
    for (const c of result?.cases ?? []) byId.set(c.id, c)
    if (effectiveSuite && effectiveSuite.cases.length > 0) {
      return effectiveSuite.cases.map(tc => {
        const res = byId.get(tc.id)
        const cols = res?.conflictColumns ?? []
        const detailParts: string[] = []
        if (cols.length > 0) detailParts.push(`conflicts: [${cols.join(', ')}]`)
        if (res?.errorCode) detailParts.push(res.errorCode)
        if (res?.message) detailParts.push(res.message)
        else if (tc.expectedViolationCode) detailParts.push(`expect code=${tc.expectedViolationCode}`)
        else if (tc.expectedConflictColumns.length > 0) {
          detailParts.push(`expect cols=[${tc.expectedConflictColumns.join(', ')}]`)
        }
        return {
          id: tc.id,
          label: tc.label,
          expectedOutcome: tc.expectedOutcome,
          actualOutcome: res?.actualOutcome ?? 'PENDING',
          zeroResidue: res ? res.zeroResidue : null,
          passed: res ? res.passed : null,
          detail: detailParts.join(' · '),
          conflictColumns: cols,
          rawCase: tc
        }
      })
    }
    return (result?.cases ?? []).map(res => ({
      id: res.id,
      label: res.label,
      expectedOutcome: res.expectedOutcome,
      actualOutcome: res.actualOutcome,
      zeroResidue: res.zeroResidue,
      passed: res.passed,
      detail: [
        res.conflictColumns?.length ? `conflicts: [${res.conflictColumns.join(', ')}]` : '',
        res.errorCode,
        res.message
      ].filter(Boolean).join(' · '),
      conflictColumns: res.conflictColumns ?? [],
      rawCase: null
    }))
  }, [effectiveSuite, result])

  const columns = useMemo(
    () => [
      columnHelper.accessor('label', {
        header: () => t('Boundary Test Case', '边界测试用例'),
        cell: info => (
          <div className="min-w-44">
            <div className="text-xs font-medium">{info.getValue()}</div>
            <div className="font-mono text-[10px] text-muted-foreground">{info.row.original.id}</div>
          </div>
        )
      }),
      columnHelper.accessor('expectedOutcome', {
        header: () => t('Expected', '预期结果'),
        cell: info => <code className="font-mono text-[10px]">{info.getValue()}</code>
      }),
      columnHelper.accessor('actualOutcome', {
        header: () => t('Actual', '实际结果'),
        cell: info => <code className="font-mono text-[10px] text-foreground">{info.getValue()}</code>
      }),
      columnHelper.accessor('zeroResidue', {
        header: () => t('Rollback', '回滚零残留'),
        cell: info => {
          const val = info.getValue()
          if (val === null) return <span className="text-[10px] text-muted-foreground">—</span>
          return val ? (
            <span className="inline-flex items-center gap-1 rounded border border-emerald-500/35 bg-emerald-500/10 px-1.5 py-0.5 text-[10px] text-emerald-700 dark:text-emerald-300">
              <RotateCcw size={10} />
              {t('Clean', '已回滚')}
            </span>
          ) : (
            <span className="rounded bg-destructive/15 px-1.5 py-0.5 text-[10px] text-destructive">
              {t('Dirty', '有残留')}
            </span>
          )
        }
      }),
      columnHelper.accessor('passed', {
        header: () => t('Status', '状态'),
        cell: info => {
          const val = info.getValue()
          if (val === null) {
            return <span className="text-[10px] text-muted-foreground">{t('Ready', '待执行')}</span>
          }
          return val ? (
            <span className="inline-flex items-center gap-1 rounded bg-emerald-500/15 px-1.5 py-0.5 text-[10px] font-medium text-emerald-700 dark:text-emerald-300">
              <CheckCircle2 size={11} />
              PASS
            </span>
          ) : (
            <span className="inline-flex items-center gap-1 rounded bg-destructive/15 px-1.5 py-0.5 text-[10px] font-medium text-destructive">
              <XCircle size={11} />
              FAIL
            </span>
          )
        }
      }),
      columnHelper.accessor('detail', {
        header: () => t('Diagnostics & Conflict Columns', '冲突列与诊断信息'),
        cell: info => (
          <div className="max-w-md break-words font-mono text-[10px] text-muted-foreground">
            {info.getValue() || '—'}
          </div>
        )
      })
    ],
    [chinese]
  )

  const table = useReactTable({
    data: rows,
    columns,
    getCoreRowModel: getCoreRowModel()
  })

  const seedColList = useMemo(() => {
    const set = new Set<string>(fixtureColNames)
    for (const r of draftCase?.seedRows ?? []) {
      for (const k of Object.keys(r)) set.add(k)
    }
    return Array.from(set)
  }, [draftCase?.seedRows, fixtureColNames])

  return (
    <div
      className="space-y-2.5 rounded-lg border border-border bg-card p-3.5"
      data-action-suite-table=""
      data-suite-all-passed={result ? String(result.allPassed) : 'pending'}
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="space-y-0.5">
          <div className="flex flex-wrap items-center gap-2">
            <h5 className="text-xs font-semibold">
              {t('Rollback Preflight & DuckDB Boundary Test Suite', 'Savepoint 回滚预检与 DuckDB 边界测试集')}
            </h5>
            {result ? (
              <span
                className={`rounded px-1.5 py-0.5 font-mono text-[10px] font-medium ${
                  result.allPassed
                    ? 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300'
                    : 'bg-destructive/15 text-destructive'
                }`}
              >
                {result.passedCount} / {result.totalCount} PASS
              </span>
            ) : null}
          </div>
          <p className="text-[11px] text-muted-foreground">
            {t(
              'Executes every case in an isolated in-memory DuckDB sandbox with unconditional rollback and zero production writes.',
              '每个用例在隔离内存 DuckDB 沙盒中执行并强制回滚，不产生任何生产库写入或审计脏记录。'
            )}
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-1.5">
          {onSaveSuite && (effectiveSuite || action) ? (
            <Button
              type="button"
              size="sm"
              variant="outline"
              data-suite-add-case=""
              disabled={busy}
              onClick={openNewCase}
            >
              <Plus size={13} />
              {t('Add Case', '添加用例')}
            </Button>
          ) : null}
          <Button
            type="button"
            size="sm"
            variant="outline"
            data-actions-run-suite-inline=""
            disabled={busy || !effectiveSuite}
            onClick={() => void onRunSuite()}
          >
            <Play size={13} />
            {t('Run Sandbox Suite', '运行沙盒测试')}
          </Button>
        </div>
      </div>

      {/* Collapsible Structured Fixture Columns Editor */}
      {onSaveSuite && effectiveSuite ? (
        <details className="rounded-md border border-border/70 bg-muted/20 px-2.5 py-1.5 text-[11px]">
          <summary className="cursor-pointer font-medium text-muted-foreground">
            {t(
              `Sandbox Fixture Table: ${effectiveSuite.targetTable || 'custom SQL'} (${fixtureColumns.length} cols)`,
              `沙盒夹具表：${effectiveSuite.targetTable || '兼容 SQL'}（${fixtureColumns.length} 列）`
            )}
          </summary>
          <div className="mt-2 space-y-2">
            <div className="flex flex-wrap gap-1.5">
              {fixtureColumns.map(col => (
                <Badge key={col.name} variant="outline" className="gap-1 font-mono text-[10px]">
                  {col.name}:{col.sqlType}
                  {col.primaryKey ? ' PK' : ''}
                </Badge>
              ))}
            </div>
            <div className="flex flex-wrap items-center gap-1.5">
              <Input
                className="h-6 w-36 font-mono text-[10px]"
                placeholder={t('Column name…', '添加夹具列…')}
                value={newFixtureColName}
                onChange={e => setNewFixtureColName(e.target.value)}
              />
              <select
                className="h-6 rounded border border-border bg-background px-1 font-mono text-[10px]"
                value={newFixtureColType}
                onChange={e => setNewFixtureColType(e.target.value)}
              >
                {SQL_TYPES.map(st => (
                  <option key={st} value={st}>{st}</option>
                ))}
              </select>
              <Button type="button" size="sm" variant="outline" className="h-6 px-2 text-[10px]" onClick={() => void addFixtureColumn()}>
                <Plus size={10} />
                {t('Add Column', '添加')}
              </Button>
            </div>
          </div>
        </details>
      ) : null}

      {rows.length === 0 ? (
        <p className="rounded-md border border-dashed border-border p-3 text-xs text-muted-foreground">
          {t(
            'No boundary test suite attached to this action yet. Click Add Case to build visual seed rows without raw SQL.',
            '当前动作尚未关联边界测试集，点击“添加用例”即可可视化录入种子行与并发修改模拟。'
          )}
        </p>
      ) : (
        <div className="overflow-x-auto rounded-md border border-border">
          <table className="w-full border-collapse text-left text-xs">
            <thead className="border-b border-border bg-muted/50 text-[11px] text-muted-foreground">
              {table.getHeaderGroups().map(headerGroup => (
                <tr key={headerGroup.id}>
                  {headerGroup.headers.map(header => (
                    <th key={header.id} className="whitespace-nowrap px-3 py-2 font-medium">
                      {header.isPlaceholder
                        ? null
                        : flexRender(header.column.columnDef.header, header.getContext())}
                    </th>
                  ))}
                  {onSaveSuite ? <th className="w-24 px-2 py-2 text-right font-medium">{t('Actions', '操作')}</th> : null}
                </tr>
              ))}
            </thead>
            <tbody>
              {table.getRowModel().rows.map((row, idx) => (
                <tr key={row.id} className="border-b border-border/60 last:border-0 hover:bg-muted/30">
                  {row.getVisibleCells().map(cell => (
                    <td key={cell.id} className="px-3 py-2 align-top">
                      {flexRender(cell.column.columnDef.cell, cell.getContext())}
                    </td>
                  ))}
                  {onSaveSuite && row.original.rawCase ? (
                    <td className="px-2 py-2 align-top text-right">
                      <div className="inline-flex items-center gap-0.5">
                        <button
                          type="button"
                          className="rounded p-1 text-muted-foreground hover:bg-accent hover:text-foreground"
                          title={t('Edit case', '编辑用例')}
                          onClick={() => openEditCase(idx, row.original.rawCase!)}
                        >
                          <Pencil size={12} />
                        </button>
                        <button
                          type="button"
                          className="rounded p-1 text-muted-foreground hover:bg-accent hover:text-foreground"
                          title={t('Duplicate case', '复制用例')}
                          onClick={() => void duplicateCase(row.original.rawCase!)}
                        >
                          <Copy size={12} />
                        </button>
                        <button
                          type="button"
                          className="rounded p-1 text-muted-foreground hover:bg-accent hover:text-destructive"
                          title={t('Delete case', '删除用例')}
                          onClick={() => void deleteCase(idx)}
                        >
                          <Trash2 size={12} />
                        </button>
                      </div>
                    </td>
                  ) : onSaveSuite ? <td /> : null}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {/* Visual Test Case Builder Dialog (zero raw SQL) */}
      <Dialog open={caseEditorOpen} onOpenChange={setCaseEditorOpen}>
        <DialogContent className="max-h-[88vh] overflow-y-auto sm:max-w-3xl" data-suite-case-dialog="">
          <DialogHeader>
            <DialogTitle>
              {editingIndex !== null
                ? t('Edit Boundary Test Case', '编辑边界测试用例')
                : t('New Boundary Test Case', '新建边界测试用例')}
            </DialogTitle>
            <DialogDescription>
              {t(
                'Define structured seed rows and simulated concurrent edits visually. DuckDB DDL/DML is compiled automatically.',
                '可视化配置种子行与并发修改模拟，后台自动编译安全的 DuckDB 建表、插入与并发更新语句。'
              )}
            </DialogDescription>
          </DialogHeader>

          {draftCase ? (
            <div className="space-y-4 text-xs">
              <div className="grid gap-2 sm:grid-cols-2">
                <label className="space-y-1">
                  <span className="text-muted-foreground">{t('Case ID', '用例 ID')}</span>
                  <Input
                    className="h-8 font-mono text-xs"
                    data-case-id-input=""
                    value={draftCase.id}
                    onChange={e => setDraftCase({ ...draftCase, id: e.target.value })}
                  />
                </label>
                <label className="space-y-1">
                  <span className="text-muted-foreground">{t('Display label', '用例名称')}</span>
                  <Input
                    className="h-8 text-xs"
                    data-case-label-input=""
                    value={draftCase.label}
                    onChange={e => setDraftCase({ ...draftCase, label: e.target.value })}
                  />
                </label>
                <label className="space-y-1">
                  <span className="text-muted-foreground">{t('Target IRI', '目标对象 IRI')}</span>
                  <Input
                    className="h-8 font-mono text-xs"
                    value={draftCase.targetIri}
                    onChange={e => setDraftCase({ ...draftCase, targetIri: e.target.value })}
                  />
                </label>
                <div className="grid grid-cols-2 gap-2">
                  <label className="space-y-1">
                    <span className="text-muted-foreground">{t('Tenant ID', '租户 ID')}</span>
                    <Input
                      className="h-8 font-mono text-xs"
                      value={draftCase.tenantId}
                      onChange={e => setDraftCase({ ...draftCase, tenantId: e.target.value })}
                    />
                  </label>
                  <label className="space-y-1">
                    <span className="text-muted-foreground">{t('Actor ID', '调用者')}</span>
                    <Input
                      className="h-8 font-mono text-xs"
                      value={draftCase.actorId}
                      onChange={e => setDraftCase({ ...draftCase, actorId: e.target.value })}
                    />
                  </label>
                </div>
              </div>

              <div className="grid gap-2 sm:grid-cols-2">
                <label className="space-y-1">
                  <span className="text-muted-foreground">{t('Expected Outcome', '预期结果')}</span>
                  <select
                    className="block h-8 w-full rounded-md border border-input bg-background px-2 font-mono text-xs"
                    data-case-outcome-select=""
                    value={draftCase.expectedOutcome}
                    onChange={e => setDraftCase({ ...draftCase, expectedOutcome: e.target.value as ActionTestCaseSpec['expectedOutcome'] })}
                  >
                    {OUTCOME_OPTIONS.map(o => (
                      <option key={o} value={o}>{o}</option>
                    ))}
                  </select>
                </label>
                <label className="space-y-1">
                  <span className="text-muted-foreground">{t('Expected Violation Code', '预期错误码（可选）')}</span>
                  <Input
                    className="h-8 font-mono text-xs"
                    value={draftCase.expectedViolationCode}
                    onChange={e => setDraftCase({ ...draftCase, expectedViolationCode: e.target.value })}
                  />
                </label>
              </div>

              <div className="space-y-1">
                <span className="text-muted-foreground">{t('Expected Conflict Columns', '预期冲突列')}</span>
                <ColumnMultiSelectChips
                  availableColumns={seedColList.map(n => ({ name: n }))}
                  selected={draftCase.expectedConflictColumns}
                  onChange={next => setDraftCase({ ...draftCase, expectedConflictColumns: next })}
                  chinese={chinese}
                  placeholder={t('Pick expected conflict columns…', '选择预期冲突列…')}
                  dataTestId="case-conflict-cols"
                />
              </div>

              <div className="space-y-1">
                <span className="text-muted-foreground">{t('Caller Roles', '调用角色')}</span>
                <div className="flex flex-wrap items-center gap-1">
                  {draftCase.roles.map(r => (
                    <Badge key={r} variant="secondary" className="gap-1 font-mono text-[10px]">
                      {r}
                      <button
                        type="button"
                        onClick={() => setDraftCase({ ...draftCase, roles: draftCase.roles.filter(x => x !== r) })}
                      >
                        ×
                      </button>
                    </Badge>
                  ))}
                  <Input
                    className="h-6 w-36 font-mono text-[10px]"
                    placeholder={t('Add role…', '添加角色…')}
                    value={roleDraft}
                    onChange={e => setRoleDraft(e.target.value)}
                    onKeyDown={e => {
                      if (e.key === 'Enter' && roleDraft.trim()) {
                        e.preventDefault()
                        if (!draftCase.roles.includes(roleDraft.trim())) {
                          setDraftCase({ ...draftCase, roles: [...draftCase.roles, roleDraft.trim()] })
                        }
                        setRoleDraft('')
                      }
                    }}
                  />
                </div>
              </div>

              {/* Typed Action Inputs */}
              <div className="space-y-1.5 rounded-md border border-border bg-muted/20 p-2.5">
                <div className="text-[11px] font-semibold">{t('Action Input Parameters', '动作输入参数')}</div>
                <div className="grid gap-2 sm:grid-cols-2">
                  {Array.from(new Set([...(action?.parameters ?? []).map(p => p.name), ...Object.keys(draftCase.inputs)])).map(pName => (
                    <label key={pName} className="space-y-0.5">
                      <span className="font-mono text-[10px] text-muted-foreground">{pName}</span>
                      <Input
                        className="h-7 font-mono text-xs"
                        value={draftCase.inputs[pName] ?? ''}
                        onChange={e =>
                          setDraftCase({ ...draftCase, inputs: { ...draftCase.inputs, [pName]: e.target.value } })
                        }
                      />
                    </label>
                  ))}
                </div>
              </div>

              {/* Visual Editable Seed Rows Grid */}
              <div className="space-y-1.5 rounded-md border border-border bg-muted/20 p-2.5" data-case-seed-grid="">
                <div className="flex items-center justify-between">
                  <span className="text-[11px] font-semibold">{t('Initial Seed Rows (DuckDB)', '初始种子行 (DuckDB)')}</span>
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    className="h-6 px-2 text-[10px]"
                    onClick={() => {
                      const blank: Record<string, string | null> = {}
                      for (const col of seedColList) blank[col] = ''
                      setDraftCase({ ...draftCase, seedRows: [...(draftCase.seedRows ?? []), blank] })
                    }}
                  >
                    <Plus size={10} />
                    {t('Add Row', '添加行')}
                  </Button>
                </div>
                {seedColList.length === 0 ? (
                  <p className="text-[11px] text-muted-foreground">{t('Add fixture columns first.', '请先添加夹具表列。')}</p>
                ) : (
                  <div className="overflow-x-auto rounded border border-border bg-background">
                    <table className="w-full text-left text-[10px]">
                      <thead className="border-b border-border bg-muted/40">
                        <tr>
                          {seedColList.map(col => (
                            <th key={col} className="whitespace-nowrap px-2 py-1 font-mono font-medium">{col}</th>
                          ))}
                          <th className="w-8 px-1 py-1" />
                        </tr>
                      </thead>
                      <tbody>
                        {(draftCase.seedRows ?? []).map((sRow, ri) => (
                          <tr key={`sr-${ri}`} className="border-b border-border/50 last:border-0">
                            {seedColList.map(col => {
                              const isNull = sRow[col] === null
                              return (
                                <td key={col} className="px-1.5 py-1">
                                  <div className="flex items-center gap-1">
                                    <Input
                                      className="h-6 min-w-20 font-mono text-[10px]"
                                      disabled={isNull}
                                      placeholder={isNull ? 'NULL' : ''}
                                      value={isNull ? '' : (sRow[col] ?? '')}
                                      onChange={e => {
                                        const nextRows = [...(draftCase.seedRows ?? [])]
                                        nextRows[ri] = { ...sRow, [col]: e.target.value }
                                        setDraftCase({ ...draftCase, seedRows: nextRows })
                                      }}
                                    />
                                    <button
                                      type="button"
                                      className={`rounded border px-1 py-0.5 font-mono text-[8px] ${
                                        isNull ? 'border-primary bg-primary/15 text-primary' : 'border-border text-muted-foreground'
                                      }`}
                                      title={t('Toggle SQL NULL', '切换为空值 NULL')}
                                      onClick={() => {
                                        const nextRows = [...(draftCase.seedRows ?? [])]
                                        nextRows[ri] = { ...sRow, [col]: isNull ? '' : null }
                                        setDraftCase({ ...draftCase, seedRows: nextRows })
                                      }}
                                    >
                                      N
                                    </button>
                                  </div>
                                </td>
                              )
                            })}
                            <td className="px-1 py-1">
                              <button
                                type="button"
                                className="rounded p-0.5 text-muted-foreground hover:text-destructive"
                                onClick={() =>
                                  setDraftCase({
                                    ...draftCase,
                                    seedRows: (draftCase.seedRows ?? []).filter((_, j) => j !== ri)
                                  })
                                }
                              >
                                <Trash2 size={10} />
                              </button>
                            </td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                )}
              </div>

              {/* Visual Simulate Concurrent DB Edit */}
              <div className="space-y-1.5 rounded-md border border-border bg-muted/20 p-2.5" data-case-concurrent-patch="">
                <div className="flex items-center justify-between">
                  <span className="text-[11px] font-semibold">
                    {t('Simulate Concurrent DB Edit (optional)', '模拟并发数据库修改（可选）')}
                  </span>
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    className="h-6 px-2 text-[10px]"
                    onClick={() =>
                      setPatchEntries(prev => [
                        ...prev,
                        { column: seedColList[0] ?? '', value: '', isNull: false }
                      ])
                    }
                  >
                    <Plus size={10} />
                    {t('Add Field Patch', '添加修改列')}
                  </Button>
                </div>
                {patchEntries.map((pe, pi) => (
                  <div key={`pe-${pi}`} className="flex items-center gap-1.5">
                    <select
                      className="h-7 w-44 rounded border border-border bg-background px-1.5 font-mono text-[10px]"
                      value={pe.column}
                      onChange={e => {
                        const next = [...patchEntries]
                        next[pi] = { ...pe, column: e.target.value }
                        setPatchEntries(next)
                      }}
                    >
                      {seedColList.map(c => (
                        <option key={c} value={c}>{c}</option>
                      ))}
                      {pe.column && !seedColList.includes(pe.column) ? (
                        <option value={pe.column}>{pe.column}</option>
                      ) : null}
                    </select>
                    <Input
                      className="h-7 flex-1 font-mono text-[10px]"
                      disabled={pe.isNull}
                      placeholder={pe.isNull ? 'NULL' : t('New concurrent value…', '并发写入的新值…')}
                      value={pe.isNull ? '' : pe.value}
                      onChange={e => {
                        const next = [...patchEntries]
                        next[pi] = { ...pe, value: e.target.value }
                        setPatchEntries(next)
                      }}
                    />
                    <label className="inline-flex cursor-pointer items-center gap-1 text-[10px]">
                      <Checkbox
                        checked={pe.isNull}
                        onCheckedChange={ch => {
                          const next = [...patchEntries]
                          next[pi] = { ...pe, isNull: ch === true }
                          setPatchEntries(next)
                        }}
                      />
                      NULL
                    </label>
                    <button
                      type="button"
                      className="rounded p-1 text-muted-foreground hover:text-destructive"
                      onClick={() => setPatchEntries(prev => prev.filter((_, j) => j !== pi))}
                    >
                      <Trash2 size={11} />
                    </button>
                  </div>
                ))}
              </div>
            </div>
          ) : null}

          <DialogFooter>
            <Button type="button" variant="outline" onClick={() => setCaseEditorOpen(false)}>
              {t('Cancel', '取消')}
            </Button>
            <Button type="button" data-suite-save-case="" disabled={busy} onClick={() => void commitCase()}>
              <Save size={13} />
              {t('Save Case to Suite Draft', '保存用例至测试集草稿')}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}
