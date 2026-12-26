import { useEffect, useState } from 'react'
import Editor from '@monaco-editor/react'
import { CheckCircle2, Play, Plus, Save, ShieldAlert, Trash2, XCircle } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { useMonacoTheme } from '@/lib/editor/appearance/use-monaco-theme'
import '@/lib/editor/monaco/monaco-setup'
import {
  defaultSampleInputsForFunction,
  type FunctionEvalPayload,
  type FunctionInputBinding,
  type FunctionKind,
  type OntologyFunctionItem,
  type PushdownMode
} from './actions-types'

const DATATYPE_OPTIONS = [
  { label: 'xsd:decimal', value: 'http://www.w3.org/2001/XMLSchema#decimal' },
  { label: 'xsd:integer', value: 'http://www.w3.org/2001/XMLSchema#integer' },
  { label: 'xsd:string', value: 'http://www.w3.org/2001/XMLSchema#string' },
  { label: 'xsd:boolean', value: 'http://www.w3.org/2001/XMLSchema#boolean' },
  { label: 'xsd:dateTime', value: 'http://www.w3.org/2001/XMLSchema#dateTime' },
  { label: 'xsd:date', value: 'http://www.w3.org/2001/XMLSchema#date' }
]

export function OntologyFunctionEditor({
  fn,
  chinese,
  busy,
  isWide = true,
  onStage,
  onRemove,
  onEvaluate
}: {
  fn: OntologyFunctionItem
  chinese: boolean
  busy: boolean
  isWide?: boolean
  onStage: (spec: OntologyFunctionItem) => Promise<void>
  onRemove: (id: string) => Promise<void>
  onEvaluate: (spec: OntologyFunctionItem, sampleInputs: Record<string, unknown>) => Promise<FunctionEvalPayload>
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const monacoTheme = useMonacoTheme()

  const [draft, setDraft] = useState<OntologyFunctionItem>(fn)
  const [samples, setSamples] = useState<Record<string, string>>(() => defaultSampleInputsForFunction(fn))
  const [newVar, setNewVar] = useState('')
  const [newSourceKind, setNewSourceKind] = useState<'PROPERTY_IRI' | 'ACTION_PARAM'>('PROPERTY_IRI')
  const [newSourceRef, setNewSourceRef] = useState('')
  const [newDatatype, setNewDatatype] = useState('http://www.w3.org/2001/XMLSchema#decimal')
  const [evalResult, setEvalResult] = useState<FunctionEvalPayload | null>(null)
  const [evaluating, setEvaluating] = useState(false)

  useEffect(() => {
    setDraft(fn)
    setSamples(defaultSampleInputsForFunction(fn))
    setEvalResult(null)
  }, [fn])

  const buildTypedSamplePayload = (): Record<string, unknown> => {
    const out: Record<string, unknown> = {}
    for (const [varName, binding] of Object.entries(draft.inputs ?? {})) {
      const raw = (samples[varName] ?? '').trim()
      if (raw === '') {
        out[varName] = null
        continue
      }
      const dt = binding.datatype ?? ''
      if (dt.endsWith('#boolean')) {
        out[varName] = raw.toLowerCase() === 'true'
      } else if (dt.endsWith('#decimal') || dt.endsWith('#integer')) {
        const n = Number(raw)
        out[varName] = Number.isFinite(n) ? n : raw
      } else {
        out[varName] = raw
      }
    }
    return out
  }

  const runTrial = async (): Promise<void> => {
    setEvaluating(true)
    try {
      const res = await onEvaluate(draft, buildTypedSamplePayload())
      setEvalResult(res)
    } finally {
      setEvaluating(false)
    }
  }

  const addBinding = (): void => {
    const v = newVar.trim()
    const ref = newSourceRef.trim()
    if (!v || !ref) return
    const binding: FunctionInputBinding = {
      sourceKind: newSourceKind,
      sourceRef: ref,
      datatype: newDatatype
    }
    setDraft(prev => ({
      ...prev,
      inputs: { ...(prev.inputs ?? {}), [v]: binding }
    }))
    setSamples(prev => ({ ...prev, [v]: '' }))
    setNewVar('')
    setNewSourceRef('')
  }

  const removeBinding = (varName: string): void => {
    setDraft(prev => {
      const nextInputs = { ...(prev.inputs ?? {}) }
      delete nextInputs[varName]
      return { ...prev, inputs: nextInputs }
    })
  }

  return (
    <div className="space-y-4">
      <div className="rounded-lg border border-border bg-card p-3.5">
        <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
          <div className="min-w-0">
            <h4 className="truncate font-mono text-sm font-semibold">{draft.id}</h4>
            <p className="text-xs text-muted-foreground">
              {draft.kind === 'DERIVED_PROPERTY'
                ? t('Computed field returning a typed RDF literal.', '计算字段，输出强类型 RDF 字面量。')
                : t('Boolean precondition guard evaluated before write execution.', '前置条件守卫，在写事务执行前完成布尔判定。')}
            </p>
          </div>
          <div className="flex shrink-0 items-center gap-2">
            <Button
              type="button"
              size="sm"
              variant="outline"
              disabled={busy}
              onClick={() => void onRemove(draft.id)}
            >
              <Trash2 size={13} />
              {t('Remove', '移除')}
            </Button>
            <Button
              type="button"
              size="sm"
              data-function-stage=""
              disabled={busy}
              onClick={() => void onStage(draft)}
            >
              <Save size={13} />
              {t('Stage Function', '暂存函数')}
            </Button>
          </div>
        </div>

        <div className={isWide ? 'grid gap-3 grid-cols-3' : 'grid gap-2.5 grid-cols-1'}>
          <label className="space-y-1 text-xs">
            <span className="text-muted-foreground">{t('Kind', '函数类型')}</span>
            <select
              value={draft.kind}
              onChange={e => {
                const nextKind = e.target.value as FunctionKind
                setDraft(prev => ({
                  ...prev,
                  kind: nextKind,
                  returnDatatype: nextKind === 'PRECONDITION_GUARD'
                    ? 'http://www.w3.org/2001/XMLSchema#boolean'
                    : prev.returnDatatype
                }))
              }}
              className="h-8 w-full rounded-md border border-input bg-background px-2 text-xs"
            >
              <option value="DERIVED_PROPERTY">DERIVED_PROPERTY</option>
              <option value="PRECONDITION_GUARD">PRECONDITION_GUARD</option>
            </select>
          </label>

          <label className="space-y-1 text-xs">
            <span className="text-muted-foreground">{t('Return datatype', '返回数据类型')}</span>
            <select
              value={draft.returnDatatype}
              onChange={e => setDraft(prev => ({ ...prev, returnDatatype: e.target.value }))}
              className="h-8 w-full rounded-md border border-input bg-background px-2 font-mono text-xs"
            >
              {DATATYPE_OPTIONS.map(opt => (
                <option key={opt.value} value={opt.value}>{opt.label}</option>
              ))}
            </select>
          </label>

          <label className="space-y-1 text-xs">
            <span className="text-muted-foreground">{t('Pushdown mode', '下推策略')}</span>
            <select
              value={draft.pushdownMode}
              onChange={e => setDraft(prev => ({ ...prev, pushdownMode: e.target.value as PushdownMode }))}
              className="h-8 w-full rounded-md border border-input bg-background px-2 text-xs"
            >
              <option value="AUTO">{t('AUTO (SQL + SPARQL AST)', 'AUTO（SQL + SPARQL 下推）')}</option>
              <option value="MEMORY_ONLY">{t('MEMORY_ONLY (JVM EvalEx)', 'MEMORY_ONLY（仅内存计算）')}</option>
            </select>
          </label>

          <label className="space-y-1 text-xs md:col-span-2 lg:col-span-1">
            <span className="text-muted-foreground">{t('Target class IRI', '目标类 IRI')}</span>
            <Input
              className="h-8 font-mono text-xs"
              value={draft.targetClassIri}
              onChange={e => setDraft(prev => ({ ...prev, targetClassIri: e.target.value }))}
            />
          </label>

          {draft.kind === 'DERIVED_PROPERTY' ? (
            <label className="space-y-1 text-xs md:col-span-2">
              <span className="text-muted-foreground">{t('Output property IRI', '输出属性 IRI')}</span>
              <Input
                className="h-8 font-mono text-xs"
                value={draft.outputPropertyIri ?? ''}
                onChange={e => setDraft(prev => ({ ...prev, outputPropertyIri: e.target.value }))}
              />
            </label>
          ) : (
            <>
              <label className="space-y-1 text-xs">
                <span className="text-muted-foreground">{t('Violation code', '拒绝错误码')}</span>
                <Input
                  className="h-8 font-mono text-xs"
                  value={draft.violationCode ?? ''}
                  onChange={e => setDraft(prev => ({ ...prev, violationCode: e.target.value }))}
                />
              </label>
              <label className="space-y-1 text-xs">
                <span className="text-muted-foreground">{t('Message template', '提示消息模板')}</span>
                <Input
                  className="h-8 font-mono text-xs"
                  value={draft.messageTemplate ?? ''}
                  onChange={e => setDraft(prev => ({ ...prev, messageTemplate: e.target.value }))}
                />
              </label>
            </>
          )}
        </div>

        <div className="mt-3 space-y-2">
          <div className="text-xs font-medium text-muted-foreground">
            {t('Declared Input Bindings', '已声明输入绑定')}
          </div>
          <div className="space-y-1.5">
            {Object.entries(draft.inputs ?? {}).map(([varName, binding]) => (
              <div
                key={varName}
                className="flex flex-wrap items-center gap-2 rounded-md border border-border/70 bg-muted/30 px-2.5 py-1.5 text-xs"
              >
                <span className="font-mono font-semibold">{varName}</span>
                <span className="rounded border border-border bg-background px-1.5 py-0.5 font-mono text-[10px]">
                  {binding.sourceKind}
                </span>
                <span className="min-w-0 flex-1 truncate font-mono text-muted-foreground">
                  {binding.sourceRef}
                </span>
                <button
                  type="button"
                  onClick={() => removeBinding(varName)}
                  className="text-muted-foreground hover:text-destructive"
                  aria-label={t(`Remove ${varName}`, `移除 ${varName}`)}
                >
                  <Trash2 size={12} />
                </button>
              </div>
            ))}
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <Input
              className="h-7 w-28 font-mono text-xs"
              placeholder={t('varName', '变量名')}
              value={newVar}
              onChange={e => setNewVar(e.target.value)}
            />
            <select
              value={newSourceKind}
              onChange={e => setNewSourceKind(e.target.value as 'PROPERTY_IRI' | 'ACTION_PARAM')}
              className="h-7 rounded-md border border-input bg-background px-1.5 text-[11px]"
            >
              <option value="PROPERTY_IRI">PROPERTY_IRI</option>
              <option value="ACTION_PARAM">ACTION_PARAM</option>
            </select>
            <Input
              className="h-7 min-w-44 flex-1 font-mono text-xs"
              placeholder={newSourceKind === 'PROPERTY_IRI' ? 'https://example.org/...' : 'paramName'}
              value={newSourceRef}
              onChange={e => setNewSourceRef(e.target.value)}
            />
            <select
              value={newDatatype}
              onChange={e => setNewDatatype(e.target.value)}
              className="h-7 rounded-md border border-input bg-background px-1.5 font-mono text-[11px]"
            >
              {DATATYPE_OPTIONS.map(opt => (
                <option key={opt.value} value={opt.value}>{opt.label}</option>
              ))}
            </select>
            <Button type="button" size="sm" variant="outline" className="h-7 px-2 text-xs" onClick={addBinding}>
              <Plus size={12} />
              {t('Add', '添加')}
            </Button>
          </div>
        </div>

        <div className="mt-3 space-y-1.5">
          <div className="flex items-center justify-between text-xs">
            <span className="font-medium text-muted-foreground">
              {t('EvalEx Expression (DECIMAL128 sandbox, max 128 AST nodes)', 'EvalEx 确定性表达式（DECIMAL128 沙盒，最多 128 个 AST 节点）')}
            </span>
            <span className="font-mono text-[10px] text-muted-foreground">
              IF · COALESCE · MIN · MAX · ABS · ROUND · STR_LEN · STR_CONTAINS · STR_STARTS_WITH · UPPER · LOWER
            </span>
          </div>
          <div className="overflow-hidden rounded-md border border-border">
            <Editor
              height="120px"
              language="plaintext"
              theme={monacoTheme}
              value={draft.expression}
              onChange={val => setDraft(prev => ({ ...prev, expression: val ?? '' }))}
              options={{
                ariaLabel: t('Ontology function expression', '本体函数表达式'),
                minimap: { enabled: false },
                lineNumbers: 'on',
                wordWrap: 'on',
                scrollBeyondLastLine: false,
                fontSize: 12,
                padding: { top: 8, bottom: 8 },
                automaticLayout: true
              }}
            />
          </div>
        </div>
      </div>

      <div className="rounded-lg border border-border bg-card p-3.5" data-function-eval-panel="">
        <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
          <div>
            <h5 className="text-xs font-semibold">
              {t('Interactive Trial & Pushdown Transpilation Preview', '交互试算与下推转译预览')}
            </h5>
            <p className="text-[11px] text-muted-foreground">
              {t(
                'Runs the sandboxed EvalEx evaluator and AST transpiler for Ontop Lens SQL and SPARQL BIND.',
                '调用沙盒 EvalEx 求值器与 AST 转译器，实时生成 Ontop Lens SQL 与 SPARQL BIND 片段。'
              )}
            </p>
          </div>
          <Button
            type="button"
            size="sm"
            variant="outline"
            data-function-run-eval=""
            disabled={evaluating}
            onClick={() => void runTrial()}
          >
            <Play size={13} />
            {evaluating ? t('Evaluating…', '求值中…') : t('Run Trial Evaluation', '执行试算与转译')}
          </Button>
        </div>

        <div className="mb-3 grid gap-2 sm:grid-cols-2 lg:grid-cols-3">
          {Object.keys(draft.inputs ?? {}).map(varName => (
            <label key={varName} className="space-y-1 text-xs">
              <span className="font-mono text-muted-foreground">{varName}</span>
              <Input
                className="h-7 font-mono text-xs"
                placeholder="null"
                value={samples[varName] ?? ''}
                onChange={e => setSamples(prev => ({ ...prev, [varName]: e.target.value }))}
              />
            </label>
          ))}
        </div>

        {evalResult && !evalResult.ok ? (
          <div role="alert" className="flex items-start gap-2 rounded-md border border-destructive/40 bg-destructive/10 p-2.5 text-xs text-destructive">
            <XCircle size={14} className="mt-0.5 shrink-0" />
            <span className="break-words">{evalResult.message}</span>
          </div>
        ) : null}

        <div className={isWide ? 'grid gap-3 grid-cols-2' : 'grid gap-3 grid-cols-1'}>
          <div className="rounded-md border border-border bg-muted/30 p-2.5">
            <div className="mb-1 text-[11px] font-medium text-muted-foreground">
              {t('Evaluated Output', '试算结果')}
            </div>
            {evalResult?.ok ? (
              draft.kind === 'DERIVED_PROPERTY' ? (
                <div className="flex flex-wrap items-center gap-2 font-mono text-xs">
                  <CheckCircle2 size={13} className="text-emerald-600 dark:text-emerald-400" />
                  <span>{evalResult.result === null ? 'NULL' : String(evalResult.result)}</span>
                  <span className="rounded bg-background px-1.5 py-0.5 text-[10px] text-muted-foreground">
                    {evalResult.resultDatatype || draft.returnDatatype}
                  </span>
                </div>
              ) : (
                <div className="space-y-1 text-xs">
                  <div className="flex items-center gap-1.5 font-mono">
                    {evalResult.passed ? (
                      <CheckCircle2 size={13} className="text-emerald-600 dark:text-emerald-400" />
                    ) : (
                      <ShieldAlert size={13} className="text-amber-600 dark:text-amber-400" />
                    )}
                    <span>{evalResult.passed ? 'PASS (true)' : `REJECT (${evalResult.violationCode})`}</span>
                  </div>
                  {evalResult.renderedMessage ? (
                    <p className="text-muted-foreground">{evalResult.renderedMessage}</p>
                  ) : null}
                </div>
              )
            ) : (
              <p className="text-xs text-muted-foreground">
                {t('Click Run Trial Evaluation to compute sample output.', '点击“执行试算与转译”查看强类型求值结果。')}
              </p>
            )}
          </div>

          <div className="space-y-2 rounded-md border border-border bg-muted/30 p-2.5">
            <div>
              <div className="mb-1 text-[11px] font-medium text-muted-foreground">
                {t('Ontop Lens SQL (PostgreSQL / DuckDB)', 'Ontop Lens SQL（PostgreSQL / DuckDB）')}
              </div>
              <pre className="overflow-x-auto whitespace-pre-wrap break-all font-mono text-[11px] text-foreground">
                {(evalResult?.sqlPushdownPostgres ?? draft.sqlPushdownPostgres) ||
                  t('Memory-only (not pushed down to SQL).', '仅内存求值（未下推为 SQL）。')}
              </pre>
            </div>
            <div className="border-t border-border/60 pt-2">
              <div className="mb-1 text-[11px] font-medium text-muted-foreground">
                {t('SPARQL BIND Preview', 'SPARQL BIND 转译预览')}
              </div>
              <pre className="overflow-x-auto whitespace-pre-wrap break-all font-mono text-[11px] text-foreground">
                {(evalResult?.sparqlBindPreview ?? draft.sparqlBindPreview) ||
                  t('Memory-only (not emitted as SPARQL BIND).', '仅内存求值（未转译为 SPARQL BIND）。')}
              </pre>
            </div>
          </div>
        </div>
      </div>
    </div>
  )
}
