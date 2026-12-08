# Plan: from screens to scenes (MWScenes, formerly MWscreens)

Status: **draft for review, 2026-12-08. Nothing is implemented yet.**

Decided (Dylan, 2026-12-08):
- The plugin is renamed **MWScenes** (section 9 has what the rename touches).
- Props change **real blocks** by default (everyone sees them; the scene restores them).
- **TrainCarts 2.0.4** is the version on the server.
- Audio is **OpenAudioMc**, usually played **by region**.
- **Ride techs get full control**: play, stop, edit, prop capture and reload.
Target: Spigot 1.21.4 API (runs on Paper), same jar as today.

Companion files in this folder:
- `example-scene-tot_preshow.yml`: the example scene, a full preshow (screens, audio, lights, blocks, effects).
- `scene-gui-mockup.png`: the chest GUI screens, rendered. The same layouts are in section 7 as text.

## 1. Goal

Turn MWscreens (renamed MWScenes) from a screen plugin into a **scene plugin**. Admins and ride techs build scenes (a timeline
of screen playback, audio, lights, blocks and effects), trigger them, and edit them from a chest GUI or a YAML
file.

Everything is organized as:

```
Ride (or later: Event)          tot
 ├─ Screens                     tot_tv1, tot_tv2, ...   (already exist today)
 ├─ Props                       library_lights, elevator_doors, ...  (named block groups with saved states)
 └─ Scenes                      tot_preshow, ...
      ├─ Triggers               worldguard / location / command / traincarts / api
      ├─ Audience               who gets per-player effects (region, radius, train)
      └─ Timeline               at 0s do X, at 4.5s do Y, ...
```

Rules we keep from today:
- **Screens stay usable on their own.** `/screen ...`, the screen API and `ride.yml` keep working exactly as
  they do now. A scene only *calls* screens; it never owns them.
- **Performance first.** A ride with no running scene costs nothing per tick. A running scene costs one array
  lookup per tick plus whatever its actions do at that moment.
- **Version 1 is ride scenes only** (preshows and in-ride scenes). Non-ride events like a firework show come in
  phase 4, but the data model leaves room for them from day one.

## 2. Concepts

| Term | Meaning |
|---|---|
| **Ride** | The existing `rides/<id>/` folder. Gains `scenes/` and `props.yml`. Later an **Event** is the same thing with `type: event` and no ride pack. |
| **Scene** | One YAML file in `rides/<ride>/scenes/<scene>.yml`. Has triggers, an audience, run rules and a timeline. |
| **Timeline** | A list of actions, each with a start time (`at`). Times are relative to scene start: `12.5s`, `250t` (ticks) or `1:02.5`. |
| **Action** | One thing that happens: `screen`, `audio`, `sound`, `prop`, `blocks`, `light`, `particles`, `potion`, `firework`, `title`, `command`, `wait-for`, `scene`. |
| **Prop** | A named group of blocks with named states (for example `library_lights` with `on`, `dim`, `off`). Captured in-game from a WorldEdit selection, so nobody types coordinates. |
| **Trigger** | What starts a scene: WorldGuard region, location (box or radius), command, TrainCarts sign, API call. Several per scene. |
| **Audience** | The players a scene targets for per-player effects (titles, audio, previews): players in a region, in a radius, on a train, or everyone nearby. |
| **Run** | One playing instance of a scene. Has its own clock, can be paused, stopped, or skipped forward. |

## 3. File layout

```
plugins/MWScenes/                (moved from plugins/MWscreens on first start)
  config.yml                    (+ a new scenes: section)
  screens.yml, pack-screens.yml (unchanged)
  videos/                       (unchanged)
  rides/
    tot/
      ride.yml                  (unchanged; still drives the ride pack)
      props.yml                 (new: captured block groups and their states)
      scenes/
        tot_preshow.yml         (new)
      frames/, build/           (unchanged)
  events/                       (phase 4: firework shows etc., same scene format)
```

One file per scene keeps GUI saves small, makes diffs readable, and lets two techs edit two scenes without
stepping on each other. Spigot 1.21's YAML keeps comments when saving, so hand-written notes survive GUI edits.

## 4. How a scene runs (and why it is cheap)

1. **Load / compile.** On load (or `/scene reload`, or a GUI save) each scene file is parsed into an immutable
   `CompiledScene`: actions sorted by start tick in a flat array, props resolved to block arrays, screens and
   videos checked to exist. Mistakes are reported once at load time with file and line, never mid-show.
2. **One shared ticker.** A single 1-tick repeating task walks all running scenes. Each run keeps an index into
   its sorted array and fires every action whose tick has come. No per-action `BukkitRunnable`s, no scheduler
   spam. When nothing is running the task does nothing (or is cancelled entirely).
3. **Wall clock, like the videos.** A run's time comes from `System.nanoTime()` (the same approach as video
   playback), so a lag spike drops work into the next tick instead of letting the scene drift away from audio
   and video.
4. **Block work is batched.** Block and light changes collected in a tick are applied together. Props are
   real blocks by default. The optional per-player ("fake") mode, also used by `/scene preview`, uses one `Player#sendBlockChanges(Collection<BlockState>)` call per viewer. Real changes are
   capped by `scenes.max-blocks-per-tick` and spread over the next ticks if a prop is huge.
5. **Restore on stop.** Real block changes record the original state once, so `stop`, a crash-stop on disable,
   or `reset-on-stop: true` puts the room back. Fake blocks are simply resent from the real world.
6. **Triggers cost nothing while idle.**
   - WorldGuard: reuses the region polling the ride packs already do (`tickZones`, every 10 ticks), so it adds
     no extra lookups.
   - Location: trigger boxes are indexed by chunk; `PlayerMoveEvent` only checks when the player changes block,
     and only against boxes in that chunk.
   - TrainCarts: a registered sign action. It is event-driven, no polling at all.
   - Command / API: direct calls.

## 5. YAML format (summary)

The full annotated example is `example-scene-tot_preshow.yml`. Short version:

```yaml
display-name: "Library Preshow"
kind: preshow                      # preshow | ride-scene (a label, plus sensible defaults)
anchor: { world: world, x: 1203, y: 64, z: -455 }   # optional: makes coordinates relative

audience: { region: tot_preshow_room }
run:      { concurrency: ignore, cooldown: 15s, reset-on-stop: true }

triggers:
  - { type: worldguard, region: tot_preshow_room, on: occupied, min-players: 1, delay: 8s }
  - { type: command }              # always on: /scene play tot tot_preshow

timeline:
  - { at: 0s,    do: prop,   prop: library_lights, state: dim, fade: 2s }
  - { at: 2s,    do: screen, screens: [tot_tv1, tot_tv2], play: tot_preshow }
  - { at: 2s,    do: audio,  sound: tot_preshow }
  - { at: 41.5s, do: light,  prop: lightning, flash: 3, interval: 3t }
```

Concurrency options for a scene that is triggered while already running: `ignore` (default), `restart`,
`queue` (start when the current run ends), `parallel` (rare: e.g. one run per train).

## 6. Commands and permissions

New command `/scene` (alias `/scenes`). `/screen` is unchanged.

| Command | What it does |
|---|---|
| `/scene` | Opens the GUI (rides list) |
| `/scene list [ride]` | Rides, scenes, and which are running |
| `/scene play <ride> <scene> [at <time>]` | Start a scene (respects concurrency rules; `--force` ignores cooldown) |
| `/scene stop <ride> [scene]` | Stop one scene, or every scene in the ride (ride tech "e-stop") |
| `/scene pause\|resume <ride> <scene>`, `/scene seek <ride> <scene> <time>` | Control a run, including its screens and audio |
| `/scene preview <ride> <scene>` | Run it for you only: blocks shown only to you (the world is not changed), your audio, no commands |
| `/scene info <ride> <scene>` | Triggers, length, last run, current time, audience size |
| `/scene prop capture <ride> <prop> <state>` | Save the blocks in your WorldEdit selection as a prop state |
| `/scene prop set <ride> <prop> <state>` | Put a prop in a state by hand (for testing) |
| `/scene edit <ride> <scene>` | Open the timeline editor |
| `/scene reload [ride]` | Re-read scene and prop files |

Permissions (ride techs get full control, so there is one main node):
- `mwscenes.use`: everything in `/scene` and `/screen`: play, stop, edit, GUI, prop capture, reload.
  Give it to ride techs and admins, e.g. `lp group ridetech permission set mwscenes.use true`.
- `mwscenes.stopall`: the global "Stop ALL" button across every ride (separate only so it can be held back
  if you ever want to; ops and ride techs can have it too).
- The old `mwscreens.use` keeps working as an alias for one release.

API (same style as today, returns `null` on success or an error string):

```java
SceneManager scenes = MWScenes.api().scenes();
scenes.play("tot", "tot_preshow");                  // like the command
scenes.play("tot", "tot_preshow", SceneContext.ofPlayers(group));          // custom audience
scenes.stop("tot", "tot_preshow");
scenes.isRunning("tot", "tot_preshow");
scenes.signal("tot", "doors_open");                  // releases a wait-for in any running scene
```

Events: `ScenePlaybackEvent` (START, STOP, FINISH, PAUSE, RESUME, SEEK, MARKER) and `SceneTriggerEvent`
(cancellable, fired before a trigger starts a scene, so DHSRides or another plugin can veto it).

## 7. GUI

Everything is a chest GUI (no client mods). Number and text fields use an anvil input or a chat prompt.
The rendered version is `scene-gui-mockup.png`.

**7.1 Rides** (`/scene`, 6 rows)
```
┌─────────────────────────────────────────────┐
│ MWScenes › Rides                            │
├────┬────┬────┬────┬────┬────┬────┬────┬────┤
│ToT │Rock│Spl │ ...│    │    │    │    │    │   one item per ride (green glow = a scene is running)
│ ●2 │    │    │    │    │    │    │    │    │
├────┼────┼────┼────┼────┼────┼────┼────┼────┤
│    │    │    │    │    │    │    │    │    │
├────┴────┴────┴────┴────┴────┴────┴────┴────┤
│ [Events: phase 4]              [New ride]  │
│ [Stop ALL]       [Reload]        [Close]   │
└─────────────────────────────────────────────┘
```

**7.2 Ride: Tower of Terror** (6 rows)
```
 Row 1  [Ride info]  [Pack: LOADED 12 guests]  [Screens (4)]  [Props (6)]  ......  [E-STOP ride]
 Row 2  ── Scenes ──────────────────────────────────────────────────────────────────────────
 Row 3  [tot_preshow ▶ 0:41/1:42]  [+ New scene]
 Row 4  (more scenes / paging)
 Row 6  [◀ Back]                     [Reload ride]                                [Close]
```
Left click a scene: open the timeline editor. Right click: play / stop. Shift-right click: preview for me only.

**7.3 Scene editor: tot_preshow** (6 rows: the timeline)

Columns are time slots (zoomable: 1 slot = 0.5 s, 1 s, 5 s or 10 s). Rows are tracks.
```
            0:00  0:05  0:10  0:15  0:20  0:25  0:30  0:35      (zoom: 5 s per slot)
 Screens    [▶tv1]  ·     ·     ·     ·     ·     ·     ·
 Audio      [♫ns ]  ·     ·     ·     ·     ·     ·     ·
 Lights     [dim ]  ·     ·     ·     ·     ·     ·     ·
 Blocks      ·     ·     ·     ·     ·     ·     ·     ·
 Effects     ·     ·     ·   [✦fog]   ·     ·     ·     ·
 Controls   [◀◀][◀][▶ Play][■][▶▶][🔍 Zoom][+ Action][💾 Save][◀ Back]
```
- Click an action item: open the **action editor** (time, target, options, delete, duplicate).
- Click an empty slot: add an action at that time on that track.
- Shift-click an item, then click a slot: move it in time.
- Tracks beyond the window: `◀◀ / ▶▶` page through time. A slot holding several actions shows a bundle icon
  with a count; clicking it lists them.

**7.4 Action editor** (3 rows), e.g. a screen action
```
 [Time: 2.0s]  [Type: screen]  [Screens: tot_tv1, tot_tv2]  [Video: tot_preshow]  [Loop: off]
 [Start at: 0s] [Sync group: on]  ...
 [🗑 Delete]   [⧉ Duplicate]   [▶ Test this action]                            [✔ Done]
```

## 8. Phases

Each phase ends with something usable in-game. Rough size is for one developer.

### Phase 0: groundwork (small, no visible change)
- **Rename to MWScenes**: `plugin.yml` name, main class `capen.dev.mwScenes.MWScenes`, artifactId and jar
  name, data folder `plugins/MWScenes/` (copied from `plugins/MWscreens/` on first start, the same way the
  DHSAttractions import works today), permission `mwscenes.use`, command `/scene` added, `/screen` kept.
- Keep a small `MWScreens.api()` shim (deprecated) so DHSRides keeps compiling; DHSRides switches its
  `softdepend` to `MWScenes`.
- Move code into clear packages (`screen.map`, `screen.pack`, `scene`).
- Shared `Clock` used by video playback and scenes.
- `Ride` model gains `scenes/` and `props.yml` loading (empty is fine).
- **Done when:** the renamed plugin starts with the old screens, videos and ride packs intact and plays them
  exactly as now; `mvn package` builds `MWScenes-<version>.jar`.

### Phase 1: scene engine + YAML + commands (the core of v1)
- Scene loader and compiler with clear load-time errors.
- Shared ticker, runs, pause/resume/seek/stop, restore on stop.
- Actions: `screen` (play/stop/still/pause/move/rotate/resize/show/hide on map and pack screens), `audio`
  (OpenAudioMc, by region by default: the audience region, or any region the action names; sent through a
  command template in `config.yml` so the exact OpenAudioMc syntax is set once), `sound` (vanilla), `prop`,
  `blocks`, `light` (flash/flicker of a prop), `particles`, `title` / `actionbar` / `chat`, `potion`, `command`,
  `wait-for` (pauses until a signal), `scene` (start another scene), `marker` (fires an event for other plugins).
- Triggers: `command` and `api`.
- Props: capture from WorldEdit selection, states; real blocks by default (`mode: fake` optional per prop).
- `/scene` commands (section 6, without the GUI), API, events.
- **Done when:** `tot_preshow` from the example file runs end to end from `/scene play tot tot_preshow`.

### Phase 2: triggers and audiences
- `worldguard` trigger: `enter`, `occupied` (with `min-players`), `leave`, with `delay` and cooldown.
- `location` trigger: box or radius, chunk-indexed.
- `traincarts` trigger (TrainCarts 2.0.4, soft dependency): a TrainCarts sign action (`[train]` sign, line 2 `scene`, line 3 `<ride> <scene>`),
  audience = that train's passengers. Soft dependency: only loaded when TrainCarts is installed.
- Audience modes: region, radius, train, players given by the API.
- Concurrency: ignore / restart / queue / parallel; `SceneTriggerEvent` for vetoes.
- **Done when:** walking into the preshow room starts the preshow, and a TrainCarts sign can fire it too.

### Phase 3: GUI editor
- Rides list, ride menu, scene list, timeline editor, action editor (section 7).
- Preview for me only; test a single action.
- Save back to YAML (keeps comments), with a `.bak` of the previous version.
- Live view: running scenes show a moving playhead in the timeline.
- **Done when:** a ride tech can build a short scene from nothing without touching a file.

### Phase 4: events (non-ride), e.g. a firework show
- `events/<id>/` with `type: event`: same scene format, no ride pack, no WorldGuard pack regions.
- `firework` action with saved firework presets (shape, colors, fade, flight time, launch position from a
  prop of launch points), plus `beam`/`spotlight` style display-entity effects.
- `schedule` trigger: times of day (server time zone), e.g. nightly show at 21:00.
- Big-audience care: per-player effects only for players in range, particle and firework budgets per tick.
- **Done when:** a nightly firework show runs on a schedule with music.

### Phase 5: show control and polish
- Ride ops panel: one GUI page per ride with status, e-stop, "reset ride" (restore all props).
- Logs of who started/stopped what; `/scene history <ride>`.
- Timeline import/export (copy a scene to another ride), templates.
- Optional: a web or text-based timeline export for planning long shows.

## 9. Decisions and what they change

1. **Name: MWScenes.** Done in phase 0. Everything moves to `plugins/MWScenes/` automatically on first start;
   nothing is deleted from the old folder. DHSRides needs a one-line `softdepend` change and can keep calling
   the old API until it is updated.
2. **Real blocks.** Every guest sees prop changes, and the scene restores them on finish, stop, or plugin
   disable. If the server crashes mid-scene, the next start restores props from a small `pending-restore.yml`
   written when a run begins. `mode: fake` stays available per prop for effects only the audience should see.
3. **TrainCarts 2.0.4.** The sign action and train-passenger audience are built against this version and
   only load when TrainCarts is installed.
4. **OpenAudioMc by region.** The `audio` action plays to everyone in a WorldGuard region (the scene's
   audience region unless the action names another). Pause, seek and stop on the scene are passed on to the
   audio.
5. **Ride techs have full control** with `mwscenes.use` (section 6).

Still open: none blocking phase 0.
