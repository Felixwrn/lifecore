package de.felix.lifeplugin.integration;

import de.felix.lifeplugin.mode.ModeDefinition;

import java.util.List;
import java.util.Locale;

/** PlaceholderAPI values, independent of PlaceholderAPI so they can be tested without it. */
public final class LifePlaceholders {
    /** Hearts shown by {@code %lifecore_hearts%} at most, so large maxima stay readable. */
    public static final int MAX_HEARTS = 20;
    /** Every supported placeholder name, without the {@code lifecore_} prefix. */
    public static final List<String> NAMES = List.of("lives", "max_lives", "starting_lives", "mode", "mode_id",
            "eliminated", "language", "hearts");

    private LifePlaceholders() { }

    /**
     * @param lives the player's lives, or {@code null} if their data is not loaded
     * @return the value, or {@code null} for an unknown placeholder
     */
    public static String value(String parameter, Integer lives, ModeDefinition mode, String language,
                               String yes, String no) {
        return switch (parameter.toLowerCase(Locale.ROOT)) {
            case "lives" -> lives == null ? "" : Integer.toString(lives);
            case "max_lives" -> Integer.toString(mode.maxLives());
            case "starting_lives" -> Integer.toString(mode.startingLives());
            case "mode" -> mode.name();
            case "mode_id" -> mode.id();
            case "eliminated" -> lives == null ? "" : lives == 0 ? yes : no;
            case "language" -> language == null ? "" : language;
            case "hearts" -> lives == null ? "" : hearts(lives, mode.maxLives());
            default -> null;
        };
    }

    static String hearts(int lives, int maximum) {
        int full = Math.min(lives, MAX_HEARTS);
        int empty = Math.max(0, Math.min(maximum, MAX_HEARTS) - full);
        return "§c" + "❤".repeat(full) + (empty > 0 ? "§7" + "❤".repeat(empty) : "");
    }
}
