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
            description = "Allow real GE offers. Enabled by default; turn off to test scanning and navigation without placing offers.",
            position = 1)
    default boolean liveTradingEnabled() { return true; }
}
