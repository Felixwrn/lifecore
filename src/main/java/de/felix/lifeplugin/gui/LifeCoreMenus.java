package de.felix.lifeplugin.gui;

import de.felix.lifeplugin.Main;
import de.felix.lifeplugin.lang.Messages;
import de.felix.lifeplugin.lives.Durations;
import de.felix.lifeplugin.mode.ModeDefinition;
import de.felix.lifeplugin.util.ChatInput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Menus are identified by a private holder and UUID, never by a title or item text. */
public final class LifeCoreMenus implements Listener {
    private static final int PAGE_SIZE = 45;
    private final Main plugin;

    public LifeCoreMenus(Main plugin) { this.plugin = plugin; }

    private String t(Player player, String key, Object... arguments) { return plugin.text(player, key, arguments); }

    public void openModes(Player player) { openModes(player, 0); }

    private void openModes(Player player, int requestedPage) {
        if (!allowed(player, "life.mode", false)) return;
        List<ModeDefinition> modes = plugin.getModes().all();
        int page = page(requestedPage, modes.size());
        Menu menu = menu(player, "life.mode", false, 54, t(player, "gui.modes.title"));
        for (int index = page * PAGE_SIZE; index < Math.min(modes.size(), (page + 1) * PAGE_SIZE); index++) {
            ModeDefinition mode = modes.get(index);
            put(menu, index % PAGE_SIZE, icon(mode.icon()), "§e" + plain(mode.name()), click -> {
                if (click == ClickType.RIGHT) openBuilder(player, mode, true);
                else {
                    try {
                        plugin.setActiveMode(mode.id());
                        plugin.msg(player, "msg.mode.active", "mode", mode.id());
                        openModes(player, page);
                    } catch (IOException | IllegalArgumentException failure) { error(player, failure); }
                }
            }, t(player, "gui.modes.entry_id", "id", mode.id()), "§7" + summary(mode.description()),
                    t(player, "gui.modes.entry_lives", "starting", mode.startingLives(), "max", mode.maxLives()),
                    t(player, "gui.modes.entry_actions"));
        }
        navigation(player, menu, page, modes.size(), next -> openModes(player, next));
        put(menu, 46, Material.CRAFTING_TABLE, t(player, "gui.modes.create"), click -> ask(player, "life.mode", false,
                t(player, "gui.modes.create_prompt"), id -> {
                    ModeDefinition.validateId(id);
                    if (plugin.getModes().find(id).isPresent()) { plugin.msg(player, "msg.mode.exists", "mode", id); return; }
                    openBuilder(player, ModeDefinition.template(id), false);
                }));
        put(menu, 47, Material.NETHER_STAR, t(player, "gui.modes.ai"), click -> {
            if (!allowed(player, "life.ai", false)) return;
            ask(player, "life.ai", false, t(player, "gui.modes.ai_id_prompt"), id -> {
                ModeDefinition.validateId(id);
                ask(player, "life.ai", false, t(player, "gui.modes.ai_prompt"), prompt -> plugin.requestAi(player, id, prompt));
            });
        }, t(player, "gui.modes.ai_lore"));
        put(menu, 49, Material.PAPER, t(player, "gui.modes.active", "mode", plugin.getServerMode()), null,
                t(player, "gui.page", "page", page + 1, "pages", pages(modes.size())));
        player.openInventory(menu.inventory);
    }

    public void openBuilder(Player player, ModeDefinition mode, boolean overwrite) {
        if (allowed(player, "life.mode", false)) openBuilder(player, new Draft(mode), overwrite);
    }

    private void openBuilder(Player player, Draft draft, boolean overwrite) {
        if (!allowed(player, "life.mode", false)) return;
        Menu menu = menu(player, "life.mode", false, 45, t(player, "gui.builder.title", "id", draft.id));
        put(menu, 4, icon(draft.icon), "§e" + plain(draft.name), null, t(player, "gui.builder.preview_lore", "id", draft.id));
        put(menu, 10, Material.NAME_TAG, t(player, "gui.builder.name"), click -> ask(player, "life.mode", false,
                t(player, "gui.builder.name_prompt"), value -> {
                    draft.replaceText(value, draft.description, draft.icon);
                    openBuilder(player, draft, overwrite);
                }), "§7" + plain(draft.name));
        put(menu, 11, Material.WRITABLE_BOOK, t(player, "gui.builder.description"), click -> ask(player, "life.mode", false,
                t(player, "gui.builder.description_prompt"), value -> {
                    draft.replaceText(draft.name, value, draft.icon);
                    openBuilder(player, draft, overwrite);
                }), "§7" + summary(draft.description));
        put(menu, 12, icon(draft.icon), t(player, "gui.builder.icon"), click -> ask(player, "life.mode", false,
                t(player, "gui.builder.icon_prompt"), value -> {
                    draft.replaceText(draft.name, draft.description, value.toUpperCase(Locale.ROOT));
                    openBuilder(player, draft, overwrite);
                }), "§7" + draft.icon);
        put(menu, 19, Material.APPLE, t(player, "gui.builder.starting", "value", draft.starting), click -> {
            draft.starting = clamp(draft.starting + delta(click), 1, draft.maximum);
            openBuilder(player, draft, overwrite);
        }, t(player, "gui.builder.adjust_lore"), t(player, "gui.builder.starting_range"));
        put(menu, 20, Material.GOLDEN_APPLE, t(player, "gui.builder.max", "value", draft.maximum), click -> {
            draft.maximum = clamp(draft.maximum + delta(click), 1, ModeDefinition.MAX_LIVES);
            draft.starting = Math.min(draft.starting, draft.maximum);
            draft.amount = Math.min(draft.amount, draft.maximum);
            openBuilder(player, draft, overwrite);
        }, t(player, "gui.builder.adjust_lore"), t(player, "gui.builder.max_range", "max", ModeDefinition.MAX_LIVES));
        put(menu, 21, Material.REDSTONE, t(player, "gui.builder.steal_amount", "value", draft.amount), click -> {
            draft.amount = clamp(draft.amount + delta(click), 0, draft.maximum);
            openBuilder(player, draft, overwrite);
        }, t(player, "gui.builder.adjust_lore"), t(player, "gui.builder.steal_range"));
        put(menu, 23, toggle(draft.lose), t(player, "gui.builder.lose", "value", onOff(player, draft.lose)), click -> {
            draft.lose = !draft.lose; openBuilder(player, draft, overwrite);
        });
        put(menu, 24, toggle(draft.steal), t(player, "gui.builder.steal", "value", onOff(player, draft.steal)), click -> {
            draft.steal = !draft.steal; openBuilder(player, draft, overwrite);
        });
        put(menu, 25, toggle(draft.ban), t(player, "gui.builder.ban", "value", onOff(player, draft.ban)), click -> {
            draft.ban = !draft.ban; openBuilder(player, draft, overwrite);
        });
        put(menu, 32, toggle(draft.revive), t(player, "gui.builder.revive", "value", onOff(player, draft.revive)), click -> {
            draft.revive = !draft.revive; openBuilder(player, draft, overwrite);
        }, t(player, "gui.builder.revive_lore"));
        put(menu, 33, toggle(draft.items), t(player, "gui.builder.items", "value", onOff(player, draft.items)), click -> {
            draft.items = !draft.items; openBuilder(player, draft, overwrite);
        }, t(player, "gui.builder.items_lore"));
        put(menu, 34, Material.CLOCK, t(player, "gui.builder.ban_duration", "value", duration(player, draft.banMinutes)), click -> {
            draft.banMinutes = Durations.step(draft.banMinutes, click != ClickType.RIGHT);
            openBuilder(player, draft, overwrite);
        }, t(player, "gui.builder.ban_duration_lore"));
        put(menu, 37, Material.ARROW, t(player, "gui.builder.back"), click -> openModes(player));
        put(menu, 39, Material.EMERALD, t(player, "gui.builder.save"), click -> {
            player.closeInventory(); plugin.saveMode(player, draft.build(), overwrite, false);
        }, t(player, overwrite ? "gui.builder.replaces" : "gui.builder.creates"), t(player, "gui.builder.keeps_active"));
        put(menu, 41, Material.EMERALD_BLOCK, t(player, "gui.builder.save_activate"), click -> {
            player.closeInventory(); plugin.saveMode(player, draft.build(), overwrite, true);
        }, t(player, overwrite ? "gui.builder.replaces" : "gui.builder.creates"), t(player, "gui.builder.sets_active"));
        player.openInventory(menu.inventory);
    }

    public void openLives(Player player) { openLives(player, 0); }

    private void openLives(Player player, int requestedPage) {
        if (!allowed(player, "life.admin", false)) return;
        List<Player> targets = new ArrayList<>(Bukkit.getOnlinePlayers());
        targets.sort(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER).thenComparing(Player::getUniqueId));
        int page = page(requestedPage, targets.size());
        Menu menu = menu(player, "life.admin", false, 54, t(player, "gui.lives.title"));
        for (int index = page * PAGE_SIZE; index < Math.min(targets.size(), (page + 1) * PAGE_SIZE); index++) {
            Player target = targets.get(index);
            UUID targetId = target.getUniqueId();
            boolean loaded = plugin.getDataService().isLoaded(targetId);
            put(menu, index % PAGE_SIZE, Material.PLAYER_HEAD, "§e" + plain(target.getName()),
                    click -> openEditLives(player, targetId),
                    loaded ? t(player, "gui.lives.entry_lives", "lives", plugin.getDataService().get(targetId).lives())
                            : t(player, "gui.lives.entry_loading"),
                    "§8" + targetId);
        }
        navigation(player, menu, page, targets.size(), next -> openLives(player, next));
        put(menu, 49, Material.CLOCK, t(player, "gui.lives.refresh"), click -> openLives(player, page),
                t(player, "gui.page", "page", page + 1, "pages", pages(targets.size())), t(player, "gui.lives.offline_hint"));
        player.openInventory(menu.inventory);
    }

    public void openEditLives(Player player, UUID targetId) {
        if (!allowed(player, "life.admin", false)) return;
        if (!plugin.getDataService().isLoaded(targetId)) { plugin.msg(player, "msg.lives.not_loaded"); return; }
        Player target = Bukkit.getPlayer(targetId);
        String label = target == null ? targetId.toString() : target.getName();
        int lives = plugin.getDataService().get(targetId).lives();
        Menu menu = menu(player, "life.admin", false, 27, t(player, "gui.lives.edit_title"));
        put(menu, 13, Material.PLAYER_HEAD, "§e" + plain(label), null,
                t(player, "gui.lives.entry_lives", "lives", lives), "§8" + targetId);
        put(menu, 11, Material.LIME_WOOL, t(player, "gui.lives.add"), click -> changeLives(player, targetId, 1));
        put(menu, 15, Material.RED_WOOL, t(player, "gui.lives.remove"), click -> changeLives(player, targetId, -1));
        put(menu, 22, Material.ARROW, t(player, "gui.back"), click -> openLives(player));
        put(menu, 26, Material.BOOK, t(player, "gui.lives.history"), click -> {
            player.closeInventory();
            plugin.getLivesCommand().history(player, targetId);
        }, t(player, "gui.lives.history_lore"));
        player.openInventory(menu.inventory);
    }

    private void changeLives(Player player, UUID targetId, int change) {
        if (!plugin.getDataService().isLoaded(targetId)) { plugin.msg(player, "msg.lives.not_loaded"); return; }
        int current = plugin.getDataService().get(targetId).lives();
        int next = de.felix.lifeplugin.mode.LifeRules.adjust(current, change, plugin.getActiveMode().maxLives());
        if (next == current && change > 0) {
            plugin.msg(player, "msg.lives.clamped", "max", Math.max(current, plugin.getActiveMode().maxLives()));
        } else {
            plugin.getLivesCommand().apply(player, targetId, next);
        }
        openEditLives(player, targetId);
    }

    public void openLanguages(Player player) {
        if (!allowed(player, "life.language", true)) return;
        Messages messages = plugin.messages();
        List<String> codes = messages.codes();
        String current = plugin.getDataService().get(player.getUniqueId()).language();
        int size = Math.min(54, Math.max(9, (codes.size() + 1 + 8) / 9 * 9));
        Menu menu = menu(player, "life.language", true, size, t(player, "gui.language.title"));
        boolean auto = !messages.has(current);
        put(menu, 0, auto ? Material.ENCHANTED_BOOK : Material.COMPASS, t(player, "gui.language.auto"),
                click -> setLanguage(player, Messages.AUTO),
                t(player, "gui.language.auto_lore", "language", messages.displayName(messages.resolve(Messages.AUTO, player.getLocale()))),
                t(player, auto ? "gui.language.selected" : "gui.language.click"));
        for (int index = 0; index < codes.size() && index + 1 < size; index++) {
            String code = codes.get(index);
            boolean selected = code.equals(current);
            put(menu, index + 1, selected ? Material.ENCHANTED_BOOK : Material.BOOK, "§e" + plain(messages.displayName(code)),
                    click -> setLanguage(player, code), "§8" + code, t(player, selected ? "gui.language.selected" : "gui.language.click"));
        }
        player.openInventory(menu.inventory);
    }

    private void setLanguage(Player player, String language) {
        plugin.setLanguage(player.getUniqueId(), language);
        plugin.msg(player, "msg.language.set", "language", plugin.languageLabel(player, language));
        player.closeInventory();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof Menu menu)) return;
        // Cancel the entire view, including bottom inventory, shift, keyboard and outside clicks.
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        boolean permitted = player.hasPermission(menu.permission);
        boolean ready = plugin.isReady() && (!menu.dataRequired || plugin.getDataService().isLoaded(player.getUniqueId()));
        if (!MenuAccess.permits(menu.owner, player.getUniqueId(), permitted, ready, event.getRawSlot(),
                top.getSize(), event.getClickedInventory() == top, event.getClick())) return;
        Consumer<ClickType> action = menu.actions.get(event.getRawSlot());
        if (action != null) {
            ClickType click = event.getClick();
            // Bukkit requires inventory opening/closing to run after this event finishes.
            // A stale queued click must not act on a menu which was closed or replaced.
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!player.isOnline() || player.getOpenInventory().getTopInventory() != top
                        || !allowed(player, menu.permission, menu.dataRequired)) return;
                try { action.accept(click); }
                catch (IllegalArgumentException | IllegalStateException failure) { error(player, failure); }
            });
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }

    private boolean allowed(Player player, String permission, boolean needsData) {
        if (!player.hasPermission(permission)) { plugin.msg(player, "msg.general.no_permission", "permission", permission); return false; }
        if (!plugin.isReady()) { plugin.msg(player, "msg.general.starting"); return false; }
        if (needsData && !plugin.getDataService().isLoaded(player.getUniqueId())) {
            plugin.msg(player, "msg.general.data_loading"); return false;
        }
        return true;
    }

    private void ask(Player player, String permission, boolean needsData, String prompt, Consumer<String> callback) {
        if (!allowed(player, permission, needsData)) return;
        player.closeInventory();
        plugin.msg(player, "msg.input.prompt", "prompt", prompt);
        ChatInput.wait(player, value -> {
            if (!allowed(player, permission, needsData)) return;
            try { callback.accept(value); }
            catch (IllegalArgumentException | IllegalStateException failure) { error(player, failure); }
        });
    }

    private static Menu menu(Player player, String permission, boolean needsData, int size, String title) {
        Menu menu = new Menu(player.getUniqueId(), permission, needsData);
        menu.inventory = Bukkit.createInventory(menu, size, title);
        return menu;
    }

    /** Lore entries may contain line breaks from the language files; each becomes its own line. */
    private static void put(Menu menu, int slot, Material material, String name, Consumer<ClickType> action, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            List<String> lines = new ArrayList<>();
            for (String entry : lore) lines.addAll(List.of(entry.split("\n", -1)));
            meta.setDisplayName(name);
            meta.setLore(lines);
            stack.setItemMeta(meta);
        }
        menu.inventory.setItem(slot, stack);
        if (action != null) menu.actions.put(slot, action);
    }

    private void navigation(Player player, Menu menu, int page, int size, Consumer<Integer> callback) {
        if (page > 0) put(menu, 45, Material.ARROW, t(player, "gui.previous"), click -> callback.accept(page - 1));
        if (page + 1 < pages(size)) put(menu, 53, Material.ARROW, t(player, "gui.next"), click -> callback.accept(page + 1));
    }

    private String onOff(Player player, boolean value) { return t(player, value ? "gui.on" : "gui.off"); }

    private String duration(Player player, int minutes) {
        return minutes == 0 ? t(player, "gui.duration.permanent") : Durations.compact(minutes);
    }

    private static int pages(int size) { return Math.max(1, (size + PAGE_SIZE - 1) / PAGE_SIZE); }
    private static int page(int requested, int size) { return clamp(requested, 0, pages(size) - 1); }
    private static int clamp(int value, int minimum, int maximum) { return Math.max(minimum, Math.min(maximum, value)); }
    private static int delta(ClickType click) { return click == ClickType.RIGHT ? -1 : 1; }
    private static Material toggle(boolean value) { return value ? Material.LIME_DYE : Material.GRAY_DYE; }
    private static Material icon(String value) {
        Material material = Material.matchMaterial(value);
        return material == null || !material.isItem() || material.isAir() ? Material.PAPER : material;
    }
    private static String plain(String text) { return text.replace('§', '?').replace('\n', ' '); }
    private static String summary(String text) {
        String clean = plain(text);
        return clean.length() <= 90 ? clean : clean.substring(0, 87) + "...";
    }
    private void error(Player player, Exception failure) { plugin.msg(player, "msg.general.error", "error", failure.getMessage()); }

    private static final class Menu implements InventoryHolder {
        private final UUID owner;
        private final String permission;
        private final boolean dataRequired;
        private final Map<Integer, Consumer<ClickType>> actions = new HashMap<>();
        private Inventory inventory;
        private Menu(UUID owner, String permission, boolean dataRequired) {
            this.owner = owner; this.permission = permission; this.dataRequired = dataRequired;
        }
        @Override public Inventory getInventory() { return inventory; }
    }

    private static final class Draft {
        private final String id;
        private String name, description, icon;
        private int starting, maximum, amount, banMinutes;
        private boolean lose, steal, ban, revive, items;
        private Draft(ModeDefinition mode) {
            id = mode.id(); name = mode.name(); description = mode.description(); icon = mode.icon();
            starting = mode.startingLives(); maximum = mode.maxLives(); amount = mode.stealAmount();
            lose = mode.loseOnDeath(); steal = mode.stealOnKill(); ban = mode.banOnZero();
            banMinutes = mode.banMinutes(); revive = mode.allowRevive(); items = mode.lifeItems();
        }
        private ModeDefinition build() {
            return new ModeDefinition(id, name, description, icon, starting, maximum, lose, steal, amount, ban,
                    banMinutes, revive, items);
        }
        private void replaceText(String nextName, String nextDescription, String nextIcon) {
            new ModeDefinition(id, nextName, nextDescription, nextIcon, starting, maximum, lose, steal, amount, ban,
                    banMinutes, revive, items);
            name = nextName; description = nextDescription; icon = nextIcon;
        }
    }
}
