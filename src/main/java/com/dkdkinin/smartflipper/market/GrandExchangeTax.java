package com.dkdkinin.smartflipper.market;

import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Current OSRS Grand Exchange convenience-fee calculation and documented exemptions. */
public final class GrandExchangeTax {
    private static final long TAX_CAP = 5_000_000L;
    private static final Set<String> EXEMPT_ITEMS = Stream.of(
            "Old school bond", "Energy potion",
            "Bronze arrow", "Bronze dart", "Iron arrow", "Iron dart", "Mind rune",
            "Steel arrow", "Steel dart",
            "Bass", "Bread", "Cake", "Cooked chicken", "Cooked meat", "Herring",
            "Lobster", "Mackerel", "Meat pie", "Pike", "Salmon", "Shrimps", "Tuna",
            "Ardougne teleport", "Camelot teleport", "Civitas illa fortis teleport",
            "Falador teleport", "Games necklace(8)", "Kourend castle teleport",
            "Lumbridge teleport", "Ring of dueling(8)", "Teleport to house", "Varrock teleport",
            "Chisel", "Gardening trowel", "Glassblowing pipe", "Hammer", "Needle",
            "Pestle and mortar", "Rake", "Saw", "Secateurs", "Seed dibber", "Shears",
            "Spade", "Watering can")
            .map(GrandExchangeTax::normalize)
            .collect(Collectors.toUnmodifiableSet());

    private GrandExchangeTax() {
    }

    public static long calculate(String itemName, long salePrice) {
        if (salePrice <= 0 || isExempt(itemName)) {
            return 0L;
        }
        // The current 2% tax is rounded down to whole GP; integer division is exact.
        return Math.min(TAX_CAP, salePrice / 50L);
    }

    public static boolean isExempt(String itemName) {
        return itemName != null && EXEMPT_ITEMS.contains(normalize(itemName));
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }
}
