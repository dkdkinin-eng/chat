package com.dkdkinin.smartflipper.market;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** Client for the OSRS Wiki Real-Time Prices API. */
public final class WikiPriceClient {
    private static final String BASE = "https://prices.runescape.wiki/api/v2/osrs";
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private final String userAgent;
    private JsonArray mappingCache;
    private long mappingCacheFetchedAtMillis;

    public WikiPriceClient(String userAgent) {
        if (userAgent == null || userAgent.isBlank())
            throw new IllegalArgumentException("A descriptive User-Agent is required.");
        this.userAgent = userAgent;
    }

    public Map<Integer, PriceSnapshot> fetchLatest() throws IOException, InterruptedException {
        JsonObject data = get("/latest").getAsJsonObject("data");
        long fetchedAt = System.currentTimeMillis() / 1000L;
        Map<Integer, PriceSnapshot> prices = new HashMap<>();
        for (Map.Entry<String, com.google.gson.JsonElement> e : data.entrySet()) {
            int id = Integer.parseInt(e.getKey());
            JsonObject item = e.getValue().getAsJsonObject();
            prices.put(id, new PriceSnapshot(id, number(item, "low"), number(item, "high"),
                    number(item, "lowTime"), number(item, "highTime"), fetchedAt));
        }
        return Map.copyOf(prices);
    }

    public Map<Integer, Long> fetchFiveMinuteVolume() throws IOException, InterruptedException {
        JsonObject response = get("/5m");
        long bucketTimestamp = number(response, "timestamp");
        long now = System.currentTimeMillis() / 1000L;
        // The API timestamp identifies the start of the five-minute bucket.
        // Reject missing, future, or unusually delayed buckets rather than
        // treating stale activity as current liquidity.
        long bucketAge = now - bucketTimestamp;
        if (bucketTimestamp <= 0 || bucketAge < -60 || bucketAge > 600) {
            return Map.of();
        }

        JsonObject data = response.getAsJsonObject("data");
        Map<Integer, Long> volumes = new HashMap<>();
        for (Map.Entry<String, com.google.gson.JsonElement> e : data.entrySet()) {
            JsonObject item = e.getValue().getAsJsonObject();
            long buyVolume = number(item, "highPriceVolume");
            long sellVolume = number(item, "lowPriceVolume");
            // Require activity on both sides; a one-sided spike must not
            // make an item look liquid enough to flip.
            volumes.put(Integer.parseInt(e.getKey()), Math.min(buyVolume, sellVolume));
        }
        return Map.copyOf(volumes);
    }

    public synchronized JsonArray fetchMapping() throws IOException, InterruptedException {
        long now = System.currentTimeMillis();
        if (mappingCache != null && now - mappingCacheFetchedAtMillis < Duration.ofHours(1).toMillis()) {
            return mappingCache;
        }
        mappingCache = getElement("/mapping").getAsJsonArray();
        mappingCacheFetchedAtMillis = now;
        return mappingCache;
    }

    private JsonObject get(String path) throws IOException, InterruptedException {
        return getElement(path).getAsJsonObject();
    }

    private JsonElement getElement(String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(BASE + path))
                .timeout(Duration.ofSeconds(20))
                .header("User-Agent", userAgent).header("Accept", "application/json").GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200)
            throw new IOException("OSRS Wiki API returned HTTP " + response.statusCode());
        return new JsonParser().parse(response.body());
    }

    private static long number(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull()
                ? object.get(key).getAsLong() : 0L;
    }
}
