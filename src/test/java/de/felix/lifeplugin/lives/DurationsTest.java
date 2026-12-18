package de.felix.lifeplugin.lives;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class DurationsTest {
    @Test
    void stepsThroughPresetsAndSnapsCustomValues() {
        assertEquals(30, Durations.step(0, true));
        assertEquals(0, Durations.step(30, false));
        assertEquals(0, Durations.step(0, false));
        assertEquals(43_200, Durations.step(43_200, true));
        assertEquals(1_440, Durations.step(1_000, true));
        assertEquals(720, Durations.step(1_000, false));
        assertEquals(43_200, Durations.step(100_000, false));
    }

    @Test
    void formatsCompactDurations() {
        assertEquals("1m", Durations.compact(1));
        assertEquals("1h 30m", Durations.compact(90));
        assertEquals("1d", Durations.compact(1_440));
        assertEquals("2d 3h 4m", Durations.compact(2 * 1_440 + 3 * 60 + 4));
        assertEquals("0m", Durations.compact(0));
        Instant now = Instant.parse("2026-12-17T10:00:00Z");
        assertEquals(1, Durations.minutesUntil(now.plusSeconds(1), now));
        assertEquals(2, Durations.minutesUntil(now.plusSeconds(61), now));
        assertEquals(1, Durations.minutesUntil(now.minusSeconds(10), now));
        assertEquals(1_440, Durations.minutesUntil(now.plusSeconds(86_400), now));
    }
}
