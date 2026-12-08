/**
 * Haven XMTP agent entrypoint.
 *
 * One long-lived XMTP client (the operator's EOA from `AGENT_PRIVATE_KEY`) answering
 * DMs: `feed`, `ask <words>`, `help`. Every reply is judged by the SENDER's wallet
 * holdings — the sender is the connected wallet whose XMTP identity signed the DM —
 * so unlocked items ship full metadata and locked items ship media type only,
 * exactly as the Android feed renders them (see feed.ts for the shared rule).
 *
 * Run:  AGENT_PRIVATE_KEY=0x… npm start        (see README.md for the full runbook)
 */

import { pathToFileURL } from 'node:url'
import { Client, ConsentState, IdentifierKind, isText } from '@xmtp/node-sdk'
import { hexToBytes } from 'viem'
import { privateKeyToAccount } from 'viem/accounts'
import { fetchCatalog, DEFAULT_ARKIV_ENDPOINT, type CatalogEntry } from './catalog.js'
import { CHAIN_RPC_DEFAULTS, satisfiedGateKeys } from './gates.js'
import { handleCommand, type HandlerDeps } from './handler.js'
import { HELP_TEXT } from './feed.js'

export interface AgentConfig {
  privateKey: `0x${string}`
  env: 'production' | 'dev' | 'local'
  dbPath: string
  dbEncryptionKey?: string
  arkivEndpoint: string
  /** Optional per-chain RPC overrides, keyed by EIP-155 chain id. */
  rpcOverrides: Record<number, string>
}

export function configFromEnv(env: NodeJS.ProcessEnv = process.env): AgentConfig {
  const privateKey = env['AGENT_PRIVATE_KEY']?.trim()
  if (privateKey === undefined || !/^0x[0-9a-fA-F]{64}$/.test(privateKey)) {
    throw new Error('AGENT_PRIVATE_KEY must be a 0x-prefixed 32-byte hex private key')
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
    dbEncryptionKey: env['XMTP_DB_ENCRYPTION_KEY']?.trim() || undefined,
    arkivEndpoint: env['ARKIV_RPC_URL']?.trim() || DEFAULT_ARKIV_ENDPOINT,
    rpcOverrides,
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

interface MemberShape {
  inboxId?: string
  identities?: { identifier?: string; identifierKind?: unknown }[]
}

/**
 * Resolves a DM peer's wallet address from the conversation members: the member that
 * is not this client, carrying an Ethereum identifier. Returns null when the SDK
 * shape surprises us — the handler then fails closed (all encrypted items locked).
 */
export function walletAddressOfPeer(
  members: readonly MemberShape[],
  ownInboxId: string,
): string | null {
  for (const member of members) {
    if (member.inboxId !== undefined && member.inboxId === ownInboxId) continue
    for (const identity of member.identities ?? []) {
      const identifier = identity.identifier
      if (identifier !== undefined && /^0x[0-9a-fA-F]{40}$/.test(identifier)) {
        return identifier.toLowerCase()
      }
    }
  }
  return null
}

export function buildDeps(config: AgentConfig): HandlerDeps {
  return {
    fetchCatalog: () => fetchCatalog(config.arkivEndpoint),
    satisfiedGateKeys: async (address: string, entries: readonly CatalogEntry[]) => {
      const gates = entries.flatMap(entry => (entry.gate !== undefined ? [entry.gate] : []))
      return satisfiedGateKeys(address, gates, chainId =>
        config.rpcOverrides[chainId] ?? CHAIN_RPC_DEFAULTS[chainId] ?? '',
      )
    },
  }
}

export async function main(): Promise<void> {
  const config = configFromEnv()
  const { address, signer } = buildSigner(config.privateKey)
  const deps = buildDeps(config)

  const client = await Client.create(signer, {
    env: config.env,
    dbPath: config.dbPath,
    ...(config.dbEncryptionKey !== undefined
      ? { dbEncryptionKey: hexToBytes(config.dbEncryptionKey as `0x${string}`) }
      : {}),
  })
  console.log(`haven-agent: listening as ${address.toLowerCase()} (inbox ${client.inboxId}, env ${config.env})`)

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
          const members = (await conversation.members()) as MemberShape[]
          senderAddress = walletAddressOfPeer(members, client.inboxId)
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

const isMain =
  process.argv[1] !== undefined && import.meta.url === pathToFileURL(process.argv[1]).href
if (isMain) {
  main().catch((error: unknown) => {
    console.error('haven-agent: failed to start', error)
    process.exit(1)
  })
}
