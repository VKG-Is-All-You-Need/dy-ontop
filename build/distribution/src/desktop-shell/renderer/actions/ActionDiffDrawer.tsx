import { useState } from 'react'
import { DiffEditor } from '@monaco-editor/react'
import { FileDiff } from 'lucide-react'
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
import type { ActionsDiffPayload } from './actions-types'

type DiffRole = 'functions' | 'definitions' | 'writes' | 'shapes'

const ROLE_META: { id: DiffRole; file: string; lang: string }[] = [
  { id: 'functions', file: 'functions.json', lang: 'json' },
  { id: 'definitions', file: 'actions.ttl', lang: 'plaintext' },
  { id: 'writes', file: 'writes.yaml', lang: 'yaml' },
  { id: 'shapes', file: 'shapes.ttl', lang: 'plaintext' }
]

export function ActionDiffDrawer({
  open,
  onOpenChange,
  chinese,
  diff
}: {
  open: boolean
  onOpenChange: (open: boolean) => void
  chinese: boolean
  diff: ActionsDiffPayload | null
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const monacoTheme = useMonacoTheme()
  const [role, setRole] = useState<DiffRole>('functions')

  const meta = ROLE_META.find(item => item.id === role) ?? ROLE_META[0]
  const active = diff ? diff[role] : { original: '', modified: '', changed: false }

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent
        className="flex h-[82vh] max-w-5xl flex-col gap-3 p-4 sm:max-w-5xl"
        data-actions-diff-drawer=""
      >
        <DialogHeader className="shrink-0">
          <DialogTitle className="flex items-center gap-2 text-sm font-semibold">
            <FileDiff size={16} />
            {t('Functions, Actions & Write Mapping Diff', '本体函数、动作契约与写映射代码对比')}
          </DialogTitle>
          <DialogDescription className="text-xs">
            {t(
              'Compare disk baseline against staged drafts in .dyontop/actions before CAS publishing.',
              '在执行 CAS 发布前，对比磁盘基线与 .dyontop/actions 暂存草稿差异。'
            )}
          </DialogDescription>
        </DialogHeader>

        <div className="flex flex-wrap items-center gap-1.5 border-b border-border pb-2">
          {ROLE_META.map(item => {
            const changed = diff?.[item.id]?.changed === true
            return (
              <button
                key={item.id}
                type="button"
                data-actions-diff-tab={item.id}
                onClick={() => setRole(item.id)}
                className={`inline-flex items-center gap-1.5 rounded-md border px-2.5 py-1 text-xs font-medium ${
                  role === item.id
                    ? 'border-primary/60 bg-primary/10 text-foreground'
                    : 'border-transparent text-muted-foreground hover:bg-accent'
                }`}
              >
                <span className="font-mono">{item.file}</span>
                {changed ? <span className="h-1.5 w-1.5 rounded-full bg-amber-500" /> : null}
              </button>
            )
          })}
          {diff ? (
            <span className="ml-auto font-mono text-[10px] text-muted-foreground">
              {diff.topology}
              {diff.draftRevision ? ` · ${diff.draftRevision.slice(0, 10)}` : ''}
            </span>
          ) : null}
        </div>

        <div className="min-h-0 flex-1 overflow-hidden rounded-lg border border-border">
          <DiffEditor
            height="100%"
            language={meta.lang}
            original={active.original || ''}
            modified={active.modified || ''}
            theme={monacoTheme}
            originalModelPath={`dyontop://actions/${meta.file}:original`}
            modifiedModelPath={`dyontop://actions/${meta.file}:modified`}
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
