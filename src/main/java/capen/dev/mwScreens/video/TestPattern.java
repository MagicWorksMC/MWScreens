package capen.dev.mwScreens.video;

/** Generates a calibration image: color bars, a gray ramp, a white border and a grid on every block boundary. */
public final class TestPattern {

    private static final int[] BARS = {
            0xFFFFFF, 0xFFFF00, 0x00FFFF, 0x00FF00, 0xFF00FF, 0xFF0000, 0x0000FF, 0x000000
    };

    private TestPattern() {
    }

    /**
     * @param w       image width in pixels
     * @param h       image height in pixels
     * @param blocksW screen width in blocks (for the grid)
     * @param blocksH screen height in blocks (for the grid)
     */
    public static byte[] generate(int w, int h, int blocksW, int blocksH) {
        int[] argb = new int[w * h];
        int barsBottom = h * 2 / 3;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rgb;
                if (y < barsBottom) {
                    rgb = BARS[Math.min(BARS.length - 1, x * BARS.length / w)];
                } else {
                    int v = x * 255 / Math.max(1, w - 1);
                    rgb = (v << 16) | (v << 8) | v;
                }
                argb[y * w + x] = rgb;
            }
        }
        // grid lines on block boundaries
        for (int b = 1; b < blocksW; b++) {
            int x = b * w / blocksW;
            for (int y = 0; y < h; y++) {
                argb[y * w + x] = 0x808080;
            }
        }
        for (int b = 1; b < blocksH; b++) {
            int y = b * h / blocksH;
            for (int x = 0; x < w; x++) {
                argb[y * w + x] = 0x808080;
            }
        }
        // white border
        for (int x = 0; x < w; x++) {
            argb[x] = 0xFFFFFF;
            argb[(h - 1) * w + x] = 0xFFFFFF;
        }
        for (int y = 0; y < h; y++) {
            argb[y * w] = 0xFFFFFF;
            argb[y * w + w - 1] = 0xFFFFFF;
        }
        return VideoConverter.quantize(argb, w, h, VideoConverter.Dither.NONE);
    }
}
