# SmartFlipper

An OSRS Grand Exchange opportunity scanner, being developed as the foundation for a Microbot plugin.

## Development stages

1. **Market scanner (current):** read the OSRS Wiki Real-Time Prices API, reject stale/illiquid data, and rank opportunities by estimated net margin.
2. **Paper trading:** simulate buys and sells without interacting with the game.
3. **Microbot integration:** add the in-client overlay and GE state handling against the exact Microbot client version.
4. **Controlled live testing:** optional manual approval, per-trade limits, and loss safeguards.

The scanner does not promise fills or profits. Wiki prices are indicative; actual fills depend on competition, item limits, available offers, and changing markets.

## Requirements

- JDK 17
- Gradle 8.7 or newer

## Build

```bash
gradle clean test build
```

The scanner library JAR is created under `build/libs/`.

## Current status

This repository starts with the market-data and opportunity-ranking foundation. It is **not yet a loadable Microbot plugin**. Microbot-specific classes and packaging will be added after matching the build to the user's installed Microbot client version.

## Safety

The first release is scan-only. It does not log in, place offers, click game interfaces, or attempt to evade game rules.
