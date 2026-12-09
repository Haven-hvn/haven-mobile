import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import {
  buildFeedText,
  byNewestFirst,
  isLocked,
  matchesQuery,
  parseCommand,
  toFeedLine,
  type CatalogItem,
} from '../src/feed.js'

const open: CatalogItem = {
  id: 'open1',
  kind: 'VIDEO',
  owner: '0xabc',
  title: 'Founding interview',
  description: 'The first recording',
  mimeType: 'video/mp4',
  createdAtBlock: 42,
  pieceCid: 'bafkre123',
  isEncrypted: true,
}

const lockedItem: CatalogItem = {
  ...open,
  id: 'lock1',
  title: 'Secret screening',
  description: 'do not leak',
  owner: '0xdef',
  createdAtBlock: 99,
}

const ungated: CatalogItem = {
  ...open,
  id: 'clear1',
  title: 'Charter',
  isEncrypted: false,
  createdAtBlock: 7,
}

describe('lock rule', () => {
  it('encrypted and not accessible is locked', () => {
    assert.equal(isLocked(lockedItem, new Set()), true)
  })

  it('encrypted and accessible is not locked', () => {
    assert.equal(isLocked(lockedItem, new Set(['lock1'])), false)
  })

  it('ungated content is never locked', () => {
    assert.equal(isLocked(ungated, new Set()), false)
  })
})

describe('redaction', () => {
  it('a locked line carries only id, kind and locked', () => {
    const line = toFeedLine(lockedItem, true)
    assert.deepEqual(Object.keys(line).sort(), ['id', 'kind', 'locked'])
    assert.equal(line.locked, true)
    assert.equal(line.kind, 'VIDEO')
  })

  it('the feed text never contains a locked title, description or owner', () => {
    const text = buildFeedText([lockedItem, open], new Set(['open1']))
    assert.ok(!text.includes('Secret screening'))
    assert.ok(!text.includes('do not leak'))
    assert.ok(!text.includes('0xdef'))
    assert.ok(text.includes('Founding interview'))
    assert.ok(text.startsWith('HAVEN_FEED/1 2'))
  })
})

describe('lock-aware search', () => {
  it('a locked item is never matched by its title', () => {
    assert.equal(matchesQuery(lockedItem, true, 'secret'), false)
    assert.equal(matchesQuery(lockedItem, true, 'screening'), false)
  })

  it('a locked item matches by media type label', () => {
    assert.equal(matchesQuery(lockedItem, true, 'video'), true)
    assert.equal(matchesQuery(lockedItem, true, 'VID'), true)
  })

  it('an unlocked item matches title and description', () => {
    assert.equal(matchesQuery(open, false, 'founding'), true)
    assert.equal(matchesQuery(open, false, 'first recording'), true)
    assert.equal(matchesQuery(open, false, 'absent'), false)
  })

  it('empty query matches everything', () => {
    assert.equal(matchesQuery(lockedItem, true, ''), true)
    assert.equal(matchesQuery(open, false, '  '), true)
  })
})

describe('ordering', () => {
  it('block height leads, newest first', () => {
    const sorted = [ungated, lockedItem, open].sort(byNewestFirst)
    assert.deepEqual(sorted.map(i => i.id), ['lock1', 'open1', 'clear1'])
  })
})

describe('parseCommand', () => {
  it('parses feed with and without a count', () => {
    assert.deepEqual(parseCommand('feed'), { name: 'feed', limit: 50 })
    assert.deepEqual(parseCommand('feed 10'), { name: 'feed', limit: 10 })
    assert.deepEqual(parseCommand('FEED 500'), { name: 'feed', limit: 100 })
  })

  it('parses feed kind and query words (the "feed video"-style asks)', () => {
    assert.deepEqual(parseCommand('feed video'), { name: 'feed', limit: 50, kind: 'VIDEO' })
    assert.deepEqual(parseCommand('feed videos 5'), { name: 'feed', limit: 5, kind: 'VIDEO' })
    assert.deepEqual(parseCommand('feed video founding'), {
      name: 'feed', limit: 50, kind: 'VIDEO', query: 'founding',
    })
    assert.deepEqual(parseCommand('feed founding'), { name: 'feed', limit: 50, query: 'founding' })
  })

  it('parses ask queries verbatim', () => {
    assert.deepEqual(parseCommand('ask founding interview'), {
      name: 'ask',
      query: 'founding interview',
      limit: 50,
    })
  })

  it('anything else is help/unknown', () => {
    assert.deepEqual(parseCommand('help'), { name: 'help' })
    assert.deepEqual(parseCommand(''), { name: 'help' })
    assert.equal(parseCommand('hello there').name, 'unknown')
  })
})
