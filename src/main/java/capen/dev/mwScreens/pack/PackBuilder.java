package capen.dev.mwScreens.pack;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Turns frame folders into a ride overlay resource pack (format 46, Minecraft 1.21.4).
 * <p>
 * Layout of the generated pack, for ride {@code tot} and video {@code preshow}:
 * <pre>
 * pack.mcmeta
 * assets/mwscreens/textures/item/tot/preshow/00000.png   one per UNIQUE frame (block atlas)
 * assets/mwscreens/models/screen/tot/preshow/00000.json  flat plane using that texture
 * assets/mwscreens/items/tot/preshow.json                range_dispatch on custom_model_data float 0
 * </pre>
 * The server sets custom_model_data float 0 to the frame number; range_dispatch picks the last unique frame
 * at or before it, so repeated frames cost nothing in the pack or in client memory.
 * <p>
 * No Bukkit classes here, so this can also run outside the server (CI, tests).
 */
public final class PackBuilder {

    public static final int PACK_FORMAT = 46;
    public static final String NAMESPACE = "mwscreens";
    /** Rough upper bound of what's safe to add to the block atlas next to MWMain (8192 x 8192). */
    public static final long ATLAS_WARN_PIXELS = 8192L * 8192L;

    public enum Fit { FIT, FILL, STRETCH }

    /** One video to put in the pack. Frames must already be at the playback fps (one file per frame). */
    public record VideoSpec(String name, Path framesDir, int fps, int width, int height, Fit fit, double dedupe) {
    }

    public record VideoResult(String name, int fps, int width, int height, int frameCount, List<Integer> changes) {
        public int uniqueFrames() {
            return changes.size();
        }

        public long gpuBytes() {
            return estimateGpuBytes(width, height, uniqueFrames());
        }
    }

    public record Result(Path zip, String sha1, long zipBytes, List<VideoResult> videos) {
        public long gpuBytes() {
            return videos.stream().mapToLong(VideoResult::gpuBytes).sum();
        }

        public long atlasPixels() {
            return videos.stream().mapToLong(v -> (long) v.width() * v.height() * v.uniqueFrames()).sum();
        }

        public String hash8() {
            return sha1.substring(0, 8);
        }
    }

    public static final class BudgetExceededException extends IOException {
        private static final long serialVersionUID = 1L;

        BudgetExceededException(String message) {
            super(message);
        }
    }

    private PackBuilder() {
    }

    /** RGBA texture plus about a third for mipmaps. */
    public static long estimateGpuBytes(int w, int h, int frames) {
        return (long) w * h * 4L * frames * 4L / 3L;
    }

    /**
     * Builds the pack into {@code outDir} as {@code <ride>-<hash8>.zip}.
     *
     * @param budgetBytes refuse (after measuring) if the estimated client GPU memory is higher; &lt;= 0 = no limit
     */
    public static Result build(String ride, List<VideoSpec> videos, Path outDir, long budgetBytes, boolean force,
                               Consumer<String> progress) throws IOException {
        if (videos.isEmpty()) {
            throw new IOException("Ride " + ride + " has no videos in ride.yml");
        }
        for (VideoSpec v : videos) {
            if (v.width() % 16 != 0 || v.height() % 16 != 0) {
                // Sprites whose size isn't a multiple of 16 lower the mipmap level of the WHOLE block atlas,
                // which would make every block in MWMain look worse at a distance.
                throw new IOException(v.name() + ": width and height must be multiples of 16 (got "
                        + v.width() + "x" + v.height() + "). Try 256x144, 192x112 or 160x96.");
            }
        }
        Files.createDirectories(outDir);
        Path tmp = outDir.resolve(ride + ".building.zip");
        List<VideoResult> results = new ArrayList<>();
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }

        try (OutputStream file = Files.newOutputStream(tmp);
             DigestOut digest = new DigestOut(file, sha);
             ZipOutputStream zip = new ZipOutputStream(digest)) {
            zip.setLevel(9);
            put(zip, "pack.mcmeta", ("{\"pack\":{\"pack_format\":" + PACK_FORMAT
                    + ",\"description\":\"MWscreens ride: " + ride + "\"}}").getBytes(StandardCharsets.UTF_8));

            for (VideoSpec v : videos) {
                List<Path> frames = listFrames(v.framesDir());
                if (frames.isEmpty()) {
                    throw new IOException("No frames in " + v.framesDir());
                }
                String base = ride + "/" + v.name();
                List<Integer> changes = new ArrayList<>();
                int[] last = null;
                int lastPct = -1;
                for (int i = 0; i < frames.size(); i++) {
                    BufferedImage src = ImageIO.read(frames.get(i).toFile());
                    if (src == null) {
                        throw new IOException("Not an image: " + frames.get(i));
                    }
                    BufferedImage img = resize(src, v.width(), v.height(), v.fit());
                    int[] px = img.getRGB(0, 0, v.width(), v.height(), null, 0, v.width());
                    if (last != null && meanDiff(px, last) <= v.dedupe()) {
                        continue; // looks the same as the last stored frame: reuse it
                    }
                    last = px;
                    changes.add(i);
                    String id = String.format(Locale.ROOT, "%05d", i);
                    put(zip, "assets/" + NAMESPACE + "/textures/item/" + base + "/" + id + ".png", png(img));
                    put(zip, "assets/" + NAMESPACE + "/models/screen/" + base + "/" + id + ".json",
                            frameModel(NAMESPACE + ":item/" + base + "/" + id));
                    int pct = (i + 1) * 100 / frames.size();
                    if (pct / 10 != lastPct / 10) {
                        lastPct = pct;
                        progress.accept(v.name() + ": " + pct + "%");
                    }
                }
                put(zip, "assets/" + NAMESPACE + "/items/" + base + ".json", itemDefinition(base, changes));
                results.add(new VideoResult(v.name(), v.fps(), v.width(), v.height(), frames.size(), List.copyOf(changes)));
            }
            put(zip, "assets/" + NAMESPACE + "/models/screen/blank.json",
                    "{\"elements\":[]}".getBytes(StandardCharsets.UTF_8));
        }

        long gpu = results.stream().mapToLong(VideoResult::gpuBytes).sum();
        if (budgetBytes > 0 && gpu > budgetBytes && !force) {
            Files.deleteIfExists(tmp);
            throw new BudgetExceededException(String.format(Locale.ROOT,
                    "Estimated client GPU memory is %d MB, over the %d MB budget. Lower the resolution or fps, "
                            + "raise dedupe, or build with --force.", gpu >> 20, budgetBytes >> 20));
        }
        String hex = HexFormat.of().formatHex(sha.digest());
        Path zipPath = outDir.resolve(ride + "-" + hex.substring(0, 8) + ".zip");
        Files.move(tmp, zipPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return new Result(zipPath, hex, Files.size(zipPath), results);
    }

    static List<Path> listFrames(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            throw new IOException("Frame folder not found: " + dir);
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> {
                String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                return n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg");
            }).sorted().toList();
        }
    }

    static BufferedImage resize(BufferedImage src, int w, int h, Fit fit) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, w, h);
        int sw = src.getWidth();
        int sh = src.getHeight();
        if (fit == Fit.STRETCH) {
            g.drawImage(src, 0, 0, w, h, null);
        } else {
            double scale = fit == Fit.FIT ? Math.min((double) w / sw, (double) h / sh) : Math.max((double) w / sw, (double) h / sh);
            int dw = (int) Math.round(sw * scale);
            int dh = (int) Math.round(sh * scale);
            g.drawImage(src, (w - dw) / 2, (h - dh) / 2, dw, dh, null);
        }
        g.dispose();
        return out;
    }

    /** Mean absolute difference per channel (0-255) between two RGB pixel arrays. */
    static double meanDiff(int[] a, int[] b) {
        long sum = 0;
        for (int i = 0; i < a.length; i++) {
            int x = a[i];
            int y = b[i];
            sum += Math.abs(((x >> 16) & 0xFF) - ((y >> 16) & 0xFF))
                    + Math.abs(((x >> 8) & 0xFF) - ((y >> 8) & 0xFF))
                    + Math.abs((x & 0xFF) - (y & 0xFF));
        }
        return sum / (a.length * 3.0);
    }

    /**
     * A 16x16 flat plane facing +Z (south), centered on the model origin, unshaded. The display entity scales it
     * to the screen size; the texture's aspect ratio comes from that scale, not from the model.
     */
    static byte[] frameModel(String texture) {
        return ("{\"textures\":{\"f\":\"" + texture + "\",\"particle\":\"" + texture + "\"},"
                + "\"elements\":[{\"from\":[0,0,8],\"to\":[16,16,8],\"shade\":false,"
                + "\"faces\":{\"south\":{\"uv\":[0,0,16,16],\"texture\":\"#f\"}}}]}")
                .getBytes(StandardCharsets.UTF_8);
    }

    static byte[] itemDefinition(String base, List<Integer> changes) {
        StringBuilder sb = new StringBuilder(64 + changes.size() * 96);
        sb.append("{\"model\":{\"type\":\"minecraft:range_dispatch\",\"property\":\"minecraft:custom_model_data\",")
                .append("\"index\":0,\"entries\":[");
        for (int i = 0; i < changes.size(); i++) {
            int f = changes.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"threshold\":").append(f).append(",\"model\":{\"type\":\"minecraft:model\",\"model\":\"")
                    .append(NAMESPACE).append(":screen/").append(base).append('/')
                    .append(String.format(Locale.ROOT, "%05d", f)).append("\"}}");
        }
        sb.append("],\"fallback\":{\"type\":\"minecraft:model\",\"model\":\"")
                .append(NAMESPACE).append(":screen/blank\"}}}");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] png(BufferedImage img) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    /** Fixed timestamps so the same input always gives the same zip (and the same hash). */
    private static void put(ZipOutputStream zip, String name, byte[] data) throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(315532800000L); // 1980-01-01
        zip.putNextEntry(e);
        zip.write(data);
        zip.closeEntry();
    }

    private static final class DigestOut extends OutputStream {
        private final OutputStream out;
        private final MessageDigest md;

        DigestOut(OutputStream out, MessageDigest md) {
            this.out = out;
            this.md = md;
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            md.update((byte) b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            md.update(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            out.flush(); // the file stream is closed by its own try-with-resources
        }
    }
}
