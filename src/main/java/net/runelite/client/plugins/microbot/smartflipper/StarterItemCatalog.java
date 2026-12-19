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
            8778, 960, // Oak planks and planks: high-throughput construction materials
            453, 1517, 1519, // Coal, maple and willow logs
            1777, 1761, // Bowstring and soft clay
            7936,  // Pure essence
            3008, 3010, // Energy potion (4) and (3), both actively traded F2P items
            882,   // Bronze arrows
            554, 555, 556, 557, 558, 559, // Elemental, mind and body runes
            560, 561, 562, 563, 564, 9075, // Death, nature, chaos, law, cosmic and astral runes
            1511,  // Logs
            436, 438, 440, 442, // Copper, tin, iron and silver ore
            884, 886, // Iron and steel arrows
            1601, 1603, 1605, 1607, // Diamond, ruby, emerald and sapphire
            2349, 2355, 2357 // Bronze, silver and gold bars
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
        // Progressive mode searches the full catalog; affordability and live
        // market checks decide which items are usable at the current bankroll.
        return HIGH_GP;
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
