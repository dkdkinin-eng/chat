package com.dkdkinin.smartflipper.market;

import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Current OSRS Grand Exchange convenience-fee calculation and documented exemptions. */
public final class GrandExchangeTax {
    private static final long TAX_CAP = 5_000_000L;
    private static final Set<String> EXEMPT_ITEMS = Stream.of(
            "Old school bond",
            "Energy potion(1)", "Energy potion(2)", "Energy potion(3)", "Energy potion(4)",
            "Bronze arrow", "Bronze dart", "Iron arrow", "Iron dart", "Mind rune",
            "Steel arrow", "Steel dart",
            "Bass", "Bread", "Cake", "Cooked chicken", "Cooked meat", "Herring",
            "Lobster", "Mackerel", "Meat pie", "Pike", "Salmon", "Shrimps", "Tuna",
            "Ardougne teleport (tablet)", "Camelot teleport (tablet)",
            "Civitas illa fortis teleport", "Falador teleport (tablet)",
            "Games necklace(8)", "Kourend castle teleport (tablet)",
            "Lumbridge teleport (tablet)", "Ring of dueling(8)",
            "Teleport to house (tablet)", "Varrock teleport (tablet)",
            "Chisel", "Gardening trowel", "Glassblowing pipe", "Hammer", "Needle",
            "Pestle and mortar", "Rake", "Saw", "Secateurs", "Seed dibber",
            "Shears", "Spade", "Watering can(0)")
            .map(GrandExchangeTax::normalize)
            .collect(Collectors.toUnmodifiableSet());

    private GrandExchangeTax() {
    }

    public static long calculate(String itemName, long salePrice) {
        if (salePrice <= 0 || isExempt(itemName)) {
            return 0L;
        }
        // 2% is rounded down to whole GP; integer division is exact.
        return Math.min(TAX_CAP, salePrice / 50L);
    }

    public static boolean isExempt(String itemName) {
        return itemName != null && EXEMPT_ITEMS.contains(normalize(itemName));
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }
}
