package de.felix.lifeplugin.api.event;

import org.bukkit.OfflinePlayer;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.time.Instant;
import java.util.Objects;

/**
 * Fired on the server thread after a player lost their last life. Depending on the active
 * mode the player is then banned (permanently or until {@link #getBanEnd()}) or becomes a spectator.
 */
public final class PlayerEliminateEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final OfflinePlayer player;
    private final LivesChangeEvent.Cause cause;
    private final boolean banned;
    private final Instant banEnd;

    public PlayerEliminateEvent(OfflinePlayer player, LivesChangeEvent.Cause cause, boolean banned, Instant banEnd) {
        this.player = Objects.requireNonNull(player, "player");
        this.cause = Objects.requireNonNull(cause, "cause");
        this.banned = banned;
        this.banEnd = banEnd;
    }

    public OfflinePlayer getPlayer() { return player; }
    public LivesChangeEvent.Cause getCause() { return cause; }
    /** True if the mode bans eliminated players; false if they become spectators. */
    public boolean isBanned() { return banned; }
    /** End of a timed ban, or {@code null} for a permanent ban or spectator elimination. */
    public Instant getBanEnd() { return banEnd; }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
