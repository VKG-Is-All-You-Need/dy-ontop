import { Trash2 } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue
} from '@/components/ui/select'
import {
  nodeKindLabel,
  trackLabel,
  type PipelineNodeSpec,
  type RuleOperator
} from './pipeline-types'

type SourceOption = { id: string; label: string; category: string }

function parseCsvList(raw: string): string[] {
  return raw
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean)
}

function asCsv(val: unknown): string {
  return Array.isArray(val) ? val.map(String).join(', ') : ''
}

export function PipelineNodeInspector({
  node,
  sources,
  chinese,
  onUpdateNode,
  onDeleteNode,
  onClose
}: {
  node: PipelineNodeSpec
  sources: SourceOption[]
  chinese: boolean
  onUpdateNode: (next: PipelineNodeSpec) => void
  onDeleteNode: (nodeId: string) => void
  onClose: () => void
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const cfg = node.config || {}
  const setCfg = (patch: Record<string, unknown>): void => {
    onUpdateNode({ ...node, config: { ...cfg, ...patch } })
  }
  const filteredSources = sources.filter((s) =>
    node.track === 'sql-relation'
      ? s.category === 'structured-file' || s.category === 'vkg-jdbc'
      : s.category === 'unstructured-doc' || s.category === 'kg-source'
  )

  return (
    <aside
      data-pipeline-node-inspector={node.id}
      className="flex h-full w-64 shrink-0 flex-col gap-2.5 overflow-y-auto border-l border-border bg-card/85 p-3 text-xs"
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
          onChange={(e) => onUpdateNode({ ...node, label: e.target.value })}
        />
      </label>

      {node.kind === 'source' ? (
        <>
          <label className="space-y-1">
            <span className="text-[11px] font-medium text-muted-foreground">{t('Bound source', '绑定数据源')}</span>
            <Select
              value={String(cfg.sourceId ?? '')}
              onValueChange={(value) => setCfg({ sourceId: value })}
            >
              <SelectTrigger className="h-7 text-xs">
                <SelectValue placeholder={t('Choose source', '选择数据源')} />
              </SelectTrigger>
              <SelectContent>
                {(filteredSources.length ? filteredSources : sources).map((src) => (
                  <SelectItem key={src.id} value={src.id}>
                    {src.label}
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
          </label>
          {node.track === 'sql-relation' ? (
            <label className="space-y-1">
              <span className="text-[11px] font-medium text-muted-foreground">
                {t('Key columns (comma-separated)', '主键列（逗号分隔）')}
              </span>
              <Input
                className="h-7 font-mono text-[11px]"
                value={asCsv(cfg.keyColumns)}
                onChange={(e) => setCfg({ keyColumns: parseCsvList(e.target.value) })}
              />
            </label>
          ) : null}
        </>
      ) : null}

      {node.kind === 'rule-transform' ? (
        <>
          <label className="space-y-1">
            <span className="text-[11px] font-medium text-muted-foreground">{t('Operator', 'Ontop Lens 算子')}</span>
            <Select
              value={String(cfg.operator ?? 'project-filter')}
              onValueChange={(val) => setCfg({ operator: val as RuleOperator })}
            >
              <SelectTrigger className="h-7 text-xs">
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
          {String(cfg.operator ?? 'project-filter') === 'sql' ? (
            <label className="space-y-1">
              <span className="text-[11px] font-medium text-muted-foreground">{t('Level-1 SQL query', 'Level-1 SQL 查询')}</span>
              <textarea
                rows={4}
                className="w-full rounded-md border border-input bg-background px-2 py-1 font-mono text-[11px]"
                value={String(cfg.query ?? '')}
                onChange={(e) => setCfg({ query: e.target.value })}
              />
            </label>
          ) : (
            <label className="space-y-1">
              <span className="text-[11px] font-medium text-muted-foreground">{t('filterExpression', '过滤条件 (filterExpression)')}</span>
              <Input
                className="h-7 font-mono text-[11px]"
                placeholder="status <> 'alert'"
                value={String(cfg.filterExpression ?? '')}
                onChange={(e) => setCfg({ filterExpression: e.target.value })}
              />
            </label>
          )}
          <label className="space-y-1">
            <span className="text-[11px] font-medium text-muted-foreground">
              {t('Non-null columns', '非空约束列')}
            </span>
            <Input
              className="h-7 font-mono text-[11px]"
              value={asCsv(cfg.nonNullColumns)}
              onChange={(e) => setCfg({ nonNullColumns: parseCsvList(e.target.value) })}
            />
          </label>
          <label className="space-y-1">
            <span className="text-[11px] font-medium text-muted-foreground">
              {t('Unique key columns', '唯一键列')}
            </span>
            <Input
              className="h-7 font-mono text-[11px]"
              value={asCsv(cfg.keyColumns)}
              onChange={(e) => setCfg({ keyColumns: parseCsvList(e.target.value) })}
            />
          </label>
          {String(cfg.operator ?? '') === 'join' ? (
            <label className="space-y-1">
              <span className="text-[11px] font-medium text-muted-foreground">
                {t('Column prefixes', '连接列前缀')}
              </span>
              <Input
                className="h-7 font-mono text-[11px]"
                placeholder="a_, b_"
                value={asCsv(cfg.columnPrefixes)}
                onChange={(e) => setCfg({ columnPrefixes: parseCsvList(e.target.value) })}
              />
            </label>
          ) : null}
          {String(cfg.operator ?? '') === 'flatten' ? (
            <label className="space-y-1">
              <span className="text-[11px] font-medium text-muted-foreground">
                {t('New flattened column', '展开列名 (new)')}
              </span>
              <Input
                className="h-7 font-mono text-[11px]"
                value={String(cfg.newColumn ?? '')}
                onChange={(e) => setCfg({ newColumn: e.target.value })}
              />
            </label>
          ) : null}
        </>
      ) : null}

      {node.kind === 'ontology-output' ? (
        <>
          <label className="space-y-1">
            <span className="text-[11px] font-medium text-muted-foreground">{t('Target Class IRI', '目标类 IRI')}</span>
            <Input
              className="h-7 font-mono text-[11px]"
              value={String(cfg.targetClassIri ?? '')}
              onChange={(e) => setCfg({ targetClassIri: e.target.value })}
            />
          </label>
          {node.track === 'sql-relation' ? (
            <>
              <label className="space-y-1">
                <span className="text-[11px] font-medium text-muted-foreground">{t('IRI template', '对象 IRI 模板')}</span>
                <Input
                  className="h-7 font-mono text-[11px]"
                  value={String(cfg.iriTemplate ?? '')}
                  onChange={(e) => setCfg({ iriTemplate: e.target.value })}
                />
              </label>
              <label className="space-y-1">
                <span className="text-[11px] font-medium text-muted-foreground">
                  {t('SHACL non-null columns', 'SHACL 必填校验列')}
                </span>
                <Input
                  className="h-7 font-mono text-[11px]"
                  value={asCsv(cfg.nonNullColumns)}
                  onChange={(e) => setCfg({ nonNullColumns: parseCsvList(e.target.value) })}
                />
              </label>
            </>
          ) : (
            <p className="rounded border border-border bg-muted/40 p-2 text-[11px] text-muted-foreground">
              {t(
                'Approved document extractions materialize into facts.nq with W3C PROV-O derivation statements.',
                '审核通过的文档抽取候选将以 W3C PROV-O 溯源三元组形式物化至 facts.nq。'
              )}
            </p>
          )}
        </>
      ) : null}

      {node.kind === 'llm-extract' || node.kind === 'human-review' ? (
        <p className="rounded border border-border bg-muted/40 p-2 text-[11px] text-muted-foreground">
          {node.kind === 'llm-extract'
            ? t(
                'Runs grounded local extraction against PDF, DOCX, Markdown, or text sections preserving verbatim quotes.',
                '对 PDF、DOCX、Markdown 或文本段落执行有依据的候选抽取，保留原文引述与章节锚点。'
              )
            : t(
                'All candidate statements enter the Semantic DataWindow Error / Review buffer for human approval before facts.nq materialization.',
                '所有候选三元组必须先进入数据窗口「异常与待审区」，经人工审核通过后方可写入 facts.nq。'
              )}
        </p>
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
