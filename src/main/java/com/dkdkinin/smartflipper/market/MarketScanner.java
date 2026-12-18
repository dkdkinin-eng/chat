package com.dkdkinin.smartflipper.market;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Fetches public market data and ranks candidate flips. */
public final class MarketScanner {
    private final WikiPriceClient client;
    private final long maxQuoteAgeSeconds, minimumVolume5m;
    private final double minimumReturnPercent;

    public MarketScanner(WikiPriceClient client, long maxQuoteAgeSeconds,
                         long minimumVolume5m, double minimumReturnPercent) {
        this.client = client;
        this.maxQuoteAgeSeconds = maxQuoteAgeSeconds;
        this.minimumVolume5m = minimumVolume5m;
        this.minimumReturnPercent = minimumReturnPercent;
    }

    public List<Opportunity> scan() throws IOException, InterruptedException {
        Map<Integer, PriceSnapshot> prices = client.fetchLatest();
        Map<Integer, FiveMinuteSnapshot> fiveMinute = client.fetchFiveMinuteSnapshots();
        JsonArray mapping = client.fetchMapping();
        List<Opportunity> results = new ArrayList<>();
        for (JsonElement element : mapping) {
            JsonObject item = element.getAsJsonObject();
            if (!item.has("limit") || item.get("limit").isJsonNull()) continue;
            int id = item.get("id").getAsInt();
            PriceSnapshot price = prices.get(id);
            if (price == null) continue;
            String name = item.has("name") ? item.get("name").getAsString() : Integer.toString(id);
            FiveMinuteSnapshot activity = fiveMinute.get(id);
            if (activity == null) continue;
            PriceSnapshot conservativePrice = activity.applyConservativeBounds(price);
            if (conservativePrice == null) continue;
            OpportunityCalculator.calculate(name, conservativePrice, item.get("limit").getAsLong(),
                    activity.balancedVolume(), maxQuoteAgeSeconds,
                    minimumVolume5m, minimumReturnPercent).ifPresent(results::add);
        }
        results.sort(Comparator.comparingLong(
                Opportunity::estimatedNetProfitPerItem).reversed());
        return List.copyOf(results);
    }
}
