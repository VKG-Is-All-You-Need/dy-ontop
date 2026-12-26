import { useState } from 'react'
import { DiffEditor } from '@monaco-editor/react'
import { FileDiff, TriangleAlert } from 'lucide-react'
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
import type { ModelerDiffPayload } from './modeler-types'

type DiffRole = 'ontology' | 'mapping' | 'shapes'

export function ModelerDiffDrawer({
  open,
  onOpenChange,
  chinese,
  diff
}: {
  open: boolean
  onOpenChange: (open: boolean) => void
  chinese: boolean
  diff: ModelerDiffPayload | null
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const monacoTheme = useMonacoTheme()
  const [role, setRole] = useState<DiffRole>('ontology')

  const active = diff ? diff[role] : { original: '', modified: '', changed: false }
  const roleTitle =
    role === 'ontology'
      ? 'ontology.ttl'
      : role === 'shapes'
        ? 'shapes.ttl'
        : diff?.mappingFormat === 'r2rml'
          ? 'mapping.r2rml.ttl'
          : 'mapping.obda'

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent
        className="flex h-[82vh] max-w-5xl flex-col gap-3 p-4 sm:max-w-5xl"
        data-modeler-diff-drawer=""
      >
        <DialogHeader className="shrink-0">
          <DialogTitle className="flex items-center gap-2 text-sm font-semibold">
            <FileDiff size={16} />
            {t('Ontology, Mapping & SHACL Diff', '本体、映射与 SHACL 代码对比')}
          </DialogTitle>
          <DialogDescription className="text-xs">
            {t(
              'Review exact baseline vs staged draft changes. Manual # and ; comments, @prefix headers, and untouched axioms are preserved byte-for-byte.',
              '对比磁盘基线与暂存草稿差异。手工编写的 # / ; 注释、@prefix 前缀声明及未改动公理均按原样保留。'
            )}
          </DialogDescription>
        </DialogHeader>

        {diff?.reformattedFallback ? (
          <div className="flex items-center gap-2 rounded-md border border-amber-500/45 bg-amber-500/12 px-3 py-1.5 text-xs text-amber-800 dark:text-amber-200">
            <TriangleAlert size={14} className="shrink-0" />
            <span>
              {t(
                'Some nested anonymous axioms required prefix-preserving fallback reserialization. Inspect carefully before publishing.',
                '部分嵌套匿名公理已触发保留前缀的回退重排，发布前请仔细核对差异。'
              )}
            </span>
          </div>
        ) : null}

        <div className="flex flex-wrap items-center gap-1.5 border-b border-border pb-2">
          {(['ontology', 'mapping', 'shapes'] as const).map(item => {
            const changed = diff?.[item]?.changed === true
            const label =
              item === 'ontology'
                ? 'ontology.ttl'
                : item === 'shapes'
                  ? 'shapes.ttl'
                  : diff?.mappingFormat === 'r2rml'
                    ? 'mapping.r2rml.ttl'
                    : 'mapping.obda'
            return (
              <button
                key={item}
                type="button"
                data-modeler-diff-tab={item}
                onClick={() => setRole(item)}
                className={`inline-flex items-center gap-1.5 rounded-md border px-2.5 py-1 text-xs font-medium ${
                  role === item
                    ? 'border-primary/60 bg-primary/10 text-foreground'
                    : 'border-transparent text-muted-foreground hover:bg-accent'
                }`}
              >
                <span>{label}</span>
                {changed ? (
                  <span className="h-1.5 w-1.5 rounded-full bg-amber-500" />
                ) : null}
              </button>
            )
          })}
          {diff ? (
            <span className="ml-auto font-mono text-[10px] text-muted-foreground">
              {diff.topology}{diff.draftRevision ? ` · ${diff.draftRevision.slice(0, 10)}` : ''}
            </span>
          ) : null}
        </div>

        <div className="min-h-0 flex-1 overflow-hidden rounded-lg border border-border">
          <DiffEditor
            height="100%"
            language="plaintext"
            original={active.original || ''}
            modified={active.modified || ''}
            theme={monacoTheme}
            originalModelPath={`dyontop://modeler/${roleTitle}:original`}
            modifiedModelPath={`dyontop://modeler/${roleTitle}:modified`}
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
          <Button type="button" variant="outline" onClick={() => onOpenChange(false)}>
            {t('Close', '关闭')}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
