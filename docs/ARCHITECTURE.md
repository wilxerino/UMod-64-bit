# UMod frontend architecture

The original game is used only as a **playing engine** (tile spawning, input, timing, audio, score). Every
other screen (menu, song select, results, pause, options, skin editor, HUD) is ours, in the spirit of osu!:
fast, dense, dark, customisable, keyboardless. No mascots or anime art.

```
shell/   Java, no AndroidX, no XML resources, minSdk 21. Becomes classes3.dex.
  umod.app.UmodActivity  extends com.cmplay.tile2.ui.AppActivity; the launcher. One window: the engine's
                         GLSurfaceView at the bottom, our view tree above it. While a song plays, only the
                         HUD (transparent) is above the engine. Engine menus are never visible.
  umod.engine.Engine     the only class that touches native code (contract below)
  umod.ui.*              screens and widgets, custom Views drawn on hardware-accelerated Canvas
  umod.skin.*            Skin model (JSON), SkinCompiler (skin -> engine override files), SkinStore
  umod.song.*            song index, local scores, chart parsing, preview playback, imported songs, MIDI search
  umod.make.*            file -> notes -> beats -> charts, see Imported songs
native/  libumod.so (arm64, C++). Loaded by NativeBackend after libcocos2dcpp.so. Finds the engine by build id
         8de1ce7823e80b309738dce8481856336c476837 and refuses to hook anything else.
tools/   build pipeline and RE helpers
```

## Engine contract

`umod.engine.Engine` documents the calls. `NativeBackend` implements them with `libumod.so`; `shell/mock` has a fake one,
so the UI also runs as a small stand-alone app without the game. State is polled every frame; there are no native upcalls.

- `play(mid, chart, rows)` plays an imported chart file with its own tempo; see Imported songs.
- `play(mid)` starts any song at once, also from inside another one. Locks, lives, currency, login and network play no part.
- A normal run ends about a second after the song's last tile, or on a miss. The original's bonus round (tiles worth
  in-game money) is left out.
- With the flag `revive`, a miss freezes the board and calls `onMissed` instead; `revive(true)` posts the engine's own
  `observer_keepgame`, `revive(false)` ends the run. The shell offers it for 5 seconds and records the run at its first revive.
- `quit()` ends the run without a result: the state goes idle and there is no `onFinished`.
- Flags: `endless` (the song repeats for crowns until a miss), `autoplay` (perfect play), `noEffects` (default; without it
  the engine shows its own themes and changes backgrounds), `hideEngineHud` (default).
- `setTileSpeed` makes rows taller or lower, so that tiles pass faster or slower while the song keeps its speed. Tap tiles
  stay a quarter of the screen high; only the distance between them and the length of holds change. Below 1x a tile is taller
  than its row, so the board hangs lower and touches are matched to the tile that is seen. The engine
  divides the screen by a whole number of rows; `freeRows` turns that into a float everywhere.
  The engine keeps finished rows for the next board; those made for another height are deleted. The distance above a tile where a
  tap still counts for it is scaled along with the rows.
- `setSpeed` scales song time, `setLaneLines` and `setHoldLabel` cover the two board elements that are not images.
- `State.tps` is measured from the board's scrolling and `State.progress` from the chart's tile counts: both are exact.

How the library hooks the engine is described in `native/umod.cpp`; `docs/BOARD.md` has the engine facts behind it.

## Skins

`filesDir/umod/skins/<id>/skin.json` plus optional images. Built-in presets ship in `assets/umod/skins/`.
The preset Original leaves the game's own board art in place.
The skin covers both the board (tiles, hold tiles, board background, lane lines, hit/miss colours, effects) and
our UI (accent, surfaces, corner radius, density, HUD element positions/sizes/colours/visibility).
`SkinCompiler` renders a skin into engine override files, off the main thread, into a temp dir that is then
swapped in. Skins export/import as a zip through the system file picker (no storage permission); treat imported
zips as untrusted (path traversal, size and count limits, image bounds).

## Imported songs

`Importer` (Android: files, decoding, threads) runs `Maker` (plain Java, so `tools/audio_bench` measures the same code on a
PC). MIDI: `Midi` -> `Beats` when the notes ignore the file's own tempo map -> `Parts` (finds the tune among the instruments
and thins the rest out; files with only a piano stay as they are) -> `Charter`. Recordings: `Sound` (any format
the phone decodes, to 22 kHz mono) -> `Listen` (which notes sound) -> `Voices` (tune, bass, filling) -> `Beats` ->
`Arranger` (a piano arrangement) -> `Charter`. A `Charter` makes one difficulty: a tile track with the notes to tap and a
second track that plays by itself. Finished imports live in `filesDir/umod/imports/ID/`; ids from 2,000,000 up, scores per level.

The engine only starts songs from its tables, so an import plays in place of a host song with a steady 8 rows/s: the
library hands out the import's chart when the host's is read, marks the engine's two caches of it as outdated, and scales
time by the import's tempo curve. See `Request`, `startSong` and `h_songRows` in `native/umod.cpp`.

## Network

`MidiSites` searches two sites and downloads single files, only when the player asks. The INTERNET permission this needs
would also let the original game reach its servers, so `MidiSites.guard` sends every other Java connection to a dead proxy
and `goOffline` in the library makes the engine's sockets and name lookups fail as they do without the permission.

## Song index

`tools/song_index.py` generates `assets/umod/songs.json` at build time from the merged tables and charts, so the
app never parses 1,800 charts at runtime.
