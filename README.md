# UMod 64-bit

Build scripts that port **Piano Tiles 2: UMod 1.9b** onto the official 64-bit
**Piano Tiles 2 3.1.0.1132** engine so it runs on 64-bit-only phones (tested on a
Galaxy S24 Ultra, One UI 8.5 / Android 16), with a 120 Hz speed fix and a decluttered UI.

`UMod 1.9b.apk` is included in this repo as a mirror. Supply `piano-tiles-2-3-1-0-1132.apk`; the scripts rebuild the result.

## Build

Requirements (macOS): Python 3 (+ Pillow for competitive mode), Android SDK build-tools 37.0.0,
JDK 25 (Homebrew `openjdk@25`).

```bash
tools/build.sh piano-tiles-2-3-1-0-1132.apk "UMod 1.9b.apk" out.apk normal         # original look
PYTHON=venv/bin/python tools/build.sh ... out.apk dark                               # competitive mode, preset
PYTHON=venv/bin/python tools/build.sh ... out.apk 000000:101018 ff8800               # custom board bg (top:bottom) + tile
```

Competitive presets: `light` (default: cool gray board, black tiles), `paper` (white board, near-black tiles),
`dark` (black board, cyan tiles), `neon` (black board, magenta tiles), `amber` (black board, amber tiles),
`slate` (dark slate board, white tiles).

Normal and competitive builds are signed with the same key, so switching is just installing the other APK:
it updates in place and keeps your progress.

| Input | SHA-256 |
|---|---|
| `piano-tiles-2-3-1-0-1132.apk` | `c60889a5cc2c05eb9304d2823ef653d4b159b381c42cf607a417a0af7da45826` |
| `UMod 1.9b.apk` | `3b8d8e910f2780da8ec8801eb838ca9e6ccfbe41116036889676f267bf708741` |

The first build creates a signing key at `tools/umod-port.jks` (+ `.pass`). Keep it and
reuse it: an APK signed with a different key will not install over the existing app.
Never commit it (`.gitignore` blocks it).

## What the build does

1. **`merge_umod.py`**: official 3.1.0.1132 APK as the base, plus UMod's ~1,815 extra song
   charts, piano samples, previews and cover art, and its song tables merged row by row
   (padded to 3.1.0.1132's newer columns). Engine-coupled files (UI layouts, shaders,
   lucky-wheel and font tables) stay official.
2. **`declutter_assets.py`**: promotional banners off (`banner.csv` counts set to 0),
   check-in icon made transparent, red notification dots made transparent.
3. **`patch_120hz.py`**: `BattleMainLayer::update(dt)` replaced the engine's real frame
   time with a constant 1/60 s, so the game ran 2x fast at 120 Hz. Patched to use the real
   dt (capped at 1/30 s), plus one per-frame timer. 5 instructions.
4. **`patch_declutter.py`**: the UI factory (`0xccc53c`, a switch on UI id) returns
   `nullptr` for promotional, ad and purchase widgets (daily mission and check-in screens,
   ad/VIP/first-charge/remove-ads/event/try-buy cards, cross-promotion), as it already
   does for unknown ids.
   It also makes the native `canShow...` ad queries (result card, watch-ad buttons, banners, interstitials,
   splash ads) return false and removes the result-screen "Remove interstitial / Buy" card
   (`UIResult` / `UINewGuideResult`).
5. **`modernize_assets.py`** (competitive mode, skipped for `normal`): one flat, calm board color for the
   whole song instead of the 5 cross-fading bokeh backgrounds; bubbles, snow, speed lines and speed flash
   removed; tiles recolored to the theme; the animated nebula behind all menus (`fadedTitleBG.fsh`) becomes
   a flat dark gradient; the wavy pastel song cards become flat cards.
6. zipalign (16 KB) + apksigner (v1/v2/v3).

Every binary patch checks the original instruction first and refuses any other build.

`tools/re/` holds the small reverse-engineering helpers used to find these
(`xref.py`: class -> vtable -> constructor -> callers; `vt.py`: vtable diffs).

## Versions

- `v1.1-declutter` (tag): UMod content on the 64-bit engine, 120 Hz fix, ad/promo/daily-mission UI removed.
  This is the restore point before the UI modernization work.
- `v1.2-comp` (tag): more ad removal, plus the competitive mode with themes / custom colors (`normal` keeps the original look).
