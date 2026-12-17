package de.felix.lifeplugin.lang;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.felix.lifeplugin.mode.ModeCodec;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Immutable message catalogue. Bundled languages can be overridden key by key with
 * {@code lang/<code>.json} in the data folder; further files there add languages.
 * A missing text falls back to English, then to the key itself.
 */
public final class Messages {
    public static final String AUTO = "auto";
    public static final String FALLBACK = "en";
    public static final List<String> BUNDLED = List.of("en", "de");
    /** Display name of a language in the language menu. */
    public static final String NAME_KEY = "language.name";
    private static final Pattern CODE = Pattern.compile("[a-z]{2,3}(?:_[a-z0-9]{2,8})?");
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]*(?:\\.[a-z0-9_]+)+");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-z_]+)}");
    private static final int MAX_FILE_BYTES = 262_144;
    private static final int MAX_FILES = 64;
    private static final int MAX_VALUE_LENGTH = 1_024;

    private final Map<String, Map<String, String>> languages;
    private final Map<String, String> english;
    private final String serverDefault;

    private Messages(Map<String, Map<String, String>> languages, String serverDefault) {
        this.languages = languages;
        this.english = languages.get(FALLBACK);
        this.serverDefault = serverDefault;
    }

    /**
     * Loads the bundled languages and the optional files in {@code folder}. Invalid optional
     * files are skipped with a warning; a broken bundled file is a packaging error.
     *
     * @param defaultLanguage {@link #AUTO} or a language code; used when no client language is known
     */
    public static Messages load(Function<String, InputStream> resources, Path folder, String defaultLanguage,
                                Consumer<String> warnings) throws IOException {
        Map<String, Map<String, String>> loaded = new LinkedHashMap<>();
        for (String code : BUNDLED) {
            try (InputStream input = resources.apply("lang/" + code + ".json")) {
                if (input == null) throw new IOException("Missing bundled language " + code);
                loaded.put(code, parse(input.readNBytes(MAX_FILE_BYTES + 1), null));
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Invalid bundled language " + code + ": " + invalid.getMessage(), invalid);
            }
        }
        Map<String, String> reference = loaded.get(FALLBACK);
        if (folder != null && Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
            List<Path> files;
            try (var listing = Files.list(folder)) {
                files = listing.filter(path -> path.getFileName().toString().endsWith(".json")).sorted().toList();
            }
            if (files.size() > MAX_FILES) throw new IOException("Too many language files in " + folder.getFileName());
            for (Path file : files) {
                String name = file.getFileName().toString();
                String code = name.substring(0, name.length() - 5).toLowerCase(Locale.ROOT);
                try {
                    if (!CODE.matcher(code).matches()) throw new IllegalArgumentException("invalid language code");
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("not a regular file");
                    byte[] bytes;
                    try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                        bytes = input.readNBytes(MAX_FILE_BYTES + 1);
                    }
                    Map<String, String> overrides = parse(bytes, reference);
                    Map<String, String> merged = new HashMap<>(loaded.getOrDefault(code, Map.of()));
                    merged.putAll(overrides);
                    loaded.put(code, Map.copyOf(merged));
                } catch (IOException | IllegalArgumentException invalid) {
                    warnings.accept("Skipped language file " + name + ": " + invalid.getMessage());
                }
            }
        }
        Map<String, Map<String, String>> immutable = new LinkedHashMap<>();
        loaded.forEach((code, texts) -> immutable.put(code, Map.copyOf(texts)));
        String fallback = defaultLanguage != null && immutable.containsKey(defaultLanguage) ? defaultLanguage : FALLBACK;
        return new Messages(Collections.unmodifiableMap(immutable), fallback);
    }

    /** Only keys known to the reference (English) catalogue are accepted from optional files. */
    private static Map<String, String> parse(byte[] bytes, Map<String, String> reference) throws IOException {
        if (bytes.length > MAX_FILE_BYTES) throw new IllegalArgumentException("file is too large");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("file is not valid UTF-8");
        }
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        JsonObject object = ModeCodec.parseJson(text);
        Map<String, String> texts = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            String key = entry.getKey();
            if (!KEY.matcher(key).matches()) throw new IllegalArgumentException("invalid key " + key);
            if (reference != null && !reference.containsKey(key)) continue;
            JsonElement value = entry.getValue();
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("value of " + key + " must be a string");
            }
            String message = value.getAsString();
            if (message.length() > MAX_VALUE_LENGTH) throw new IllegalArgumentException("value of " + key + " is too long");
            for (int index = 0; index < message.length(); index++) {
                char character = message.charAt(index);
                if (Character.isISOControl(character) && character != '\n') {
                    throw new IllegalArgumentException("value of " + key + " contains control characters");
                }
            }
            texts.put(key, message);
        }
        return texts;
    }

    /** Available language codes: bundled languages first, then additional files in name order. */
    public List<String> codes() { return List.copyOf(languages.keySet()); }

    public boolean has(String code) { return code != null && languages.containsKey(code); }

    public String displayName(String code) {
        Map<String, String> texts = languages.get(code);
        String name = texts == null ? null : texts.get(NAME_KEY);
        return name == null || name.isBlank() ? code : name;
    }

    /** The language used when neither a player choice nor a client language applies. */
    public String serverDefault() { return serverDefault; }

    /**
     * Picks the language for a player: an explicit, available choice wins; {@link #AUTO} (or a
     * removed language) follows the client locale such as {@code de_de}, then the server default.
     */
    public String resolve(String preference, String clientLocale) {
        if (preference != null && !AUTO.equals(preference) && languages.containsKey(preference)) return preference;
        if (clientLocale != null && !clientLocale.isBlank()) {
            String locale = clientLocale.toLowerCase(Locale.ROOT).replace('-', '_');
            if (languages.containsKey(locale)) return locale;
            int separator = locale.indexOf('_');
            String base = separator > 0 ? locale.substring(0, separator) : locale;
            if (languages.containsKey(base)) return base;
        }
        return serverDefault;
    }

    /**
     * Formats {@code key} in {@code language}. {@code arguments} are name/value pairs for
     * {@code {name}} placeholders; values are inserted as plain text without colour codes.
     */
    public String format(String language, String key, Object... arguments) {
        Objects.requireNonNull(key, "key");
        if (arguments.length % 2 != 0) throw new IllegalArgumentException("Placeholder arguments must be name/value pairs");
        String template = template(language, key);
        if (arguments.length == 0 || template.indexOf('{') < 0) return template;
        Map<String, String> values = new HashMap<>();
        for (int index = 0; index < arguments.length; index += 2) {
            values.put(String.valueOf(arguments[index]), plain(String.valueOf(arguments[index + 1])));
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder result = new StringBuilder(template.length() + 32);
        while (matcher.find()) {
            String value = values.get(matcher.group(1));
            matcher.appendReplacement(result, Matcher.quoteReplacement(value == null ? matcher.group() : value));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    /** Like {@link #format} but split into lines, e.g. for item lore. */
    public List<String> lines(String language, String key, Object... arguments) {
        return new ArrayList<>(List.of(format(language, key, arguments).split("\n", -1)));
    }

    private String template(String language, String key) {
        Map<String, String> texts = language == null ? null : languages.get(language);
        String template = texts == null ? null : texts.get(key);
        if (template == null) template = english.get(key);
        return template == null ? key : template;
    }

    /** Placeholder values never carry formatting or line breaks into a message. */
    public static String plain(String value) {
        return value.replace('§', '?').replace('\n', ' ').replace('\r', ' ');
    }

    /** Package-private for tests: placeholder names used by a template. */
    static List<String> placeholders(String template) {
        List<String> names = new ArrayList<>();
        Matcher matcher = PLACEHOLDER.matcher(template);
        while (matcher.find()) names.add(matcher.group(1));
        Collections.sort(names);
        return names;
    }

    /** Package-private for tests: the raw catalogue of one language. */
    Map<String, String> catalogue(String language) { return languages.getOrDefault(language, Map.of()); }
}
