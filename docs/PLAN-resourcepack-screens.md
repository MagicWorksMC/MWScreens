# Plan: resource-pack ride screens (MWscreens)

Status: **approved 2026-12-08, first version implemented** (see README "Ride pack screens"). Needs an in-game test.

Decided (Dylan, 2026-12-08): overlay on top of MWMain; packs hosted on GitHub; guests without the ride pack
see nothing (screen hidden); ride zones come from WorldGuard; videos are at most 3 minutes.
Target: Spigot 1.21.4 API (runs on Paper), resource pack format 46.

## 1. Goal

Rides that need screens get their own resource pack built from MWMain. A guest receives the ride pack at a
trigger point in the queue or ride and goes back to plain MWMain when they leave the ride, gift shop or exit.
Screens show pre-rendered video frames from that pack, can sit at any angle (diagonal, tilted, rolled), and are
fully controllable from `/screen` and from a Java API used by ride code.

The existing map screens stay as their own feature. They are not used as a fallback: a guest without the ride
pack simply doesn't see pack screens.

## 2. How a pack screen works

- Each video becomes a set of frame textures inside the ride pack (`assets/mw_<ride>/textures/screen/<video>/00000.png` ...).
- One item model definition per video (`assets/mw_<ride>/items/screen_<video>.json`) uses
  `minecraft:range_dispatch` on `custom_model_data` (float index 0) to pick the frame model. The server sets the
  frame number as a float, so each frame change is one small entity metadata packet.
- Each frame model is a single flat plane (`elements` with one face, `shade: false`) so the texture fills a
  1x1 unit that the display entity then scales to the screen size.
- The screen in the world is an **ItemDisplay** with `item_model` + `custom_model_data` set, brightness
  override 15/15 so it is always fullbright, and a `Transformation` for size and rotation.

Why this is cheap on the server: per frame, per screen, per viewer the server sends one entity-data packet of
roughly 30-60 bytes, compared with 16 KB per map tile today. No pixel work happens on the server at all.

## 3. Pack build pipeline

New command `/screen pack build <ride>` (also runnable as a standalone jar main for CI):

1. Inputs: `plugins/MWscreens/packs/<ride>/pack.yml` listing the videos for that ride (frame folders made with
   the same ffmpeg step as today), their fps, resolution and loop flag; plus the path to the MWMain pack source.
2. For each video: downscale/crop frames to the target size, optionally quantize (PNG-8) to cut zip size,
   write textures, frame models and the item definition.
3. Write `mwscreens.json` inside the pack (video name, frame count, fps, size, aspect) so the plugin knows what
   the pack contains without guessing.
4. Produce **two outputs**:
   - `<ride>-overlay.zip`: only the screen assets (recommended delivery, see section 4).
   - `<ride>-full.zip`: MWMain + screen assets, for the "own branch of MWMain" model if we keep it.
5. Compute SHA-1, write `<ride>.sha1`, print size and estimated client memory (section 8) and **refuse to build
   if the budget is exceeded** unless `--force`.
6. Hosting on GitHub: each build is uploaded as a **GitHub Release asset** in the packs repo (tag
   `<ride>-<shortsha>`), which gives a stable direct-download URL and allows files far above raw.githubusercontent's
   limits and CDN caching delays. The builder writes `packs/<ride>/published.yml` (url + sha1); upload can be
   manual at first, and later `/screen pack publish <ride>` can do it with a GitHub token from config.
   The plugin reads url + sha1 per ride from config, so switching host later is a config change.

The pack file name includes the hash so clients never reuse a stale cached copy after a rebuild.

## 4. Pack delivery: branch swap vs overlay

Since 1.20.3 a client can hold several server packs at once, each with its own UUID
(`Player#addResourcePack(UUID, url, hash, prompt, force)` / `removeResourcePack(UUID)`).

- **Overlay (chosen):** MWMain stays loaded. The ride pack is added on top with a fixed UUID per ride and
  removed on exit. Downloads are small (only frames), MWMain is never re-sent, and the ride pack can't drift
  out of date with MWMain because it doesn't contain MWMain. The "branch" still exists in the pack repo; we
  just ship the delta.
- **Full branch swap:** remove MWMain, add `<ride>-full`, reverse on exit. Matches the original idea, but every
  ride pack must be rebuilt whenever MWMain changes, and the download is MWMain-sized for first-time riders.

Either way, **every add or remove makes the client reload all resources** (a short freeze/loading overlay,
seconds on slow PCs). So the trigger points must be at a calm spot: queue entrance or a pre-show room, never
mid-ride. Removal on exit is the same cost, so it happens at the exit/gift shop boundary, not on unload.

## 5. Pack switching: triggers and edge cases

`PackSessionManager` tracks per player: ride pack wanted, state, ride id, timestamps.

Triggers (all three call the same API):
- WorldGuard regions (softdepend): `pack.yml` lists the ride's regions, e.g. `give: [tot_queue_2, tot_preshow]`
  and `keep: [tot_ride, tot_exit, tot_giftshop]`. Entering a `give` region adds the pack; leaving every `give`
  and `keep` region starts the removal grace period. Checked on move (block change only) and teleport.
- API from ride code: `packs.enterRide(player, "tot")`, `packs.leaveRide(player)`.
- Command: `/screen pack give <player> <ride>` / `/screen pack reset <player>`.

States, driven by `PlayerResourcePackStatusEvent` (filtered by `getID()` = the ride pack UUID):
`SENT -> ACCEPTED -> DOWNLOADED -> SUCCESSFULLY_LOADED`, or one of `DECLINED`, `FAILED_DOWNLOAD`,
`INVALID_URL`, `FAILED_RELOAD`, `DISCARDED`.

Edge cases:
- **Prompt:** ride packs are sent with `force=false` and a short prompt ("This ride uses video screens"). A
  forced pack would kick on decline, which is wrong for an optional extra.
- **Declined:** remember the decline for the session (no re-prompt spam). Screens stay hidden for them.
- **Failed download / invalid URL / failed reload:** one automatic retry after 5 s, then stay hidden, and log it.
- **Still downloading when the show starts:** the guest is not shown pack screens until `SUCCESSFULLY_LOADED`
  (section 6), so they never see a missing-texture box. Once it loads they join playback at the current frame.
- **Disconnect mid-ride:** the client drops server packs on quit. On rejoin the session is gone; if they spawn
  inside a ride zone the zone trigger re-sends, otherwise nothing is needed.
- **Teleport / world change / death out of the ride:** treated as leave; pack removed.
- **Leaving then re-entering quickly** (e.g. exit through gift shop back into the queue): removal is delayed
  by a grace period (default 20 s) so we don't reload twice.
- **Two rides back to back:** with overlays, one ride pack at a time per player; entering ride B removes A's
  overlay in the same tick as adding B's, so the client reloads once.
- **Players on a client older than 1.20.3** (via ViaVersion): only one pack possible. Default: no ride pack,
  screens hidden. Detection via protocol version if ViaVersion is present.
- **Coexisting with whatever sends MWMain:** we never touch MWMain's UUID, so it keeps working as today.

## 6. Screen entity model

`PackScreen` (new backend next to `MapScreen`, same `Screen` base, `type: pack`):

- Placement no longer tied to a block face. Stored as: world, center x/y/z (doubles), yaw, pitch, roll,
  width and height in blocks (doubles, so 3.5 x 2 is fine), and optional curve later.
- Built from one ItemDisplay (plus one per extra "layer" if we want a bezel/frame model). Rotation is a
  quaternion in `Transformation.leftRotation`, so diagonal and any tilt are free.
- Interpolation (`setInterpolationDuration`) lets moves, rotation and scale animate smoothly client-side, for
  things like screens that slide in or tilt during a show.
- `setVisibleByDefault(false)`; shown with `player.showEntity(plugin, display)` only to guests whose ride pack
  state is `SUCCESSFULLY_LOADED`. Everyone else sees nothing. This is also what stops staff without the pack
  from seeing purple/black boxes.
- `view_range` on the display trims distant rendering; `persistent=false` and respawned from screens.yml on
  chunk load, so no orphaned entities after crashes.
- Placement tools: `/screen create <name> pack <w> <h>` places at your eye position facing you;
  `/screen move|rotate|scale` adjust it; `/screen align <name> <yaw> <pitch> <roll>` for exact values.

## 7. Control surface (command + API)

API (`MWScreens.api()`), extending the current `play/stop/isPlaying`:

```java
ScreenHandle s = screens.screen("tot_queue_1");
s.play("tot_preshow", PlayOptions.builder().loop(false).startAt(Duration.ZERO).group("tot_preshow").build());
s.pause(); s.resume(); s.seek(Duration.ofSeconds(12)); s.stop();
s.showFrame("tot_logo", 0);             // stills
s.setTransform(pos, yaw, pitch, roll, w, h, Duration.ofMillis(500)); // animated move
s.setVisible(false);
screens.group("tot_preshow").play(...); // several screens in lockstep
screens.packs().enterRide(player, "tot"); screens.packs().leaveRide(player);
screens.packs().state(player);          // NONE / PENDING / LOADED / DECLINED / FAILED
// events: ScreenStartEvent, ScreenStopEvent, ScreenFrameCueEvent, RidePackStateEvent
```

Commands mirror it: `/screen play|pause|resume|seek|stop|still|move|rotate|scale|hide|show|group|pack ...`,
with tab completion for screens, videos from loaded pack manifests, and rides.

Cues: `pack.yml` can define cue points per video (`at: 12.5s -> run: ...`) firing `ScreenFrameCueEvent` and
optional console commands, so ride code can sync effects to the video.

## 8. Sync and audio

- Reuse `ScreenPlayback`'s wall-clock timing: frame = (now - start) * fps. Lag drops frames instead of
  drifting. The new playback skips the disk/decoder path entirely; it only changes a float.
- Screen groups share one clock so multi-screen walls stay frame-locked.
- Audio keeps the existing `on-start`/`on-stop` hooks (OpenAudioMc), plus new `on-pause`/`on-seek` hooks with a
  `{time}` placeholder so OpenAudio can seek too.
- Pause/seek just shift the stored start time.

Limit: frame changes go out at most once per tick, so 20 fps is the ceiling. 10-15 fps is the sweet spot.

## 9. Performance budget

Server: one metadata packet per screen per viewer per frame. Example: 6 screens x 40 viewers x 15 fps =
3,600 packets/s at ~50 bytes = ~180 KB/s total, spread over all players (~4.5 KB/s each, vs 150-300 KB/s
per viewer for map screens today). Main-thread work is a loop over a handful of entities. Uses the Bukkit
API first; PacketEvents only if profiling says so.

**Client memory is the real limit.** Item textures are stitched into the block atlas in GPU memory, 4 bytes
per pixel plus about a third more for mipmaps:

| Frame size | fps | Length | Frames | Approx. GPU memory |
|---|---|---|---|---|
| 256x144 | 10 | 30 s | 300 | ~59 MB |
| 256x144 | 15 | 60 s | 900 | ~177 MB |
| 384x216 | 10 | 30 s | 300 | ~133 MB |
| 512x288 | 15 | 60 s | 900 | ~530 MB (too much) |

There is also a hard atlas size cap (the GPU's max texture size, often 16384x16384); a pack over it fails to
load. The builder estimates both and refuses packs over budget (see below).

### What 3-minute videos mean

Every frame of every video in the ride pack is in GPU memory while the guest has the pack. For 180 s:

| Frame size | fps | Frames | Approx. GPU memory |
|---|---|---|---|
| 256x144 | 10 | 1,800 | ~354 MB (too much) |
| 192x108 | 10 | 1,800 | ~199 MB |
| 192x108 | 8 | 1,440 | ~159 MB |
| 160x90 | 10 | 1,800 | ~138 MB |
| 128x72 | 10 | 1,800 | ~88 MB |

So a full 3-minute video at a sharp resolution doesn't fit a safe budget. Ways to fit it, in order of preference:
1. **Lower res/fps for long videos** (around 160x90 at 10 fps, ~140 MB). On a screen a few blocks wide, viewed
   from a queue, this looks closer to map-screen quality than it sounds, and it's free of dithering.
2. **Hold frames:** title cards, slow pans and talking-head shots repeat frames. The builder dedupes identical
   or near-identical consecutive frames (perceptual diff threshold) and stores only unique ones, so real
   memory is often well below the table. The spike will measure this on your actual footage.
3. **Split by area:** if a ride has a long pre-show video and separate ride videos, the queue pack and the
   ride pack can be separate overlays swapped at the pre-show exit (one extra reload, at a calm moment).

Budget per ride pack becomes **~150 MB estimated GPU memory**, checked by the builder after dedupe. The spike
decides whether that is safe on a low-end PC; if not, we lower it.

Cheaper option for ambient loops: an animated texture (`.png.mcmeta`) keeps only one frame in the atlas and
animates on the client with zero packets, but it can't be started, paused or synced. Good for idle loops on
queue TVs; offered as `mode: ambient` in `pack.yml`.

## 10. Build order (after approval)

0. **Spike (1-2 days):** hand-made overlay pack with 300 frames on a test ride. Use a real 3-minute video. Measure reload time, frame dedupe savings, real GPU
   memory (F3 + a profiler), atlas behavior, and confirm range_dispatch frame switching looks clean at 15 fps.
   The budget numbers above get corrected from this.
1. Pack builder (`/screen pack build`) + manifest + hashing + budget check.
2. `PackSessionManager`: send/remove, status events, retries, grace period, zones, commands.
3. `PackScreen` backend: placement at any angle, per-player visibility (hidden until the pack loads).
4. Playback on the shared wall clock, groups, pause/seek, cues, audio hooks.
5. Public API + events, README update, example for DHSRides.
   (WorldGuard zone triggers land in step 2.)
6. Load test with bots or a full room: `/mspt`, bandwidth, client FPS.

## 11. Open questions

- Which resolution/fps you're happy with for the 3-minute videos, after seeing the spike on real footage.
- Name of the GitHub repo for packs (and whether the plugin should publish releases itself later).

## 12. Results so far (2026-12-08)

- tot_preshow.mp4 (93 s, 10 fps, 922 frames): dedupe at 1.5 merges 16%. 256x144 = 25 MB zip / ~145 MB GPU;
  192x112 = 16 MB zip / ~84 MB GPU. Builds take ~30 s and give the same hash every time.
- Frame sizes must be multiples of 16 (otherwise the whole block atlas loses mipmap levels), so 160x90 and
  192x108 from the earlier tables became 160x96 and 192x112.
- Not measured yet (needs a real client): reload time when the pack is added/removed, real GPU memory, whether
  frame switching looks clean at 10-15 fps. That is the first in-game test.
