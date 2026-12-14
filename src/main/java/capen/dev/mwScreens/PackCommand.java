package capen.dev.mwScreens;

import capen.dev.mwScreens.event.RidePackStateEvent;
import capen.dev.mwScreens.pack.PackManager;
import capen.dev.mwScreens.pack.PackPlayback;
import capen.dev.mwScreens.pack.PackScreen;
import capen.dev.mwScreens.pack.Ride;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The resource-pack half of /screen: pack screens (any angle) and ride packs.
 */
final class PackCommand {

    /** Subcommands that only make sense for pack screens. */
    static final List<String> SCREEN_SUBS = List.of("move", "nudge", "rotate", "resize", "pause", "resume", "seek",
            "still", "hide", "show", "info", "viewrange");
    static final List<String> PACK_SUBS = List.of("build", "list", "give", "leave", "reset", "status", "reload");

    private final ScreensModule module;
    private final PackManager packs;

    PackCommand(ScreensModule module) {
        this.module = module;
        this.packs = module.packs();
    }

    // ---- /screen create <name> pack <ride> <w> <h> ----------------------------------------------------

    void create(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            msg(sender, "Only players can create screens.");
            return;
        }
        if (args.length < 6) {
            msg(sender, "Usage: /screen create <name> pack <ride> <width> <height>");
            msg(sender, "Look at a wall (the screen is centered where you look) or at open air (3 blocks ahead, facing you).");
            return;
        }
        if (module.screen(args[1]) != null) {
            msg(sender, ChatColor.RED + "A screen called '" + args[1] + "' already exists");
            return;
        }
        float w;
        float h;
        try {
            w = Float.parseFloat(args[4]);
            h = Float.parseFloat(args[5]);
        } catch (NumberFormatException e) {
            msg(sender, "Width and height are in blocks, e.g. 4 2.25");
            return;
        }
        PackScreen.Pose pose = poseInFrontOf(player, w, h);
        String err = packs.createScreen(args[1], args[3], pose);
        if (err != null) {
            msg(sender, ChatColor.RED + err);
            return;
        }
        msg(sender, "Created pack screen " + args[1] + " (" + fmt(w) + "x" + fmt(h) + " blocks) for ride " + args[3]
                + ". Only players with the " + args[3] + " pack loaded can see it.");
        msg(sender, "Adjust it with /screen move, nudge, rotate, resize.");
    }

    /** Centered on the block face you look at, or 3 blocks ahead facing you. */
    private static PackScreen.Pose poseInFrontOf(Player player, float w, float h) {
        Location eye = player.getEyeLocation();
        RayTraceResult hit = player.rayTraceBlocks(32, FluidCollisionMode.NEVER);
        float yaw;
        float pitch;
        Vector pos;
        if (hit != null && hit.getHitBlockFace() != null) {
            BlockFace face = hit.getHitBlockFace();
            Vector n = face.getDirection();
            pos = hit.getHitPosition().add(n.clone().multiply(0.02)); // just off the wall
            if (face == BlockFace.UP || face == BlockFace.DOWN) {
                yaw = eye.getYaw() + 180f;
                pitch = face == BlockFace.UP ? -90f : 90f;
            } else {
                yaw = yawOf(n);
                pitch = 0f;
            }
        } else {
            pos = eye.toVector().add(eye.getDirection().multiply(3));
            yaw = eye.getYaw() + 180f;
            pitch = -eye.getPitch();
        }
        return new PackScreen.Pose(player.getWorld().getName(), pos.getX(), pos.getY(), pos.getZ(),
                wrap(yaw), pitch, 0f, w, h);
    }

    private static float yawOf(Vector dir) {
        return (float) Math.toDegrees(Math.atan2(-dir.getX(), dir.getZ()));
    }

    // ---- per-screen subcommands -----------------------------------------------------------------------

    void screenCommand(CommandSender sender, String sub, String[] args) {
        if (args.length < 2) {
            msg(sender, usage(sub));
            return;
        }
        PackScreen s = packs.screen(args[1]);
        if (s == null) {
            msg(sender, ChatColor.RED + "Unknown pack screen '" + args[1] + "'" + (module.screen(args[1]) != null
                    ? " (that's a map screen; " + sub + " only works on pack screens)" : ""));
            return;
        }
        PackScreen.Pose p = s.pose();
        String err;
        try {
            err = switch (sub) {
                case "move" -> {
                    if (args.length >= 3 && args[2].equalsIgnoreCase("here") && sender instanceof Player pl) {
                        Location l = pl.getLocation();
                        yield packs.setPose(s.name(), new PackScreen.Pose(l.getWorld().getName(), l.getX(), l.getY() + 1,
                                l.getZ(), p.yaw(), p.pitch(), p.roll(), p.width(), p.height()), ticks(args, 3));
                    }
                    need(args, 5);
                    yield packs.setPose(s.name(), new PackScreen.Pose(p.world(), coord(args[2], p.x()),
                            coord(args[3], p.y()), coord(args[4], p.z()), p.yaw(), p.pitch(), p.roll(), p.width(),
                            p.height()), ticks(args, 5));
                }
                case "nudge" -> {
                    need(args, 5);
                    yield packs.setPose(s.name(), new PackScreen.Pose(p.world(), p.x() + num(args[2]),
                            p.y() + num(args[3]), p.z() + num(args[4]), p.yaw(), p.pitch(), p.roll(), p.width(),
                            p.height()), ticks(args, 5));
                }
                case "rotate" -> {
                    if (args.length >= 3 && args[2].equalsIgnoreCase("me") && sender instanceof Player pl) {
                        Vector toMe = pl.getEyeLocation().toVector().subtract(new Vector(p.x(), p.y(), p.z()));
                        float yaw = yawOf(toMe);
                        double horiz = Math.hypot(toMe.getX(), toMe.getZ());
                        float pitch = (float) -Math.toDegrees(Math.atan2(toMe.getY(), horiz));
                        yield packs.setPose(s.name(), new PackScreen.Pose(p.world(), p.x(), p.y(), p.z(), yaw, pitch,
                                p.roll(), p.width(), p.height()), ticks(args, 3));
                    }
                    need(args, 4);
                    float roll = args.length > 4 ? (float) angle(args[4], p.roll()) : p.roll();
                    yield packs.setPose(s.name(), new PackScreen.Pose(p.world(), p.x(), p.y(), p.z(),
                            wrap((float) angle(args[2], p.yaw())), (float) angle(args[3], p.pitch()), roll,
                            p.width(), p.height()), ticks(args, 5));
                }
                case "resize" -> {
                    need(args, 4);
                    yield packs.setPose(s.name(), new PackScreen.Pose(p.world(), p.x(), p.y(), p.z(), p.yaw(),
                            p.pitch(), p.roll(), (float) num(args[2]), (float) num(args[3])), ticks(args, 4));
                }
                case "pause" -> packs.pause(s.name());
                case "resume" -> packs.resume(s.name());
                case "seek" -> {
                    need(args, 3);
                    yield packs.seek(s.name(), num(args[2]));
                }
                case "still" -> {
                    need(args, 4);
                    Ride r = packs.ride(s.ride());
                    Ride.Video v = r == null ? null : r.video(args[2]);
                    int frame = args[3].endsWith("s") && v != null
                            ? (int) (num(args[3].substring(0, args[3].length() - 1)) * v.fps())
                            : (int) num(args[3]);
                    yield packs.showFrame(s.name(), args[2], frame);
                }
                case "hide" -> packs.setHidden(s.name(), true);
                case "show" -> packs.setHidden(s.name(), false);
                case "viewrange" -> {
                    need(args, 3);
                    yield packs.setViewRange(s.name(), (float) num(args[2]));
                }
                case "info" -> {
                    info(sender, s);
                    yield null;
                }
                default -> "?";
            };
        } catch (IllegalArgumentException e) {
            msg(sender, usage(sub));
            return;
        }
        if (err != null) {
            msg(sender, ChatColor.RED + err);
        } else if (!sub.equals("info")) {
            msg(sender, "OK: " + sub + " " + s.name());
        }
    }

    private void info(CommandSender sender, PackScreen s) {
        PackScreen.Pose p = s.pose();
        msg(sender, ChatColor.YELLOW + s.name() + ChatColor.WHITE + " (pack, ride " + s.ride() + ")"
                + (s.isHidden() ? ChatColor.GRAY + " hidden" : ""));
        msg(sender, String.format(Locale.ROOT, "  at %s %.2f %.2f %.2f, yaw %.1f pitch %.1f roll %.1f, %sx%s blocks",
                p.world(), p.x(), p.y(), p.z(), p.yaw(), p.pitch(), p.roll(), fmt(p.width()), fmt(p.height())));
        PackPlayback pb = packs.playback(s.name());
        if (pb != null) {
            msg(sender, String.format(Locale.ROOT, "  %s %s %.1f/%.1fs%s%s", pb.isPaused() ? "paused" : "playing",
                    pb.video().name(), pb.positionSeconds(), pb.video().durationSeconds(), pb.loops() ? " (loop)" : "",
                    pb.screens().size() > 1 ? " with " + pb.screenNames() : ""));
        }
        msg(sender, "  visible to " + packs.playersWithLoadedPack(s.ride()).size() + " player(s) with the pack loaded");
    }

    // ---- /screen play for pack screens: <screen[,screen...]> <video> [loop] [at <seconds>] ---------------

    void play(CommandSender sender, String[] args) {
        boolean loop = false;
        double at = 0;
        for (int i = 3; i < args.length; i++) {
            if (args[i].equalsIgnoreCase("loop")) {
                loop = true;
            } else if (args[i].equalsIgnoreCase("at") && i + 1 < args.length) {
                try {
                    at = Double.parseDouble(args[++i].replace("s", ""));
                } catch (NumberFormatException e) {
                    msg(sender, "Usage: /screen play <screen[,screen2...]> <video> [loop] [at <seconds>]");
                    return;
                }
            }
        }
        List<String> names = Arrays.asList(args[1].split(","));
        String err = packs.play(names, args[2], loop, at);
        msg(sender, err != null ? ChatColor.RED + err
                : "Playing " + args[2] + " on " + String.join(", ", names) + (loop ? " (looping)" : ""));
    }

    // ---- /screen pack ... -----------------------------------------------------------------------------

    void pack(CommandSender sender, String[] args) {
        String sub = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "build" -> {
                if (args.length < 3) {
                    msg(sender, "Usage: /screen pack build <ride> [--force]");
                    return;
                }
                boolean force = args.length > 3 && args[3].equalsIgnoreCase("--force");
                String err = packs.build(args[2], force, sender);
                msg(sender, err != null ? ChatColor.RED + err : "Building the " + args[2] + " pack in the background...");
            }
            case "list" -> {
                if (packs.rides().isEmpty()) {
                    msg(sender, "No rides. Make plugins/" + module.plugin().getName() + "/rides/<ride>/ride.yml");
                }
                for (Ride r : packs.rides()) {
                    msg(sender, ChatColor.YELLOW + r.name() + ChatColor.WHITE + (r.isBuilt()
                            ? " built " + r.releaseTag() + ", videos " + r.videos().keySet()
                            : ChatColor.GRAY + " not built") + ChatColor.WHITE + ", " + packs.playersWithLoadedPack(r.name()).size()
                            + " player(s) loaded");
                    if (r.isBuilt()) {
                        msg(sender, "  " + ChatColor.GRAY + (r.url() == null ? "no URL (set ride-packs.url)" : r.url()));
                    }
                }
            }
            case "give" -> {
                Player p = args.length < 4 ? null : Bukkit.getPlayerExact(args[2]);
                if (p == null) {
                    msg(sender, "Usage: /screen pack give <player> <ride>");
                    return;
                }
                String err = packs.enterRide(p, args[3]);
                msg(sender, err != null ? ChatColor.RED + err : "Sent the " + args[3] + " pack to " + p.getName());
            }
            case "leave", "reset" -> {
                Player p = args.length < 3 ? null : Bukkit.getPlayerExact(args[2]);
                if (p == null) {
                    msg(sender, "Usage: /screen pack " + sub + " <player>");
                    return;
                }
                if (sub.equals("leave")) {
                    packs.leaveRide(p);
                    msg(sender, p.getName() + "'s ride pack will be removed after the grace period");
                } else {
                    packs.resetPack(p);
                    msg(sender, "Removed " + p.getName() + "'s ride pack");
                }
            }
            case "status" -> {
                List<Player> who = new ArrayList<>();
                if (args.length >= 3) {
                    Player p = Bukkit.getPlayerExact(args[2]);
                    if (p == null) {
                        msg(sender, "Player not online");
                        return;
                    }
                    who.add(p);
                } else {
                    who.addAll(Bukkit.getOnlinePlayers());
                }
                int shown = 0;
                for (Player p : who) {
                    String ride = packs.currentRide(p);
                    if (ride == null && who.size() > 1) {
                        continue;
                    }
                    RidePackStateEvent.State st = packs.packState(p, ride);
                    msg(sender, p.getName() + ": " + (ride == null ? "no ride pack" : ride + " " + st));
                    shown++;
                }
                if (shown == 0) {
                    msg(sender, "Nobody has a ride pack right now");
                }
            }
            case "reload" -> {
                packs.reloadAll();
                msg(sender, "Reloaded " + packs.rides().size() + " ride(s)");
            }
            default -> {
                msg(sender, "/screen pack build <ride> [--force] - build the ride's overlay pack");
                msg(sender, "/screen pack list - rides, build hashes and URLs");
                msg(sender, "/screen pack give <player> <ride> | leave <player> | reset <player>");
                msg(sender, "/screen pack status [player]");
                msg(sender, "/screen pack reload - re-read rides/*/ride.yml and manifests");
            }
        }
    }

    static void help(CommandSender sender, String label) {
        msg(sender, ChatColor.AQUA + "Pack screens (any angle, need the ride pack):");
        msg(sender, "/" + label + " create <name> pack <ride> <w> <h>");
        msg(sender, "/" + label + " play <screen[,screen2]> <video> [loop] [at <s>]");
        msg(sender, "/" + label + " pause|resume <screen>, seek <screen> <s>, still <screen> <video> <frame|Ns>");
        msg(sender, "/" + label + " move <screen> <x y z|here> [ticks], nudge <screen> <dx dy dz> [ticks]");
        msg(sender, "/" + label + " rotate <screen> <yaw> <pitch> [roll] [ticks] | rotate <screen> me");
        msg(sender, "/" + label + " resize <screen> <w> <h> [ticks], hide|show|info <screen>, viewrange <screen> <x>");
        msg(sender, "/" + label + " pack ... - build and hand out ride packs");
    }

    List<String> tab(String[] args) {
        List<String> out = new ArrayList<>();
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("pack")) {
            if (args.length == 2) {
                out.addAll(PACK_SUBS);
            } else if (args.length == 3 && List.of("give", "leave", "reset", "status").contains(args[1].toLowerCase(Locale.ROOT))) {
                Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
            } else if ((args.length == 3 && args[1].equalsIgnoreCase("build")) || (args.length == 4 && args[1].equalsIgnoreCase("give"))) {
                packs.rides().forEach(r -> out.add(r.name()));
            }
        } else if (args.length == 2 && SCREEN_SUBS.contains(sub)) {
            packs.screens().forEach(s -> out.add(s.name()));
        } else if (args.length == 3 && sub.equals("still")) {
            PackScreen s = packs.screen(args[1]);
            Ride r = s == null ? null : packs.ride(s.ride());
            if (r != null) {
                r.videos().values().forEach(v -> out.add(v.name()));
            }
        } else if (args.length == 3 && sub.equals("move")) {
            out.add("here");
        } else if (args.length == 3 && sub.equals("rotate")) {
            out.add("me");
        } else if (args.length == 3 && sub.equals("create")) {
            out.add("pack");
        } else if (args.length == 4 && sub.equals("create") && args[2].equalsIgnoreCase("pack")) {
            packs.rides().forEach(r -> out.add(r.name()));
        }
        return out;
    }

    /** Video names for /screen play on a pack screen. */
    List<String> videosFor(String screenArg) {
        PackScreen s = packs.screen(screenArg.split(",")[0]);
        Ride r = s == null ? null : packs.ride(s.ride());
        List<String> out = new ArrayList<>();
        if (r != null) {
            r.videos().values().forEach(v -> out.add(v.name()));
        }
        return out;
    }

    // ---- parsing helpers ----------------------------------------------------------------------------

    private static void need(String[] args, int n) {
        if (args.length < n) {
            throw new IllegalArgumentException();
        }
    }

    private static double num(String s) {
        return Double.parseDouble(s); // NumberFormatException is an IllegalArgumentException
    }

    /** Supports ~ and ~offset like vanilla commands. */
    private static double coord(String s, double current) {
        if (s.startsWith("~")) {
            return current + (s.length() == 1 ? 0 : num(s.substring(1)));
        }
        return num(s);
    }

    private static double angle(String s, double current) {
        return coord(s, current);
    }

    private static int ticks(String[] args, int index) {
        return args.length > index ? Integer.parseInt(args[index]) : 0;
    }

    private static float wrap(float yaw) {
        yaw %= 360f;
        if (yaw >= 180f) {
            yaw -= 360f;
        } else if (yaw < -180f) {
            yaw += 360f;
        }
        return yaw;
    }

    private static String fmt(float f) {
        return f == Math.floor(f) ? String.valueOf((int) f) : String.valueOf(f);
    }

    private static String usage(String sub) {
        return "Usage: /screen " + switch (sub) {
            case "move" -> "move <screen> <x> <y> <z> [ticks]  (or 'here'; ~ works)";
            case "nudge" -> "nudge <screen> <dx> <dy> <dz> [ticks]";
            case "rotate" -> "rotate <screen> <yaw> <pitch> [roll] [ticks]  (or 'me'; ~ works)";
            case "resize" -> "resize <screen> <width> <height> [ticks]";
            case "seek" -> "seek <screen> <seconds>";
            case "still" -> "still <screen> <video> <frame | seconds followed by s>";
            case "viewrange" -> "viewrange <screen> <multiplier, 1 = default>";
            default -> sub + " <screen>";
        };
    }

    private static void msg(CommandSender sender, String message) {
        sender.sendMessage(ScreenCommand.PREFIX + message);
    }
}
