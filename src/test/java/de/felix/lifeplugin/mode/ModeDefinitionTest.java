package de.felix.lifeplugin.mode;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ModeDefinitionTest {
    @Test
    void boundsAllowValidDeclarativeModes() {
        var mode = new ModeDefinition("survival_26-3", "Survival", "First line\nSecond line", "DIAMOND",
                3, 10, true, true, 1, false);
        assertEquals("survival_26-3", mode.id());
        assertDoesNotThrow(() -> new ModeDefinition("a", "A", "", "NETHER_STAR",
                1, ModeDefinition.MAX_LIVES, false, true, ModeDefinition.MAX_LIVES, true));
    }

    @Test
    void rejectsUnsafeIdentifiersAndIcons() {
        for (String id : new String[]{"", "../escape", "a/b", "a\\b", "Upper", ".hidden", "a".repeat(49)}) {
            assertThrows(IllegalArgumentException.class, () -> ModeDefinition.validateId(id), id);
        }
        assertThrows(IllegalArgumentException.class, () -> ModeDefinition.validateId(null));
        for (String icon : new String[]{"AIR", "CAVE_AIR", "WATER", "POWDER_SNOW", "LEGACY_DIAMOND", "NOT_A_MATERIAL", "diamond", "../DIAMOND"}) {
            assertThrows(IllegalArgumentException.class, () -> mode("A", "", icon, 3, 10, 1), icon);
        }
    }

    @Test
    void rejectsInvalidTextAndRules() {
        for (String name : new String[]{"", " ", "a".repeat(65), "line\nline", "bad\u0000", "bad\uD800"}) {
            assertThrows(IllegalArgumentException.class, () -> mode(name, "", "DIAMOND", 3, 10, 1));
        }
        for (String description : new String[]{"a".repeat(1_025), "bad\rvalue", "bad\u0000", "bad\uDC00"}) {
            assertThrows(IllegalArgumentException.class, () -> mode("A", description, "DIAMOND", 3, 10, 1));
        }
        assertThrows(IllegalArgumentException.class, () -> mode("A", "", "DIAMOND", 0, 10, 1));
        assertThrows(IllegalArgumentException.class, () -> mode("A", "", "DIAMOND", 11, 10, 1));
        assertThrows(IllegalArgumentException.class, () -> mode("A", "", "DIAMOND", 3, 10_001, 1));
        assertThrows(IllegalArgumentException.class, () -> mode("A", "", "DIAMOND", 3, 10, -1));
        assertThrows(IllegalArgumentException.class, () -> mode("A", "", "DIAMOND", 3, 10, 11));
    }

    @Test
    void banDurationIsBoundedAndOlderConstructorsKeepThePreviousBehaviour() {
        assertDoesNotThrow(() -> banMode(0));
        assertDoesNotThrow(() -> banMode(ModeDefinition.MAX_BAN_MINUTES));
        assertThrows(IllegalArgumentException.class, () -> banMode(-1));
        assertThrows(IllegalArgumentException.class, () -> banMode(ModeDefinition.MAX_BAN_MINUTES + 1));
        var old = mode("A", "", "DIAMOND", 3, 10, 1);
        assertEquals(0, old.banMinutes());
        assertFalse(old.allowRevive());
        assertFalse(old.lifeItems());
    }

    @Test
    void templateIsAValidStartForTheBuilder() {
        var template = ModeDefinition.template("custom_mode");
        assertEquals("custom_mode", template.id());
        assertEquals("custom_mode", template.name());
        assertTrue(template.startingLives() <= template.maxLives());
        assertTrue(template.allowRevive());
        assertFalse(template.banOnZero());
        assertEquals(0, template.banMinutes());
        assertThrows(IllegalArgumentException.class, () -> ModeDefinition.template("../escape"));
    }

    private static ModeDefinition banMode(int minutes) {
        return new ModeDefinition("mode", "A", "", "DIAMOND", 3, 10, true, false, 0, true, minutes, false, false);
    }

    private static ModeDefinition mode(String name, String description, String icon, int starting, int max, int steal) {
        return new ModeDefinition("mode", name, description, icon, starting, max, true, true, steal, false);
    }
}
