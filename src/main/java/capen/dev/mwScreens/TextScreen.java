package capen.dev.mwScreens;

import capen.dev.mwScreens.video.MapColors;
import net.md_5.bungee.api.ChatColor;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Display;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * EXPERIMENTAL screen made of text display entities: one entity per pixel row, each row a string of
 * colored block glyphs. No item frames, no wall needed, full RGB per pixel, but much lower resolution
 * than maps and every changed row re-sends its whole text.
 * <p>
 * Glyph size and spacing depend on the client font, so the geometry is driven by the {@code text:}
 * settings in config.yml. Use {@code /screen test} to calibrate.
 * <p>
 * The entities are not saved with the world; they are spawned when something is shown and removed on clear.
 */
public final class TextScreen extends Screen {

    private static final String[] COLOR_CODES = new String[256];

    static {
        for (int i = 0; i < 256; i++) {
            COLOR_CODES[i] = ChatColor.of(new java.awt.Color(MapColors.rgb((byte) i))).toString();
        }
    }

    private TextDisplay[] rowEntities;
    private String[] lastRows;
    private final Sampler sampler = new Sampler();
    private final StringBuilder sb = new StringBuilder();

    TextScreen(ScreensModule module, String name, Placement placement) {
        super(module, name, placement);
    }

    @Override
    public String type() {
        return "text";
    }

    @Override
    public int pixelWidth() {
        return placement.width() * module.settings().textPixelsPerBlock;
    }

    @Override
    public int pixelHeight() {
        return placement.height() * module.settings().textPixelsPerBlock;
    }

    @Override
    public boolean build(CommandSender feedback) {
        if (world() == null) {
            feedback.sendMessage("World " + placement.world() + " is not loaded.");
            return false;
        }
        return true; // entities are spawned on demand
    }

    @Override
    public void destroy() {
        clear();
    }

    @Override
    public void showFrame(byte[] frame, int vw, int vh) {
        if (!ensureSpawned()) {
            return;
        }
        int cols = pixelWidth();
        int rows = pixelHeight();
        String glyph = module.settings().textGlyph;
        sampler.update(cols, rows, vw, vh);
        for (int r = 0; r < rows; r++) {
            TextDisplay e = rowEntities[r];
            if (!e.isValid()) {
                continue;
            }
            sb.setLength(0);
            int prev = -1;
            int src = sampler.rowOffsets[r];
            for (int c = 0; c < cols; c++) {
                int idx = frame[src + sampler.xs[c]] & 0xFF;
                if (idx != prev) {
                    sb.append(COLOR_CODES[idx]);
                    prev = idx;
                }
                sb.append(glyph);
            }
            String text = sb.toString();
            if (!text.equals(lastRows[r])) {
                e.setText(text);
                lastRows[r] = text;
            }
        }
    }

    @Override
    public void clear() {
        if (rowEntities != null) {
            for (TextDisplay e : rowEntities) {
                if (e != null) {
                    e.remove();
                }
            }
        }
        rowEntities = null;
        lastRows = null;
    }

    @Override
    protected void saveExtra(ConfigurationSection section) {
        // nothing persistent
    }

    private boolean ensureSpawned() {
        if (rowEntities != null) {
            boolean ok = true;
            for (TextDisplay e : rowEntities) {
                ok &= e != null && e.isValid();
            }
            if (ok) {
                return true;
            }
            clear(); // a chunk unloaded under us; rebuild
        }
        World world = world();
        if (world == null) {
            return false;
        }
        ScreensModule.Settings s = module.settings();
        int width = placement.width();
        int height = placement.height();
        int cols = pixelWidth();
        int rows = pixelHeight();
        BlockFace face = placement.face();
        BlockFace right = right();

        double half = (width - 1) / 2.0;
        double wallOffset = -0.5 + s.textWallOffset;
        double cx = placement.x() + 0.5 + right.getModX() * half + face.getModX() * wallOffset;
        double cz = placement.z() + 0.5 + right.getModZ() * half + face.getModZ() * wallOffset;
        double top = placement.y() + height;
        double rowHeight = (double) height / rows;

        Location facing = new Location(world, 0, 0, 0);
        facing.setDirection(new Vector(face.getModX(), 0, face.getModZ()));
        float yaw = facing.getYaw() + (s.textFlip ? 180f : 0f);

        float scaleX = (float) (((double) width / cols) / (s.textGlyphAdvance / s.textUnitsPerBlock));
        float scaleY = (float) (rowHeight / (s.textLineHeight / s.textUnitsPerBlock));
        Transformation transform = new Transformation(new Vector3f(), new AxisAngle4f(),
                new Vector3f(scaleX, scaleY, 1f), new AxisAngle4f());

        rowEntities = new TextDisplay[rows];
        lastRows = new String[rows];
        for (int r = 0; r < rows; r++) {
            Location loc = new Location(world, cx, top - (r + 1) * rowHeight + s.textYOffset, cz, yaw, 0f);
            rowEntities[r] = world.spawn(loc, TextDisplay.class, d -> {
                d.setPersistent(false);
                d.setBillboard(Display.Billboard.FIXED);
                d.setBrightness(new Display.Brightness(15, 15));
                d.setDefaultBackground(false);
                d.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
                d.setShadowed(false);
                d.setLineWidth(1_000_000);
                d.setAlignment(TextDisplay.TextAlignment.CENTER);
                d.setTransformation(transform);
                d.setText("");
            });
        }
        return true;
    }
}
