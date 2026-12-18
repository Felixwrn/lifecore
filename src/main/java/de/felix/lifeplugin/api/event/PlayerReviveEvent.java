package de.felix.lifeplugin.api.event;

import org.bukkit.OfflinePlayer;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.Objects;

/** Fired on the server thread after an eliminated player got lives again; LifeCore bans are lifted. */
public final class PlayerReviveEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final OfflinePlayer player;
    private final int lives;
    private final LivesChangeEvent.Cause cause;
    private final String actor;

    public PlayerReviveEvent(OfflinePlayer player, int lives, LivesChangeEvent.Cause cause, String actor) {
        this.player = Objects.requireNonNull(player, "player");
        this.lives = lives;
        this.cause = Objects.requireNonNull(cause, "cause");
        this.actor = Objects.requireNonNull(actor, "actor");
    }

    public OfflinePlayer getPlayer() { return player; }
    public int getLives() { return lives; }
    public LivesChangeEvent.Cause getCause() { return cause; }
    /** Name of the admin or player who revived, or {@code LifeCore} when a timed ban ended. */
    public String getActor() { return actor; }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
