import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { ENVELOPE_PREFIX, parseLaunchEnvelope, symbolForTitle } from '../src/envelope.js'
import { handleCommand, type HandlerDeps } from '../src/handler.js'
import type { CatalogEntry } from '../src/catalog.js'

const SENDER = '0xabc0000000000000000000000000000000000001'
const OTHER = '0xdef0000000000000000000000000000000000002'

function entry(partial: Partial<CatalogEntry['item']> & { id: string }): CatalogEntry {
  return {
    item: {
      kind: 'VIDEO',
      owner: SENDER,
      title: 'Founding Film',
      isEncrypted: false,
      createdAtBlock: 1,
      ...partial,
    },
  }
}

const ENTRIES: CatalogEntry[] = [entry({ id: 'mine' }), entry({ id: 'theirs', owner: OTHER })]

function deps(extra: Partial<HandlerDeps> = {}): HandlerDeps {
  return {
    fetchCatalog: async () => ENTRIES,
    satisfiedGateKeys: async () => new Set<string>(),
    ...extra,
  }
}

const envelopeText = (body: Record<string, unknown>) => `${ENVELOPE_PREFIX}${JSON.stringify(body)}`

describe('launch envelope parsing', () => {
  it('parses a valid launch intent and drops identity claims', () => {
    const parsed = parseLaunchEnvelope(
      envelopeText({ v: 1, intent: 'launch', itemId: 'mine', gateType: 3, sender: OTHER, recipient: OTHER }),
    )
    assert.equal(parsed?.itemId, 'mine')
    assert.equal(parsed?.gateType, 3)
    assert.equal('sender' in (parsed ?? {}), false)
  })

  it('rejects malformed envelopes', () => {
    assert.equal(parseLaunchEnvelope('launch please'), null)
    assert.equal(parseLaunchEnvelope(envelopeText({ v: 2, intent: 'launch', itemId: 'mine' })), null)
    assert.equal(parseLaunchEnvelope(envelopeText({ v: 1, intent: 'launch' })), null)
  })

  it('derives a symbol from the title', () => {
    assert.equal(symbolForTitle('Founding Film'), 'FF')
    assert.equal(symbolForTitle(''), 'OFB')
  })
})

describe('launch handling', () => {
  it('plans with the sender (not envelope claims) as recipient, plan-only without executor', async () => {
    const reply = await handleCommand(
      envelopeText({ v: 1, intent: 'launch', itemId: 'mine', gateType: 3, recipient: OTHER }),
      SENDER,
      deps(),
    )
    assert.match(reply, /New token: FF/)
    assert.match(reply, new RegExp(SENDER))
    assert.doesNotMatch(reply, new RegExp(OTHER))
    assert.match(reply, /nothing was broadcast/)
  })

  it('refuses launches for files the sender does not own', async () => {
    const reply = await handleCommand(
      envelopeText({ v: 1, intent: 'launch', itemId: 'theirs' }),
      SENDER,
      deps(),
    )
    assert.match(reply, /Launch refused/)
  })

  it('refuses when the sender wallet could not be resolved', async () => {
    const reply = await handleCommand(
      envelopeText({ v: 1, intent: 'launch', itemId: 'mine' }),
      null,
      deps(),
    )
    assert.match(reply, /fail-closed/)
  })
})
