import { useEffect, useMemo, useState } from 'react'
import { ChevronDown, Plus, Save, ShieldCheck, Trash2, TriangleAlert, X } from 'lucide-react'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Checkbox } from '@/components/ui/checkbox'
import { Input } from '@/components/ui/input'
import {
  ACTION_XSD_DATATYPES,
  shortIriName,
  type ActionColumnLockRow,
  type ActionContractItem,
  type OntologyFunctionItem,
  type UpdateConcurrencyMode,
  type VisualActionSpecPayload
} from './actions-types'

type PropertyOption = {
  iri: string
  label: string
}

function buildLocalSqlPreview(
  relation: string,
  tenantCol: string,
  keyCol: string,
  versionCol: string,
  mode: UpdateConcurrencyMode,
  rows: ActionColumnLockRow[]
): string {
  if (!relation) return ''
  const sets: string[] = []
  for (const r of rows) {
    if (r.isKey || r.isTenant || r.isVersion) continue
    if (r.updatable) sets.push(`${r.column} = ?`)
  }
  if (mode === 'KEY_AND_ROW_VERSION' && versionCol) {
    sets.push(`${versionCol} = ${versionCol} + 1`)
  }
  const wheres: string[] = []
  if (tenantCol) wheres.push(`${tenantCol} = ?`)
  if (keyCol) wheres.push(`${keyCol} = ?`)
  if (mode === 'KEY_AND_ROW_VERSION' && versionCol) wheres.push(`${versionCol} = ?`)
  if (mode !== 'KEY_ONLY') {
    for (const r of rows) {
      if (r.isKey || r.isTenant || r.isVersion) continue
      if (r.originalLocked) wheres.push(`${r.column} IS NOT DISTINCT FROM ?`)
    }
  }
  return `UPDATE ${relation}\n   SET ${sets.length ? sets.join(', ') : '/* select column */'}\n WHERE ${wheres.join('\n   AND ')}`
}

export function ActionUpdateMatrixEditor({
  action,
  availableGuards = [],
  propertyOptions = [],
  tableColumnOptions = [],
  chinese,
  busy,
  onChangeConcurrencyMode,
  onUpsertVisualAction,
  onRemoveAction
}: {
  action: ActionContractItem
  availableGuards?: OntologyFunctionItem[]
  propertyOptions?: PropertyOption[]
  tableColumnOptions?: string[]
  chinese: boolean
  busy: boolean
  onChangeConcurrencyMode: (mode: UpdateConcurrencyMode) => Promise<void>
  onUpsertVisualAction?: (spec: VisualActionSpecPayload) => Promise<void>
  onRemoveAction?: (actionIri: string, actionVersion: string) => Promise<void>
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)

  const [rows, setRows] = useState<ActionColumnLockRow[]>(action.columns)
  const [guards, setGuards] = useState<string[]>(action.functionGuards ?? [])
  const [roles, setRoles] = useState<string[]>(action.allowedRoles ?? ['maintenance_engineer'])
  const [newColName, setNewColName] = useState('')
  const [newRoleInput, setNewRoleInput] = useState('')
  const [dirty, setDirty] = useState(false)

  useEffect(() => {
    setRows(action.columns.map(c => ({ ...c })))
    setGuards([...(action.functionGuards ?? [])])
    setRoles(action.allowedRoles?.length ? [...action.allowedRoles] : ['maintenance_engineer'])
    setDirty(false)
    // Only reset unsaved edits when switching actions or when backend SQL/mode actually changes
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [action.actionIri, action.actionVersion, action.sqlPreview, action.concurrencyMode])

  const canEdit = Boolean(onUpsertVisualAction && action.visualEditable !== false && action.targetRelation)
  const tenantCol = action.tenantColumn || 'tenant_id'
  const keyCol = action.keyColumn || 'id'
  const versionCol = action.versionColumn || (action.concurrencyMode === 'KEY_AND_ROW_VERSION' ? 'version' : '')

  const availableAddCols = useMemo(() => {
    const used = new Set(rows.map(r => r.column))
    return tableColumnOptions.filter(c => !used.has(c))
  }, [rows, tableColumnOptions])

  const effectiveSql = useMemo(() => {
    if (!dirty) return action.sqlPreview
    return buildLocalSqlPreview(
      action.targetRelation || action.table,
      tenantCol,
      keyCol,
      versionCol,
      action.concurrencyMode,
      rows
    )
  }, [action.concurrencyMode, action.sqlPreview, action.table, action.targetRelation, dirty, keyCol, rows, tenantCol, versionCol])

  const updateRow = (idx: number, patch: Partial<ActionColumnLockRow>): void => {
    setRows(prev => {
      const next = [...prev]
      next[idx] = { ...next[idx], ...patch }
      return next
    })
    setDirty(true)
  }

  const addColumn = (rawName: string): void => {
    const col = rawName.trim().toLowerCase().replace(/[^a-z0-9_]/g, '_')
    if (!col || rows.some(r => r.column === col)) return
    const ns = (() => {
      const hash = action.actionIri.lastIndexOf('#')
      const slash = action.actionIri.lastIndexOf('/')
      const idx = Math.max(hash, slash)
      return idx >= 0 ? action.actionIri.slice(0, idx + 1) : 'https://example.org/model#'
    })()
    const camel = col.replace(/_([a-z0-9])/g, (_, ch: string) => ch.toUpperCase())
    const cap = camel.charAt(0).toUpperCase() + camel.slice(1)
    setRows(prev => [
      ...prev,
      {
        column: col,
        propertyIri: `${ns}${camel}`,
        datatypeIri: ACTION_XSD_DATATYPES[0].value,
        inputParam: `next${cap}`,
        derivedParam: `orig${cap}`,
        updatable: true,
        originalLocked: action.concurrencyMode === 'KEY_AND_MODIFIED_ORIGINALS',
        nullSafe: action.concurrencyMode !== 'KEY_ONLY',
        required: true
      }
    ])
    setNewColName('')
    setDirty(true)
  }

  const removeColumn = (idx: number): void => {
    setRows(prev => prev.filter((_, i) => i !== idx))
    setDirty(true)
  }

  const toggleGuard = (guardId: string): void => {
    setGuards(prev => (prev.includes(guardId) ? prev.filter(g => g !== guardId) : [...prev, guardId]))
    setDirty(true)
  }

  const addRole = (): void => {
    const r = newRoleInput.trim()
    if (!r || roles.includes(r)) return
    setRoles(prev => [...prev, r])
    setNewRoleInput('')
    setDirty(true)
  }

  const applyChanges = async (): Promise<void> => {
    if (!onUpsertVisualAction) return
    const spec: VisualActionSpecPayload = {
      actionIri: action.actionIri,
      actionVersion: action.actionVersion,
      dataSource: action.dataSource,
      dialect: action.dialect,
      targetClassIri: action.targetClassIri,
      targetRelation: action.targetRelation || action.table,
      tenantColumn: tenantCol,
      tenantPredicate: action.tenantPredicate || undefined,
      keyColumn: keyCol,
      keyPredicate: action.keyPredicate || undefined,
      keyParameter: action.keyParameter || undefined,
      concurrencyMode: action.concurrencyMode,
      ...(action.concurrencyMode === 'KEY_AND_ROW_VERSION'
        ? {
            versionColumn: versionCol || 'version',
            versionPredicate: action.versionPredicate || undefined,
            versionParameter: action.versionParameter || undefined
          }
        : {}),
      policyIri: action.policyIri || undefined,
      allowedRoles: roles.length ? roles : ['maintenance_engineer'],
      functionGuards: guards,
      columns: rows
        .filter(r => !r.isKey && !r.isTenant && !r.isVersion)
        .map(r => ({
          column: r.column,
          propertyIri: r.propertyIri || undefined,
          datatypeIri: r.datatypeIri || ACTION_XSD_DATATYPES[0].value,
          updatable: r.updatable,
          originalLock: r.originalLocked && action.concurrencyMode !== 'KEY_ONLY',
          required: Boolean(r.required ?? r.updatable),
          inputParam: r.inputParam || undefined,
          derivedParam: r.derivedParam || undefined,
          ...(r.maxLength ? { maxLength: r.maxLength } : {})
        }))
    }
    await onUpsertVisualAction(spec)
    setDirty(false)
  }

  const guardCandidates = availableGuards.filter(f => f.kind === 'PRECONDITION_GUARD')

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
            {(action.targetRelation || action.table) ? (
              <span className="rounded border border-border bg-background px-1.5 py-0.5 font-mono text-[10px] text-muted-foreground">
                {action.targetRelation || action.table}
              </span>
            ) : null}
          </div>
          <p className="break-all font-mono text-[11px] text-muted-foreground">
            {action.targetClassIri} · dialect={action.dialect} · source={action.dataSource}
          </p>
        </div>

        <div className="flex flex-wrap items-end gap-2">
          <label className="flex min-w-0 max-w-full flex-col gap-1 text-[11px]">
            <span className="font-medium text-muted-foreground">
              {t('Update Properties · Optimistic Concurrency', 'Update Properties · 并发锁策略')}
            </span>
            <div className="relative min-w-0 max-w-full">
              <select
                data-action-concurrency-mode=""
                disabled={busy}
                value={action.concurrencyMode}
                onChange={e => void onChangeConcurrencyMode(e.target.value as UpdateConcurrencyMode)}
                className="h-8 w-full min-w-0 max-w-full appearance-none truncate rounded-md border border-input bg-background pl-2.5 pr-8 font-mono text-xs"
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
              <ChevronDown className="pointer-events-none absolute right-2 top-1/2 size-3.5 -translate-y-1/2 text-muted-foreground" aria-hidden />
            </div>
          </label>
          {onRemoveAction ? (
            <Button
              type="button"
              size="sm"
              variant="outline"
              className="h-8 text-destructive hover:text-destructive"
              disabled={busy}
              data-action-remove=""
              onClick={() => void onRemoveAction(action.actionIri, action.actionVersion)}
            >
              <Trash2 size={13} />
              {t('Delete', '删除动作')}
            </Button>
          ) : null}
        </div>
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

      {/* Interactive Function Guards & Allowed Roles */}
      <div className="grid gap-2.5 sm:grid-cols-2">
        <div className="space-y-1.5 rounded-md border border-border/70 bg-muted/20 p-2 text-xs">
          <div className="text-[11px] font-medium text-muted-foreground">
            {t('Precondition Function Guards', '前置函数守卫')}
          </div>
          {guardCandidates.length > 0 ? (
            <div className="flex flex-wrap gap-2">
              {guardCandidates.map(fn => {
                const checked = guards.includes(fn.id)
                return (
                  <label key={fn.id} className="inline-flex cursor-pointer items-center gap-1.5 font-mono text-[11px]">
                    <Checkbox
                      checked={checked}
                      disabled={!canEdit || busy}
                      onCheckedChange={() => toggleGuard(fn.id)}
                    />
                    <span>{fn.id}</span>
                  </label>
                )
              })}
            </div>
          ) : guards.length > 0 ? (
            <div className="flex flex-wrap gap-1.5">
              {guards.map(g => (
                <Badge key={g} variant="outline" className="gap-1 font-mono text-[10px]">
                  {g}
                  {canEdit ? (
                    <button type="button" onClick={() => toggleGuard(g)}>
                      <X size={9} />
                    </button>
                  ) : null}
                </Badge>
              ))}
            </div>
          ) : (
            <span className="text-[11px] text-muted-foreground">{t('No precondition guards attached.', '暂无前置守卫函数。')}</span>
          )}
        </div>

        <div className="space-y-1.5 rounded-md border border-border/70 bg-muted/20 p-2 text-xs">
          <div className="text-[11px] font-medium text-muted-foreground">
            {t('Allowed Caller Roles', '允许调用角色')}
          </div>
          <div className="flex flex-wrap items-center gap-1">
            {roles.map(r => (
              <Badge key={r} variant="secondary" className="gap-1 font-mono text-[10px]">
                {r}
                {canEdit && roles.length > 1 ? (
                  <button
                    type="button"
                    onClick={() => {
                      setRoles(prev => prev.filter(x => x !== r))
                      setDirty(true)
                    }}
                  >
                    <X size={9} />
                  </button>
                ) : null}
              </Badge>
            ))}
          </div>
          {canEdit ? (
            <div className="flex gap-1">
              <Input
                className="h-6 font-mono text-[10px]"
                placeholder={t('Add role…', '添加角色名…')}
                value={newRoleInput}
                onChange={e => setNewRoleInput(e.target.value)}
                onKeyDown={e => {
                  if (e.key === 'Enter') {
                    e.preventDefault()
                    addRole()
                  }
                }}
              />
              <Button type="button" size="sm" variant="outline" className="h-6 px-2 text-[10px]" onClick={addRole}>
                <Plus size={10} />
              </Button>
            </div>
          ) : null}
        </div>
      </div>

      {/* Interactive Column Lock Matrix */}
      <div className="overflow-x-auto rounded-md border border-border">
        <table className="w-full border-collapse text-left text-xs">
          <thead className="border-b border-border bg-muted/50 text-[10px] text-muted-foreground">
            <tr>
              <th className="px-2 py-1.5 font-medium">{t('Column', '数据库列')}</th>
              <th className="px-2 py-1.5 font-medium">{t('Property / Type', '属性 / 类型')}</th>
              <th className="px-1.5 py-1.5 text-center font-medium">SET</th>
              <th className="px-1.5 py-1.5 text-center font-medium">{t('Req', '必填')}</th>
              <th className="px-1.5 py-1.5 text-center font-medium">{t('Lock', '乐观锁')}</th>
              <th className="px-2 py-1.5 font-medium">{t('Predicate / Param', '谓词 / 快照')}</th>
              {canEdit ? <th className="w-7 px-1 py-1.5" /> : null}
            </tr>
          </thead>
          <tbody>
            {rows.map((row, idx) => {
              const lockedKeyCol = Boolean(row.isKey || row.isTenant || row.isVersion)
              const isNullSafe = row.nullSafe || (dirty && row.originalLocked && action.concurrencyMode !== 'KEY_ONLY')
              return (
                <tr key={row.column} className="border-b border-border/60 last:border-0 hover:bg-muted/30">
                  <td className="px-2 py-1.5 align-middle">
                    <div className="flex flex-wrap items-center gap-1 font-mono text-[11px] font-medium">
                      <span>{row.column}</span>
                      {row.isTenant ? <Badge variant="outline" className="px-1 py-0 text-[8px]">TENANT</Badge> : null}
                      {row.isKey ? <Badge variant="outline" className="px-1 py-0 text-[8px]">KEY</Badge> : null}
                      {row.isVersion ? <Badge variant="outline" className="px-1 py-0 text-[8px]">VER+1</Badge> : null}
                    </div>
                  </td>
                  <td className="px-2 py-1.5 align-middle">
                    {canEdit && !lockedKeyCol ? (
                      <div className="flex flex-col gap-1">
                        <div className="relative w-full min-w-[12.5rem] max-w-[17.5rem]">
                          <select
                            className="h-6 w-full appearance-none truncate rounded border border-border bg-background pl-1.5 pr-7 font-mono text-[10px]"
                            value={row.propertyIri || ''}
                            onChange={e => updateRow(idx, { propertyIri: e.target.value })}
                          >
                            {row.propertyIri && !propertyOptions.some(p => p.iri === row.propertyIri) ? (
                              <option value={row.propertyIri}>{shortIriName(row.propertyIri)}</option>
                            ) : null}
                            {propertyOptions.map(p => (
                              <option key={p.iri} value={p.iri}>{p.label}</option>
                            ))}
                          </select>
                          <ChevronDown className="pointer-events-none absolute right-1.5 top-1/2 size-3 -translate-y-1/2 text-muted-foreground" aria-hidden />
                        </div>
                        <div className="relative w-32">
                          <select
                            className="h-5 w-full appearance-none truncate rounded border border-border bg-background pl-1.5 pr-6 font-mono text-[9px] text-muted-foreground"
                            value={row.datatypeIri || ACTION_XSD_DATATYPES[0].value}
                            onChange={e => updateRow(idx, { datatypeIri: e.target.value })}
                          >
                            {ACTION_XSD_DATATYPES.map(dt => (
                              <option key={dt.value} value={dt.value}>{dt.label}</option>
                            ))}
                          </select>
                          <ChevronDown className="pointer-events-none absolute right-1.5 top-1/2 size-2.5 -translate-y-1/2 text-muted-foreground" aria-hidden />
                        </div>
                      </div>
                    ) : (
                      <span className="font-mono text-[10px] text-muted-foreground">
                        {row.propertyIri ? shortIriName(row.propertyIri) : '—'}
                      </span>
                    )}
                  </td>
                  <td className="px-1.5 py-1.5 text-center align-middle">
                    {lockedKeyCol ? (
                      <span className="font-mono text-[10px] text-muted-foreground">
                        {row.isVersion ? '+1' : '—'}
                      </span>
                    ) : canEdit ? (
                      <div className="inline-flex items-center justify-center">
                        <Checkbox
                          data-matrix-updatable={row.column}
                          checked={row.updatable}
                          disabled={busy}
                          onCheckedChange={checked =>
                            updateRow(idx, { updatable: checked === true, required: checked === true ? (row.required ?? true) : false })
                          }
                        />
                      </div>
                    ) : row.updatable ? (
                      <span className="rounded bg-primary/10 px-1 py-0.5 font-mono text-[9px] font-medium text-primary">SET</span>
                    ) : (
                      <span className="text-[10px] text-muted-foreground">—</span>
                    )}
                  </td>
                  <td className="px-1.5 py-1.5 text-center align-middle">
                    {lockedKeyCol || !row.updatable ? (
                      <span className="text-[10px] text-muted-foreground">—</span>
                    ) : canEdit ? (
                      <div className="inline-flex items-center justify-center">
                        <Checkbox
                          data-matrix-required={row.column}
                          checked={Boolean(row.required)}
                          disabled={busy}
                          onCheckedChange={checked => updateRow(idx, { required: checked === true })}
                        />
                      </div>
                    ) : (
                      <span className="text-[10px]">{row.required ? t('Yes', '是') : t('No', '否')}</span>
                    )}
                  </td>
                  <td className="px-1.5 py-1.5 text-center align-middle">
                    {lockedKeyCol ? (
                      <span className="text-[10px] text-muted-foreground">{t('Key', '主键')}</span>
                    ) : canEdit ? (
                      <div className="inline-flex items-center justify-center">
                        <Checkbox
                          data-matrix-lock={row.column}
                          checked={row.originalLocked && action.concurrencyMode !== 'KEY_ONLY'}
                          disabled={busy || action.concurrencyMode === 'KEY_ONLY'}
                          onCheckedChange={checked => {
                            const on = checked === true
                            updateRow(idx, { originalLocked: on, nullSafe: on })
                          }}
                        />
                      </div>
                    ) : row.originalLocked ? (
                      <span className="rounded border border-emerald-500/40 bg-emerald-500/10 px-1 py-0.5 text-[9px] font-medium text-emerald-700 dark:text-emerald-300">
                        {t('Lock', '已锁')}
                      </span>
                    ) : (
                      <span className="text-[10px] text-muted-foreground">—</span>
                    )}
                  </td>
                  <td className="px-2 py-1.5 align-middle">
                    <div className="flex flex-col gap-0.5">
                      {isNullSafe ? (
                        <code
                          title="IS NOT DISTINCT FROM ?"
                          className="w-fit rounded border border-emerald-500/35 bg-emerald-500/10 px-1 py-0.5 font-mono text-[9px] text-emerald-800 dark:text-emerald-200"
                        >
                          {t('NULL-safe', '空值安全')}
                        </code>
                      ) : (
                        <span className="font-mono text-[10px] text-muted-foreground">= ?</span>
                      )}
                      {row.derivedParam ? (
                        <span className="truncate font-mono text-[9px] text-muted-foreground" title={row.derivedParam}>
                          {row.derivedParam}
                        </span>
                      ) : null}
                    </div>
                  </td>
                  {canEdit ? (
                    <td className="px-1 py-1.5 text-center align-middle">
                      {!lockedKeyCol ? (
                        <button
                          type="button"
                          className="rounded p-1 text-muted-foreground hover:text-destructive"
                          aria-label={`Remove ${row.column}`}
                          onClick={() => removeColumn(idx)}
                        >
                          <Trash2 size={12} />
                        </button>
                      ) : null}
                    </td>
                  ) : null}
                </tr>
              )
            })}
          </tbody>
        </table>
      </div>

      {canEdit ? (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex flex-wrap items-center gap-1.5">
            {availableAddCols.length > 0 ? (
              <div className="relative">
                <select
                  className="h-7 appearance-none truncate rounded border border-border bg-background pl-2 pr-7 font-mono text-[11px]"
                  value=""
                  onChange={e => {
                    if (e.target.value) addColumn(e.target.value)
                  }}
                >
                  <option value="">{t('+ Pick table column…', '+ 添加表列…')}</option>
                  {availableAddCols.map(c => (
                    <option key={c} value={c}>{c}</option>
                  ))}
                </select>
                <ChevronDown className="pointer-events-none absolute right-2 top-1/2 size-3 -translate-y-1/2 text-muted-foreground" aria-hidden />
              </div>
            ) : null}
            <Input
              className="h-7 w-40 font-mono text-[11px]"
              placeholder={t('Custom column…', '自定义列名…')}
              value={newColName}
              onChange={e => setNewColName(e.target.value)}
              onKeyDown={e => {
                if (e.key === 'Enter') {
                  e.preventDefault()
                  addColumn(newColName)
                }
              }}
            />
            <Button type="button" size="sm" variant="outline" className="h-7 px-2 text-xs" onClick={() => addColumn(newColName)}>
              <Plus size={12} />
              {t('Add Column', '添加列')}
            </Button>
          </div>
          <Button
            type="button"
            size="sm"
            data-matrix-apply=""
            disabled={busy || !dirty}
            onClick={() => void applyChanges()}
          >
            <Save size={13} />
            {dirty ? t('Stage Matrix Changes', '应用并暂存矩阵') : t('Matrix Saved', '已同步草稿')}
          </Button>
        </div>
      ) : null}

      <div className="space-y-1">
        <div className="flex items-center justify-between text-[11px] font-medium text-muted-foreground">
          <span>{t('Generated Parameterized SQL DML', '已生成参数化 SQL DML')}</span>
          {dirty ? <Badge variant="outline" className="text-[10px] text-amber-700 dark:text-amber-300">{t('Preview (unsaved)', '预览（待暂存）')}</Badge> : null}
        </div>
        <pre
          data-action-sql-preview=""
          className="overflow-x-auto rounded-md border border-border bg-muted/35 p-2.5 font-mono text-[11px] leading-relaxed text-foreground"
        >
          {effectiveSql || t('No SQL template found.', '未检测到 SQL 模板。')}
        </pre>
      </div>
    </div>
  )
}
