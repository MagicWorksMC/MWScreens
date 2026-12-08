# MWscreens

In-game video screens for MagicWorksMC. Built against the Spigot 1.21.4 API (runs on Paper). Two kinds:

- **Map screens**: no resource pack, flat on a wall, long videos. Everything up to "Ride pack screens" below.
- **Pack screens**: frames baked into a ride's own resource pack, any angle, very cheap on the server. See
  [Ride pack screens](#ride-pack-screens).

## How it works

Videos are converted **ahead of time** into a compact `.dhsv` file: every frame is pre-matched to the Minecraft
map palette (about 250 colors) and deflate-compressed. During playback the server only reads frames from disk on
a background thread and pushes the pixels that changed. There is no video decoding on the server and no
FFmpeg/JavaCV in the jar.

Screens are built from invisible, fixed **glow item frames** holding maps, hung in the air block in front of a
wall. Each block is 128x128 px (a 4x2 screen is 512x256), using the ~250 colors of the map palette (dithered).
Client cost is very low.

Why not an ItemDisplay holding a map? Display entities draw a map as the paper **icon**, not its picture.
Only item frames (and the player's hand) draw map contents.

## Install

1. Build with `mvn package` and drop `target/MWscreens-<version>.jar` in `plugins/`.
2. **Restart the server.** Don't load it with PlugMan: on Paper, commands added that way often don't register,
   and `/screen` says "Unknown or incomplete command".
3. Give builders `mwscreens.use` (ops have it by default), e.g. `lp group builder permission set mwscreens.use true`.

If you tested screens in the DHSAttractions test build, MWscreens imports `plugins/DHSAttractions/screens.yml`
and `videos/` on first start. Existing screens keep working, because the same map IDs and item frames are used.

## Making a video

1. Install ffmpeg (one time): `winget install --id Gyan.FFmpeg -e`, then reopen your terminal.
2. Split the mp4 into frames at the screen's native size (128 px per block, shown by `/screen create`):
   ```
   mkdir myclip; ffmpeg -i video.mp4 -vf "fps=15,scale=512:384:force_original_aspect_ratio=decrease:flags=lanczos,pad=512:384:(ow-iw)/2:(oh-ih)/2,eq=contrast=1.1:brightness=0.03" myclip/%05d.png
   ```
   - `force_original_aspect_ratio` + `pad` adds black bars instead of stretching. To fill the screen and crop the
     sides instead, use `force_original_aspect_ratio=increase:flags=lanczos,crop=W:H`.
   - `eq=...` lifts dark footage. The map palette has few dark shades, so dark scenes otherwise blend into one blob.
3. Upload the folder to `plugins/MWscreens/videos/myclip/`.
4. `/screen convert myclip 15` converts in the background (use the same fps as ffmpeg).
5. `/screen play <screen> myclip`.

Audio: run `ffmpeg -i video.mp4 -vn -ac 2 -b:a 128k audio.mp3`, host the mp3, and play it with OpenAudioMc
through the `videos:` hooks in `config.yml`.

A ready-made 10-second test clip (`test-videos/demo.dhsv`, 512x256 @ 20 fps for a 4x2 screen) is in this repo
folder locally (git-ignored). Copy it to `plugins/MWscreens/videos/`.

### Picking a size

| Screen | Pixels | Maps | Good for |
|---|---|---|---|
| 1x1 | 128x128 | 1 | small background TV, very light on the network (20 fps is fine) |
| 2x2 | 256x256 | 4 | small TV |
| 4x3 | 512x384 | 12 | 4:3 footage, e.g. a preshow (use 12-15 fps with full rooms) |
| 4x2 | 512x256 | 8 | roughly 16:9 (slight stretch) |
| 7x4 | 896x512 | 28 | 16:9, but heavy, so avoid it in busy areas |

## Commands (permission `mwscreens.use`)

| Command | What it does |
|---|---|
| `/screen create <name> <w> <h>` | Build a screen on the wall you look at. That block is the bottom-left corner |
| `/screen remove <name>` | Remove the item frames and forget the screen |
| `/screen list` | Screens and what they are playing |
| `/screen test <screen>` | Calibration pattern (color bars, gray ramp, grid on block edges) |
| `/screen convert <folder> <fps> [w h] [none\|ordered\|floyd]` | Frames folder to `<folder>.dhsv` |
| `/screen videos` | Converted videos with size, fps and length |
| `/screen play <screen> <video> [loop]` | Play |
| `/screen stop <screen>` | Stop and blank |
| `/screen reload` | Reload config.yml |

Aliases: `/screens`, `/mwscreen`.

Dither modes: **ordered** (default) is stable between frames and compresses well. **floyd** looks best on stills
but the noise shimmers in motion, and the files are about 9x larger. **none** gives the smallest files and is
sometimes cleaner on 1x1 screens.

## Config

```yaml
view-distance: 64     # players within this range get frames
clear-on-stop: true   # blank the screen when a video ends
videos:
  tot_preshow:
    on-start:
      - "openaudio play @a[x={x},y={y},z={z},distance=..16] https://your.host/tot_preshow.mp3"
    on-stop:
      - "openaudio stop @a[x={x},y={y},z={z},distance=..16]"
```
Placeholders: `{screen} {video} {world} {x} {y} {z}` (screen center). Check the `openaudio` syntax against your
OpenAudioMc version. Video timing follows the wall clock, so lag drops frames instead of drifting from the audio.

## Using it from another plugin (e.g. DHSRides)

Add `softdepend: [MWscreens]` to the other plugin's `plugin.yml`, and MWscreens as a `provided` dependency
(install it locally with `mvn install`). Then:

```java
ScreensModule screens = MWScreens.api();   // null if MWscreens isn't loaded
if (screens != null) {
    String err = screens.play("tot_tv", "tot_preshow", false); // null = OK
    screens.stop("tot_tv");
    boolean busy = screens.isPlaying("tot_tv");
}
```

## Performance

- Server: frames are read off the main thread. Pushing changed map tiles to viewers is on the main thread, and
  that cost grows with tiles × viewers × fps. Watch `/mspt` with a full room.
- Network (usually the limit): a 128x128 tile is 16 KB before compression, and each viewer gets their own copy.
  The demo clip works out to roughly 150-300 KB/s per viewer on a 4x2 screen. Slow connections can lag
  for everything, not just the video, so keep big screens at 10-15 fps.
- Client: map screens are cheap to render.
- If the main thread becomes the bottleneck, the next step is sending map packets directly via PacketEvents.

## Ride pack screens

A ride that needs pack screens gets its own small **overlay pack** that sits on top of MWMain (Minecraft
1.20.3+ allows several server packs at once). Guests get it when they walk into the ride's WorldGuard
regions and lose it after they leave the exit/gift shop. MWMain is never touched or re-sent.

Each screen is one item display entity, so it can face any direction, tilt and roll (diagonal walls,
ceilings, angled monitors) and can be moved, turned and resized smoothly while playing. Changing frames
sends about 50 bytes per screen per viewer, against 16 KB per map tile for map screens.

Guests who decline the pack, whose download fails, or whose pack hasn't finished loading simply don't see
pack screens. Nobody ever sees a missing-texture box.

### Set up a ride

1. Make `plugins/MWscreens/rides/<ride>/ride.yml` (see `docs/example-ride.yml`). The folder name is the ride id.
2. Split each video into frames at the fps you want (10 is a good default):
   `ffmpeg -i tot_preshow.mp4 -vf fps=10 plugins/MWscreens/rides/tot/frames/tot_preshow/%05d.png`
   The builder scales them, so leave them at full size.
3. `/screen pack build tot` builds `rides/tot/build/tot-<hash8>.zip` in the background and prints its size and
   the estimated client memory.
4. Create a GitHub release tagged `tot-<hash8>` in your packs repo and upload the zip to it. Set
   `ride-packs.url` in `config.yml` once (e.g.
   `https://github.com/OWNER/REPO/releases/download/{ride}-{hash8}/{file}`). `/screen pack list` shows the URL.
5. `/screen create tot_tv1 pack tot 4 2.25` while looking at a wall (centered where you look) or into the air.
6. `/screen pack give <you> tot`, accept, then `/screen play tot_tv1 tot_preshow`.

Every rebuild changes the hash, so clients never use a stale cached copy. Rebuild only when the videos change;
MWMain updates don't need a rebuild.

### Client memory (the real limit)

All frames of all the ride's videos stay in the guest's GPU memory while they have the pack. The builder
merges repeated frames and refuses packs over `ride-packs.budget-mb` (default 150) unless you add `--force`.
Measured on `tot_preshow.mp4` (93 s at 10 fps, 922 frames, 16% merged):

| Frame size | Zip | Estimated GPU memory |
|---|---|---|
| 256x144 | 25 MB | ~145 MB |
| 192x112 | 16 MB | ~84 MB |

A 3-minute video roughly doubles that, so use 192x112 or 160x96 for long ones. Width and height must be
multiples of 16: other sizes would lower mipmap quality for every block in MWMain.

### Pack changes reload the game

Adding or removing any resource pack makes the client reload its resources (a short freeze). Put `give`
regions in a calm spot (queue, pre-show room), never mid-ride. Leaving the `give`/`keep` regions waits
`leave-grace-seconds` before removing the pack, so walking back in doesn't reload twice.

### Commands for pack screens

| Command | What it does |
|---|---|
| `/screen create <name> pack <ride> <w> <h>` | New pack screen (sizes in blocks, decimals OK) |
| `/screen play <screen[,screen2...]> <video> [loop] [at <s>]` | Play; several screens play frame-locked |
| `/screen pause\|resume <screen>`, `/screen seek <screen> <s>` | Control playback (all screens in the group) |
| `/screen still <screen> <video> <frame\|Ns>` | Show one frame |
| `/screen stop <screen>` | Stop and blank |
| `/screen move <screen> <x y z\|here> [ticks]` | Move (`~` works); ticks animates it |
| `/screen nudge <screen> <dx dy dz> [ticks]` | Move relative |
| `/screen rotate <screen> <yaw> <pitch> [roll] [ticks]` | Any angle (`~` works); `rotate <screen> me` faces you |
| `/screen resize <screen> <w> <h> [ticks]` | Resize |
| `/screen hide\|show <screen>`, `/screen viewrange <screen> <x>` | Visibility; render distance multiplier |
| `/screen info <screen>` | Position, angle, playback, how many can see it |
| `/screen pack build <ride> [--force]` | Build the overlay pack |
| `/screen pack list`, `/screen pack status [player]` | Rides, URLs, who has which pack |
| `/screen pack give <player> <ride>`, `leave <player>`, `reset <player>` | Hand out / remove packs by hand |
| `/screen pack reload` | Re-read ride.yml files and manifests |

Yaw follows Minecraft: 0 faces south, 90 west, -90 east, 180 north. Positive pitch tilts the face down.

### API for pack screens

```java
PackManager packs = MWScreens.api().packs();
packs.enterRide(player, "tot");                 // send the ride pack (no-op if they have it)
packs.leaveRide(player);                         // remove after the grace period
packs.packState(player, "tot");                  // NONE, PENDING, LOADED, DECLINED, FAILED

String err = packs.play(List.of("tot_tv1", "tot_tv2"), "tot_preshow", false, 0); // null = OK
packs.pause("tot_tv1"); packs.resume("tot_tv1"); packs.seek("tot_tv1", 12.5); packs.stop("tot_tv1");
packs.showFrame("tot_tv1", "tot_logo", 0);
packs.setPose("tot_tv1", new PackScreen.Pose("world", x, y, z, yaw, pitch, roll, 4f, 2.25f), 20); // animate 1 s
```

`MWScreens.api().play/stop/isPlaying` also work on pack screens. Events: `RidePackStateEvent` (a guest's
pack state changed) and `ScreenPlaybackEvent` (START, STOP, FINISH, PAUSE, RESUME, SEEK, CUE). Packs handed
out through the API are not removed by regions; call `leaveRide` yourself.

### Files

- `plugins/MWscreens/rides/<ride>/ride.yml`, `frames/<video>/`, `build/` (zip + `manifest.yml`).
- `plugins/MWscreens/pack-screens.yml`: saved pack screens. Their entities aren't saved with the world; they
  are respawned when the chunk loads.

### Not handled yet

- Guests on clients older than 1.20.3 (through ViaVersion) can only hold one pack; they'd lose MWMain. If you
  allow old clients, keep them out of ride regions or ask for a ViaVersion check.

## Files

- `plugins/MWscreens/screens.yml`: saved screens (map IDs, frame UUIDs).
- `plugins/MWscreens/videos/`: frame folders and converted `.dhsv` files.
