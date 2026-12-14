package capen.dev.mwScreens;

import capen.dev.mwScreens.video.VideoConverter;
import capen.dev.mwScreens.video.VideoFile;
import org.bukkit.ChatColor;
import org.bukkit.FluidCollisionMode;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.util.RayTraceResult;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * /screen create|remove|list|test|play|stop|convert|videos|reload
 */
final class ScreenCommand implements TabExecutor {

    static final String PREFIX = ChatColor.DARK_AQUA + "[Screens] " + ChatColor.WHITE;
    private static final int MAX_SIZE = 16;
    private static final List<String> SUBCOMMANDS = new ArrayList<>(
            List.of("create", "remove", "list", "test", "play", "stop", "convert", "videos", "reload", "pack"));

    static {
        SUBCOMMANDS.addAll(PackCommand.SCREEN_SUBS);
    }

    private final ScreensModule module;
    private final PackCommand pack;

    ScreenCommand(ScreensModule module) {
        this.module = module;
        this.pack = new PackCommand(module);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            help(sender, label);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (PackCommand.SCREEN_SUBS.contains(sub)) {
            pack.screenCommand(sender, sub, args);
            return true;
        }
        switch (sub) {
            case "pack" -> pack.pack(sender, args);
            case "create" -> {
                if (args.length >= 3 && args[2].equalsIgnoreCase("pack")) {
                    pack.create(sender, args);
                } else {
                    create(sender, args);
                }
            }
            case "remove" -> {
                if (args.length < 2) {
                    msg(sender, "Usage: /screen remove <name>");
                } else if (module.packs().removeScreen(args[1]) || module.removeScreen(args[1])) {
                    msg(sender, "Removed screen " + args[1]);
                } else {
                    msg(sender, "Unknown screen " + args[1]);
                }
            }
            case "list" -> list(sender);
            case "test" -> {
                Screen s = args.length < 2 ? null : module.screen(args[1]);
                if (s == null && args.length >= 2 && module.packs().screen(args[1]) != null) {
                    msg(sender, "Pack screens have no test pattern. Use /screen still <screen> <video> 0");
                } else if (s == null) {
                    msg(sender, "Usage: /screen test <screen>");
                } else {
                    module.showTest(s);
                    msg(sender, "Showing test pattern on " + s.name() + " (" + s.pixelWidth() + "x" + s.pixelHeight() + " px)");
                }
            }
            case "play" -> {
                if (args.length < 3) {
                    msg(sender, "Usage: /screen play <screen> <video> [loop]");
                    break;
                }
                if (module.packs().screen(args[1].split(",")[0]) != null) {
                    pack.play(sender, args);
                    break;
                }
                boolean loop = args.length > 3 && args[3].equalsIgnoreCase("loop");
                String err = module.play(args[1], args[2], loop);
                msg(sender, err != null ? ChatColor.RED + err : "Playing " + args[2] + " on " + args[1] + (loop ? " (looping)" : ""));
            }
            case "stop" -> {
                if (args.length < 2) {
                    msg(sender, "Usage: /screen stop <screen>");
                } else if (module.stop(args[1])) {
                    msg(sender, "Stopped " + args[1]);
                } else {
                    msg(sender, "Unknown screen " + args[1]);
                }
            }
            case "convert" -> convert(sender, args);
            case "videos" -> videos(sender);
            case "reload" -> {
                module.reloadSettings();
                msg(sender, "Reloaded screen settings.");
            }
            default -> help(sender, label);
        }
        return true;
    }

    private void create(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            msg(sender, "Only players can create screens (you need to look at a wall).");
            return;
        }
        if (args.length < 4) {
            msg(sender, "Usage: /screen create <name> <width> <height>");
            msg(sender, "Look at the wall block where the screen's bottom-left corner should go.");
            return;
        }
        int width;
        int height;
        try {
            width = Integer.parseInt(args[2]);
            height = Integer.parseInt(args[3]);
        } catch (NumberFormatException e) {
            msg(sender, "Width and height must be whole numbers (in blocks)");
            return;
        }
        if (width < 1 || height < 1 || width > MAX_SIZE || height > MAX_SIZE) {
            msg(sender, "Width and height must be between 1 and " + MAX_SIZE + " blocks");
            return;
        }
        RayTraceResult hit = player.rayTraceBlocks(16, FluidCollisionMode.NEVER);
        if (hit == null || hit.getHitBlock() == null || hit.getHitBlockFace() == null) {
            msg(sender, "Look at a wall block within 16 blocks.");
            return;
        }
        BlockFace face = hit.getHitBlockFace();
        if (face != BlockFace.NORTH && face != BlockFace.SOUTH && face != BlockFace.EAST && face != BlockFace.WEST) {
            msg(sender, "Look at the side of a block. Screens go on vertical walls.");
            return;
        }
        Block origin = hit.getHitBlock().getRelative(face);
        Screen.Placement placement = new Screen.Placement(origin.getWorld().getName(),
                origin.getX(), origin.getY(), origin.getZ(), face, width, height);

        String err = module.addScreen(sender, args[1], placement);
        if (err != null) {
            msg(sender, ChatColor.RED + err);
            return;
        }
        Screen s = module.screen(args[1]);
        msg(sender, "Created screen " + s.name() + " (" + width + "x" + height + " blocks, facing "
                + face.name().toLowerCase(Locale.ROOT) + ").");
        msg(sender, "Native resolution is " + ChatColor.YELLOW + s.pixelWidth() + "x" + s.pixelHeight()
                + ChatColor.WHITE + " px. Export your frames at that size for a sharp picture.");
    }

    private void list(CommandSender sender) {
        if (module.screens().isEmpty() && module.packs().screens().isEmpty()) {
            msg(sender, "No screens yet. Use /screen create");
            return;
        }
        for (capen.dev.mwScreens.pack.PackScreen s : module.packs().screens()) {
            capen.dev.mwScreens.pack.PackPlayback pb = module.packs().playback(s.name());
            String state = pb == null ? ChatColor.GRAY + "idle"
                    : ChatColor.GREEN + (pb.isPaused() ? "paused " : "playing ") + pb.video().name()
                    + String.format(" %.0f/%.0fs", pb.positionSeconds(), pb.video().durationSeconds());
            msg(sender, ChatColor.YELLOW + s.name() + ChatColor.WHITE + " pack (" + s.ride() + ") "
                    + s.pose().width() + "x" + s.pose().height() + " - " + state);
        }
        for (Screen s : module.screens()) {
            Screen.Placement p = s.placement();
            ScreenPlayback pb = module.playback(s.name());
            String state = pb == null ? ChatColor.GRAY + "idle"
                    : ChatColor.GREEN + "playing " + pb.videoName()
                    + String.format(" %.0f/%.0fs", pb.positionSeconds(), pb.video().durationSeconds())
                    + (pb.loops() ? " (loop)" : "");
            msg(sender, ChatColor.YELLOW + s.name() + ChatColor.WHITE + " " + s.type() + " " + p.width() + "x" + p.height()
                    + " @ " + p.world() + " " + p.x() + " " + p.y() + " " + p.z() + " - " + state);
        }
    }

    private void convert(CommandSender sender, String[] args) {
        if (args.length < 3) {
            msg(sender, "Usage: /screen convert <folder> <fps> [width height] [none|ordered|floyd]");
            msg(sender, "Frames go in plugins/" + module.plugin().getName() + "/videos/<folder>/ (png/jpg, sorted by name).");
            return;
        }
        int fps;
        int width = 0;
        int height = 0;
        VideoConverter.Dither dither = VideoConverter.Dither.ORDERED;
        try {
            fps = Integer.parseInt(args[2]);
            int next = 3;
            if (args.length > 4 && isInt(args[3]) && isInt(args[4])) {
                width = Integer.parseInt(args[3]);
                height = Integer.parseInt(args[4]);
                next = 5;
            }
            if (args.length > next) {
                dither = VideoConverter.Dither.valueOf(args[next].toUpperCase(Locale.ROOT));
            }
        } catch (IllegalArgumentException e) {
            msg(sender, "Usage: /screen convert <folder> <fps> [width height] [none|ordered|floyd]");
            return;
        }
        if (fps < 1 || fps > 20) {
            msg(sender, "fps must be 1-20 (the server ticks at 20/s, so higher just drops frames)");
            return;
        }
        String err = module.convert(sender, args[1], fps, width, height, dither);
        msg(sender, err != null ? ChatColor.RED + err : "Converting " + args[1] + " in the background...");
    }

    private void videos(CommandSender sender) {
        List<String> names = module.videoNames();
        if (names.isEmpty()) {
            msg(sender, "No converted videos. Folders waiting: " + module.frameFolders());
            return;
        }
        for (String n : names) {
            try (VideoFile v = VideoFile.open(module.videoFile(n))) {
                msg(sender, ChatColor.YELLOW + n + ChatColor.WHITE + " " + v.width() + "x" + v.height() + " @ " + v.fps()
                        + "fps, " + v.frameCount() + " frames (" + String.format("%.1f", v.durationSeconds()) + "s)");
            } catch (IOException e) {
                msg(sender, ChatColor.RED + n + ": " + e.getMessage());
            }
        }
    }

    private void help(CommandSender sender, String label) {
        msg(sender, "/" + label + " create <name> <w> <h> - build a screen on the wall you look at");
        msg(sender, "/" + label + " remove <name>");
        msg(sender, "/" + label + " list");
        msg(sender, "/" + label + " test <screen> - calibration pattern");
        msg(sender, "/" + label + " convert <folder> <fps> [w h] [none|ordered|floyd]");
        msg(sender, "/" + label + " videos");
        msg(sender, "/" + label + " play <screen> <video> [loop]");
        msg(sender, "/" + label + " stop <screen>");
        msg(sender, "/" + label + " reload");
        PackCommand.help(sender, label);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> options = new ArrayList<>();
        if (args.length == 1) {
            options.addAll(SUBCOMMANDS);
        } else {
            String sub = args[0].toLowerCase(Locale.ROOT);
            options.addAll(pack.tab(args));
            if (args.length == 2 && List.of("remove", "test", "play", "stop").contains(sub)) {
                module.screens().forEach(s -> options.add(s.name()));
                module.packs().screens().forEach(s -> options.add(s.name()));
            } else if (args.length == 3 && sub.equals("play") && module.packs().screen(args[1].split(",")[0]) != null) {
                options.addAll(pack.videosFor(args[1]));
            } else if (args.length == 2 && sub.equals("convert")) {
                options.addAll(module.frameFolders());
            } else if (args.length == 3 && sub.equals("play")) {
                options.addAll(module.videoNames());
            } else if (args.length >= 4 && sub.equals("play")) {
                options.add("loop");
                if (module.packs().screen(args[1].split(",")[0]) != null) {
                    options.add("at");
                }
            } else if (args.length == 3 && sub.equals("convert")) {
                options.addAll(List.of("10", "15", "20"));
            }
        }
        String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        options.removeIf(o -> !o.toLowerCase(Locale.ROOT).startsWith(last));
        return options;
    }

    private static boolean isInt(String s) {
        try {
            Integer.parseInt(s);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static void msg(CommandSender sender, String message) {
        sender.sendMessage(PREFIX + message);
    }
}
