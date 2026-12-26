import { useAppStore } from '@/store'
import { sendLayoutApply } from '@/runtime/workspace-layout/commands/layout-apply-send'
import { findReusableRightSplitGroupId } from '@/lib/simulator/tabs/emulator-right-split-target'
import { launchAgentInNewTabWithOutcome } from '@/lib/agent-session/launch/new-tab/launch-agent-in-new-tab'
import { readAgentLaunchPreferencesForWorktree } from '@/runtime/agent-launch-settings/use-host-agent-launch-preferences'
import {
  getContextualAgentDetectionTargetKeyForWorktree,
  parseAgentDetectionTargetKey
} from '@/lib/agent-session/launch/inventory/useAgentDetectionTarget'
import {
  ensureDetectedAgentsForTarget,
  readDetectedAgentsForTarget
} from '@/lib/agent-session/launch/inventory/agent-detection-target-inventory'
import { pickTuiAgent } from '../../../../../shared/agent-launch/catalog/tui-agent-selection'
import { agentChoiceOpensAsChat } from '@/lib/agent-session/launch/inventory/host-chat-program'
import { worktreeLaunchWorkspace } from '@/lib/agent-session/launch/routing/agent-launch-route-input'
import { createNonSecureContextUuid as createBrowserUuid } from '../../../../../shared/identifiers/non-secure-context-uuid'
import {
  copyTextWithFallback,
  findActiveWorktreeChatTab,
  focusAndAppendToChatTarget,
  resolveChatTabTarget,
  type ResolvedChatTab
} from '../ontology-ui-bridge'
import { readNativeChatComposerDraft } from '@/components/native-chat/drafts/native-chat-composer-draft-store'
import { appendQuoteToChatDraft } from '@/components/native-chat/drafts/native-chat-selection-quote-draft'
import { glowNativeChatComposer } from '@/components/native-chat/native-chat-composer-glow'
import { requestNativeChatComposerFocus } from '@/components/native-chat/composer/focus/native-chat-composer-focus-intent'
import { structuredAgentSessionDraftScopeKey } from '@/components/native-chat/drafts/native-chat-draft-scope'
import { isStructuredTab } from '../../../../../shared/agent-session/view/structured-agent-session-tab'

export const CONTEXT_CAPSULE_MAX_BYTES = 4096
const SECRET_KEY_RE = /password|secret|token|apikey|hmac|credential/i
const URL_CREDENTIAL_RE = /:\/\/[^/\s:@]+:[^/\s@]+@/
const CAPSULE_MARKER = '@ContextCapsule[dyontop v1]'

export type WorkbenchContextCapsule = {
  projectId: string
  projectName?: string
  module: 'sources' | 'pipeline' | 'ontology' | 'actions'
  kind:
    | 'source'
    | 'profile'
    | 'object'
    | 'query'
    | 'action'
    | 'project'
    | 'pipeline'
    | 'datawindow-diagnostic'
    | 'rule-patch'
    | 'ontology-model'
    | 'mapping-draft'
    | 'ontology-function'
    | 'action-contract'
    | 'action-test-suite'
  sourceId?: string
  label?: string
  category?: string
  adapter?: string
  table?: string
  iri?: string
  summary?: Record<string, unknown>
}

export type SideBySideAgentResult = {
  mode: 'reused-split' | 'split-existing' | 'launched-split' | 'copied-fallback'
  message?: string
}

function sanitizeValue(value: unknown, depth = 0): unknown {
  if (depth > 4 || value === null || value === undefined) {
    return undefined
  }
  if (typeof value === 'boolean' || typeof value === 'number') {
    return Number.isFinite(value) || typeof value === 'boolean' ? value : undefined
  }
  if (typeof value === 'string') {
    if (URL_CREDENTIAL_RE.test(value)) {
      return value.replace(URL_CREDENTIAL_RE, '://[redacted]@')
    }
    return value.length > 260 ? `${value.slice(0, 257)}...` : value
  }
  if (Array.isArray(value)) {
    return value
      .slice(0, 12)
      .map((item) => sanitizeValue(item, depth + 1))
      .filter((item) => item !== undefined)
  }
  if (typeof value === 'object') {
    const out: Record<string, unknown> = {}
    const entries = Object.entries(value as Record<string, unknown>).slice(0, 20)
    for (const [key, entry] of entries) {
      if (SECRET_KEY_RE.test(key)) {
        continue
      }
      const cleaned = sanitizeValue(entry, depth + 1)
      if (cleaned !== undefined) {
        out[key] = cleaned
      }
    }
    return out
  }
  return undefined
}

function utf8Bytes(text: string): number {
  return new TextEncoder().encode(text).length
}

/** Serialize a bounded, secret-free @ContextCapsule[dyontop v1] draft block for the latest user turn. */
export function serializeContextCapsule(
  capsule: WorkbenchContextCapsule,
  instruction: string
): string {
  const safeBase: Record<string, unknown> = {
    v: 1,
    projectId: capsule.projectId,
    ...(capsule.projectName ? { projectName: capsule.projectName } : {}),
    module: capsule.module,
    kind: capsule.kind,
    ...(capsule.sourceId ? { sourceId: capsule.sourceId } : {}),
    ...(capsule.label ? { label: capsule.label } : {}),
    ...(capsule.category ? { category: capsule.category } : {}),
    ...(capsule.adapter ? { adapter: capsule.adapter } : {}),
    ...(capsule.table ? { table: capsule.table } : {}),
    ...(capsule.iri ? { iri: capsule.iri } : {})
  }
  const safeSummary = capsule.summary ? sanitizeValue(capsule.summary) : undefined
  if (safeSummary && typeof safeSummary === 'object') {
    safeBase.summary = safeSummary
  }

  const trimmedInstruction = instruction.trim()
  const build = (body: Record<string, unknown>, instr: string): string =>
    `${CAPSULE_MARKER}\n${JSON.stringify(body, null, 2)}\n[/ContextCapsule]${instr ? `\n\n${instr}` : ''}`

  let output = build(safeBase, trimmedInstruction)
  if (utf8Bytes(output) <= CONTEXT_CAPSULE_MAX_BYTES) {
    return output
  }

  // Drop bulky summary fields first while keeping source identity and user task intact.
  const compact: Record<string, unknown> = { ...safeBase }
  if (compact.summary && typeof compact.summary === 'object') {
    const keys = Object.keys(compact.summary as Record<string, unknown>)
    while (keys.length > 0 && utf8Bytes(build(compact, trimmedInstruction)) > CONTEXT_CAPSULE_MAX_BYTES) {
      const removed = keys.pop()!
      delete (compact.summary as Record<string, unknown>)[removed]
    }
    if (Object.keys(compact.summary as Record<string, unknown>).length === 0) {
      delete compact.summary
    }
  }
  output = build(compact, trimmedInstruction)
  if (utf8Bytes(output) <= CONTEXT_CAPSULE_MAX_BYTES) {
    return output
  }

  let instr = trimmedInstruction
  while (instr.length > 80 && utf8Bytes(build(compact, `${instr}...`)) > CONTEXT_CAPSULE_MAX_BYTES) {
    instr = instr.slice(0, Math.floor(instr.length * 0.8))
  }
  return build(compact, instr.length < trimmedInstruction.length ? `${instr}...` : instr)
}

function findVisibleChatInGroup(
  state: ReturnType<typeof useAppStore.getState>,
  worktreeId: string,
  groupId: string
): ResolvedChatTab | null {
  const group = (state.groupsByWorktree[worktreeId] ?? []).find((candidate) => candidate.id === groupId)
  const tabs = state.unifiedTabsByWorktree[worktreeId] ?? []
  if (group?.activeTabId) {
    const active = resolveChatTabTarget(
      state,
      tabs.find((tab) => tab.id === group.activeTabId)
    )
    if (active) {
      return active
    }
  }
  for (let i = tabs.length - 1; i >= 0; i -= 1) {
    if (tabs[i].groupId !== groupId) {
      continue
    }
    const candidate = resolveChatTabTarget(state, tabs[i])
    if (candidate) {
      return candidate
    }
  }
  return null
}

function waitForRightGroup(worktreeId: string, groupId: string, timeoutMs = 2500): Promise<boolean> {
  if ((useAppStore.getState().groupsByWorktree[worktreeId] ?? []).some((g) => g.id === groupId)) {
    return Promise.resolve(true)
  }
  return new Promise((resolve) => {
    const timer = window.setTimeout(() => {
      unsubscribe()
      resolve(false)
    }, timeoutMs)
    const unsubscribe = useAppStore.subscribe((state) => {
      if ((state.groupsByWorktree[worktreeId] ?? []).some((g) => g.id === groupId)) {
        window.clearTimeout(timer)
        unsubscribe()
        resolve(true)
      }
    })
  })
}

async function resolveChatAgent(worktreeId: string) {
  const state = useAppStore.getState()
  const prefs = readAgentLaunchPreferencesForWorktree(state, worktreeId)
  const target = parseAgentDetectionTargetKey(
    getContextualAgentDetectionTargetKeyForWorktree(state, worktreeId)
  )
  let detected = target ? readDetectedAgentsForTarget(state, target) : null
  if (detected === null && target) {
    try {
      await ensureDetectedAgentsForTarget(state, target)
      detected = readDetectedAgentsForTarget(useAppStore.getState(), target)
    } catch {
      detected = []
    }
  }
  const latest = useAppStore.getState()
  const workspace = worktreeLaunchWorkspace(worktreeId)
  const picked = pickTuiAgent(
    prefs.defaultTuiAgent,
    detected ?? [],
    prefs.disabledTuiAgents,
    (chosen) => agentChoiceOpensAsChat(latest, chosen, workspace, detected)
  )
  if (picked) {
    return picked
  }
  return 'codex' as const
}

/**
 * Mediator: keeps the Ontology Workbench visible on the left and injects a bounded
 * @ContextCapsule draft (never auto-submitted) into a side-by-side right Agent chat pane.
 */
export async function sendCapsuleToSideBySideAgent(args: {
  worktreeId: string
  sourceGroupId: string
  capsule: WorkbenchContextCapsule
  instruction: string
}): Promise<SideBySideAgentResult> {
  const payload = serializeContextCapsule(args.capsule, args.instruction)
  const state = useAppStore.getState()
  const { worktreeId, sourceGroupId } = args

  // 1. Reuse an existing chat pane already visible in a sibling right split (or any other split group).
  const rightGroupId = findReusableRightSplitGroupId(state.layoutByWorktree[worktreeId], sourceGroupId)
  if (rightGroupId) {
    const rightChat = findVisibleChatInGroup(state, worktreeId, rightGroupId)
    if (rightChat) {
      focusAndAppendToChatTarget(worktreeId, rightChat, payload)
      return { mode: 'reused-split' }
    }
  }
  const siblingChat = findActiveWorktreeChatTab(state, worktreeId, sourceGroupId)
  if (siblingChat) {
    focusAndAppendToChatTarget(worktreeId, siblingChat, payload)
    return { mode: 'reused-split' }
  }

  // 2. If a chat tab exists inside the same group as the workbench, move it into a new right split.
  const localChat = findVisibleChatInGroup(state, worktreeId, sourceGroupId)
  if (localChat) {
    let splitApplied = await new Promise<boolean>((resolve) => {
      const sent = sendLayoutApply(
        useAppStore.getState(),
        worktreeId,
        {
          type: 'splitGroup',
          tabId: localChat.tab.id,
          besideGroupId: sourceGroupId,
          direction: 'right'
        },
        {
          apply: () => resolve(true),
          asToday: () => resolve(false),
          refused: () => resolve(false)
        }
      )
      if (!sent) {
        resolve(false)
      }
    })
    if (!splitApplied) {
      // Web and non-layout-owner windows handle splits directly on the local tab-group store.
      splitApplied = useAppStore.getState().dropUnifiedTab(localChat.tab.id, {
        groupId: sourceGroupId,
        splitDirection: 'right'
      })
    }
    if (splitApplied) {
      await new Promise((r) => window.setTimeout(r, 80))
      const refreshedState = useAppStore.getState()
      const refreshed = refreshedState.unifiedTabsByWorktree[worktreeId]?.find(
        (t) => t.id === localChat.tab.id
      )
      const target = resolveChatTabTarget(refreshedState, refreshed ?? localChat.tab)
      if (target && target.tab.groupId !== sourceGroupId) {
        focusAndAppendToChatTarget(worktreeId, target, payload)
        return { mode: 'split-existing' }
      }
    }
  }

  // 3. Ensure a right split group exists so launching a new chat keeps the workbench visible on the left.
  let targetGroupId = rightGroupId
  if (!targetGroupId) {
    const newGroupId = createBrowserUuid()
    const created = await new Promise<boolean>((resolve) => {
      const sent = sendLayoutApply(
        useAppStore.getState(),
        worktreeId,
        {
          type: 'createEmptyGroup',
          groupId: newGroupId,
          split: { besideGroupId: sourceGroupId, direction: 'right' }
        },
        {
          apply: () => resolve(true),
          asToday: () => resolve(false),
          refused: () => resolve(false)
        }
      )
      if (!sent) {
        resolve(false)
      }
    })
    if (created && (await waitForRightGroup(worktreeId, newGroupId))) {
      targetGroupId = newGroupId
    } else {
      const localGroupId = useAppStore
        .getState()
        .createEmptySplitGroup(worktreeId, sourceGroupId, 'right', { activate: true })
      if (localGroupId && (await waitForRightGroup(worktreeId, localGroupId))) {
        targetGroupId = localGroupId
      }
    }
  }

  const agent = await resolveChatAgent(worktreeId)
  const outcome = launchAgentInNewTabWithOutcome(
    {
      requestId: createBrowserUuid(),
      agent,
      worktreeId,
      ...(targetGroupId ? { groupId: targetGroupId } : {}),
      requestedSurface: 'chat',
      preferredSurface: 'chat',
      prompt: payload,
      promptDelivery: 'draft',
      launchSource: 'unknown'
    },
    false
  )
  if (!outcome || 'refused' in outcome) {
    const copied = await copyTextWithFallback(payload)
    return {
      mode: 'copied-fallback',
      message: copied ? 'copied' : 'copy-failed'
    }
  }

  // Wait briefly for host-published structured chat creation (e.g. Web / daemon) before inspecting the draft.
  let settledSessionId: string | null = null
  if (outcome.structuredSettlement) {
    const settled = await Promise.race([
      outcome.structuredSettlement.catch(() => null),
      new Promise<null>((resolve) => window.setTimeout(() => resolve(null), 3500))
    ])
    if (settled?.kind === 'structured' || settled?.kind === 'visibility-unknown') {
      settledSessionId = settled.sessionId
    }
  }

  const latest = useAppStore.getState()
  const tabs = latest.unifiedTabsByWorktree[worktreeId] ?? []
  const localChatTabId = outcome.surface.kind === 'local-chat' ? outcome.surface.tabId : undefined
  const createdTab =
    (localChatTabId
      ? tabs.find((candidate) => candidate.id === localChatTabId)
      : undefined) ??
    (settledSessionId
      ? tabs.find((candidate) => isStructuredTab(candidate) && candidate.entityId === settledSessionId)
      : undefined) ??
    (targetGroupId
      ? tabs.find((candidate) => candidate.groupId === targetGroupId && isStructuredTab(candidate))
      : undefined)

  if (createdTab && isStructuredTab(createdTab)) {
    const scopeKey = structuredAgentSessionDraftScopeKey(createdTab.entityId)
    const currentDraft = readNativeChatComposerDraft(scopeKey)
    if (!currentDraft.text.includes(CAPSULE_MARKER)) {
      appendQuoteToChatDraft(scopeKey, payload)
    }
    glowNativeChatComposer(scopeKey)
    requestNativeChatComposerFocus(createdTab.id, { revealDraft: true })
  }
  return { mode: 'launched-split' }
}
