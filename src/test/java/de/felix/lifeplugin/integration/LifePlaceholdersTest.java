package de.felix.lifeplugin.integration;

import de.felix.lifeplugin.mode.ModeDefinition;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LifePlaceholdersTest {
    private final ModeDefinition mode = new ModeDefinition("lifesteal", "Lifesteal", "", "EMERALD", 3, 5, true, true, 1, false);

    @Test
    void resolvesKnownPlaceholders() {
        assertEquals("2", LifePlaceholders.value("lives", 2, mode, "de", "yes", "no"));
        assertEquals("5", LifePlaceholders.value("max_lives", 2, mode, "de", "yes", "no"));
        assertEquals("3", LifePlaceholders.value("STARTING_LIVES", 2, mode, "de", "yes", "no"));
        assertEquals("Lifesteal", LifePlaceholders.value("mode", null, mode, null, "yes", "no"));
        assertEquals("lifesteal", LifePlaceholders.value("mode_id", null, mode, null, "yes", "no"));
        assertEquals("no", LifePlaceholders.value("eliminated", 2, mode, "de", "yes", "no"));
        assertEquals("yes", LifePlaceholders.value("eliminated", 0, mode, "de", "yes", "no"));
        assertEquals("de", LifePlaceholders.value("language", 2, mode, "de", "yes", "no"));
        assertEquals("§c❤❤§7❤❤❤", LifePlaceholders.value("hearts", 2, mode, "de", "yes", "no"));
        assertNull(LifePlaceholders.value("unknown", 2, mode, "de", "yes", "no"));
    }

    @Test
    void everyListedPlaceholderResolves() {
        assertEquals(LifePlaceholders.NAMES.size(), java.util.Set.copyOf(LifePlaceholders.NAMES).size());
        for (String name : LifePlaceholders.NAMES) {
            assertNotNull(LifePlaceholders.value(name, 1, mode, "en", "yes", "no"), name);
            assertNotNull(LifePlaceholders.value(name, null, mode, null, "yes", "no"), name);
        }
    }

    @Test
    void unknownPlayersAndLargeValuesStayReadable() {
        assertEquals("", LifePlaceholders.value("lives", null, mode, null, "yes", "no"));
        assertEquals("", LifePlaceholders.value("eliminated", null, mode, null, "yes", "no"));
        assertEquals("", LifePlaceholders.value("hearts", null, mode, null, "yes", "no"));
        assertEquals("§c" + "❤".repeat(20), LifePlaceholders.hearts(500, 1_000));
        assertEquals("§c❤❤❤❤❤❤❤", LifePlaceholders.hearts(7, 3));
        assertEquals("§c§7❤", LifePlaceholders.hearts(0, 1));
    }
}
