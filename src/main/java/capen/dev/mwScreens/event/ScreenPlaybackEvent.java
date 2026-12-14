package capen.dev.mwScreens.event;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.List;

/**
 * A pack-screen video started, stopped, paused, resumed, seeked, or hit a cue point. Main thread.
 * One event per playback, which may cover several screens playing in lockstep.
 */
public final class ScreenPlaybackEvent extends Event {

    public enum Action { START, STOP, FINISH, PAUSE, RESUME, SEEK, CUE }

    private static final HandlerList HANDLERS = new HandlerList();
    private final Action action;
    private final List<String> screens;
    private final String ride;
    private final String video;
    private final double seconds;

    public ScreenPlaybackEvent(Action action, List<String> screens, String ride, String video, double seconds) {
        this.action = action;
        this.screens = List.copyOf(screens);
        this.ride = ride;
        this.video = video;
        this.seconds = seconds;
    }

    public Action getAction() {
        return action;
    }

    /** The screens this playback drives. */
    public List<String> getScreens() {
        return screens;
    }

    public String getRide() {
        return ride;
    }

    public String getVideo() {
        return video;
    }

    /** Position in the video, in seconds. For CUE, the cue's time. */
    public double getSeconds() {
        return seconds;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
