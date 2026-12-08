import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import type { CatalogEntry } from '../src/catalog.js'
import { accessibleIdsFor, handleCommand, type HandlerDeps } from '../src/handler.js'

const SENDER = '0xabc0000000000000000000000000000000000001'
const OTHER = '0xdef0000000000000000000000000000000000002'

function entry(partial: Partial<CatalogEntry['item']> & { id: string }): CatalogEntry {
  return {
    item: {
      kind: 'VIDEO',
      owner: OTHER,
      title: `Title ${partial.id}`,
      isEncrypted: true,
      createdAtBlock: 1,
      ...partial,
    },
  }
}

const mine = entry({ id: 'mine', owner: SENDER })
const gatedOpen = entry({
  id: 'gated-open',
  title: 'Members cut',
  createdAtBlock: 5,
  gateKey: '8453:0xtoken',
})
gatedOpen.gate = { chainId: 8453, contract: '0xtoken', threshold: 1 }
const gatedLocked = entry({
  id: 'gated-locked',
  title: 'Secret premiere',
  createdAtBlock: 9,
  gateKey: '8453:0xother',
})
gatedLocked.gate = { chainId: 8453, contract: '0xother', threshold: 1 }
const clear = entry({ id: 'clear', title: 'Open charter', isEncrypted: false, createdAtBlock: 3 })

const ENTRIES: CatalogEntry[] = [mine, gatedOpen, gatedLocked, clear]

function deps(satisfied: ReadonlySet<string>): HandlerDeps {
  return {
    fetchCatalog: async () => ENTRIES,
    satisfiedGateKeys: async () => satisfied,
  }
}

describe('accessible set', () => {
  it('folds owner and satisfied gates in; everything else stays out', async () => {
    const ids = await accessibleIdsFor(SENDER, ENTRIES, deps(new Set(['8453:0xtoken'])))
    assert.deepEqual([...ids].sort(), ['gated-open', 'mine'])
  })

  it('an unknown sender holds nothing (fail-closed)', async () => {
    const ids = await accessibleIdsFor(null, ENTRIES, deps(new Set(['8453:0xtoken'])))
    assert.equal(ids.size, 0)
  })
})

describe('handleCommand feed', () => {
  it('judges each item by the sender wallet and redacts locked lines', async () => {
    const reply = await handleCommand('feed', SENDER, deps(new Set(['8453:0xtoken'])))
    const lines = reply.split('\n')
    assert.equal(lines[0], 'HAVEN_FEED/1 4')
    // Newest first by block: gated-locked(9), gated-open(5), clear(3), mine(1).
    const parsed = lines.slice(1).map(line => JSON.parse(line) as Record<string, unknown>)
    assert.deepEqual(parsed.map(p => p['id']), ['gated-locked', 'gated-open', 'clear', 'mine'])
    assert.deepEqual(Object.keys(parsed[0] as object).sort(), ['id', 'kind', 'locked'])
    assert.equal(parsed[1]?.['title'], 'Members cut')
    assert.ok(!reply.includes('Secret premiere'))
  })

  it('an unknown sender still gets ungated items, everything encrypted locked', async () => {
    const reply = await handleCommand('feed', null, deps(new Set(['8453:0xtoken'])))
    assert.ok(reply.includes('Open charter'))
    assert.ok(!reply.includes('Members cut'))
    assert.ok(!reply.includes('Secret premiere'))
  })
})

describe('handleCommand ask', () => {
  it('never matches a locked title, and never leaks it', async () => {
    const reply = await handleCommand('ask secret', SENDER, deps(new Set(['8453:0xtoken'])))
    assert.equal(reply, 'HAVEN_FEED/1 0')
  })

  it('matches unlocked titles', async () => {
    const reply = await handleCommand('ask members', SENDER, deps(new Set(['8453:0xtoken'])))
    assert.ok(reply.includes('Members cut'))
  })

  it('help and unknown commands answer with the help text', async () => {
    const d = deps(new Set())
    assert.ok((await handleCommand('help', SENDER, d)).includes('Commands:'))
    assert.ok((await handleCommand('hello', SENDER, d)).includes('Commands:'))
  })
})
