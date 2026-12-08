import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import {
  groupWindowWinner,
  isExpired,
  normalizeRoomUrl,
  parseGroupWindow,
  presenceSoul,
  roomKeyFor,
  walletAddressOfSender,
  SenderRateLimiter,
  SeenMessages,
  type GroupWindowRecord,
} from '../src/shoutbox.js'

describe('normalizeRoomUrl', () => {
  it('matches the desktop normalization byte for byte', () => {
    assert.equal(
      normalizeRoomUrl('https://shoutbox.pinme.dev/default'),
      'https://shoutbox.pinme.dev/default',
    )
    // Trailing slashes stripped, whitespace trimmed, host lower-cased.
    assert.equal(
      normalizeRoomUrl('  HTTPS://SHOUTBOX.Pinme.Dev/default/// '),
      'https://shoutbox.pinme.dev/default',
    )
    // Port, query, fragment and userinfo are dropped; path case is preserved.
    assert.equal(
      normalizeRoomUrl('https://user@shoutbox.pinme.dev:8443/Default?x=1#frag'),
      'https://shoutbox.pinme.dev/Default',
    )
    // Root-only URL has no trailing slash.
    assert.equal(normalizeRoomUrl('https://example.com/'), 'https://example.com')
  })

  it('falls back to the default room on unparseable input', () => {
    assert.equal(normalizeRoomUrl('not a url'), 'https://shoutbox.pinme.dev/default')
    assert.equal(normalizeRoomUrl(undefined), 'https://shoutbox.pinme.dev/default')
    assert.equal(normalizeRoomUrl(''), 'https://shoutbox.pinme.dev/default')
  })
})

describe('roomKeyFor', () => {
  it('matches the known vector (bridge lib.rs:556-562)', () => {
    assert.equal(
      roomKeyFor('https://shoutbox.pinme.dev/default'),
      'f3a65fc278b0ed45ef55b5d7eb8870059b28555e8cbab040b050e8881aee3d91',
    )
  })

  it('builds the presence soul the desktop publishes under', () => {
    assert.equal(
      presenceSoul(roomKeyFor('https://shoutbox.pinme.dev/default'), 'inbox1'),
      'shoutbox-v1/presence/f3a65fc278b0ed45ef55b5d7eb8870059b28555e8cbab040b050e8881aee3d91/inbox1',
    )
  })
})

const record = (over: Partial<GroupWindowRecord>): GroupWindowRecord => ({
  groupId: 'g1',
  epoch: 1,
  createdBy: 'creator',
  createdAt: 1000,
  expiresAt: 2000,
  windowMinutes: 60,
  ...over,
})

describe('parseGroupWindow', () => {
  it('rejects records without a groupId', () => {
    assert.equal(parseGroupWindow({}, 5000), null)
    assert.equal(parseGroupWindow({ groupId: 42 }, 5000), null)
    assert.equal(parseGroupWindow({ groupId: '' }, 5000), null)
  })

  it('applies the desktop read-side defaults', () => {
    const parsed = parseGroupWindow({ groupId: 'g9' }, 5000)
    assert.deepEqual(parsed, {
      groupId: 'g9',
      epoch: 1,
      createdBy: '',
      createdAt: 5000,
      expiresAt: 5000 + 60 * 60_000,
      windowMinutes: 60,
    })
  })

  it('keeps stored values when present', () => {
    const parsed = parseGroupWindow(
      { groupId: 'g', epoch: 3, createdBy: 'c', createdAt: 10, expiresAt: 20, windowMinutes: 15 },
      5000,
    )
    assert.deepEqual(parsed, {
      groupId: 'g', epoch: 3, createdBy: 'c', createdAt: 10, expiresAt: 20, windowMinutes: 15,
    })
  })
})

describe('groupWindowWinner + isExpired', () => {
  it('higher epoch wins regardless of groupId', () => {
    assert.equal(groupWindowWinner(record({ epoch: 1, groupId: 'aaa' }), record({ epoch: 2, groupId: 'zzz' })).groupId, 'zzz')
    assert.equal(groupWindowWinner(record({ epoch: 2, groupId: 'zzz' }), record({ epoch: 1, groupId: 'aaa' })).groupId, 'zzz')
  })

  it('equal epoch: lexicographically smallest groupId wins', () => {
    assert.equal(groupWindowWinner(record({ groupId: 'bbb' }), record({ groupId: 'aaa' })).groupId, 'aaa')
    assert.equal(groupWindowWinner(record({ groupId: 'aaa' }), record({ groupId: 'bbb' })).groupId, 'aaa')
  })

  it('expiry is at-or-before now', () => {
    assert.equal(isExpired(record({ expiresAt: 2000 }), 1999), false)
    assert.equal(isExpired(record({ expiresAt: 2000 }), 2000), true)
    assert.equal(isExpired(record({ expiresAt: 2000 }), 2001), true)
  })
})

describe('walletAddressOfSender', () => {
  const members = [
    { inboxId: 'self', accountIdentifiers: [{ identifier: `0x${'c'.repeat(40)}`, identifierKind: 0 }] },
    { inboxId: 'alice', accountIdentifiers: [{ identifier: `0x${'A'.repeat(40)}`, identifierKind: 0 }] },
    { inboxId: 'bob', accountIdentifiers: [{ identifier: `0x${'b'.repeat(40)}`, identifierKind: 0 }] },
    { inboxId: 'passkey-only', accountIdentifiers: [{ identifier: 'passkey:xyz', identifierKind: 1 }] },
  ]

  it('resolves the actual sender, not the first non-self member', () => {
    assert.equal(walletAddressOfSender(members, 'bob'), `0x${'b'.repeat(40)}`)
    assert.equal(walletAddressOfSender(members, 'alice'), `0x${'a'.repeat(40)}`)
  })

  it('fails closed for unknown senders and non-Ethereum identities', () => {
    assert.equal(walletAddressOfSender(members, 'ghost'), null)
    assert.equal(walletAddressOfSender(members, 'passkey-only'), null)
    assert.equal(walletAddressOfSender([], 'alice'), null)
  })
})

describe('SenderRateLimiter', () => {
  it('allows the burst then blocks until refill, per sender', () => {
    const limiter = new SenderRateLimiter(2, 4)
    assert.equal(limiter.allow('a', 0), true)
    assert.equal(limiter.allow('a', 0), true)
    assert.equal(limiter.allow('a', 0), false)
    assert.equal(limiter.allow('b', 0), true) // independent bucket
    // 15 s at 4/min earns exactly one token back.
    assert.equal(limiter.allow('a', 15_000), true)
    assert.equal(limiter.allow('a', 15_000), false)
  })
})

describe('SeenMessages', () => {
  it('marks each id once and clears at the cap', () => {
    const seen = new SeenMessages(3)
    assert.equal(seen.mark('1'), true)
    assert.equal(seen.mark('1'), false)
    assert.equal(seen.mark('2'), true)
    assert.equal(seen.mark('3'), true)
    assert.equal(seen.mark('4'), true) // clears, then marks
    assert.equal(seen.mark('1'), true) // forgotten after the clear
  })
})
