import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import {
  buildQueryBody,
  normalizeRow,
  parseChainId,
  rowToEntry,
} from '../src/catalog.js'
import { satisfiedGateKeys } from '../src/gates.js'

function payloadHex(obj: Record<string, unknown>): string {
  return '0x' + Buffer.from(JSON.stringify(obj), 'utf8').toString('hex')
}

describe('normalizeRow', () => {
  it('merges system fields, attributes and the hex payload (payload wins)', () => {
    const row = normalizeRow({
      key: 'k1',
      owner: '0xABC',
      creator: '0xABC',
      createdAt: 123,
      attributes: [
        { name: 'grp', type: 'str', value: 'haven.video.full' },
        { name: 'title', type: 'str', value: 'Attr title' },
      ],
      payload: payloadHex({ title: 'Payload title', piece: 'bafkzcib1', gate: { encryptedAesKey: 'x' } }),
    })
    assert.equal(row['id'], 'k1')
    assert.equal(row['owner'], '0xABC')
    assert.equal(row['createdAtBlock'], 123)
    assert.equal(row['title'], 'Payload title')
    assert.equal(row['piece'], 'bafkzcib1')
  })

  it('a malformed payload does not throw the row away', () => {
    const row = normalizeRow({
      key: 'k2',
      owner: '0xabc',
      attributes: [{ name: 'title', type: 'str', value: 'Kept' }],
      payload: '0xzz',
    })
    assert.equal(row['title'], 'Kept')
  })
})

describe('rowToEntry', () => {
  it('decodes a gated video with an evaluable token gate', () => {
    const entry = rowToEntry({
      id: 'k1',
      owner: '0xdef',
      grp: 'haven.video.full',
      title: 'Gated',
      mime: 'video/mp4',
      gate_chain: 8453,
      gate_token: '0xToken',
      gate_threshold: 1,
      gate: { encryptedAesKey: 'sealed' },
      piece: 'bafkzcib1',
      createdAtBlock: 55,
    })
    assert.ok(entry !== null)
    assert.equal(entry.item.kind, 'VIDEO')
    assert.equal(entry.item.isEncrypted, true)
    assert.equal(entry.item.gateKey, '8453:0xtoken')
    assert.deepEqual(entry.gate, { chainId: 8453, contract: '0xToken', threshold: 1 })
  })

  it('ungated rows are clear content with no gate key', () => {
    const entry = rowToEntry({
      id: 'k2',
      owner: '0xdef',
      grp: 'haven.text.full',
      title: 'Charter',
      fcid: 'bafkre1',
    })
    assert.ok(entry !== null)
    // Mirrors the Android resolver: a text group with no pdf mime is FILE there.
    assert.equal(entry.item.kind, 'FILE')
    assert.equal(entry.item.isEncrypted, false)
    assert.equal(entry.item.pieceCid, 'bafkre1')
    assert.equal(entry.gate, undefined)
  })

  it('numeric mime enums decode like Android, and mime wins over group', () => {
    const entry = rowToEntry({
      id: 'k3',
      owner: '0xdef',
      grp: 'haven.text.full',
      mime: 1,
      title: 'Clip',
      fcid: 'bafkre2',
    })
    assert.ok(entry !== null)
    assert.equal(entry.item.kind, 'VIDEO')
    assert.equal(entry.item.mimeType, 'video/mp4')
  })

  it('drip groups land on VIDEO (premieres appear in feed replies)', () => {
    for (const grp of ['haven.video.drip.series', 'haven.video.drip.part']) {
      const entry = rowToEntry({ id: 'k4', owner: '0xdef', grp, title: 'Premiere' })
      assert.ok(entry !== null)
      assert.equal(entry.item.kind, 'VIDEO')
    }
  })

  it('rows without an id are dropped', () => {
    assert.equal(rowToEntry({ title: 'No id' }), null)
  })
})

describe('parseChainId', () => {
  it('accepts ids, CAIP-2 and names', () => {
    assert.equal(parseChainId(8453), 8453)
    assert.equal(parseChainId('eip155:1'), 1)
    assert.equal(parseChainId('BaseMainnet'), 8453)
    assert.equal(parseChainId('sepolia'), 11155111)
    assert.equal(parseChainId('nowhere'), undefined)
  })
})

describe('buildQueryBody', () => {
  it('sends the SDK 1.x wire shape with an unprefixed select', () => {
    const body = JSON.parse(buildQueryBody("grp = str('haven.video.full')", 100, 'cur1')) as {
      method: string
      params: [string, Record<string, unknown>]
    }
    assert.equal(body.method, 'arkiv_query')
    const options = body.params[1] as { limit: string; cursor: string; select: Record<string, unknown> }
    assert.equal(options.limit, '0x64')
    assert.equal(options.cursor, 'cur1')
    assert.equal(options.select['attributes'], true)
    assert.equal(options.select['key'], true)
  })
})

describe('satisfiedGateKeys', () => {
  const ADDRESS = '0xabc0000000000000000000000000000000000001'

  it('batch-checks balanceOf per chain and compares in base units', async () => {
    const calls: { url: string; body: unknown }[] = []
    const fakeFetch = async (url: string, init: { body: string }) => {
      calls.push({ url, body: JSON.parse(init.body) as unknown })
      return {
        ok: true,
        json: async () => [
          { jsonrpc: '2.0', id: 1, result: '0x' + (5).toString(16).padStart(64, '0') },
          { jsonrpc: '2.0', id: 2, result: '0x' + (0).toString(16).padStart(64, '0') },
        ],
      }
    }
    const satisfied = await satisfiedGateKeys(
      ADDRESS,
      [
        { chainId: 8453, contract: '0xToken', threshold: 5 },
        { chainId: 8453, contract: '0xOther', threshold: 1 },
      ],
      () => 'https://example-rpc.test',
      fakeFetch as never,
    )
    assert.deepEqual([...satisfied], ['8453:0xtoken'])
    const batch = calls[0]?.body as { params: [{ to: string; data: string }, string] }[]
    assert.ok(batch[0]?.params[0].data.startsWith('0x70a08231'))
    assert.ok(batch[0]?.params[0].data.endsWith(ADDRESS.slice(2)))
  })

  it('an unreachable chain yields an empty set, not an error', async () => {
    const failing = async () => {
      throw new Error('down')
    }
    const satisfied = await satisfiedGateKeys(
      ADDRESS,
      [{ chainId: 8453, contract: '0xToken', threshold: 1 }],
      () => 'https://example-rpc.test',
      failing as never,
    )
    assert.equal(satisfied.size, 0)
  })
})
