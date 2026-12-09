/**
 * The public catalogue, read straight from the Arkiv node — the same paged
 * `arkiv_query` walk the Android app performs (`core-arkiv`), drip groups
 * included: without them, premieres never appear in shoutbox feed replies.
 *
 * Row decoding mirrors `normalizeRpcEntity` + `toMediaItem` in ArkivClientImpl:
 * system fields (key/owner/creator/createdAt block height) first, the attributes
 * array merged decoded, then the hex-JSON payload merged over the top — the piece
 * CID, gate blobs and locator fields live in the payload, not the attributes.
 */

import type { CatalogItem, MediaKindName } from './feed.js'
import { gateKey, type TokenGateRef } from './gates.js'

export const DEFAULT_ARKIV_ENDPOINT = 'https://rpc.rabdi.db-chain.testnet.arkiv.network'

const HAVEN_GROUPS_QUERY =
  "grp = str('haven.video.full') OR grp = str('haven.video.drip.series') OR " +
  "grp = str('haven.video.drip.part') OR grp = str('haven.audio.full') OR " +
  "grp = str('haven.image.full') OR grp = str('haven.text.full') OR grp = str('haven.file.full')"

const PAGE_SIZE = 100
const MAX_PAGES = 50

/** A catalogue item plus the token gate (if any) a holdings check must evaluate for it. */
export interface CatalogEntry {
  item: CatalogItem
  gate?: TokenGateRef
}

type JsonRecord = Record<string, unknown>

function asRecord(value: unknown): JsonRecord | null {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
    ? (value as JsonRecord)
    : null
}

function asString(value: unknown): string | undefined {
  return typeof value === 'string' && value.length > 0 ? value : undefined
}

function asNumber(value: unknown): number | undefined {
  if (typeof value === 'number' && Number.isFinite(value)) return value
  if (typeof value === 'string') {
    const n = Number(value)
    return Number.isFinite(n) ? n : undefined
  }
  return undefined
}

/** Node attribute values arrive JSON-typed; numeric wire tags may still be strings. */
function decodeAttrValue(type: string | undefined, value: unknown): unknown {
  if (
    (type === 'i32' || type === 'u64' || type === 'u256' || type === 'dec') &&
    typeof value === 'string'
  ) {
    const n = Number(value)
    return Number.isFinite(n) ? n : value
  }
  return value
}

function hexToUtf8(hex: string): string | null {
  const clean = hex.trim().replace(/^0x/, '')
  if (clean.length === 0 || clean.length % 2 !== 0 || !/^[0-9a-fA-F]+$/.test(clean)) return null
  try {
    return Buffer.from(clean, 'hex').toString('utf8')
  } catch {
    return null
  }
}

/** Mirrors `normalizeRpcEntity`: system fields, attributes, payload merge (identity wins). */
export function normalizeRow(raw: JsonRecord): JsonRecord {
  const out: JsonRecord = {}
  const key = asString(raw['key']) ?? asString(raw['$key']) ?? asString(raw['entityKey'])
  if (key !== undefined) {
    out['id'] = key
    out['key'] = key
    out['entityKey'] = key
  }
  const owner = asString(raw['owner']) ?? asString(raw['$owner'])
  if (owner !== undefined) out['owner'] = owner
  const creator = asString(raw['creator']) ?? asString(raw['$creator'])
  if (creator !== undefined) out['creator'] = creator
  const createdAtBlock = asNumber(raw['createdAt']) ?? asNumber(raw['$createdAt'])
  if (createdAtBlock !== undefined) out['createdAtBlock'] = createdAtBlock
  const expiresAtBlock = asNumber(raw['expiresAt']) ?? asNumber(raw['$expiresAt'])
  if (expiresAtBlock !== undefined) out['expiresAtBlock'] = expiresAtBlock

  const attributes = raw['attributes']
  if (Array.isArray(attributes)) {
    for (const entry of attributes) {
      const record = asRecord(entry)
      if (record === null) continue
      const name = asString(record['name'])
      if (name === undefined) continue
      const value = decodeAttrValue(asString(record['type']), record['value'])
      if (value !== undefined) out[name] = value
    }
  }

  const payloadHex = asString(out['payload']) ?? asString(raw['payload'])
  const payloadText = payloadHex !== undefined ? hexToUtf8(payloadHex) : null
  if (payloadText !== null && payloadText.trim().length > 0) {
    out['payloadJson'] = payloadText
    let parsed: unknown = null
    try {
      parsed = JSON.parse(payloadText)
    } catch {
      parsed = null
    }
    const payload = asRecord(parsed)
    if (payload !== null) {
      const reserved = new Set(['id', 'key', 'entityKey', 'owner', 'creator', 'creatorAddress'])
      for (const [name, value] of Object.entries(payload)) {
        if (!reserved.has(name)) out[name] = value
      }
    }
  }
  if (creator !== undefined) out['creatorAddress'] = creator
  return out
}

/** HavenChain.parse mirror: EIP-155 ids, CAIP-2, bare ids, and the canonical/human names. */
export function parseChainId(raw: unknown): number | undefined {
  if (typeof raw === 'number') return raw
  if (typeof raw !== 'string') return undefined
  const value = raw.trim().toLowerCase().replace(/^eip155:/, '')
  const numeric = Number(value)
  if (Number.isFinite(numeric) && /^[0-9]+$/.test(value)) return numeric
  const names: Record<string, number> = {
    ethmainnet: 1, ethereum: 1, eth: 1, mainnet: 1, 'eth-mainnet': 1,
    basemainnet: 8453, base: 8453, 'base-mainnet': 8453,
    arbitrumone: 42161, arbitrum: 42161, arb: 42161, 'arbitrum-one': 42161,
    optimismmainnet: 10, optimism: 10, op: 10, 'optimism-mainnet': 10,
    ethsepolia: 11155111, sepolia: 11155111, 'eth-sepolia': 11155111,
  }
  return names[value]
}

/**
 * Shared MIME enum (ARKIV_FORMAT 2.0.0 §MIME enum — mirrors Android `mimeEnumToMime`):
 * the `mime` attribute stores the enum int; gateway-reshaped rows may carry a string.
 */
const MIME_ENUM: Record<number, string> = {
  1: 'video/mp4',
  2: 'video/webm',
  3: 'video/quicktime',
  4: 'audio/mpeg',
  5: 'audio/wav',
  6: 'audio/ogg',
  7: 'image/png',
  8: 'image/jpeg',
  9: 'image/webp',
  10: 'image/gif',
  11: 'image/svg+xml',
  12: 'text/plain',
  13: 'text/markdown',
  14: 'application/pdf',
}

function mimeFromEnum(value: unknown): string | undefined {
  return typeof value === 'number' ? MIME_ENUM[value] : undefined
}

/**
 * Mirrors Android `MediaKindResolver` priority: a known mime wins (pdf is the only
 * DOCUMENT mime; text/* has no DOCUMENT branch there and falls through), then the
 * publisher's group. The app's extension step has no agent equivalent (no filename
 * on the row), so group-mapped text/file rows land on FILE exactly as they do in-app.
 */
function kindFromGroup(grp: string | undefined, mimeType: string | undefined): MediaKindName {
  const mime = mimeType?.toLowerCase() ?? ''
  if (mime.startsWith('video/')) return 'VIDEO'
  if (mime.startsWith('audio/')) return 'AUDIO'
  if (mime.startsWith('image/')) return 'IMAGE'
  if (mime === 'application/pdf') return 'DOCUMENT'
  switch (grp) {
    case 'haven.video.full':
    case 'haven.video.drip.series':
    case 'haven.video.drip.part':
      return 'VIDEO'
    case 'haven.audio.full':
      return 'AUDIO'
    case 'haven.image.full':
      return 'IMAGE'
    default:
      return 'FILE'
  }
}

/** The gate blob arrives as a JSON string attribute or a decoded payload object. */
function gateBlobOf(row: JsonRecord): JsonRecord | null {
  const direct = asRecord(row['gate'])
  if (direct !== null) return direct
  const text = asString(row['gate'])
  if (text === undefined || text.trim().length === 0) return null
  try {
    return asRecord(JSON.parse(text))
  } catch {
    return null
  }
}

/** Decodes one normalized row into a catalogue entry; null for rows with no id. */
export function rowToEntry(row: JsonRecord): CatalogEntry | null {
  const id = asString(row['id']) ?? asString(row['key']) ?? asString(row['entityKey'])
  if (id === undefined) return null

  const mimeType =
    asString(row['mime']) ?? mimeFromEnum(row['mime']) ??
    asString(row['mimeType']) ?? asString(row['contentMimeType']) ?? asString(row['ct'])
  const grp = asString(row['grp'])
  const pieceCid = asString(row['piece']) ?? asString(row['pieceCid'])
  const rootCid = asString(row['fcid']) ?? asString(row['filecoinCid'])

  const gateBlob = gateBlobOf(row)
  const chainId = parseChainId(row['gate_chain'] ?? row['gateChain'] ?? row['chain'])
  const contract =
    asString(row['gateTokenAddress']) ?? asString(row['gate_token']) ?? asString(row['tokenAddress'])
  const threshold = asNumber(row['gateThreshold'] ?? row['gate_threshold'] ?? row['threshold']) ?? 1

  const gate: TokenGateRef | undefined =
    chainId !== undefined && contract !== undefined
      ? { chainId, contract, threshold }
      : undefined

  const item: CatalogItem = {
    id,
    kind: kindFromGroup(grp, mimeType),
    owner: (asString(row['owner']) ?? '').toLowerCase(),
    title: asString(row['title']) ?? 'Untitled',
    ...(asString(row['description']) !== undefined ? { description: asString(row['description']) } : {}),
    ...(mimeType !== undefined ? { mimeType } : {}),
    ...(asNumber(row['size']) !== undefined ? { sizeBytes: asNumber(row['size']) } : {}),
    ...(asNumber(row['createdAtBlock']) !== undefined ? { createdAtBlock: asNumber(row['createdAtBlock']) } : {}),
    ...(() => {
      const raw = asString(row['created_at']) ?? asString(row['createdAtText'])
      const ms = raw !== undefined ? Date.parse(raw) : NaN
      return Number.isFinite(ms) ? { createdAtMs: ms } : {}
    })(),
    ...((pieceCid ?? rootCid) !== undefined ? { pieceCid: pieceCid ?? rootCid } : {}),
    ...(asNumber(row['dur_s']) !== undefined ? { durationSeconds: asNumber(row['dur_s']) } : {}),
    // Gate presence decides encryption (2.0 carries no is_encrypted flag) — a
    // non-empty gate blob is encrypted content, whatever variant it seals.
    isEncrypted: gateBlob !== null && Object.keys(gateBlob).length > 0,
    ...(gate !== undefined ? { gateKey: gateKey(gate.chainId, gate.contract) } : {}),
  }
  return { item, ...(gate !== undefined ? { gate } : {}) }
}

/** Builds one `arkiv_query` JSON-RPC body in the exact `@arkiv-network/sdk` 1.x wire shape. */
export function buildQueryBody(query: string, limit: number, cursor: string | null): string {
  const options: JsonRecord = {
    select: {
      key: true,
      owner: true,
      creator: true,
      createdAt: true,
      updatedAt: false,
      expiresAt: true,
      creationFlags: false,
      attributeSchema: false,
      attributes: true,
    },
    limit: '0x' + limit.toString(16),
  }
  if (cursor !== null) options['cursor'] = cursor
  return JSON.stringify({
    jsonrpc: '2.0',
    id: 1,
    method: 'arkiv_query',
    params: [query, options],
  })
}

type FetchFn = (url: string, init: { method: string; headers: Record<string, string>; body: string }) =>
  Promise<{ ok: boolean; status: number; json(): Promise<unknown> }>

/**
 * Walks the whole Haven catalogue in one paged pass. Expired rows (expiry block at
 * or behind the head the node reports) are dropped, like the Android scan.
 */
export async function fetchCatalog(
  endpoint: string = DEFAULT_ARKIV_ENDPOINT,
  fetchFn: FetchFn = (url, init) => fetch(url, init) as Promise<{ ok: boolean; status: number; json(): Promise<unknown> }>,
): Promise<CatalogEntry[]> {
  const byId = new Map<string, CatalogEntry>()
  let cursor: string | null = null
  let headBlock: number | undefined

  for (let page = 0; page < MAX_PAGES; page += 1) {
    const response = await fetchFn(endpoint, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: buildQueryBody(HAVEN_GROUPS_QUERY, PAGE_SIZE, cursor),
    })
    if (!response.ok) throw new Error(`Arkiv query failed (${response.status})`)
    const envelope = asRecord(await response.json())
    const result = asRecord(envelope?.['result'])
    if (result === null) {
      const error = asRecord(envelope?.['error'])
      throw new Error(`Arkiv rejected the query (${asString(error?.['message']) ?? 'unknown error'})`)
    }
    const head = asNumber(result['blockNumber'])
    if (head !== undefined) headBlock = head

    const rows = Array.isArray(result['data']) ? result['data'] : []
    for (const rawRow of rows) {
      const record = asRecord(rawRow)
      if (record === null) continue
      const normalized = normalizeRow(record)
      const expiresAtBlock = asNumber(normalized['expiresAtBlock'])
      if (expiresAtBlock !== undefined && headBlock !== undefined && expiresAtBlock <= headBlock) continue
      const entry = rowToEntry(normalized)
      if (entry !== null && !byId.has(entry.item.id)) byId.set(entry.item.id, entry)
    }

    const next = asString(result['cursor'])
    cursor = next !== undefined ? next : null
    if (cursor === null) break
  }

  return [...byId.values()]
}
