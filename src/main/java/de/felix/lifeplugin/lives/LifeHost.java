package de.felix.lifeplugin.lives;

import de.felix.lifeplugin.lang.Messages;
import de.felix.lifeplugin.mode.ModeDefinition;
import de.felix.lifeplugin.storage.PlayerDataService;
import org.bukkit.command.CommandSender;

import java.util.UUID;

/** What {@link LifeManager} needs from the plugin; implemented by the plugin's main class. */
public interface LifeHost {
    /** Null until storage is ready. */
    PlayerDataService getDataService();
    boolean isReady();
    ModeDefinition getActiveMode();
    Messages messages();
    String language(CommandSender sender);
    String languageOf(UUID player);
    void msg(CommandSender sender, String key, Object... arguments);
    /** Runs the task on a later server tick. */
    void nextTick(Runnable task);
}
