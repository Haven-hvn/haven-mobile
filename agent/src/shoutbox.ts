/**
 * Shoutbox room protocol, transport-side pure logic.
 *
 * Mirrors `web3-desktop`'s Clippy engine (`src/services/clippy/clippyEngine.ts`)
 * exactly where it matters for interoperability: room URL normalization, the
 * SHA-256 room key, GunDB soul paths, the group-window record conflict rule,
 * and sender-wallet resolution inside a group. The standing agent publishes
 * presence so the elected room leader adds it to the MLS group, joins via the
 * Gun group record (or the all-groups stream for groups it already belongs
 * to), and answers `feed`/`ask`/`help` judged by the SENDER's wallet.
 */

import { createHash } from 'node:crypto'

export const DEFAULT_ROOM_URL = 'https://shoutbox.pinme.dev/default'
export const DEFAULT_GUN_RELAY = 'https://108-165-23-53.sslip.io/gun'
export const GUN_NAMESPACE = 'shoutbox-v1'
/** Companion contract version published on GunDB presence for skew detection. */
export const COMPANION_PROTOCOL_VERSION = 1

/** Sliding group window the desktop writes (minutes). Records carry their own value. */
export const SLIDING_WINDOW_MINUTES = 60

/**
 * Room URL normalization, byte-compatible with the desktop: trim, parse,
 * keep scheme + lower-cased host + path with trailing slashes stripped
 * (port, query, fragment and userinfo dropped). Unparseable input falls
 * back to the default room — the same silent fallback the desktop makes.
 */
export function normalizeRoomUrl(raw: string | undefined | null): string {
  try {
    const url = new URL((raw ?? '').trim())
    const path = url.pathname.replace(/\/+$/, '')
    return `${url.protocol}//${url.hostname.toLowerCase()}${path}`
  } catch {
    return DEFAULT_ROOM_URL
  }
}

/** `roomKey = hex_lowercase(SHA-256(UTF-8(normalizedRoomUrl)))` — the GunDB room key. */
export function roomKeyFor(normalizedRoomUrl: string): string {
  return createHash('sha256').update(normalizedRoomUrl, 'utf8').digest('hex')
}

export function groupsSoul(roomKey: string): string {
  return `${GUN_NAMESPACE}/groups/${roomKey}`
}

export function presenceParentSoul(roomKey: string): string {
  return `${GUN_NAMESPACE}/presence/${roomKey}`
}

export function presenceSoul(roomKey: string, inboxId: string): string {
  return `${presenceParentSoul(roomKey)}/${inboxId}`
}

/** One Gun group-window record (`shoutbox-v1/groups/<roomKey>`). */
export interface GroupWindowRecord {
  groupId: string
  epoch: number
  createdBy: string
  createdAt: number
  expiresAt: number
  windowMinutes: number
}

function asNumber(value: unknown): number | undefined {
  return typeof value === 'number' && Number.isFinite(value) ? value : undefined
}

/**
 * Coerces a raw Gun node into a group-window record, with the desktop's
 * read-side defaults (epoch 1, createdBy "", createdAt/expiresAt now-based,
 * windowMinutes 60). A record without a string groupId is not a record.
 */
export function parseGroupWindow(raw: Record<string, unknown>, now: number): GroupWindowRecord | null {
  const groupId = raw['groupId']
  if (typeof groupId !== 'string' || groupId.length === 0) return null
  const windowMinutes = asNumber(raw['windowMinutes']) ?? SLIDING_WINDOW_MINUTES
  const createdBy = raw['createdBy']
  return {
    groupId,
    epoch: asNumber(raw['epoch']) ?? 1,
    createdBy: typeof createdBy === 'string' ? createdBy : '',
    createdAt: asNumber(raw['createdAt']) ?? now,
    expiresAt: asNumber(raw['expiresAt']) ?? now + windowMinutes * 60_000,
    windowMinutes,
  }
}

export function isExpired(record: GroupWindowRecord, now: number): boolean {
  return record.expiresAt <= now
}

/**
 * Conflict rule for two window records: higher epoch wins; on equal epoch the
 * lexicographically smallest groupId wins. Returns the winner (either input).
 */
export function groupWindowWinner(
  current: GroupWindowRecord,
  incoming: GroupWindowRecord,
): GroupWindowRecord {
  if (incoming.epoch !== current.epoch) return incoming.epoch > current.epoch ? incoming : current
  return incoming.groupId < current.groupId ? incoming : current
}

/** Structural view of one XMTP group member (node bindings `GroupMember`). */
export interface MemberShape {
  inboxId?: string
  accountIdentifiers?: { identifier?: string; identifierKind?: unknown }[]
}

const ETH_ADDRESS_RE = /^0x[0-9a-fA-F]{40}$/

/**
 * Resolves one sender's wallet inside a group: the member whose inboxId is the
 * message sender, carrying an Ethereum account identifier. This is the fix
 * over the DM-era peer picker — in a room, "the other member" is meaningless;
 * the sender's own identity is what its holdings must be judged by. Null when
 * unresolvable (fail-closed: the handler then locks every encrypted item).
 */
export function walletAddressOfSender(
  members: readonly MemberShape[],
  senderInboxId: string,
): string | null {
  const member = members.find(m => m.inboxId !== undefined && m.inboxId === senderInboxId)
  if (member === undefined) return null
  for (const identity of member.accountIdentifiers ?? []) {
    const identifier = identity.identifier
    if (identifier === undefined || !ETH_ADDRESS_RE.test(identifier)) continue
    // Bindings use the numeric enum (Ethereum = 0); tolerate the string form too.
    if (identity.identifierKind !== undefined && identity.identifierKind !== 0 && identity.identifierKind !== 'Ethereum') {
      continue
    }
    return identifier.toLowerCase()
  }
  return null
}

/**
 * Per-sender token bucket for room etiquette: burst 2, refills 4 per 60 s
 * (the bridge's defaults). Excess lines are dropped silently — in a shared
 * room the agent must never become the spam problem it is moderating.
 */
export class SenderRateLimiter {
  private readonly buckets = new Map<string, { tokens: number; updatedAt: number }>()

  constructor(
    private readonly burst = 2,
    private readonly refillPerMinute = 4,
  ) {}

  allow(key: string, now: number): boolean {
    const refillPerMs = this.refillPerMinute / 60_000
    const bucket = this.buckets.get(key) ?? { tokens: this.burst, updatedAt: now }
    bucket.tokens = Math.min(this.burst, bucket.tokens + (now - bucket.updatedAt) * refillPerMs)
    bucket.updatedAt = now
    if (bucket.tokens < 1) {
      this.buckets.set(key, bucket)
      return false
    }
    bucket.tokens -= 1
    this.buckets.set(key, bucket)
    return true
  }
}

/** Bounded seen-message set: streams redeliver, rooms must not double-answer. */
export class SeenMessages {
  private readonly ids = new Set<string>()

  constructor(private readonly cap = 5000) {}

  /** True the first time an id is seen; false on redelivery. */
  mark(id: string): boolean {
    if (this.ids.has(id)) return false
    if (this.ids.size >= this.cap) this.ids.clear()
    this.ids.add(id)
    return true
  }
}
