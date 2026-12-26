import { useMemo } from 'react'
import {
  createColumnHelper,
  flexRender,
  getCoreRowModel,
  useReactTable
} from '@tanstack/react-table'
import { ShieldCheck, TriangleAlert } from 'lucide-react'
import {
  shortIriName,
  type ActionColumnLockRow,
  type ActionContractItem,
  type UpdateConcurrencyMode
} from './actions-types'

const columnHelper = createColumnHelper<ActionColumnLockRow>()

export function ActionUpdateMatrixEditor({
  action,
  chinese,
  busy,
  onChangeConcurrencyMode
}: {
  action: ActionContractItem
  chinese: boolean
  busy: boolean
  onChangeConcurrencyMode: (mode: UpdateConcurrencyMode) => Promise<void>
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)

  const columns = useMemo(
    () => [
      columnHelper.accessor('column', {
        header: () => t('Column', '数据库列'),
        cell: info => <span className="font-mono text-xs font-medium">{info.getValue()}</span>
      }),
      columnHelper.accessor('updatable', {
        header: () => t('Updatable (SET)', '可更新 (SET)'),
        cell: info =>
          info.getValue() ? (
            <span className="rounded bg-primary/10 px-1.5 py-0.5 font-mono text-[10px] font-medium text-primary">
              SET = ?
            </span>
          ) : (
            <span className="text-[11px] text-muted-foreground">—</span>
          )
      }),
      columnHelper.accessor('originalLocked', {
        header: () => t('Original Lock', '原值乐观锁'),
        cell: info =>
          info.getValue() ? (
            <span className="rounded border border-emerald-500/40 bg-emerald-500/10 px-1.5 py-0.5 text-[10px] font-medium text-emerald-700 dark:text-emerald-300">
              {t('Checked', '已锁定')}
            </span>
          ) : (
            <span className="text-[11px] text-muted-foreground">{t('No', '未锁')}</span>
          )
      }),
      columnHelper.accessor('nullSafe', {
        header: () => t('NULL-Safe Predicate', '空值安全谓词'),
        cell: info =>
          info.getValue() ? (
            <code className="rounded border border-border bg-muted/50 px-1.5 py-0.5 font-mono text-[10px]">
              IS NOT DISTINCT FROM ?
            </code>
          ) : (
            <span className="font-mono text-[10px] text-muted-foreground">= ?</span>
          )
      }),
      columnHelper.accessor('derivedParam', {
        header: () => t('Derived Snapshot Binding', '改前快照绑定参数'),
        cell: info => (
          <span className="font-mono text-[11px] text-muted-foreground">
            {info.getValue() || '—'}
          </span>
        )
      })
    ],
    [chinese]
  )

  const table = useReactTable({
    data: action.columns,
    columns,
    getCoreRowModel: getCoreRowModel()
  })

  return (
    <div className="min-w-0 space-y-3 overflow-hidden rounded-lg border border-border bg-card p-3.5" data-action-update-matrix="">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="min-w-0 space-y-1">
          <div className="flex flex-wrap items-center gap-2">
            <h4 className="font-mono text-sm font-semibold">{shortIriName(action.actionIri)}</h4>
            <span className="rounded border border-border bg-muted/50 px-1.5 py-0.5 font-mono text-[10px]">
              v{action.actionVersion}
            </span>
            <span className="rounded border border-border bg-muted/50 px-1.5 py-0.5 font-mono text-[10px]">
              {action.targetMode}
            </span>
            {action.table ? (
              <span className="rounded border border-border bg-background px-1.5 py-0.5 font-mono text-[10px] text-muted-foreground">
                {action.table}
              </span>
            ) : null}
          </div>
          <p className="break-all font-mono text-[11px] text-muted-foreground">
            {action.targetClassIri} · dialect={action.dialect} · source={action.dataSource}
          </p>
        </div>

        <label className="flex min-w-0 max-w-full flex-col gap-1 text-[11px]">
          <span className="font-medium text-muted-foreground">
            {t('Update Properties · Optimistic Concurrency', 'Update Properties · 并发锁策略')}
          </span>
          <select
            data-action-concurrency-mode=""
            disabled={busy}
            value={action.concurrencyMode}
            onChange={e => void onChangeConcurrencyMode(e.target.value as UpdateConcurrencyMode)}
            className="h-8 w-full min-w-0 max-w-full truncate rounded-md border border-input bg-background px-2 font-mono text-xs"
          >
            <option value="KEY_AND_MODIFIED_ORIGINALS">
              {t('Key & Modified Originals (IS NOT DISTINCT FROM)', '键 + 改前原值 (IS NOT DISTINCT FROM)')}
            </option>
            <option value="KEY_AND_ROW_VERSION">
              {t('Key & Row Version (row_version = ?)', '键 + 行版本 (row_version = ?)')}
            </option>
            <option value="KEY_ONLY">
              {t('Key Only (Weak concurrency)', '仅主键 (弱并发)')}
            </option>
          </select>
        </label>
      </div>

      {action.weakConcurrency || action.concurrencyMode === 'KEY_ONLY' ? (
        <div className="flex items-center gap-2 rounded-md border border-amber-500/45 bg-amber-500/12 px-3 py-1.5 text-xs text-amber-800 dark:text-amber-200">
          <TriangleAlert size={14} className="shrink-0" />
          <span>
            {t(
              'KEY_ONLY mode does not detect concurrent edits to non-key columns. Prefer KEY_AND_MODIFIED_ORIGINALS or KEY_AND_ROW_VERSION.',
              'KEY_ONLY 模式无法检测非键列的并发修改；建议切换至 KEY_AND_MODIFIED_ORIGINALS 或 KEY_AND_ROW_VERSION。'
            )}
          </span>
        </div>
      ) : (
        <div className="flex items-center gap-2 rounded-md border border-emerald-500/35 bg-emerald-500/8 px-3 py-1.5 text-xs text-emerald-800 dark:text-emerald-200">
          <ShieldCheck size={14} className="shrink-0" />
          <span>
            {action.concurrencyMode === 'KEY_AND_MODIFIED_ORIGINALS'
              ? t(
                  'ANSI NULL-safe column optimistic lock (IS NOT DISTINCT FROM ?) enabled; zero-row conflicts report exact diverged columns.',
                  '已启用 ANSI 空值安全列级乐观锁（IS NOT DISTINCT FROM ?）；0 行更新时将在同一事务内精确归因冲突列名。'
                )
              : t(
                  'Row-version optimistic lock enabled (version = version + 1).',
                  '已启用行版本乐观锁（version = version + 1）。'
                )}
          </span>
        </div>
      )}

      {action.functionGuards.length > 0 ? (
        <div className="flex flex-wrap items-center gap-1.5 text-xs">
          <span className="text-muted-foreground">{t('Function guards:', '前置函数守卫：')}</span>
          {action.functionGuards.map(g => (
            <span
              key={g}
              className="rounded border border-primary/40 bg-primary/8 px-2 py-0.5 font-mono text-[11px]"
            >
              {g}
            </span>
          ))}
        </div>
      ) : null}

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
                  <td key={cell.id} className="px-3 py-2 align-middle">
                    {flexRender(cell.column.columnDef.cell, cell.getContext())}
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <div className="space-y-1">
        <div className="text-[11px] font-medium text-muted-foreground">
          {t('Generated Parameterized SQL DML', '已生成参数化 SQL DML')}
        </div>
        <pre
          data-action-sql-preview=""
          className="overflow-x-auto rounded-md border border-border bg-muted/35 p-2.5 font-mono text-[11px] leading-relaxed text-foreground"
        >
          {action.sqlPreview || t('No SQL template found.', '未检测到 SQL 模板。')}
        </pre>
      </div>
    </div>
  )
}
