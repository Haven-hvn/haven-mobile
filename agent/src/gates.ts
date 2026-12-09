/**
 * "Does this address hold what each gate asks for?" — the agent-side mirror of the
 * Android `GateAccessChecker`: one batched `eth_call balanceOf(address)` per distinct
 * (chain, contract), lowest threshold per contract wins, and a gate that cannot be
 * read is ABSENT rather than false (fail-closed upstream: absent ⇒ locked).
 *
 * No web3 library: balanceOf is a four-byte selector plus one padded word, decoding
 * is a BigInt, JSON-RPC accepts a batch. Thresholds are stored on Arkiv in base
 * units, matching `balanceOf` directly without rescaling by `decimals` — exactly
 * the Android `requiredUnits` rule.
 */

/**
 * EVM chains the agent evaluates gates on, by EIP-155 id. Mirrors the app's default
 * enabled set (mainnets only; Sepolia is off unless a reader enables it in Settings):
 * a Sepolia-gated item stays locked here — fail-closed, never unlocked-by-the-agent
 * while the app feed shows it locked.
 */
export const CHAIN_RPC_DEFAULTS: Record<number, string> = {
  1: 'https://ethereum-rpc.publicnode.com',
  8453: 'https://base-rpc.publicnode.com',
  42161: 'https://arbitrum-one-rpc.publicnode.com',
  10: 'https://optimism-rpc.publicnode.com',
}

export interface TokenGateRef {
  chainId: number
  contract: string
  /** Stored threshold in base units; truncated like the Android checker. */
  threshold: number
}

/** Stable gate identity: one chain, one contract (mirrors Android `gateKey`). */
export function gateKey(chainId: number, contract: string): string {
  return `${chainId}:${contract.toLowerCase()}`
}

const SELECTOR_BALANCE_OF = '0x70a08231'

function padAddress(address: string): string | null {
  const body = address.toLowerCase().replace(/^0x/, '')
  if (!/^[0-9a-f]{40}$/.test(body)) return null
  return body.padStart(64, '0')
}

type FetchFn = (url: string, init: { method: string; headers: Record<string, string>; body: string }) =>
  Promise<{ ok: boolean; json(): Promise<unknown> }>

/**
 * Returns the set of gate keys `address` satisfies. Unknown chains and unreadable
 * contracts are simply absent from the set.
 */
export async function satisfiedGateKeys(
  address: string,
  gates: readonly TokenGateRef[],
  rpcForChain: (chainId: number) => string = (id) => CHAIN_RPC_DEFAULTS[id] ?? '',
  fetchFn: FetchFn = (url, init) => fetch(url, init) as Promise<{ ok: boolean; json(): Promise<unknown> }>,
): Promise<Set<string>> {
  const satisfied = new Set<string>()
  const padded = padAddress(address)
  if (padded === null || gates.length === 0) return satisfied

  // De-duplicate by (chain, contract), keeping the lowest threshold per contract.
  const byKey = new Map<string, TokenGateRef>()
  for (const gate of gates) {
    const key = gateKey(gate.chainId, gate.contract)
    const existing = byKey.get(key)
    if (existing === undefined || gate.threshold < existing.threshold) byKey.set(key, gate)
  }

  const byChain = new Map<number, TokenGateRef[]>()
  for (const gate of byKey.values()) {
    const list = byChain.get(gate.chainId) ?? []
    list.push(gate)
    byChain.set(gate.chainId, list)
  }

  await Promise.all([...byChain.entries()].map(async ([chainId, chainGates]) => {
    const url = rpcForChain(chainId)
    if (url.length === 0) return
    try {
      const batch = chainGates.map((gate, index) => ({
        jsonrpc: '2.0',
        id: index + 1,
        method: 'eth_call',
        params: [{ to: gate.contract, data: SELECTOR_BALANCE_OF + padded }, 'latest'],
      }))
      const response = await fetchFn(url, {
        method: 'POST',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify(batch),
      })
      if (!response.ok) return
      const body = await response.json()
      const results = Array.isArray(body) ? body : [body]
      for (const entry of results) {
        const row = entry as { id?: number; result?: string }
        const gate = chainGates[(row.id ?? 0) - 1]
        if (gate === undefined || typeof row.result !== 'string') continue
        const balance = BigInt(row.result)
        const required = BigInt(Math.trunc(gate.threshold))
        if (balance >= required) satisfied.add(gateKey(gate.chainId, gate.contract))
      }
    } catch {
      // Absent, not false: this chain's gates stay locked, everything else proceeds.
    }
  }))

  return satisfied
}
