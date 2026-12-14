package capen.dev.mwScreens.pack;

import capen.dev.mwScreens.event.ScreenPlaybackEvent;

import java.util.List;
import java.util.Map;

/**
 * Plays one video on one or more pack screens in lockstep, on the wall clock.
 * <p>
 * frame = (now - start) * fps. A lagging server skips frames instead of drifting from audio. Pause and seek just
 * move the start time. There is no disk or decoding work: a frame change is one entity metadata update per screen,
 * and only when the picture actually changes (repeated frames were merged at build time).
 */
public final class PackPlayback {

    private final PackManager manager;
    private final Ride ride;
    private final Ride.Video video;
    private final List<PackScreen> screens;
    private final boolean loop;
    private long startNanos;
    private long pausedAtNanos = -1;
    private int lastFrame = -1;
    private Map.Entry<Double, List<String>> nextCue;

    PackPlayback(PackManager manager, Ride ride, Ride.Video video, List<PackScreen> screens, boolean loop) {
        this.manager = manager;
        this.ride = ride;
        this.video = video;
        this.screens = List.copyOf(screens);
        this.loop = loop;
    }

    public Ride ride() {
        return ride;
    }

    public Ride.Video video() {
        return video;
    }

    public List<PackScreen> screens() {
        return screens;
    }

    public List<String> screenNames() {
        return screens.stream().map(PackScreen::name).toList();
    }

    public boolean loops() {
        return loop;
    }

    public boolean isPaused() {
        return pausedAtNanos >= 0;
    }

    public double positionSeconds() {
        long now = isPaused() ? pausedAtNanos : System.nanoTime();
        return (now - startNanos) / 1e9;
    }

    void start(double atSeconds) {
        startNanos = System.nanoTime() - (long) (atSeconds * 1e9);
        nextCue = video.cues().ceilingEntry(atSeconds);
        tick();
    }

    void pause() {
        if (!isPaused()) {
            pausedAtNanos = System.nanoTime();
        }
    }

    void resume() {
        if (isPaused()) {
            startNanos += System.nanoTime() - pausedAtNanos;
            pausedAtNanos = -1;
        }
    }

    void seek(double seconds) {
        double s = Math.max(0, Math.min(seconds, video.durationSeconds()));
        long now = isPaused() ? pausedAtNanos : System.nanoTime();
        startNanos = now - (long) (s * 1e9);
        nextCue = video.cues().ceilingEntry(s);
        lastFrame = -1;
        if (isPaused()) {
            draw((int) (s * video.fps()));
        }
    }

    /** Called every tick by the manager. Returns false when a non-looping video has ended. */
    boolean tick() {
        if (isPaused()) {
            return true;
        }
        double pos = positionSeconds();
        int frame = (int) (pos * video.fps());
        fireCues(pos);
        if (frame >= video.frameCount()) {
            if (!loop) {
                return false;
            }
            startNanos = System.nanoTime();
            nextCue = video.cues().isEmpty() ? null : video.cues().firstEntry();
            frame = 0;
            fireCues(0);
        }
        if (frame != lastFrame) {
            draw(frame);
        }
        return true;
    }

    private void draw(int frame) {
        lastFrame = frame;
        for (PackScreen s : screens) {
            s.show(video, frame);
        }
    }

    private void fireCues(double pos) {
        while (nextCue != null && nextCue.getKey() <= pos) {
            Map.Entry<Double, List<String>> cue = nextCue;
            nextCue = video.cues().higherEntry(cue.getKey());
            manager.fire(new ScreenPlaybackEvent(ScreenPlaybackEvent.Action.CUE, screenNames(), ride.name(),
                    video.name(), cue.getKey()));
            manager.runCommands(cue.getValue(), this, cue.getKey());
        }
    }
}
