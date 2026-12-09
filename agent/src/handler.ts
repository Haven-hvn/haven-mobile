/**
 * Command handling, transport-free: given the inbound text and the sender's wallet
 * address (resolved by the transport from the XMTP inbox identity; null when it
 * could not be — fail-closed, every encrypted item stays locked), produce the reply
 * text. All network concerns arrive as injected dependencies so the lock rule and
 * the redaction pin under unit tests with fakes.
 */

import type { CatalogEntry } from './catalog.js'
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
