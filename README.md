# UMod 64-bit

**Piano Tiles 2: UMod 1.9b** for 64-bit-only Android phones, with its own interface. The official 64-bit engine
(3.1.0.1132) plays the songs; the menu, song select, mods, HUD, pause, results, options and skins are a new app around
it, in the spirit of osu!. No ads, no login, no lives, every song unlocked, correct speed at 120 Hz.

It also makes songs: **Import a song** (the + in song select) turns a MIDI file or a recording into a piano chart with
its own difficulty levels. This happens on the phone. MIDI holds the exact notes and works best; from a recording the notes
are worked out by listening. MIDI files can also be found inside the app, on bitmidi.com and midisfree.com. That search is
the only thing the app uses the internet for; the original game's own connections stay blocked.

The result is one ordinary APK: install it and play. The scripts here are only needed to build it.

## Build

Works on Windows (Git Bash), macOS and Linux. Needs:

- Python 3.9+
- JDK 17 or newer
- Android SDK: Build-Tools and a platform (`android-34` or newer)
- Android NDK, only to change `native/` (a prebuilt library is included)

`UMod 1.9b.apk` is in this repo as a mirror; supply the official `piano-tiles-2-3-1-0-1132.apk` yourself.

```bash
tools/build.sh piano-tiles-2-3-1-0-1132.apk "UMod 1.9b.apk" out.apk
```

### The classic version

`classic` builds the game with its original interface, minus ads and promotions, optionally with a flat competitive theme
(`light`, `paper`, `dark`, `neon`, `amber`, `slate`, or your own colours as `TOP[:BOTTOM] TILE`; themes need `Pillow`):

```bash
tools/build.sh piano-tiles-2-3-1-0-1132.apk "UMod 1.9b.apk" out.apk classic
PYTHON=venv/bin/python tools/build.sh piano-tiles-2-3-1-0-1132.apk "UMod 1.9b.apk" out.apk classic dark
PYTHON=venv/bin/python tools/build.sh piano-tiles-2-3-1-0-1132.apk "UMod 1.9b.apk" out.apk classic 000000:101018 ff8800
```

The new version has its own application id (`com.umod.tilesapp`), so it installs next to classic UMod or the original
game and leaves their progress alone.

## Input APKs

| File | SHA-256 |
|---|---|
| `piano-tiles-2-3-1-0-1132.apk` | `c60889a5cc2c05eb9304d2823ef653d4b159b381c42cf607a417a0af7da45826` |
| `UMod 1.9b.apk` *(included)* | `3b8d8e910f2780da8ec8801eb838ca9e6ccfbe41116036889676f267bf708741` |

> **Signing key:** The first build generates `tools/umod-port.jks` (and `.pass`). Keep and reuse it for future builds so updates install over your existing app. Never commit it (`.gitignore` excludes it).

## How it works

`docs/ARCHITECTURE.md` describes the app (`shell/`, Java) and the library that drives the engine (`native/`, C++);
`docs/BOARD.md` lists what is known about the engine's board. The build itself:

1. **`tools/merge_umod.py`** — Uses official `3.1.0.1132` as the base and merges UMod's ~1,815 extra song charts, piano samples, previews, cover art, and CSV tables row by row (keeping engine-coupled UI layouts, shaders, and font tables official).
2. **`tools/declutter_assets.py`** — Disables promo banners (`banner.csv`) and blanks the check-in icon and red notification dots.
3. **`tools/patch_120hz.py`** — Patches 5 ARM64 instructions in `BattleMainLayer::update(dt)` (and one frame timer) so gameplay uses real frame delta time (capped at `1/30 s`) instead of a hardcoded `1/60 s` step that ran 2× fast at 120 Hz.
4. **`tools/patch_declutter.py`** — Patches the UI factory (`0xccc53c`) to skip promo/ad/purchase dialogs (daily missions, check-in, VIP/remove-ads/event cards), forces native `canShow...` ad queries to return `false`, and hides result-screen ad/buy cards.
5. **`tools/modernize_assets.py`** *(`classic` with a theme only)* — Replaces bokeh backgrounds with a flat board gradient, clears floating particles/speed effects, recolors tiles, and flattens menu cards/nebula.
6. **`tools/build.py`** — Runs the steps above, compiles `shell/`, adds it to the game (`patch_dex.py`, `patch_manifest.py`), and leaves the original trackers and permissions out. The one permission is internet, for the MIDI search.
7. **`zipalign` (16 KB) + `apksigner`** — Aligns for Android 15/16 16 KB page sizes and signs (v1/v2/v3).

Every binary patch verifies the original ARM64 instruction before writing and aborts on any mismatched build. Reverse-engineering helpers used to locate vtables and call sites live in `tools/re/` (`xref.py`, `vt.py`).

## Tags

- **`v1.1-declutter`** — 64-bit UMod port, 120 Hz fix, and ad/promo/daily-mission removal.
- **`v1.2-comp`** — Expanded ad removal and optional competitive board/tile themes.
