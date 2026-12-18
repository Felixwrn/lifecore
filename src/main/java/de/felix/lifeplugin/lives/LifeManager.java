package de.felix.lifeplugin.lives;

import de.felix.lifeplugin.api.event.LivesChangeEvent;
import de.felix.lifeplugin.api.event.LivesChangeEvent.Cause;
import de.felix.lifeplugin.api.event.PlayerEliminateEvent;
import de.felix.lifeplugin.api.event.PlayerReviveEvent;
import de.felix.lifeplugin.audit.AuditLog;
import de.felix.lifeplugin.mode.LifeRules;
import de.felix.lifeplugin.mode.ModeDefinition;
import de.felix.lifeplugin.storage.PlayerDataService;
import org.bukkit.BanEntry;
import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.ban.ProfileBanList;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.profile.PlayerProfile;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The one place where lives change. Every change fires {@link LivesChangeEvent}, is written to
 * the audit log and, when a player loses the last life or comes back, bans or restores them.
 * All methods run on the server thread.
 */
public final class LifeManager implements Listener {
    /** Source of LifeCore's own bans; other bans are never replaced or lifted. */
    public static final String BAN_SOURCE = "LifeCore";
    /** Actor recorded for automatic changes such as deaths. */
    public static final String SYSTEM_ACTOR = "LifeCore";
    public static final int MAX_WITHDRAW = 64;

    public enum Result { CHANGED, UNCHANGED, CANCELLED }

    private record Change(UUID player, String name, int newLives, Cause cause, String actor) { }

    private final LifeHost plugin;
    private final AuditLog audit;
    private final Material itemMaterial;
    private final int livesAfterBan;
    private final NamespacedKey lifeItemKey;
    private final NamespacedKey previousGameModeKey;

    public LifeManager(LifeHost plugin, AuditLog audit, Material itemMaterial, int livesAfterBan) {
        this.plugin = Objects.requireNonNull(plugin);
        this.audit = Objects.requireNonNull(audit);
        this.itemMaterial = Objects.requireNonNull(itemMaterial);
        this.livesAfterBan = livesAfterBan;
        // The plugin namespace; the same keys as NamespacedKey(plugin, ...) for the plugin "LifeCore".
        lifeItemKey = Objects.requireNonNull(NamespacedKey.fromString("lifecore:life_item"));
        previousGameModeKey = Objects.requireNonNull(NamespacedKey.fromString("lifecore:previous_gamemode"));
    }

    private PlayerDataService data() { return plugin.getDataService(); }

    public AuditLog audit() { return audit; }

    public boolean isLoaded(UUID player) {
        PlayerDataService data = data();
        return plugin.isReady() && data != null && data.isLoaded(player);
    }

    public int lives(UUID player) { return data().get(player).lives(); }

    /** The best known name, without any network lookup. */
    public static String nameOf(UUID player) {
        Player online = Bukkit.getPlayer(player);
        if (online != null) return online.getName();
        String name = Bukkit.getOfflinePlayer(player).getName();
        return name == null ? player.toString() : name;
    }

    /**
     * Sets the lives of a loaded player to {@code newLives}. A listener may cancel the change.
     * Taking the last life eliminates the player; giving lives to an eliminated player revives them.
     */
    public Result change(UUID player, int newLives, Cause cause, String actor) {
        if (lives(player) == newLives) return Result.UNCHANGED;
        Change change = prepare(player, newLives, cause, actor);
        if (change == null) return Result.CANCELLED;
        commit(change);
        return Result.CHANGED;
    }

    private Change prepare(UUID player, int newLives, Cause cause, String actor) {
        if (newLives < 0) throw new IllegalArgumentException("Lives must be nonnegative");
        int oldLives = lives(player);
        LivesChangeEvent event = new LivesChangeEvent(Bukkit.getOfflinePlayer(player), oldLives, newLives, cause, actor);
        Bukkit.getPluginManager().callEvent(event);
        return event.isCancelled() ? null : new Change(player, nameOf(player), newLives, cause, actor);
    }

    private void commit(Change change) {
        int oldLives = lives(change.player());
        data().update(change.player(), previous -> previous.withLives(change.newLives()));
        audit.append(new AuditLog.Entry(Instant.now(), change.actor(), change.player(), change.name(),
                oldLives, change.newLives(), change.cause().name()));
        if (oldLives > 0 && change.newLives() == 0) eliminated(change);
        else if (oldLives == 0 && change.newLives() > 0) revived(change);
    }

    private void eliminated(Change change) {
        ModeDefinition mode = plugin.getActiveMode();
        Instant banEnd = banEnd(mode);
        OfflinePlayer target = Bukkit.getOfflinePlayer(change.player());
        Bukkit.getPluginManager().callEvent(new PlayerEliminateEvent(target, change.cause(), mode.banOnZero(), banEnd));
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (!online.getUniqueId().equals(change.player())) {
                plugin.msg(online, "msg.elimination.broadcast", "player", change.name());
            }
        }
        Player online = Bukkit.getPlayer(change.player());
        if (online != null) {
            // Deaths are reported while the death event still runs; ban or move the player afterwards.
            plugin.nextTick(() -> {
                if (online.isOnline() && isLoaded(online.getUniqueId()) && lives(online.getUniqueId()) == 0) enforce(online);
            });
        } else if (mode.banOnZero()) {
            ban(target, banEnd, plugin.languageOf(change.player()));
        }
    }

    private void revived(Change change) {
        OfflinePlayer target = Bukkit.getOfflinePlayer(change.player());
        liftBan(target);
        Player online = Bukkit.getPlayer(change.player());
        if (online != null) restoreGameMode(online, true);
        Bukkit.getPluginManager().callEvent(new PlayerReviveEvent(target, change.newLives(), change.cause(), change.actor()));
    }

    private static Instant banEnd(ModeDefinition mode) {
        return mode.banOnZero() && mode.banMinutes() > 0 ? Instant.now().plus(mode.banMinutes(), ChronoUnit.MINUTES) : null;
    }

    /** Applies the elimination of an online player without lives: a ban with kick, or spectator mode. */
    private void enforce(Player player) {
        ModeDefinition mode = plugin.getActiveMode();
        if (mode.banOnZero()) {
            Instant end = banEnd(mode);
            String language = plugin.language(player);
            ban(player, end, language);
            player.kickPlayer(end == null ? plugin.messages().format(language, "msg.elimination.kick_permanent")
                    : plugin.messages().format(language, "msg.elimination.kick_timed",
                    "duration", Durations.compact(Durations.minutesUntil(end, Instant.now()))));
        } else {
            spectate(player, mode);
        }
    }

    /** Adds LifeCore's profile (UUID) ban unless the player already has a ban from someone else. */
    private void ban(OfflinePlayer target, Instant end, String language) {
        ProfileBanList bans = Bukkit.getBanList(BanList.Type.PROFILE);
        PlayerProfile profile = target.getPlayerProfile();
        BanEntry<PlayerProfile> existing = bans.getBanEntry(profile);
        if (existing != null && !BAN_SOURCE.equals(existing.getSource())) return;
        bans.addBan(profile, plugin.messages().format(language, "msg.elimination.ban_reason"),
                end == null ? null : Date.from(end), BAN_SOURCE);
    }

    /** Lifts a ban only if LifeCore created it; this includes the name bans of LifeCore 2.1. */
    public boolean liftBan(OfflinePlayer target) {
        ProfileBanList bans = Bukkit.getBanList(BanList.Type.PROFILE);
        PlayerProfile profile = target.getPlayerProfile();
        BanEntry<PlayerProfile> entry = bans.getBanEntry(profile);
        if (entry == null || !BAN_SOURCE.equals(entry.getSource())) return false;
        bans.pardon(profile);
        return true;
    }

    private void spectate(Player player, ModeDefinition mode) {
        if (player.getGameMode() != GameMode.SPECTATOR) {
            PersistentDataContainer container = player.getPersistentDataContainer();
            if (!container.has(previousGameModeKey, PersistentDataType.STRING)) {
                container.set(previousGameModeKey, PersistentDataType.STRING, player.getGameMode().name());
            }
            player.setGameMode(GameMode.SPECTATOR);
        }
        plugin.msg(player, "msg.elimination.spectator");
        if (mode.allowRevive()) plugin.msg(player, "msg.elimination.revive_hint", "player", player.getName());
    }

    /** Ends a spectator elimination: back to the stored game mode at a safe respawn point. */
    private void restoreGameMode(Player player, boolean revived) {
        PersistentDataContainer container = player.getPersistentDataContainer();
        String stored = container.get(previousGameModeKey, PersistentDataType.STRING);
        if (stored == null && !revived) return;
        container.remove(previousGameModeKey);
        if (player.getGameMode() != GameMode.SPECTATOR) return;
        GameMode previous = Bukkit.getDefaultGameMode();
        if (stored != null) {
            try { previous = GameMode.valueOf(stored); } catch (IllegalArgumentException unknown) { /* default */ }
        }
        if (previous == GameMode.SPECTATOR) previous = GameMode.SURVIVAL;
        // Spectators may float in the air or inside blocks; return them to their respawn point first.
        Location respawn = player.getRespawnLocation();
        player.teleport(respawn != null ? respawn : player.getWorld().getSpawnLocation());
        player.setGameMode(previous);
    }

    // ---- Revive -------------------------------------------------------------------------------

    /** An admin brings an eliminated player back; for players with lives only a LifeCore ban is lifted. */
    public void adminRevive(CommandSender sender, UUID target, Integer requested) {
        String name = nameOf(target);
        ModeDefinition mode = plugin.getActiveMode();
        if (lives(target) > 0) {
            if (liftBan(Bukkit.getOfflinePlayer(target))) plugin.msg(sender, "msg.lives.ban_lifted", "player", name);
            else plugin.msg(sender, "msg.lives.not_eliminated", "player", name);
            return;
        }
        int amount = Math.max(1, Math.min(requested == null ? mode.startingLives() : requested, mode.maxLives()));
        switch (change(target, amount, Cause.REVIVE, sender.getName())) {
            case CHANGED -> {
                plugin.msg(sender, "msg.lives.revived", "player", name, "lives", amount);
                Player online = Bukkit.getPlayer(target);
                if (online != null && online != sender) plugin.msg(online, "msg.revive.admin_received", "lives", amount);
            }
            case CANCELLED -> plugin.msg(sender, "msg.lives.cancelled");
            case UNCHANGED -> plugin.msg(sender, "msg.lives.unchanged", "player", name, "lives", amount);
        }
    }

    /**
     * A player gives one of their lives to an eliminated player. Both changes fire events first;
     * if a listener cancels either, neither is applied.
     */
    public void playerRevive(Player reviver, UUID target) {
        ModeDefinition mode = plugin.getActiveMode();
        String name = nameOf(target);
        if (!mode.allowRevive()) { plugin.msg(reviver, "msg.revive.disabled"); return; }
        if (reviver.getUniqueId().equals(target)) { plugin.msg(reviver, "msg.revive.self"); return; }
        if (lives(target) > 0) { plugin.msg(reviver, "msg.revive.not_eliminated", "player", name); return; }
        int own = lives(reviver.getUniqueId());
        if (own < 2) { plugin.msg(reviver, "msg.revive.not_enough"); return; }
        Change donation = prepare(reviver.getUniqueId(), own - 1, Cause.REVIVE_DONATION, reviver.getName());
        Change revival = donation == null ? null : prepare(target, 1, Cause.REVIVE, reviver.getName());
        if (revival == null) { plugin.msg(reviver, "msg.lives.cancelled"); return; }
        commit(donation);
        commit(revival);
        plugin.msg(reviver, "msg.revive.done", "player", name);
        Player online = Bukkit.getPlayer(target);
        if (online != null) plugin.msg(online, "msg.revive.received", "player", reviver.getName());
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (!other.equals(reviver) && !other.getUniqueId().equals(target)) {
                plugin.msg(other, "msg.revive.broadcast", "reviver", reviver.getName(), "player", name);
            }
        }
    }

    // ---- Life items ---------------------------------------------------------------------------

    public ItemStack lifeItem(String language, int amount) {
        ItemStack stack = new ItemStack(itemMaterial, amount);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) throw new IllegalStateException("Life item material has no item meta");
        meta.setDisplayName(plugin.messages().format(language, "gui.life_item.name"));
        meta.setLore(plugin.messages().lines(language, "gui.life_item.lore"));
        meta.getPersistentDataContainer().set(lifeItemKey, PersistentDataType.BYTE, (byte) 1);
        stack.setItemMeta(meta);
        return stack;
    }

    public boolean isLifeItem(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) return false;
        ItemMeta meta = stack.getItemMeta();
        return meta != null && meta.getPersistentDataContainer().has(lifeItemKey, PersistentDataType.BYTE);
    }

    /** Converts lives into tradable items; the player always keeps at least one life. */
    public void withdraw(Player player, int amount) {
        ModeDefinition mode = plugin.getActiveMode();
        if (!mode.lifeItems()) { plugin.msg(player, "msg.items.disabled"); return; }
        UUID uuid = player.getUniqueId();
        int current = lives(uuid);
        int maximum = Math.min(MAX_WITHDRAW, current - 1);
        if (amount > maximum) { plugin.msg(player, "msg.items.not_enough", "max", Math.max(0, maximum)); return; }
        switch (change(uuid, current - amount, Cause.WITHDRAW, player.getName())) {
            case CHANGED -> {
                player.getInventory().addItem(lifeItem(plugin.language(player), amount)).values()
                        .forEach(rest -> player.getWorld().dropItemNaturally(player.getLocation(), rest));
                plugin.msg(player, "msg.items.withdrawn", "amount", amount, "lives", current - amount);
            }
            case CANCELLED -> plugin.msg(player, "msg.lives.cancelled");
            case UNCHANGED -> { }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void redeem(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (!isLifeItem(event.getItem())) return;
        Player player = event.getPlayer();
        Block block = event.getClickedBlock();
        // Chests, doors and similar blocks keep working while holding a life item (sneak to redeem there).
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && block != null && block.getType().isInteractable()
                && !player.isSneaking()) return;
        if (event.useItemInHand() == Event.Result.DENY) return;
        event.setUseItemInHand(Event.Result.DENY);
        event.setUseInteractedBlock(Event.Result.DENY);
        // Redeem from the main hand only, so one click never consumes two items.
        if (event.getHand() != EquipmentSlot.HAND) return;
        if (!isLoaded(player.getUniqueId())) { plugin.msg(player, "msg.general.data_loading"); return; }
        ModeDefinition mode = plugin.getActiveMode();
        if (!mode.lifeItems()) { plugin.msg(player, "msg.items.disabled"); return; }
        int current = lives(player.getUniqueId());
        int next = LifeRules.adjust(current, 1, mode.maxLives());
        if (next <= current) { plugin.msg(player, "msg.items.at_max", "max", mode.maxLives()); return; }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (!isLifeItem(hand)) return;
        switch (change(player.getUniqueId(), next, Cause.REDEEM, player.getName())) {
            case CHANGED -> {
                hand.setAmount(hand.getAmount() - 1);
                player.getInventory().setItemInMainHand(hand.getAmount() > 0 ? hand : null);
                plugin.msg(player, "msg.items.redeemed", "lives", next);
            }
            case CANCELLED -> plugin.msg(player, "msg.lives.cancelled");
            case UNCHANGED -> { }
        }
    }

    /** Life items cannot be used up as crafting ingredients, e.g. a nether star in a beacon. */
    @EventHandler
    public void craft(PrepareItemCraftEvent event) {
        for (ItemStack ingredient : event.getInventory().getMatrix()) {
            if (isLifeItem(ingredient)) { event.getInventory().setResult(null); return; }
        }
    }

    // ---- Gameplay events ----------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR)
    public void death(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        if (!isLoaded(victim.getUniqueId())) return;
        ModeDefinition rules = plugin.getActiveMode();
        if (rules.loseOnDeath()) {
            change(victim.getUniqueId(), LifeRules.afterDeath(lives(victim.getUniqueId()), rules), Cause.DEATH, SYSTEM_ACTOR);
        }
        Player killer = victim.getKiller();
        if (rules.stealOnKill() && rules.stealAmount() > 0 && killer != null
                && !killer.getUniqueId().equals(victim.getUniqueId()) && isLoaded(killer.getUniqueId())) {
            int current = lives(killer.getUniqueId());
            int next = LifeRules.adjust(current, rules.stealAmount(), rules.maxLives());
            if (next > current && change(killer.getUniqueId(), next, Cause.KILL_STEAL, SYSTEM_ACTOR) == Result.CHANGED) {
                plugin.msg(killer, "msg.death.stolen", "amount", next - current, "lives", next);
            }
        }
        plugin.msg(victim, "msg.death.lives_left", "lives", lives(victim.getUniqueId()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void join(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!isLoaded(player.getUniqueId())) return;
        if (lives(player.getUniqueId()) > 0) { restoreGameMode(player, false); return; }
        ModeDefinition mode = plugin.getActiveMode();
        if (mode.banOnZero() && mode.banMinutes() > 0) {
            // With a timed ban the player can only join once it has ended (or an admin lifted it).
            int restored = Math.max(1, Math.min(livesAfterBan, mode.maxLives()));
            if (change(player.getUniqueId(), restored, Cause.BAN_EXPIRED, SYSTEM_ACTOR) == Result.CHANGED) {
                plugin.msg(player, "msg.elimination.ban_over", "lives", restored);
                return;
            }
        }
        plugin.nextTick(() -> {
            if (player.isOnline() && isLoaded(player.getUniqueId()) && lives(player.getUniqueId()) == 0) enforce(player);
        });
    }

    @EventHandler
    public void respawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        plugin.nextTick(() -> {
            if (player.isOnline() && isLoaded(player.getUniqueId()) && lives(player.getUniqueId()) == 0) enforce(player);
        });
    }

    /** Text for an audit cause in the reader's language; unknown causes are shown as stored. */
    public String causeText(String language, String cause) {
        String key = switch (cause.toUpperCase(Locale.ROOT)) {
            case "DEATH" -> "msg.cause.death";
            case "KILL_STEAL" -> "msg.cause.kill_steal";
            case "ADMIN" -> "msg.cause.admin";
            case "REVIVE" -> "msg.cause.revive";
            case "REVIVE_DONATION" -> "msg.cause.revive_donation";
            case "WITHDRAW" -> "msg.cause.withdraw";
            case "REDEEM" -> "msg.cause.redeem";
            case "BAN_EXPIRED" -> "msg.cause.ban_expired";
            default -> null;
        };
        return key == null ? cause : plugin.messages().format(language, key);
    }

    /** Finds an online player by exact name, or a player who has joined before by name or UUID. */
    public static Optional<OfflinePlayer> find(String input) {
        Player online = Bukkit.getPlayerExact(input);
        if (online != null) return Optional.of(online);
        try {
            OfflinePlayer known = Bukkit.getOfflinePlayer(UUID.fromString(input));
            return known.isOnline() || known.hasPlayedBefore() ? Optional.of(known) : Optional.empty();
        } catch (IllegalArgumentException notUuid) {
            if (!input.matches("[A-Za-z0-9_]{1,16}")) return Optional.empty();
        }
        for (OfflinePlayer known : Bukkit.getOfflinePlayers()) {
            if (input.equalsIgnoreCase(known.getName())) return Optional.of(known);
        }
        return Optional.empty();
    }
}
