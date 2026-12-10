/**
 * HAVEN_ENVELOPE/1 — structured intent messages over the text transport.
 *
 * The shoutbox wire is plain XMTP text (group.send), so structured intents
 * ride as one prefixed JSON line. The Android client builds these (Watch ->
 * Agent tab prefill); the agent parses them instead of asking the sender
 * follow-up questions in chat.
 *
 * SECURITY RULE: nothing identity-bearing is trusted from the envelope. The
 * sender's wallet comes from the transport (inbox -> wallet resolution in
 * agent.ts); the launch recipient/fee-share is ALWAYS that resolved sender,
 * never an address claimed inside the JSON. Envelope fields are hints about
 * the item/intent only, and every launch is re-validated against the
 * catalogue (sender must own the item) before anything is planned/executed.
 */

export const ENVELOPE_PREFIX = 'HAVEN_ENVELOPE/1 '

export interface LaunchEnvelope {
  v: 1
  intent: 'launch'
  /** Catalogue entity id (Arkiv key) of the file to gate. */
  itemId: string
  title?: string
  /** Arkiv gate_type: 1 per-file, 3 per-epoch (dataDAO), 4 per-marketcap premiere. */
  gateType?: 1 | 3 | 4
  /** Existing gate token, when the file is being re-gated; absent = launch a new one. */
  gateToken?: string
  /** Chain spelling (e.g. "base", "arbitrum-one"); executor default otherwise. */
  chain?: string
  /** Base units a wallet must hold to unlock (as stored on Arkiv), decimal string. */
  requiredUnits?: string
}

const ADDRESS_RE = /^0x[0-9a-fA-F]{40}$/
const DECIMAL_RE = /^[0-9]+$/

export function parseLaunchEnvelope(text: string): LaunchEnvelope | null {
  const trimmed = text.trim()
  if (!trimmed.startsWith(ENVELOPE_PREFIX)) return null
  let raw: unknown
  try {
    raw = JSON.parse(trimmed.slice(ENVELOPE_PREFIX.length))
  } catch {
    return null
  }
  if (typeof raw !== 'object' || raw === null) return null
  const o = raw as Record<string, unknown>
  if (o['v'] !== 1 || o['intent'] !== 'launch') return null
  const itemId = o['itemId']
  if (typeof itemId !== 'string' || itemId.length === 0 || itemId.length > 256) return null
  const gateTypeRaw = o['gateType']
  const gateType =
    gateTypeRaw === 1 || gateTypeRaw === 3 || gateTypeRaw === 4 ? gateTypeRaw : undefined
  const gateTokenRaw = o['gateToken']
  const gateToken =
    typeof gateTokenRaw === 'string' && ADDRESS_RE.test(gateTokenRaw) ? gateTokenRaw : undefined
  const requiredRaw = o['requiredUnits']
  const requiredUnits =
    typeof requiredRaw === 'string' && DECIMAL_RE.test(requiredRaw) ? requiredRaw : undefined
  const titleRaw = o['title']
  const chainRaw = o['chain']
  return {
    v: 1,
    intent: 'launch',
    itemId,
    ...(typeof titleRaw === 'string' && titleRaw.length > 0 && titleRaw.length <= 200
      ? { title: titleRaw }
      : {}),
    ...(gateType !== undefined ? { gateType } : {}),
    ...(gateToken !== undefined ? { gateToken } : {}),
    ...(typeof chainRaw === 'string' && chainRaw.length > 0 && chainRaw.length <= 64
      ? { chain: chainRaw }
      : {}),
    ...(requiredUnits !== undefined ? { requiredUnits } : {}),
  }
}

/** Plan handed to the executor (Bankr in agent.ts); recipient fields are server-derived. */
export interface LaunchPlan {
  itemId: string
  title: string
  symbol: string
  gateType: 1 | 3 | 4
  chain?: string
  existingGateToken?: string
  requiredUnits?: string
  /** The requesting sender (transport-resolved): fee-share + vesting recipient. */
  recipient: string
}

/** Display symbol from a title: word initials, A-Z0-9, max 6, fallback "OFB". */
export function symbolForTitle(title: string): string {
  const letters = title
    .split(/[^A-Za-z0-9]+/)
    .filter(w => w.length > 0)
    .map(w => w[0]!.toUpperCase())
    .join('')
    .slice(0, 6)
  return letters.length > 0 ? letters : 'OFB'
}
