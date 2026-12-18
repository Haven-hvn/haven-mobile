/**
 * Haven XMTP agent entrypoint.
 *
 * Default transport is the **shoutbox room**: a shared XMTP group with this
 * agent seated in it (the web3-desktop Clippy model). The agent publishes
 * GunDB presence so the room's elected leader adds it to the group, joins via
 * the Gun group-window record (with the all-groups stream as backstop for
 * groups it already belongs to), and answers `feed` / `ask <words>` / `help`
 * judged by the SENDER's wallet holdings — unlocked items ship full metadata,
 * locked items ship media type only, exactly as the Android feed renders them
 * (see feed.ts for the shared rule, shoutbox.ts for the room protocol).
 *
 * `XMTP_TRANSPORT=dm` keeps the original 1:1 DM listener for local testing.
 *
 * Run:  AGENT_PRIVATE_KEY=0x… npm start        (see README.md for the full runbook)
 */

import { readFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { pathToFileURL } from 'node:url'
import { Client, ConsentState, IdentifierKind, isText } from '@xmtp/node-sdk'
import { hexToBytes } from 'viem'
import { privateKeyToAccount } from 'viem/accounts'
import { fetchCatalog, DEFAULT_ARKIV_ENDPOINT, type CatalogEntry } from './catalog.js'
import { CHAIN_RPC_DEFAULTS, satisfiedGateKeys } from './gates.js'
import { handleCommand, type HandlerDeps } from './handler.js'
import { HELP_TEXT, parseCommand } from './feed.js'
import {
  COMPANION_PROTOCOL_VERSION,
  DEFAULT_GUN_RELAY,
  groupWindowWinner,
  isExpired,
  normalizeRoomUrl,
  parseGroupWindow,
  roomKeyFor,
  walletAddressOfSender,
  SenderRateLimiter,
  SeenMessages,
  type GroupWindowRecord,
  type MemberShape,
} from './shoutbox.js'

const require = createRequire(import.meta.url)
// gun ships no types; the chain surface used here is tiny (get/put/on/map).
const Gun = require('gun') as (options: Record<string, unknown>) => any

export interface AgentConfig {
  privateKey: `0x${string}`
  env: 'production' | 'dev' | 'local'
  dbPath: string
  dbEncryptionKey?: string
  arkivEndpoint: string
  /** Optional per-chain RPC overrides, keyed by EIP-155 chain id. */
  rpcOverrides: Record<number, string>
  /** 'shoutbox' (default): seated room agent. 'dm': legacy 1:1 listener. */
  transport: 'shoutbox' | 'dm'
  /** Normalized shoutbox room URL; also the XMTP group name the agent serves. */
  roomUrl: string
  /** GunDB relay URL for presence/group discovery. */
  gunRelay: string
}

function readSecret(env: NodeJS.ProcessEnv, fileVar: string, valueVar: string): string | undefined {
  const file = env[fileVar]?.trim()
  if (file !== undefined && file.length > 0) return readFileSync(file, 'utf8').trim()
  const value = env[valueVar]?.trim()
  return value !== undefined && value.length > 0 ? value : undefined
}

export function configFromEnv(env: NodeJS.ProcessEnv = process.env): AgentConfig {
  const privateKey = readSecret(env, 'AGENT_PRIVATE_KEY_FILE', 'AGENT_PRIVATE_KEY')
  if (privateKey === undefined || !/^0x[0-9a-fA-F]{64}$/.test(privateKey)) {
    throw new Error('AGENT_PRIVATE_KEY (or AGENT_PRIVATE_KEY_FILE) must be a 0x-prefixed 32-byte hex private key')
  }
  const rawEnv = (env['XMTP_ENV'] ?? 'production').trim().toLowerCase()
  const xmptEnv = rawEnv === 'dev' ? 'dev' : rawEnv === 'local' ? 'local' : 'production'

  const rpcOverrides: Record<number, string> = {}
  const overrideKeys: Record<string, number> = {
    RPC_ETHEREUM: 1,
    RPC_BASE: 8453,
    RPC_ARBITRUM: 42161,
    RPC_OPTIMISM: 10,
    RPC_SEPOLIA: 11155111,
  }
  for (const [key, chainId] of Object.entries(overrideKeys)) {
    const value = env[key]?.trim()
    if (value !== undefined && value.length > 0) rpcOverrides[chainId] = value
  }

  return {
    privateKey: privateKey as `0x${string}`,
    env: xmptEnv,
    dbPath: env['XMTP_DB_PATH']?.trim() || './haven-agent.db3',
    dbEncryptionKey: readSecret(env, 'XMTP_DB_ENCRYPTION_KEY_FILE', 'XMTP_DB_ENCRYPTION_KEY'),
    arkivEndpoint: env['ARKIV_RPC_URL']?.trim() || DEFAULT_ARKIV_ENDPOINT,
    rpcOverrides,
    transport: (env['XMTP_TRANSPORT'] ?? 'shoutbox').trim().toLowerCase() === 'dm' ? 'dm' : 'shoutbox',
    roomUrl: normalizeRoomUrl(env['HAVEN_ROOM_URL']),
    gunRelay: env['HAVEN_GUN_RELAY']?.trim() || DEFAULT_GUN_RELAY,
  }
}

/** The EOA signer XMTP consumes: EIP-191 signatures from the operator key (viem). */
export function buildSigner(privateKey: `0x${string}`) {
  const account = privateKeyToAccount(privateKey)
  return {
    address: account.address,
    signer: {
      type: 'EOA' as const,
      getIdentifier: () => ({
        identifier: account.address.toLowerCase(),
        identifierKind: IdentifierKind.Ethereum,
      }),
      signMessage: async (message: string): Promise<Uint8Array> =>
        hexToBytes(await account.signMessage({ message })),
    },
  }
}

export function buildDeps(config: AgentConfig): HandlerDeps {
  return {
    launch: async plan => {
      const padId = process.env['BANKR_LAUNCHPAD_ID']?.trim()
      if (padId === undefined || padId.length === 0) {
        return 'Launch execution is not configured on this agent (BANKR_LAUNCHPAD_ID unset), so nothing was broadcast.'
      }
      const sdk = (await import('@bankr/launch-sdk')) as any
      const { createWalletClient, http } = await import('viem')
      const account = privateKeyToAccount(config.privateKey)
      const chainId = plan.chain === 'base' ? 8453 : plan.chain === 'arbitrum' || plan.chain === 'arbitrum-one' ? 42161 : 8453
      const rpcUrl = config.rpcOverrides[chainId] ?? CHAIN_RPC_DEFAULTS[chainId]
      const walletClient = createWalletClient({
        account,
        transport: http(rpcUrl !== '' ? rpcUrl : undefined),
      } as any)
      const client = sdk.createLaunchClient({ chain: plan.chain ?? 'base', walletClient })
      const input: Record<string, unknown> = {
        name: plan.title,
        symbol: plan.symbol,
        launcher: account.address,
        launchpadId: padId,
        feeRecipients: [{ address: plan.recipient, shareBps: 10_000 }],
      }
      const planned = await client.plan(input)
      const predicted = (planned as any)?.token ?? (planned as any)?.predictedToken ?? 'unknown'
      if (process.env['BANKR_CONFIRM'] !== 'execute-launch') {
        return `Dry-run planned: token would be ${String(predicted)}. Set BANKR_CONFIRM=execute-launch on the agent to broadcast.`
      }
      const result = await client.launch(input)
      return `Launched: ${JSON.stringify(result).slice(0, 400)}`
    },
    fetchCatalog: () => fetchCatalog(config.arkivEndpoint),
    satisfiedGateKeys: async (address: string, entries: readonly CatalogEntry[]) => {
      const gates = entries.flatMap(entry => (entry.gate !== undefined ? [entry.gate] : []))
      return satisfiedGateKeys(address, gates, chainId =>
        config.rpcOverrides[chainId] ?? CHAIN_RPC_DEFAULTS[chainId] ?? '',
      )
    },
  }
}

async function createClient(config: AgentConfig) {
  const { address, signer } = buildSigner(config.privateKey)
  const client = await Client.create(signer, {
    env: config.env,
    dbPath: config.dbPath,
    ...(config.dbEncryptionKey !== undefined
      ? { dbEncryptionKey: hexToBytes(config.dbEncryptionKey as `0x${string}`) }
      : {}),
  })
  return { address: address.toLowerCase(), client }
}

const sleep = (ms: number): Promise<void> => new Promise(resolve => setTimeout(resolve, ms))

/** Legacy 1:1 DM listener (`XMTP_TRANSPORT=dm`). Personal agent, not a room. */
async function startDm(config: AgentConfig, deps: HandlerDeps): Promise<void> {
  const { address, client } = await createClient(config)
  console.log(`haven-agent: DM listening as ${address} (inbox ${client.inboxId}, env ${config.env})`)

  // Serialize replies so a chatty catalogue scan never interleaves two answers.
  let tail: Promise<void> = Promise.resolve()

  const stream = await client.conversations.streamAllMessages({
    consentStates: [ConsentState.Allowed, ConsentState.Unknown],
    onValue: (message) => {
      tail = tail.then(async () => {
        if (message.senderInboxId === client.inboxId) return
        if (!isText(message)) return
        const text = String(message.content ?? '').trim()
        if (text.length === 0) return

        const conversation = await client.conversations.getConversationById(message.conversationId)
        if (conversation === undefined) return

        let senderAddress: string | null = null
        try {
          const members = (await conversation.members()) as unknown as MemberShape[]
          senderAddress = walletAddressOfSender(members, message.senderInboxId)
        } catch {
          senderAddress = null
        }

        let reply: string
        try {
          reply = await handleCommand(text, senderAddress, deps)
        } catch (error) {
          console.error('haven-agent: command failed', error)
          reply = HELP_TEXT
        }
        await conversation.sendText(reply)
      }).catch((error: unknown) => {
        console.error('haven-agent: message handling failed', error)
      })
      return undefined
    },
    onError: (error: Error) => {
      console.error('haven-agent: stream error', error)
    },
  })

  const shutdown = async (): Promise<void> => {
    await stream.end().catch(() => undefined)
    process.exit(0)
  }
  process.on('SIGINT', () => void shutdown())
  process.on('SIGTERM', () => void shutdown())
}

/**
 * Shoutbox room agent. One XMTP client seated in the room group:
 * GunDB presence (so the leader adds us), group-window subscription (so we
 * learn each new group id), per-group attach + stream, and the all-groups
 * stream as backstop. Answers only exact-token `feed`/`ask`/`help` lines —
 * room chatter and other agents' triggers (e.g. `@agent`) pass silently.
 */
async function startShoutbox(config: AgentConfig, deps: HandlerDeps): Promise<void> {
  const { address, client } = await createClient(config)
  const roomKey = roomKeyFor(config.roomUrl)
  console.log(
    `haven-agent: shoutbox seated as ${address} (inbox ${client.inboxId}, env ${config.env}, ` +
    `room ${config.roomUrl}, relay ${config.gunRelay})`,
  )

  const gun = Gun({ peers: [config.gunRelay], localStorage: false, radisk: false })
  const root = gun.get('shoutbox-v1')
  const selfPresence = root.get('presence').get(roomKey).get(client.inboxId)

  let relayConnected = false
  const publishPresence = (): void => {
    selfPresence.put(
      {
        inboxId: client.inboxId,
        address,
        ts: Date.now(),
        status: 'online',
        protocolVersion: COMPANION_PROTOCOL_VERSION,
        xmtpEnv: config.env,
      },
      (ack: { err?: unknown } | undefined) => {
        if (!relayConnected && ack !== undefined && ack.err === undefined) {
          relayConnected = true
          console.log('haven-agent: gun relay accepted presence')
        }
      },
    )
  }
  publishPresence()
  setTimeout(publishPresence, 1_000)
  setTimeout(publishPresence, 3_000)
  const heartbeat = setInterval(publishPresence, 10_000)

  // Serialized handling queue: one catalogue scan at a time, replies never interleave.
  let tail: Promise<void> = Promise.resolve()
  const enqueue = (task: () => Promise<void>): void => {
    tail = tail.then(task).catch((error: unknown) => {
      console.error('haven-agent: message handling failed', error)
    })
  }

  const seen = new SeenMessages()
  const limiter = new SenderRateLimiter()
  // conversationId -> (senderInboxId -> wallet). Nulls are not cached: a member
  // who joined after the cache filled must resolve on the next attempt.
  const memberCache = new Map<string, Map<string, string>>()

  async function resolveSenderWallet(
    conversation: any,
    conversationId: string,
    senderInboxId: string,
  ): Promise<string | null> {
    const cached = memberCache.get(conversationId)?.get(senderInboxId)
    if (cached !== undefined) return cached
    let resolved: string | null = null
    try {
      const members = (await conversation.members()) as unknown as MemberShape[]
      resolved = walletAddressOfSender(members, senderInboxId)
    } catch {
      resolved = null
    }
    if (resolved !== null) {
      let perGroup = memberCache.get(conversationId)
      if (perGroup === undefined) {
        perGroup = new Map()
        memberCache.set(conversationId, perGroup)
      }
      if (memberCache.size > 256) memberCache.clear()
      perGroup.set(senderInboxId, resolved)
    }
    return resolved
  }

  async function handleGroupMessage(conversation: any, message: any): Promise<void> {
    if (message.senderInboxId === client.inboxId) return
    if (!isText(message)) return
    const text = String(message.content ?? '').trim()
    if (text.length === 0) return
    if (!seen.mark(String(message.id))) return

    const groupName: unknown = conversation.name
    if (typeof groupName !== 'string' || groupName !== config.roomUrl) return

    // Cheap pre-filter before any catalogue/gate RPC: room chatter stays free.
    if (parseCommand(text).name === 'unknown') return
    if (!limiter.allow(String(message.senderInboxId), Date.now())) return

    const senderAddress = await resolveSenderWallet(
      conversation,
      String(message.conversationId),
      String(message.senderInboxId),
    )
    let reply: string
    try {
      reply = await handleCommand(text, senderAddress, deps)
    } catch (error) {
      console.error('haven-agent: command failed', error)
      reply =
        'OpenFileBot hit a temporary backend error while handling that request ' +
        '(the catalogue or RPC did not answer in time). Please try again in a moment.'
    }
    await conversation.sendText(reply)
  }

  // --- Gun group-window subscription + join polling (desktop §3.2 mirror) ---
  let activeWindow: GroupWindowRecord | null = null
  let attachedGroupId: string | null = null
  let attachingGroupId: string | null = null
  let groupStream: { end: () => Promise<unknown> } | null = null

  async function attachGroup(conversation: any, groupId: string): Promise<void> {
    if (attachedGroupId === groupId || attachingGroupId === groupId) return
    attachingGroupId = groupId
    try {
      if (groupStream !== null) {
        await groupStream.end().catch(() => undefined)
        groupStream = null
      }
      await conversation.sync().catch(() => undefined)
      await sleep(900)
      await conversation.publishMessages().catch(() => undefined)
      await conversation.sync().catch(() => undefined)
      memberCache.delete(groupId)

      groupStream = await conversation.stream({
        disableSync: true,
        onValue: (message: any) => {
          enqueue(() => handleGroupMessage(conversation, message))
          return undefined
        },
        onError: (error: Error) => console.error('haven-agent: group stream error', error),
      })
      attachedGroupId = groupId
      attachingGroupId = null
      console.log(`haven-agent: attached to room group ${groupId}`)

      // Catch-up merge after the stream is live (desktop's 1.4 s settle).
      await sleep(1_400)
      try {
        const history = await conversation.messages()
        for (const message of history) {
          enqueue(() => handleGroupMessage(conversation, message))
        }
      } catch {
        // History is best-effort; the live stream is the source of truth.
      }
    } catch (error) {
      attachingGroupId = null
      console.error('haven-agent: attach failed', error)
    }
  }

  async function joinPoll(groupId: string): Promise<void> {
    for (let attempt = 0; attempt < 10; attempt++) {
      if (activeWindow?.groupId !== groupId) return // superseded by a winner change
      try {
        await client.conversations.sync()
        const conversation: any = await client.conversations.getConversationById(groupId)
        if (conversation !== undefined && typeof conversation.sendText === 'function') {
          await attachGroup(conversation, groupId)
          return
        }
      } catch {
        // Not a member yet — the leader adds us after seeing presence; keep polling.
      }
      await sleep(2_000)
    }
    console.log(`haven-agent: group ${groupId} not joined yet (leader may not have added us)`)
  }

  root.get('groups').get(roomKey).on((data: Record<string, unknown> | null) => {
    if (data === null || typeof data !== 'object') return
    const incoming = parseGroupWindow(data, Date.now())
    if (incoming === null || isExpired(incoming, Date.now())) return
    const winner = activeWindow === null ? incoming : groupWindowWinner(activeWindow, incoming)
    if (winner.groupId === activeWindow?.groupId && winner.epoch === activeWindow?.epoch) return
    activeWindow = winner
    console.log(`haven-agent: group window epoch ${winner.epoch} group ${winner.groupId}`)
    void joinPoll(winner.groupId)
  })

  // Presence subscription: warms the relay's subscriber set and tracks peers.
  // The agent never campaigns for leader — desktop clients own group creation.
  root.get('presence').get(roomKey).map().on(() => undefined)

  // Backstop stream: groups we already belong to (e.g. record expired, agent
  // restarted) still reach us here; the name filter + seen-set keep it exact.
  const allGroupsStream = await client.conversations.streamAllGroupMessages({
    consentStates: [ConsentState.Allowed, ConsentState.Unknown],
    onValue: (message) => {
      enqueue(async () => {
        const conversation: any = await client.conversations.getConversationById(message.conversationId)
        if (conversation !== undefined) await handleGroupMessage(conversation, message)
      })
      return undefined
    },
    onError: (error: Error) => {
      console.error('haven-agent: all-groups stream error', error)
    },
  })

  const shutdown = async (): Promise<void> => {
    clearInterval(heartbeat)
    try {
      selfPresence.put({ ts: 0, status: 'offline' })
    } catch {
      // best-effort
    }
    if (groupStream !== null) await groupStream.end().catch(() => undefined)
    await allGroupsStream.end().catch(() => undefined)
    process.exit(0)
  }
  process.on('SIGINT', () => void shutdown())
  process.on('SIGTERM', () => void shutdown())
}

export async function main(): Promise<void> {
  const config = configFromEnv()
  const deps = buildDeps(config)
  if (config.transport === 'dm') {
    await startDm(config, deps)
  } else {
    await startShoutbox(config, deps)
  }
}

const isMain =
  process.argv[1] !== undefined && import.meta.url === pathToFileURL(process.argv[1]).href
if (isMain) {
  main().catch((error: unknown) => {
    console.error('haven-agent: failed to start', error)
    process.exit(1)
  })
}
