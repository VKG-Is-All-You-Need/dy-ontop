import { lazy, Suspense } from 'react'
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog'
import { useIntlLocale } from '@/i18n/use-translate'
import studioIcon from '../../../../../resources/dyontop-studio.png'
import { closeOntologyModal, useOntologyModalState } from './ontology-ui-bridge'

const Workspace = lazy(() => import('./OntologyWorkspace'))

export function OntologyWorkbenchHost(): React.JSX.Element | null {
  const modal = useOntologyModalState()
  const chinese = useIntlLocale().startsWith('zh')
  if (typeof window === 'undefined' || !window.dyontop) {
    return null
  }
  return (
    <Dialog
      open={modal.open && modal.projectId !== null}
      onOpenChange={(open) => {
        if (!open) {
          closeOntologyModal()
        }
      }}
    >
      {modal.open && modal.projectId ? (
        <DialogContent
          size="flush"
          onClick={(event) => event.stopPropagation()}
          onPointerDown={(event) => event.stopPropagation()}
          onKeyDown={(event) => event.stopPropagation()}
          className="flex h-[min(820px,calc(100dvh-2rem))] max-w-[min(1380px,calc(100vw-2rem))] flex-col overflow-hidden sm:max-w-[min(1380px,calc(100vw-2rem))]"
        >
          <div className="border-b border-border px-6 py-4">
            <DialogTitle className="flex items-center gap-2">
              <img src={studioIcon} alt="" aria-hidden className="size-6" />
              {modal.projectName} · {chinese ? '动态本体' : 'Dynamic ontology'}
            </DialogTitle>
            <DialogDescription>
              {chinese
                ? '从业务对象出发，跟踪关系、检查并执行动作。'
                : 'Explore business objects, follow relationships, and review Actions.'}
            </DialogDescription>
          </div>
          <Suspense
            fallback={
              <p role="status" className="p-6 text-sm">
                {chinese ? '正在打开工作台…' : 'Opening the workbench…'}
              </p>
            }
          >
            <Workspace
              key={`${modal.projectId}:${modal.openSeq}`}
              projectId={modal.projectId}
              chinese={chinese}
              initialTab={modal.initialTab}
              openSeq={modal.openSeq}
            />
          </Suspense>
        </DialogContent>
      ) : null}
    </Dialog>
  )
}
