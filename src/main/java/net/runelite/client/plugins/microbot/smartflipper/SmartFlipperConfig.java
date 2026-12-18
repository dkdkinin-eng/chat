package net.runelite.client.plugins.microbot.smartflipper;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.Range;

@ConfigGroup("smartflipper")
public interface SmartFlipperConfig extends Config {
    @ConfigItem(
            keyName = "scanEnabled",
            name = "Enable market scanner",
            description = "Fetch and rank public Grand Exchange market data. This version does not place offers.",
            position = 0)
    default boolean scanEnabled() {
        return true;
    }

    @Range(min = 15, max = 600)
    @ConfigItem(
            keyName = "scanIntervalSeconds",
            name = "Scan interval (seconds)",
            description = "How often Smart Flipper refreshes the public market data.",
            position = 1)
    default int scanIntervalSeconds() {
        return 60;
    }

    @Range(min = 30, max = 3600)
    @ConfigItem(
            keyName = "maxQuoteAgeSeconds",
            name = "Maximum quote age (seconds)",
            description = "Reject an item if either side of its latest quote is older than this.",
            position = 2)
    default int maxQuoteAgeSeconds() {
        return 180;
    }

    @Range(min = 0, max = 10000)
    @ConfigItem(
            keyName = "minimumVolume5m",
            name = "Minimum 5-minute volume",
            description = "Minimum of high-price and low-price trade counts in a fresh five-minute bucket, avoiding one-sided volume spikes.",
            position = 3)
    default int minimumVolume5m() {
        return 25;
    }

    @Range(min = 0, max = 100)
    @ConfigItem(
            keyName = "minimumReturnPercent",
            name = "Minimum estimated return (%)",
            description = "Minimum estimated return after Grand Exchange tax. It is not a guaranteed fill or profit.",
            position = 4)
    default double minimumReturnPercent() {
        return 1.0;
    }

    @ConfigItem(
            keyName = "recordScanHistory",
            name = "Record scan history",
            description = "Save the top 20 indicative candidates per scan to a local CSV file. No offers are placed.",
            position = 5)
    default boolean recordScanHistory() {
        return true;
    }

    @ConfigItem(
            keyName = "showOverlay",
            name = "Show scanner overlay",
            description = "Display the highest-ranked candidate flips on screen.",
            position = 6)
    default boolean showOverlay() {
        return true;
    }
}
