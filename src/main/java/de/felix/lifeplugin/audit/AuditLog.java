package de.felix.lifeplugin.audit;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Append-only, tab-separated record of every life change ({@code audit.log}). Writes and reads
 * run on one background thread, so the server thread never waits for the disk. Full files are
 * rotated to {@code audit.log.1} ... {@code audit.log.N}.
 */
public final class AuditLog implements AutoCloseable {
    public static final long DEFAULT_MAX_BYTES = 1_048_576;
    public static final int DEFAULT_KEEP = 5;
    private static final int MAX_TEXT = 64;

    /** One life change. Text fields are cleaned so that an entry is always exactly one line. */
    public record Entry(Instant time, String actor, UUID player, String name, int oldLives, int newLives, String cause) {
        public Entry {
            time = Objects.requireNonNull(time, "time").truncatedTo(ChronoUnit.SECONDS);
            actor = clean(actor);
            Objects.requireNonNull(player, "player");
            name = clean(name);
            cause = clean(cause);
        }

        String line() {
            return time + "\t" + actor + "\t" + player + "\t" + name + "\t" + oldLives + "\t" + newLives + "\t" + cause + "\n";
        }

        static Optional<Entry> parse(String line) {
            String[] fields = line.split("\t", -1);
            if (fields.length != 7) return Optional.empty();
            try {
                return Optional.of(new Entry(Instant.parse(fields[0]), fields[1], UUID.fromString(fields[2]), fields[3],
                        Integer.parseInt(fields[4]), Integer.parseInt(fields[5]), fields[6]));
            } catch (DateTimeParseException | IllegalArgumentException malformed) {
                return Optional.empty();
            }
        }

        private static String clean(String value) {
            if (value == null || value.isBlank()) return "-";
            StringBuilder text = new StringBuilder(Math.min(value.length(), MAX_TEXT));
            for (int index = 0; index < value.length() && text.length() < MAX_TEXT; index++) {
                char character = value.charAt(index);
                text.append(Character.isISOControl(character) ? ' ' : character);
            }
            return text.toString().strip();
        }
    }

    private final Path file;
    private final long maxBytes;
    private final int keep;
    private final Consumer<String> warnings;
    private final ExecutorService executor;

    public AuditLog(Path file, Consumer<String> warnings) { this(file, DEFAULT_MAX_BYTES, DEFAULT_KEEP, warnings); }

    AuditLog(Path file, long maxBytes, int keep, Consumer<String> warnings) {
        this.file = file.toAbsolutePath().normalize();
        if (maxBytes < 1_024 || keep < 1) throw new IllegalArgumentException("Invalid audit log limits");
        this.maxBytes = maxBytes;
        this.keep = keep;
        this.warnings = Objects.requireNonNull(warnings);
        executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "LifeCore-audit");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Queues the entry; a failed write is reported but never affects gameplay. */
    public void append(Entry entry) {
        Objects.requireNonNull(entry);
        try {
            executor.execute(() -> write(entry));
        } catch (RejectedExecutionException closed) {
            warnings.accept("Audit log is closed; dropped entry: " + entry.line().strip());
        }
    }

    /** Up to {@code limit} entries for {@code player}, newest first. */
    public CompletableFuture<List<Entry>> history(UUID player, int limit) {
        Objects.requireNonNull(player);
        if (limit < 1) throw new IllegalArgumentException("Limit must be positive");
        CompletableFuture<List<Entry>> result = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                try { result.complete(read(player, limit)); }
                catch (IOException | RuntimeException failure) { result.completeExceptionally(failure); }
            });
        } catch (RejectedExecutionException closed) {
            result.completeExceptionally(closed);
        }
        return result;
    }

    private void write(Entry entry) {
        try {
            byte[] bytes = entry.line().getBytes(StandardCharsets.UTF_8);
            Files.createDirectories(file.getParent());
            if (Files.isSymbolicLink(file)) throw new IOException("Refusing a symbolic audit log");
            if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) + bytes.length > maxBytes) rotate();
            try (OutputStream output = Files.newOutputStream(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                output.write(bytes);
            }
        } catch (IOException | RuntimeException failure) {
            warnings.accept("Could not write the LifeCore audit log (" + failure.getClass().getSimpleName() + ")");
        }
    }

    private void rotate() throws IOException {
        Files.deleteIfExists(rotated(keep));
        for (int index = keep - 1; index >= 1; index--) {
            Path source = rotated(index);
            if (Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
                Files.move(source, rotated(index + 1), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Files.move(file, rotated(1), StandardCopyOption.REPLACE_EXISTING);
    }

    private Path rotated(int index) { return file.resolveSibling(file.getFileName() + "." + index); }

    private List<Entry> read(UUID player, int limit) throws IOException {
        List<Entry> newest = new ArrayList<>();
        for (int index = 0; index <= keep && newest.size() < limit; index++) {
            Path path = index == 0 ? file : rotated(index);
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
            List<Entry> matches = new ArrayList<>();
            var decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS), decoder))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    Entry.parse(line).filter(entry -> entry.player().equals(player)).ifPresent(matches::add);
                }
            }
            for (int match = matches.size() - 1; match >= 0 && newest.size() < limit; match--) newest.add(matches.get(match));
        }
        return List.copyOf(newest);
    }

    /** Waits briefly for queued entries to be written. */
    @Override public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
                warnings.accept("Audit log writer did not finish in time");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }
}
