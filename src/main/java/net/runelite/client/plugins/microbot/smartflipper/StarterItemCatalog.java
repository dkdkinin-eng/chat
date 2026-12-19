package net.runelite.client.plugins.microbot.smartflipper;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Small, curated starter market universe. The live inventory budget and fresh
 * price/volume/profit checks are still applied to every item before ranking.
 */
final class StarterItemCatalog {
    private static final Set<Integer> LOW_GP = immutableSet(
            314,   // Feathers
            882,   // Bronze arrows
            554, 555, 556, 557, 558, 559, // Elemental, mind and body runes
            1511,  // Logs
            436, 438, 440, // Copper, tin and iron ore
            2349   // Bronze bar
    );

    private static final Set<Integer> MEDIUM_GP = union(LOW_GP, immutableSet(
            453, 444, 447, 449, // Coal, gold, mithril and adamantite ore
            1519, 1517, // Willow and maple logs
            2351, 2353, 2359, 2361 // Iron, steel, mithril and adamant bars
    ));

    private static final Set<Integer> HIGH_GP = union(MEDIUM_GP, immutableSet(
            451,  // Runite ore
            1515, 1513, // Yew and magic logs
            2363, // Runite bar
            4587, // Dragon scimitar
            1079, // Rune platelegs
            1127, // Rune platebody
            4151  // Abyssal whip
    ));

    private StarterItemCatalog() { }

    static Set<Integer> forMode(SmartFlipperConfig.CapitalMode mode) {
        if (mode == SmartFlipperConfig.CapitalMode.HIGH_GP) return HIGH_GP;
        if (mode == SmartFlipperConfig.CapitalMode.MEDIUM_GP) return MEDIUM_GP;
        return LOW_GP;
    }

    private static Set<Integer> immutableSet(Integer... ids) {
        Set<Integer> values = new LinkedHashSet<>();
        Collections.addAll(values, ids);
        return Collections.unmodifiableSet(values);
    }

    private static Set<Integer> union(Set<Integer> first, Set<Integer> second) {
        Set<Integer> values = new LinkedHashSet<>(first);
        values.addAll(second);
        return Collections.unmodifiableSet(values);
    }
}
