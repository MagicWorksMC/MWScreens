package capen.dev.mwScreens.pack;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.List;

/**
 * A screen drawn from a ride resource pack: one ItemDisplay showing a flat model, scaled to the screen size and
 * rotated to any angle. Changing frames only changes the item's custom_model_data float.
 * <p>
 * The entity is invisible by default and shown only to players whose ride pack has loaded, so nobody sees a
 * missing-texture box. It is not saved with the world: it is respawned from pack-screens.yml when its chunk is
 * loaded, so a crash never leaves stray entities behind.
 */
public final class PackScreen {

    /** Where the screen is and how it is turned. yaw/pitch use Minecraft's convention for the facing direction. */
    public record Pose(String world, double x, double y, double z, float yaw, float pitch, float roll,
                       float width, float height) {
        public Location location(World w) {
            return new Location(w, x, y, z);
        }
    }

    private final PackManager manager;
    private final String name;
    private final String ride;
    private Pose pose;
    private float viewRange;
    private ItemDisplay entity;
    private boolean hidden;
    // what is showing, so a respawned entity shows the same thing
    private String itemModel;
    private int frame = -1;

    PackScreen(PackManager manager, String name, String ride, Pose pose, float viewRange) {
        this.manager = manager;
        this.name = name;
        this.ride = ride;
        this.pose = pose;
        this.viewRange = viewRange;
    }

    public String name() {
        return name;
    }

    public String ride() {
        return ride;
    }

    public Pose pose() {
        return pose;
    }

    public boolean isHidden() {
        return hidden;
    }

    ItemDisplay entity() {
        return entity != null && entity.isValid() ? entity : null;
    }

    // ---- spawning --------------------------------------------------------------------------------

    /** Spawns the entity if its chunk is loaded and it isn't there. Cheap to call every second. */
    void ensureSpawned() {
        if (entity != null && entity.isValid()) {
            return;
        }
        entity = null;
        World w = Bukkit.getWorld(pose.world());
        if (w == null || !w.isChunkLoaded((int) Math.floor(pose.x()) >> 4, (int) Math.floor(pose.z()) >> 4)) {
            return;
        }
        entity = w.spawn(pose.location(w), ItemDisplay.class, d -> {
            d.setPersistent(false);
            d.setVisibleByDefault(false);
            d.setInvulnerable(true);
            d.setGravity(false);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setBrightness(new Display.Brightness(15, 15));
            d.setViewRange(viewRange);
            d.setShadowRadius(0);
            d.setTransformation(transformation(pose));
            d.setItemStack(currentItem());
        });
        for (Player p : manager.playersWithLoadedPack(ride)) {
            p.showEntity(manager.plugin(), entity);
        }
    }

    void despawn() {
        if (entity != null) {
            entity.remove();
            entity = null;
        }
    }

    void showTo(Player player) {
        if (entity() != null) {
            player.showEntity(manager.plugin(), entity);
        }
    }

    void hideFrom(Player player) {
        if (entity() != null) {
            player.hideEntity(manager.plugin(), entity);
        }
    }

    // ---- what it shows ---------------------------------------------------------------------------

    /** Shows a frame of a video. Only touches the entity when the visible picture actually changes. */
    void show(Ride.Video video, int frameIndex) {
        String model = video.itemModel(ride);
        int unique = video.changes()[video.uniqueIndex(frameIndex)];
        if (model.equals(itemModel) && unique == frame && !hidden) {
            return;
        }
        itemModel = model;
        frame = unique;
        if (entity() != null && !hidden) {
            entity.setItemStack(currentItem());
        }
    }

    /** Shows nothing (stopped). */
    void blank() {
        itemModel = null;
        frame = -1;
        if (entity() != null) {
            entity.setItemStack(null);
        }
    }

    void setHidden(boolean hidden) {
        if (this.hidden == hidden) {
            return;
        }
        this.hidden = hidden;
        if (entity() != null) {
            entity.setItemStack(currentItem());
        }
    }

    private ItemStack currentItem() {
        if (itemModel == null || hidden) {
            return null;
        }
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(NamespacedKey.fromString(itemModel));
        CustomModelDataComponent cmd = meta.getCustomModelDataComponent();
        cmd.setFloats(List.of((float) frame));
        meta.setCustomModelDataComponent(cmd);
        item.setItemMeta(meta);
        return item;
    }

    // ---- moving ----------------------------------------------------------------------------------

    /**
     * Moves/turns/resizes the screen. With {@code ticks > 0} the client animates the change smoothly (rotation and
     * size by interpolation, position by teleport smoothing, max 59 ticks).
     */
    void setPose(Pose newPose, int ticks) {
        boolean moved = !newPose.world().equals(pose.world()) || newPose.x() != pose.x()
                || newPose.y() != pose.y() || newPose.z() != pose.z();
        boolean otherWorld = !newPose.world().equals(pose.world());
        this.pose = newPose;
        if (entity() == null) {
            ensureSpawned();
            return;
        }
        if (otherWorld) {
            despawn();
            ensureSpawned();
            return;
        }
        int t = Math.max(0, Math.min(59, ticks));
        if (moved) {
            entity.setTeleportDuration(t);
            entity.teleport(newPose.location(entity.getWorld()));
        }
        entity.setInterpolationDelay(0);
        entity.setInterpolationDuration(t);
        entity.setTransformation(transformation(newPose));
    }

    void setViewRange(float range) {
        this.viewRange = range;
        if (entity() != null) {
            entity.setViewRange(range);
        }
    }

    /**
     * The model is a 1x1 plane facing +Z. Scale it to width x height, then roll, pitch and yaw it, in that order.
     * Yaw 0 faces south (+Z) and 90 faces west, like an entity; positive pitch tilts the face downward.
     */
    static Transformation transformation(Pose p) {
        Quaternionf rot = new Quaternionf()
                .rotateY((float) Math.toRadians(-p.yaw()))
                .rotateX((float) Math.toRadians(p.pitch()))
                .rotateZ((float) Math.toRadians(p.roll()));
        return new Transformation(new Vector3f(), rot, new Vector3f(p.width(), p.height(), 1f), new Quaternionf());
    }

    // ---- saving ----------------------------------------------------------------------------------

    void save(ConfigurationSection s) {
        s.set("ride", ride);
        s.set("world", pose.world());
        s.set("x", pose.x());
        s.set("y", pose.y());
        s.set("z", pose.z());
        s.set("yaw", (double) pose.yaw());
        s.set("pitch", (double) pose.pitch());
        s.set("roll", (double) pose.roll());
        s.set("width", (double) pose.width());
        s.set("height", (double) pose.height());
        s.set("view-range", (double) viewRange);
    }

    static PackScreen load(PackManager manager, String name, ConfigurationSection s) {
        Pose pose = new Pose(s.getString("world"), s.getDouble("x"), s.getDouble("y"), s.getDouble("z"),
                (float) s.getDouble("yaw"), (float) s.getDouble("pitch"), (float) s.getDouble("roll"),
                (float) s.getDouble("width", 4), (float) s.getDouble("height", 2.25));
        return new PackScreen(manager, name, s.getString("ride"), pose, (float) s.getDouble("view-range", 1.0));
    }
}
