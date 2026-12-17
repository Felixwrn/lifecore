package de.felix.lifeplugin.audit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.*;

class AuditLogTest {
    @TempDir Path temporary;
    private final UUID alex = UUID.randomUUID();
    private final UUID sam = UUID.randomUUID();
    private final List<String> warnings = new CopyOnWriteArrayList<>();

    private static AuditLog.Entry entry(UUID player, String name, int before, int after, String cause) {
        return new AuditLog.Entry(Instant.parse("2026-12-17T10:15:30.123Z"), "Admin", player, name, before, after, cause);
    }

    @Test
    void recordsOneLinePerChangeAndReadsHistoryNewestFirst() throws Exception {
        Path file = temporary.resolve("audit.log");
        try (AuditLog log = new AuditLog(file, warnings::add)) {
            log.append(entry(alex, "Alex", 3, 2, "DEATH"));
            log.append(entry(sam, "Sam", 3, 4, "KILL_STEAL"));
            log.append(new AuditLog.Entry(Instant.EPOCH, "Evil\tActor\nX", alex, "Al\rex", 2, 5, "ADMIN"));
            List<AuditLog.Entry> history = log.history(alex, 10).get();
            assertEquals(2, history.size());
            assertEquals(5, history.get(0).newLives());
            assertEquals("Evil Actor X", history.get(0).actor());
            assertEquals("Al ex", history.get(0).name());
            assertEquals("DEATH", history.get(1).cause());
            assertEquals(Instant.parse("2026-12-17T10:15:30Z"), history.get(1).time());
            assertEquals(1, log.history(alex, 1).get().size());
        }
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertEquals(3, lines.size());
        assertTrue(lines.stream().allMatch(line -> line.split("\t", -1).length == 7), lines.toString());
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void rotatesFullFilesAndKeepsHistoryAcrossThem() throws Exception {
        Path file = temporary.resolve("audit.log");
        try (AuditLog log = new AuditLog(file, 1_024, 2, warnings::add)) {
            for (int index = 0; index < 60; index++) log.append(entry(index % 2 == 0 ? alex : sam, "P", index, index + 1, "ADMIN"));
            List<AuditLog.Entry> history = log.history(alex, 100).get();
            assertFalse(history.isEmpty());
            assertEquals(59, history.get(0).newLives());
            for (int index = 1; index < history.size(); index++) {
                assertEquals(history.get(index - 1).oldLives() - 2, history.get(index).oldLives());
            }
        }
        assertTrue(Files.size(file) <= 1_024);
        assertTrue(Files.exists(temporary.resolve("audit.log.1")));
        assertTrue(Files.exists(temporary.resolve("audit.log.2")));
        assertFalse(Files.exists(temporary.resolve("audit.log.3")));
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void skipsMalformedLinesAndReportsClosedLog() throws Exception {
        Path file = temporary.resolve("audit.log");
        Files.writeString(file, "garbage\nnot\ta\tvalid\tline\t1\t2\tX\n" + Instant.EPOCH + "\tA\t" + alex + "\tAlex\t1\t0\tDEATH\n");
        AuditLog log = new AuditLog(file, warnings::add);
        List<AuditLog.Entry> history = new ArrayList<>(log.history(alex, 5).get());
        assertEquals(1, history.size());
        assertEquals(0, history.getFirst().newLives());
        log.close();
        log.append(entry(alex, "Alex", 0, 1, "REVIVE"));
        assertEquals(1, warnings.size());
        assertThrows(ExecutionException.class, () -> log.history(alex, 5).get());
        assertThrows(IllegalArgumentException.class, () -> new AuditLog(file, 10, 1, warnings::add));
    }
}
