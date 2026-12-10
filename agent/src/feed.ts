/**
 * The feed wire format and the lock rule, shared verbatim with the Android client
 * (`core-xmtp` codec). Pure functions only — no network, no SDK — so the redaction
 * guarantees pin under plain `node --test`.
 *
 * Reply shape (one XMTP text message):
 *
 * ```
 * HAVEN_FEED/1 <count>
 * {"id":"…","kind":"VIDEO","locked":false,"title":"…",…}
 * {"id":"…","kind":"AUDIO","locked":true}
 * ```
 *
 * A locked line carries ONLY `id`, `kind` and `locked:true`. No title, description,
 * owner, artwork, size or dates — the catalogue is public, but none of that is the
 * sender's to see until their wallet holds what the gate asks for. Search is
 * lock-aware for the same reason: a locked item matches a query only by its media
 * type label, never by its title (matching titles would leak them one yes/no at a
 * time). This mirrors the Android feed's `feedLockedFor` + search rule exactly.
 */

export type MediaKindName = 'VIDEO' | 'AUDIO' | 'IMAGE' | 'DOCUMENT' | 'FILE'

/** The media-type label a locked row may be searched by — the one fact a locked row shows. */
export const KIND_LABELS: Record<MediaKindName, string> = {
  VIDEO: 'Video',
  AUDIO: 'Audio',
  IMAGE: 'Image',
  DOCUMENT: 'Document',
  FILE: 'File',
}

/** One catalogue row as the agent decoded it from Arkiv (see catalog.ts). */
export interface CatalogItem {
  id: string
  kind: MediaKindName
  owner: string
  title: string
  description?: string
  mimeType?: string
  /** Payload `size` when the writer stamped one; often absent (foc knows the real size). */
  sizeBytes?: number
  createdAtBlock?: number
  /** Epoch millis when the row carries a `created_at` attribute; block height otherwise. */
  createdAtMs?: number
  pieceCid?: string
  durationSeconds?: number
  /** Gate presence (a sealed/WrappedKey gate blob) means the content is encrypted. */
  isEncrypted: boolean
  /** `chainId:contract` lower-cased, when the row carries an evaluable token gate. */
  gateKey?: string
}

export type AgentCommand =
  | { name: 'help' }
  | { name: 'feed'; limit: number; kind?: MediaKindName; query?: string }
  | { name: 'ask'; query: string; limit: number }
  | { name: 'unknown'; text: string }

/** `feed <kind>` spellings (the shoutbox UI hints say "feed video"-style asks). */
const KIND_TOKENS: Record<string, MediaKindName> = {
  video: 'VIDEO', videos: 'VIDEO',
  audio: 'AUDIO', audios: 'AUDIO',
  image: 'IMAGE', images: 'IMAGE',
  document: 'DOCUMENT', documents: 'DOCUMENT',
  file: 'FILE', files: 'FILE',
}

export const DEFAULT_FEED_LIMIT = 50
export const MAX_FEED_LIMIT = 100

/**
 * Parses one inbound XMTP text into a command. `feed` takes an optional count,
 * an optional media-type word ("feed video"), and any remaining words as a
 * lock-aware query — the same filtering `ask` does, newest-first.
 */
export function parseCommand(raw: string): AgentCommand {
  const text = raw.trim()
  if (text.length === 0) return { name: 'help' }
  const [head, ...rest] = text.split(/\s+/)
  const args = rest.join(' ').trim()
  switch (head.toLowerCase()) {
    case 'help':
    case '?':
      return { name: 'help' }
    case 'feed': {
      let limit = DEFAULT_FEED_LIMIT
      let kind: MediaKindName | undefined
      const rest: string[] = []
      for (const token of args.split(/\s+/).filter(t => t.length > 0)) {
        if (/^[0-9]+$/.test(token)) {
          const n = Number.parseInt(token, 10)
          if (n > 0) limit = Math.min(n, MAX_FEED_LIMIT)
        } else if (kind === undefined && KIND_TOKENS[token.toLowerCase()]) {
          kind = KIND_TOKENS[token.toLowerCase()]
        } else {
          rest.push(token)
        }
      }
      return {
        name: 'feed',
        limit,
        ...(kind !== undefined ? { kind } : {}),
        ...(rest.length > 0 ? { query: rest.join(' ') } : {}),
      }
    }
    case 'ask':
      return { name: 'ask', query: args, limit: DEFAULT_FEED_LIMIT }
    default:
      return { name: 'unknown', text }
  }
}

export const HELP_TEXT = [
  'OpenFileBot agent — the public catalogue, judged by your wallet.',
  '',
  'Commands:',
  '  feed        Latest items (e.g. "feed 20", "feed video", "feed video founding")',
  '  ask <words> Search the catalogue',
  '  help        This message',
  '  (The app can also send a structured HAVEN_ENVELOPE/1 launch intent for a file you own.)',
  '',
  'Items your wallet can open arrive with full details. Items it cannot open',
  'arrive locked: media type only, until you hold what their gate asks for.',
].join('\n')

/**
 * The one lock rule for the feed: encrypted content this wallet cannot open is locked.
 * Ungated content is never locked, and neither is the wallet's own work nor anything
 * under a gate it satisfies — the caller folds those into `accessibleIds` first.
 * Fail-closed: an encrypted item whose gate could not be evaluated is locked.
 */
export function isLocked(item: CatalogItem, accessibleIds: ReadonlySet<string>): boolean {
  return item.isEncrypted && !accessibleIds.has(item.id)
}

/** Newest first: block height leads (every row has one), mirroring the Android feed sort. */
export function byNewestFirst(a: CatalogItem, b: CatalogItem): number {
  const blockA = a.createdAtBlock ?? Number.MIN_SAFE_INTEGER
  const blockB = b.createdAtBlock ?? Number.MIN_SAFE_INTEGER
  if (blockB !== blockA) return blockB - blockA
  return a.id < b.id ? -1 : a.id > b.id ? 1 : 0
}

/**
 * Lock-aware search: an unlocked row matches on title/description; a locked row only
 * on its media type label. An empty query matches everything.
 */
export function matchesQuery(
  item: CatalogItem,
  locked: boolean,
  query: string,
): boolean {
  const needle = query.trim().toLowerCase()
  if (needle.length === 0) return true
  if (locked) return KIND_LABELS[item.kind].toLowerCase().includes(needle)
  return (
    item.title.toLowerCase().includes(needle) ||
    (item.description?.toLowerCase().includes(needle) ?? false)
  )
}

export interface FeedJsonLine {
  id: string
  kind: MediaKindName
  locked: boolean
  title?: string
  description?: string
  mimeType?: string
  owner?: string
  createdAtBlock?: number
  createdAtMs?: number
  sizeBytes?: number
  pieceCid?: string
  durationSeconds?: number
}

/**
 * Serializes one item for the wire. Locked items are redacted BY CONSTRUCTION here:
 * the locked branch never reads title/description/owner/etc., so a future field
 * added to CatalogItem cannot leak through this function.
 */
export function toFeedLine(item: CatalogItem, locked: boolean): FeedJsonLine {
  if (locked) {
    return { id: item.id, kind: item.kind, locked: true }
  }
  return {
    id: item.id,
    kind: item.kind,
    locked: false,
    title: item.title,
    ...(item.description !== undefined ? { description: item.description } : {}),
    ...(item.mimeType !== undefined ? { mimeType: item.mimeType } : {}),
    owner: item.owner,
    ...(item.createdAtBlock !== undefined ? { createdAtBlock: item.createdAtBlock } : {}),
    ...(item.createdAtMs !== undefined ? { createdAtMs: item.createdAtMs } : {}),
    ...(item.sizeBytes !== undefined ? { sizeBytes: item.sizeBytes } : {}),
    ...(item.pieceCid !== undefined ? { pieceCid: item.pieceCid } : {}),
    ...(item.durationSeconds !== undefined ? { durationSeconds: item.durationSeconds } : {}),
  }
}

/** Builds the full `HAVEN_FEED/1` reply text for already-filtered, newest-first items. */
export function buildFeedText(
  items: readonly CatalogItem[],
  accessibleIds: ReadonlySet<string>,
): string {
  const lines = items.map(item => JSON.stringify(toFeedLine(item, isLocked(item, accessibleIds))))
  return [`HAVEN_FEED/1 ${items.length}`, ...lines].join('\n')
}
