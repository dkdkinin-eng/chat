package net.runelite.client.plugins.microbot.smartflipper;

import com.dkdkinin.smartflipper.market.Opportunity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionHistoryWriterTest {
    @TempDir
    Path tempDir;

    @Test
    void writesHeaderAndEscapesCsvFields() throws Exception {
        ExecutionHistoryWriter writer = new ExecutionHistoryWriter(tempDir, 30);
        Opportunity opportunity = new Opportunity(4151, "Whip, \"test\"", 100, 120,
                2, 18, 18.0, 10, 500, 5);

        writer.append(Instant.parse("2026-12-18T12:00:00Z"), opportunity,
                "COMPLETE", 2, 2, 202, 240, 0, "sold, collected");

        Path file = tempDir.resolve("executions-2026-12-18.csv");
        List<String> lines = Files.readAllLines(file);
        assertEquals(2, lines.size());
        assertTrue(lines.get(0).startsWith("timestamp_utc,item_id,item_name"));
        assertTrue(lines.get(1).contains("\"Whip, \"\"test\"\"\""));
        assertTrue(lines.get(1).contains("\"sold, collected\""));
        assertTrue(lines.get(1).contains(",38,0,"));
    }

    @Test
    void prunesOnlyExecutionFilesOlderThanRetention() throws Exception {
        Path old = tempDir.resolve("executions-2026-01-01.csv");
        Path recent = tempDir.resolve("executions-2026-12-17.csv");
        Path unrelated = tempDir.resolve("notes.csv");
        Files.writeString(old, "old");
        Files.writeString(recent, "recent");
        Files.writeString(unrelated, "keep");

        ExecutionHistoryWriter writer = new ExecutionHistoryWriter(tempDir, 30);
        Opportunity opportunity = new Opportunity(4151, "Whip", 100, 120,
                2, 18, 18.0, 10, 500, 5);
        writer.append(Instant.parse("2026-12-18T12:00:00Z"), opportunity,
                "NO_FILL", 0, 0, 0, 0, 0, "none");

        assertFalse(Files.exists(old));
        assertTrue(Files.exists(recent));
        assertTrue(Files.exists(unrelated));
    }
}
