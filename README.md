# SmartFlipper

An OSRS Grand Exchange scanner being developed as a Microbot plugin.

## Current functionality

- Reads public OSRS Wiki latest transaction prices, five-minute average prices and trade volume, and item mapping (including F2P and members' items).
- Scans mapped F2P and members' items with a valid GE buy limit.
- Rejects missing or stale instant-buy / instant-sell quotes and stale five-minute volume buckets.
- Cross-checks latest transaction prices against five-minute averages, rounding the buy reference up and sell reference down to avoid optimistic spreads.
- Uses the lower of instant-buy and instant-sell trade volume as a conservative liquidity filter, so one-sided spikes do not inflate liquidity.
- Estimates net margin after GE tax and ranks candidates.
- Includes tested buy-fill accounting that separates filled quantity from the unfilled remainder and calculates average acquisition cost from actual spend, rounding up conservatively.
- Includes a tested, conservative bankroll-tier policy for the future execution planner: below 1,000 GP it allows one candidate and a 25-second offer window; larger bankroll tiers gradually permit more concurrent offers and shorter waits. This policy is not yet connected to live trading.
- Displays conservative buy/sell references, net GP, ROI, two-sided five-minute volume, buy limit, and quote age in the Microbot overlay.

**This build is scan-only. It does not place offers, click game interfaces, or automate trades.** Market prices are indicative, not guaranteed fills or profits. The Wiki's `low` is the latest instant-sell transaction and `high` is the latest instant-buy transaction; these are historical prints, not live order-book bid/ask quotes. The API's five-minute endpoint provides timestamped average prices and aggregate trade volume, not a live queue or depth feed. The displayed low-to-high spread is only a passive-flip hypothesis. Real fills depend on queue position, competing offers, and later market flow.

## Requirements

- JDK 17 to run modern Gradle; the plugin is compiled to Java 11 bytecode for Microbot compatibility
- Gradle 8.7 or newer
- Microbot client 2.6.74 or newer (the compile dependency defaults to 2.6.74)

If compiling against another client release, pass `-PmicrobotClientVersion=VERSION`.

## Build

```bash
gradle clean test build
```

The plugin JAR is created under `build/libs/SmartFlipper-0.1.0.jar`.

## Microbot settings

The plugin settings include:
- Scanner on/off
- Scan interval
- Maximum quote age
- Minimum five-minute volume
- Minimum estimated return
- Overlay visibility
- Optional CSV scan-history recording (top 20 candidates per scan, saved under `~/.microbot/smartflipper/` by UTC date)

## Scan history

When enabled, Smart Flipper appends the top 20 candidates from each successful scan to a daily CSV file under `~/.microbot/smartflipper/`. The rows record observed market snapshots and estimates only; they are not actual or simulated fills.

## Roadmap

1. Confirm the plugin compiles and loads on the target Microbot client.
2. Validate price signals against successive snapshots; do not treat a historical high/low print as an executable quote or a simulated fill.
3. Extend the tested fill-accounting primitives to live slot reconciliation and partial-fill recovery; then add paper trading with conservative fill assumptions and tracked realised/unrealised P&L.
4. Improve ranking for expected GP/hour, liquidity on both sides, capital lock-up, buy limits, and fill likelihood.
5. Implement a bounded offer state machine: inspect actual GE slot state, wait 7 seconds (configurable within 5–10), reprice once by a small step only when a fresh price check preserves the minimum after-tax profit, wait another 5 seconds, then cancel/confirm slot release and move on. The pure retry-price guard is implemented and tested; live offer interaction is not yet enabled. Never retry based only on a timer without confirming whether the offer partially or fully filled.
6. Only after paper-trading validation, consider controlled live trading with manual approval and strict spend/loss limits.

No profit level is guaranteed. Actual fills depend on competition, available offers, item limits, and market movement.

## Grand Exchange slot audit

The plugin now reads the live eight-slot Grand Exchange state through Microbot's client thread and displays occupied/free counts in the overlay. This is strictly read-only: it does not place, cancel, or collect offers. If the client is logged out, the slot view is unavailable; an incomplete or contradictory client snapshot is rejected rather than treated as empty. This audit is the prerequisite for safe ownership reconciliation before any future offer actions.

The slot audit also reconciles a session-local ownership ledger: matching offers remain plugin-owned, empty slots release ownership only after a complete snapshot, mismatched slots are flagged for recovery, and occupied slots not registered by this plugin are treated as foreign. On restart the ledger starts empty, so pre-existing offers are never adopted or modified.

Offer placement verification is also implemented as a pure tested component: it compares complete before/after eight-slot snapshots, requires exactly one new offer with the expected item, side, quantity and price, rejects changes to existing offers, and only then registers ownership. It does not submit offers itself.

Guarded Microbot adapters now cover explicit buy/sell submission and owned-slot cancellation/collection. Submission requires an already-open GE overview and verifies the before/after slot snapshots before registering ownership. Cancellation verifies ledger identity, aborts only that slot, collects only that slot (never `collectAll`), then checks the slot is empty and the expected item quantity reached inventory. These adapters are not yet wired into the scanner or automatic trading loop; the plugin remains scan-only until the full execution state machine and recovery path are validated.

Collection verification accounts for both noted and unnoted inventory variants, because Microbot may choose the GE's "Collect-notes" option for multi-item collections.

Sell accounting commits realized GP only after collection is confirmed: the controller measures the inventory coin delta, and the lifecycle records that net amount rather than assuming the offer's raw transaction counter equals take-home proceeds.

A pure flip-plan builder now combines the conservative capital tiers with item buy limits, integer-safe GE prices/quantities, estimated tax, and a minimum net-profit floor. It produces a bounded plan only; it does not place offers.
