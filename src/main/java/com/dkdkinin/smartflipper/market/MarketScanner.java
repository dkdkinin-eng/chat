package com.dkdkinin.smartflipper.market;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/** Fetches public market data and ranks candidate flips. */
public final class MarketScanner {
    private static final long MINIMUM_BALANCED_VOLUME_1H = 120L;
    private final WikiPriceClient client;
    private final long maxQuoteAgeSeconds, minimumVolume5m;
    private final double minimumReturnPercent;
    private final Consumer<String> progress;

    public MarketScanner(WikiPriceClient client, long maxQuoteAgeSeconds,
                         long minimumVolume5m, double minimumReturnPercent) {
        this(client, maxQuoteAgeSeconds, minimumVolume5m, minimumReturnPercent, ignored -> { });
    }

    public MarketScanner(WikiPriceClient client, long maxQuoteAgeSeconds,
                         long minimumVolume5m, double minimumReturnPercent,
                         Consumer<String> progress) {
        if (client == null || progress == null) {
            throw new IllegalArgumentException("client and progress callback are required");
        }
        this.client = client;
        this.maxQuoteAgeSeconds = maxQuoteAgeSeconds;
        this.minimumVolume5m = minimumVolume5m;
        this.minimumReturnPercent = minimumReturnPercent;
        this.progress = progress;
    }

    public List<Opportunity> scan() throws IOException, InterruptedException {
        return scan(Long.MAX_VALUE);
    }

    /**
     * Scans only items whose two quoted price sides fit the current per-item
     * bankroll. This avoids spending time ranking items the account cannot buy.
     */
    public List<Opportunity> scan(long maximumUnitBudget) throws IOException, InterruptedException {
        return scan(maximumUnitBudget, null);
    }

    /**
     * Scans a curated item universe and filters it against the current per-item bankroll.
     * A null whitelist retains the unrestricted behavior for existing callers.
     */
    public List<Opportunity> scan(long maximumUnitBudget, Set<Integer> allowedItemIds)
            throws IOException, InterruptedException {
        return scan(maximumUnitBudget, allowedItemIds, true);
    }

    /**
     * Discover across the complete mapped market while excluding members-only
     * items on free worlds. A non-null whitelist remains available for tests
     * and deliberately restricted scans.
     */
    public List<Opportunity> scan(long maximumUnitBudget, Set<Integer> allowedItemIds,
                                 boolean membersWorld)
            throws IOException, InterruptedException {
        if (maximumUnitBudget <= 0) {
            throw new IllegalArgumentException("maximumUnitBudget must be positive");
        }
        progress.accept("Fetching prices for items within " + maximumUnitBudget + " GP budget");
        // These endpoints are independent. Fetch them concurrently so one slow
        // response does not add its timeout after the other endpoint's timeout.
        CompletableFuture<Map<Integer, PriceSnapshot>> pricesFuture =
                CompletableFuture.supplyAsync(() -> {
                    try {
                        return client.fetchLatest();
                    } catch (IOException | InterruptedException failure) {
                        if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                        throw new CompletionException(failure);
                    }
                });
        CompletableFuture<Map<Integer, FiveMinuteSnapshot>> volumeFuture =
                CompletableFuture.supplyAsync(() -> {
                    try {
                        return client.fetchFiveMinuteSnapshots();
                    } catch (IOException | InterruptedException failure) {
                        if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                        throw new CompletionException(failure);
                    }
                });
        CompletableFuture<Map<Integer, Long>> hourlyVolumeFuture =
                CompletableFuture.supplyAsync(() -> {
                    try {
                        return client.fetchOneHourBalancedVolumes();
                    } catch (IOException | InterruptedException failure) {
                        if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                        throw new CompletionException(failure);
                    }
                });

        final Map<Integer, PriceSnapshot> prices;
        final Map<Integer, FiveMinuteSnapshot> fiveMinute;
        final Map<Integer, Long> hourlyVolume;
        try {
            CompletableFuture.allOf(pricesFuture, volumeFuture, hourlyVolumeFuture).get();
            prices = pricesFuture.join();
            fiveMinute = volumeFuture.join();
            hourlyVolume = hourlyVolumeFuture.join();
        } catch (InterruptedException interrupted) {
            pricesFuture.cancel(true);
            volumeFuture.cancel(true);
            hourlyVolumeFuture.cancel(true);
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (ExecutionException | CompletionException failure) {
            pricesFuture.cancel(true);
            volumeFuture.cancel(true);
            hourlyVolumeFuture.cancel(true);
            Throwable cause = failure.getCause();
            if (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof IOException) throw (IOException) cause;
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                throw (InterruptedException) cause;
            }
            throw new IOException("Could not retrieve market prices: "
                    + (cause == null ? failure.getMessage() : cause.getMessage()), cause);
        }

        progress.accept("Loading item mapping");
        JsonArray mapping = client.fetchMapping();
        progress.accept("Evaluating market opportunities");
        List<Opportunity> results = new ArrayList<>();
        int eligibleItems = 0;
        int shortlistedItems = 0;
        int pricedItems = 0;
        int activeItems = 0;
        int sustainedItems = 0;
        int affordableItems = 0;
        for (JsonElement element : mapping) {
            JsonObject item = element.getAsJsonObject();
            if (!item.has("limit") || item.get("limit").isJsonNull()) continue;
            eligibleItems++;
            int id = item.get("id").getAsInt();
            if (!isAllowedItem(id, allowedItemIds)) continue;
            if (!membersWorld && item.has("members") && !item.get("members").isJsonNull()
                    && item.get("members").getAsBoolean()) continue;
            shortlistedItems++;
            PriceSnapshot price = prices.get(id);
            if (price == null) continue;
            pricedItems++;
            String name = item.has("name") ? item.get("name").getAsString() : Integer.toString(id);
            FiveMinuteSnapshot activity = fiveMinute.get(id);
            if (activity == null || activity.balancedVolume() < minimumVolume5m) continue;
            activeItems++;
            if (hourlyVolume.getOrDefault(id, 0L) < MINIMUM_BALANCED_VOLUME_1H) continue;
            sustainedItems++;
            PriceSnapshot conservativePrice = activity.applyConservativeBounds(price);
            if (conservativePrice == null || !isWithinUnitBudget(conservativePrice, maximumUnitBudget)) continue;
            affordableItems++;
            OpportunityCalculator.calculate(name, conservativePrice, item.get("limit").getAsLong(),
                    activity.balancedVolume(), maxQuoteAgeSeconds,
                    minimumVolume5m, minimumReturnPercent).ifPresent(results::add);
        }
        results.sort(Comparator.comparingDouble((Opportunity item) ->
                item.estimatedNetProfitPerItem()
                        * Math.sqrt(Math.max(1L, item.volume5m()))).reversed());
        progress.accept("Scan: " + shortlistedItems + " shortlisted / " + eligibleItems
                + " tradeable; " + pricedItems + " priced; " + activeItems
                + " active; " + sustainedItems + " sustained; " + affordableItems + " affordable; "
                + results.size() + " profitable");
        return List.copyOf(results);
    }

    static boolean isAllowedItem(int itemId, Set<Integer> allowedItemIds) {
        return allowedItemIds == null || allowedItemIds.contains(itemId);
    }

    static boolean isWithinUnitBudget(PriceSnapshot price, long maximumUnitBudget) {
        return price != null && maximumUnitBudget > 0
                && price.hasUsablePrices()
                // lowPrice is the estimated buy side; the sell quote need not fit the bankroll.
                && price.lowPrice() <= maximumUnitBudget;
    }
}
