import { useMemo, useRef, useState } from 'react'
import {
  flexRender,
  getCoreRowModel,
  useReactTable,
  type ColumnDef
} from '@tanstack/react-table'
import { useVirtualizer } from '@tanstack/react-virtual'
import {
  AlertTriangle,
  Check,
  Filter,
  History,
  Pencil,
  RotateCcw,
  Send,
  ShieldCheck,
  X
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Switch } from '@/components/ui/switch'
import type { WorkbenchContextCapsule } from '../context-bus/workbench-context-bus'
import type {
  ColumnQuality,
  DataWindowRow,
  PipelinePreviewPayload
} from '../pipeline/pipeline-types'

export type DataWindowBuffer = 'primary' | 'errorReview' | 'filtered' | 'originalShadow'

const EMPTY_COLUMNS: string[] = []
const EMPTY_QUALITY: ColumnQuality[] = []
const EMPTY_ROWS: DataWindowRow[] = []

function statusBadgeClass(status: string): string {
  switch (status) {
    case 'HumanModified':
      return 'bg-amber-500/15 text-amber-700 dark:text-amber-300 border-amber-500/40'
    case 'RuleTransformed':
      return 'bg-sky-500/15 text-sky-700 dark:text-sky-300 border-sky-500/40'
    case 'LLMExtracted':
    case 'PendingReview':
      return 'bg-violet-500/15 text-violet-700 dark:text-violet-300 border-violet-500/40'
    case 'Rejected':
      return 'bg-destructive/15 text-destructive border-destructive/30'
    default:
      return 'bg-muted text-muted-foreground border-border'
  }
}

export function SemanticDataWindow({
  projectId,
  projectName,
  chinese,
  preview,
  activeBuffer,
  onSelectBuffer,
  busy,
  onSaveOverride,
  onSendCapsule
}: {
  projectId: string
  projectName: string
  chinese: boolean
  preview: PipelinePreviewPayload | null
  activeBuffer: DataWindowBuffer
  onSelectBuffer: (buf: DataWindowBuffer) => void
  busy: boolean
  onSaveOverride: (args: {
    row: DataWindowRow
    patches: Record<string, string>
    decision: 'PATCH_AND_ACCEPT' | 'REJECT_ROW' | 'REVERT'
  }) => Promise<void>
  onSendCapsule: (capsule: WorkbenchContextCapsule, instruction: string) => Promise<void>
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const [editsByAnchor, setEditsByAnchor] = useState<Record<string, Record<string, string>>>({})
  const [editingPrimaryRow, setEditingPrimaryRow] = useState<string | null>(null)
  const [editAllColsByAnchor, setEditAllColsByAnchor] = useState<Record<string, boolean>>({})
  const scrollParentRef = useRef<HTMLDivElement | null>(null)

  const columns = preview?.columns ?? EMPTY_COLUMNS
  const qualityByCol = useMemo(() => {
    const map = new Map<string, ColumnQuality>()
    for (const q of preview?.columnQuality ?? EMPTY_QUALITY) map.set(q.column, q)
    return map
  }, [preview?.columnQuality])

  const primaryRows = preview?.primary ?? EMPTY_ROWS
  const errorRows = preview?.errorReview ?? EMPTY_ROWS
  const filteredRows = preview?.filtered ?? EMPTY_ROWS
  const originalRows = preview?.originalShadow ?? EMPTY_ROWS
  const counts = preview?.counts ?? {
    primary: primaryRows.length,
    errorReview: errorRows.length,
    filtered: filteredRows.length,
    originalShadow: originalRows.length
  }

  const primaryColumns = useMemo<ColumnDef<DataWindowRow>[]>(() => {
    const base: ColumnDef<DataWindowRow>[] = [
      {
        id: 'status',
        header: () => t('State', '状态'),
        cell: ({ row }) => {
          const isEditing = editingPrimaryRow === row.original.rowAnchorKey
          return (
            <div className="flex items-center gap-1">
              <span
                className={`inline-block rounded border px-1.5 py-0.5 text-[10px] font-medium ${statusBadgeClass(row.original.status)}`}
              >
                {row.original.status}
              </span>
              {!isEditing ? (
                <button
                  type="button"
                  title={t('Edit row inline', '行内编辑覆写')}
                  data-dw-primary-edit={row.original.rowAnchorKey}
                  className="rounded p-0.5 text-muted-foreground hover:bg-accent hover:text-foreground"
                  onClick={() => setEditingPrimaryRow(row.original.rowAnchorKey)}
                >
                  <Pencil size={11} />
                </button>
              ) : (
                <>
                  <button
                    type="button"
                    disabled={busy}
                    title={t('Save override', '保存覆写')}
                    className="rounded p-0.5 text-emerald-600 hover:bg-emerald-500/15"
                    onClick={() => {
                      const patches = editsByAnchor[row.original.rowAnchorKey] ?? {}
                      if (Object.keys(patches).length > 0) {
                        void onSaveOverride({ row: row.original, patches, decision: 'PATCH_AND_ACCEPT' })
                      }
                      setEditingPrimaryRow(null)
                    }}
                  >
                    <Check size={12} />
                  </button>
                  <button
                    type="button"
                    title={t('Cancel edit', '取消编辑')}
                    className="rounded p-0.5 text-muted-foreground hover:bg-accent"
                    onClick={() => setEditingPrimaryRow(null)}
                  >
                    <X size={12} />
                  </button>
                </>
              )}
              {row.original.status === 'HumanModified' ? (
                <button
                  type="button"
                  disabled={busy}
                  title={t('Revert override', '撤销覆写')}
                  className="rounded p-0.5 text-muted-foreground hover:bg-accent hover:text-foreground"
                  onClick={() => void onSaveOverride({ row: row.original, patches: {}, decision: 'REVERT' })}
                >
                  <RotateCcw size={11} />
                </button>
              ) : null}
            </div>
          )
        }
      }
    ]
    for (const col of columns) {
      base.push({
        id: col,
        header: () => col,
        cell: ({ row }) => {
          const isEditing = editingPrimaryRow === row.original.rowAnchorKey
          if (isEditing) {
            const pending = editsByAnchor[row.original.rowAnchorKey]
            const draftVal =
              pending && Object.prototype.hasOwnProperty.call(pending, col)
                ? pending[col]
                : (row.original.cells?.[col] ?? '')
            return (
              <Input
                className="h-6 min-w-[5rem] font-mono text-[11px]"
                value={draftVal}
                onChange={e =>
                  setEditsByAnchor(prev => ({
                    ...prev,
                    [row.original.rowAnchorKey]: {
                      ...(prev[row.original.rowAnchorKey] ?? {}),
                      [col]: e.target.value
                    }
                  }))
                }
              />
            )
          }
          const val = row.original.cells?.[col]
          return (
            <span
              className={val === null || val === undefined || val === '' ? 'cursor-text italic text-muted-foreground' : 'cursor-text font-mono'}
              onDoubleClick={() => setEditingPrimaryRow(row.original.rowAnchorKey)}
            >
              {val === null || val === undefined || val === '' ? 'NULL' : val}
            </span>
          )
        }
      })
    }
    return base
  }, [busy, chinese, columns, editingPrimaryRow, editsByAnchor, onSaveOverride])

  const coreRowModel = useMemo(() => getCoreRowModel<DataWindowRow>(), [])

  const primaryTable = useReactTable({
    data: primaryRows,
    columns: primaryColumns,
    getCoreRowModel: coreRowModel,
    autoResetPageIndex: false
  })

  const tableRows = primaryTable.getRowModel().rows
  const rowVirtualizer = useVirtualizer({
    count: tableRows.length,
    getScrollElement: () => scrollParentRef.current,
    estimateSize: () => 34,
    overscan: 10
  })

  const getEditVal = (row: DataWindowRow, col: string): string => {
    const pending = editsByAnchor[row.rowAnchorKey]
    if (pending && Object.prototype.hasOwnProperty.call(pending, col)) {
      return pending[col]
    }
    return row.cells[col] ?? ''
  }

  const setEditVal = (anchorKey: string, col: string, value: string): void => {
    setEditsByAnchor((prev) => ({
      ...prev,
      [anchorKey]: { ...(prev[anchorKey] ?? {}), [col]: value }
    }))
  }

  const triggerDiagnoseAgent = async (targetRow?: DataWindowRow): Promise<void> => {
    const sampleErr = targetRow ?? errorRows[0]
    await onSendCapsule(
      {
        projectId,
        projectName,
        module: 'pipeline',
        kind: 'datawindow-diagnostic',
        label: sampleErr?.keyDisplay ?? preview?.pipelineName ?? projectName,
        summary: {
          pipelineId: preview?.pipelineId,
          activeNodeId: preview?.activeNodeId,
          errorCount: counts.errorReview,
          filteredCount: counts.filtered,
          reasonCode: sampleErr?.reasonCode,
          diagnosticMessage: sampleErr?.diagnosticMessage,
          offendingColumn: sampleErr?.diagnostics?.[0]?.column,
          sampleRow: sampleErr?.cells,
          sourceFile: sampleErr?.sourceFile,
          anchorLocation: sampleErr?.anchorLocation,
          verbatimQuote: sampleErr?.verbatimQuote
        }
      },
      t(
        'First call workspace_pipeline_inspect to read the full spec and active buffer rows, then propose an upstream cleaning patch (filterExpression, CASE imputation, or SHACL adjustment) via workspace_pipeline_propose using upsertNodes and save-as set to a bare slug (e.g. draft) or *.pipeline.draft.json. Do not overwrite saved files.',
        '请先调用 workspace_pipeline_inspect 读取完整 spec 与当前缓冲区样本，再调用 workspace_pipeline_propose（使用 upsertNodes 提交上游 filterExpression、CASE 补齐或 SHACL 修订补丁，save-as 传纯草稿名如 draft 或 *.pipeline.draft.json）输出可对比草稿，不要覆盖已保存文件。'
      )
    )
  }

  const tabs: readonly {
    id: DataWindowBuffer
    en: string
    zh: string
    count: number
    icon: React.ComponentType<{ size?: number; className?: string }>
  }[] = [
    { id: 'primary', en: 'Primary', zh: 'Primary 主有效区', count: counts.primary, icon: ShieldCheck },
    { id: 'errorReview', en: 'Error / Review', zh: 'Error / Review 异常与待审区', count: counts.errorReview, icon: AlertTriangle },
    { id: 'filtered', en: 'Filter', zh: 'Filter 规则筛除区', count: counts.filtered, icon: Filter },
    { id: 'originalShadow', en: 'Original & Lineage', zh: 'Original 原始影子与血缘', count: counts.originalShadow, icon: History }
  ]

  return (
    <section
      data-semantic-datawindow=""
      aria-label={t('Semantic DataWindow', 'Semantic DataWindow 语义数据窗口')}
      className="flex min-h-0 flex-1 flex-col overflow-hidden bg-background"
    >
      {/* 4-buffer tab strip */}
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-border bg-card/50 px-3 py-1.5">
        <div className="flex flex-wrap items-center gap-1" role="tablist">
          {tabs.map(({ id, en, zh, count, icon: Icon }) => {
            const active = activeBuffer === id
            return (
              <button
                key={id}
                type="button"
                role="tab"
                aria-selected={active}
                data-dw-tab={id}
                onClick={() => onSelectBuffer(id)}
                className={`inline-flex items-center gap-1.5 rounded-md border px-2.5 py-1 text-xs font-medium transition-colors ${
                  active
                    ? id === 'errorReview' && count > 0
                      ? 'border-destructive/50 bg-destructive/10 text-foreground'
                      : 'border-primary/60 bg-primary/10 text-foreground'
                    : 'border-transparent text-muted-foreground hover:bg-accent hover:text-foreground'
                }`}
              >
                <Icon size={12} />
                <span>{t(en, zh)}</span>
                <span
                  data-dw-count={id}
                  className={`rounded px-1 text-[10px] tabular-nums ${
                    id === 'errorReview' && count > 0
                      ? 'bg-destructive/15 text-destructive'
                      : 'bg-muted text-muted-foreground'
                  }`}
                >
                  {count}
                </span>
              </button>
            )
          })}
        </div>

        <div className="flex items-center gap-1.5">
          {errorRows.length > 0 ? (
            <Button
              type="button"
              size="sm"
              variant="outline"
              className="h-6 px-2 text-[11px]"
              data-dw-agent-diagnose=""
              onClick={() => void triggerDiagnoseAgent()}
            >
              <Send size={11} />
              {t('Diagnose & Patch Rule with Agent', '让 Agent 诊断异常并补上游清洗规则')}
            </Button>
          ) : null}
        </div>
      </div>

      {/* Buffer body */}
      <div className="min-h-0 flex-1 overflow-auto p-3">
        {!preview ? (
          <div className="flex h-full items-center justify-center rounded-lg border border-dashed border-border p-6 text-xs text-muted-foreground">
            {t(
              'Click Run Preview to evaluate the dual-track pipeline across DuckDB, Ontop Lenses, and RDF4J ShaclSail.',
              '点击「运行预览」以在 DuckDB、Ontop Lenses 与 RDF4J ShaclSail 上计算四缓冲区数据窗口。'
            )}
          </div>
        ) : null}

        {/* Primary buffer */}
        {preview && activeBuffer === 'primary' ? (
          <div className="flex h-full min-h-0 flex-col gap-2.5" data-dw-panel="primary">
            {columns.length > 0 ? (
              <div className="grid shrink-0 grid-cols-2 gap-2 sm:grid-cols-3 lg:grid-cols-5">
                {columns.map((col) => {
                  const q = qualityByCol.get(col)
                  const pct = Math.round((q?.validRatio ?? 1) * 100)
                  const nnPct = Math.round((q?.nonNullRatio ?? 1) * 100)
                  return (
                    <div
                      key={col}
                      data-dw-quality-bar={col}
                      className="rounded-md border border-border bg-card px-2 py-1.5 text-[11px]"
                    >
                      <div className="flex items-center justify-between gap-1">
                        <span className="truncate font-mono font-medium">{col}</span>
                        <span className="shrink-0 text-[10px] tabular-nums text-muted-foreground">{pct}%</span>
                      </div>
                      <div className="mt-1 h-1.5 w-full overflow-hidden rounded-full bg-muted">
                        <div
                          className={`h-full transition-all ${
                            pct < 100 ? 'bg-amber-500' : 'bg-emerald-500'
                          }`}
                          style={{ width: `${Math.max(0, Math.min(100, pct))}%` }}
                        />
                      </div>
                      <div className="mt-0.5 flex items-center justify-between text-[9px] text-muted-foreground">
                        <span>{q?.type ?? 'VARCHAR'}</span>
                        <span>{t('non-null', '非空')} {nnPct}%</span>
                      </div>
                    </div>
                  )
                })}
              </div>
            ) : null}

            <div
              ref={scrollParentRef}
              className="min-h-0 flex-1 overflow-auto rounded-lg border border-border bg-card"
            >
              {primaryRows.length === 0 ? (
                <p className="p-4 text-xs text-muted-foreground">
                  {t('No clean rows in Primary buffer yet.', 'Primary 主有效区暂无通过校验的数据行。')}
                </p>
              ) : (
                <table className="w-full border-collapse text-left text-xs">
                  <thead className="sticky top-0 z-10 border-b border-border bg-muted text-[11px] text-muted-foreground">
                    {primaryTable.getHeaderGroups().map((hg) => (
                      <tr key={hg.id}>
                        {hg.headers.map((header) => (
                          <th key={header.id} className="whitespace-nowrap px-3 py-2 font-medium">
                            {flexRender(header.column.columnDef.header, header.getContext())}
                          </th>
                        ))}
                      </tr>
                    ))}
                  </thead>
                  <tbody>
                    {rowVirtualizer.getVirtualItems().length > 0 ? (
                      <>
                        {rowVirtualizer.getVirtualItems()[0].start > 0 ? (
                          <tr>
                            <td colSpan={primaryColumns.length} style={{ height: rowVirtualizer.getVirtualItems()[0].start }} />
                          </tr>
                        ) : null}
                        {rowVirtualizer.getVirtualItems().map((vRow) => {
                          const row = tableRows[vRow.index]
                          return (
                            <tr
                              key={row.id}
                              data-dw-primary-row={row.original.rowAnchorKey}
                              className="border-b border-border/60 last:border-0 hover:bg-muted/40"
                            >
                              {row.getVisibleCells().map((cell) => (
                                <td key={cell.id} className="max-w-xs truncate px-3 py-1.5 align-middle">
                                  {flexRender(cell.column.columnDef.cell, cell.getContext())}
                                </td>
                              ))}
                            </tr>
                          )
                        })}
                        {rowVirtualizer.getTotalSize() - (rowVirtualizer.getVirtualItems()[rowVirtualizer.getVirtualItems().length - 1]?.end ?? 0) > 0 ? (
                          <tr>
                            <td
                              colSpan={primaryColumns.length}
                              style={{
                                height:
                                  rowVirtualizer.getTotalSize() -
                                  (rowVirtualizer.getVirtualItems()[rowVirtualizer.getVirtualItems().length - 1]?.end ?? 0)
                              }}
                            />
                          </tr>
                        ) : null}
                      </>
                    ) : (
                      tableRows.map((row) => (
                        <tr
                          key={row.id}
                          data-dw-primary-row={row.original.rowAnchorKey}
                          className="border-b border-border/60 last:border-0 hover:bg-muted/40"
                        >
                          {row.getVisibleCells().map((cell) => (
                            <td key={cell.id} className="max-w-xs truncate px-3 py-1.5 align-middle">
                              {flexRender(cell.column.columnDef.cell, cell.getContext())}
                            </td>
                          ))}
                        </tr>
                      ))
                    )}
                  </tbody>
                </table>
              )}
            </div>
          </div>
        ) : null}

        {/* Error / Review buffer */}
        {preview && activeBuffer === 'errorReview' ? (
          <div className="space-y-2.5" data-dw-panel="errorReview">
            {errorRows.length === 0 ? (
              <p className="rounded-lg border border-border bg-card p-4 text-xs text-muted-foreground">
                {t('No validation errors or pending document extractions.', '当前无 SHACL/规则异常或待审文档抽取候选。')}
              </p>
            ) : (
              errorRows.map((row) => {
                const isDoc = row.originTrack === 'doc-extract'
                const offendingCols = new Set(
                  (row.diagnostics ?? []).map((d) => d.column).filter(Boolean)
                )
                const showAllCols = Boolean(editAllColsByAnchor[row.rowAnchorKey])
                const editCols = isDoc
                  ? ['item']
                  : showAllCols
                    ? Object.keys(row.cells)
                    : offendingCols.size > 0
                      ? [...offendingCols]
                      : Object.keys(row.cells).slice(0, 3)

                return (
                  <div
                    key={row.rowAnchorKey}
                    data-dw-error-row={row.rowAnchorKey}
                    className="rounded-lg border border-border bg-card p-3 text-xs"
                  >
                    <div className="flex flex-wrap items-start justify-between gap-2">
                      <div className="min-w-0 space-y-1">
                        <div className="flex flex-wrap items-center gap-1.5">
                          <span
                            className={`rounded border px-1.5 py-0.5 text-[10px] font-medium ${
                              isDoc
                                ? 'border-violet-500/40 bg-violet-500/15 text-violet-700 dark:text-violet-300'
                                : 'border-destructive/40 bg-destructive/15 text-destructive'
                            }`}
                          >
                            {row.reasonCode ?? (isDoc ? 'DOC_REVIEW' : 'VALIDATION_ERROR')}
                          </span>
                          <span className="font-mono text-[11px] font-semibold">{row.keyDisplay}</span>
                        </div>
                        <p className="text-[11px] text-muted-foreground">{row.diagnosticMessage}</p>
                        {isDoc && row.verbatimQuote ? (
                          <blockquote className="mt-1 border-l-2 border-violet-500/50 pl-2 text-[11px] italic text-foreground/90">
                            <span className="not-italic text-muted-foreground">
                              {row.sourceFile} · {row.anchorLocation}:{' '}
                            </span>
                            “{row.verbatimQuote}”
                          </blockquote>
                        ) : null}
                      </div>

                      <div className="flex shrink-0 flex-wrap items-center gap-1.5">
                        <Button
                          type="button"
                          size="sm"
                          variant="ghost"
                          className="h-7 px-2 text-[11px]"
                          onClick={() => void triggerDiagnoseAgent(row)}
                        >
                          <Send size={11} />
                          {t('Ask Agent', '交由 Agent 诊断')}
                        </Button>
                        <Button
                          type="button"
                          size="sm"
                          variant="outline"
                          className="h-7 px-2 text-[11px]"
                          data-dw-reject-row=""
                          disabled={busy}
                          onClick={() =>
                            void onSaveOverride({
                              row,
                              patches: {},
                              decision: 'REJECT_ROW'
                            })
                          }
                        >
                          <X size={11} />
                          {t('Reject', '驳回')}
                        </Button>
                        <Button
                          type="button"
                          size="sm"
                          className="h-7 px-2.5 text-[11px]"
                          data-dw-accept-row=""
                          disabled={busy}
                          onClick={() => {
                            const patches: Record<string, string> = {}
                            for (const col of editCols) {
                              patches[col] = getEditVal(row, col)
                            }
                            void onSaveOverride({
                              row,
                              patches,
                              decision: 'PATCH_AND_ACCEPT'
                            })
                          }}
                        >
                          <Check size={11} />
                          {t('Re-validate & Merge to Primary', '重验合入 Primary')}
                        </Button>
                      </div>
                    </div>

                    <div className="mt-2 space-y-1.5 border-t border-border/70 pt-2">
                      {!isDoc && Object.keys(row.cells).length > editCols.length || showAllCols ? (
                        <label className="inline-flex items-center gap-1.5 text-[10px] text-muted-foreground">
                          <Switch
                            checked={showAllCols}
                            onCheckedChange={checked =>
                              setEditAllColsByAnchor(prev => ({ ...prev, [row.rowAnchorKey]: checked }))
                            }
                          />
                          {t('Edit all columns', '编辑全部列')}
                        </label>
                      ) : null}
                      <div className="flex flex-wrap items-end gap-2">
                      {editCols.map((col) => (
                        <label key={col} className="space-y-0.5 text-[10px]">
                          <span className="font-mono text-muted-foreground">
                            {col}
                            {offendingCols.has(col) ? ' *' : ''}
                          </span>
                          <Input
                            className="h-7 w-40 font-mono text-xs"
                            data-dw-inline-input={col}
                            value={getEditVal(row, col)}
                            placeholder={isDoc ? '' : 'NULL'}
                            onChange={(e) => setEditVal(row.rowAnchorKey, col, e.target.value)}
                          />
                        </label>
                      ))}
                      </div>
                    </div>
                  </div>
                )
              })
            )}
          </div>
        ) : null}

        {/* Filter buffer */}
        {preview && activeBuffer === 'filtered' ? (
          <div className="overflow-auto rounded-lg border border-border bg-card" data-dw-panel="filtered">
            {filteredRows.length === 0 ? (
              <p className="p-4 text-xs text-muted-foreground">
                {t('No rows were excluded by active filterExpression rules.', '当前规则未筛除任何数据行。')}
              </p>
            ) : (
              <table className="w-full text-left text-xs">
                <thead className="sticky top-0 border-b border-border bg-muted text-[11px] text-muted-foreground">
                  <tr>
                    <th className="px-3 py-2 font-medium">{t('Row Key', '行键')}</th>
                    <th className="px-3 py-2 font-medium">{t('Excluded By', '拦截节点')}</th>
                    <th className="px-3 py-2 font-medium">{t('Condition', '命中规则')}</th>
                    <th className="px-3 py-2 font-medium">{t('Snapshot', '字段快照')}</th>
                  </tr>
                </thead>
                <tbody>
                  {filteredRows.map((row) => (
                    <tr key={row.rowAnchorKey} data-dw-filtered-row={row.rowAnchorKey} className="border-b border-border/60 last:border-0">
                      <td className="px-3 py-2 font-mono font-medium">{row.keyDisplay}</td>
                      <td className="px-3 py-2">{row.excludedByNodeLabel || row.excludedByNodeId || '—'}</td>
                      <td className="px-3 py-2 font-mono text-[11px] text-muted-foreground">{row.filterCondition ?? row.reasonCode}</td>
                      <td className="max-w-md truncate px-3 py-2 font-mono text-[11px] text-muted-foreground">
                        {JSON.stringify(row.cells)}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
        ) : null}

        {/* Original shadow & PROV-O lineage buffer */}
        {preview && activeBuffer === 'originalShadow' ? (
          <div className="space-y-3" data-dw-panel="originalShadow">
            <div className="overflow-auto rounded-lg border border-border bg-card">
              {originalRows.length === 0 ? (
                <p className="p-4 text-xs text-muted-foreground">
                  {t('No original shadow rows sampled.', '暂无原始影子快照行。')}
                </p>
              ) : (
                <table className="w-full text-left text-xs">
                  <thead className="sticky top-0 border-b border-border bg-muted text-[11px] text-muted-foreground">
                    <tr>
                      <th className="px-3 py-2 font-medium">{t('Row Key', '行键')}</th>
                      <th className="px-3 py-2 font-medium">{t('State', '状态')}</th>
                      <th className="px-3 py-2 font-medium">{t('Original → Current', 'Original 原值 → Current 现值')}</th>
                      <th className="px-3 py-2 font-medium">{t('Action', '操作')}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {originalRows.map((row) => {
                      const diffs: string[] = []
                      for (const key of Object.keys(row.originalCells ?? {})) {
                        const o = row.originalCells?.[key] ?? 'NULL'
                        const c = row.cells?.[key] ?? 'NULL'
                        if (o !== c) diffs.push(`${key}: ${o} → ${c}`)
                      }
                      const hasOverride = row.overrideState && row.overrideState !== 'NONE'
                      return (
                        <tr key={row.rowAnchorKey} className="border-b border-border/60 last:border-0">
                          <td className="px-3 py-2 font-mono font-medium">{row.keyDisplay}</td>
                          <td className="px-3 py-2">
                            <span className={`inline-block rounded border px-1.5 py-0.5 text-[10px] font-medium ${statusBadgeClass(row.status)}`}>
                              {row.status}
                            </span>
                          </td>
                          <td className="px-3 py-2 font-mono text-[11px] text-muted-foreground">
                            {diffs.length > 0 ? diffs.join(' ; ') : t('Unchanged', '与源数据一致')}
                          </td>
                          <td className="px-3 py-2">
                            {hasOverride ? (
                              <Button
                                type="button"
                                size="sm"
                                variant="ghost"
                                className="h-6 px-2 text-[11px]"
                                data-dw-revert-row=""
                                disabled={busy}
                                onClick={() =>
                                  void onSaveOverride({
                                    row,
                                    patches: {},
                                    decision: 'REVERT'
                                  })
                                }
                              >
                                <RotateCcw size={11} />
                                {t('Revert', '撤销覆写')}
                              </Button>
                            ) : (
                              <span className="text-[10px] text-muted-foreground">—</span>
                            )}
                          </td>
                        </tr>
                      )
                    })}
                  </tbody>
                </table>
              )}
            </div>

            {preview.lensesText ? (
              <details className="rounded-lg border border-border bg-card p-3">
                <summary className="cursor-pointer text-xs font-semibold">
                  {t('Compiled Ontop 5 Lenses JSON', '已编译的 Ontop 5 Lenses JSON')}
                </summary>
                <pre className="mt-2 max-h-48 overflow-auto rounded bg-muted/50 p-2 font-mono text-[11px]">
                  {preview.lensesText}
                </pre>
              </details>
            ) : null}

            {(preview.provSummary?.length ?? 0) > 0 ? (
              <div className="rounded-lg border border-border bg-card p-3">
                <h4 className="mb-2 text-xs font-semibold">
                  {t('Materialized W3C PROV-O Lineage', '已物化 W3C PROV-O 溯源血缘')}
                </h4>
                <ul className="space-y-1 text-[11px]">
                  {preview.provSummary!.slice(0, 12).map((item, idx) => (
                    <li key={idx} className="truncate font-mono text-muted-foreground">
                      {item.entity} ← prov:wasDerivedFrom {item.derivedFrom}
                      {item.quote ? ` ("${item.quote}")` : ''}
                    </li>
                  ))}
                </ul>
              </div>
            ) : null}
          </div>
        ) : null}
      </div>
    </section>
  )
}
