package net.runelite.client.plugins.microbot.smartflipper;

import com.dkdkinin.smartflipper.market.Opportunity;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;

/**
 * Records observed scanner candidates for later analysis.
 * These rows are market snapshots, not simulated or confirmed fills.
 */
public final class ScanHistoryWriter {
    private static final String HEADER =
            "timestamp_utc,item_id,item_name,reference_buy_price,reference_sell_price,"
            + "estimated_tax,estimated_net_profit,estimated_return_pct,volume_5m,buy_limit,quote_age_seconds";
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final int RETENTION_DAYS = 30;

    private final Path directory;
    private final int maxCandidates;

    public ScanHistoryWriter(Path directory, int maxCandidates) {
        if (directory == null || maxCandidates < 1) {
            throw new IllegalArgumentException("A directory and positive candidate limit are required.");
        }
        this.directory = directory;
        this.maxCandidates = maxCandidates;
    }

    public synchronized Path record(List<Opportunity> opportunities, long epochMillis) throws IOException {
        Files.createDirectories(directory);
        LocalDate date = Instant.ofEpochMilli(epochMillis).atZone(ZoneOffset.UTC).toLocalDate();
        pruneOldFiles(date);
        Path file = directory.resolve("scan-history-" + FILE_DATE.format(date) + ".csv");
        boolean needsHeader = !Files.exists(file) || Files.size(file) == 0L;

        try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            if (needsHeader) {
                writer.write(HEADER);
                writer.newLine();
            }
            String timestamp = Instant.ofEpochMilli(epochMillis).toString();
            int count = Math.min(maxCandidates, opportunities.size());
            for (int i = 0; i < count; i++) {
                Opportunity item = opportunities.get(i);
                writer.write(String.format(Locale.ROOT,
                        "%s,%d,%s,%d,%d,%d,%d,%.4f,%d,%d,%d",
                        timestamp, item.itemId(), csv(item.itemName()),
                        item.estimatedBuyPrice(), item.estimatedSellPrice(),
                        item.estimatedTax(), item.estimatedNetProfitPerItem(),
                        item.estimatedReturnPercent(), item.volume5m(),
                        item.estimatedBuyLimit(), item.quoteAgeSeconds()));
                writer.newLine();
            }
        }
        return file;
    }

    private void pruneOldFiles(LocalDate today) throws IOException {
        LocalDate cutoff = today.minusDays(RETENTION_DAYS);
        try (java.util.stream.Stream<Path> files = Files.list(directory)) {
            java.util.Iterator<Path> iterator = files.iterator();
            while (iterator.hasNext()) {
                Path candidate = iterator.next();
                String name = candidate.getFileName().toString();
                if (!name.startsWith("scan-history-") || !name.endsWith(".csv")) continue;
                String datePart = name.substring("scan-history-".length(), name.length() - ".csv".length());
                try {
                    if (LocalDate.parse(datePart, FILE_DATE).isBefore(cutoff)) {
                        Files.deleteIfExists(candidate);
                    }
                } catch (DateTimeParseException ignored) {
                    // Leave unrelated or manually renamed files untouched.
                }
            }
        }
    }

    private static String csv(String value) {
        String safe = value == null ? "" : value;
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }
}
