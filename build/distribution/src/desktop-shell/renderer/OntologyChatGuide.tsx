import { useEffect, useRef, useState } from 'react'
import {
  Check,
  ChevronDown,
  ChevronUp,
  Copy,
  CornerDownLeft,
  Database,
  FileText,
  Layers,
  Network,
  ShieldCheck
} from 'lucide-react'
import { cn } from '@/lib/class-names'
import { useIntlLocale } from '@/i18n/use-translate'
import {
  ONTOLOGY_GUIDE_SUBTITLE,
  ONTOLOGY_PROMPT_GROUPS,
  pickGuideText,
  type OntologyPromptGroupId
} from './ontology-guide-catalog'
import { copyTextWithFallback } from './ontology-ui-bridge'

const GROUP_ICON: Record<OntologyPromptGroupId, React.ComponentType<{ size?: number; className?: string }>> = {
  inspection: Layers,
  sparql: Database,
  ingestion: FileText,
  evolution: ShieldCheck
}

export function OntologyChatEmptyState({
  onInsertPrompt
}: {
  onInsertPrompt: (prompt: string) => void
}): React.JSX.Element {
  const chinese = useIntlLocale().startsWith('zh')
  const [selectedByGroup, setSelectedByGroup] = useState<Record<OntologyPromptGroupId, 0 | 1>>({
    inspection: 0,
    sparql: 0,
    ingestion: 0,
    evolution: 0
  })
  const [copiedId, setCopiedId] = useState<string | null>(null)
  const copyTimerRef = useRef<number | null>(null)

  useEffect(() => {
    return () => {
      if (copyTimerRef.current !== null) {
        window.clearTimeout(copyTimerRef.current)
      }
    }
  }, [])

  const handleCopy = async (id: string, text: string): Promise<void> => {
    const ok = await copyTextWithFallback(text)
    if (!ok) {
      return
    }
    setCopiedId(id)
    if (copyTimerRef.current !== null) {
      window.clearTimeout(copyTimerRef.current)
    }
    copyTimerRef.current = window.setTimeout(() => {
      setCopiedId((current) => (current === id ? null : current))
    }, 1800)
  }

  return (
    <div
      data-ontology-empty-guide=""
      className="mt-2 w-full max-w-2xl space-y-3 text-left"
    >
      <p className="text-center text-xs leading-relaxed text-muted-foreground">
        {pickGuideText(ONTOLOGY_GUIDE_SUBTITLE, chinese)}
      </p>
      <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
        {ONTOLOGY_PROMPT_GROUPS.map((group) => {
          const Icon = GROUP_ICON[group.id]
          const selectedIndex = selectedByGroup[group.id]
          const preset = group.prompts[selectedIndex]
          const promptText = pickGuideText(preset.prompt, chinese)
          const isCopied = copiedId === preset.id
          return (
            <div
              key={group.id}
              data-ontology-guide-card={group.id}
              className="flex min-w-0 flex-col gap-2 rounded-xl border border-border bg-card p-3 shadow-xs transition-colors hover:border-foreground/20"
            >
              <div className="flex items-start justify-between gap-2">
                <div className="flex min-w-0 items-center gap-2">
                  <span className="flex size-6 shrink-0 items-center justify-center rounded-md bg-muted/60 text-foreground">
                    <Icon size={13} aria-hidden />
                  </span>
                  <span className="truncate text-xs font-semibold text-foreground">
                    {pickGuideText(group.title, chinese)}
                  </span>
                </div>
                <div
                  role="group"
                  aria-label={pickGuideText(group.title, chinese)}
                  className="flex shrink-0 items-center gap-0.5 rounded-md border border-border bg-muted/40 p-0.5"
                >
                  {([0, 1] as const).map((idx) => (
                    <button
                      key={idx}
                      type="button"
                      aria-pressed={selectedIndex === idx}
                      onClick={() =>
                        setSelectedByGroup((current) => ({ ...current, [group.id]: idx }))
                      }
                      className={cn(
                        'rounded px-1.5 py-0.5 text-[10px] font-medium leading-none transition-colors',
                        selectedIndex === idx
                          ? 'bg-card text-foreground shadow-xs'
                          : 'text-muted-foreground hover:text-foreground'
                      )}
                    >
                      {idx + 1}
                    </button>
                  ))}
                </div>
              </div>
              <div className="min-w-0 space-y-1">
                <p className="truncate text-xs font-medium text-foreground">
                  {pickGuideText(preset.title, chinese)}
                </p>
                <p className="line-clamp-2 text-[11px] leading-relaxed text-muted-foreground">
                  {promptText}
                </p>
              </div>
              <div className="mt-auto flex items-center gap-1.5 pt-0.5">
                <button
                  type="button"
                  data-ontology-guide-insert={preset.id}
                  onClick={() => onInsertPrompt(promptText)}
                  className="inline-flex h-6 items-center gap-1 rounded-md border border-border bg-muted/40 px-2 text-[11px] font-medium text-foreground transition-colors hover:bg-accent focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
                >
                  <CornerDownLeft size={11} aria-hidden />
                  <span>{chinese ? '填入' : 'Insert'}</span>
                </button>
                <button
                  type="button"
                  data-ontology-guide-copy={preset.id}
                  onClick={() => void handleCopy(preset.id, promptText)}
                  className="inline-flex h-6 items-center gap-1 rounded-md border border-transparent px-2 text-[11px] font-medium text-muted-foreground transition-colors hover:bg-accent hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
                >
                  {isCopied ? <Check size={11} aria-hidden /> : <Copy size={11} aria-hidden />}
                  <span>
                    {isCopied
                      ? chinese
                        ? '已复制'
                        : 'Copied'
                      : chinese
                        ? '复制'
                        : 'Copy'}
                  </span>
                </button>
              </div>
            </div>
          )
        })}
      </div>
    </div>
  )
}

export function OntologyComposerPromptBar({
  onInsertPrompt,
  disabled = false
}: {
  onInsertPrompt: (prompt: string) => void
  disabled?: boolean
}): React.JSX.Element {
  const chinese = useIntlLocale().startsWith('zh')
  const [open, setOpen] = useState(false)
  const [copiedId, setCopiedId] = useState<string | null>(null)
  const containerRef = useRef<HTMLDivElement>(null)
  const copyTimerRef = useRef<number | null>(null)

  useEffect(() => {
    return () => {
      if (copyTimerRef.current !== null) {
        window.clearTimeout(copyTimerRef.current)
      }
    }
  }, [])

  useEffect(() => {
    if (!open) {
      return
    }
    const onPointerDown = (event: PointerEvent): void => {
      if (containerRef.current && !containerRef.current.contains(event.target as Node)) {
        setOpen(false)
      }
    }
    const onKeyDown = (event: KeyboardEvent): void => {
      if (event.key === 'Escape') {
        event.preventDefault()
        event.stopPropagation()
        setOpen(false)
      }
    }
    document.addEventListener('pointerdown', onPointerDown, true)
    document.addEventListener('keydown', onKeyDown, true)
    return () => {
      document.removeEventListener('pointerdown', onPointerDown, true)
      document.removeEventListener('keydown', onKeyDown, true)
    }
  }, [open])

  const handleCopy = async (id: string, text: string): Promise<void> => {
    const ok = await copyTextWithFallback(text)
    if (!ok) {
      return
    }
    setCopiedId(id)
    if (copyTimerRef.current !== null) {
      window.clearTimeout(copyTimerRef.current)
    }
    copyTimerRef.current = window.setTimeout(() => {
      setCopiedId((current) => (current === id ? null : current))
    }, 1800)
  }

  return (
    <div ref={containerRef} className="relative mb-1.5 flex items-center justify-between">
      <button
        type="button"
        data-ontology-composer-prompts-trigger=""
        disabled={disabled}
        aria-expanded={open}
        onClick={() => setOpen((current) => !current)}
        className={cn(
          'inline-flex h-6 items-center gap-1 rounded-md border border-border bg-card px-2 text-[11px] font-medium text-muted-foreground transition-colors hover:bg-accent hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring disabled:cursor-not-allowed disabled:opacity-50',
          open && 'bg-accent text-foreground'
        )}
      >
        <Network size={12} aria-hidden />
        <span>{chinese ? '动态本体提示' : 'Ontology Prompts'}</span>
        {open ? <ChevronDown size={12} aria-hidden /> : <ChevronUp size={12} aria-hidden />}
      </button>
      {open ? (
        <div
          role="region"
          aria-label={chinese ? '动态本体预设提示词' : 'Dynamic Ontology Preset Prompts'}
          data-ontology-composer-prompts-drawer=""
          className="scrollbar-sleek absolute right-0 bottom-full left-0 z-30 mb-1.5 max-h-[min(360px,52dvh)] space-y-3 overflow-y-auto rounded-xl border border-border bg-card p-3 shadow-lg"
        >
          <p className="text-[11px] leading-relaxed text-muted-foreground">
            {pickGuideText(ONTOLOGY_GUIDE_SUBTITLE, chinese)}
          </p>
          <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
            {ONTOLOGY_PROMPT_GROUPS.map((group) => {
              const Icon = GROUP_ICON[group.id]
              return (
                <div
                  key={group.id}
                  className="min-w-0 space-y-1.5 rounded-lg border border-border bg-muted/40 p-2.5"
                >
                  <div className="flex items-center gap-1.5 text-xs font-semibold text-foreground">
                    <Icon size={12} className="shrink-0 text-muted-foreground" aria-hidden />
                    <span className="truncate">{pickGuideText(group.title, chinese)}</span>
                  </div>
                  <div className="space-y-1.5">
                    {group.prompts.map((preset) => {
                      const promptText = pickGuideText(preset.prompt, chinese)
                      const isCopied = copiedId === preset.id
                      return (
                        <div
                          key={preset.id}
                          className="space-y-1 rounded-md border border-border bg-card p-2"
                        >
                          <p className="text-[11px] font-medium text-foreground">
                            {pickGuideText(preset.title, chinese)}
                          </p>
                          <p className="line-clamp-2 text-[10px] leading-relaxed text-muted-foreground">
                            {promptText}
                          </p>
                          <div className="flex items-center gap-1.5 pt-0.5">
                            <button
                              type="button"
                              data-ontology-drawer-insert={preset.id}
                              onClick={() => {
                                onInsertPrompt(promptText)
                                setOpen(false)
                              }}
                              className="inline-flex h-5 items-center gap-1 rounded border border-border bg-muted/40 px-1.5 text-[10px] font-medium text-foreground transition-colors hover:bg-accent"
                            >
                              <CornerDownLeft size={10} aria-hidden />
                              <span>{chinese ? '填入' : 'Insert'}</span>
                            </button>
                            <button
                              type="button"
                              data-ontology-drawer-copy={preset.id}
                              onClick={() => void handleCopy(preset.id, promptText)}
                              className="inline-flex h-5 items-center gap-1 rounded px-1.5 text-[10px] font-medium text-muted-foreground transition-colors hover:bg-accent hover:text-foreground"
                            >
                              {isCopied ? <Check size={10} aria-hidden /> : <Copy size={10} aria-hidden />}
                              <span>
                                {isCopied
                                  ? chinese
                                    ? '已复制'
                                    : 'Copied'
                                  : chinese
                                    ? '复制'
                                    : 'Copy'}
                              </span>
                            </button>
                          </div>
                        </div>
                      )
                    })}
                  </div>
                </div>
              )
            })}
          </div>
        </div>
      ) : null}
    </div>
  )
}
