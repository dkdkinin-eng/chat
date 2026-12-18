package net.runelite.client.plugins.microbot.smartflipper;

import com.dkdkinin.smartflipper.market.Opportunity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ScanHistoryWriterTest {
    @TempDir
    Path tempDirectory;

    @Test
    void writesHeaderAndEscapedCandidateRows() throws Exception {
        ScanHistoryWriter writer = new ScanHistoryWriter(tempDirectory, 20);
        Opportunity opportunity = new Opportunity(4151, "Whip, \"abyssal\"",
                1_000_000, 1_050_000, 21_000, 29_000,
                2.9, 8, 500, 12);

        Path file = writer.record(List.of(opportunity), 1_800_000_000_000L);
        String csv = Files.readString(file);

        assertTrue(csv.startsWith("timestamp_utc,item_id,item_name,"));
        assertTrue(csv.contains("\"Whip, \"\"abyssal\"\"\""));
        assertTrue(csv.contains(",1000000,1050000,21000,29000,2.9000,500,8,12"));
    }

    @Test
    void limitsRowsToConfiguredCandidateCount() throws Exception {
        ScanHistoryWriter writer = new ScanHistoryWriter(tempDirectory, 1);
        Opportunity first = new Opportunity(1, "First", 100, 120, 2, 18, 18.0, 100, 20, 2);
        Opportunity second = new Opportunity(2, "Second", 100, 120, 2, 18, 18.0, 100, 20, 2);

        Path file = writer.record(List.of(first, second), 1_800_000_000_000L);
        String csv = Files.readString(file);

        assertTrue(csv.contains("First"));
        org.junit.jupiter.api.Assertions.assertFalse(csv.contains("Second"));
    }
    @Test
    void prunesHistoryOlderThanThirtyDaysButKeepsOtherFiles() throws Exception {
        long timestamp = 1_800_000_000_000L;
        java.time.LocalDate today = java.time.Instant.ofEpochMilli(timestamp)
                .atZone(java.time.ZoneOffset.UTC).toLocalDate();
        Path oldFile = tempDirectory.resolve("scan-history-" + today.minusDays(31) + ".csv");
        Path unrelated = tempDirectory.resolve("notes.csv");
        Files.writeString(oldFile, "old");
        Files.writeString(unrelated, "keep");

        ScanHistoryWriter writer = new ScanHistoryWriter(tempDirectory, 20);
        writer.record(List.of(), timestamp);

        org.junit.jupiter.api.Assertions.assertFalse(Files.exists(oldFile));
        assertTrue(Files.exists(unrelated));
    }

}
