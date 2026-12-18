# Smart Flipper execution safety and integration notes

This is the checklist for implementing the executor; it does not claim that execution is already enabled.

## Runtime architecture
- Keep HTTP market-data work on a dedicated background executor.
- Keep every game-state read and game action on Microbot's client thread, using supported Microbot utilities. Never read widgets, inventory containers, player location, or GE widgets from the market worker.
- Use an explicit state machine for the game loop. Each tick should perform one small action, re-read state, and decide again. Avoid long blocking chains inside a state handler.
- Startup and shutdown must be fast and idempotent. Cancel scheduled work, clear transient UI state, and unregister listeners on shutdown.
- On logout, loading, hopping, or missing player location, pause game actions. A timeout is not proof an action succeeded.

## Login and account safety
- Detect game state first. Do not store, request, log, or transmit account passwords or Jagex credentials.
- If logged out, wait for the user's configured Microbot/Jagex login flow. If interactive authentication or a login error appears, pause and show the reason rather than attempting to bypass it.
- Re-check the active profile and logged-in state after login. Never infer login succeeded just because an attempt started.

## Walking and GE arrival
- Prefer Microbot's supported Rs2GrandExchange.walkToGrandExchange() and Rs2Walker route utilities over raw clicks.
- A successful path request is not proof of arrival. Re-check the local player's location and GE clerk/interface state before interacting.
- If pathing fails, times out, or the player is in an unexpected scene, stop and expose a recoverable status. Do not repeat an unbounded walk loop.

## Bank and starter capital
- Count inventory coins from a fresh inventory snapshot.
- Open the bank using the supported bank utility and verify it actually opened.
- Distinguish a saved bank mirror from a fresh live bank snapshot. Microbot's bank API tracks a live bank epoch; use only a post-open live snapshot for spendable-bank balance.
- Calculate spendable GP as inventory coins plus confirmed live bank coins, less reserved GP and existing offer commitments. Do not count uncollected GE proceeds twice.
- Keep starter-capital discovery read-only until item and coin handling have dedicated tests.

## Grand Exchange ownership and offer safety
- Read all eight slots before starting. Existing offers may belong to the user; never cancel or modify an offer unless this running plugin registered it and the fresh slot observation still matches its item ID and side.
- Register ownership only after the client confirms the intended offer actually appeared in the expected slot.
- Track requested quantity, limit price, actual filled quantity, and actual spent/proceeds from live offer details. Never infer fills from market prints.
- Reconcile the slot before every retry, cancellation, collection, or sell action.
- Prefer slot-specific collection. Microbot's broad cancellation helpers can collect other completed offers as a side effect; do not call them unless the side effects are explicitly acceptable and every affected slot is accounted for.
- Release ownership only after a fresh observation confirms the slot is empty. A timeout, null read, disconnect, or ambiguous state is not confirmation.
- After plugin restart, do not adopt or manage unknown pre-existing offers. Start in read-only reconciliation mode and require explicit user review.

## Trading guards
- Refuse a new offer when price data is stale, a five-minute bucket is invalid, an item mapping/buy limit is missing, a GE slot is unavailable, inventory/bank state is uncertain, or the minimum after-tax profit floor is not met.
- Subtract all active offer commitments from available capital before allocating another order.
- Use actual average buy cost from confirmed spend divided by confirmed filled quantity for the sell-side profit check.
- Treat partial fills as real inventory/capital positions. Cancel only the unfilled remainder after re-checking state; collect the completed portion and account for it before choosing the next item.
- Keep a hard per-order budget, total committed-capital ceiling, maximum active owned slots, and a manual stop switch.
- A market spread is not a guaranteed fill or realized profit. Track realized GP and elapsed time, not just scanner estimates.

## Test progression
1. Unit tests for prices, tax, capital allocation, ownership, state transitions, and partial-fill accounting.
2. Build against the exact published Microbot client version used by the user.
3. Runtime read-only test: login detection, GE walking, inventory/bank snapshots, and all eight GE slots; no offers.
4. Paper mode using conservative fill assumptions; do not claim a fill without a real observed execution.
5. Single capped live offer only after the user explicitly enables live mode and reviews amount, item, price, and maximum loss exposure.
6. Verify restart, logout, full inventory, bank PIN, world hop, stale API data, no available GE slots, partial fills, and manual takeover before increasing trade limits.

## Version compatibility
The project currently targets the published Microbot 2.6.74 client artifact. The upstream development branch contains newer changes and recent fixes, but source-only changes must not be assumed present in a released client JAR. Keep the compile target pinned until the exact client artifact and its API are verified together.
