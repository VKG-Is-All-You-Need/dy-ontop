import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  Bot,
  FileDiff,
  FlaskConical,
  Play,
  Plus,
  RotateCcw,
  Sparkles,
  Upload
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import type { Request } from '../OntologyWorkspace'
import { RuntimePanel } from '../OntologyTools'
import type { WorkbenchContextCapsule } from '../context-bus/workbench-context-bus'
import { ActionDiffDrawer } from './ActionDiffDrawer'
import { ActionTestSuiteRunner } from './ActionTestSuiteRunner'
import { ActionUpdateMatrixEditor } from './ActionUpdateMatrixEditor'
import { OntologyFunctionEditor } from './OntologyFunctionEditor'
import {
  concurrencyBadgeText,
  shortIriName,
  type ActionsDiffPayload,
  type ActionsScenePayload,
  type ActionSuiteResult,
  type ActionSuiteRunReport,
  type FunctionEvalPayload,
  type FunctionKind,
  type OntologyFunctionItem,
  type UpdateConcurrencyMode
} from './actions-types'

export function ActionsFunctionsPane({
  projectId,
  projectName,
  request,
  chinese,
  onSendCapsule,
  onConfigure,
  onPublished
}: {
  projectId: string
  projectName: string
  request: Request
  chinese: boolean
  onSendCapsule?: (capsule: WorkbenchContextCapsule, instruction: string) => Promise<void>
  onConfigure: () => void
  onPublished: () => void
}): React.JSX.Element {
  const t = useCallback((en: string, zh: string): string => (chinese ? zh : en), [chinese])
  const rootRef = useRef<HTMLDivElement | null>(null)
  const [containerWidth, setContainerWidth] = useState(900)

  useEffect(() => {
    const el = rootRef.current
    if (!el) return
    const update = (): void => {
      const next = Math.round(el.getBoundingClientRect().width)
      if (next > 0) setContainerWidth(next)
    }
    update()
    if (typeof ResizeObserver === 'undefined') return
    const ro = new ResizeObserver(update)
    ro.observe(el)
    return () => ro.disconnect()
  }, [])

  const isWide = containerWidth >= 780

  const [scene, setScene] = useState<ActionsScenePayload | null>(null)
  const [selectedKind, setSelectedKind] = useState<'action' | 'function' | null>(null)
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [suiteReport, setSuiteReport] = useState<ActionSuiteRunReport | null>(null)
  const [diffPayload, setDiffPayload] = useState<ActionsDiffPayload | null>(null)
  const [diffOpen, setDiffOpen] = useState(false)
  const [publishOpen, setPublishOpen] = useState(false)
  const [newFnOpen, setNewFnOpen] = useState(false)
  const [newActionOpen, setNewActionOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null)

  const [fnIdInput, setFnIdInput] = useState('')
  const [fnKindInput, setFnKindInput] = useState<FunctionKind>('DERIVED_PROPERTY')
  const [fnTargetClass, setFnTargetClass] = useState('https://example.org/maintenance/Equipment')
  const [fnOutputProp, setFnOutputProp] = useState('https://example.org/maintenance/customMetric')
  const [fnExprInput, setFnExprInput] = useState('COALESCE(temp, 0) * 1.2')

  const [actNameInput, setActNameInput] = useState('updateEquipmentNote')
  const [actModeInput, setActModeInput] = useState<UpdateConcurrencyMode>('KEY_AND_MODIFIED_ORIGINALS')

  const selectDefaultItem = useCallback((next: ActionsScenePayload, preserveKind = true): void => {
    if (preserveKind && selectedKind === 'action' && selectedId && next.actions.some(a => a.actionIri === selectedId)) {
      return
    }
    if (preserveKind && selectedKind === 'function' && selectedId && next.functions.some(f => f.id === selectedId)) {
      return
    }
    if (next.actions.length > 0) {
      setSelectedKind('action')
      setSelectedId(next.actions[0].actionIri)
    } else if (next.functions.length > 0) {
      setSelectedKind('function')
      setSelectedId(next.functions[0].id)
    } else {
      setSelectedKind(null)
      setSelectedId(null)
    }
  }, [selectedId, selectedKind])

  const loadScene = useCallback(async () => {
    setBusy(true)
    try {
      const res = (await request('actions-scene')) as unknown as ActionsScenePayload
      if (res.ok) {
        setScene(res)
        selectDefaultItem(res, true)
      } else {
        setNotice({
          kind: 'err',
          text: res.message ?? t('Could not read actions and functions baseline.', '无法读取动作与本体函数基线。')
        })
      }
    } finally {
      setBusy(false)
    }
  }, [request, selectDefaultItem, t])

  useEffect(() => {
    void loadScene()
  }, [loadScene])

  const selectedFunction = useMemo(
    () => (selectedKind === 'function' ? scene?.functions.find(f => f.id === selectedId) ?? null : null),
    [scene, selectedId, selectedKind]
  )
  const selectedAction = useMemo(
    () => (selectedKind === 'action' ? scene?.actions.find(a => a.actionIri === selectedId) ?? null : null),
    [scene, selectedId, selectedKind]
  )
  const activeSuite = useMemo(() => {
    if (!scene || !selectedAction) return scene?.testSuites[0] ?? null
    return scene.testSuites.find(s => s.actionIri === selectedAction.actionIri) ?? scene.testSuites[0] ?? null
  }, [scene, selectedAction])
  const activeSuiteResult = useMemo<ActionSuiteResult | null>(() => {
    if (!suiteReport || !activeSuite) return suiteReport?.suites[0] ?? null
    return suiteReport.suites.find(s => s.suiteId === activeSuite.id) ?? suiteReport.suites[0] ?? null
  }, [activeSuite, suiteReport])

  const handleLoadStarter = async (): Promise<void> => {
    setBusy(true)
    setNotice(null)
    try {
      const res = (await request('actions-load-starter')) as unknown as ActionsScenePayload
      if (res.ok) {
        setScene(res)
        setSuiteReport(null)
        if (res.actions.length > 0) {
          setSelectedKind('action')
          setSelectedId(res.actions[0].actionIri)
        }
        setNotice({
          kind: 'ok',
          text: t(
            'Starter draft staged in .dyontop/actions (baseline untouched).',
            '维保示例草稿已暂存至 .dyontop/actions（基线文件未改动）。'
          )
        })
      } else {
        setNotice({ kind: 'err', text: res.message ?? t('Could not load starter draft.', '载入示例草稿失败。') })
      }
    } finally {
      setBusy(false)
    }
  }

  const handleRunSuite = async (): Promise<void> => {
    setBusy(true)
    setNotice(null)
    try {
      const res = (await request('actions-run-suite', {})) as unknown as ActionSuiteRunReport
      if (res.ok) {
        setSuiteReport(res)
        setNotice({
          kind: res.allPassed ? 'ok' : 'err',
          text: res.allPassed
            ? t(
                `Boundary suite passed (${res.passedCount}/${res.passedCount + res.failedCount}) with zero DB residue.`,
                `边界测试集全部通过（${res.passedCount}/${res.passedCount + res.failedCount}），沙盒已完整回滚。`
              )
            : t(
                `Boundary suite reported ${res.failedCount} failing case(s).`,
                `边界测试集存在 ${res.failedCount} 个未通过用例。`
              )
        })
      } else {
        setNotice({ kind: 'err', text: res.message ?? t('Could not execute sandbox suite.', '沙盒测试执行失败。') })
      }
    } finally {
      setBusy(false)
    }
  }

  const handleOpenDiff = async (): Promise<void> => {
    setBusy(true)
    try {
      const res = (await request('actions-diff')) as unknown as ActionsDiffPayload
      if (res.ok) {
        setDiffPayload(res)
        setDiffOpen(true)
      } else {
        setNotice({ kind: 'err', text: res.message ?? t('Could not compute diff.', '无法生成代码差异。') })
      }
    } finally {
      setBusy(false)
    }
  }

  const handleStageFunction = async (spec: OntologyFunctionItem): Promise<void> => {
    setBusy(true)
    setNotice(null)
    try {
      const res = (await request('actions-apply-ops', {
        upsertFunction: {
          id: spec.id,
          kind: spec.kind,
          targetClassIri: spec.targetClassIri,
          ...(spec.outputPropertyIri ? { outputPropertyIri: spec.outputPropertyIri } : {}),
          returnDatatype: spec.returnDatatype,
          inputs: spec.inputs,
          expression: spec.expression,
          pushdownMode: spec.pushdownMode,
          ...(spec.violationCode ? { violationCode: spec.violationCode } : {}),
          ...(spec.messageTemplate ? { messageTemplate: spec.messageTemplate } : {}),
          ...(spec.label ? { label: spec.label } : {}),
          ...(spec.description ? { description: spec.description } : {})
        }
      })) as unknown as ActionsScenePayload
      if (res.ok) {
        setScene(res)
        setSelectedKind('function')
        setSelectedId(spec.id)
        setNotice({ kind: 'ok', text: t(`Function '${spec.id}' staged in draft.`, `函数 '${spec.id}' 已暂存至草稿。`) })
      } else {
        setNotice({ kind: 'err', text: res.message ?? t('Could not stage function.', '暂存函数失败。') })
      }
    } finally {
      setBusy(false)
    }
  }

  const handleRemoveFunction = async (id: string): Promise<void> => {
    setBusy(true)
    setNotice(null)
    try {
      const res = (await request('actions-apply-ops', { removeFunctionId: id })) as unknown as ActionsScenePayload
      if (res.ok) {
        setScene(res)
        selectDefaultItem(res, false)
        setNotice({ kind: 'ok', text: t(`Removed '${id}' from draft.`, `已从草稿移除 '${id}'。`) })
      } else {
        setNotice({ kind: 'err', text: res.message ?? t('Could not remove function.', '移除函数失败。') })
      }
    } finally {
      setBusy(false)
    }
  }

  const handleEvalFunction = async (
    spec: OntologyFunctionItem,
    sampleInputs: Record<string, unknown>
  ): Promise<FunctionEvalPayload> => {
    return (await request('actions-eval-function', {
      spec: {
        id: spec.id,
        kind: spec.kind,
        targetClassIri: spec.targetClassIri,
        ...(spec.outputPropertyIri ? { outputPropertyIri: spec.outputPropertyIri } : {}),
        returnDatatype: spec.returnDatatype,
        inputs: spec.inputs,
        expression: spec.expression,
        pushdownMode: spec.pushdownMode,
        ...(spec.violationCode ? { violationCode: spec.violationCode } : {}),
        ...(spec.messageTemplate ? { messageTemplate: spec.messageTemplate } : {})
      },
      inputs: sampleInputs
    })) as unknown as FunctionEvalPayload
  }

  const handleChangeConcurrencyMode = async (mode: UpdateConcurrencyMode): Promise<void> => {
    if (!selectedAction) return
    setBusy(true)
    setNotice(null)
    try {
      const res = (await request('actions-apply-ops', {
        ops: [{ op: 'SET_CONCURRENCY_MODE', actionIri: selectedAction.actionIri, concurrencyMode: mode }]
      })) as unknown as ActionsScenePayload
      if (res.ok) {
        setScene(res)
        setNotice({
          kind: 'ok',
          text: t(`Updated concurrency mode to ${mode} in draft.`, `草稿并发锁策略已切换为 ${mode}。`)
        })
      } else {
        setNotice({ kind: 'err', text: res.message ?? t('Could not update concurrency mode.', '切换并发锁策略失败。') })
      }
    } finally {
      setBusy(false)
    }
  }

  const handlePublish = async (): Promise<void> => {
    if (!scene) return
    setBusy(true)
    setNotice(null)
    try {
      const res = (await request('actions-publish', {
        expectedDraftRevision: scene.draftRevision,
        expectedBaseDigests: scene.baseDigests
      })) as unknown as { ok: boolean; topology?: string; message?: string; code?: string }
      if (res.ok) {
        setPublishOpen(false)
        setSuiteReport(null)
        await loadScene()
        onPublished()
        setNotice({
          kind: 'ok',
          text: t(
            `Published draft to ${res.topology ?? scene.topology} baseline.`,
            `草稿已按 CAS 校验发布至 ${res.topology ?? scene.topology} 基线。`
          )
        })
      } else {
        setPublishOpen(false)
        setNotice({ kind: 'err', text: res.message ?? t('CAS publish failed.', 'CAS 发布失败。') })
      }
    } finally {
      setBusy(false)
    }
  }

  const handleDiscard = async (): Promise<void> => {
    setBusy(true)
    setNotice(null)
    try {
      const res = (await request('actions-discard')) as unknown as { ok: boolean; message?: string }
      if (res.ok) {
        setSuiteReport(null)
        await loadScene()
        setNotice({
          kind: 'ok',
          text: t('Draft discarded. Project baseline untouched.', '草稿已丢弃，项目基线保持不变。')
        })
      } else {
        setNotice({ kind: 'err', text: res.message ?? t('Could not discard draft.', '丢弃草稿失败。') })
      }
    } finally {
      setBusy(false)
    }
  }

  const handleCreateFunction = async (): Promise<void> => {
    const id = fnIdInput.trim()
    if (!id) return
    const spec: OntologyFunctionItem = {
      id,
      kind: fnKindInput,
      targetClassIri: fnTargetClass.trim(),
      outputPropertyIri: fnKindInput === 'DERIVED_PROPERTY' ? fnOutputProp.trim() : undefined,
      returnDatatype:
        fnKindInput === 'PRECONDITION_GUARD'
          ? 'http://www.w3.org/2001/XMLSchema#boolean'
          : 'http://www.w3.org/2001/XMLSchema#decimal',
      inputs: {
        temp: {
          sourceKind: 'PROPERTY_IRI',
          sourceRef: 'https://example.org/maintenance/temperatureC',
          datatype: 'http://www.w3.org/2001/XMLSchema#decimal'
        }
      },
      expression: fnExprInput.trim() || (fnKindInput === 'PRECONDITION_GUARD' ? 'COALESCE(temp, 0) < 120' : 'COALESCE(temp, 0)'),
      pushdownMode: 'AUTO',
      violationCode: fnKindInput === 'PRECONDITION_GUARD' ? 'CUSTOM_GUARD_REJECTED' : undefined,
      messageTemplate: fnKindInput === 'PRECONDITION_GUARD' ? 'Value {temp} violates guard condition.' : undefined,
      label: id
    }
    setNewFnOpen(false)
    setFnIdInput('')
    await handleStageFunction(spec)
  }

  const handleCreateAction = async (): Promise<void> => {
    const name = actNameInput.trim().replace(/[^A-Za-z0-9_]/g, '')
    if (!name) return
    setNewActionOpen(false)
    if (!scene || scene.actions.length === 0) {
      await handleLoadStarter()
      return
    }
    await handleChangeConcurrencyMode(actModeInput)
  }

  const sendAgent = (mode: 'design' | 'tests' | 'diagnose'): void => {
    if (!onSendCapsule) return
    if (mode === 'design') {
      void onSendCapsule(
        {
          projectId,
          projectName,
          module: 'actions',
          kind: 'ontology-function',
          label: selectedFunction?.id ?? projectName,
          summary: {
            functionCount: scene?.functions.length ?? 0,
            selectedFunction: selectedFunction?.id ?? null,
            pushdownMode: selectedFunction?.pushdownMode ?? null
          }
        },
        t(
          'First call workspace_function_action_inspect(view="functions") and workspace_function_action_inspect(view="actions"), then stage a deterministic EvalEx DERIVED_PROPERTY or PRECONDITION_GUARD via workspace_function_action_propose(upsertFunction or ops[], save-as: plain draft label) without publishing.',
          '请先调用 workspace_function_action_inspect(view="functions") 与 workspace_function_action_inspect(view="actions")，再调用 workspace_function_action_propose（传入 upsertFunction 或 ops[] 及纯草稿标签 save-as）暂存可下推 EvalEx 函数草稿，不要发布或写入业务库。'
        )
      )
    } else if (mode === 'tests') {
      void onSendCapsule(
        {
          projectId,
          projectName,
          module: 'actions',
          kind: 'action-test-suite',
          label: selectedAction ? shortIriName(selectedAction.actionIri) : projectName,
          summary: {
            actionIri: selectedAction?.actionIri ?? null,
            concurrencyMode: selectedAction?.concurrencyMode ?? null,
            suiteCount: scene?.testSuites.length ?? 0
          }
        },
        t(
          'First call workspace_function_action_inspect(view="actions") and view="test_suites", then stage boundary test cases (HAPPY_PATH, NULL_ORIGINAL_MATCH, FUNCTION_GUARD_REJECT, CONCURRENT_MODIFICATION_CONFLICT, SHACL_VIOLATION) via workspace_function_action_propose(testSuite, save-as: plain draft label).',
          '请先调用 workspace_function_action_inspect(view="actions") 与 view="test_suites"，再调用 workspace_function_action_propose（传入 testSuite 与纯草稿标签 save-as）暂存涵盖正常回滚、空原值匹配、函数守卫拦截、并发列级冲突与 SHACL 约束失败的边界测试集。'
        )
      )
    } else {
      void onSendCapsule(
        {
          projectId,
          projectName,
          module: 'actions',
          kind: 'action-contract',
          label: selectedAction ? shortIriName(selectedAction.actionIri) : projectName,
          summary: {
            actionIri: selectedAction?.actionIri ?? null,
            concurrencyMode: selectedAction?.concurrencyMode ?? null,
            expectedOriginals: selectedAction?.expectedOriginals ?? {},
            lastSuiteFailed: suiteReport ? suiteReport.failedCount : 0,
            conflictColumns:
              activeSuiteResult?.cases.find(c => (c.conflictColumns?.length ?? 0) > 0)?.conflictColumns ?? []
          }
        },
        t(
          'Call workspace_function_action_inspect(view="actions") and view="test_suites" to diagnose preflight conflicts, IS NOT DISTINCT FROM optimistic-lock columns, and guard failures without applying writes. Stage any fix via workspace_function_action_propose(save-as: plain draft label).',
          '请调用 workspace_function_action_inspect(view="actions") 与 view="test_suites" 诊断预检冲突、IS NOT DISTINCT FROM 乐观锁列及守卫失败原因，勿执行写操作；如需修订草稿，调用 workspace_function_action_propose（纯草稿标签 save-as）。'
        )
      )
    }
  }

  return (
    <div ref={rootRef} className="min-h-0 flex-1 space-y-4 overflow-y-auto p-4" data-actions-functions-pane="">
      <div className="flex flex-col gap-3 rounded-xl border border-border bg-card p-3.5">
        <div className="flex flex-wrap items-center gap-2">
          <span
            data-actions-status-badge=""
            className={`rounded border px-2 py-0.5 font-mono text-[11px] font-medium ${
              scene?.hasDraft
                ? 'border-amber-500/45 bg-amber-500/12 text-amber-800 dark:text-amber-200'
                : 'border-border bg-muted/50 text-muted-foreground'
            }`}
          >
            {scene?.hasDraft
              ? t(`Draft staged · ${scene.topology}`, `草稿已暂存 · ${scene.topology}`)
              : t(`Read-only baseline · ${scene?.topology ?? '…'}`, `只读基线 · ${scene?.topology ?? '…'}`)}
          </span>

          <Button type="button" size="sm" variant="outline" data-actions-new-function="" onClick={() => setNewFnOpen(true)}>
            <Plus size={13} />
            {t('New Function', '新建本体函数')}
          </Button>
          <Button type="button" size="sm" variant="outline" data-actions-new-action="" onClick={() => setNewActionOpen(true)}>
            <Plus size={13} />
            {t('New Action', '新建动作契约')}
          </Button>
          <Button
            type="button"
            size="sm"
            variant="outline"
            data-actions-load-starter=""
            disabled={busy}
            onClick={() => void handleLoadStarter()}
          >
            <Sparkles size={13} />
            {t('Load Maintenance Starter Draft', '载入维保示例草稿')}
          </Button>
          <Button
            type="button"
            size="sm"
            variant="outline"
            data-actions-run-suite=""
            disabled={busy || !scene?.testSuites.length}
            onClick={() => void handleRunSuite()}
          >
            <Play size={13} />
            {t('Run Boundary Suite', '运行边界测试集')}
          </Button>
          <Button
            type="button"
            size="sm"
            variant="outline"
            data-actions-open-diff=""
            disabled={busy}
            onClick={() => void handleOpenDiff()}
          >
            <FileDiff size={13} />
            {t('Code Diff', '代码对比')}
          </Button>

          <div className="ml-auto flex flex-wrap items-center gap-2">
            <Button
              type="button"
              size="sm"
              data-actions-publish=""
              disabled={busy || !scene?.hasDraft}
              onClick={() => setPublishOpen(true)}
            >
              <Upload size={13} />
              {t('CAS Publish', '发布草稿')}
            </Button>
            <Button
              type="button"
              size="sm"
              variant="outline"
              data-actions-discard=""
              disabled={busy || !scene?.hasDraft}
              onClick={() => void handleDiscard()}
            >
              <RotateCcw size={13} />
              {t('Discard', '丢弃草稿')}
            </Button>
          </div>
        </div>

        <div className="flex flex-wrap items-center justify-between gap-2 border-t border-border/70 pt-2.5">
          <div className="flex flex-wrap items-center gap-1.5">
            <span className="inline-flex items-center gap-1 text-[11px] text-muted-foreground">
              <Bot size={12} />
              {t('Co-pilot (draft only):', '协同副驾（仅注入草稿）：')}
            </span>
            <Button type="button" size="sm" variant="ghost" className="h-7 px-2 text-xs" data-actions-agent="design" onClick={() => sendAgent('design')}>
              {t('Design Functions & Guards', '设计函数与校验')}
            </Button>
            <Button type="button" size="sm" variant="ghost" className="h-7 px-2 text-xs" data-actions-agent="tests" onClick={() => sendAgent('tests')}>
              {t('Generate Boundary Tests', '生成边界测试集')}
            </Button>
            <Button type="button" size="sm" variant="ghost" className="h-7 px-2 text-xs" data-actions-agent="diagnose" onClick={() => sendAgent('diagnose')}>
              {t('Diagnose Preflight Conflict', '诊断预检冲突')}
            </Button>
          </div>
          {notice ? (
            <span
              role={notice.kind === 'err' ? 'alert' : 'status'}
              className={`text-xs ${notice.kind === 'err' ? 'text-destructive' : 'text-muted-foreground'}`}
            >
              {notice.text}
            </span>
          ) : null}
        </div>

        {(scene?.functionsError || scene?.actionsError) ? (
          <div role="alert" className="rounded-md border border-destructive/40 bg-destructive/10 px-3 py-2 font-mono text-xs text-destructive">
            {scene.functionsError ? `functions.json: ${scene.functionsError} ` : ''}
            {scene.actionsError ? `actions/writes: ${scene.actionsError}` : ''}
          </div>
        ) : null}

        <div className={isWide ? 'grid gap-3 grid-cols-[240px_minmax(0,1fr)]' : 'flex flex-col gap-3'}>
          <aside className="min-w-0 space-y-2.5 rounded-lg border border-border bg-muted/20 p-2.5">
            <div className="space-y-1">
              <div className="flex items-center justify-between px-1 text-[11px] font-semibold text-muted-foreground">
                <span>{t('Ontology Functions', '本体函数')}</span>
                <span className="font-mono">{scene?.functions.length ?? 0}</span>
              </div>
              {scene?.functions.length ? (
                <div className={isWide ? 'space-y-1' : 'flex flex-wrap items-center gap-1.5'}>
                  {scene.functions.map(fn => {
                    const active = selectedKind === 'function' && selectedId === fn.id
                    return (
                      <button
                        key={fn.id}
                        type="button"
                        data-actions-fn-item={fn.id}
                        onClick={() => {
                          setSelectedKind('function')
                          setSelectedId(fn.id)
                        }}
                        className={`flex flex-col items-start gap-1 rounded-md border px-2.5 py-1.5 text-left transition-colors ${
                          isWide ? 'w-full' : 'max-w-full'
                        } ${
                          active
                            ? 'border-primary/60 bg-primary/10 text-foreground'
                            : 'border-border/60 bg-background/60 hover:bg-accent'
                        }`}
                      >
                        <span className="max-w-full truncate font-mono text-xs font-medium">{fn.id}</span>
                        <div className="flex flex-wrap items-center gap-1">
                          <span className="rounded border border-border bg-background px-1 text-[10px]">
                            {fn.kind === 'DERIVED_PROPERTY' ? 'DERIVED' : 'GUARD'}
                          </span>
                          {fn.sqlPushdownSupported ? (
                            <span className="rounded border border-emerald-500/35 bg-emerald-500/10 px-1 text-[10px] text-emerald-700 dark:text-emerald-300">
                              SQL/SPARQL
                            </span>
                          ) : (
                            <span className="rounded border border-border bg-muted px-1 text-[10px] text-muted-foreground">
                              JVM
                            </span>
                          )}
                        </div>
                      </button>
                    )
                  })}
                </div>
              ) : (
                <p className="px-1 text-[11px] text-muted-foreground">
                  {t('None configured.', '暂未配置函数。')}
                </p>
              )}
            </div>

            <div className="space-y-1 border-t border-border/70 pt-2">
              <div className="flex items-center justify-between px-1 text-[11px] font-semibold text-muted-foreground">
                <span>{t('Action Contracts', '动作契约')}</span>
                <span className="font-mono">{scene?.actions.length ?? 0}</span>
              </div>
              {scene?.actions.length ? (
                <div className={isWide ? 'space-y-1' : 'flex flex-wrap items-center gap-1.5'}>
                  {scene.actions.map(act => {
                    const active = selectedKind === 'action' && selectedId === act.actionIri
                    return (
                      <button
                        key={`${act.actionIri}@${act.actionVersion}`}
                        type="button"
                        data-actions-act-item={act.actionIri}
                        onClick={() => {
                          setSelectedKind('action')
                          setSelectedId(act.actionIri)
                        }}
                        className={`flex flex-col items-start gap-1 rounded-md border px-2.5 py-1.5 text-left transition-colors ${
                          isWide ? 'w-full' : 'max-w-full'
                        } ${
                          active
                            ? 'border-primary/60 bg-primary/10 text-foreground'
                            : 'border-border/60 bg-background/60 hover:bg-accent'
                        }`}
                      >
                        <span className="max-w-full truncate font-mono text-xs font-medium">
                          {shortIriName(act.actionIri)}
                        </span>
                        <span
                          className={`rounded border px-1 text-[10px] ${
                            act.weakConcurrency
                              ? 'border-amber-500/45 bg-amber-500/12 text-amber-800 dark:text-amber-200'
                              : 'border-border bg-background text-muted-foreground'
                          }`}
                        >
                          {concurrencyBadgeText(act.concurrencyMode, chinese)}
                        </span>
                      </button>
                    )
                  })}
                </div>
              ) : (
                <p className="px-1 text-[11px] text-muted-foreground">
                  {t('None configured.', '暂未配置动作契约。')}
                </p>
              )}
            </div>
          </aside>

          <div className="min-w-0 space-y-4">
            {selectedFunction ? (
              <OntologyFunctionEditor
                fn={selectedFunction}
                chinese={chinese}
                busy={busy}
                isWide={isWide}
                onStage={handleStageFunction}
                onRemove={handleRemoveFunction}
                onEvaluate={handleEvalFunction}
              />
            ) : selectedAction ? (
              <>
                <ActionUpdateMatrixEditor
                  action={selectedAction}
                  chinese={chinese}
                  busy={busy}
                  onChangeConcurrencyMode={handleChangeConcurrencyMode}
                />
                <ActionTestSuiteRunner
                  suite={activeSuite}
                  result={activeSuiteResult}
                  chinese={chinese}
                  busy={busy}
                  onRunSuite={handleRunSuite}
                />
              </>
            ) : (
              <div className="flex flex-col items-start gap-3 rounded-lg border border-dashed border-border bg-muted/15 p-6">
                <div className="flex items-center gap-2 text-sm font-semibold">
                  <FlaskConical size={16} />
                  {t('No Ontology Functions or Action Contracts Configured', '当前项目尚未配置本体函数或动作契约')}
                </div>
                <p className="max-w-xl text-xs text-muted-foreground">
                  {t(
                    'Load the starter draft into .dyontop/actions to inspect derived thermal risk scoring, a precondition safety guard, KEY_AND_MODIFIED_ORIGINALS optimistic locking, and a 5-case DuckDB rollback test suite.',
                    '点击下方按钮可将维保派单示例草稿载入 .dyontop/actions，包含热风险计算字段、派单安全守卫、KEY_AND_MODIFIED_ORIGINALS 列级乐观锁及 5 用例 DuckDB 回滚边界测试集。磁盘基线文件保持只读。'
                  )}
                </p>
                <Button type="button" size="sm" disabled={busy} onClick={() => void handleLoadStarter()}>
                  <Sparkles size={13} />
                  {t('Load Maintenance Starter Draft', '载入维保示例草稿')}
                </Button>
              </div>
            )}
          </div>
        </div>
      </div>

      {/* Directly visible runtime services panel preserving smoke-test selectors inside actions module */}
      <div className="rounded-xl border border-border bg-card">
        <div className="border-b border-border px-4 py-2.5">
          <h3 className="text-sm font-semibold">
            {t('Published Actions & Runtime Services', '已发布动作与运行时服务')}
          </h3>
          <p className="text-xs text-muted-foreground">
            {t(
              'All business writes execute through audited preflight and explicit user confirmation.',
              '所有业务写操作均须通过独立预检与人工确认后，在事务内执行并记录审计回执。'
            )}
          </p>
        </div>
        <RuntimePanel
          request={request}
          chinese={chinese}
          onConfigure={onConfigure}
          onConnectionChange={() => {}}
        />
      </div>

      <ActionDiffDrawer open={diffOpen} onOpenChange={setDiffOpen} chinese={chinese} diff={diffPayload} />

      <Dialog open={publishOpen} onOpenChange={setPublishOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t('Publish Functions & Actions Draft (CAS)', 'CAS 发布函数与动作草稿')}</DialogTitle>
            <DialogDescription>
              {t(
                `Target topology: ${scene?.topology ?? 'UNBOUND'}. All boundary test suites and base digests are verified before atomic commit.`,
                `目标拓扑：${scene?.topology ?? 'UNBOUND'}。提交前将核验全部边界测试集结果与基线摘要一致性。`
              )}
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button type="button" variant="outline" onClick={() => setPublishOpen(false)}>
              {t('Cancel', '取消')}
            </Button>
            <Button type="button" data-actions-publish-confirm="" disabled={busy} onClick={() => void handlePublish()}>
              {t('Confirm Publish', '确认发布')}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={newFnOpen} onOpenChange={setNewFnOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t('New Ontology Function', '新建本体函数')}</DialogTitle>
            <DialogDescription>
              {t('Staged in .dyontop/actions without touching baseline files.', '仅暂存至 .dyontop/actions，不改动项目基线。')}
            </DialogDescription>
          </DialogHeader>
          <div className="space-y-3 text-xs">
            <label className="block space-y-1">
              <span className="text-muted-foreground">{t('Function ID (snake_case)', '函数 ID（snake_case）')}</span>
              <Input className="font-mono" placeholder="risk_margin" value={fnIdInput} onChange={e => setFnIdInput(e.target.value)} />
            </label>
            <label className="block space-y-1">
              <span className="text-muted-foreground">{t('Kind', '类型')}</span>
              <select
                value={fnKindInput}
                onChange={e => setFnKindInput(e.target.value as FunctionKind)}
                className="h-9 w-full rounded-md border border-input bg-background px-2 text-xs"
              >
                <option value="DERIVED_PROPERTY">DERIVED_PROPERTY</option>
                <option value="PRECONDITION_GUARD">PRECONDITION_GUARD</option>
              </select>
            </label>
            <label className="block space-y-1">
              <span className="text-muted-foreground">{t('Target Class IRI', '目标类 IRI')}</span>
              <Input className="font-mono" value={fnTargetClass} onChange={e => setFnTargetClass(e.target.value)} />
            </label>
            {fnKindInput === 'DERIVED_PROPERTY' ? (
              <label className="block space-y-1">
                <span className="text-muted-foreground">{t('Output Property IRI', '输出属性 IRI')}</span>
                <Input className="font-mono" value={fnOutputProp} onChange={e => setFnOutputProp(e.target.value)} />
              </label>
            ) : null}
            <label className="block space-y-1">
              <span className="text-muted-foreground">{t('EvalEx Expression', 'EvalEx 表达式')}</span>
              <Input className="font-mono" value={fnExprInput} onChange={e => setFnExprInput(e.target.value)} />
            </label>
          </div>
          <DialogFooter>
            <Button type="button" variant="outline" onClick={() => setNewFnOpen(false)}>
              {t('Cancel', '取消')}
            </Button>
            <Button type="button" disabled={busy || !fnIdInput.trim()} onClick={() => void handleCreateFunction()}>
              {t('Stage Draft', '暂存草稿')}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={newActionOpen} onOpenChange={setNewActionOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t('New Action Contract', '新建动作契约')}</DialogTitle>
            <DialogDescription>
              {t(
                'Choose optimistic concurrency policy. Empty workspaces stage the maintenance starter contract first.',
                '选择乐观锁策略。空工作区将先载入维保示例动作契约草稿。'
              )}
            </DialogDescription>
          </DialogHeader>
          <div className="space-y-3 text-xs">
            <label className="block space-y-1">
              <span className="text-muted-foreground">{t('Action Name', '动作名称')}</span>
              <Input className="font-mono" value={actNameInput} onChange={e => setActNameInput(e.target.value)} />
            </label>
            <label className="block space-y-1">
              <span className="text-muted-foreground">{t('Concurrency Mode', '并发锁模式')}</span>
              <select
                value={actModeInput}
                onChange={e => setActModeInput(e.target.value as UpdateConcurrencyMode)}
                className="h-9 w-full rounded-md border border-input bg-background px-2 font-mono text-xs"
              >
                <option value="KEY_AND_MODIFIED_ORIGINALS">KEY_AND_MODIFIED_ORIGINALS</option>
                <option value="KEY_AND_ROW_VERSION">KEY_AND_ROW_VERSION</option>
                <option value="KEY_ONLY">KEY_ONLY</option>
              </select>
            </label>
          </div>
          <DialogFooter>
            <Button type="button" variant="outline" onClick={() => setNewActionOpen(false)}>
              {t('Cancel', '取消')}
            </Button>
            <Button type="button" disabled={busy || !actNameInput.trim()} onClick={() => void handleCreateAction()}>
              {t('Stage Draft', '暂存草稿')}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}
