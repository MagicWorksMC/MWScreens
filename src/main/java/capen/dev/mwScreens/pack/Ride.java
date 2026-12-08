package capen.dev.mwScreens.pack;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * One ride: its ride.yml (what to build, which WorldGuard regions hand out the pack) and, once built, its
 * manifest.yml (what is actually in the published pack).
 * <p>
 * Folder layout under {@code plugins/MWscreens/rides/<ride>/}:
 * <pre>
 * ride.yml
 * frames/&lt;video&gt;/00001.png ...   (input, one file per frame at the video's fps)
 * build/&lt;ride&gt;-&lt;hash8&gt;.zip      (output, upload this to GitHub)
 * build/manifest.yml                (output, read by the plugin at runtime)
 * </pre>
 */
public final class Ride {

    /** What the plugin knows about one built video. */
    public record Video(String name, int fps, int width, int height, int frameCount, int[] changes,
                        boolean loop, TreeMap<Double, List<String>> cues) {
        public double durationSeconds() {
            return frameCount / (double) fps;
        }

        /** Index in {@link #changes} of the unique frame shown at {@code frame}. */
        public int uniqueIndex(int frame) {
            int lo = 0;
            int hi = changes.length - 1;
            while (lo < hi) {
                int mid = (lo + hi + 1) >>> 1;
                if (changes[mid] <= frame) {
                    lo = mid;
                } else {
                    hi = mid - 1;
                }
            }
            return lo;
        }

        public String itemModel(String ride) {
            return PackBuilder.NAMESPACE + ":" + ride + "/" + name;
        }
    }

    private final String name;
    private final Path dir;
    private final UUID packId;
    private String prompt;
    private String urlTemplate;
    private List<String> giveRegions = List.of();
    private List<String> keepRegions = List.of();
    private int graceSeconds;
    private ConfigurationSection videoConfig;
    // from the manifest
    private String sha1;
    private String zipName;
    private final Map<String, Video> videos = new LinkedHashMap<>();

    Ride(String name, Path dir) {
        this.name = name;
        this.dir = dir;
        this.packId = UUID.nameUUIDFromBytes(("mwscreens:ride:" + name).getBytes(StandardCharsets.UTF_8));
    }

    static Ride load(String name, Path dir, String defaultUrlTemplate, int defaultGrace) {
        Ride r = new Ride(name, dir);
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dir.resolve("ride.yml").toFile());
        r.prompt = y.getString("pack.prompt", "This ride uses video screens. Accept to see them.");
        r.urlTemplate = y.getString("pack.url", defaultUrlTemplate);
        r.giveRegions = lower(y.getStringList("regions.give"));
        r.keepRegions = lower(y.getStringList("regions.keep"));
        r.graceSeconds = y.getInt("leave-grace-seconds", defaultGrace);
        r.videoConfig = y.getConfigurationSection("videos");
        r.loadManifest();
        return r;
    }

    private void loadManifest() {
        videos.clear();
        File f = dir.resolve("build").resolve("manifest.yml").toFile();
        if (!f.isFile()) {
            sha1 = null;
            zipName = null;
            return;
        }
        YamlConfiguration m = YamlConfiguration.loadConfiguration(f);
        sha1 = m.getString("sha1");
        zipName = m.getString("file");
        ConfigurationSection vs = m.getConfigurationSection("videos");
        if (vs == null) {
            return;
        }
        for (String v : vs.getKeys(false)) {
            ConfigurationSection s = vs.getConfigurationSection(v);
            if (s == null) {
                continue;
            }
            int[] changes = s.getIntegerList("changes").stream().mapToInt(Integer::intValue).toArray();
            if (changes.length == 0) {
                continue;
            }
            ConfigurationSection vc = videoConfig == null ? null : videoConfig.getConfigurationSection(v);
            videos.put(key(v), new Video(v, s.getInt("fps"), s.getInt("width"), s.getInt("height"),
                    s.getInt("frames"), changes, vc != null && vc.getBoolean("loop", false), cues(vc)));
        }
    }

    /** cues: [{at: 12.5, run: ["say hi"]}, ...] (a list, because YAML keys with dots become nested paths). */
    private static TreeMap<Double, List<String>> cues(ConfigurationSection vc) {
        TreeMap<Double, List<String>> out = new TreeMap<>();
        if (vc == null) {
            return out;
        }
        for (Map<?, ?> m : vc.getMapList("cues")) {
            Object at = m.get("at");
            Object run = m.get("run");
            if (!(at instanceof Number) && !(at instanceof String)) {
                continue;
            }
            double t;
            try {
                t = at instanceof Number n ? n.doubleValue() : Double.parseDouble(((String) at).replace("s", ""));
            } catch (NumberFormatException e) {
                continue;
            }
            List<String> cmds = new ArrayList<>();
            if (run instanceof List<?> l) {
                l.forEach(o -> cmds.add(String.valueOf(o)));
            } else if (run != null) {
                cmds.add(String.valueOf(run));
            }
            out.merge(t, cmds, (a, b) -> {
                List<String> all = new ArrayList<>(a);
                all.addAll(b);
                return all;
            });
        }
        return out;
    }

    /** Build inputs from ride.yml. */
    List<PackBuilder.VideoSpec> buildSpecs() throws IOException {
        List<PackBuilder.VideoSpec> out = new ArrayList<>();
        if (videoConfig == null) {
            return out;
        }
        for (String v : videoConfig.getKeys(false)) {
            ConfigurationSection s = videoConfig.getConfigurationSection(v);
            if (s == null) {
                continue;
            }
            if (!v.matches("[a-z0-9_-]{1,48}")) {
                throw new IOException("Video name '" + v + "': use lowercase letters, numbers, - and _ only "
                        + "(it becomes a resource location)");
            }
            PackBuilder.Fit fit;
            try {
                fit = PackBuilder.Fit.valueOf(s.getString("fit", "fit").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IOException(v + ": fit must be fit, fill or stretch");
            }
            int fps = s.getInt("fps", 10);
            if (fps < 1 || fps > 20) {
                throw new IOException(v + ": fps must be 1-20");
            }
            out.add(new PackBuilder.VideoSpec(v, dir.resolve("frames").resolve(s.getString("frames", v)), fps,
                    s.getInt("width", 256), s.getInt("height", 144), fit, s.getDouble("dedupe", 1.5)));
        }
        return out;
    }

    void writeManifest(PackBuilder.Result result) throws IOException {
        YamlConfiguration m = new YamlConfiguration();
        m.set("sha1", result.sha1());
        m.set("file", result.zip().getFileName().toString());
        m.set("zip-bytes", result.zipBytes());
        m.set("estimated-gpu-mb", result.gpuBytes() >> 20);
        for (PackBuilder.VideoResult v : result.videos()) {
            String p = "videos." + v.name() + ".";
            m.set(p + "fps", v.fps());
            m.set(p + "width", v.width());
            m.set(p + "height", v.height());
            m.set(p + "frames", v.frameCount());
            m.set(p + "changes", v.changes());
        }
        m.save(dir.resolve("build").resolve("manifest.yml").toFile());
        loadManifest();
    }

    // ---- getters --------------------------------------------------------------------------------

    public String name() {
        return name;
    }

    public Path dir() {
        return dir;
    }

    public UUID packId() {
        return packId;
    }

    public String prompt() {
        return prompt;
    }

    public boolean isBuilt() {
        return sha1 != null && !videos.isEmpty();
    }

    public String sha1() {
        return sha1;
    }

    public byte[] sha1Bytes() {
        return sha1 == null ? null : HexFormat.of().parseHex(sha1);
    }

    /** Download URL with {ride} {hash8} {sha1} {file} filled in, or null if not built. */
    public String url() {
        if (!isBuilt() || urlTemplate == null || urlTemplate.isBlank()) {
            return null;
        }
        return urlTemplate.replace("{ride}", name).replace("{hash8}", sha1.substring(0, 8))
                .replace("{sha1}", sha1).replace("{file}", zipName);
    }

    /** GitHub release tag the default URL template expects. */
    public String releaseTag() {
        return sha1 == null ? null : name + "-" + sha1.substring(0, 8);
    }

    public List<String> giveRegions() {
        return giveRegions;
    }

    public List<String> keepRegions() {
        return keepRegions;
    }

    public int graceSeconds() {
        return graceSeconds;
    }

    public Video video(String name) {
        return videos.get(key(name));
    }

    public Map<String, Video> videos() {
        return Collections.unmodifiableMap(videos);
    }

    private static List<String> lower(List<String> in) {
        return in.stream().map(s -> s.toLowerCase(Locale.ROOT)).toList();
    }

    private static String key(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
