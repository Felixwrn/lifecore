package de.felix.lifeplugin.commands;

import de.felix.lifeplugin.Main;
import de.felix.lifeplugin.api.event.LivesChangeEvent.Cause;
import de.felix.lifeplugin.audit.AuditLog;
import de.felix.lifeplugin.lives.LifeManager;
import de.felix.lifeplugin.mode.LifeRules;
import de.felix.lifeplugin.mode.ModeDefinition;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/** {@code /lives} for admins (also from the console and for offline players), {@code /revive} and {@code /withdraw}. */
public final class LivesCommand implements TabExecutor {
    private static final int HISTORY_LIMIT = 10;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());
    private static final List<String> SUBCOMMANDS = List.of("get", "set", "add", "remove", "revive", "history");
    private final Main plugin;
    private final LifeManager lives;

    public LivesCommand(Main plugin, LifeManager lives) {
        this.plugin = plugin;
        this.lives = lives;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!plugin.isReady()) { plugin.msg(sender, "msg.general.starting"); return true; }
        switch (command.getName()) {
            case "lives" -> { if (plugin.permission(sender, "life.admin")) admin(sender, args); }
            case "revive" -> { if (plugin.permission(sender, "life.revive")) revive(sender, args); }
            case "withdraw" -> { if (plugin.permission(sender, "life.withdraw")) withdraw(sender, args); }
            default -> { return false; }
        }
        return true;
    }

    private void admin(CommandSender sender, String[] args) {
        if (args.length == 0) {
            Player player = plugin.playerWithData(sender);
            if (player != null) plugin.getMenus().openLives(player);
            return;
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        boolean amountRequired = action.equals("set") || action.equals("add") || action.equals("remove");
        boolean valid = switch (action) {
            case "get", "history" -> args.length == 2;
            case "set", "add", "remove" -> args.length == 3;
            case "revive" -> args.length == 2 || args.length == 3;
            default -> false;
        };
        if (!valid) { plugin.msg(sender, "msg.usage.lives"); return; }
        Integer amount = null;
        if (args.length == 3) {
            amount = number(sender, args[2], action.equals("set") ? 0 : 1, ModeDefinition.MAX_LIVES);
            if (amount == null) return;
        }
        Integer value = amount;
        withTarget(sender, args[1], target -> {
            switch (action) {
                case "get" -> show(sender, target);
                case "history" -> history(sender, target);
                case "revive" -> lives.adminRevive(sender, target, value);
                default -> { if (amountRequired) adjust(sender, target, action, value); }
            }
        });
    }

    private void show(CommandSender sender, UUID target) {
        int current = lives.lives(target);
        String name = LifeManager.nameOf(target);
        if (current == 0) plugin.msg(sender, "msg.lives.get_eliminated", "player", name);
        else plugin.msg(sender, "msg.lives.get", "player", name, "lives", current, "max", plugin.getActiveMode().maxLives());
    }

    private void adjust(CommandSender sender, UUID target, String action, int amount) {
        int maximum = plugin.getActiveMode().maxLives();
        int current = lives.lives(target);
        long requested = switch (action) {
            case "set" -> amount;
            case "add" -> (long) current + amount;
            default -> Math.max(0L, (long) current - amount);
        };
        int next = switch (action) {
            case "set" -> Math.min(amount, maximum);
            case "add" -> LifeRules.adjust(current, amount, maximum);
            default -> LifeRules.adjust(current, -amount, maximum);
        };
        // "next" is the limit: the mode's maximum, or a higher balance from before a mode change.
        if (apply(sender, target, next) != LifeManager.Result.CANCELLED && next != requested) {
            plugin.msg(sender, "msg.lives.clamped", "max", next);
        }
    }

    /** Shared by the commands and the lives menu. */
    public LifeManager.Result apply(CommandSender sender, UUID target, int next) {
        String name = LifeManager.nameOf(target);
        int current = lives.lives(target);
        LifeManager.Result result = lives.change(target, next, Cause.ADMIN, sender.getName());
        switch (result) {
            case CHANGED -> {
                plugin.msg(sender, "msg.lives.changed", "player", name, "old", current, "new", next);
                Player online = Bukkit.getPlayer(target);
                if (online != null && online != sender) plugin.msg(online, "msg.lives.notify_admin", "lives", next);
            }
            case UNCHANGED -> plugin.msg(sender, "msg.lives.unchanged", "player", name, "lives", next);
            case CANCELLED -> plugin.msg(sender, "msg.lives.cancelled");
        }
        return result;
    }

    public void history(CommandSender sender, UUID target) {
        String name = LifeManager.nameOf(target);
        lives.audit().history(target, HISTORY_LIMIT).whenComplete((entries, failure) -> plugin.mainThread(() -> {
            if (sender instanceof Player player && !player.isOnline()) return;
            if (failure != null) { plugin.msg(sender, "msg.lives.history_failed"); return; }
            if (entries.isEmpty()) { plugin.msg(sender, "msg.lives.history_empty", "player", name); return; }
            String language = plugin.language(sender);
            plugin.msg(sender, "msg.lives.history_header", "player", name);
            for (AuditLog.Entry entry : entries) {
                plugin.msg(sender, "msg.lives.history_entry", "time", TIME.format(entry.time()), "old", entry.oldLives(),
                        "new", entry.newLives(), "cause", lives.causeText(language, entry.cause()), "actor", entry.actor());
            }
        }));
    }

    private void revive(CommandSender sender, String[] args) {
        Player player = plugin.playerWithData(sender);
        if (player == null) return;
        if (args.length != 1) { plugin.msg(sender, "msg.usage.revive"); return; }
        if (!plugin.getActiveMode().allowRevive()) { plugin.msg(sender, "msg.revive.disabled"); return; }
        withTarget(sender, args[0], target -> {
            if (lives.isLoaded(player.getUniqueId())) lives.playerRevive(player, target);
        });
    }

    private void withdraw(CommandSender sender, String[] args) {
        Player player = plugin.playerWithData(sender);
        if (player == null) return;
        if (args.length > 1) { plugin.msg(sender, "msg.usage.withdraw"); return; }
        Integer amount = args.length == 0 ? Integer.valueOf(1) : number(sender, args[0], 1, LifeManager.MAX_WITHDRAW);
        if (amount != null) lives.withdraw(player, amount);
    }

    /** Resolves a known player, loads their data if they are offline and continues on the server thread. */
    private void withTarget(CommandSender sender, String input, Consumer<UUID> action) {
        Optional<OfflinePlayer> found = LifeManager.find(input);
        if (found.isEmpty()) { plugin.msg(sender, "msg.general.player_not_found", "player", input); return; }
        UUID target = found.get().getUniqueId();
        if (lives.isLoaded(target)) { action.accept(target); return; }
        String name = LifeManager.nameOf(target);
        try {
            plugin.getDataService().load(target, plugin.getActiveMode().startingLives())
                    .whenComplete((loaded, failure) -> plugin.mainThread(() -> {
                        if (sender instanceof Player player && !player.isOnline()) return;
                        if (failure != null || !lives.isLoaded(target)) {
                            plugin.msg(sender, "msg.general.load_failed", "player", name);
                            return;
                        }
                        action.accept(target);
                    }));
        } catch (IllegalStateException closed) {
            plugin.msg(sender, "msg.general.starting");
        }
    }

    private Integer number(CommandSender sender, String input, int minimum, int maximum) {
        try {
            int value = Integer.parseInt(input);
            if (value >= minimum && value <= maximum) return value;
        } catch (NumberFormatException invalid) { /* reported below */ }
        plugin.msg(sender, "msg.general.invalid_number", "value", input, "min", minimum, "max", maximum);
        return null;
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!plugin.isReady() || args.length == 0) return List.of();
        List<String> options = switch (command.getName()) {
            case "lives" -> !sender.hasPermission("life.admin") ? List.of()
                    : args.length == 1 ? SUBCOMMANDS
                    : args.length == 2 && SUBCOMMANDS.contains(args[0].toLowerCase(Locale.ROOT)) ? onlineNames(false)
                    : List.of();
            case "revive" -> sender.hasPermission("life.revive") && args.length == 1 ? onlineNames(true) : List.of();
            case "withdraw" -> sender.hasPermission("life.withdraw") && args.length == 1 ? List.of("1") : List.of();
            default -> List.of();
        };
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        return options.stream().filter(option -> option.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }

    /** Online names; for {@code /revive} only eliminated spectators (banned players are offline). */
    private List<String> onlineNames(boolean eliminatedOnly) {
        return Bukkit.getOnlinePlayers().stream()
                .filter(player -> !eliminatedOnly || (lives.isLoaded(player.getUniqueId()) && lives.lives(player.getUniqueId()) == 0))
                .map(Player::getName).sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }
}
