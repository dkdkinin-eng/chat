package net.runelite.client.plugins.microbot.smartflipper;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("smartflipper")
public interface SmartFlipperConfig extends Config {
    enum CapitalMode {
        LOW_GP("Low GP — starter accounts (<10k)"),
        MEDIUM_GP("Medium GP — under 100k"),
        HIGH_GP("High GP — 100k+");

        private final String label;
        CapitalMode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    @ConfigItem(
            keyName = "capitalMode",
            name = "Capital mode",
            description = "Choose a simple bankroll profile: starter (<10k), medium (10k–99,999), or high (100k+).",
            position = 0)
    default CapitalMode capitalMode() { return CapitalMode.LOW_GP; }

    @ConfigItem(
            keyName = "liveTradingEnabled",
            name = "Enable live trading",
            description = "Allow real GE offers. Leave off while testing the scanner and navigation.",
            position = 1)
    default boolean liveTradingEnabled() { return false; }

    // Fixed conservative defaults, intentionally kept out of the settings panel.
    default boolean scanEnabled() { return true; }
    default int scanIntervalSeconds() { return 60; }
    default int maxQuoteAgeSeconds() { return 180; }
    default int minimumVolume5m() { return 25; }
    default double minimumReturnPercent() { return 1.0; }
    default boolean recordScanHistory() { return true; }
    default boolean showOverlay() { return true; }
    default int maxGpPerTrade() {
        switch (capitalMode()) {
            case MEDIUM_GP: return 99_999;
            case HIGH_GP: return Integer.MAX_VALUE;
            case LOW_GP:
            default: return 9_999;
        }
    }
    default int minimumNetProfitPerItem() { return 10; }
}
