package capen.dev.mwScreens;

import capen.dev.mwScreens.video.MapColors;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Entity;
import org.bukkit.entity.GlowItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Screen made of maps in invisible, fixed glow item frames (one 128x128 map per block).
 * Glow frames render at full brightness and, when invisible, the map sits flush against the wall,
 * so the wall reads as one seamless screen. Up to ~250 colors.
 * <p>
 * Each frame, only tiles whose pixels changed are pushed to nearby players with {@link Player#sendMap}.
 */
public final class MapScreen extends Screen {

    private static final int TILE = 128;

    private final List<Integer> mapIds = new ArrayList<>();
    private final List<UUID> frameIds = new ArrayList<>();
    private MapView[] views;
    private TileRenderer[] tiles;
    private final Sampler sampler = new Sampler();
    private final byte[] scratch = new byte[TILE * TILE];

    MapScreen(ScreensModule module, String name, Placement placement) {
        super(module, name, placement);
        int n = placement.width() * placement.height();
        views = new MapView[n];
        tiles = new TileRenderer[n];
        for (int i = 0; i < n; i++) {
            tiles[i] = new TileRenderer();
        }
    }

    @SuppressWarnings("deprecation")
    static MapScreen load(ScreensModule module, String name, Placement placement, ConfigurationSection s) {
        MapScreen screen = new MapScreen(module, name, placement);
        screen.mapIds.addAll(s.getIntegerList("maps"));
        for (String id : s.getStringList("frames")) {
            screen.frameIds.add(UUID.fromString(id));
        }
        for (int i = 0; i < screen.mapIds.size() && i < screen.views.length; i++) {
            MapView view = Bukkit.getMap(screen.mapIds.get(i));
            if (view == null) {
                module.plugin().getLogger().warning("Screen " + name + ": map #" + screen.mapIds.get(i) + " no longer exists");
                continue;
            }
            screen.attach(view, screen.tiles[i]);
            screen.views[i] = view;
        }
        return screen;
    }

    @Override
    public String type() {
        return "map";
    }

    @Override
    public int pixelWidth() {
        return placement.width() * TILE;
    }

    @Override
    public int pixelHeight() {
        return placement.height() * TILE;
    }

    @Override
    public boolean build(CommandSender feedback) {
        World world = world();
        if (world == null) {
            feedback.sendMessage("World " + placement.world() + " is not loaded.");
            return false;
        }
        // check the whole area first so we never leave half a screen behind
        for (int row = 0; row < placement.height(); row++) {
            for (int col = 0; col < placement.width(); col++) {
                Block b = tileBlock(col, row).getBlock();
                if (!b.getType().isAir()) {
                    feedback.sendMessage("Blocked at " + b.getX() + " " + b.getY() + " " + b.getZ()
                            + " (" + b.getType() + "). The space in front of the wall must be air.");
                    return false;
                }
            }
        }
        for (int row = 0; row < placement.height(); row++) {
            for (int col = 0; col < placement.width(); col++) {
                int i = row * placement.width() + col;
                MapView view = Bukkit.createMap(world);
                attach(view, tiles[i]);
                views[i] = view;
                mapIds.add(view.getId());

                ItemStack item = new ItemStack(Material.FILLED_MAP);
                MapMeta meta = (MapMeta) item.getItemMeta();
                meta.setMapView(view);
                item.setItemMeta(meta);

                Location loc = tileBlock(col, row);
                GlowItemFrame frame = world.spawn(loc, GlowItemFrame.class, f -> {
                    f.setFacingDirection(placement.face(), true);
                    f.setItem(item, false);
                    f.setVisible(false);
                    f.setFixed(true); // also lets the frame survive without a block behind it
                    f.setInvulnerable(true);
                    f.setPersistent(true);
                });
                frameIds.add(frame.getUniqueId());
            }
        }
        return true;
    }

    @Override
    public void destroy() {
        int missing = 0;
        for (UUID id : frameIds) {
            Entity e = Bukkit.getEntity(id);
            if (e != null) {
                e.remove();
            } else {
                missing++;
            }
        }
        for (int i = 0; i < views.length; i++) {
            if (views[i] != null) {
                views[i].removeRenderer(tiles[i]);
            }
        }
        if (missing > 0) {
            module.plugin().getLogger().warning("Screen " + name + ": " + missing
                    + " item frame(s) were in unloaded chunks and could not be removed. Break them by hand.");
        }
        frameIds.clear();
        mapIds.clear();
    }

    @Override
    public void showFrame(byte[] frame, int vw, int vh) {
        int cols = placement.width();
        int rows = placement.height();
        sampler.update(pixelWidth(), pixelHeight(), vw, vh);
        List<Player> viewers = null;
        for (int row = 0; row < rows; row++) {
            for (int col = 0; col < cols; col++) {
                for (int py = 0; py < TILE; py++) {
                    int src = sampler.rowOffsets[row * TILE + py];
                    int dst = py * TILE;
                    int xBase = col * TILE;
                    for (int px = 0; px < TILE; px++) {
                        scratch[dst + px] = frame[src + sampler.xs[xBase + px]];
                    }
                }
                int i = row * cols + col;
                TileRenderer tile = tiles[i];
                if (Arrays.equals(scratch, tile.data)) {
                    continue; // unchanged tile: send nothing
                }
                System.arraycopy(scratch, 0, tile.data, 0, scratch.length);
                tile.version++;
                if (viewers == null) {
                    viewers = viewers();
                }
                send(i, viewers);
            }
        }
    }

    @Override
    public void clear() {
        byte black = MapColors.black();
        List<Player> viewers = viewers();
        for (int i = 0; i < tiles.length; i++) {
            Arrays.fill(tiles[i].data, black);
            tiles[i].version++;
            send(i, viewers);
        }
    }

    @Override
    protected void saveExtra(ConfigurationSection s) {
        s.set("maps", mapIds);
        List<String> ids = new ArrayList<>();
        for (UUID id : frameIds) {
            ids.add(id.toString());
        }
        s.set("frames", ids);
    }

    private void send(int tile, List<Player> viewers) {
        MapView view = views[tile];
        if (view == null) {
            return;
        }
        for (Player p : viewers) {
            p.sendMap(view);
        }
    }

    private void attach(MapView view, TileRenderer renderer) {
        for (MapRenderer r : new ArrayList<>(view.getRenderers())) {
            view.removeRenderer(r);
        }
        view.addRenderer(renderer);
        view.setTrackingPosition(false);
        view.setUnlimitedTracking(false);
        view.setLocked(true);
    }

    /** Copies one 128x128 tile into the map canvas, only when it changed since the last draw. */
    private static final class TileRenderer extends MapRenderer {
        final byte[] data = new byte[TILE * TILE];
        int version;
        private int drawn = -1;

        TileRenderer() {
            super(false); // same picture for every player, so Bukkit keeps a single canvas
            Arrays.fill(data, MapColors.black());
        }

        @Override
        @SuppressWarnings("deprecation")
        public void render(MapView map, MapCanvas canvas, Player player) {
            if (drawn == version) {
                return;
            }
            for (int y = 0; y < TILE; y++) {
                int row = y * TILE;
                for (int x = 0; x < TILE; x++) {
                    canvas.setPixel(x, y, data[row + x]);
                }
            }
            drawn = version;
        }
    }
}
