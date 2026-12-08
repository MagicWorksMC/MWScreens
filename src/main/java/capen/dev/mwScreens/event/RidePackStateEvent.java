package capen.dev.mwScreens.event;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;

/** A player's ride pack changed state (sent, loaded, declined, failed, removed). Main thread. */
public final class RidePackStateEvent extends PlayerEvent {

    public enum State {
        /** No ride pack. */
        NONE,
        /** Sent; waiting for the client to accept, download and load it. */
        PENDING,
        /** Loaded: the player can see this ride's pack screens. */
        LOADED,
        /** The player said no. Not asked again until they rejoin. */
        DECLINED,
        /** Download or reload failed after a retry. */
        FAILED
    }

    private static final HandlerList HANDLERS = new HandlerList();
    private final String ride;
    private final State state;

    public RidePackStateEvent(Player player, String ride, State state) {
        super(player);
        this.ride = ride;
        this.state = state;
    }

    public String getRide() {
        return ride;
    }

    public State getState() {
        return state;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
