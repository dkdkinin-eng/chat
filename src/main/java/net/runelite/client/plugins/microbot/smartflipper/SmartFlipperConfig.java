package net.runelite.client.plugins.microbot.smartflipper;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("smartflipper")
public interface SmartFlipperConfig extends Config {
    enum CapitalMode {
        PROGRESSIVE("Progressive — scales with available bankroll");

        private final String label;
        CapitalMode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    @ConfigItem(
            keyName = "capitalMode",
            name = "Capital mode",
            description = "Progressively scales trade sizing with the available bankroll.",
            position = 0)
    default CapitalMode capitalMode() { return CapitalMode.PROGRESSIVE; }

}
