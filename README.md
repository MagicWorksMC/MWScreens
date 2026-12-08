# MWscreens

In-game video screens for MagicWorksMC, **without a resource pack**. Built against the Spigot 1.21.4 API (runs on Paper).

## How it works

Videos are converted **ahead of time** into a compact `.dhsv` file: every frame is pre-matched to the Minecraft
map palette (about 250 colors) and deflate-compressed. During playback the server only reads frames from disk on
a background thread and pushes the pixels that changed. There is no video decoding on the server and no
FFmpeg/JavaCV in the jar.

There are two screen backends:

| | `map` (default) | `text` (experimental) |
|---|---|---|
| Built from | invisible, fixed **glow item frames** holding maps | one **TextDisplay** entity per pixel row, rows of colored `█` |
| Resolution | 128x128 px **per block** (4x2 screen = 512x256) | `text.pixels-per-block` (default 8, so 4x2 = 32x16) |
| Colors | ~250 (map palette, dithered) | same ~250 colors |
| Needs a wall | yes (frames hang in the air block in front of it) | no |
| Client cost | very low | high (thousands of text glyphs) |
| Status | working | **needs in-game calibration** |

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
| `/screen create <name> <w> <h> [map\|text]` | Build a screen on the wall you look at. That block is the bottom-left corner |
| `/screen remove <name>` | Remove the frames/entities and forget the screen |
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

## Calibrating text screens

Run `/screen test <name>`, adjust `text:` in config.yml, then `/screen reload` and test again.

- Gaps between columns: lower `glyph-advance`. Columns overlapping: raise it.
- Gaps between rows: lower `line-height`, or raise it if rows overlap.
- Whole picture too high or low: `y-offset`. Mirrored or only visible from behind: `flip: true`.

## Performance

- Server: frames are read off the main thread. Pushing changed map tiles to viewers is on the main thread, and
  that cost grows with tiles × viewers × fps. Watch `/mspt` with a full room.
- Network (usually the limit): a 128x128 tile is 16 KB before compression, and each viewer gets their own copy.
  The demo clip works out to roughly 150-300 KB/s per viewer on a 4x2 screen. Slow connections can lag
  for everything, not just the video, so keep big screens at 10-15 fps.
- Client: map screens are cheap; text screens are not.
- If the main thread becomes the bottleneck, the next step is sending map packets directly via PacketEvents.

## Files

- `plugins/MWscreens/screens.yml`: saved screens (map IDs, frame UUIDs).
- `plugins/MWscreens/videos/`: frame folders and converted `.dhsv` files.
