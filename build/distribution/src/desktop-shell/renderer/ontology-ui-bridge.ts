import { useSyncExternalStore } from 'react'
import { useAppStore } from '@/store'
import { useShallow } from '@/store/shallow'
import { selectRepoByIdForActiveWorkspace } from '@/store/repos/active-workspace-repository'
import { selectFolderWorkspaces } from '@/store/workspaces/catalog/workspace-record-fields'
import { isWebClientLocation } from '@/app-shell/platform/web-client-location'
import { getActiveWebEnvironmentOrNull } from '@/web/runtime/client/web-active-environment-ref'
import { selectRightSidebarOwnerWorktreeId } from '@/lib/workspace/creation/worktree-creation-surface'
import { activateStructuredAgentSessionTab } from '@/lib/agent-session/structured-agent-session-tab-activation'
import { activateTabAndFocusPane } from '@/lib/workspace/tabs/activate-tab-and-focus-pane'
import { activateTerminalTabOnOwner } from '@/lib/workspace/tabs/terminal-tab-owner-activation'
import { openContentTabThroughLayoutOwner } from '@/runtime/workspace-layout/intents/layout-owner-content-tab-open'
import type { NativeChatComposerHandle } from '@/components/native-chat/composer/native-chat-composer-types'
import { requestNativeChatComposerFocus } from '@/components/native-chat/composer/focus/native-chat-composer-focus-intent'
import { structuredAgentSessionDraftScopeKey } from '@/components/native-chat/drafts/native-chat-draft-scope'
import { appendQuoteToChatDraft } from '@/components/native-chat/drafts/native-chat-selection-quote-draft'
import { glowNativeChatComposer } from '@/components/native-chat/native-chat-composer-glow'
import { isStructuredTab } from '../../../../shared/agent-session/view/structured-agent-session-tab'
import {
  isRepoOnCatalogHost,
  toRuntimeExecutionHostId
} from '../../../../shared/execution-host/execution-host'
import {
  folderWorkspaceToWorktree,
  projectGroupIdFromRepoId
} from '../../../../shared/folder-workspaces/folder-workspace-worktree'
import { createNonSecureContextUuid as createBrowserUuid } from '../../../../shared/identifiers/non-secure-context-uuid'
import {
  isTerminalLeafId,
  makePaneKey
} from '../../../../shared/workspace-layout/stable-pane-id'
import type { Tab } from '../../../../shared/workspace-layout/tab-groups/tab-types'

export type OntologyWorkbenchTab = 'graph' | 'modeler' | 'import' | 'query' | 'runtime' | 'config'
export type OntologyWorkbenchModule = 'sources' | 'pipeline' | 'ontology' | 'actions'

export const ONTOLOGY_WORKBENCH_ENTITY_PREFIX = 'dyontop-workbench:'

export function ontologyWorkbenchEntityId(projectId: string): string {
  return `${ONTOLOGY_WORKBENCH_ENTITY_PREFIX}${projectId}`
}

export function projectIdFromWorkbenchEntityId(entityId: string): string | null {
  if (!entityId.startsWith(ONTOLOGY_WORKBENCH_ENTITY_PREFIX)) {
    return null
  }
  const value = entityId.slice(ONTOLOGY_WORKBENCH_ENTITY_PREFIX.length).trim()
  return value || null
}

export type OntologyWorkbenchRoute = {
  module: OntologyWorkbenchModule
  innerTab: OntologyWorkbenchTab
  seq: number
}

const routeByProject = new Map<string, OntologyWorkbenchRoute>()
const routeListeners = new Set<() => void>()
let routeSeq = 0

function emitRouteChange(): void {
  for (const listener of routeListeners) {
    listener()
  }
}

export function mapLegacyTabToModule(tab: OntologyWorkbenchTab | null | undefined): {
  module: OntologyWorkbenchModule
  innerTab: OntologyWorkbenchTab
} {
  if (tab === 'import') {
    return { module: 'pipeline', innerTab: 'import' }
  }
  if (tab === 'runtime') {
    return { module: 'actions', innerTab: 'runtime' }
  }
  if (tab === 'modeler') {
    return { module: 'ontology', innerTab: 'modeler' }
  }
  if (tab === 'query') {
    return { module: 'ontology', innerTab: 'query' }
  }
  if (tab === 'config') {
    return { module: 'ontology', innerTab: 'config' }
  }
  if (tab === 'graph') {
    return { module: 'ontology', innerTab: 'graph' }
  }
  return { module: 'sources', innerTab: 'graph' }
}

export function setOntologyWorkbenchRoute(
  projectId: string,
  next: { module?: OntologyWorkbenchModule; innerTab?: OntologyWorkbenchTab }
): void {
  const prev = routeByProject.get(projectId)
  const module = next.module ?? prev?.module ?? 'sources'
  const innerTab = next.innerTab ?? prev?.innerTab ?? 'graph'
  routeByProject.set(projectId, { module, innerTab, seq: ++routeSeq })
  emitRouteChange()
}

export function useOntologyWorkbenchRoute(projectId: string): OntologyWorkbenchRoute | undefined {
  return useSyncExternalStore(
    (listener) => {
      routeListeners.add(listener)
      return () => {
        routeListeners.delete(listener)
      }
    },
    () => routeByProject.get(projectId),
    () => routeByProject.get(projectId)
  )
}

export type OntologyModalState = {
  open: boolean
  projectId: string | null
  projectName: string
  initialTab: OntologyWorkbenchTab | null
  openSeq: number
  closeSeq: number
}

const initialModalState: OntologyModalState = {
  open: false,
  projectId: null,
  projectName: '',
  initialTab: null,
  openSeq: 0,
  closeSeq: 0
}

let modalState: OntologyModalState = initialModalState
const modalListeners = new Set<() => void>()

function emitModalState(): void {
  for (const listener of modalListeners) {
    listener()
  }
}

function subscribeModalState(listener: () => void): () => void {
  modalListeners.add(listener)
  return () => {
    modalListeners.delete(listener)
  }
}

function getModalStateSnapshot(): OntologyModalState {
  return modalState
}

export function openOntologyModal(args: {
  projectId: string
  projectName: string
  initialTab?: OntologyWorkbenchTab
}): void {
  modalState = {
    open: true,
    projectId: args.projectId,
    projectName: args.projectName,
    initialTab: args.initialTab ?? null,
    openSeq: modalState.openSeq + 1,
    closeSeq: modalState.closeSeq
  }
  emitModalState()
}

export function closeOntologyModal(): void {
  if (!modalState.open) {
    return
  }
  modalState = {
    ...modalState,
    open: false,
    initialTab: null,
    closeSeq: modalState.closeSeq + 1
  }
  emitModalState()
}

export function useOntologyModalState(): OntologyModalState {
  return useSyncExternalStore(subscribeModalState, getModalStateSnapshot, getModalStateSnapshot)
}

function resolveWorkbenchWorktreeId(
  state: ReturnType<typeof useAppStore.getState>,
  projectId: string
): string | null {
  const candidates = [
    ...(state.allWorktrees?.() ?? []),
    ...(selectFolderWorkspaces(state) ?? []).map(folderWorkspaceToWorktree)
  ]
  const activeId = selectRightSidebarOwnerWorktreeId(state) ?? state.activeWorktreeId
  const matching = candidates.filter(
    (wt) => wt.repoId === projectId || projectGroupIdFromRepoId(wt.repoId) === projectId
  )
  const activeMatch = activeId ? matching.find((wt) => wt.id === activeId) : undefined
  if (activeMatch) {
    return activeMatch.id
  }
  if (matching.length > 0) {
    return matching[0].id
  }
  return activeId ?? null
}

function findExistingWorkbenchTab(
  state: ReturnType<typeof useAppStore.getState>,
  worktreeId: string,
  entityId: string
): Tab | null {
  const tabs = state.unifiedTabsByWorktree[worktreeId] ?? []
  return (
    tabs.find((tab) => tab.contentType === 'ontology-workbench' && tab.entityId === entityId) ??
    null
  )
}

function surfaceWorkbenchTab(worktreeId: string, tabId: string): void {
  const store = useAppStore.getState()
  store.activateTab(tabId, { worktreeId })
  store.setActiveTab(tabId)
  store.setActiveTabType('ontology-workbench', worktreeId)
  const groupId = store.getTab(tabId)?.groupId
  if (groupId) {
    store.focusGroup(worktreeId, groupId)
  }
}

export function openOntologyWorkbench(args: {
  projectId: string
  projectName: string
  initialTab?: OntologyWorkbenchTab
  module?: OntologyWorkbenchModule
}): void {
  if (typeof window === 'undefined' || !window.dyontop) {
    return
  }
  const route =
    args.module !== undefined
      ? { module: args.module, innerTab: args.initialTab ?? 'graph' }
      : args.initialTab
        ? mapLegacyTabToModule(args.initialTab)
        : { module: 'sources' as const, innerTab: 'graph' as const }
  setOntologyWorkbenchRoute(args.projectId, route)

  const state = useAppStore.getState()
  const worktreeId = resolveWorkbenchWorktreeId(state, args.projectId)
  if (!worktreeId) {
    openOntologyModal(args)
    return
  }
  if (state.activeWorktreeId !== worktreeId) {
    const wt = state.getKnownWorktreeById(worktreeId)
    state.setActiveWorktree(worktreeId, wt?.hostId)
  }

  const nextState = useAppStore.getState()
  const entityId = ontologyWorkbenchEntityId(args.projectId)
  const existing = findExistingWorkbenchTab(nextState, worktreeId, entityId)
  if (existing) {
    surfaceWorkbenchTab(worktreeId, existing.id)
    return
  }

  const groupId =
    nextState.activeGroupIdByWorktree[worktreeId] ??
    nextState.groupsByWorktree[worktreeId]?.[0]?.id ??
    nextState.ensureWorktreeRootGroup(worktreeId)
  if (!groupId) {
    openOntologyModal(args)
    return
  }

  const chinese =
    typeof document !== 'undefined' && document.documentElement.lang.toLowerCase().startsWith('zh')
  const label = `${args.projectName} · ${chinese ? '动态本体' : 'Dynamic ontology'}`
  const tabId = createBrowserUuid()

  const drawHere = (proposedId = tabId): string | null => {
    const store = useAppStore.getState()
    const created = findExistingWorkbenchTab(store, worktreeId, entityId)
    if (created) {
      surfaceWorkbenchTab(worktreeId, created.id)
      return created.id
    }
    const wt = store.getKnownWorktreeById(worktreeId)
    store.createUnifiedTab(worktreeId, 'ontology-workbench', {
      id: proposedId,
      entityId,
      label,
      targetGroupId: groupId,
      activate: true,
      ...(wt?.hostId ? { executionHostId: wt.hostId } : {})
    })
    surfaceWorkbenchTab(worktreeId, proposedId)
    return proposedId
  }

  const sent = openContentTabThroughLayoutOwner(nextState, {
    worktreeId,
    entityId,
    command: {
      type: 'openOntologyWorkbenchTab',
      tabId,
      entityId,
      groupId,
      createdAt: Date.now()
    },
    facts: { label },
    shown: (shownId) => {
      surfaceWorkbenchTab(worktreeId, shownId)
    },
    drawHere: () => drawHere(tabId)
  })
  if (!sent) {
    drawHere(tabId)
  }
}

export type HostScopedProject = {
  id: string
  connectionId?: string | null
  executionHostId?: string | null
}

export function isLocalOrActiveWebProjectHost(
  project: Pick<HostScopedProject, 'connectionId' | 'executionHostId'> | null | undefined
): boolean {
  if (!project) {
    return false
  }
  if (isRepoOnCatalogHost(project)) {
    return true
  }
  if (!isWebClientLocation()) {
    return false
  }
  const activeWebEnv = getActiveWebEnvironmentOrNull()
  return (
    activeWebEnv !== null &&
    project.executionHostId === toRuntimeExecutionHostId(activeWebEnv.id)
  )
}

export function resolveLocalOrActiveWebProject<T extends HostScopedProject>(
  project: T | null | undefined
): T | undefined {
  if (typeof window === 'undefined' || !window.dyontop) {
    return undefined
  }
  return project && isLocalOrActiveWebProjectHost(project) ? project : undefined
}

export type ActiveOntologyProject = {
  projectId: string
  projectName: string
}

export function useActiveOntologyProject(enabled: boolean): ActiveOntologyProject | null {
  return useAppStore(
    useShallow((state) => {
      if (!enabled || typeof window === 'undefined' || !window.dyontop) {
        return null
      }
      const ownerWorktreeId = selectRightSidebarOwnerWorktreeId(state) ?? state.activeWorktreeId
      const worktree = ownerWorktreeId ? state.getKnownWorktreeById(ownerWorktreeId) : undefined
      const repoId = worktree?.repoId ?? state.activeRepoId
      const repo = repoId
        ? selectRepoByIdForActiveWorkspace(
            {
              repos: state.repos,
              activeRepoId: state.activeRepoId,
              activeWorkspaceExecutionHostId: state.activeWorkspaceExecutionHostId
            },
            repoId
          )
        : undefined
      const allowedRepo = resolveLocalOrActiveWebProject(repo)
      if (allowedRepo) {
        return { projectId: allowedRepo.id, projectName: allowedRepo.displayName }
      }
      const groupId = projectGroupIdFromRepoId(repoId)
      const group = groupId
        ? state.projectGroups.find((candidate) => candidate.id === groupId)
        : undefined
      if (group && group.parentPath) {
        const allowedGroup = resolveLocalOrActiveWebProject(group)
        if (allowedGroup) {
          return { projectId: allowedGroup.id, projectName: allowedGroup.name }
        }
      }
      return null
    })
  )
}

export async function copyTextWithFallback(text: string): Promise<boolean> {
  if (typeof window === 'undefined' || typeof document === 'undefined') {
    return false
  }
  if (window.isSecureContext && navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text)
      return true
    } catch {
      // Fall through to legacy textarea copy below when clipboard API is rejected.
    }
  }
  const previousActive =
    document.activeElement instanceof HTMLElement ? document.activeElement : null
  const textarea = document.createElement('textarea')
  textarea.value = text
  textarea.setAttribute('readonly', '')
  textarea.style.position = 'fixed'
  textarea.style.top = '0'
  textarea.style.left = '-9999px'
  textarea.style.opacity = '0'
  textarea.style.pointerEvents = 'none'
  document.body.appendChild(textarea)
  try {
    textarea.focus({ preventScroll: true })
    textarea.select()
    textarea.setSelectionRange(0, text.length)
    return document.execCommand('copy')
  } catch {
    return false
  } finally {
    textarea.remove()
    previousActive?.focus({ preventScroll: true })
  }
}

export function insertPromptIntoComposerHandle(
  handle: Pick<NativeChatComposerHandle, 'appendText' | 'focus' | 'acceptsText'> | null | undefined,
  prompt: string
): boolean {
  if (!handle || !handle.acceptsText()) {
    return false
  }
  handle.appendText(prompt, { glow: true })
  handle.focus({ caretAtEnd: true, glow: true })
  return true
}

export type ResolvedChatTab = {
  tab: Tab
  scopeKey: string
  chatLeafId?: string
}

export function resolveChatTabTarget(
  state: ReturnType<typeof useAppStore.getState>,
  tab: Tab | undefined
): ResolvedChatTab | null {
  if (!tab) {
    return null
  }
  if (isStructuredTab(tab)) {
    return { tab, scopeKey: structuredAgentSessionDraftScopeKey(tab.entityId) }
  }
  if (tab.contentType === 'terminal' && tab.viewMode === 'chat') {
    const chatLeafId = state.terminalLayoutsByTabId[tab.entityId]?.chatLeafId
    if (chatLeafId && isTerminalLeafId(chatLeafId)) {
      return { tab, scopeKey: makePaneKey(tab.entityId, chatLeafId), chatLeafId }
    }
  }
  return null
}

export function findActiveWorktreeChatTab(
  state: ReturnType<typeof useAppStore.getState>,
  worktreeId: string,
  excludeGroupId?: string
): ResolvedChatTab | null {
  const tabs = state.unifiedTabsByWorktree[worktreeId] ?? []
  if (tabs.length === 0) {
    return null
  }
  const groups = state.groupsByWorktree[worktreeId] ?? []
  const focusedGroupId = state.activeGroupIdByWorktree[worktreeId]
  const focusedGroup = focusedGroupId
    ? groups.find((group) => group.id === focusedGroupId && group.id !== excludeGroupId)
    : undefined
  if (focusedGroup?.activeTabId) {
    const focusedTab = resolveChatTabTarget(
      state,
      tabs.find((candidate) => candidate.id === focusedGroup.activeTabId)
    )
    if (focusedTab) {
      return focusedTab
    }
  }
  for (const group of groups) {
    if (group.id === excludeGroupId || !group.activeTabId) {
      continue
    }
    const candidate = resolveChatTabTarget(
      state,
      tabs.find((tab) => tab.id === group.activeTabId)
    )
    if (candidate) {
      return candidate
    }
  }
  for (let index = tabs.length - 1; index >= 0; index -= 1) {
    if (excludeGroupId && tabs[index].groupId === excludeGroupId) {
      continue
    }
    const candidate = resolveChatTabTarget(state, tabs[index])
    if (candidate) {
      return candidate
    }
  }
  return null
}

export function focusAndAppendToChatTarget(
  worktreeId: string,
  target: ResolvedChatTab,
  prompt: string
): void {
  const state = useAppStore.getState()
  appendQuoteToChatDraft(target.scopeKey, prompt)
  glowNativeChatComposer(target.scopeKey)
  if (target.chatLeafId) {
    state.focusGroup(worktreeId, target.tab.groupId)
    state.activateTab(target.tab.id, { worktreeId })
    activateTabAndFocusPane(target.tab.entityId, target.chatLeafId, { collapseExpandedPane: true })
    activateTerminalTabOnOwner(worktreeId, target.tab.entityId, target.chatLeafId)
    requestNativeChatComposerFocus(target.tab.entityId, { revealDraft: true })
  } else {
    activateStructuredAgentSessionTab({ worktreeId, tabId: target.tab.id })
    requestNativeChatComposerFocus(target.tab.id, { revealDraft: true })
  }
}

export async function insertPromptIntoActiveWorkspaceChat(
  prompt: string
): Promise<'inserted' | 'copied-fallback' | 'failed'> {
  const state = useAppStore.getState()
  const worktreeId = selectRightSidebarOwnerWorktreeId(state) ?? state.activeWorktreeId
  const target = worktreeId ? findActiveWorktreeChatTab(state, worktreeId) : null
  if (!worktreeId || !target) {
    const copied = await copyTextWithFallback(prompt)
    return copied ? 'copied-fallback' : 'failed'
  }
  focusAndAppendToChatTarget(worktreeId, target, prompt)
  return 'inserted'
}
