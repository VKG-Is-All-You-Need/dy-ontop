import { Network } from 'lucide-react'
import { useIntlLocale } from '@/i18n/use-translate'
import { openOntologyWorkbench } from './ontology-ui-bridge'

export function OntologyLauncher({ projectId, projectName }: {
  projectId: string
  projectName: string
}): React.JSX.Element | null {
  const chinese = useIntlLocale().startsWith('zh')
  const name = chinese ? '动态本体' : 'Ontology'
  if (typeof window === 'undefined' || !window.dyontop) return null
  return (
    <button
      type="button"
      data-repo-header-action=""
      aria-label={`${name} · ${projectName}`}
      title={`${name} · ${projectName}`}
      className="flex h-6 shrink-0 items-center gap-1 rounded-md px-1.5 text-xs font-medium text-muted-foreground hover:bg-accent hover:text-foreground focus-visible:ring-2 focus-visible:ring-ring"
      onPointerDown={event => event.stopPropagation()}
      onClick={event => {
        event.stopPropagation()
        openOntologyWorkbench({ projectId, projectName })
      }}
      onKeyDown={event => event.stopPropagation()}
    >
      <Network size={14} aria-hidden />
      <span>{name}</span>
    </button>
  )
}
