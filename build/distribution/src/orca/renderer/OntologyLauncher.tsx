import { lazy, Suspense, useState } from 'react'
import { Network } from 'lucide-react'
import { Dialog, DialogContent, DialogDescription, DialogTitle, DialogTrigger } from '@/components/ui/dialog'
import { useIntlLocale } from '@/i18n/use-translate'
import studioIcon from '../../../../../resources/dyontop-studio.png'

const Workspace = lazy(() => import('./OntologyWorkspace'))

export function OntologyLauncher({ projectId, projectName }: {
  projectId: string
  projectName: string
}): React.JSX.Element | null {
  const [open, setOpen] = useState(false)
  const chinese = useIntlLocale().startsWith('zh')
  const name = chinese ? '动态本体' : 'Ontology'
  if (!window.dyontop) return null
  return (
    <Dialog open={open} onOpenChange={setOpen}>
      <DialogTrigger asChild>
        <button type="button" data-repo-header-action=""
          aria-label={`${name} · ${projectName}`} title={`${name} · ${projectName}`}
          className="flex h-6 shrink-0 items-center gap-1 rounded-md px-1.5 text-xs font-medium text-muted-foreground hover:bg-accent hover:text-foreground focus-visible:ring-2 focus-visible:ring-ring"
          onPointerDown={event => event.stopPropagation()}
          onClick={event => event.stopPropagation()}
          onKeyDown={event => event.stopPropagation()}>
          <Network size={14} aria-hidden />
          <span>{name}</span>
        </button>
      </DialogTrigger>
      {open && (
        <DialogContent
          size="flush"
          onClick={event => event.stopPropagation()}
          onPointerDown={event => event.stopPropagation()}
          onKeyDown={event => event.stopPropagation()}
          className="flex h-[min(820px,calc(100dvh-2rem))] max-w-[min(1380px,calc(100vw-2rem))] flex-col overflow-hidden sm:max-w-[min(1380px,calc(100vw-2rem))]"
        >
          <div className="border-b border-border px-6 py-4">
            <DialogTitle className="flex items-center gap-2">
              <img src={studioIcon} alt="" aria-hidden className="size-6" />
              {projectName} · {chinese ? '动态本体' : 'Dynamic ontology'}
            </DialogTitle>
            <DialogDescription>{chinese ? '从业务对象出发，跟踪关系、检查并执行动作。' : 'Explore business objects, follow relationships, and review Actions.'}</DialogDescription>
          </div>
          <Suspense fallback={<p role="status" className="p-6 text-sm">{chinese ? '正在打开工作台…' : 'Opening the workbench…'}</p>}>
            <Workspace key={projectId} projectId={projectId} chinese={chinese} />
          </Suspense>
        </DialogContent>
      )}
    </Dialog>
  )
}
