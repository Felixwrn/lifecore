package de.felix.lifeplugin.integration;

import de.felix.lifeplugin.Main;
import de.felix.lifeplugin.mode.ModeDefinition;
import de.felix.lifeplugin.storage.PlayerDataService;
import me.clip.placeholderapi.PlaceholderAPIPlugin;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.util.List;

/**
 * {@code %lifecore_lives%}, {@code _max_lives}, {@code _starting_lives}, {@code _mode}, {@code _mode_id},
 * {@code _eliminated}, {@code _language} and {@code _hearts}. May be called from any thread.
 */
final class LifeCoreExpansion extends PlaceholderExpansion {
    private final Main plugin;

    LifeCoreExpansion(Main plugin) { this.plugin = plugin; }

    @Override public String getIdentifier() { return "lifecore"; }
    @Override public String getAuthor() { return String.join(", ", plugin.getDescription().getAuthors()); }
    @Override public String getVersion() { return plugin.getDescription().getVersion(); }
    @Override public boolean persist() { return true; }
    @Override public boolean canRegister() { return true; }
    /** Shown by {@code /papi info lifecore}. */
    @Override public List<String> getPlaceholders() {
        return LifePlaceholders.NAMES.stream().map(name -> "%lifecore_" + name + "%").toList();
    }

    @Override public String onRequest(OfflinePlayer player, String parameter) {
        ModeDefinition mode = plugin.getActiveMode();
        if (mode == null || parameter == null) return null;
        Integer lives = null;
        String language = null;
        PlayerDataService data = plugin.getDataService();
        if (player != null && plugin.isReady() && data != null && data.isLoaded(player.getUniqueId())) {
            lives = data.get(player.getUniqueId()).lives();
            language = plugin.languageOf(player.getUniqueId());
        }
        return LifePlaceholders.value(parameter, lives, mode, language,
                PlaceholderAPIPlugin.booleanTrue(), PlaceholderAPIPlugin.booleanFalse());
    }
}
