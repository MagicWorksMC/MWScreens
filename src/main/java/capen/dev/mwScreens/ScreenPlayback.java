package capen.dev.mwScreens;

import capen.dev.mwScreens.video.VideoFile;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.logging.Level;

/**
 * Plays one video on one screen.
 * <p>
 * Timing follows the wall clock, not the tick count, so a lagging server drops frames instead of
 * drifting out of sync with audio. Frames are read and decompressed a few frames ahead on a background
 * thread; only the "push to screen" step runs on the main thread.
 */
final class ScreenPlayback {

    private static final int PREFETCH = 4;

    private final ScreensModule module;
    private final Screen screen;
    private final String videoName;
    private final VideoFile video;
    private final boolean loop;
    private final Executor decoder;
    private final Map<Integer, CompletableFuture<byte[]>> pending = new ConcurrentHashMap<>();

    private long startNanos;
    private int lastFrame = -1;
    private BukkitTask task;
    private boolean stopped;

    ScreenPlayback(ScreensModule module, Screen screen, String videoName, VideoFile video, boolean loop, Executor decoder) {
        this.module = module;
        this.screen = screen;
        this.videoName = videoName;
        this.video = video;
        this.loop = loop;
        this.decoder = decoder;
    }

    Screen screen() {
        return screen;
    }

    String videoName() {
        return videoName;
    }

    boolean loops() {
        return loop;
    }

    /** Seconds since this loop of the video started. */
    double positionSeconds() {
        return (System.nanoTime() - startNanos) / 1e9;
    }

    VideoFile video() {
        return video;
    }

    void start() {
        startNanos = System.nanoTime();
        for (int i = 0; i < PREFETCH; i++) {
            prefetch(i);
        }
        task = Bukkit.getScheduler().runTaskTimer(module.plugin(), this::tick, 0L, 1L);
    }

    /** Stops playback and releases the file. Does not touch the screen contents. */
    void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        if (task != null) {
            task.cancel();
        }
        pending.clear();
        try {
            video.close();
        } catch (IOException ignored) {
        }
    }

    private void tick() {
        int count = video.frameCount();
        int target = (int) ((System.nanoTime() - startNanos) * video.fps() / 1_000_000_000L);
        if (target >= count) {
            if (!loop) {
                module.onPlaybackFinished(this);
                return;
            }
            startNanos = System.nanoTime();
            target = 0;
            lastFrame = -1;
        }
        if (target == lastFrame) {
            return;
        }

        CompletableFuture<byte[]> future = pending.get(target);
        if (future == null) {
            prefetch(target); // we fell behind the prefetch window; try again next tick
            return;
        }
        byte[] frame;
        try {
            frame = future.getNow(null);
        } catch (CompletionException e) {
            module.plugin().getLogger().log(Level.SEVERE, "Screen " + screen.name() + ": failed to read frame "
                    + target + " of " + videoName, e.getCause());
            module.onPlaybackFinished(this);
            return;
        }
        if (frame == null) {
            return; // still decoding; show it next tick
        }

        screen.showFrame(frame, video.width(), video.height());
        for (int i = lastFrame + 1; i <= target; i++) {
            pending.remove(i);
        }
        lastFrame = target;
        if (pending.size() > PREFETCH * 4) {
            int shown = target;
            pending.keySet().removeIf(k -> k < shown); // frames skipped across a loop boundary
        }
        for (int i = 1; i <= PREFETCH; i++) {
            int next = target + i;
            if (next >= count) {
                if (!loop) {
                    break;
                }
                next -= count;
            }
            prefetch(next);
        }
    }

    private void prefetch(int index) {
        if (stopped) {
            return;
        }
        pending.computeIfAbsent(index, i -> CompletableFuture.supplyAsync(() -> {
            try {
                return video.readFrame(i);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, decoder));
    }
}
