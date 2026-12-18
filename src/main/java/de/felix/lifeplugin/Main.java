package de.felix.lifeplugin;

import com.zaxxer.hikari.HikariConfig;
import de.felix.lifeplugin.ai.OpenAIService;
import de.felix.lifeplugin.audit.AuditLog;
import de.felix.lifeplugin.challenge.*;
import de.felix.lifeplugin.commands.LivesCommand;
import de.felix.lifeplugin.gui.LifeCoreMenus;
import de.felix.lifeplugin.lang.Messages;
import de.felix.lifeplugin.lives.LifeHost;
import de.felix.lifeplugin.lives.LifeManager;
import de.felix.lifeplugin.mode.*;
import de.felix.lifeplugin.network.SafeHttpClient;
import de.felix.lifeplugin.storage.*;
import de.felix.lifeplugin.update.UpdateManager;
import de.felix.lifeplugin.util.ActionBarUtil;
import de.felix.lifeplugin.util.ChatInput;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** Plugin lifecycle and Bukkit-thread adapter for the independently tested LifeCore services. */
public class Main extends JavaPlugin implements Listener, TabCompleter, LifeHost {
    private static Main instance;
    private final Object lifecycleLock = new Object();
    private volatile boolean ready;
    private volatile boolean stopping;
    private volatile PlayerDataService data;
    private volatile ChallengeManager challenges;
    private volatile GitHubChallengeDownloader challengeDownloader;
    private volatile UpdateManager updater;
    private volatile ModeDefinition activeMode;
    private ModeRepository modes;
    private LifeCoreMenus menus;
    private volatile Messages messages;
    private String defaultLanguage = Messages.AUTO;
    private AuditLog audit;
    private LifeManager lives;
    private LivesCommand livesCommand;
    private Runnable placeholders;
    private OpenAIService ai;
    private ExecutorService workers;
    private boolean onlineEnabled;
    private boolean autoDownload;
    private URI challengeIndex;

    public static Main getInstance() { return instance; }
    public boolean isReady() { return ready && !stopping; }
    public PlayerDataService getDataService() { return data; }
    public ModeRepository getModes() { return modes; }
    public ModeDefinition getActiveMode() { return activeMode; }
    public LifeCoreMenus getMenus() { return menus; }
    public LifeManager getLifeManager() { return lives; }
    public LivesCommand getLivesCommand() { return livesCommand; }
    public Messages messages() { return messages; }
    public String getServerMode() { return activeMode == null ? "starting" : activeMode.id(); }
    public int getLives(Player player) { return data.get(player.getUniqueId()).lives(); }

    @Override public void onEnable() {
        instance = this;
        stopping = false;
        saveDefaultConfig();
        getConfig().options().copyDefaults(true);
        removeObsoleteSettings();
        saveConfig();
        workers = Executors.newFixedThreadPool(2, task -> {
            Thread thread = new Thread(task, "LifeCore-online"); thread.setDaemon(true); return thread;
        });
        try {
            defaultLanguage = getConfig().getString("settings.default-language", Messages.AUTO).toLowerCase(Locale.ROOT);
            messages = loadMessages();
            if (!defaultLanguage.equals(Messages.AUTO) && !messages.has(defaultLanguage))
                throw new IllegalArgumentException("settings.default-language must be auto or an available language");
            Material itemMaterial = Material.matchMaterial(getConfig().getString("life-items.material", "NETHER_STAR"));
            if (itemMaterial == null || !itemMaterial.isItem() || itemMaterial.isAir())
                throw new IllegalArgumentException("life-items.material must be an item");
            int livesAfterBan = bounded("elimination.lives-after-ban", 1, 1, ModeDefinition.MAX_LIVES);
            modes = new ModeRepository(getDataFolder().toPath().resolve("modes"));
            modes.load();
            bootstrapModes();
            activeMode = modes.find(getConfig().getString("mode.current", "hardcore"))
                    .orElseThrow(() -> new IllegalArgumentException("Configured mode.current does not exist"));
            audit = new AuditLog(getDataFolder().toPath().resolve("audit.log"), message -> getLogger().warning(message));
            lives = new LifeManager(this, audit, itemMaterial, livesAfterBan);
            livesCommand = new LivesCommand(this, lives);
            menus = new LifeCoreMenus(this);
            getServer().getPluginManager().registerEvents(menus, this);
            getServer().getPluginManager().registerEvents(new ChatInput(this), this);
            getServer().getPluginManager().registerEvents(this, this);
            getServer().getPluginManager().registerEvents(lives, this);
            for (String name : List.of("lifecore", "mode", "modegui", "langgui", "challenge")) {
                Objects.requireNonNull(getCommand(name), "Missing plugin command: " + name).setTabCompleter(this);
            }
            for (String name : List.of("lives", "revive", "withdraw")) {
                PluginCommand command = Objects.requireNonNull(getCommand(name), "Missing plugin command: " + name);
                command.setExecutor(livesCommand);
                command.setTabCompleter(livesCommand);
            }
            String key = secret("ai.api-key-env", "LIFECORE_OPENAI_API_KEY", "ai.api-key");
            if (getConfig().getBoolean("ai.enabled", false) && !key.isBlank()) {
                ai = new OpenAIService(key, getConfig().getString("ai.model", "gpt-4.1-mini"),
                        URI.create(getConfig().getString("ai.endpoint", "https://api.openai.com/v1/chat/completions")),
                        Duration.ofSeconds(bounded("ai.timeout-seconds", 30, 1, 120)));
            }
            onlineEnabled = getConfig().getBoolean("online.enabled", true);
            autoDownload = getConfig().getBoolean("updates.auto-download", false);
            SafeHttpClient http = new SafeHttpClient(Duration.ofSeconds(bounded("online.timeout-seconds", 15, 1, 120)),
                    Set.copyOf(getConfig().getStringList("online.allowed-hosts")), false);
            challengeIndex = URI.create(getConfig().getString("challenges.index-url"));
            URI releases = URI.create(getConfig().getString("updates.releases-url"));
            boolean refreshChallenges = getConfig().getBoolean("challenges.refresh-on-start", true);
            boolean checkUpdates = getConfig().getBoolean("updates.check-on-start", true);
            int flushSeconds = bounded("storage.flush-seconds", 30, 5, 3600);
            int updateMinutes = bounded("updates.interval-minutes", 360, 60, 10080);
            Supplier<Storage> factory = storageFactory();
            Map<UUID, PlayerData> legacy = legacyData();
            List<UUID> alreadyOnline = getServer().getOnlinePlayers().stream().map(Player::getUniqueId).toList();
            if (!Files.exists(getDataFolder().toPath().resolve("challenges/stone_miner.yml"))) {
                saveResource("challenges/stone_miner.yml", false);
            }
            java.nio.file.Path updateFolder = getServer().getUpdateFolderFile().toPath();
            String runningVersion = getDescription().getVersion();
            String runningJar = getFile().getName();
            String profileLanguage = defaultLanguage;
            workers.execute(() -> {
                PlayerDataService service = null;
                try {
                    service = new PlayerDataService(factory.get(), activeMode.startingLives(), profileLanguage);
                    ChallengeManager manager = new ChallengeManager(getDataFolder().toPath().resolve("challenges"), service);
                    manager.loadChallenges();
                    Map<UUID, PlayerData> imported = new HashMap<>();
                    for (var entry : legacy.entrySet()) {
                        PlayerData snapshot = entry.getValue();
                        for (Challenge challenge : manager.getChallenges().values()) {
                            if (snapshot.challengeProgress().getOrDefault(challenge.getId(), 0) >= challenge.getGoal())
                                snapshot = snapshot.completeChallenge(challenge.getId());
                        }
                        imported.put(entry.getKey(), snapshot);
                    }
                    service.migrateLegacy(imported).join();
                    for (UUID id : alreadyOnline) service.load(id, activeMode.startingLives()).join();
                    synchronized (lifecycleLock) {
                        if (stopping) { service.close(); return; }
                        data = service;
                    }
                    challenges = manager;
                    challengeDownloader = new GitHubChallengeDownloader(manager, http);
                    updater = new UpdateManager(runningVersion, releases, http, updateFolder, runningJar);
                    mainThread(() -> {
                        getServer().getPluginManager().registerEvents(new ChallengeListener(this, manager), this);
                        ready = true;
                        getServer().getScheduler().runTaskTimer(this, () -> data.flush().exceptionally(error -> {
                            getLogger().severe("Player data flush failed; changes remain pending for retry."); return null;
                        }), flushSeconds * 20L, flushSeconds * 20L);
                        if (getConfig().getBoolean("settings.actionbar", true)) {
                            getServer().getScheduler().runTaskTimer(this, this::actionBars, 1,
                                    bounded("settings.update-interval", 40, 2, 1200));
                        }
                        registerPlaceholders();
                        if (onlineEnabled) {
                            if (refreshChallenges) refreshChallenges(getServer().getConsoleSender());
                            if (checkUpdates) checkUpdate(getServer().getConsoleSender(), autoDownload);
                            getServer().getScheduler().runTaskTimer(this,
                                    () -> checkUpdate(getServer().getConsoleSender(), autoDownload),
                                    updateMinutes * 1200L, updateMinutes * 1200L);
                        }
                        getLogger().info("LifeCore " + runningVersion + " ready: " + modes.all().size() + " modes, "
                                + manager.getChallenges().size() + " challenges, " + messages.codes().size() + " languages.");
                    });
                } catch (Exception error) {
                    if (service != null) try { service.close(); } catch (Exception ignored) { }
                    getLogger().severe("Storage/startup initialization failed (" + rootCause(error).getClass().getSimpleName()
                            + "). No fallback or data reset was performed; check configuration and database connectivity.");
                    mainThread(() -> getServer().getPluginManager().disablePlugin(this));
                }
            });
        } catch (Exception error) {
            getLogger().severe("Invalid LifeCore configuration (" + error.getClass().getSimpleName()
                    + (error instanceof IllegalArgumentException ? ": " + error.getMessage() : "") + "). Startup stopped.");
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    private Supplier<Storage> storageFactory() {
        String type = getConfig().getString("storage.type", "FILE").toUpperCase(Locale.ROOT);
        if (type.equals("FILE")) return () -> new FileStorage(getDataFolder().toPath());
        if (!type.equals("MYSQL")) throw new IllegalArgumentException("storage.type must be FILE or MYSQL");
        String host = getConfig().getString("storage.mysql.host", "localhost");
        String database = getConfig().getString("storage.mysql.database", "lifecore");
        if (!host.matches("[A-Za-z0-9._-]+") || !database.matches("[A-Za-z0-9_]{1,64}"))
            throw new IllegalArgumentException("Invalid database host or name");
        String sslMode = getConfig().getString("storage.mysql.ssl-mode", "VERIFY_IDENTITY");
        if (!Set.of("VERIFY_IDENTITY", "VERIFY_CA", "REQUIRED", "PREFERRED", "DISABLED").contains(sslMode))
            throw new IllegalArgumentException("Invalid MySQL ssl-mode");
        HikariConfig pool = new HikariConfig();
        pool.setJdbcUrl("jdbc:mysql://" + host + ":" + bounded("storage.mysql.port", 3306, 1, 65535) + "/" + database);
        pool.setUsername(getConfig().getString("storage.mysql.username", "lifecore"));
        pool.setPassword(secret("storage.mysql.password-env", "LIFECORE_MYSQL_PASSWORD", "storage.mysql.password"));
        pool.setDriverClassName("com.mysql.cj.jdbc.Driver");
        pool.addDataSourceProperty("sslMode", sslMode);
        pool.addDataSourceProperty("connectTimeout", "5000");
        pool.addDataSourceProperty("socketTimeout", "10000");
        pool.setMaximumPoolSize(bounded("storage.mysql.pool-size", 5, 1, 32));
        pool.setMinimumIdle(1);
        pool.setConnectionTimeout(bounded("storage.mysql.connection-timeout-ms", 5000, 1000, 30000));
        return () -> new MySQLStorage(pool);
    }

    private String secret(String setting, String defaultName, String fallback) {
        String name = getConfig().getString(setting, defaultName);
        if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new IllegalArgumentException("Invalid credential environment name");
        String value = System.getenv(name);
        return value == null || value.isBlank() ? getConfig().getString(fallback, "") : value;
    }
    private int bounded(String key, int fallback, int min, int max) {
        int value = getConfig().getInt(key, fallback);
        if (value < min || value > max) throw new IllegalArgumentException("Out-of-range configuration: " + key);
        return value;
    }
    private Map<UUID, PlayerData> legacyData() {
        Map<UUID, PlayerData> result = new HashMap<>();
        Set<String> ids = new HashSet<>();
        for (String section : List.of("lives", "challenge-progress")) {
            ConfigurationSection found = getConfig().getConfigurationSection(section);
            if (found != null) ids.addAll(found.getKeys(false));
        }
        for (String id : ids) {
            UUID uuid = UUID.fromString(id);
            int lives = getConfig().getInt("lives." + id, getConfig().getInt("default-lives", 3));
            Map<String, Integer> progress = new HashMap<>();
            ConfigurationSection section = getConfig().getConfigurationSection("challenge-progress." + id);
            if (section != null) for (String challenge : section.getKeys(false)) progress.put(challenge, section.getInt(challenge));
            result.put(uuid, new PlayerData(lives, defaultLanguage, progress, Set.of()));
        }
        return Map.copyOf(result);
    }
    /** Settings of the removed marketplace; only legacy 1.x mode sections below "marketplace" stay for import. */
    private void removeObsoleteSettings() {
        getConfig().set("marketplace.catalog-url", null);
        ConfigurationSection legacy = getConfig().getConfigurationSection("marketplace");
        if (legacy != null && legacy.getKeys(false).isEmpty()) getConfig().set("marketplace", null);
        getConfig().set("online.refresh-on-start", null);
    }

    private Messages loadMessages() throws IOException {
        return Messages.load(this::getResource, getDataFolder().toPath().resolve("lang"), defaultLanguage,
                message -> getLogger().warning(message));
    }

    private void registerPlaceholders() {
        if (placeholders != null || !getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) return;
        try {
            placeholders = de.felix.lifeplugin.integration.PlaceholderHook.register(this);
            if (placeholders != null) getLogger().info("PlaceholderAPI placeholders registered: %lifecore_lives% and more.");
        } catch (LinkageError | RuntimeException error) {
            getLogger().warning("PlaceholderAPI integration failed (" + error.getClass().getSimpleName() + ").");
        }
    }

    /** 1.x stored modes below "marketplace"; they are imported once as mode files. */
    private void bootstrapModes() throws IOException {
        ConfigurationSection old = getConfig().getConfigurationSection("marketplace");
        if (old != null) for (String id : old.getKeys(false)) {
            ConfigurationSection entry = old.getConfigurationSection(id);
            if (entry == null || !entry.contains("lives") || modes.find(id).isPresent()) continue;
            int lives = entry.getInt("lives", 3);
            modes.save(new ModeDefinition(id, entry.getString("name", id), "Imported legacy mode", "PAPER",
                    lives, Math.max(lives, getConfig().getInt("max-lives", 10)), true, false, 0,
                    entry.getBoolean("banOnZero", true)), false);
        }
        List<ModeDefinition> defaults = List.of(
                new ModeDefinition("hardcore", "Hardcore", "One life; zero lives means a ban", "REDSTONE", 1, 10, true, false, 0, true,
                        0, false, false),
                new ModeDefinition("hardcore_plus", "Hardcore+", "Three lives", "REDSTONE_BLOCK", 3, 10, true, false, 0, true,
                        0, true, false),
                new ModeDefinition("lifesteal", "Lifesteal", "Earn a life from player kills; trade lives as items",
                        "EMERALD", 3, 20, true, true, 1, false, 0, true, true),
                new ModeDefinition("pro", "Pro", "Five starting lives", "DIAMOND", 5, 10, true, false, 0, false, 0, true, false),
                new ModeDefinition("timeout", "Timeout", "Three lives; elimination means a 24-hour ban", "CLOCK", 3, 10,
                        true, false, 0, true, 1_440, true, false),
                new ModeDefinition("vanilla_plus", "Vanilla+", "Three lives, spectator on elimination", "GRASS_BLOCK", 3, 10,
                        true, false, 0, false, 0, true, false));
        for (ModeDefinition mode : defaults) if (modes.find(mode.id()).isEmpty()) modes.save(mode, false);
    }

    @Override public void onDisable() {
        PlayerDataService closingData;
        synchronized (lifecycleLock) {
            stopping = true; ready = false;
            closingData = data;
        }
        getServer().getScheduler().cancelTasks(this);
        ChatInput.shutdown();
        if (placeholders != null) {
            try { placeholders.run(); } catch (LinkageError | RuntimeException ignored) { /* PlaceholderAPI is gone */ }
            placeholders = null;
        }
        if (workers != null) workers.shutdownNow();
        if (closingData != null) try { closingData.close(); } catch (Exception error) {
            getLogger().severe("Final data flush failed. Pending changes could not be confirmed; check storage before restarting.");
        }
        if (audit != null) audit.close();
    }
    public void mainThread(Runnable task) {
        if (stopping || !isEnabled()) return;
        if (Bukkit.isPrimaryThread()) task.run();
        else try { getServer().getScheduler().runTask(this, () -> { if (!stopping && isEnabled()) task.run(); }); }
        catch (org.bukkit.plugin.IllegalPluginAccessException error) { if (!stopping) throw error; }
    }
    /** Runs the task on a later server tick, e.g. after the current event has finished. */
    public void nextTick(Runnable task) {
        if (stopping || !isEnabled()) return;
        try { getServer().getScheduler().runTask(this, () -> { if (!stopping && isEnabled()) task.run(); }); }
        catch (org.bukkit.plugin.IllegalPluginAccessException error) { if (!stopping) throw error; }
    }

    // ---- Messages ------------------------------------------------------------------------------

    /** The language for messages to {@code sender}: the player's choice, their client language or the server default. */
    public String language(CommandSender sender) {
        Messages catalogue = messages;
        if (catalogue == null) return Messages.FALLBACK;
        if (sender instanceof Player player) return catalogue.resolve(preference(player.getUniqueId()), player.getLocale());
        return catalogue.serverDefault();
    }

    /** Like {@link #language(CommandSender)} for a player who may be offline. */
    public String languageOf(UUID uuid) {
        Player online = getServer().getPlayer(uuid);
        if (online != null) return language(online);
        Messages catalogue = messages;
        return catalogue == null ? Messages.FALLBACK : catalogue.resolve(preference(uuid), null);
    }

    private String preference(UUID uuid) {
        PlayerDataService service = data;
        return service != null && service.isLoaded(uuid) ? service.get(uuid).language() : Messages.AUTO;
    }

    public String text(CommandSender sender, String key, Object... arguments) {
        Messages catalogue = messages;
        return catalogue == null ? key : catalogue.format(language(sender), key, arguments);
    }

    public void msg(CommandSender sender, String key, Object... arguments) { sender.sendMessage(text(sender, key, arguments)); }

    public <T> void async(CommandSender sender, Callable<T> operation, Consumer<T> success) {
        if (!isReady()) { msg(sender, "msg.general.starting"); return; }
        workers.execute(() -> {
            try { T result = operation.call(); mainThread(() -> {
                if (!(sender instanceof Player player) || player.isOnline()) success.accept(result);
            }); } catch (Exception error) {
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                String message = rootCause(error).getClass().getSimpleName();
                mainThread(() -> msg(sender, "msg.general.operation_failed", "error", message));
            }
        });
    }
    private static Throwable rootCause(Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException) && error.getCause() != null) error = error.getCause();
        return error;
    }
    public void setActiveMode(String id) throws IOException {
        ModeDefinition selected = modes.find(id).orElseThrow(() -> new IllegalArgumentException("Unknown mode"));
        String previous = getConfig().getString("mode.current");
        getConfig().set("mode.current", id);
        java.nio.file.Path file = getDataFolder().toPath().resolve("config.yml");
        if (Files.isSymbolicLink(file)) {
            getConfig().set("mode.current", previous);
            throw new IOException("Refusing to replace a symbolic configuration file");
        }
        java.nio.file.Path temporary = Files.createTempFile(file.getParent(), ".config-", ".tmp");
        try {
            Files.writeString(temporary, getConfig().saveToString(), java.nio.charset.StandardCharsets.UTF_8);
            try (var channel = java.nio.channels.FileChannel.open(temporary, java.nio.file.StandardOpenOption.WRITE)) { channel.force(true); }
            Files.move(temporary, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            activeMode = selected;
        } catch (IOException error) {
            getConfig().set("mode.current", previous);
            throw error;
        } finally { Files.deleteIfExists(temporary); }
    }
    /** Stores {@code auto} or an available language code for the player; it applies to the next message. */
    public void setLanguage(UUID uuid, String language) {
        if (!Messages.AUTO.equals(language) && !messages.has(language)) throw new IllegalArgumentException("Unsupported language");
        data.update(uuid, previous -> previous.withLanguage(language));
    }
    public void saveMode(Player player, ModeDefinition mode, boolean overwrite, boolean activate) {
        if (!permission(player, "life.mode")) return;
        async(player, () -> { modes.save(mode, overwrite); return mode; }, saved -> {
            try {
                if (activate || activeMode.id().equals(saved.id())) setActiveMode(saved.id());
                msg(player, "msg.mode.saved", "mode", saved.name()); menus.openModes(player);
            } catch (IOException error) { msg(player, "msg.mode.activate_failed"); }
        });
    }
    public void requestAi(Player player, String id, String description) {
        if (!permission(player, "life.ai") || !permission(player, "life.mode")) return;
        if (ai == null) { msg(player, "msg.ai.disabled"); return; }
        msg(player, "msg.ai.generating");
        async(player, () -> ai.createMode(id, description), generated -> {
            msg(player, "msg.ai.generated");
            menus.openBuilder(player, generated, modes.find(id).isPresent());
        });
    }
    private void refreshChallenges(CommandSender sender) {
        if (!online(sender)) return;
        async(sender, () -> challengeDownloader.sync(challengeIndex, false), result -> msg(sender, "msg.challenge.refreshed",
                "installed", result.installed(), "skipped", result.skipped()));
    }
    private void checkUpdate(CommandSender sender, boolean download) {
        if (!online(sender)) return;
        async(sender, () -> {
            var found = updater.check();
            if (found.isEmpty()) return new String[] {"msg.update.none"};
            var update = found.get();
            if (download) return new String[] {"msg.update.staged", "version", update.version(),
                    "file", updater.download(update).getFileName().toString()};
            return new String[] {"msg.update.available", "version", update.version()};
        }, message -> msg(sender, message[0], (Object[]) Arrays.copyOfRange(message, 1, message.length)));
    }
    private boolean online(CommandSender sender) {
        if (onlineEnabled) return true;
        msg(sender, "msg.general.online_disabled"); return false;
    }
    public boolean permission(CommandSender sender, String node) {
        if (sender.hasPermission(node)) return true;
        msg(sender, "msg.general.no_permission", "permission", node); return false;
    }
    /** The sender as a player whose data is loaded, or null after telling the sender why not. */
    public Player playerWithData(CommandSender sender) {
        if (sender instanceof Player player && data != null && data.isLoaded(player.getUniqueId())) return player;
        msg(sender, sender instanceof Player ? "msg.general.data_loading" : "msg.general.player_only"); return null;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equals("lifecore") && args.length > 0 && args[0].equalsIgnoreCase("status")) {
            if (permission(sender, "life.admin")) msg(sender, "msg.status.line", "version", getDescription().getVersion(),
                    "state", text(sender, isReady() ? "msg.status.ready" : "msg.status.starting"), "mode", getServerMode(),
                    "ai", text(sender, ai == null ? "msg.status.ai_off" : "msg.status.ai_on"));
            return true;
        }
        if (!isReady()) { msg(sender, "msg.general.starting"); return true; }
        try {
            switch (command.getName()) {
                case "lifecore" -> {
                    if (!permission(sender, "life.admin")) return true;
                    if (args.length > 0 && args[0].equalsIgnoreCase("flush")) {
                        async(sender, () -> { data.flush().join(); return true; }, ignored -> msg(sender, "msg.lifecore.flushed"));
                    } else if (args.length > 0 && args[0].equalsIgnoreCase("update")) {
                        if (permission(sender, "life.update")) checkUpdate(sender, args.length > 1 && args[1].equalsIgnoreCase("download"));
                    } else if (args.length > 0 && args[0].equalsIgnoreCase("reloadlang")) {
                        async(sender, this::loadMessages, loaded -> {
                            messages = loaded;
                            msg(sender, "msg.lifecore.lang_reloaded", "count", loaded.codes().size());
                        });
                    } else msg(sender, "msg.usage.lifecore");
                }
                case "mode", "modegui" -> {
                    if (!permission(sender, "life.mode")) return true;
                    if (args.length > 0 && args[0].equalsIgnoreCase("list")) {
                        msg(sender, "msg.mode.list", "modes", String.join(", ", modes.all().stream().map(ModeDefinition::id).toList()));
                    } else if (args.length == 2 && args[0].equalsIgnoreCase("set")) {
                        if (modes.find(args[1]).isEmpty()) { msg(sender, "msg.mode.unknown", "mode", args[1]); return true; }
                        setActiveMode(args[1]); msg(sender, "msg.mode.active", "mode", getServerMode());
                    } else {
                        Player player = playerWithData(sender); if (player == null) return true;
                        if (args.length == 2 && args[0].equalsIgnoreCase("create")) {
                            String id = ModeDefinition.validateId(args[1]);
                            if (modes.find(id).isPresent()) { msg(sender, "msg.mode.exists", "mode", id); return true; }
                            menus.openBuilder(player, ModeDefinition.template(id), false);
                        } else if (args.length == 2 && args[0].equalsIgnoreCase("edit")) {
                            Optional<ModeDefinition> mode = modes.find(args[1]);
                            if (mode.isEmpty()) { msg(sender, "msg.mode.unknown", "mode", args[1]); return true; }
                            menus.openBuilder(player, mode.get(), true);
                        } else if (args.length >= 3 && args[0].equalsIgnoreCase("ai")) {
                            requestAi(player, ModeDefinition.validateId(args[1]), String.join(" ", Arrays.copyOfRange(args, 2, args.length)));
                        } else if (args.length == 0) menus.openModes(player);
                        else msg(sender, "msg.usage.mode");
                    }
                }
                case "langgui" -> {
                    if (!permission(sender, "life.language")) return true;
                    Player player = playerWithData(sender); if (player == null) return true;
                    if (args.length == 0) menus.openLanguages(player);
                    else if (args.length == 1) {
                        String choice = args[0].toLowerCase(Locale.ROOT);
                        if (!choice.equals(Messages.AUTO) && !messages.has(choice)) {
                            msg(sender, "msg.language.unknown", "language", args[0],
                                    "available", Messages.AUTO + ", " + String.join(", ", messages.codes()));
                            return true;
                        }
                        setLanguage(player.getUniqueId(), choice);
                        msg(player, "msg.language.set", "language", languageLabel(player, choice));
                    } else msg(sender, "msg.usage.lang");
                }
                case "challenge" -> {
                    if (!permission(sender, "life.challenge")) return true;
                    if (args.length == 1 && args[0].equalsIgnoreCase("refresh")) {
                        if (permission(sender, "life.online")) refreshChallenges(sender);
                    } else {
                        Player p = playerWithData(sender); if (p == null) return true;
                        PlayerData snapshot = data.get(p.getUniqueId());
                        if (challenges.getChallenges().isEmpty()) msg(sender, "msg.challenge.none");
                        for (Challenge challenge : challenges.getChallenges().values()) {
                            int progress = snapshot.challengeProgress().getOrDefault(challenge.getId(), 0);
                            if (snapshot.completedChallenges().contains(challenge.getId())) msg(sender, "msg.challenge.entry_done",
                                    "name", challenge.getName(), "progress", progress, "goal", challenge.getGoal());
                            else msg(sender, "msg.challenge.entry_open", "name", challenge.getName(), "progress", progress,
                                    "goal", challenge.getGoal(), "reward", challenge.getReward());
                        }
                    }
                }
                default -> { return false; }
            }
        } catch (IllegalArgumentException | IOException error) { msg(sender, "msg.general.error", "error", error.getMessage()); }
        return true;
    }

    /** "Deutsch" for an explicit choice; "Automatic (English)" style text for auto. */
    public String languageLabel(CommandSender viewer, String choice) {
        if (!Messages.AUTO.equals(choice)) return messages.displayName(choice);
        return text(viewer, "gui.language.auto_label", "language", messages.displayName(language(viewer)));
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!isReady()) return List.of();
        List<String> options = List.of();
        switch (command.getName()) {
            case "mode" -> { if (!sender.hasPermission("life.mode")) return List.of();
                if (args.length == 1) options = List.of("list", "set", "create", "edit", "ai");
                else if (args.length == 2 && Set.of("set", "edit").contains(args[0])) options = modes.all().stream().map(ModeDefinition::id).toList(); }
            case "lifecore" -> { if (sender.hasPermission("life.admin") && args.length == 1) options = List.of("status", "flush", "update", "reloadlang"); }
            case "langgui" -> { if (sender.hasPermission("life.language") && args.length == 1) {
                List<String> codes = new ArrayList<>(List.of(Messages.AUTO)); codes.addAll(messages.codes()); options = codes; } }
            case "challenge" -> { if (sender.hasPermission("life.online") && args.length == 1) options = List.of("refresh"); }
        }
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        return options.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
    @EventHandler public void preLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;
        Messages catalogue = messages;
        String language = catalogue == null ? Messages.FALLBACK : catalogue.serverDefault();
        if (!isReady()) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, catalogue == null ? "LifeCore is starting."
                    : catalogue.format(language, "msg.login.starting"));
            return;
        }
        try { data.load(event.getUniqueId(), activeMode.startingLives()).get(15, TimeUnit.SECONDS); }
        catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, catalogue.format(language, "msg.login.load_failed"));
        }
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        if (data != null && data.isLoaded(event.getPlayer().getUniqueId())) data.save(event.getPlayer().getUniqueId()).exceptionally(error -> {
            getLogger().warning("A disconnect save is pending storage recovery."); return null;
        });
    }
    private void actionBars() {
        if (!isReady()) return;
        for (Player player : getServer().getOnlinePlayers()) if (data.isLoaded(player.getUniqueId()))
            ActionBarUtil.send(player, text(player, "msg.actionbar", "lives", getLives(player),
                    "max", activeMode.maxLives(), "mode", activeMode.name()));
    }
}
