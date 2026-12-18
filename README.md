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
- Includes a tested, conservative bankroll-tier policy and a tax-aware capital-bounded flip planner.
- Includes a one-shot execution coordinator: fresh quote check, bounded buy offer, one profitable buy reprice, actual-fill collection, after-tax profit-floor check, sell offer, and one bounded sell reprice.
- Tracks partial fills, only manages session-owned offers, collects one slot at a time, verifies returned item quantities and actual inventory GP deltas, and pauses for manual recovery when state is ambiguous.
- Displays conservative buy/sell references, net GP, ROI, two-sided five-minute volume, buy limit, and quote age in the Microbot overlay.

**Live trading is opt-in and OFF by default.** The plugin waits for login, walks to the Grand Exchange, and opens the overview before scanning. When live trading is explicitly enabled, it can place, cancel, and collect real GE offers using GP in inventory; it does not yet withdraw from the bank. Avoid manually changing GE offers, inventory items, or GP while a flip is running. It executes one flip per scan cycle and pauses if items remain unsold or recovery is required. Market prices are indicative, not guaranteed fills or profits. The Wiki's `low` is the latest instant-sell transaction and `high` is the latest instant-buy transaction; these are historical prints, not live order-book bid/ask quotes. The API's five-minute endpoint provides timestamped average prices and aggregate trade volume, not a live queue or depth feed. The displayed low-to-high spread is only a passive-flip hypothesis. Real fills depend on queue position, competing offers, and later market flow.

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

The settings panel is intentionally limited to two controls:

- **Capital mode:** Low GP (starter accounts, under 10k), Medium GP (10k–99,999), or High GP (100k+). Low GP is the default.
- **Enable live trading:** one safety switch, OFF by default. Leave it off while checking navigation and market scanning.

All scan filters, timing, quote-age limits, liquidity thresholds, profit floors, and per-trade bankroll caps are built into the selected mode and are not exposed as extra settings. The mode caps each trade at 9,999 GP (Low), 99,999 GP (Medium), or the available inventory bankroll (High).

## Scan history

When enabled, Smart Flipper appends the top 20 candidates from each successful scan to a daily CSV file under `~/.microbot/smartflipper/`. The rows record observed market snapshots and estimates only; they are not actual or simulated fills.

## Live trading safety and limits

- Live trading must be enabled explicitly in plugin settings. It is disabled by default.
- The plugin will not scan or start a live flip until it has confirmed the GE overview is open. It also refuses live execution when the slot snapshot is invalid or foreign/mismatched offers are present.
- Only offers registered after Microbot confirms submission are considered plugin-owned. Unknown offers are never adopted or modified.
- Buy and sell waits are bounded. Each side can be repriced at most once, and only if a fresh quote still preserves the minimum after-tax profit.
- Partial buy fills are collected and sized from actual spend. Partial sell fills return the unsold items; if any remain after the single retry, trading pauses.
- Sell proceeds are measured from the actual GP increase after slot-specific collection. The offer's raw transaction counter is not treated as take-home GP.
- Actual execution outcomes are saved as `~/.microbot/smartflipper/executions-YYYY-MM-DD.csv`, separate from indicative scan snapshots.
- A recovery pause is persisted at `~/.microbot/smartflipper/recovery-required.flag`. An `execution-in-progress.flag` is written before any offer so a crash is also detected on restart. Inspect the GE and inventory manually before deleting both files and restarting the plugin.
- Live mode uses inventory coins only, with a per-trade cap determined by the selected capital mode. Bank withdrawals are not implemented yet.
- Automation can carry account risk and may be restricted by Jagex rules. Check the current game rules before enabling it.

The scanner's market prices remain indicative, not guaranteed fills or profits. The Wiki's `low` is the latest instant-sell transaction and `high` is the latest instant-buy transaction; these are historical prints, not live order-book bid/ask quotes. The five-minute endpoint provides timestamped average prices and aggregate trade volume, not live queue depth.

## Grand Exchange slot audit

The slot-audit component reads the live eight-slot Grand Exchange state through Microbot's client thread and displays occupied/free counts in the overlay. The audit itself never places, cancels, or collects offers. If the client is logged out, the slot view is unavailable; an incomplete or contradictory client snapshot is rejected rather than treated as empty. Live execution uses separate guarded adapters only when the opt-in setting is enabled.

The slot audit also reconciles a session-local ownership ledger: matching offers remain plugin-owned, empty slots release ownership only after a complete snapshot, mismatched slots are flagged for recovery, and occupied slots not registered by this plugin are treated as foreign. On restart the ledger starts empty, so pre-existing offers are never adopted or modified.

Offer placement verification is also implemented as a pure tested component: it compares complete before/after eight-slot snapshots, requires exactly one new offer with the expected item, side, quantity and price, rejects changes to existing offers, and only then registers ownership. It does not submit offers itself.

Guarded Microbot adapters now cover explicit buy/sell submission and owned-slot cancellation/collection. Submission requires an already-open GE overview and verifies the before/after slot snapshots before registering ownership. Cancellation verifies ledger identity, aborts only that slot, collects only that slot (never `collectAll`), then checks the slot is empty and the expected item quantity reached inventory. The adapters are used by the one-shot execution coordinator when live trading is explicitly enabled. They remain disabled by default.

Collection verification accounts for both noted and unnoted inventory variants, because Microbot may choose the GE's "Collect-notes" option for multi-item collections.

Sell accounting commits realized GP only after collection is confirmed: the controller measures the inventory coin delta, and the lifecycle records that net amount rather than assuming the offer's raw transaction counter equals take-home proceeds.

The flip-plan builder combines the conservative capital tiers with item buy limits, integer-safe GE prices/quantities, estimated tax, and a minimum net-profit floor before the coordinator can place any offer.
