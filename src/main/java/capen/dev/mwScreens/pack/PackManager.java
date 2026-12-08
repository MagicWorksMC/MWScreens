package capen.dev.mwScreens.pack;

import capen.dev.mwScreens.event.RidePackStateEvent;
import capen.dev.mwScreens.event.RidePackStateEvent.State;
import capen.dev.mwScreens.event.ScreenPlaybackEvent;
import capen.dev.mwScreens.event.ScreenPlaybackEvent.Action;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Resource-pack screens: rides, their overlay packs, who has which pack loaded, pack screens and their playback.
 * <p>
 * Get it with {@code MWScreens.api().packs()}. Methods that can fail return null on success and a readable error
 * otherwise, like {@code ScreensModule#play}. Main thread only.
 */
public final class PackManager implements Listener {

    private static final Pattern RIDE_NAME = Pattern.compile("[a-z0-9_-]{1,32}");
    private static final Pattern SCREEN_NAME = Pattern.compile("[A-Za-z0-9_-]{1,48}");

    /** Per-player pack state. */
    private static final class Session {
        String ride;               // ride whose pack is sent/loaded, or null
        State state = State.NONE;
        boolean fromZone;          // added by a WorldGuard region (so leaving the regions removes it)
        int retries;
        BukkitTask pendingRemoval;
        final Set<String> declined = new HashSet<>();
        // zone checking
        String lastWorld;
        long lastBlock = Long.MIN_VALUE;
    }

    private final JavaPlugin plugin;
    private final Path ridesDir;
    private final File screensFile;
    private final Map<String, Ride> rides = new LinkedHashMap<>();
    private final Map<String, PackScreen> screens = new LinkedHashMap<>();
    private final Map<String, PackPlayback> playing = new HashMap<>();   // screen key -> playback
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final AtomicBoolean building = new AtomicBoolean();
    private final List<BukkitTask> tasks = new ArrayList<>();
    private ZoneSource zones;
    // settings
    private String urlTemplate;
    private int defaultGrace;
    private long budgetBytes;
    private int retryDelayTicks;

    public PackManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.ridesDir = plugin.getDataFolder().toPath().resolve("rides");
        this.screensFile = new File(plugin.getDataFolder(), "pack-screens.yml");
    }

    // ---- lifecycle ----------------------------------------------------------------------------------

    public void enable() {
        try {
            Files.createDirectories(ridesDir);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not create " + ridesDir, e);
        }
        reload();
        loadScreens();
        if (Bukkit.getPluginManager().isPluginEnabled("WorldGuard")) {
            try {
                zones = new WorldGuardZones();
                plugin.getLogger().info("Ride packs: using WorldGuard regions");
            } catch (Throwable t) {
                plugin.getLogger().log(Level.WARNING, "WorldGuard found but could not be used; ride regions are off", t);
            }
        } else {
            plugin.getLogger().info("Ride packs: WorldGuard not found, so regions are off (commands and API still work)");
        }
        Bukkit.getPluginManager().registerEvents(this, plugin);
        tasks.add(Bukkit.getScheduler().runTaskTimer(plugin, this::tickPlayback, 1L, 1L));
        tasks.add(Bukkit.getScheduler().runTaskTimer(plugin, this::tickSpawn, 20L, 20L));
        if (zones != null) {
            tasks.add(Bukkit.getScheduler().runTaskTimer(plugin, this::tickZones, 10L, 10L));
        }
        plugin.getLogger().info("Ride packs: " + rides.size() + " ride(s), " + screens.size() + " pack screen(s)");
    }

    public void disable() {
        tasks.forEach(BukkitTask::cancel);
        tasks.clear();
        HandlerList.unregisterAll(this);
        playing.clear();
        for (PackScreen s : screens.values()) {
            s.despawn();
        }
        // Take ride packs off so a /reload doesn't leave guests holding one we no longer track.
        for (Map.Entry<UUID, Session> e : sessions.entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            Ride r = e.getValue().ride == null ? null : rides.get(e.getValue().ride);
            if (p != null && r != null) {
                p.removeResourcePack(r.packId());
            }
        }
        sessions.clear();
    }

    /** Re-reads config.yml's ride-packs section and every rides/&lt;ride&gt;/ride.yml + manifest. */
    public void reload() {
        ConfigurationSection c = plugin.getConfig().getConfigurationSection("ride-packs");
        if (c == null) {
            c = new YamlConfiguration();
        }
        urlTemplate = c.getString("url", "");
        defaultGrace = c.getInt("leave-grace-seconds", 20);
        budgetBytes = c.getLong("budget-mb", 150) << 20;
        retryDelayTicks = c.getInt("retry-delay-seconds", 5) * 20;

        rides.clear();
        if (!Files.isDirectory(ridesDir)) {
            return;
        }
        try (Stream<Path> s = Files.list(ridesDir)) {
            for (Path dir : (Iterable<Path>) s.sorted()::iterator) {
                String name = dir.getFileName().toString();
                if (!Files.isDirectory(dir) || !Files.isRegularFile(dir.resolve("ride.yml"))) {
                    continue;
                }
                if (!RIDE_NAME.matcher(name).matches()) {
                    plugin.getLogger().warning("Skipping rides/" + name + ": ride folder names must be lowercase "
                            + "letters, numbers, - and _");
                    continue;
                }
                rides.put(name, Ride.load(name, dir, urlTemplate, defaultGrace));
            }
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not list " + ridesDir, e);
        }
    }

    // ---- rides & packs (public API) -----------------------------------------------------------------

    public Collection<Ride> rides() {
        return Collections.unmodifiableCollection(rides.values());
    }

    public Ride ride(String name) {
        return name == null ? null : rides.get(name.toLowerCase(Locale.ROOT));
    }

    /**
     * Sends a ride's pack to a player (on top of MWMain). Does nothing if they already have it or declined it
     * this session. Removes any other ride pack they have first.
     */
    public String enterRide(Player player, String rideName) {
        return enterRide(player, rideName, false);
    }

    /** Takes the player's ride pack off after the ride's grace period (cancelled if they re-enter). */
    public void leaveRide(Player player) {
        Session s = sessions.get(player.getUniqueId());
        if (s != null && s.ride != null) {
            scheduleRemoval(player, s);
        }
    }

    /** Takes the player's ride pack off right now. */
    public void resetPack(Player player) {
        Session s = sessions.get(player.getUniqueId());
        if (s != null) {
            removeNow(player, s);
        }
    }

    /** The player's ride pack state for a ride (NONE if they have a different ride's pack or none). */
    public State packState(Player player, String rideName) {
        Session s = sessions.get(player.getUniqueId());
        if (s == null || rideName == null) {
            return State.NONE;
        }
        if (s.declined.contains(rideName.toLowerCase(Locale.ROOT)) && !rideName.equalsIgnoreCase(s.ride)) {
            return State.DECLINED;
        }
        return rideName.equalsIgnoreCase(s.ride) ? s.state : State.NONE;
    }

    /** The ride whose pack the player has (sent or loaded), or null. */
    public String currentRide(Player player) {
        Session s = sessions.get(player.getUniqueId());
        return s == null ? null : s.ride;
    }

    public List<Player> playersWithLoadedPack(String rideName) {
        List<Player> out = new ArrayList<>();
        for (Map.Entry<UUID, Session> e : sessions.entrySet()) {
            Session s = e.getValue();
            if (s.state == State.LOADED && rideName.equals(s.ride)) {
                Player p = Bukkit.getPlayer(e.getKey());
                if (p != null) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    private String enterRide(Player player, String rideName, boolean fromZone) {
        Ride ride = ride(rideName);
        if (ride == null) {
            return "Unknown ride '" + rideName + "'";
        }
        String url = ride.url();
        if (url == null) {
            return ride.isBuilt() ? "Ride " + ride.name() + " has no pack URL. Set ride-packs.url in config.yml"
                    : "Ride " + ride.name() + " isn't built yet. Run /screen pack build " + ride.name();
        }
        Session s = sessions.computeIfAbsent(player.getUniqueId(), k -> new Session());
        if (ride.name().equals(s.ride)) {
            cancelRemoval(s);
            s.fromZone &= fromZone;
            if (s.state == State.PENDING || s.state == State.LOADED) {
                return null;
            }
        }
        if (s.declined.contains(ride.name())) {
            return player.getName() + " declined the " + ride.name() + " pack this session";
        }
        if (s.ride != null && !s.ride.equals(ride.name())) {
            removeNow(player, s);
        }
        s.ride = ride.name();
        s.fromZone = fromZone;
        s.retries = 0;
        send(player, ride, s);
        return null;
    }

    private void send(Player player, Ride ride, Session s) {
        setState(player, s, State.PENDING);
        player.addResourcePack(ride.packId(), ride.url(), ride.sha1Bytes(), ride.prompt(), false);
    }

    private void scheduleRemoval(Player player, Session s) {
        if (s.pendingRemoval != null) {
            return;
        }
        Ride ride = rides.get(s.ride);
        int ticks = Math.max(0, (ride == null ? defaultGrace : ride.graceSeconds()) * 20);
        UUID id = player.getUniqueId();
        s.pendingRemoval = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            s.pendingRemoval = null;
            Player p = Bukkit.getPlayer(id);
            if (p != null && sessions.get(id) == s) {
                removeNow(p, s);
            }
        }, ticks);
    }

    private static void cancelRemoval(Session s) {
        if (s.pendingRemoval != null) {
            s.pendingRemoval.cancel();
            s.pendingRemoval = null;
        }
    }

    private void removeNow(Player player, Session s) {
        cancelRemoval(s);
        if (s.ride == null) {
            return;
        }
        Ride ride = rides.get(s.ride);
        if (ride != null) {
            hideRideScreens(player, ride.name());
            player.removeResourcePack(ride.packId());
        }
        String old = s.ride;
        s.ride = null;
        s.fromZone = false;
        s.state = State.NONE;
        fire(new RidePackStateEvent(player, old, State.NONE));
    }

    private void setState(Player player, Session s, State state) {
        if (s.state == state) {
            return;
        }
        State before = s.state;
        s.state = state;
        if (state == State.LOADED) {
            for (PackScreen screen : screens.values()) {
                if (screen.ride().equals(s.ride)) {
                    screen.showTo(player);
                }
            }
        } else if (before == State.LOADED) {
            hideRideScreens(player, s.ride);
        }
        fire(new RidePackStateEvent(player, s.ride, state));
    }

    private void hideRideScreens(Player player, String ride) {
        for (PackScreen screen : screens.values()) {
            if (screen.ride().equals(ride)) {
                screen.hideFrom(player);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPackStatus(PlayerResourcePackStatusEvent e) {
        Player p = e.getPlayer();
        Session s = sessions.get(p.getUniqueId());
        if (s == null || s.ride == null) {
            return;
        }
        Ride ride = rides.get(s.ride);
        if (ride == null || !ride.packId().equals(e.getID())) {
            return; // MWMain or another plugin's pack
        }
        switch (e.getStatus()) {
            case SUCCESSFULLY_LOADED -> setState(p, s, State.LOADED);
            case DECLINED -> {
                s.declined.add(ride.name());
                setState(p, s, State.DECLINED);
            }
            case FAILED_DOWNLOAD, INVALID_URL, FAILED_RELOAD -> {
                if (s.retries++ < 1) {
                    plugin.getLogger().info(p.getName() + ": " + ride.name() + " pack " + e.getStatus()
                            + ", retrying in " + retryDelayTicks / 20 + "s");
                    UUID id = p.getUniqueId();
                    String rideName = ride.name();
                    Bukkit.getScheduler().runTaskLater(plugin, () -> {
                        Player again = Bukkit.getPlayer(id);
                        if (again != null && sessions.get(id) == s && rideName.equals(s.ride)
                                && s.state == State.PENDING) {
                            again.addResourcePack(ride.packId(), ride.url(), ride.sha1Bytes(), ride.prompt(), false);
                        }
                    }, retryDelayTicks);
                } else {
                    plugin.getLogger().warning(p.getName() + ": " + ride.name() + " pack failed (" + e.getStatus()
                            + "). Check that " + ride.url() + " downloads and matches sha1 " + ride.sha1());
                    setState(p, s, State.FAILED);
                }
            }
            case DISCARDED -> {
                // the client dropped it (e.g. replaced); treat as gone
                hideRideScreens(p, ride.name());
                s.ride = null;
                s.state = State.NONE;
                fire(new RidePackStateEvent(p, ride.name(), State.NONE));
            }
            default -> {
                // ACCEPTED, DOWNLOADED: still pending
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        // The client drops server packs on disconnect, so there is nothing to remove.
        Session s = sessions.remove(e.getPlayer().getUniqueId());
        if (s != null) {
            cancelRemoval(s);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        sessions.remove(e.getPlayer().getUniqueId()); // fresh start; regions re-send if they're in a ride area
    }

    // ---- WorldGuard regions ---------------------------------------------------------------------------

    private void tickZones() {
        if (rides.isEmpty()) {
            return;
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            Location loc = p.getLocation();
            Session s = sessions.get(p.getUniqueId());
            long block = ((long) loc.getBlockX() & 0x3FFFFFF) << 38 | ((long) loc.getBlockZ() & 0x3FFFFFF) << 12
                    | (loc.getBlockY() & 0xFFF);
            String world = loc.getWorld() == null ? "" : loc.getWorld().getName();
            if (s != null && s.lastBlock == block && world.equals(s.lastWorld)) {
                continue; // hasn't moved a block since last check
            }
            Set<String> here = zones.regionsAt(loc);
            Ride give = null;
            for (Ride r : rides.values()) {
                if (intersects(r.giveRegions(), here)) {
                    give = r;
                    break;
                }
            }
            if (give != null) {
                Session cur = sessions.get(p.getUniqueId());
                boolean declined = cur != null && cur.declined.contains(give.name());
                boolean failed = cur != null && give.name().equals(cur.ride) && cur.state == State.FAILED;
                if (!declined && !failed && give.url() != null) {
                    boolean zoneOwned = cur == null || !give.name().equals(cur.ride) || cur.fromZone;
                    enterRide(p, give.name(), zoneOwned);
                }
            } else if (s != null && s.ride != null && s.fromZone) {
                Ride cur = rides.get(s.ride);
                if (cur == null || (!intersects(cur.giveRegions(), here) && !intersects(cur.keepRegions(), here))) {
                    scheduleRemoval(p, s);
                } else {
                    cancelRemoval(s);
                }
            }
            Session after = sessions.get(p.getUniqueId());
            if (after == null) {
                after = new Session();
                sessions.put(p.getUniqueId(), after);
            }
            after.lastBlock = block;
            after.lastWorld = world;
        }
    }

    private static boolean intersects(List<String> regions, Set<String> here) {
        for (String r : regions) {
            if (here.contains(r)) {
                return true;
            }
        }
        return false;
    }

    // ---- building -----------------------------------------------------------------------------------

    /** Builds a ride's pack in the background. Messages go to {@code feedback} on the main thread. */
    public String build(String rideName, boolean force, CommandSender feedback) {
        Ride ride = ride(rideName);
        if (ride == null) {
            return "Unknown ride '" + rideName + "'. Make plugins/" + plugin.getName() + "/rides/<ride>/ride.yml first";
        }
        List<PackBuilder.VideoSpec> specs;
        try {
            specs = ride.buildSpecs();
        } catch (IOException e) {
            return e.getMessage();
        }
        if (!building.compareAndSet(false, true)) {
            return "A pack build is already running";
        }
        Consumer<String> tell = m -> Bukkit.getScheduler().runTask(plugin, () -> feedback.sendMessage(prefix() + m));
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            long start = System.currentTimeMillis();
            try {
                PackBuilder.Result r = PackBuilder.build(ride.name(), specs, ride.dir().resolve("build"),
                        budgetBytes, force, m -> tell.accept("Building " + ride.name() + ": " + m));
                Bukkit.getScheduler().runTask(plugin, () -> {
                    try {
                        ride.writeManifest(r);
                    } catch (IOException e) {
                        feedback.sendMessage(prefix() + "Built, but could not write manifest.yml: " + e.getMessage());
                        return;
                    }
                    long secs = (System.currentTimeMillis() - start) / 1000;
                    feedback.sendMessage(prefix() + "Built " + r.zip().getFileName() + " in " + secs + "s: "
                            + (r.zipBytes() >> 10) + " KB, about " + (r.gpuBytes() >> 20) + " MB of client GPU memory.");
                    for (PackBuilder.VideoResult v : r.videos()) {
                        feedback.sendMessage(prefix() + "  " + v.name() + ": " + v.frameCount() + " frames, "
                                + v.uniqueFrames() + " unique, " + v.width() + "x" + v.height() + " @ " + v.fps() + " fps");
                    }
                    if (r.atlasPixels() > PackBuilder.ATLAS_WARN_PIXELS) {
                        feedback.sendMessage(prefix() + "Warning: that is a lot of texture for the block atlas. "
                                + "Older GPUs may fail to load it.");
                    }
                    feedback.sendMessage(prefix() + "Upload it to a GitHub release tagged " + ride.releaseTag()
                            + ", then guests get it from: " + ride.url());
                });
            } catch (Exception e) {
                if (!(e instanceof PackBuilder.BudgetExceededException)) {
                    plugin.getLogger().log(Level.WARNING, "Pack build for " + ride.name() + " failed", e);
                }
                tell.accept("Build of " + ride.name() + " failed: " + e.getMessage());
            } finally {
                building.set(false);
            }
        });
        return null;
    }

    // ---- pack screens (public API) ------------------------------------------------------------------

    public Collection<PackScreen> screens() {
        return Collections.unmodifiableCollection(screens.values());
    }

    public PackScreen screen(String name) {
        return name == null ? null : screens.get(key(name));
    }

    public String createScreen(String name, String rideName, PackScreen.Pose pose) {
        if (!SCREEN_NAME.matcher(name).matches()) {
            return "Names may only use letters, numbers, - and _";
        }
        if (screens.containsKey(key(name))) {
            return "A pack screen called '" + name + "' already exists";
        }
        Ride ride = ride(rideName);
        if (ride == null) {
            return "Unknown ride '" + rideName + "'";
        }
        if (pose.width() <= 0 || pose.height() <= 0 || pose.width() > 64 || pose.height() > 64) {
            return "Width and height must be between 0 and 64 blocks";
        }
        PackScreen s = new PackScreen(this, name, ride.name(), pose, 1.0f);
        screens.put(key(name), s);
        s.ensureSpawned();
        saveScreens();
        return null;
    }

    public boolean removeScreen(String name) {
        PackScreen s = screens.remove(key(name));
        if (s == null) {
            return false;
        }
        stop(name);
        s.despawn();
        saveScreens();
        return true;
    }

    /** Moves, turns and/or resizes a screen. {@code ticks} &gt; 0 animates it on the client (max 59). */
    public String setPose(String name, PackScreen.Pose pose, int ticks) {
        PackScreen s = screen(name);
        if (s == null) {
            return "Unknown pack screen '" + name + "'";
        }
        if (pose.width() <= 0 || pose.height() <= 0 || pose.width() > 64 || pose.height() > 64) {
            return "Width and height must be between 0 and 64 blocks";
        }
        s.setPose(pose, ticks);
        saveScreens();
        return null;
    }

    public String setViewRange(String name, float multiplier) {
        PackScreen s = screen(name);
        if (s == null) {
            return "Unknown pack screen '" + name + "'";
        }
        s.setViewRange(multiplier);
        saveScreens();
        return null;
    }

    /** Hides a screen's picture without stopping its playback (and shows it again). */
    public String setHidden(String name, boolean hidden) {
        PackScreen s = screen(name);
        if (s == null) {
            return "Unknown pack screen '" + name + "'";
        }
        s.setHidden(hidden);
        return null;
    }

    // ---- playback (public API) ----------------------------------------------------------------------

    /**
     * Plays a video on one or more screens of the same ride, frame-locked together.
     *
     * @param atSeconds where to start in the video
     */
    public String play(Collection<String> screenNames, String videoName, boolean loop, double atSeconds) {
        if (screenNames.isEmpty()) {
            return "No screens given";
        }
        List<PackScreen> list = new ArrayList<>();
        Ride ride = null;
        for (String n : new LinkedHashSet<>(screenNames)) {
            PackScreen s = screen(n);
            if (s == null) {
                return "Unknown pack screen '" + n + "'";
            }
            Ride r = rides.get(s.ride());
            if (r == null) {
                return "Screen " + n + " belongs to ride '" + s.ride() + "', which isn't loaded";
            }
            if (ride != null && ride != r) {
                return "All screens in one playback must belong to the same ride";
            }
            ride = r;
            list.add(s);
        }
        Ride.Video video = ride.video(videoName);
        if (video == null) {
            return "Ride " + ride.name() + " has no built video '" + videoName + "'" + (ride.isBuilt() ? ""
                    : ". Run /screen pack build " + ride.name());
        }
        for (PackScreen s : list) {
            stopPlayback(s.name(), false);
        }
        PackPlayback pb = new PackPlayback(this, ride, video, list, loop || video.loop());
        for (PackScreen s : list) {
            playing.put(key(s.name()), pb);
        }
        pb.start(Math.max(0, atSeconds));
        fire(new ScreenPlaybackEvent(Action.START, pb.screenNames(), ride.name(), video.name(), atSeconds));
        runHooks(pb, "on-start", atSeconds);
        return null;
    }

    public String play(String screenName, String videoName, boolean loop) {
        return play(List.of(screenName), videoName, loop, 0);
    }

    /** Shows one frame of a video (a still) and stops whatever was playing on that screen. */
    public String showFrame(String screenName, String videoName, int frame) {
        PackScreen s = screen(screenName);
        if (s == null) {
            return "Unknown pack screen '" + screenName + "'";
        }
        Ride ride = rides.get(s.ride());
        Ride.Video video = ride == null ? null : ride.video(videoName);
        if (video == null) {
            return "Unknown video '" + videoName + "' for ride " + s.ride();
        }
        stopPlayback(screenName, true);
        s.show(video, Math.max(0, Math.min(frame, video.frameCount() - 1)));
        return null;
    }

    public boolean stop(String screenName) {
        PackScreen s = screen(screenName);
        if (s == null) {
            return false;
        }
        stopPlayback(screenName, true);
        s.blank();
        return true;
    }

    public String pause(String screenName) {
        PackPlayback pb = playing.get(key(screenName));
        if (pb == null) {
            return "Nothing is playing on " + screenName;
        }
        if (!pb.isPaused()) {
            pb.pause();
            fire(new ScreenPlaybackEvent(Action.PAUSE, pb.screenNames(), pb.ride().name(), pb.video().name(), pb.positionSeconds()));
            runHooks(pb, "on-pause", pb.positionSeconds());
        }
        return null;
    }

    public String resume(String screenName) {
        PackPlayback pb = playing.get(key(screenName));
        if (pb == null) {
            return "Nothing is playing on " + screenName;
        }
        if (pb.isPaused()) {
            pb.resume();
            fire(new ScreenPlaybackEvent(Action.RESUME, pb.screenNames(), pb.ride().name(), pb.video().name(), pb.positionSeconds()));
            runHooks(pb, "on-resume", pb.positionSeconds());
        }
        return null;
    }

    public String seek(String screenName, double seconds) {
        PackPlayback pb = playing.get(key(screenName));
        if (pb == null) {
            return "Nothing is playing on " + screenName;
        }
        pb.seek(seconds);
        fire(new ScreenPlaybackEvent(Action.SEEK, pb.screenNames(), pb.ride().name(), pb.video().name(), pb.positionSeconds()));
        runHooks(pb, "on-seek", pb.positionSeconds());
        return null;
    }

    public PackPlayback playback(String screenName) {
        return playing.get(key(screenName));
    }

    public boolean isPlaying(String screenName) {
        return playing.containsKey(key(screenName));
    }

    private void stopPlayback(String screenName, boolean hooks) {
        PackPlayback pb = playing.get(key(screenName));
        if (pb == null) {
            return;
        }
        for (PackScreen s : pb.screens()) {
            playing.remove(key(s.name()));
        }
        if (hooks) {
            fire(new ScreenPlaybackEvent(Action.STOP, pb.screenNames(), pb.ride().name(), pb.video().name(), pb.positionSeconds()));
            runHooks(pb, "on-stop", pb.positionSeconds());
        }
    }

    private void tickPlayback() {
        if (playing.isEmpty()) {
            return;
        }
        for (PackPlayback pb : new LinkedHashSet<>(playing.values())) {
            if (!pb.tick()) {
                for (PackScreen s : pb.screens()) {
                    playing.remove(key(s.name()));
                    if (!holdLastFrame(pb)) {
                        s.blank();
                    }
                }
                fire(new ScreenPlaybackEvent(Action.FINISH, pb.screenNames(), pb.ride().name(), pb.video().name(),
                        pb.video().durationSeconds()));
                runHooks(pb, "on-stop", pb.video().durationSeconds());
            }
        }
    }

    private boolean holdLastFrame(PackPlayback pb) {
        YamlConfiguration y = rideYaml(pb.ride());
        return y.getBoolean("videos." + pb.video().name() + ".hold-last-frame", false);
    }

    private void tickSpawn() {
        for (PackScreen s : screens.values()) {
            s.ensureSpawned();
        }
    }

    // ---- hooks & helpers ----------------------------------------------------------------------------

    private final Map<String, YamlConfiguration> rideYamlCache = new HashMap<>();

    private YamlConfiguration rideYaml(Ride ride) {
        return rideYamlCache.computeIfAbsent(ride.name(),
                k -> YamlConfiguration.loadConfiguration(ride.dir().resolve("ride.yml").toFile()));
    }

    /** Clears cached ride.yml copies used for hooks. Called by /screen pack reload. */
    public void reloadAll() {
        rideYamlCache.clear();
        reload();
    }

    private void runHooks(PackPlayback pb, String event, double seconds) {
        runCommands(rideYaml(pb.ride()).getStringList("videos." + pb.video().name() + "." + event), pb, seconds);
    }

    void runCommands(List<String> commands, PackPlayback pb, double seconds) {
        if (commands.isEmpty()) {
            return;
        }
        PackScreen first = pb.screens().get(0);
        PackScreen.Pose p = first.pose();
        for (String cmd : commands) {
            String line = cmd
                    .replace("{screen}", first.name())
                    .replace("{screens}", String.join(",", pb.screenNames()))
                    .replace("{ride}", pb.ride().name())
                    .replace("{video}", pb.video().name())
                    .replace("{world}", p.world())
                    .replace("{x}", String.valueOf((int) Math.floor(p.x())))
                    .replace("{y}", String.valueOf((int) Math.floor(p.y())))
                    .replace("{z}", String.valueOf((int) Math.floor(p.z())))
                    .replace("{time}", String.format(Locale.ROOT, "%.2f", seconds))
                    .replace("{time_ms}", String.valueOf(Math.round(seconds * 1000)));
            if (line.startsWith("/")) {
                line = line.substring(1);
            }
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), line);
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Screen hook failed: " + line, e);
            }
        }
    }

    void fire(Event e) {
        Bukkit.getPluginManager().callEvent(e);
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    private String prefix() {
        return org.bukkit.ChatColor.DARK_AQUA + "[Screens] " + org.bukkit.ChatColor.WHITE;
    }

    private void loadScreens() {
        screens.clear();
        if (!screensFile.exists()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(screensFile);
        for (String name : yaml.getKeys(false)) {
            ConfigurationSection s = yaml.getConfigurationSection(name);
            if (s == null) {
                continue;
            }
            try {
                screens.put(key(name), PackScreen.load(this, name, s));
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Could not load pack screen " + name, e);
            }
        }
    }

    private void saveScreens() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (PackScreen s : screens.values()) {
            s.save(yaml.createSection(s.name()));
        }
        try {
            yaml.save(screensFile);
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not save pack-screens.yml", e);
        }
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
