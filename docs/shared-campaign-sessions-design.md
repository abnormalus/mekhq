# Shared MekHQ campaign sessions — design proposal

Status: first experimental host session, roster and unit-market view, and purchase proposals implemented on the shared-campaign branch; see [experimental setup and verification](shared-campaign-sessions-experimental.md). Native guest UI, mission handoff, TO&E modifications and MegaMekLab integration remain planned.

## Goals

- The host opens the current campaign to invited players using a password; the host assigns, changes and revokes permissions.
- A guest can inspect the shared campaign and propose purchases by default. Optional permissions let the guest manage TO&E and open a local MegaMekLab to prepare designs.
- Each approved connected guest gets a friendly MegaMek player on mission launch by default. The host assigns units using the ordinary MegaMek lobby.
- Existing single-player campaigns, campaign files, campaign rules, and battle networking remain unchanged.

## Principles for maintainers

Reuse existing MegaMek/MekHQ functionality before extending it. Do not fork the battle protocol, write a second lobby, or duplicate pricing, refit, TO&E, combat resolution, or campaign-save logic. Keep any cross-project integration in a small adapter with a documented contract and tests. Prefer explicit types, names, and short methods; document invariants, why a check is needed, lifecycle, threading, and failure/recovery paths. Avoid comments merely restating Java syntax. Keep permission checks centralized and use the same application services for host and guest requests. Review public APIs against the version being built rather than relying on private implementation details or Java serialization.

## Authority and permissions

The host owns the live Campaign object, campaign save, date, finances, random rolls and imported battle outcomes. Guests receive scoped read models (stable UUIDs and revision numbers), not a synchronized writable Campaign or unrestricted serialization of the entire save. Commands run on the host's normal mutation thread, through existing domain services, with one authoritative commit.

Suggested permission defaults for an approved guest:

| Capability | Default |
| --- | --- |
| View roster, TO&E, maintenance, missions, markets and visible finances | Granted |
| Submit purchase proposals | Granted |
| Edit TO&E (move, create and rename formations; assign personnel/units) | Host opt-in |
| Use local MegaMekLab and submit a design/refit | Host opt-in |
| Commit purchases or refits against shared funds | Host opt-in, with optional limits |
| Join launched MegaMek missions as friendly player | Granted |
| Modify contract terms, advance date, manage permissions, GM actions, save or import outcomes | Host only initially |

Viewing and mutating are separate permissions; a proposed action is not a mutation. In particular, a TO&E edit must not imply permission to spend money, delete units, or bypass deployment constraints. Launching the lab grants no campaign authority. Local lab use outside the application is not restricted; campaign design access and importing submissions are controlled by the host.

## Proposed boundaries

1. Session host and connection manager: authenticated guest identity, revocable sessions, password setup, rate limiting, protocol and capability negotiation, join approval, close/reconnect handling. Use a reusable supported transport with encrypted connections for internet access; default to local/trusted network, bind explicitly and avoid exposing a port automatically. Salt/hash password verifiers and use short-lived session tokens; never transmit plaintext passwords over an unencrypted channel, keep shared credentials in campaign saves, or reuse a battle password as campaign authority. Audit participant identity and resulting action, not credentials.
2. Campaign command gateway: typed, versioned requests, allowlisted operations, authorization on every request, host-owned validation, stable IDs, idempotency keys, revision checks, proposal/approval states and redacted incremental updates. Recheck funds, market availability, rules and revision at approval. A stale offer cannot be silently substituted. Use explicit DTOs rather than object deserialization or arbitrary method calls.
3. Guest UI: start with read-only views and a proposal inbox, reusing existing UI models/panels where they can be separated from the mutable Campaign. Do not give a remote guest an independent campaign save to reconcile later.
4. TO&E: route guest edits through existing formation and personnel assignment services. Validate capacity, deployment/repair state, membership and host permission before applying; publish changed roster/formation data.
5. MegaMekLab bridge: launch the guest's local suite and exchange approved unit configuration files via existing MegaMek parsers and legality checks. Send bounded unit-design data, not arbitrary host paths or files; the host calculates acquisition/refit costs, validates rules/tech, and applies a proposal through normal purchase/refit flows.
6. Battle launch adapter: extend existing MekHQ mission launch orchestration and use MegaMek's existing game networking, clients, players, teams, lobby and ownership operations. Host still imports one authoritative outcome.

## Battle launch integration

Relevant classes and APIs identified from the installed suite (verify exact signatures against the target source branch):

- MekHQ `mekhq.GameThread` and `mekhq.AtBGameThread` already connect a MegaMek client to a battle and set up entities, transports, bots and player deployments.
- MegaMek `megamek.client.Client` already exposes `sendChangeOwner(Collection<Entity>, int)` and `sendChangeTeam(Vector<Player>, int)` for existing lobby actions.
- MegaMek `megamek.common.Player` has the team and ghost state; `megamek.server.Server` owns player and connection state.
- MegaMekLab already has its application entry point and unit-specific editors. Do not implement duplicate unit design screens.

When launching either ordinary or StratCon missions:

1. Host launches the normal game once, with the existing campaign entities intact.
2. The campaign session publishes the battle connection details to approved mission participants through its authenticated channel. Guest clients automatically connect as named players (with a host setting to disable auto-join); use the normal MegaMek join flow rather than manufacturing an unattached Player ID or using a fake bot as a seat. Investigate existing reserved-player/reconnect APIs before implementing reservations for disconnected guests.
3. Once the actual guest player is present, place them on the host's friendly team through the supported lobby mechanism. Initially, units remain assigned to the host; use the existing MegaMek lobby to reassign selected units to the guest. An approved guest may start with zero units, subject to the existing lobby's spectator and readiness rules; verify this behavior in integration tests.
4. Preserve entity UUID/external campaign identity, transport relationships and original pilot data through changes of ownership. Check how MekHQ maps ownership-independent battle results back to campaign units, including destroyed/captured units, loot, and injuries. Keep allied and enemy bots separate.
5. Reconnection and absence use the ordinary MegaMek behavior wherever supported. Host can continue alone, or reassign units through the existing lobby when the guest does not join. Do not block a single-player mission.
6. Results enter the host campaign through the existing scenario resolution pipeline exactly once. Reject guest-side result imports.

A player slot is normally materialized when the native client connects; an offline reserved slot should not be promised until the existing MegaMek server lifecycle has been verified. Do not modify MegaMek itself unless a concrete missing API is confirmed; if required, upstream a small general-purpose extension.

## Delivery order

- Milestone 1: host session, join/approval, read-only campaign snapshot and purchase proposals with approval; no client-side mutations.
- Milestone 2: mission handoff, automatic same-team native guest join, host unit reassignment, and authoritative result import. Prioritize this early because it enables actual cooperative play.
- Milestone 3: TO&E edits with explicit permissions, revision checks, and tests for concurrent proposals.
- Milestone 4: local MegaMekLab integration and validated design/refit proposals.
- Milestone 5: optional delegated spending, per-role grants, limits and multi-guest quality-of-life features.

## Acceptance tests

- Host alone retains existing behavior, save format and game launch.
- Wrong password, revoked session, unauthenticated request, unauthorized action, malformed/oversized payload, duplicate request and stale revision cannot mutate shared state.
- A guest can propose a purchase; the host can approve or reject; approval debits the campaign once through standard code.
- Two guests cannot claim the same offer or overwrite each other's edits; reconnect refreshes authoritative state.
- TO&E authority cannot spend funds; invalid and deployed-unit edits are rejected by the usual rules.
- An allowed guest can submit a local design, but incompatible or unauthorized designs cannot be imported and no arbitrary host file is accessed.
- Ordinary and StratCon launch create an actual friendly guest player, host can assign units in the native lobby, and single-player fallback remains available if the guest disconnects or opts out.
- After a battle, units controlled by either player are reconciled to the host campaign, no duplicate awards or salvage occur, and both guests see the same updated state.
- Test mixed macOS/Windows clients using the same suite/protocol version, local network and encrypted remote connectivity.

Keep changes narrowly scoped with tests for the domain services and integration contracts. Document supported versions, protocol evolution, permission semantics, migration (if any), and a manual multiplayer verification checklist. Separate the campaign session feature from economic changes so each remains reviewable.
