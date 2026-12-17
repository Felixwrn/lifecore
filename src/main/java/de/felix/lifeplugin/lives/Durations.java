package de.felix.lifeplugin.lives;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Ban duration presets and compact formatting such as {@code 1d 2h 30m}. */
public final class Durations {
    /** Presets offered by the mode builder, in minutes; 0 means permanent. */
    public static final List<Integer> PRESETS = List.of(0, 30, 60, 180, 360, 720, 1_440, 4_320, 10_080, 43_200);

    private Durations() { }

    /** The next longer or shorter preset; values between presets snap to the neighbouring preset. */
    public static int step(int current, boolean longer) {
        if (longer) {
            for (int preset : PRESETS) if (preset > current) return preset;
            return current;
        }
        for (int index = PRESETS.size() - 1; index >= 0; index--) if (PRESETS.get(index) < current) return PRESETS.get(index);
        return 0;
    }

    /** Whole minutes until {@code end}, rounded up and at least 1. */
    public static long minutesUntil(Instant end, Instant now) {
        long seconds = Math.max(0, Duration.between(now, end).getSeconds());
        return Math.max(1, (seconds + 59) / 60);
    }

    /** {@code 90} becomes {@code 1h 30m}; {@code 1440} becomes {@code 1d}. */
    public static String compact(long minutes) {
        if (minutes <= 0) return "0m";
        long days = minutes / 1_440;
        long hours = minutes % 1_440 / 60;
        long rest = minutes % 60;
        StringBuilder text = new StringBuilder();
        if (days > 0) text.append(days).append('d');
        if (hours > 0) text.append(text.isEmpty() ? "" : " ").append(hours).append('h');
        if (rest > 0) text.append(text.isEmpty() ? "" : " ").append(rest).append('m');
        return text.toString();
    }
}
