# SmartFlipper

An automated Old School RuneScape Grand Exchange flipping plugin for Microbot.

## What it does

- Discovers tradeable items from OSRS Wiki market data: latest trades, five-minute aggregate prices/volume, and item mapping.
- Filters stale quotes, weak or one-sided liquidity, missing mappings, invalid buy limits, and estimates after-tax profit.
- Uses a single **Progressive** capital mode. Orders can use the full available inventory GP, capped by the item's GE buy limit and valid price/profit checks.
- Checks inventory GP and, when needed, the live GE bank balance. It can withdraw working capital automatically.
- Navigates to the GE, waits for a confirmed overview, audits the complete eight-slot state, and submits only when a verified free slot is available.
- Tracks actual buy fills, partial fills, average acquisition cost, sell positions, collected GP, and resting sell offers.
- Supports multiple independent pending sells while keeping buy/sell GE interaction serialized through one trade worker.
- Continues market discovery while the GE is opening and while an offer is active; it does not let scanning manipulate the active offer.
- Displays scanner status, candidate data, GE slot state, and pending sells in the compact Microbot overlay.

**Automated trading is active by default. There is no separate live-trading switch.** The plugin can place, cancel, and collect real GE offers once its safety checks pass. Use it only on an account and with GP you are prepared to risk, and monitor the first in-game run. Market prices are historical observations, not live order-book depth or guaranteed fills.

The engine handles one buy transaction at a time. Once the buy is collected and its sell position is safely registered, the next buy can proceed while earlier sell offers remain resting. Logout or a world hop invalidates active scan data, interrupts navigation and trade progression, and leaves recovery markers in place if an offer may have been affected. If an offer or inventory state cannot be proven, automation pauses rather than guessing.

## Workflow architecture

The top-level workflow is a Guice-injected Microbot `StateMachineScript` with explicit states for:

1. Login and session readiness
2. Bankroll preparation
3. GE navigation and interface readiness
4. Full GE slot audit
5. Market discovery
6. Candidate evaluation and order scheduling
7. Active-trade monitoring
8. Recovery

Market-data HTTP requests, full-route navigation fallback, and the serialized trade worker use separate executors. The state machine remains responsive while scanning and while long-distance routes are being resolved. Game-state and widget reads are performed on the Microbot client thread; NPC discovery uses Microbot's Queryable cache; normal walking uses one-step walker calls with a full-route fallback for transports.

The exact Microbot client dependency is pinned to **2.6.74**. Do not assume APIs from the development branch exist in the released client JAR.

## Progressive capital mode

The settings panel intentionally exposes only one setting: **Capital mode: Progressive**.

Progressive mode can commit up to **100% of currently free inventory GP** to a single buy order. The item buy limit, integer price bounds, tax, and minimum net-profit floor still constrain the order. Initial offer waits are 8 seconds below 1,000 GP, 7 seconds below 10,000 GP, and 6 seconds above that.

The planner also respects the item's GE buy limit, price bounds, tax, and minimum net-profit floor. Buy execution remains serialized; resting sell offers can occupy separate slots while the next buy is prepared.

## Bankroll and withdrawal safety

- Inventory GP is read from a fresh client-thread snapshot.
- The bank balance is used only after the bank interface is open and Microbot reports a fresh live bank snapshot.
- A withdrawal marker is persisted before a withdrawal request. The plugin waits for the expected inventory balance and will not blindly repeat an uncertain withdrawal.
- If the withdrawal result remains ambiguous or the plugin restarts mid-withdrawal, automation pauses for manual inspection.
- If the bank route is unavailable but inventory GP exists, the confirmed inventory float can still be used.

## Grand Exchange safety

- Read the complete eight-slot GE snapshot before execution; accessible slots depend on the current world.
- Unknown or pre-existing offers are foreign. The plugin never adopts, cancels, collects, or modifies them.
- Ownership is registered only after a fresh before/after snapshot proves the exact item, side, quantity, price, and slot.
- Before every cancellation, collection, retry, or sell action, re-check the exact owned slot.
- Use slot-specific collection only. Never use collect-all or cancel-all.
- Confirm a slot is empty from a fresh snapshot before releasing ownership.
- If the snapshot is incomplete, a slot identity changes, or an offer cannot be reconciled, pause for recovery rather than guessing.

## Recovery and persistent data

Data is stored under `~/.microbot/smartflipper/`:

- `pending-sells.json` stores independent sell positions and their accounting state.
- `recovery-required.flag` records a manual recovery requirement.
- `execution-in-progress.flag` detects interruption during a trade.
- `bank-withdrawal-pending.flag` detects interruption during a bank withdrawal.
- Daily scan and execution CSV files preserve market observations and actual outcomes separately.

After a restart, unknown offers are not adopted. If a recovery marker exists, inspect the GE, inventory, and bank before manually clearing recovery data and restarting.

## Market-data limitations

OSRS Wiki `latest` values are the latest transaction prints, not current bid/ask quotes. The five-minute endpoint provides aggregate prices and volume, not queue position or depth. The scanner does not wait on a one-hour volume feed. A displayed spread is only a candidate estimate. Realized results depend on competing offers, queue position, later market flow, GE tax, and the actual quantity filled.

The scanner uses quote-age, liquidity, and profitability checks, but those checks cannot guarantee a fill or profit. A low-volume item can remain unfilled or move against the offer.

## Requirements

- Microbot client 2.6.74
- JDK 17 for Gradle; the plugin is emitted as Java 11 bytecode
- Gradle 8.7 or newer

## Build

```bash
gradle clean test build
```

The plugin JAR is created under `build/libs/SmartFlipper-0.3.0.jar`.

To compile against a different published Microbot release, pass `-PmicrobotClientVersion=VERSION` and verify that exact API before using the JAR.

## Release verification

A successful CI build verifies compilation and unit tests, not in-game behaviour. Before increasing trading exposure, monitor a run through login, bank check/withdrawal, GE navigation, slot audit, one buy fill or partial fill, exact-slot collection, sell placement, and restart recovery.
