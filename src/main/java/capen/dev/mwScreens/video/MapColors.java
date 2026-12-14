package capen.dev.mwScreens.video;

import org.bukkit.map.MapPalette;

import java.awt.Color;

/**
 * Fast conversion between RGB and Minecraft map palette indices.
 * <p>
 * Bukkit's {@link MapPalette#matchColor} walks the whole palette on every call, which is far too slow
 * for video. We build a 32x32x32 lookup table once (lazily, the first time it is needed) and use that.
 */
@SuppressWarnings("deprecation")
public final class MapColors {

    private static final int[] RGB = new int[256];
    private static volatile byte[] lut;
    private static volatile Byte black;

    static {
        for (int i = 0; i < 256; i++) {
            int rgb = 0;
            try {
                Color c = MapPalette.getColor((byte) i);
                if (c.getAlpha() > 0) {
                    rgb = c.getRGB() & 0xFFFFFF;
                }
            } catch (RuntimeException ignored) {
                // index outside the palette for this version
            }
            RGB[i] = rgb;
        }
    }

    private MapColors() {
    }

    /** Nearest map palette index for an RGB color (0-255 per channel). Builds the lookup table on first use (~100ms). */
    public static byte match(int r, int g, int b) {
        return lut()[((r & 0xF8) << 7) | ((g & 0xF8) << 2) | (b >> 3)];
    }

    /** RGB (0xRRGGBB) of a palette index. Transparent / unknown indices return black. */
    public static int rgb(byte index) {
        return RGB[index & 0xFF];
    }

    /** The darkest palette color, used to blank screens. */
    public static byte black() {
        Byte b = black;
        if (b == null) {
            b = MapPalette.matchColor(0, 0, 0);
            black = b;
        }
        return b;
    }

    /** Builds the lookup table now. Call from an async thread to avoid a hitch on first use. */
    public static void warmUp() {
        lut();
    }

    private static byte[] lut() {
        byte[] l = lut;
        if (l == null) {
            synchronized (MapColors.class) {
                l = lut;
                if (l == null) {
                    l = new byte[32 * 32 * 32];
                    for (int r = 0; r < 32; r++) {
                        for (int g = 0; g < 32; g++) {
                            for (int b = 0; b < 32; b++) {
                                l[(r << 10) | (g << 5) | b] = MapPalette.matchColor(expand(r), expand(g), expand(b));
                            }
                        }
                    }
                    lut = l;
                }
            }
        }
        return l;
    }

    private static int expand(int v5) {
        return (v5 << 3) | (v5 >> 2);
    }
}
