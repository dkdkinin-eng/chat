# Smart Flipper execution safety and Microbot integration

This is the release checklist for the automated Grand Exchange workflow. A successful build proves compilation and tests only; it does not prove in-game execution.

## Microbot 2.6.74 development-guidance cross-check

The plugin is compiled against the exact 2.6.74 client artifact. Source changes are checked against:

- `runelite-client/src/main/java/net/runelite/client/plugins/microbot/AGENTS.md`
- `runelite-client/src/main/java/net/runelite/client/plugins/microbot/statemachine/AGENTS.md`
- `runelite-client/src/main/java/net/runelite/client/plugins/microbot/api/QUERYABLE_API.md`

Current integration:

- `SmartFlipperScript` is a Guice-injected `StateMachineScript`. Its explicit states cover login, bankroll preparation, GE opening, slot audit, market scan, candidate processing, active-trade monitoring, and recovery.
- State guards are read-only. Game actions and state changes happen in `onState` delegates.
- The script deliberately runs while logged out so it can observe login/world-hop states, but the Microbot base guard still runs before each state-machine tick. `GameStateChanged` and `GameTick` events update session readiness on the client thread; no workflow action is allowed until the logged-in player and world location are ready.
- Market HTTP work is isolated on the market executor. It never reads widgets, inventory, player location, or GE slots.
- Ordinary walking uses `Rs2Walker.walkStep` from the state loop. If that reports an unreachable route, a separate navigation worker uses Microbot's full route helper, which supports longer routes and transports. A single navigation lock serializes bank and GE movement; the state loop remains free to scan market data.
- NPC discovery uses Microbot's singleton Queryable cache. RuneLite player, world, GE offer, and widget reads are performed on the client thread.
- GE offer placement, fill monitoring, cancellation, and collection run on one serialized trade worker. The worker uses explicit `OfferLifecycle` transitions and exact slot ownership checks; the top-level state machine never competes with it for GE UI access.
- State waits use Microbot `Global.sleepUntil`; short retry pacing uses `Global.sleep`. Production source must not introduce raw `Thread.sleep` polling.
- Startup and shutdown create/cancel the script and worker executors. Shutdown is non-blocking; queued tasks are cancelled, while active workers retain their busy state until their own `finally` blocks finish. Buy intent is persisted before a trade task is queued, so a restart cannot silently lose an accepted or potentially accepted action. No game interaction is run synchronously from plugin startup.

The state machine can be inspected through Microbot's agent-server endpoint: `/statemachine/SmartFlipperScript`.

## Runtime workflow

1. **Session readiness:** wait for a logged-in player with a valid world location. Logout and world hops invalidate session-scoped scan results.
2. **Bankroll:** read inventory coins, then use the Grand Exchange bank's fresh live snapshot if more GP is needed. A pending withdrawal is marked on disk before the action; the plugin waits for the exact expected inventory balance and never blindly repeats an uncertain withdrawal.
3. **Navigation:** use one-step walker calls during normal movement; use the full route fallback for transport paths. Re-check actual player position before opening interfaces.
4. **GE readiness:** return from detail/setup screens to the overview, handle an actually visible Bank PIN prompt, interact with a nearby clerk, then wait for the overview to be confirmed and settled.
5. **Slot audit:** read all eight offer slots, distinguish accessible slots for the current world, reconcile plugin-owned offers, and fail closed on ambiguous snapshots or ownership mismatches.
6. **Market discovery:** scan independently of GE interface readiness. While an offer worker is active, market data can refresh but no second worker can manipulate GE slots.
7. **Candidate processing:** require fresh prices, volume, item mapping, buy-limit data, sufficient uncommitted GP, a confirmed GE overview, and an owned-slot audit before submitting a buy.
8. **Trade lifecycle:** verify the exact new slot before registering ownership; monitor actual fills; cancel only the plugin-owned unfilled remainder; collect only that exact slot; reconcile actual inventory/GP deltas; then place or persist the sell position.
9. **Recovery:** on restart or ambiguous action, do not adopt unknown offers. Require exact slot identity and manual review when state cannot be proven.

## Login and account safety

- Never store, request, log, or transmit account passwords or Jagex credentials.
- Use the user's configured Microbot/Jagex login flow. If authentication or a blocking event prevents progress, wait and expose the reason.
- Re-check the active game session after login. Starting a login or interaction attempt is not proof that it succeeded.

## Walking and GE arrival

- Re-check local-player position after every navigation step.
- `walkStep` is the normal non-blocking path; it is not suitable for all transport routes. The full-route fallback runs separately so market discovery is not blocked by travel.
- A path request is not proof of arrival. Do not interact with the clerk until the player is actually within the GE arrival distance.
- If the player intentionally leaves the GE after arrival, wait for the player to return rather than pulling them back automatically.

## Bank and starter capital

- Count inventory coins from a fresh client-thread snapshot.
- Use only a fresh live bank snapshot after the bank has opened; a saved bank mirror is not proof of current bank balance.
- The progressive bankroll target is bounded by the supported GP amount. Withdraw only the amount needed to reach that target.
- Persist a pending-withdrawal marker before sending the bank action. Clear it only after the inventory balance reaches the expected target and the bank is closed. If the result is ambiguous or the plugin restarts mid-withdrawal, pause for manual inspection rather than issuing a duplicate withdrawal.
- If the bank route is unavailable but inventory GP exists, continue with the confirmed inventory float rather than trapping the workflow in a bank loop.

## Grand Exchange ownership and offer safety

- Read the complete eight-slot offer array before trading. Only accessible slots for the current world may be used.
- Existing offers are user-owned unless this running plugin has a matching ownership-ledger entry. Never cancel, collect, or modify an unknown offer.
- Register ownership only after the exact intended item, side, quantity, price, and slot appear in a fresh post-submit snapshot.
- Track requested quantity, limit price, actual filled quantity, and actual spent/proceeds from live offer details. Never infer fills from market prints.
- Reconcile slot identity before every retry, cancellation, collection, or sell action.
- Prefer slot-specific collection. Never use collect-all or cancel-all.
- Release ownership only after a fresh observation confirms the exact slot is empty. A timeout, null read, disconnect, or ambiguous state is not confirmation.
- After plugin restart, do not adopt unknown pre-existing offers. Preserve the recovery marker and require review when ownership cannot be proven.

## Trading guards

- Refuse a new offer when price data is stale, a volume bucket is invalid, an item mapping or buy limit is missing, a GE slot is unavailable, inventory/bank state is uncertain, or the after-tax profit floor is not met.
- Subtract active offer commitments before allocating more GP.
- Use actual average buy cost from confirmed spend divided by confirmed filled quantity for the sell-side profit check.
- Treat partial fills as real inventory and capital positions. Cancel only the unfilled remainder after re-checking state; collect and reconcile the completed portion before choosing the next item.
- Progressive capital mode controls the working float, concurrent buy slots, and scan cadence. Do not add arbitrary retry caps or hidden restrictions without an explicit design decision.
- A market spread is not a guaranteed fill or realized profit. Track realized GP and elapsed time, not just scanner estimates.

## Release test progression

1. Run unit tests for pricing, tax, capital allocation, ownership, lifecycle transitions, and partial-fill accounting.
2. Build against the exact published Microbot client version used by the user.
3. Verify startup, login/logout, world hop, bank snapshots, withdrawal marker recovery, GE navigation, GE overview readiness, and slot audit.
4. With the user monitoring, verify one buy offer from submission through actual fill/partial fill, exact-slot collection, and sell placement.
5. Verify multiple independent resting sells, continued market scanning during active offers, and no interaction with foreign offers.
6. Verify restart recovery, Bank PIN, full inventory, stale API data, no available GE slots, partial fills, and manual takeover before increasing trading exposure.

## Version compatibility

The project targets the published Microbot 2.6.74 client artifact. Newer development-branch APIs must not be assumed present in the user's released client JAR. Keep the compile target pinned until the exact client artifact and its API are verified together.
