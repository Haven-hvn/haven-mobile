# Haven XMTP agent

Answers `feed` / `ask <words>` / `help` over XMTP. Every reply is judged by the
**sender's wallet holdings**: items the sender can open ship with full metadata,
items they cannot open ship as media type only (`src/feed.ts` — locked lines carry
`id`, `kind`, `locked:true` and nothing else, by construction).

Status: **low priority, in progress.** The command/holdings/redaction core
(`feed.ts`, `handler.ts`, `catalog.ts`, `gates.ts`) is done and unit-tested
(`npm test`). The transport in `agent.ts` is a plain DM client.

## Target shape: the shoutbox room, not a personal DM

`haven-hvn/web3-desktop` (Clippy) shows the intended connection model —
a **multi-user XMTP group (shoutbox) with a standing agent seated in it**,
not a 1:1 personal agent:

- Room: `https://shoutbox.pinme.dev/default` (configurable; first entry of
  `VITE_ALLOWED_ROOMS`).
- Standing agent address: `0x90779a7582aafb91b9ad78e9f3a3cba88ed44042`
  (configurable via `VITE_SHOUTBOX_BRIDGE_ADDRESSES`).
- XMTP environment: `production` by default (`VITE_XMTP_ENV=dev` overrides;
  the agent must be on the same network).
- Discovery/coordination is **GunDB** (`shoutbox-v1` namespace, relay
  `https://108-165-23-53.sslip.io/gun`): presence keyed by
  `sha256(normalized room URL)`, and a `groups/<roomKey>` record
  (`{groupId, epoch, createdBy, createdAt, expiresAt, windowMinutes}`).
  The elected leader (room creator if online, else lowest online inbox id)
  creates one XMTP group named after the room URL with every online peer
  **plus the standing agent**, publishes the record (60-minute sliding
  window, sequential epochs), and later joiners sync and join that group.
  See `web3-desktop/src/services/clippy/clippyEngine.ts`.

So the remaining work for this agent is to sit in that room group like the
desktop's standing agent (the `xmtp-bridge` room identity already does this
for the general agent): stream group messages, judge each `feed`/`ask` line
by its sender's wallet, and answer in the room. One consequence to decide
before that ships: in a shared room a reply judged by the requester's
holdings is visible to everyone present — acceptable for a shoutbox, but
worth an explicit product call.

The Android client (`core-xmtp`, not yet built) should join the same room
the same way — GunDB presence/group discovery, then the XMTP group — rather
than DMing a personal agent address.

## Run (DM transport, current state)

```bash
npm install
AGENT_PRIVATE_KEY=0x… npm test     # unit tests (no network)
AGENT_PRIVATE_KEY=0x… npm start    # DM listener (see src/agent.ts)
```

Environment: `AGENT_PRIVATE_KEY` (required), `XMTP_ENV`
(`production|dev|local`), `XMTP_DB_PATH`, `XMTP_DB_ENCRYPTION_KEY`,
`ARKIV_RPC_URL`, and per-chain `RPC_ETHEREUM` / `RPC_BASE` / `RPC_ARBITRUM` /
`RPC_OPTIMISM` / `RPC_SEPOLIA` overrides.
