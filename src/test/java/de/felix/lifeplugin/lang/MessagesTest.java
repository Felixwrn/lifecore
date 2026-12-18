package de.felix.lifeplugin.lang;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class MessagesTest {
    @TempDir Path temporary;

    private static InputStream bundled(String path) { return MessagesTest.class.getClassLoader().getResourceAsStream(path); }

    private static Messages load(Path folder, String defaultLanguage, List<String> warnings) throws IOException {
        return Messages.load(MessagesTest::bundled, folder, defaultLanguage, warnings::add);
    }

    @Test
    void bundledLanguagesHaveTheSameKeysAndPlaceholders() throws IOException {
        Messages messages = load(null, Messages.AUTO, new ArrayList<>());
        assertEquals(List.of("en", "de"), messages.codes());
        assertEquals(messages.catalogue("en").keySet(), messages.catalogue("de").keySet());
        for (String key : messages.catalogue("en").keySet()) {
            assertEquals(Messages.placeholders(messages.catalogue("en").get(key)),
                    Messages.placeholders(messages.catalogue("de").get(key)), key);
        }
        assertEquals("English", messages.displayName("en"));
        assertEquals("Deutsch", messages.displayName("de"));
    }

    /** Every key in the code has a text, and every text is used; keys are always string literals. */
    @Test
    void codeAndCatalogueUseTheSameKeys() throws IOException {
        Set<String> used = new TreeSet<>();
        Pattern literal = Pattern.compile("\"((?:msg|gui)\\.[a-z0-9_.]+)\"");
        try (Stream<Path> sources = Files.walk(Path.of("src/main/java"))) {
            for (Path source : sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                Matcher matcher = literal.matcher(Files.readString(source, StandardCharsets.UTF_8));
                while (matcher.find()) used.add(matcher.group(1));
            }
        }
        Set<String> known = new TreeSet<>(load(null, Messages.AUTO, new ArrayList<>()).catalogue("en").keySet());
        known.remove(Messages.NAME_KEY);
        assertEquals(known, used);
    }

    @Test
    void formatsPlaceholdersAsPlainTextAndFallsBack() throws IOException {
        Messages messages = load(null, Messages.AUTO, new ArrayList<>());
        assertEquals("§aLeben von Alex: 3 → 2", messages.format("de", "msg.lives.changed", "player", "Alex", "old", 3, "new", 2));
        assertEquals("§aLives of Alex: 3 → 2", messages.format("en", "msg.lives.changed", "player", "Alex", "old", 3, "new", 2));
        // Values cannot inject colours or extra lines; unknown placeholders stay visible.
        assertEquals("§aMode saved: ?4Red mode", messages.format("en", "msg.mode.saved", "mode", "§4Red\nmode"));
        assertEquals("§aLives of {player}: 1 → 0", messages.format("en", "msg.lives.changed", "old", 1, "new", 0));
        assertEquals("missing.key", messages.format("de", "missing.key"));
        assertEquals("§aPlayer data flushed.", messages.format("xx", "msg.lifecore.flushed"));
        assertEquals(List.of("§7Rechtsklick: ein Leben erhalten", "§7Kann gehandelt werden"),
                messages.lines("de", "gui.life_item.lore"));
        assertThrows(IllegalArgumentException.class, () -> messages.format("en", "msg.mode.saved", "mode"));
    }

    @Test
    void resolvesChoiceClientLanguageAndServerDefault() throws IOException {
        Messages auto = load(null, Messages.AUTO, new ArrayList<>());
        assertEquals("en", auto.serverDefault());
        assertEquals("de", auto.resolve("de", "en_us"));
        assertEquals("de", auto.resolve(Messages.AUTO, "de_DE"));
        assertEquals("de", auto.resolve(Messages.AUTO, "de_at"));
        assertEquals("en", auto.resolve(Messages.AUTO, "fr_fr"));
        assertEquals("en", auto.resolve(Messages.AUTO, null));
        // A language that is no longer available behaves like auto.
        assertEquals("de", auto.resolve("fr", "de_ch"));
        Messages german = load(null, "de", new ArrayList<>());
        assertEquals("de", german.serverDefault());
        assertEquals("de", german.resolve(Messages.AUTO, "fr_fr"));
        assertEquals("en", german.resolve("en", "de_de"));
    }

    @Test
    void dataFolderOverridesTextsAndAddsLanguages() throws IOException {
        Path folder = Files.createDirectories(temporary.resolve("lang"));
        Files.writeString(folder.resolve("de.json"), """
                {"msg.lifecore.flushed": "§aGespeichert!", "unknown.key": "ignored"}
                """, StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("fr.json"), """
                {"language.name": "Français", "msg.revive.self": "§cTu ne peux pas te ranimer toi-même."}
                """, StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("pt_br.json"), "{\"language.name\": \"Português\"}", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("broken.json"), "{\"msg.revive.self\": 1}", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("es.json"), "{\"msg.revive.self\": \"a\", \"msg.revive.self\": \"b\"}", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("BAD NAME.json"), "{}", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("it.json"), "{\"msg.revive.self\": \"bad\\u0007bell\"}", StandardCharsets.UTF_8);
        List<String> warnings = new ArrayList<>();
        Messages messages = load(folder, Messages.AUTO, warnings);

        assertEquals(List.of("en", "de", "fr", "pt_br"), messages.codes());
        assertEquals("§aGespeichert!", messages.format("de", "msg.lifecore.flushed"));
        assertEquals("§cDu kannst dich nicht selbst wiederbeleben.", messages.format("de", "msg.revive.self"));
        assertEquals("Français", messages.displayName("fr"));
        assertEquals("§cTu ne peux pas te ranimer toi-même.", messages.format("fr", "msg.revive.self"));
        assertEquals("§aPlayer data flushed.", messages.format("fr", "msg.lifecore.flushed"));
        assertEquals("fr", messages.resolve(Messages.AUTO, "fr_ca"));
        assertEquals("pt_br", messages.resolve(Messages.AUTO, "pt_BR"));
        assertFalse(messages.catalogue("de").containsKey("unknown.key"));
        assertEquals(4, warnings.size(), warnings.toString());
    }

    @Test
    void oversizedFilesAreSkipped() throws IOException {
        Path folder = Files.createDirectories(temporary.resolve("lang"));
        Files.writeString(folder.resolve("nl.json"), "{\"msg.revive.self\": \"" + "a".repeat(300_000) + "\"}");
        List<String> warnings = new ArrayList<>();
        Messages messages = load(folder, Messages.AUTO, warnings);
        assertFalse(messages.has("nl"));
        assertEquals(1, warnings.size());
    }
}
