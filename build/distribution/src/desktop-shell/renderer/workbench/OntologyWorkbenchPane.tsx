import { useCallback, useEffect, useState } from 'react'
import {
  Columns2,
  Database,
  GitBranch,
  Layers,
  PlayCircle,
  Send
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { useIntlLocale } from '@/i18n/use-translate'
import studioIcon from '../../../../../../resources/dyontop-studio.png'
import { useAppStore } from '@/store'
import {
  setOntologyWorkbenchRoute,
  useOntologyWorkbenchRoute,
  type OntologyWorkbenchModule,
  type OntologyWorkbenchTab
} from '../ontology-ui-bridge'
import {
  sendCapsuleToSideBySideAgent,
  type WorkbenchContextCapsule
} from '../context-bus/workbench-context-bus'
import { DataSourcesPanel } from '../sources/DataSourcesPanel'
import OntologyWorkspace, { type Request, type Result } from '../OntologyWorkspace'
import { ImportPanel, RuntimePanel } from '../OntologyTools'

const MODULE_TABS: readonly {
  id: OntologyWorkbenchModule
  en: string
  zh: string
  icon: React.ComponentType<{ size?: number; className?: string }>
}[] = [
  { id: 'sources', en: 'Data Sources', zh: '数据源管理', icon: Database },
  { id: 'pipeline', en: 'Pipeline & DataWindow', zh: '数据管道与数据窗口', icon: Layers },
  { id: 'ontology', en: 'Ontology & SPARQL', zh: '动态本体查看与编辑', icon: GitBranch },
  { id: 'actions', en: 'Actions & Functions', zh: '动作与本体函数', icon: PlayCircle }
]

async function requestForProject(
  projectId: string,
  operation: string,
  input?: Record<string, unknown>
): Promise<Result> {
  try {
    return await window.dyontop!.ontology(operation as never, { ...input, projectId })
  } catch (error) {
    return { ok: false, message: error instanceof Error ? error.message : String(error) }
  }
}

export function OntologyWorkbenchPane({
  projectId,
  worktreeId,
  groupId,
  tabLabel,
  isActive
}: {
  projectId: string
  worktreeId: string
  groupId: string
  tabLabel: string
  isActive: boolean
}): React.JSX.Element {
  const chinese = useIntlLocale().startsWith('zh')
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const route = useOntologyWorkbenchRoute(projectId)
  const projectName = useAppStore((state) => {
    const repo = state.repos.find((entry) => entry.id === projectId)
    if (repo?.displayName) return repo.displayName
    const group = state.projectGroups.find((entry) => entry.id === projectId)
    if (group?.name) return group.name
    const suffix = tabLabel.split(' · ')[0]?.trim()
    return suffix || projectId
  })

  const activeModule: OntologyWorkbenchModule = route?.module ?? 'sources'
  const innerTab: OntologyWorkbenchTab = route?.innerTab ?? 'graph'
  const [sourceCount, setSourceCount] = useState<number | null>(null)
  const [projectInfo, setProjectInfo] = useState<Result>()
  const [statusMessage, setStatusMessage] = useState('')
  const [agentBusy, setAgentBusy] = useState(false)

  const request = useCallback<Request>(
    (operation, input) => requestForProject(projectId, operation, input),
    [projectId]
  )

  useEffect(() => {
    if (!isActive || activeModule === 'ontology' || projectInfo?.ok || typeof window === 'undefined' || !window.dyontop) {
      return
    }
    let current = true
    void request('project-config').then((result) => {
      if (current && result.ok) setProjectInfo(result)
    })
    return () => {
      current = false
    }
  }, [activeModule, isActive, projectInfo?.ok, request])

  const sendCapsule = useCallback(
    async (capsule: WorkbenchContextCapsule, instruction: string): Promise<void> => {
      setAgentBusy(true)
      setStatusMessage('')
      try {
        const result = await sendCapsuleToSideBySideAgent({
          worktreeId,
          sourceGroupId: groupId,
          capsule,
          instruction
        })
        if (result.mode === 'copied-fallback') {
          setStatusMessage(
            t(
              'Context capsule copied to clipboard (open a chat tab to paste).',
              '上下文胶囊已复制到剪贴板（请在右侧或新建聊天中粘贴）。'
            )
          )
        } else if (result.mode === 'reused-split') {
          setStatusMessage(
            t(
              'Context capsule inserted into side-by-side Agent draft.',
              '已将上下文胶囊填入右侧协同副驾输入框（未自动发送）。'
            )
          )
        } else {
          setStatusMessage(
            t(
              'Opened side-by-side Agent pane with context capsule draft.',
              '已在右侧并排打开 AI 协同副驾并填入上下文胶囊草稿。'
            )
          )
        }
      } finally {
        setAgentBusy(false)
      }
    },
    [groupId, t, worktreeId]
  )

  const handleOpenSplitAgent = async (): Promise<void> => {
    await sendCapsule(
      {
        projectId,
        projectName,
        module: activeModule,
        kind: 'project',
        label: projectName,
        summary: {
          hasConfig: Boolean(projectInfo?.configured),
          hasLenses: Boolean(projectInfo?.config?.files?.lenses),
          sourceCount: sourceCount ?? undefined
        }
      },
      t(
        'Review the current project setup and propose the next high-value modeling or mapping step. Do not execute writes.',
        '请检视当前项目的本体与数据源状态，给出下一步建模或虚拟映射建议。请仅给出待审阅方案，勿执行写入。'
      )
    )
  }

  return (
    <section
      role="region"
      aria-label={`${projectName} · ${t('Dynamic ontology', '动态本体')}`}
      data-ontology-workbench-tab={projectId}
      className="flex h-full min-h-0 min-w-0 flex-1 flex-col overflow-hidden bg-background text-foreground"
    >
      <header className="flex flex-wrap items-center gap-3 border-b border-border bg-card/60 px-4 py-2.5">
        <div className="flex min-w-0 items-center gap-2">
          <img src={studioIcon} alt="" aria-hidden className="size-5 shrink-0" />
          <h2 className="truncate text-sm font-semibold">{projectName}</h2>
          <span className="hidden rounded border border-border bg-muted/50 px-1.5 py-0.5 font-mono text-[10px] text-muted-foreground sm:inline">
            dyontop.json{projectInfo?.config?.files?.lenses ? ' + lenses.json' : ''}
          </span>
        </div>

        <nav
          aria-label={t('Workbench modules', '工作台模块')}
          className="flex flex-wrap items-center gap-1"
        >
          {MODULE_TABS.map(({ id, en, zh, icon: Icon }) => {
            const active = activeModule === id
            return (
              <button
                key={id}
                type="button"
                data-workbench-module={id}
                aria-pressed={active}
                onClick={() => setOntologyWorkbenchRoute(projectId, { module: id })}
                className={`inline-flex items-center gap-1.5 rounded-md border px-2.5 py-1.5 text-xs font-medium transition-colors ${
                  active
                    ? 'border-primary/60 bg-primary/10 text-foreground'
                    : 'border-transparent text-muted-foreground hover:bg-accent hover:text-foreground'
                }`}
              >
                <Icon size={13} aria-hidden />
                <span>{t(en, zh)}</span>
                {id === 'sources' && sourceCount !== null ? (
                  <span className="rounded bg-muted px-1 text-[10px] tabular-nums text-muted-foreground">
                    {sourceCount}
                  </span>
                ) : null}
              </button>
            )
          })}
        </nav>

        <div className="ml-auto flex shrink-0 items-center gap-2">
          <Button
            type="button"
            size="sm"
            variant="outline"
            className="shrink-0 whitespace-nowrap"
            data-workbench-split-agent=""
            disabled={agentBusy}
            onClick={() => void handleOpenSplitAgent()}
          >
            <Columns2 size={14} />
            {t('Split with AI Agent', '并排打开 AI 协同副驾')}
          </Button>
        </div>
      </header>
      {statusMessage ? (
        <div
          role="status"
          data-workbench-capsule-status=""
          className="border-b border-border bg-muted/40 px-4 py-1.5 text-[11px] text-muted-foreground"
        >
          {statusMessage}
        </div>
      ) : null}

      <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
        {activeModule === 'sources' ? (
          <DataSourcesPanel
            projectId={projectId}
            projectName={projectName}
            request={request}
            chinese={chinese}
            onSendCapsule={sendCapsule}
            onCountChanged={setSourceCount}
          />
        ) : null}

        {activeModule === 'pipeline' ? (
          <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-4">
            <div className="mx-auto max-w-3xl space-y-4">
              <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border bg-card p-4">
                <div className="space-y-1">
                  <h3 className="text-sm font-semibold">
                    {t('Ontop Lenses & Multi-Source Pipeline', 'Ontop Lenses 与多源接入管道')}
                  </h3>
                  <p className="text-xs text-muted-foreground">
                    {projectInfo?.config?.files?.lenses
                      ? t(
                          `Configured virtual views: ${projectInfo.config.files.lenses}`,
                          `当前已配置虚拟视图定义：${projectInfo.config.files.lenses}`
                        )
                      : t(
                          'No lenses.json configured yet. Add a Lenses path in Project configuration to compose virtual SQL views.',
                          '尚未配置 lenses.json。可在「动态本体查看与编辑 → 项目配置」中指定 Lenses 视图文件路径。'
                        )}
                  </p>
                </div>
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  onClick={() =>
                    void sendCapsule(
                      {
                        projectId,
                        projectName,
                        module: 'pipeline',
                        kind: 'project',
                        label: projectName,
                        summary: {
                          lensesFile: projectInfo?.config?.files?.lenses ?? null,
                          sourceCount: sourceCount ?? undefined
                        }
                      },
                      t(
                        'Scan available data sources in this workspace and propose a virtual ingestion pipeline combining Ontop Lenses and R2RML read mappings.',
                        '请扫描当前项目可用的多源资料，规划融合 Ontop Lenses 与 R2RML 读映射的数据接入管道方案。'
                      )
                    )
                  }
                >
                  <Send size={13} />
                  {t('Ask Agent to Plan Pipeline', '让 Agent 扫描多源资料规划接入管道')}
                </Button>
              </div>
              <ImportPanel
                request={request}
                chinese={chinese}
                onImported={(res) => {
                  setProjectInfo(res)
                  setOntologyWorkbenchRoute(projectId, { module: 'ontology', innerTab: 'graph' })
                }}
              />
            </div>
          </div>
        ) : null}

        {activeModule === 'ontology' ? (
          <OntologyWorkspace
            key={projectId}
            projectId={projectId}
            chinese={chinese}
            initialTab={innerTab === 'import' || innerTab === 'runtime' ? 'graph' : innerTab}
            openSeq={route?.seq}
            embedded
            onProjectLoaded={setProjectInfo}
          />
        ) : null}

        {activeModule === 'actions' ? (
          <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-4">
            <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border bg-card px-4 py-3">
              <div className="space-y-0.5">
                <h3 className="text-sm font-semibold">
                  {t('Published Actions & Runtime Services', '已发布动作与运行时服务')}
                </h3>
                <p className="text-xs text-muted-foreground">
                  {t(
                    'All business writes execute through audited preflight and explicit user confirmation.',
                    '所有业务写操作均须通过独立预检与人工确认后，在事务内执行并记录审计回执。'
                  )}
                </p>
              </div>
              <Button
                type="button"
                size="sm"
                variant="outline"
                onClick={() =>
                  void sendCapsule(
                    {
                      projectId,
                      projectName,
                      module: 'actions',
                      kind: 'action',
                      label: projectName,
                      summary: { actionEndpoint: projectInfo?.config?.actionEndpoint ?? null }
                    },
                    t(
                      'Suggest safe preflight test parameters for published Actions in this workspace without applying any writes.',
                      '请为当前项目已发布的动作生成安全的预检测试参数建议，不要执行任何写操作。'
                    )
                  )
                }
              >
                <Send size={13} />
                {t('Ask Agent for Preflight Params', '让 Agent 生成动作预检测试参数')}
              </Button>
            </div>
            <RuntimePanel
              request={request}
              chinese={chinese}
              onConfigure={() =>
                setOntologyWorkbenchRoute(projectId, { module: 'ontology', innerTab: 'config' })
              }
              onConnectionChange={() => {}}
            />
          </div>
        ) : null}
      </div>
    </section>
  )
}
