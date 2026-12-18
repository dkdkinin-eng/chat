package net.runelite.client.plugins.microbot.smartflipper;

import com.dkdkinin.smartflipper.market.Opportunity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** Persists actual execution outcomes separately from indicative market snapshots. */
final class ExecutionHistoryWriter {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final String HEADER =
            "timestamp_utc,item_id,item_name,status,bought_quantity,sold_quantity,"
                    + "spent_gp,net_proceeds_gp,net_cashflow_gp,remaining_inventory,message";

    private final Path directory;
    private final int retentionDays;

    ExecutionHistoryWriter(Path directory, int retentionDays) {
        if (directory == null || retentionDays < 1) {
            throw new IllegalArgumentException("directory and positive retention are required");
        }
        this.directory = directory;
        this.retentionDays = retentionDays;
    }

    synchronized void append(Instant timestamp, Opportunity opportunity, String status,
                             long boughtQuantity, long soldQuantity, long spentGp,
                             long netProceedsGp, long remainingInventory, String message)
            throws IOException {
        if (timestamp == null || opportunity == null || status == null || status.trim().isEmpty()) {
            throw new IllegalArgumentException("execution record fields are required");
        }
        Files.createDirectories(directory);
        LocalDate date = timestamp.atZone(ZoneOffset.UTC).toLocalDate();
        Path file = directory.resolve("executions-" + DATE.format(date) + ".csv");
        List<String> lines = new ArrayList<>(2);
        if (!Files.exists(file) || Files.size(file) == 0) lines.add(HEADER);
        long netCashflow = netProceedsGp - spentGp;
        lines.add(String.join(",",
                csv(timestamp.toString()),
                Integer.toString(opportunity.itemId()),
                csv(opportunity.itemName()),
                csv(status),
                Long.toString(boughtQuantity),
                Long.toString(soldQuantity),
                Long.toString(spentGp),
                Long.toString(netProceedsGp),
                Long.toString(netCashflow),
                Long.toString(remainingInventory),
                csv(message == null ? "" : message)));
        Files.write(file, lines, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        prune(date);
    }

    private void prune(LocalDate today) throws IOException {
        LocalDate cutoff = today.minusDays(retentionDays);
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "executions-*.csv")) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                if (name.length() != "executions-YYYY-MM-DD.csv".length()) continue;
                String datePart = name.substring("executions-".length(), name.length() - ".csv".length());
                try {
                    if (LocalDate.parse(datePart, DATE).isBefore(cutoff)) Files.deleteIfExists(file);
                } catch (RuntimeException ignored) {
                    // Ignore files that do not use the expected date format.
                }
            }
        }
    }

    private static String csv(String value) {
        String safe = value == null ? "" : value;
        return "\"" + safe.replace("\"", "\"\"")
                .replace("\r", " ").replace("\n", " ") + "\"";
    }
}
