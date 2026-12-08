package capen.dev.mwScreens;

import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.logging.Level;
import java.util.stream.Stream;

/**
 * MWscreens: in-game video screens without a resource pack.
 * <p>
 * Other plugins can drive screens through {@link #api()}:
 * <pre>
 * String err = MWScreens.api().play("tot_tv", "tot_preshow", false); // null = OK
 * </pre>
 * Add {@code softdepend: [MWscreens]} (or {@code depend}) to the calling plugin's plugin.yml.
 */
public final class MWScreens extends JavaPlugin {

    private static MWScreens instance;
    private ScreensModule screens;

    @Override
    public void onEnable() {
        instance = this;
        saveDefaultConfig();
        migrateFromDhsAttractions();
        screens = new ScreensModule(this);
        screens.enable();
    }

    @Override
    public void onDisable() {
        if (screens != null) {
            screens.disable();
        }
        screens = null;
        instance = null;
    }

    /** The screen API, or null if MWscreens isn't enabled. */
    public static ScreensModule api() {
        return instance == null ? null : instance.screens;
    }

    /**
     * One-time import of screens and videos from the old DHSAttractions test build
     * (plugins/DHSAttractions/screens.yml and videos/). Copies, never deletes.
     */
    private void migrateFromDhsAttractions() {
        Path ours = getDataFolder().toPath();
        Path old = ours.resolveSibling("DHSAttractions");
        Path oldScreens = old.resolve("screens.yml");
        Path newScreens = ours.resolve("screens.yml");
        if (!Files.isRegularFile(oldScreens) || Files.exists(newScreens)) {
            return;
        }
        try {
            Files.createDirectories(ours);
            Files.copy(oldScreens, newScreens);
            Path oldVideos = old.resolve("videos");
            Path newVideos = ours.resolve("videos");
            if (Files.isDirectory(oldVideos)) {
                try (Stream<Path> files = Files.walk(oldVideos)) {
                    for (Path p : (Iterable<Path>) files::iterator) {
                        Path target = newVideos.resolve(oldVideos.relativize(p).toString());
                        if (Files.isDirectory(p)) {
                            Files.createDirectories(target);
                        } else if (!Files.exists(target)) {
                            Files.copy(p, target, StandardCopyOption.COPY_ATTRIBUTES);
                        }
                    }
                }
            }
            getLogger().info("Imported screens and videos from plugins/DHSAttractions. "
                    + "You can delete plugins/DHSAttractions/screens.yml and videos/ once everything works.");
        } catch (IOException e) {
            getLogger().log(Level.WARNING, "Could not import screens from DHSAttractions", e);
        }
    }
}
