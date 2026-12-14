package capen.dev.mwScreens;

import capen.dev.mwScreens.pack.PackManager;
import capen.dev.mwScreens.video.TestPattern;
import capen.dev.mwScreens.video.VideoConverter;
import capen.dev.mwScreens.video.VideoFile;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * In-game video screens without a resource pack.
 * <p>
 * Other plugins (ride code) get this through {@link MWScreens#api()} and should use {@link #play},
 * {@link #stop} and {@link #isPlaying}.
 */
public final class ScreensModule {

    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9_-]{1,48}");

    private final JavaPlugin plugin;
    private final Map<String, Screen> screens = new LinkedHashMap<>();
    private final Map<String, ScreenPlayback> playing = new HashMap<>();
    private final AtomicBoolean converting = new AtomicBoolean();
    private final ExecutorService decoder = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "DHS-Screens-Decoder");
        t.setDaemon(true);
        return t;
    });
    private final File screensFile;
    private final Path videosDir;
    private Settings settings;
    private final PackManager packs;
    private final ScreenCommand commandHandler;

    /**
     * Runs a /screen subcommand from another command (e.g. "/dhsride screen ..."). Checks the
     * {@code mwscreens.use} permission itself, since the caller's command may not require it.
     */
    public boolean handleCommand(CommandSender sender, org.bukkit.command.Command command, String label, String[] args) {
        if (!sender.hasPermission("mwscreens.use")) {
            sender.sendMessage(ScreenCommand.PREFIX + "You need the mwscreens.use permission.");
            return true;
        }
        return commandHandler.onCommand(sender, command, label, args);
    }

    public ScreensModule(JavaPlugin plugin) {
        this.plugin = plugin;
        this.screensFile = new File(plugin.getDataFolder(), "screens.yml");
        this.videosDir = plugin.getDataFolder().toPath().resolve("videos");
        this.packs = new PackManager(plugin);
        this.commandHandler = new ScreenCommand(this);
    }

    /** Resource-pack ride screens: ride packs, pack screens and their playback. */
    public PackManager packs() {
        return packs;
    }

    public void enable() {
        try {
            Files.createDirectories(videosDir);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not create " + videosDir, e);
        }
        reloadSettings();
        loadScreens();
        packs.enable();

        PluginCommand command = plugin.getCommand("screen");
        if (command != null) {
            command.setExecutor(commandHandler);
            command.setTabCompleter(commandHandler);
        } else {
            plugin.getLogger().warning("'screen' command missing from plugin.yml");
        }
        plugin.getLogger().info("Screens: loaded " + screens.size() + " screen(s)");
    }

    public void disable() {
        packs.disable();
        for (ScreenPlayback pb : new ArrayList<>(playing.values())) {
            pb.stop();
        }
        playing.clear();
        decoder.shutdownNow();
    }

    // ---- public API (for ride code) -----------------------------------------------------------------

    /**
     * Starts a video on a screen, replacing whatever it was playing.
     *
     * @return null on success, otherwise a human-readable error
     */
    public String play(String screenName, String videoName, boolean loop) {
        if (screenName.contains(",") || packs.screen(screenName) != null) {
            return packs.play(List.of(screenName.split(",")), videoName, loop, 0);
        }
        Screen screen = screens.get(key(screenName));
        if (screen == null) {
            return "Unknown screen '" + screenName + "'";
        }
        if (!SAFE_NAME.matcher(videoName).matches()) {
            return "Invalid video name";
        }
        Path file = videoFile(videoName);
        if (!Files.isRegularFile(file)) {
            return "Unknown video '" + videoName + "'. Convert it first with /screen convert";
        }
        VideoFile video;
        try {
            video = VideoFile.open(file);
        } catch (IOException e) {
            return "Could not open " + videoName + ": " + e.getMessage();
        }
        if (video.frameCount() == 0) {
            closeQuietly(video);
            return "Video '" + videoName + "' has no frames";
        }
        stopPlayback(screen, false);
        ScreenPlayback pb = new ScreenPlayback(this, screen, videoName, video, loop, decoder);
        playing.put(key(screenName), pb);
        runHooks(videoName, "on-start", screen);
        pb.start();
        return null;
    }

    /** Stops a screen and blanks it. Returns false if the screen doesn't exist. */
    public boolean stop(String screenName) {
        if (packs.screen(screenName) != null) {
            return packs.stop(screenName);
        }
        Screen screen = screens.get(key(screenName));
        if (screen == null) {
            return false;
        }
        stopPlayback(screen, true);
        screen.clear();
        return true;
    }

    public boolean isPlaying(String screenName) {
        return playing.containsKey(key(screenName)) || packs.isPlaying(screenName);
    }

    // ---- operations used by the command ------------------------------------------------------------

    JavaPlugin plugin() {
        return plugin;
    }

    Settings settings() {
        return settings;
    }

    Collection<Screen> screens() {
        return Collections.unmodifiableCollection(screens.values());
    }

    Screen screen(String name) {
        return screens.get(key(name));
    }

    ScreenPlayback playback(String screenName) {
        return playing.get(key(screenName));
    }

    boolean isValidName(String name) {
        return SAFE_NAME.matcher(name).matches();
    }

    String addScreen(CommandSender sender, String name, Screen.Placement placement) {
        if (!isValidName(name)) {
            return "Names may only use letters, numbers, - and _";
        }
        if (screens.containsKey(key(name)) || packs.screen(name) != null) {
            return "A screen called '" + name + "' already exists";
        }
        Screen screen = new MapScreen(this, name, placement);
        if (!screen.build(sender)) {
            return "Screen not created";
        }
        screens.put(key(name), screen);
        saveScreens();
        showTest(screen);
        return null;
    }

    boolean removeScreen(String name) {
        Screen screen = screens.remove(key(name));
        if (screen == null) {
            return false;
        }
        stopPlayback(screen, true);
        screen.destroy();
        saveScreens();
        return true;
    }

    void showTest(Screen screen) {
        stopPlayback(screen, true);
        int w = screen.pixelWidth();
        int h = screen.pixelHeight();
        screen.showFrame(TestPattern.generate(w, h, screen.placement().width(), screen.placement().height()), w, h);
    }

    List<String> videoNames() {
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(videosDir)) {
            s.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(VideoFile.EXTENSION))
                    .map(n -> n.substring(0, n.length() - VideoFile.EXTENSION.length()))
                    .sorted()
                    .forEach(out::add);
        } catch (IOException ignored) {
        }
        return out;
    }

    List<String> frameFolders() {
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(videosDir)) {
            s.filter(Files::isDirectory).map(p -> p.getFileName().toString()).sorted().forEach(out::add);
        } catch (IOException ignored) {
        }
        return out;
    }

    Path videoFile(String videoName) {
        return videosDir.resolve(videoName + VideoFile.EXTENSION);
    }

    Path videosDir() {
        return videosDir;
    }

    /** Starts an async conversion. Returns null if started, otherwise an error. */
    String convert(CommandSender sender, String folder, int fps, int width, int height, VideoConverter.Dither dither) {
        if (!isValidName(folder)) {
            return "Invalid folder name";
        }
        Path dir = videosDir.resolve(folder);
        if (!Files.isDirectory(dir)) {
            return "Put your frames in plugins/" + plugin.getName() + "/videos/" + folder + "/ first";
        }
        if (!converting.compareAndSet(false, true)) {
            return "A conversion is already running";
        }
        Path out = videoFile(folder);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            long start = System.currentTimeMillis();
            try {
                int frames = VideoConverter.convert(dir, out, fps, width, height, dither,
                        pct -> tell(sender, "Converting " + folder + ": " + pct + "%"));
                long secs = (System.currentTimeMillis() - start) / 1000;
                long kb = Files.size(out) / 1024;
                tell(sender, "Converted " + folder + ": " + frames + " frames in " + secs + "s (" + kb + " KB). "
                        + "Play it with /screen play <screen> " + folder);
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "Conversion of " + folder + " failed", e);
                tell(sender, "Conversion of " + folder + " failed: " + e.getMessage());
            } finally {
                converting.set(false);
            }
        });
        return null;
    }

    void reloadSettings() {
        plugin.reloadConfig();
        settings = new Settings(plugin.getConfig());
        packs.reloadAll();
    }

    void onPlaybackFinished(ScreenPlayback pb) {
        String k = key(pb.screen().name());
        if (playing.get(k) == pb) {
            playing.remove(k);
        }
        pb.stop();
        runHooks(pb.videoName(), "on-stop", pb.screen());
        if (settings.clearOnStop) {
            pb.screen().clear();
        }
    }

    // ---- internals ---------------------------------------------------------------------------------

    private void stopPlayback(Screen screen, boolean runStopHooks) {
        ScreenPlayback pb = playing.remove(key(screen.name()));
        if (pb != null) {
            pb.stop();
            if (runStopHooks) {
                runHooks(pb.videoName(), "on-stop", screen);
            }
        }
    }

    private void runHooks(String video, String event, Screen screen) {
        List<String> commands = settings.hooks(video, event);
        if (commands.isEmpty()) {
            return;
        }
        Location c = screen.center();
        for (String cmd : commands) {
            String line = cmd
                    .replace("{screen}", screen.name())
                    .replace("{video}", video)
                    .replace("{world}", screen.placement().world())
                    .replace("{x}", String.valueOf(c.getBlockX()))
                    .replace("{y}", String.valueOf(c.getBlockY()))
                    .replace("{z}", String.valueOf(c.getBlockZ()));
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

    private void loadScreens() {
        screens.clear();
        if (!screensFile.exists()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(screensFile);
        List<String> dropped = new ArrayList<>();
        for (String name : yaml.getKeys(false)) {
            ConfigurationSection s = yaml.getConfigurationSection(name);
            if (s == null) {
                continue;
            }
            if ("text".equals(s.getString("type"))) {
                // The experimental text-display backend was removed. Its entities were never saved with the
                // world, so dropping the entry from screens.yml is all the cleanup it needs.
                dropped.add(name);
                continue;
            }
            try {
                screens.put(key(name), Screen.load(this, name, s));
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Could not load screen " + name, e);
            }
        }
        if (!dropped.isEmpty()) {
            plugin.getLogger().info("Removed text screen(s) " + dropped + " from screens.yml: text screens are no "
                    + "longer supported. Recreate them as map screens with /screen create.");
            saveScreens();
        }
    }

    private void saveScreens() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (Screen s : screens.values()) {
            s.save(yaml.createSection(s.name()));
        }
        try {
            yaml.save(screensFile);
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not save screens.yml", e);
        }
    }

    private void tell(CommandSender sender, String message) {
        if (!plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> sender.sendMessage(ScreenCommand.PREFIX + message));
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static void closeQuietly(VideoFile v) {
        try {
            v.close();
        } catch (IOException ignored) {
        }
    }

    /** Values from config.yml. */
    static final class Settings {
        final double viewDistance;
        final boolean clearOnStop;
        private final ConfigurationSection videos;

        Settings(ConfigurationSection s) {
            if (s == null) {
                s = new YamlConfiguration();
            }
            viewDistance = s.getDouble("view-distance", 64);
            clearOnStop = s.getBoolean("clear-on-stop", true);
            videos = s.getConfigurationSection("videos");
        }

        List<String> hooks(String video, String event) {
            if (videos == null) {
                return List.of();
            }
            return videos.getStringList(video + "." + event);
        }
    }
}
