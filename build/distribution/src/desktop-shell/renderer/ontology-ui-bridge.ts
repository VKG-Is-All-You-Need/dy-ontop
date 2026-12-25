import { useSyncExternalStore } from 'react'
import { useAppStore } from '@/store'
import { useShallow } from '@/store/shallow'
import { selectRepoByIdForActiveWorkspace } from '@/store/repos/active-workspace-repository'
import { isWebClientLocation } from '@/app-shell/platform/web-client-location'
import { getActiveWebEnvironmentOrNull } from '@/web/runtime/client/web-active-environment-ref'
import { selectRightSidebarOwnerWorktreeId } from '@/lib/workspace/creation/worktree-creation-surface'
import { activateStructuredAgentSessionTab } from '@/lib/agent-session/structured-agent-session-tab-activation'
import { activateTabAndFocusPane } from '@/lib/workspace/tabs/activate-tab-and-focus-pane'
import { activateTerminalTabOnOwner } from '@/lib/workspace/tabs/terminal-tab-owner-activation'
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
import { projectGroupIdFromRepoId } from '../../../../shared/folder-workspaces/folder-workspace-worktree'
import {
  isTerminalLeafId,
  makePaneKey
} from '../../../../shared/workspace-layout/stable-pane-id'
import type { Tab } from '../../../../shared/workspace-layout/tab-groups/tab-types'

export type OntologyWorkbenchTab = 'graph' | 'import' | 'query' | 'runtime' | 'config'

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

type ResolvedChatTab = {
  tab: Tab
  scopeKey: string
  chatLeafId?: string
}

function resolveChatTabTarget(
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

function findActiveWorktreeChatTab(
  state: ReturnType<typeof useAppStore.getState>,
  worktreeId: string
): ResolvedChatTab | null {
  const tabs = state.unifiedTabsByWorktree[worktreeId] ?? []
  if (tabs.length === 0) {
    return null
  }
  const groups = state.groupsByWorktree[worktreeId] ?? []
  const focusedGroupId = state.activeGroupIdByWorktree[worktreeId]
  const focusedGroup = focusedGroupId
    ? groups.find((group) => group.id === focusedGroupId)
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
    if (!group.activeTabId) {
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
    const candidate = resolveChatTabTarget(state, tabs[index])
    if (candidate) {
      return candidate
    }
  }
  return null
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
  return 'inserted'
}
