import { useMemo, useState } from 'react'
import { DiffEditor } from '@monaco-editor/react'
import { Check, FileDiff } from 'lucide-react'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle
} from '@/components/ui/dialog'
import { useMonacoTheme } from '@/lib/editor/appearance/use-monaco-theme'
import '@/lib/editor/monaco/monaco-setup'

export function PipelineDiffDrawer({
  open,
  onOpenChange,
  chinese,
  pipelineId,
  lensesText,
  obdaMapping,
  shapesTurtle,
  savedLensesText,
  hasDraft,
  draftOriginalContent,
  draftModifiedContent,
  acceptingDraft,
  onAcceptDraft
}: {
  open: boolean
  onOpenChange: (open: boolean) => void
  chinese: boolean
  pipelineId: string
  lensesText: string
  obdaMapping: string
  shapesTurtle: string
  savedLensesText: string
  hasDraft: boolean
  draftOriginalContent: string
  draftModifiedContent: string
  acceptingDraft: boolean
  onAcceptDraft: () => Promise<void>
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const monacoTheme = useMonacoTheme()
  const [view, setView] = useState<'lenses' | 'obda' | 'shapes' | 'draft'>(
    hasDraft ? 'draft' : 'lenses'
  )

  const effectiveView = view === 'draft' && !hasDraft ? 'lenses' : view

  const { original, modified, language, pathBase, subtitle } = useMemo(() => {
    if (effectiveView === 'draft') {
      return {
        original: draftOriginalContent || '{}',
        modified: draftModifiedContent || '{}',
        language: 'json',
        pathBase: `dyontop://pipeline/${pipelineId}/draft`,
        subtitle: t(
          'Compare active pipeline definition against the staged Agent draft proposal.',
          '对比当前管道定义与 Agent 暂存草稿提案。'
        )
      }
    }
    if (effectiveView === 'obda') {
      return {
        original: '',
        modified: obdaMapping || '',
        language: 'plaintext',
        pathBase: `dyontop://pipeline/${pipelineId}/obda`,
        subtitle: t(
          'Generated Ontop OBDA mapping targeting compiled Lens relations.',
          '基于编译后 Lenses 虚拟视图生成的 Ontop OBDA 映射。'
        )
      }
    }
    if (effectiveView === 'shapes') {
      return {
        original: '',
        modified: shapesTurtle || '',
        language: 'plaintext',
        pathBase: `dyontop://pipeline/${pipelineId}/shapes`,
        subtitle: t(
          'Generated W3C SHACL Property Shapes evaluated by RDF4J ShaclSail.',
          '由 RDF4J ShaclSail 执行校验的 W3C SHACL 约束形状定义。'
        )
      }
    }
    return {
      original: savedLensesText || '{\n  "relations": []\n}\n',
      modified: lensesText || '{\n  "relations": []\n}\n',
      language: 'json',
      pathBase: `dyontop://pipeline/${pipelineId}/lenses`,
      subtitle: t(
        'Compare project lenses.json against the newly compiled Ontop 5 Lenses JSON.',
        '对比项目当前 lenses.json 与本次编译生成的 Ontop 5 Lenses 定义。'
      )
    }
  }, [draftModifiedContent, draftOriginalContent, effectiveView, lensesText, obdaMapping, pipelineId, savedLensesText, shapesTurtle, t])

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="flex h-[80vh] max-w-5xl flex-col gap-3 p-4 sm:max-w-5xl">
        <DialogHeader className="shrink-0">
          <DialogTitle className="flex items-center gap-2 text-sm font-semibold">
            <FileDiff size={16} />
            {t('Ontop Lenses & Draft Diff', 'Ontop Lenses 与草稿对比')}
          </DialogTitle>
          <DialogDescription className="text-xs">{subtitle}</DialogDescription>
        </DialogHeader>

        <div className="flex flex-wrap items-center gap-1.5 border-b border-border pb-2">
          <button
            type="button"
            data-diff-view="lenses"
            onClick={() => setView('lenses')}
            className={`rounded-md border px-2.5 py-1 text-xs font-medium ${
              effectiveView === 'lenses'
                ? 'border-primary/60 bg-primary/10 text-foreground'
                : 'border-transparent text-muted-foreground hover:bg-accent'
            }`}
          >
            lenses.json
          </button>
          <button
            type="button"
            data-diff-view="obda"
            onClick={() => setView('obda')}
            className={`rounded-md border px-2.5 py-1 text-xs font-medium ${
              effectiveView === 'obda'
                ? 'border-primary/60 bg-primary/10 text-foreground'
                : 'border-transparent text-muted-foreground hover:bg-accent'
            }`}
          >
            OBDA
          </button>
          <button
            type="button"
            data-diff-view="shapes"
            onClick={() => setView('shapes')}
            className={`rounded-md border px-2.5 py-1 text-xs font-medium ${
              effectiveView === 'shapes'
                ? 'border-primary/60 bg-primary/10 text-foreground'
                : 'border-transparent text-muted-foreground hover:bg-accent'
            }`}
          >
            SHACL (.ttl)
          </button>
          {hasDraft ? (
            <button
              type="button"
              data-diff-view="draft"
              onClick={() => setView('draft')}
              className={`rounded-md border px-2.5 py-1 text-xs font-medium ${
                effectiveView === 'draft'
                  ? 'border-amber-500/60 bg-amber-500/15 text-foreground'
                  : 'border-transparent text-muted-foreground hover:bg-accent'
              }`}
            >
              {t('Agent Draft', 'Agent 草稿')}
            </button>
          ) : null}
        </div>

        <div className="min-h-0 flex-1 overflow-hidden rounded-lg border border-border">
          <DiffEditor
            height="100%"
            language={language}
            original={original}
            modified={modified}
            theme={monacoTheme}
            originalModelPath={`${pathBase}:original`}
            modifiedModelPath={`${pathBase}:modified`}
            keepCurrentOriginalModel
            keepCurrentModifiedModel
            options={{
              readOnly: true,
              renderSideBySide: true,
              automaticLayout: true,
              minimap: { enabled: false },
              scrollBeyondLastLine: false,
              wordWrap: 'on'
            }}
          />
        </div>

        <DialogFooter className="shrink-0">
          {hasDraft && effectiveView === 'draft' ? (
            <Button
              type="button"
              data-pipeline-accept-draft=""
              disabled={acceptingDraft}
              onClick={() => void onAcceptDraft()}
            >
              <Check size={14} />
              {acceptingDraft ? t('Applying…', '采纳中…') : t('Accept Draft', '采纳草稿')}
            </Button>
          ) : null}
          <Button type="button" variant="outline" onClick={() => onOpenChange(false)}>
            {t('Close', '关闭')}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
