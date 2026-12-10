/**
 * Command handling, transport-free: given the inbound text and the sender's wallet
 * address (resolved by the transport from the XMTP inbox identity; null when it
 * could not be — fail-closed, every encrypted item stays locked), produce the reply
 * text. All network concerns arrive as injected dependencies so the lock rule and
 * the redaction pin under unit tests with fakes.
 */

import type { CatalogEntry } from './catalog.js'
import { parseLaunchEnvelope, symbolForTitle, type LaunchEnvelope, type LaunchPlan } from './envelope.js'
import {
  HELP_TEXT,
  buildFeedText,
  byNewestFirst,
  isLocked,
  matchesQuery,
  parseCommand,
  type CatalogItem,
} from './feed.js'

export interface HandlerDeps {
  fetchCatalog: () => Promise<readonly CatalogEntry[]>
  /** Gate keys the sender's wallet satisfies (empty when the sender is unknown). */
  satisfiedGateKeys: (address: string, entries: readonly CatalogEntry[]) => Promise<ReadonlySet<string>>
  /**
   * Optional launch executor (Bankr, wired in agent.ts when configured).
   * Receives a server-validated plan; returns the reply text to send back.
   * Absent = plan-only replies (nothing is broadcast).
   */
  launch?: (plan: import('./envelope.js').LaunchPlan) => Promise<string>
}

/**
 * The accessible set for one sender: their own uploads plus every item under a gate
 * their holdings satisfy. Everything else encrypted is locked; ungated is open.
 */
export async function accessibleIdsFor(
  senderAddress: string | null,
  entries: readonly CatalogEntry[],
  deps: HandlerDeps,
): Promise<Set<string>> {
  const accessible = new Set<string>()
  if (senderAddress === null || senderAddress.length === 0) return accessible
  const sender = senderAddress.toLowerCase()
  const satisfied = await deps.satisfiedGateKeys(sender, entries)
  for (const { item } of entries) {
    if (item.owner === sender) {
      accessible.add(item.id)
    } else if (item.gateKey !== undefined && satisfied.has(item.gateKey)) {
      accessible.add(item.id)
    }
  }
  return accessible
}

/** Handle one inbound command text; returns the reply text to send back. */
export async function handleCommand(
  text: string,
  senderAddress: string | null,
  deps: HandlerDeps,
): Promise<string> {
  const envelope = parseLaunchEnvelope(text)
  if (envelope !== null) return handleLaunch(envelope, senderAddress, deps)

  const command = parseCommand(text)
  if (command.name === 'help' || command.name === 'unknown') return HELP_TEXT

  const entries = await deps.fetchCatalog()
  const accessible = await accessibleIdsFor(senderAddress, entries, deps)
  const items: CatalogItem[] = entries.map(entry => entry.item).sort(byNewestFirst)

  if (command.name === 'feed') {
    const filtered = items.filter(item =>
      (command.kind === undefined || item.kind === command.kind) &&
      (command.query === undefined || matchesQuery(item, isLocked(item, accessible), command.query)),
    )
    return buildFeedText(filtered.slice(0, command.limit), accessible)
  }

  // ask: lock-aware matching — locked rows match only by media-type label.
  const matched = items.filter(item =>
    matchesQuery(item, isLocked(item, accessible), command.query),
  )
  return buildFeedText(matched.slice(0, command.limit), accessible)
}

/**
 * Structured launch intent (HAVEN_ENVELOPE/1): the sender acquired this file
 * and wants a gate token launched for it, with themselves as fee/vesting
 * recipient (never the minter — the agent's wallet launches via Bankr).
 * Fail-closed: sender must be transport-resolved and must own the item in
 * the catalogue; envelope identity claims are ignored entirely.
 */
async function handleLaunch(
  envelope: LaunchEnvelope,
  senderAddress: string | null,
  deps: HandlerDeps,
): Promise<string> {
  if (senderAddress === null || senderAddress.length === 0) {
    return 'Launch refused: your wallet could not be verified in this room (fail-closed). Reconnect and try again.'
  }
  const sender = senderAddress.toLowerCase()
  const entries = await deps.fetchCatalog()
  const entry = entries.find(e => e.item.id === envelope.itemId)
  if (entry === undefined) {
    return 'Launch refused: that item is not in the catalogue I can see. Open it in the app and ask again from there.'
  }
  if (entry.item.owner.toLowerCase() !== sender) {
    return 'Launch refused: only the file\u2019s owner can launch a gate token for it through me. Your wallet is the recipient on every launch I run — minting for someone else\u2019s file would make you its fee recipient without their say.'
  }
  const plan: LaunchPlan = {
    itemId: entry.item.id,
    title: entry.item.title ?? envelope.title ?? 'Untitled',
    symbol: symbolForTitle(entry.item.title ?? envelope.title ?? ''),
    gateType: envelope.gateType ?? 3,
    ...(envelope.chain !== undefined ? { chain: envelope.chain } : {}),
    ...(envelope.gateToken !== undefined ? { existingGateToken: envelope.gateToken } : {}),
    ...(envelope.requiredUnits !== undefined ? { requiredUnits: envelope.requiredUnits } : {}),
    recipient: sender,
  }
  const planText = [
    `Token launch for \u201c${plan.title}\u201d (${plan.itemId})`,
    `Gate type: ${plan.gateType === 4 ? '4 — per-marketcap premiere (drip)' : plan.gateType === 3 ? '3 — per-epoch dataDAO' : '1 — per-file'}`,
    plan.existingGateToken !== undefined
      ? `Existing gate token: ${plan.existingGateToken}`
      : `New token: ${plan.symbol} (agent-launched via Bankr, locked Uniswap v4 pool)`,
    plan.requiredUnits !== undefined ? `Required to hold: ${plan.requiredUnits} base units` : undefined,
    `Fee + vesting recipient: ${plan.recipient} (you — the agent wallet mints/launches, you receive)`,
  ].filter((l): l is string => l !== undefined).join('\n')

  if (deps.launch === undefined) {
    return planText + '\n\nPlan only: launch execution is not configured on this agent, so nothing was broadcast.'
  }
  try {
    return planText + '\n\n' + (await deps.launch(plan))
  } catch (e) {
    return planText + `\n\nLaunch failed: ${e instanceof Error ? e.message : String(e)}`
  }
}
