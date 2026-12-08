package capen.dev.mwScreens;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

/**
 * A rectangular screen on a vertical wall.
 * <p>
 * The screen is {@code width x height} blocks. {@code origin} is the bottom-left block (as seen by someone
 * standing in front of it) of the layer of air directly in front of the wall; {@code face} is the
 * direction the screen faces (towards the audience).
 */
public abstract class Screen {

    /** Where a screen sits in the world. */
    public record Placement(String world, int x, int y, int z, BlockFace face, int width, int height) {
    }

    protected final ScreensModule module;
    protected final String name;
    protected final Placement placement;

    protected Screen(ScreensModule module, String name, Placement placement) {
        this.module = module;
        this.name = name;
        this.placement = placement;
    }

    public String name() {
        return name;
    }

    public Placement placement() {
        return placement;
    }

    /** Backend name saved in screens.yml. Currently always "map". */
    public abstract String type();

    /** Native resolution of this screen in pixels. Videos at this size are shown 1:1, others get scaled. */
    public abstract int pixelWidth();

    public abstract int pixelHeight();

    /** Places the screen in the world. Returns false (after telling {@code feedback} why) on failure. */
    public abstract boolean build(CommandSender feedback);

    /** Removes everything this screen placed in the world. */
    public abstract void destroy();

    /** Draws a frame of map palette indices sized {@code vw x vh}. Main thread only. */
    public abstract void showFrame(byte[] frame, int vw, int vh);

    /** Blanks the screen (or hides it). Main thread only. */
    public abstract void clear();

    protected abstract void saveExtra(ConfigurationSection section);

    public final void save(ConfigurationSection s) {
        s.set("type", type());
        s.set("world", placement.world());
        s.set("x", placement.x());
        s.set("y", placement.y());
        s.set("z", placement.z());
        s.set("face", placement.face().name());
        s.set("width", placement.width());
        s.set("height", placement.height());
        saveExtra(s);
    }

    public static Screen load(ScreensModule module, String name, ConfigurationSection s) {
        Placement p = new Placement(
                s.getString("world"),
                s.getInt("x"), s.getInt("y"), s.getInt("z"),
                BlockFace.valueOf(s.getString("face", "NORTH")),
                s.getInt("width", 1), s.getInt("height", 1));
        return MapScreen.load(module, name, p, s);
    }

    // ---- geometry helpers ---------------------------------------------------------------------------

    public World world() {
        return Bukkit.getWorld(placement.world());
    }

    /** The viewer's right-hand direction when looking at the screen. */
    public BlockFace right() {
        return switch (placement.face()) {
            case NORTH -> BlockFace.WEST;
            case SOUTH -> BlockFace.EAST;
            case EAST -> BlockFace.NORTH;
            case WEST -> BlockFace.SOUTH;
            default -> throw new IllegalStateException("Screens must face N/S/E/W");
        };
    }

    /** Block location of a tile; column 0 is the viewer's left, row 0 is the top. */
    public Location tileBlock(int col, int row) {
        BlockFace r = right();
        return new Location(world(),
                placement.x() + r.getModX() * col,
                placement.y() + (placement.height() - 1 - row),
                placement.z() + r.getModZ() * col);
    }

    /** Center of the screen surface (on the wall). */
    public Location center() {
        BlockFace r = right();
        BlockFace f = placement.face();
        double half = (placement.width() - 1) / 2.0;
        return new Location(world(),
                placement.x() + 0.5 + r.getModX() * half - f.getModX() * 0.5,
                placement.y() + placement.height() / 2.0,
                placement.z() + 0.5 + r.getModZ() * half - f.getModZ() * 0.5);
    }

    /** Players close enough to receive frames. */
    public List<Player> viewers() {
        List<Player> out = new ArrayList<>();
        World w = world();
        if (w == null) {
            return out;
        }
        Location c = center();
        double max = module.settings().viewDistance;
        double maxSq = max * max;
        for (Player p : w.getPlayers()) {
            if (p.getLocation().distanceSquared(c) <= maxSq) {
                out.add(p);
            }
        }
        return out;
    }

    /**
     * Nearest-neighbour lookup tables from screen pixels to video pixels.
     * {@code xs[px]} is a source column, {@code rowOffsets[py]} is the start of a source row.
     */
    protected static final class Sampler {
        private int srcW = -1;
        private int srcH = -1;
        int[] xs;
        int[] rowOffsets;

        void update(int dstW, int dstH, int vw, int vh) {
            if (vw == srcW && vh == srcH && xs != null) {
                return;
            }
            xs = new int[dstW];
            for (int x = 0; x < dstW; x++) {
                xs[x] = (int) ((long) x * vw / dstW);
            }
            rowOffsets = new int[dstH];
            for (int y = 0; y < dstH; y++) {
                rowOffsets[y] = (int) ((long) y * vh / dstH) * vw;
            }
            srcW = vw;
            srcH = vh;
        }
    }
}
