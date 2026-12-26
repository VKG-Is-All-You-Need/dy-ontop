import { useCallback, useEffect, useRef, useState } from 'react'
import {
  Check,
  Copy,
  CornerDownLeft,
  Database,
  FileText,
  FolderOpen,
  Layers,
  Network,
  RefreshCw,
  ShieldCheck
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { useIntlLocale } from '@/i18n/use-translate'
import {
  ONTOLOGY_GUIDE_GOVERNANCE_NOTE,
  ONTOLOGY_PROMPT_GROUPS,
  pickGuideText,
  type OntologyPromptGroupId
} from './ontology-guide-catalog'
import {
  copyTextWithFallback,
  insertPromptIntoActiveWorkspaceChat,
  openOntologyWorkbench,
  useActiveOntologyProject,
  useOntologyModalState,
  type OntologyWorkbenchTab
} from './ontology-ui-bridge'
import type { ProjectFileRole, ProjectOverview, Result } from './OntologyWorkspace'

const GROUP_ICON: Record<OntologyPromptGroupId, React.ComponentType<{ size?: number; className?: string }>> = {
  inspection: Layers,
  sparql: Database,
  ingestion: FileText,
  evolution: ShieldCheck
}

const ROLE_META: readonly { role: ProjectFileRole; zh: string; en: string }[] = [
  { role: 'ontology', zh: '本体', en: 'Ontology' },
  { role: 'mappings', zh: '映射', en: 'Mappings' },
  { role: 'queries', zh: '查询', en: 'Queries' },
  { role: 'archives', zh: '工作区包', en: 'Archives' },
  { role: 'configs', zh: '配置', en: 'Configs' },
  { role: 'documents', zh: '文档', en: 'Documents' }
]

const QUICK_TABS: readonly { tab: OntologyWorkbenchTab; zh: string; en: string }[] = [
  { tab: 'graph', zh: '图谱', en: 'Graph' },
  { tab: 'import', zh: '导入', en: 'Import' },
  { tab: 'query', zh: 'SPARQL', en: 'SPARQL' },
  { tab: 'runtime', zh: '服务', en: 'Services' }
]

type FeedbackState = {
  id: string
  kind: 'copied' | 'inserted' | 'copied-fallback' | 'failed'
}

export default function OntologySidebarPanel({
  isVisible = true
}: {
  isVisible?: boolean
}): React.JSX.Element {
  const chinese = useIntlLocale().startsWith('zh')
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const activeProject = useActiveOntologyProject(isVisible)
  const modalState = useOntologyModalState()
  const [overview, setOverview] = useState<ProjectOverview | null>(null)
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState('')
  const [refreshTick, setRefreshTick] = useState(0)
  const [feedback, setFeedback] = useState<FeedbackState | null>(null)
  const feedbackTimerRef = useRef<number | null>(null)
  const requestSeqRef = useRef(0)

  const projectId = activeProject?.projectId ?? null
  const projectName = activeProject?.projectName ?? ''

  useEffect(() => {
    return () => {
      if (feedbackTimerRef.current !== null) {
        window.clearTimeout(feedbackTimerRef.current)
      }
    }
  }, [])

  const showFeedback = useCallback((next: FeedbackState): void => {
    setFeedback(next)
    if (feedbackTimerRef.current !== null) {
      window.clearTimeout(feedbackTimerRef.current)
    }
    feedbackTimerRef.current = window.setTimeout(() => {
      setFeedback((current) => (current?.id === next.id && current.kind === next.kind ? null : current))
    }, 2600)
  }, [])

  useEffect(() => {
    if (!isVisible || !projectId || typeof window === 'undefined' || !window.dyontop) {
      return
    }
    const seq = ++requestSeqRef.current
    setLoading(true)
    setError('')
    void window.dyontop
      .ontology('list-project-files', { projectId })
      .then((result: Result) => {
        if (requestSeqRef.current !== seq) {
          return
        }
        if (result.ok) {
          setOverview(result.overview ?? null)
        } else {
          setOverview(null)
          setError(result.message ?? t('Could not read project files.', '无法读取项目文件概览。'))
        }
      })
      .catch((err: unknown) => {
        if (requestSeqRef.current !== seq) {
          return
        }
        setOverview(null)
        setError(err instanceof Error ? err.message : String(err))
      })
      .finally(() => {
        if (requestSeqRef.current === seq) {
          setLoading(false)
        }
      })
  }, [isVisible, projectId, refreshTick, modalState.closeSeq])

  const handleCopy = async (id: string, prompt: string): Promise<void> => {
    const ok = await copyTextWithFallback(prompt)
    showFeedback({ id, kind: ok ? 'copied' : 'failed' })
  }

  const handleInsert = async (id: string, prompt: string): Promise<void> => {
    const result = await insertPromptIntoActiveWorkspaceChat(prompt)
    showFeedback({ id, kind: result })
  }

  const totalMatches = overview
    ? ROLE_META.reduce((sum, item) => sum + (overview.counts[item.role] ?? 0), 0)
    : 0

  return (
    <div
      data-ontology-sidebar-panel=""
      className="scrollbar-sleek flex min-h-0 flex-1 flex-col overflow-y-auto text-foreground"
    >
      <section className="space-y-2.5 border-b border-border p-3">
        {activeProject ? (
          <>
            <div className="flex items-center justify-between gap-2">
              <div className="flex min-w-0 items-center gap-1.5">
                <Network size={14} className="shrink-0 text-muted-foreground" aria-hidden />
                <h2 className="truncate text-xs font-semibold text-foreground" title={projectName}>
                  {projectName}
                </h2>
              </div>
              <Button
                type="button"
                variant="ghost"
                size="icon"
                className="size-6 shrink-0"
                disabled={loading}
                aria-label={t('Refresh overview', '刷新概览')}
                title={t('Refresh overview', '刷新概览')}
                onClick={() => setRefreshTick((tick) => tick + 1)}
              >
                <RefreshCw size={12} className={loading ? 'animate-spin' : undefined} aria-hidden />
              </Button>
            </div>

            <Button
              type="button"
              size="sm"
              className="w-full justify-center gap-1.5 text-xs"
              onClick={() =>
                openOntologyWorkbench({ projectId: activeProject.projectId, projectName })
              }
            >
              <Network size={13} aria-hidden />
              <span>{t('Open Dynamic Ontology Workbench', '打开动态本体工作台')}</span>
            </Button>

            <div className="grid grid-cols-4 gap-1">
              {QUICK_TABS.map(({ tab, zh, en }) => (
                <button
                  key={tab}
                  type="button"
                  data-ontology-quick-tab={tab}
                  onClick={() =>
                    openOntologyWorkbench({
                      projectId: activeProject.projectId,
                      projectName,
                      initialTab: tab
                    })
                  }
                  className="truncate rounded-md border border-border bg-muted/40 px-1.5 py-1 text-[11px] font-medium text-foreground transition-colors hover:bg-accent focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
                >
                  {t(en, zh)}
                </button>
              ))}
            </div>

            <div
              data-ontology-sidebar-overview=""
              className="space-y-2 rounded-lg border border-border bg-card p-2.5"
            >
              {error ? (
                <p role="alert" className="break-words text-[11px] text-destructive">
                  {error}
                </p>
              ) : null}

              {overview ? (
                <>
                  <div className="space-y-1 border-b border-border pb-2 text-[11px]">
                    <div className="flex items-center justify-between gap-2">
                      <span className="text-muted-foreground">dyontop.json</span>
                      <span className="truncate font-medium text-foreground">
                        {overview.manifest.exists
                          ? overview.manifest.valid
                            ? t('Configured', '已配置')
                            : t('Invalid JSON', '格式异常')
                          : t('Not configured', '未配置')}
                      </span>
                    </div>
                    {overview.manifest.valid && overview.manifest.workspace ? (
                      <div className="flex items-center justify-between gap-2">
                        <span className="shrink-0 text-muted-foreground">
                          {t('Workspace', '工作区')}
                        </span>
                        <span
                          className="truncate font-mono text-foreground"
                          title={overview.manifest.workspace}
                        >
                          {overview.manifest.workspace}
                        </span>
                      </div>
                    ) : null}
                    {overview.manifest.valid && overview.manifest.queryFile ? (
                      <div className="flex items-center justify-between gap-2">
                        <span className="shrink-0 text-muted-foreground">
                          {t('Query', '查询')}
                        </span>
                        <span
                          className="truncate font-mono text-foreground"
                          title={overview.manifest.queryFile}
                        >
                          {overview.manifest.queryFile}
                        </span>
                      </div>
                    ) : null}
                    {(overview.services.sparqlRunning || overview.services.actionRunning) ? (
                      <div className="flex flex-wrap gap-1 pt-0.5">
                        {overview.services.sparqlRunning ? (
                          <span className="rounded bg-muted/60 px-1.5 py-0.5 text-[10px] font-medium text-foreground">
                            {t('SPARQL running', 'SPARQL 运行中')}
                          </span>
                        ) : null}
                        {overview.services.actionRunning ? (
                          <span className="rounded bg-muted/60 px-1.5 py-0.5 text-[10px] font-medium text-foreground">
                            {t('Action running', 'Action 运行中')}
                          </span>
                        ) : null}
                      </div>
                    ) : null}
                  </div>

                  <div className="grid grid-cols-3 gap-1.5">
                    {ROLE_META.map(({ role, zh, en }) => (
                      <div
                        key={role}
                        className="min-w-0 rounded-md border border-border bg-muted/40 px-2 py-1"
                      >
                        <div className="truncate text-[10px] text-muted-foreground">
                          {t(en, zh)}
                        </div>
                        <div className="text-xs font-semibold tabular-nums text-foreground">
                          {overview.counts[role] ?? 0}
                        </div>
                      </div>
                    ))}
                  </div>

                  {totalMatches > 0 ? (
                    <div className="space-y-1.5 pt-0.5">
                      {ROLE_META.map(({ role, zh, en }) => {
                        const rawItems = overview.filesByRole[role] ?? []
                        if (rawItems.length === 0) {
                          return null
                        }
                        const normalized = rawItems
                          .map((file) => file.trim().replace(/\\/g, '/').replace(/^\.\//, ''))
                          .filter(Boolean)
                        const uniqueItems = Array.from(new Set(normalized))
                        const duplicateDelta = rawItems.length - uniqueItems.length
                        const effectiveTotal = Math.max(
                          uniqueItems.length,
                          (overview.counts[role] ?? uniqueItems.length) - duplicateDelta
                        )
                        const preview = uniqueItems.slice(0, 4)
                        const remaining = Math.max(0, effectiveTotal - preview.length)
                        return (
                          <div key={role} data-ontology-role-group={role} className="space-y-1">
                            <p className="text-[10px] font-medium text-muted-foreground">
                              {t(en, zh)}
                            </p>
                            <div className="flex flex-wrap gap-1">
                              {preview.map((file) => (
                                <span
                                  key={file}
                                  data-ontology-file-chip={file}
                                  title={file}
                                  className="max-w-full truncate rounded border border-border bg-muted/40 px-1.5 py-0.5 font-mono text-[10px] text-foreground"
                                >
                                  {file}
                                </span>
                              ))}
                              {remaining > 0 ? (
                                <span className="rounded px-1 py-0.5 text-[10px] text-muted-foreground">
                                  +{remaining}
                                </span>
                              ) : null}
                            </div>
                          </div>
                        )
                      })}
                    </div>
                  ) : (
                    <p className="text-[11px] text-muted-foreground">
                      {t(
                        'No ontology or mapping files detected yet.',
                        '当前目录暂未检出本体或映射文件。'
                      )}
                    </p>
                  )}
                </>
              ) : loading ? (
                <p role="status" className="text-[11px] text-muted-foreground">
                  {t('Scanning project files…', '正在扫描项目文件…')}
                </p>
              ) : null}
            </div>
          </>
        ) : (
          <div className="space-y-1.5 rounded-lg border border-border bg-muted/40 p-3">
            <div className="flex items-center gap-1.5 text-xs font-medium text-foreground">
              <FolderOpen size={13} className="shrink-0 text-muted-foreground" aria-hidden />
              <span>{t('No project selected', '未选中本地项目')}</span>
            </div>
            <p className="text-[11px] leading-relaxed text-muted-foreground">
              {t(
                'Select or add a project on this host to inspect its ontology files and open the workbench.',
                '请在左侧选择或添加当前主机上的项目，以检视本体文件概览并打开工作台。'
              )}
            </p>
          </div>
        )}
      </section>

      <section className="space-y-2.5 p-3">
        <h3 className="text-[11px] font-semibold uppercase tracking-wide text-muted-foreground">
          {t('Workflow Preset Prompts', '协同工作流预设提示词')}
        </h3>
        {ONTOLOGY_PROMPT_GROUPS.map((group) => {
          const Icon = GROUP_ICON[group.id]
          return (
            <div
              key={group.id}
              data-ontology-sidebar-group={group.id}
              className="space-y-2 rounded-lg border border-border bg-card p-2.5"
            >
              <div className="space-y-0.5">
                <div className="flex items-center gap-1.5 text-xs font-semibold text-foreground">
                  <Icon size={13} className="shrink-0 text-muted-foreground" aria-hidden />
                  <span className="min-w-0 truncate">{pickGuideText(group.title, chinese)}</span>
                </div>
                <p className="text-[11px] leading-relaxed text-muted-foreground">
                  {pickGuideText(group.description, chinese)}
                </p>
              </div>
              <div className="space-y-1.5">
                {group.prompts.map((preset) => {
                  const promptText = pickGuideText(preset.prompt, chinese)
                  const activeFeedback = feedback?.id === preset.id ? feedback.kind : null
                  return (
                    <div
                      key={preset.id}
                      className="space-y-1.5 rounded-md border border-border bg-muted/40 p-2"
                    >
                      <p className="text-[11px] font-medium text-foreground">
                        {pickGuideText(preset.title, chinese)}
                      </p>
                      <p className="line-clamp-3 text-[11px] leading-relaxed text-muted-foreground">
                        {promptText}
                      </p>
                      <div className="flex flex-wrap items-center gap-1.5">
                        <button
                          type="button"
                          data-ontology-sidebar-insert={preset.id}
                          onClick={() => void handleInsert(preset.id, promptText)}
                          className="inline-flex h-6 items-center gap-1 rounded-md border border-border bg-card px-2 text-[11px] font-medium text-foreground transition-colors hover:bg-accent focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
                        >
                          <CornerDownLeft size={11} aria-hidden />
                          <span>{t('Insert into chat', '填入聊天')}</span>
                        </button>
                        <button
                          type="button"
                          data-ontology-sidebar-copy={preset.id}
                          onClick={() => void handleCopy(preset.id, promptText)}
                          className="inline-flex h-6 items-center gap-1 rounded-md border border-transparent px-2 text-[11px] font-medium text-muted-foreground transition-colors hover:bg-accent hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
                        >
                          {activeFeedback === 'copied' ? (
                            <Check size={11} aria-hidden />
                          ) : (
                            <Copy size={11} aria-hidden />
                          )}
                          <span>{t('Copy', '复制')}</span>
                        </button>
                      </div>
                      {activeFeedback ? (
                        <p
                          role="status"
                          data-ontology-sidebar-feedback={activeFeedback}
                          className="text-[10px] leading-snug text-muted-foreground"
                        >
                          {activeFeedback === 'inserted'
                            ? t('Inserted into chat', '已填入当前聊天输入框')
                            : activeFeedback === 'copied-fallback'
                              ? t(
                                  'Copied (paste into a terminal or new chat)',
                                  '已复制（可粘贴至终端或新建聊天）'
                                )
                              : activeFeedback === 'copied'
                                ? t('Copied', '已复制')
                                : t('Copy failed', '复制失败')}
                        </p>
                      ) : null}
                    </div>
                  )
                })}
              </div>
            </div>
          )
        })}
      </section>

      <section className="p-3 pt-0">
        <p className="rounded-lg border border-border bg-muted/40 p-2.5 text-[11px] leading-relaxed text-muted-foreground">
          {pickGuideText(ONTOLOGY_GUIDE_GOVERNANCE_NOTE, chinese)}
        </p>
      </section>
    </div>
  )
}
