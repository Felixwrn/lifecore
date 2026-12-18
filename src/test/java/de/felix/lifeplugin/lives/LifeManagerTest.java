package de.felix.lifeplugin.lives;

import de.felix.lifeplugin.api.event.LivesChangeEvent;
import de.felix.lifeplugin.api.event.LivesChangeEvent.Cause;
import de.felix.lifeplugin.api.event.PlayerEliminateEvent;
import de.felix.lifeplugin.api.event.PlayerReviveEvent;
import de.felix.lifeplugin.audit.AuditLog;
import de.felix.lifeplugin.lang.Messages;
import de.felix.lifeplugin.mode.ModeDefinition;
import de.felix.lifeplugin.storage.PlayerData;
import de.felix.lifeplugin.storage.PlayerDataService;
import de.felix.lifeplugin.storage.Storage;
import org.bukkit.BanEntry;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.ban.ProfileBanList;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.PluginManager;
import org.bukkit.profile.PlayerProfile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the life logic against a minimal in-memory Bukkit server. */
class LifeManagerTest {
    private static final FakeServer SERVER = new FakeServer();
    private static final ModeDefinition PERMANENT =
            new ModeDefinition("hardcore", "Hardcore", "", "REDSTONE", 3, 5, true, false, 0, true, 0, true, false);
    private static final ModeDefinition TIMED =
            new ModeDefinition("timeout", "Timeout", "", "CLOCK", 3, 5, true, false, 0, true, 60, true, false);
    private static final ModeDefinition SPECTATOR =
            new ModeDefinition("vanilla_plus", "Vanilla+", "", "GRASS_BLOCK", 3, 5, true, false, 0, false, 0, true, false);

    @TempDir Path temporary;
    private final List<String> warnings = new CopyOnWriteArrayList<>();
    private PlayerDataService data;
    private AuditLog audit;
    private Host host;
    private LifeManager lives;

    @BeforeAll static void installServer() {
        if (Bukkit.getServer() == null) Bukkit.setServer(SERVER.proxy);
        assertSame(SERVER.proxy, Bukkit.getServer(), "Another test installed a different Bukkit server");
    }

    @BeforeEach void setUp() throws Exception {
        SERVER.reset();
        data = new PlayerDataService(new MemoryStorage(), 3, Messages.AUTO);
        audit = new AuditLog(temporary.resolve("audit.log"), warnings::add);
        host = new Host(data, Messages.load(path -> getClass().getClassLoader().getResourceAsStream(path), null,
                Messages.AUTO, warnings::add));
        lives = new LifeManager(host, audit, Material.NETHER_STAR, 1);
    }

    @AfterEach void tearDown() {
        data.close();
        audit.close();
        assertEquals(List.of(), warnings);
    }

    private UUID known(String name, int startingLives) {
        UUID uuid = UUID.nameUUIDFromBytes(name.getBytes());
        SERVER.known.put(uuid, name);
        data.load(uuid, startingLives).join();
        return uuid;
    }

    @Test void changesFireAnEventAndAreAudited() throws Exception {
        host.mode = PERMANENT;
        UUID alex = known("Alex", 3);
        assertEquals(LifeManager.Result.CHANGED, lives.change(alex, 2, Cause.ADMIN, "Admin"));
        assertEquals(LifeManager.Result.UNCHANGED, lives.change(alex, 2, Cause.ADMIN, "Admin"));
        assertEquals(2, data.get(alex).lives());
        LivesChangeEvent event = SERVER.events(LivesChangeEvent.class).getFirst();
        assertEquals(3, event.getOldLives());
        assertEquals(2, event.getNewLives());
        assertEquals(Cause.ADMIN, event.getCause());
        assertEquals("Admin", event.getActor());
        assertEquals(alex, event.getPlayer().getUniqueId());
        assertEquals(1, SERVER.events(LivesChangeEvent.class).size());
        AuditLog.Entry entry = audit.history(alex, 5).get().getFirst();
        assertEquals("Alex", entry.name());
        assertEquals(3, entry.oldLives());
        assertEquals(2, entry.newLives());
        assertEquals("ADMIN", entry.cause());
    }

    @Test void cancelledChangesKeepLivesAndAreNotAudited() throws Exception {
        host.mode = PERMANENT;
        UUID alex = known("Alex", 3);
        SERVER.cancel = event -> event instanceof LivesChangeEvent;
        assertEquals(LifeManager.Result.CANCELLED, lives.change(alex, 0, Cause.ADMIN, "Admin"));
        assertEquals(3, data.get(alex).lives());
        assertTrue(audit.history(alex, 5).get().isEmpty());
        assertTrue(SERVER.events(PlayerEliminateEvent.class).isEmpty());
        assertTrue(SERVER.bans.isEmpty());
    }

    @Test void lastLifeBansOfflinePlayersByProfileAndReviveLiftsOnlyLifeCoreBans() {
        host.mode = TIMED;
        UUID alex = known("Alex", 1);
        UUID sam = known("Sam", 3);
        FakePlayer watcher = SERVER.join("Watcher");
        Instant before = Instant.now();
        lives.change(alex, 0, Cause.ADMIN, "Admin");
        FakeServer.Ban ban = SERVER.bans.get(alex);
        assertNotNull(ban);
        assertEquals(LifeManager.BAN_SOURCE, ban.source());
        assertEquals("No lives remaining", ban.reason());
        assertTrue(ban.expires().toInstant().isAfter(before.plusSeconds(59 * 60)));
        PlayerEliminateEvent eliminated = SERVER.events(PlayerEliminateEvent.class).getFirst();
        assertTrue(eliminated.isBanned());
        assertNotNull(eliminated.getBanEnd());
        assertEquals(List.of("msg.elimination.broadcast"), host.keys(watcher.proxy));

        lives.adminRevive(SERVER.console, alex, null);
        assertEquals(3, data.get(alex).lives());
        assertFalse(SERVER.bans.containsKey(alex));
        PlayerReviveEvent revived = SERVER.events(PlayerReviveEvent.class).getFirst();
        assertEquals(3, revived.getLives());
        assertEquals(Cause.REVIVE, revived.getCause());

        // A ban from someone else is neither replaced nor lifted.
        SERVER.bans.put(sam, new FakeServer.Ban("Cheating", null, "Moderator"));
        lives.change(sam, 0, Cause.ADMIN, "Admin");
        assertEquals("Moderator", SERVER.bans.get(sam).source());
        assertFalse(lives.liftBan(Bukkit.getOfflinePlayer(sam)));
        lives.change(sam, 1, Cause.REVIVE, "Admin");
        assertEquals("Moderator", SERVER.bans.get(sam).source());
    }

    @Test void permanentBansHaveNoExpiryAndOnlinePlayersAreKickedAfterTheEvent() {
        host.mode = PERMANENT;
        FakePlayer alex = SERVER.join("Alex");
        data.load(alex.uuid, 1).join();
        lives.change(alex.uuid, 0, Cause.DEATH, LifeManager.SYSTEM_ACTOR);
        assertNull(alex.kick, "The kick waits for the next tick");
        host.tick();
        assertNotNull(alex.kick);
        assertTrue(alex.kick.contains("eliminated"), alex.kick);
        assertNull(SERVER.bans.get(alex.uuid).expires());
    }

    @Test void spectatorEliminationRemembersAndRestoresTheGameMode() {
        host.mode = SPECTATOR;
        FakePlayer alex = SERVER.join("Alex");
        alex.gameMode = GameMode.ADVENTURE;
        data.load(alex.uuid, 1).join();
        lives.change(alex.uuid, 0, Cause.DEATH, LifeManager.SYSTEM_ACTOR);
        host.tick();
        assertEquals(GameMode.SPECTATOR, alex.gameMode);
        assertTrue(SERVER.bans.isEmpty());
        assertEquals(List.of("msg.elimination.spectator", "msg.elimination.revive_hint"), host.keys(alex.proxy));
        lives.change(alex.uuid, 1, Cause.REVIVE, "Admin");
        assertEquals(GameMode.ADVENTURE, alex.gameMode);
        assertEquals(1, alex.teleports);
        assertTrue(alex.container.isEmpty());
    }

    @Test void playersReviveWithOneOfTheirLivesOrNotAtAll() {
        host.mode = PERMANENT;
        FakePlayer reviver = SERVER.join("Reviver");
        data.load(reviver.uuid, 3).join();
        UUID target = known("Target", 1);
        lives.change(target, 0, Cause.DEATH, LifeManager.SYSTEM_ACTOR);
        assertTrue(SERVER.bans.containsKey(target));

        SERVER.cancel = event -> event instanceof LivesChangeEvent change && change.getCause() == Cause.REVIVE;
        lives.playerRevive(reviver.proxy, target);
        assertEquals(3, data.get(reviver.uuid).lives());
        assertEquals(0, data.get(target).lives());

        SERVER.cancel = event -> false;
        lives.playerRevive(reviver.proxy, target);
        assertEquals(2, data.get(reviver.uuid).lives());
        assertEquals(1, data.get(target).lives());
        assertFalse(SERVER.bans.containsKey(target));
        assertTrue(host.keys(reviver.proxy).contains("msg.revive.done"));

        lives.playerRevive(reviver.proxy, target);
        assertTrue(host.keys(reviver.proxy).contains("msg.revive.not_eliminated"));
        lives.change(target, 0, Cause.DEATH, LifeManager.SYSTEM_ACTOR);
        lives.change(reviver.uuid, 1, Cause.ADMIN, "Admin");
        lives.playerRevive(reviver.proxy, target);
        assertTrue(host.keys(reviver.proxy).contains("msg.revive.not_enough"));
        assertEquals(0, data.get(target).lives());
    }

    @Test void reviveIsOnlyAvailableWhenTheModeAllowsIt() {
        host.mode = new ModeDefinition("solo", "Solo", "", "REDSTONE", 3, 5, true, false, 0, true, 0, false, false);
        FakePlayer reviver = SERVER.join("Reviver");
        data.load(reviver.uuid, 3).join();
        UUID target = known("Target", 0);
        lives.playerRevive(reviver.proxy, target);
        assertEquals(List.of("msg.revive.disabled"), host.keys(reviver.proxy));
        assertEquals(3, data.get(reviver.uuid).lives());
    }

    @Test void joiningAfterATimedBanRevivesButPermanentEliminationIsEnforcedAgain() {
        host.mode = TIMED;
        FakePlayer alex = SERVER.join("Alex");
        data.load(alex.uuid, 0).join();
        lives.join(new PlayerJoinEvent(alex.proxy, ""));
        assertEquals(1, data.get(alex.uuid).lives());
        assertEquals(Cause.BAN_EXPIRED, SERVER.events(LivesChangeEvent.class).getFirst().getCause());
        assertEquals(List.of("msg.elimination.ban_over"), host.keys(alex.proxy));

        host.mode = PERMANENT;
        FakePlayer sam = SERVER.join("Sam");
        data.load(sam.uuid, 0).join();
        lives.join(new PlayerJoinEvent(sam.proxy, ""));
        host.tick();
        assertEquals(0, data.get(sam.uuid).lives());
        assertNotNull(sam.kick);
        assertEquals(LifeManager.BAN_SOURCE, SERVER.bans.get(sam.uuid).source());
    }

    @Test void adminReviveOfAPlayerWithLivesOnlyLiftsALeftoverBan() {
        host.mode = PERMANENT;
        UUID alex = known("Alex", 2);
        SERVER.bans.put(alex, new FakeServer.Ban("No lives remaining", null, LifeManager.BAN_SOURCE));
        lives.adminRevive(SERVER.console, alex, 4);
        assertEquals(2, data.get(alex).lives());
        assertFalse(SERVER.bans.containsKey(alex));
        assertEquals(List.of("msg.lives.ban_lifted"), host.keys(SERVER.console));
        lives.adminRevive(SERVER.console, alex, 4);
        assertEquals("msg.lives.not_eliminated", host.keys(SERVER.console).getLast());
    }

    @Test void auditCausesAreTranslated() {
        assertEquals("wiederbelebt", lives.causeText("de", "REVIVE"));
        assertEquals("death", lives.causeText("en", "death"));
        assertEquals("SOMETHING", lives.causeText("en", "SOMETHING"));
    }

    // ---- Test doubles -------------------------------------------------------------------------

    private static final class Host implements LifeHost {
        final PlayerDataService data;
        final Messages messages;
        final Queue<Runnable> ticks = new ArrayDeque<>();
        final Map<CommandSender, List<String>> sent = new HashMap<>();
        ModeDefinition mode = PERMANENT;

        Host(PlayerDataService data, Messages messages) { this.data = data; this.messages = messages; }

        @Override public PlayerDataService getDataService() { return data; }
        @Override public boolean isReady() { return true; }
        @Override public ModeDefinition getActiveMode() { return mode; }
        @Override public Messages messages() { return messages; }
        @Override public String language(CommandSender sender) { return "en"; }
        @Override public String languageOf(UUID player) { return "en"; }
        @Override public void msg(CommandSender sender, String key, Object... arguments) {
            // Formats like the plugin, so a missing text or a wrong argument list fails the test.
            assertNotEquals(key, messages.format("en", key, arguments), "Missing text " + key);
            sent.computeIfAbsent(sender, ignored -> new ArrayList<>()).add(key);
        }
        @Override public void nextTick(Runnable task) { ticks.add(task); }

        List<String> keys(CommandSender sender) { return sent.getOrDefault(sender, List.of()); }
        void tick() { while (!ticks.isEmpty()) ticks.poll().run(); }
    }

    private static final class MemoryStorage implements Storage {
        private final Map<UUID, PlayerData> values = new ConcurrentHashMap<>();
        @Override public Optional<PlayerData> load(UUID player) { return Optional.ofNullable(values.get(player)); }
        @Override public void save(UUID player, PlayerData snapshot) { values.put(player, snapshot); }
        @Override public void close() { }
    }

    private static final class FakePlayer {
        final UUID uuid;
        final String name;
        final Map<NamespacedKey, Object> container = new HashMap<>();
        GameMode gameMode = GameMode.SURVIVAL;
        String kick;
        int teleports;
        final Player proxy;

        FakePlayer(String name, FakeServer server) {
            this.name = name;
            uuid = UUID.nameUUIDFromBytes(name.getBytes());
            PersistentDataContainer pdc = proxy(PersistentDataContainer.class, (method, args) -> switch (method) {
                case "has" -> container.containsKey((NamespacedKey) args[0]);
                case "get" -> container.get((NamespacedKey) args[0]);
                case "set" -> { container.put((NamespacedKey) args[0], args[2]); yield null; }
                case "remove" -> { container.remove((NamespacedKey) args[0]); yield null; }
                case "isEmpty" -> container.isEmpty();
                default -> throw new UnsupportedOperationException(method);
            });
            World world = proxy(World.class, (method, args) -> method.equals("getSpawnLocation") ? new Location(null, 0, 64, 0) : null);
            proxy = proxy(Player.class, (method, args) -> switch (method) {
                case "getUniqueId" -> uuid;
                case "getName" -> name;
                case "isOnline" -> server.online.containsKey(uuid);
                case "kickPlayer" -> { kick = (String) args[0]; server.online.remove(uuid); yield null; }
                case "getPlayerProfile" -> server.profile(uuid);
                case "getGameMode" -> gameMode;
                case "setGameMode" -> { gameMode = (GameMode) args[0]; yield null; }
                case "getPersistentDataContainer" -> pdc;
                case "getRespawnLocation" -> null;
                case "getWorld" -> world;
                case "teleport" -> { teleports++; yield true; }
                case "getLocale" -> "en_us";
                case "hasPlayedBefore" -> true;
                case "sendMessage" -> null;
                default -> throw new UnsupportedOperationException(method);
            });
        }
    }

    private static final class FakeServer {
        record Ban(String reason, Date expires, String source) { }

        final Map<UUID, FakePlayer> online = new LinkedHashMap<>();
        final Map<UUID, String> known = new HashMap<>();
        final Map<UUID, Ban> bans = new HashMap<>();
        final List<Event> events = new ArrayList<>();
        Predicate<Event> cancel = event -> false;
        final CommandSender console = proxy(CommandSender.class, (method, args) -> switch (method) {
            case "getName" -> "CONSOLE";
            case "sendMessage" -> null;
            default -> throw new UnsupportedOperationException(method);
        });
        final Server proxy;

        FakeServer() {
            PluginManager plugins = proxy(PluginManager.class, (method, args) -> {
                if (!method.equals("callEvent")) throw new UnsupportedOperationException(method);
                Event event = (Event) args[0];
                events.add(event);
                if (event instanceof Cancellable cancellable && cancel.test(event)) cancellable.setCancelled(true);
                return null;
            });
            ProfileBanList banList = proxy(ProfileBanList.class, (method, args) -> switch (method) {
                case "getBanEntry" -> {
                    UUID uuid = ((PlayerProfile) args[0]).getUniqueId();
                    Ban ban = bans.get(uuid);
                    yield ban == null ? null : entry(ban);
                }
                case "addBan" -> {
                    Ban ban = new Ban((String) args[1], (Date) args[2], (String) args[3]);
                    bans.put(((PlayerProfile) args[0]).getUniqueId(), ban);
                    yield entry(ban);
                }
                case "pardon" -> { bans.remove(((PlayerProfile) args[0]).getUniqueId()); yield null; }
                default -> throw new UnsupportedOperationException(method);
            });
            proxy = proxy(Server.class, (method, args) -> switch (method) {
                case "getLogger" -> Logger.getLogger("LifeManagerTest");
                case "getName", "getVersion", "getBukkitVersion" -> "test";
                case "getPluginManager" -> plugins;
                case "getBanList" -> banList;
                case "getPlayer" -> args[0] instanceof UUID uuid && online.containsKey(uuid) ? online.get(uuid).proxy : null;
                case "getOnlinePlayers" -> online.values().stream().map(player -> player.proxy).toList();
                case "getOfflinePlayer" -> offline((UUID) args[0]);
                case "getDefaultGameMode" -> GameMode.SURVIVAL;
                default -> throw new UnsupportedOperationException(method);
            });
        }

        void reset() { online.clear(); known.clear(); bans.clear(); events.clear(); cancel = event -> false; }

        FakePlayer join(String name) {
            FakePlayer player = new FakePlayer(name, this);
            online.put(player.uuid, player);
            known.put(player.uuid, name);
            return player;
        }

        <T extends Event> List<T> events(Class<T> type) {
            return events.stream().filter(type::isInstance).map(type::cast).toList();
        }

        PlayerProfile profile(UUID uuid) {
            return proxy(PlayerProfile.class, (method, args) -> switch (method) {
                case "getUniqueId" -> uuid;
                case "getName" -> known.get(uuid);
                default -> throw new UnsupportedOperationException(method);
            });
        }

        OfflinePlayer offline(UUID uuid) {
            if (online.containsKey(uuid)) return online.get(uuid).proxy;
            return proxy(OfflinePlayer.class, (method, args) -> switch (method) {
                case "getUniqueId" -> uuid;
                case "getName" -> known.get(uuid);
                case "getPlayerProfile" -> profile(uuid);
                case "isOnline" -> false;
                case "hasPlayedBefore" -> known.containsKey(uuid);
                default -> throw new UnsupportedOperationException(method);
            });
        }

        @SuppressWarnings("unchecked")
        private static BanEntry<PlayerProfile> entry(Ban ban) {
            return proxy(BanEntry.class, (method, args) -> switch (method) {
                case "getSource" -> ban.source();
                case "getReason" -> ban.reason();
                case "getExpiration" -> ban.expires();
                default -> throw new UnsupportedOperationException(method);
            });
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> invocation) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (instance, method, args) -> {
            if (method.getName().equals("hashCode") && method.getParameterCount() == 0) return System.identityHashCode(instance);
            if (method.getName().equals("equals") && method.getParameterCount() == 1) return instance == args[0];
            if (method.getName().equals("toString") && method.getParameterCount() == 0) return "test-" + type.getSimpleName();
            return invocation.apply(method.getName(), args == null ? new Object[0] : args);
        });
    }
}
