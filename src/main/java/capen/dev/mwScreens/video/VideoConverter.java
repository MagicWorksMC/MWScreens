package capen.dev.mwScreens.video;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.stream.Stream;

/**
 * Turns a folder of image frames (e.g. extracted with ffmpeg) into a {@link VideoFile}.
 * Runs entirely off the main thread; it touches no Bukkit world state.
 */
public final class VideoConverter {

    public enum Dither {
        /** Plain nearest color. Banding on gradients, but very stable between frames. */
        NONE,
        /** 4x4 Bayer pattern. Smooths gradients and stays stable from frame to frame. Best default for video. */
        ORDERED,
        /** Floyd-Steinberg error diffusion. Best for still images; the noise "crawls" between video frames. */
        FLOYD
    }

    private static final int[] BAYER = {0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5};
    private static final float ORDERED_STRENGTH = 40f;

    private VideoConverter() {
    }

    /**
     * @param width  output width in pixels, or 0 to use the first frame's size
     * @param height output height in pixels, or 0 to use the first frame's size
     * @param progress called with 0-100 as frames finish (from the converting thread)
     * @return number of frames written
     */
    public static int convert(Path frameDir, Path out, int fps, int width, int height, Dither dither,
                              IntConsumer progress) throws IOException {
        List<Path> frames;
        try (Stream<Path> s = Files.list(frameDir)) {
            frames = s.filter(VideoConverter::isImage).sorted().toList();
        }
        if (frames.isEmpty()) {
            throw new IOException("No .png/.jpg frames found in " + frameDir.getFileName());
        }

        int w = width;
        int h = height;
        if (w <= 0 || h <= 0) {
            BufferedImage first = read(frames.get(0));
            w = first.getWidth();
            h = first.getHeight();
        }

        MapColors.warmUp();
        Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
        try (VideoFile.Writer writer = VideoFile.Writer.create(tmp, w, h, fps)) {
            int[] argb = new int[w * h];
            int lastReported = -1;
            for (int i = 0; i < frames.size(); i++) {
                BufferedImage img = read(frames.get(i));
                if (img.getWidth() != w || img.getHeight() != h) {
                    img = scale(img, w, h);
                }
                img.getRGB(0, 0, w, h, argb, 0, w);
                writer.writeFrame(quantize(argb, w, h, dither));

                int pct = (i + 1) * 100 / frames.size();
                if (pct / 10 != lastReported / 10) {
                    lastReported = pct;
                    progress.accept(pct);
                }
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
        Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
        return frames.size();
    }

    /** Quantizes packed ARGB pixels to map palette indices. */
    public static byte[] quantize(int[] argb, int w, int h, Dither dither) {
        byte[] out = new byte[w * h];
        switch (dither) {
            case NONE -> {
                for (int i = 0; i < out.length; i++) {
                    int p = argb[i];
                    out[i] = MapColors.match((p >> 16) & 0xFF, (p >> 8) & 0xFF, p & 0xFF);
                }
            }
            case ORDERED -> {
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int i = y * w + x;
                        int p = argb[i];
                        int t = Math.round(((BAYER[((y & 3) << 2) | (x & 3)] + 0.5f) / 16f - 0.5f) * ORDERED_STRENGTH);
                        out[i] = MapColors.match(clamp(((p >> 16) & 0xFF) + t), clamp(((p >> 8) & 0xFF) + t), clamp((p & 0xFF) + t));
                    }
                }
            }
            case FLOYD -> {
                // error rows padded by one on each side so x-1 / x+1 never go out of bounds
                float[] curR = new float[w + 2], curG = new float[w + 2], curB = new float[w + 2];
                float[] nxtR = new float[w + 2], nxtG = new float[w + 2], nxtB = new float[w + 2];
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int i = y * w + x;
                        int p = argb[i];
                        int r = clamp(Math.round(((p >> 16) & 0xFF) + curR[x + 1]));
                        int g = clamp(Math.round(((p >> 8) & 0xFF) + curG[x + 1]));
                        int b = clamp(Math.round((p & 0xFF) + curB[x + 1]));
                        byte idx = MapColors.match(r, g, b);
                        out[i] = idx;
                        int c = MapColors.rgb(idx);
                        diffuse(r - ((c >> 16) & 0xFF), x, curR, nxtR);
                        diffuse(g - ((c >> 8) & 0xFF), x, curG, nxtG);
                        diffuse(b - (c & 0xFF), x, curB, nxtB);
                    }
                    float[] t;
                    t = curR; curR = nxtR; nxtR = t; java.util.Arrays.fill(nxtR, 0f);
                    t = curG; curG = nxtG; nxtG = t; java.util.Arrays.fill(nxtG, 0f);
                    t = curB; curB = nxtB; nxtB = t; java.util.Arrays.fill(nxtB, 0f);
                }
            }
        }
        return out;
    }

    private static void diffuse(float err, int x, float[] cur, float[] nxt) {
        cur[x + 2] += err * 7f / 16f;
        nxt[x] += err * 3f / 16f;
        nxt[x + 1] += err * 5f / 16f;
        nxt[x + 2] += err * 1f / 16f;
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : Math.min(v, 255);
    }

    private static boolean isImage(Path p) {
        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        return Files.isRegularFile(p) && (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".bmp"));
    }

    private static BufferedImage read(Path p) throws IOException {
        BufferedImage img = ImageIO.read(p.toFile());
        if (img == null) {
            throw new IOException("Unreadable image: " + p.getFileName());
        }
        return img;
    }

    private static BufferedImage scale(BufferedImage src, int w, int h) {
        BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dst.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return dst;
    }
}
