package de.felix.lifeplugin.api.event;

import org.bukkit.OfflinePlayer;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.Objects;

/**
 * Fired on the server thread before LifeCore changes a player's lives. The player may be
 * offline, for example when an admin edits lives by command. Cancelling keeps the old value.
 */
public final class LivesChangeEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();

    /** Why the lives change. */
    public enum Cause {
        /** The player died in a mode that takes a life on death. */
        DEATH,
        /** The player killed another player in a mode that steals lives. */
        KILL_STEAL,
        /** An admin used a command or the lives menu. */
        ADMIN,
        /** The player was revived, by an admin or by another player. */
        REVIVE,
        /** The player gave one of their lives to revive someone else. */
        REVIVE_DONATION,
        /** The player withdrew lives as life items. */
        WITHDRAW,
        /** The player redeemed a life item. */
        REDEEM,
        /** A timed elimination ban ended and the player rejoined. */
        BAN_EXPIRED
    }

    private final OfflinePlayer player;
    private final int oldLives;
    private final int newLives;
    private final Cause cause;
    private final String actor;
    private boolean cancelled;

    public LivesChangeEvent(OfflinePlayer player, int oldLives, int newLives, Cause cause, String actor) {
        this.player = Objects.requireNonNull(player, "player");
        this.oldLives = oldLives;
        this.newLives = newLives;
        this.cause = Objects.requireNonNull(cause, "cause");
        this.actor = Objects.requireNonNull(actor, "actor");
    }

    public OfflinePlayer getPlayer() { return player; }
    public int getOldLives() { return oldLives; }
    public int getNewLives() { return newLives; }
    public Cause getCause() { return cause; }
    /** Name of the admin or player who caused the change, or {@code LifeCore} for automatic changes. */
    public String getActor() { return actor; }
    /** True if this change takes the player's last life. */
    public boolean isElimination() { return oldLives > 0 && newLives == 0; }
    /** True if this change brings an eliminated player back. */
    public boolean isRevival() { return oldLives == 0 && newLives > 0; }

    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancel) { cancelled = cancel; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
