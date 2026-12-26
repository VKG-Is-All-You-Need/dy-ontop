import { useMemo } from 'react'
import {
  createColumnHelper,
  flexRender,
  getCoreRowModel,
  useReactTable
} from '@tanstack/react-table'
import { CheckCircle2, Play, RotateCcw, XCircle } from 'lucide-react'
import { Button } from '@/components/ui/button'
import type {
  ActionSuiteCaseResult,
  ActionSuiteResult,
  ActionTestSuiteItem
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
}

const columnHelper = createColumnHelper<MergedCaseRow>()

export function ActionTestSuiteRunner({
  suite,
  result,
  chinese,
  busy,
  onRunSuite
}: {
  suite: ActionTestSuiteItem | null
  result: ActionSuiteResult | null
  chinese: boolean
  busy: boolean
  onRunSuite: () => Promise<void>
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)

  const rows = useMemo<MergedCaseRow[]>(() => {
    const byId = new Map<string, ActionSuiteCaseResult>()
    for (const c of result?.cases ?? []) byId.set(c.id, c)
    if (suite && suite.cases.length > 0) {
      return suite.cases.map(tc => {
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
          conflictColumns: cols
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
      conflictColumns: res.conflictColumns ?? []
    }))
  }, [suite, result])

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
        cell: info => (
          <code className="font-mono text-[10px] text-foreground">{info.getValue()}</code>
        )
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
        <Button
          type="button"
          size="sm"
          variant="outline"
          data-actions-run-suite-inline=""
          disabled={busy || !suite}
          onClick={() => void onRunSuite()}
        >
          <Play size={13} />
          {t('Run Sandbox Suite', '运行沙盒测试')}
        </Button>
      </div>

      {rows.length === 0 ? (
        <p className="rounded-md border border-dashed border-border p-3 text-xs text-muted-foreground">
          {t(
            'No boundary test suite attached to this action yet.',
            '当前动作尚未关联边界测试集，可载入维保示例草稿或通过 Agent 生成。'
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
                </tr>
              ))}
            </thead>
            <tbody>
              {table.getRowModel().rows.map(row => (
                <tr key={row.id} className="border-b border-border/60 last:border-0 hover:bg-muted/30">
                  {row.getVisibleCells().map(cell => (
                    <td key={cell.id} className="px-3 py-2 align-top">
                      {flexRender(cell.column.columnDef.cell, cell.getContext())}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  )
}
