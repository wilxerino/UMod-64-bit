# UMod 64-bit

Build scripts that port **Piano Tiles 2: UMod 1.9b** onto the official 64-bit **Piano Tiles 2 3.1.0.1132** engine so it runs on 64-bit-only Android phones (tested on Galaxy S24 Ultra, One UI 8.5 / Android 16), with a **120 Hz speed fix** and **ad/promo removal**.

`UMod 1.9b.apk` is included in this repo as a mirror. Supply the official `piano-tiles-2-3-1-0-1132.apk` and run the build script to produce a signed 64-bit APK.

## Requirements (macOS)

- Python 3 *(plus `Pillow` only if building an optional competitive theme)*
- Android SDK Build-Tools `37.0.0` (`zipalign`, `apksigner`)
- JDK 25 (Homebrew `openjdk@25`)

## Build

```bash
# Default build: original Piano Tiles 2 look + UMod songs + 120 Hz fix + ad/promo removal
tools/build.sh piano-tiles-2-3-1-0-1132.apk "UMod 1.9b.apk" out.apk
```

### Optional competitive themes

You can optionally flatten the board/menus and recolor tiles using a preset (`light`, `paper`, `dark`, `neon`, `amber`, `slate`) or custom hex colors (`TOP[:BOTTOM] TILE`):

```bash
PYTHON=venv/bin/python tools/build.sh piano-tiles-2-3-1-0-1132.apk "UMod 1.9b.apk" out.apk dark
PYTHON=venv/bin/python tools/build.sh piano-tiles-2-3-1-0-1132.apk "UMod 1.9b.apk" out.apk 000000:101018 ff8800
```

Both normal and themed builds use the same signing key, so switching updates in place and keeps your progress.

## Input APKs

| File | SHA-256 |
|---|---|
| `piano-tiles-2-3-1-0-1132.apk` | `c60889a5cc2c05eb9304d2823ef653d4b159b381c42cf607a417a0af7da45826` |
| `UMod 1.9b.apk` *(included)* | `3b8d8e910f2780da8ec8801eb838ca9e6ccfbe41116036889676f267bf708741` |

> **Signing key:** The first build generates `tools/umod-port.jks` (and `.pass`). Keep and reuse it for future builds so updates install over your existing app. Never commit it (`.gitignore` excludes it).

## How it works

1. **`tools/merge_umod.py`** — Uses official `3.1.0.1132` as the base and merges UMod's ~1,815 extra song charts, piano samples, previews, cover art, and CSV tables row by row (keeping engine-coupled UI layouts, shaders, and font tables official).
2. **`tools/declutter_assets.py`** — Disables promo banners (`banner.csv`) and blanks the check-in icon and red notification dots.
3. **`tools/patch_120hz.py`** — Patches 5 ARM64 instructions in `BattleMainLayer::update(dt)` (and one frame timer) so gameplay uses real frame delta time (capped at `1/30 s`) instead of a hardcoded `1/60 s` step that ran 2× fast at 120 Hz.
4. **`tools/patch_declutter.py`** — Patches the UI factory (`0xccc53c`) to skip promo/ad/purchase dialogs (daily missions, check-in, VIP/remove-ads/event cards), forces native `canShow...` ad queries to return `false`, and hides result-screen ad/buy cards.
5. **`tools/modernize_assets.py`** *(optional, skipped on default build)* — Replaces bokeh backgrounds with a flat board gradient, clears floating particles/speed effects, recolors tiles, and flattens menu cards/nebula.
6. **`zipalign` (16 KB) + `apksigner`** — Aligns for Android 15/16 16 KB page sizes and signs (v1/v2/v3).

Every binary patch verifies the original ARM64 instruction before writing and aborts on any mismatched build. Reverse-engineering helpers used to locate vtables and call sites live in `tools/re/` (`xref.py`, `vt.py`).

## Tags

- **`v1.1-declutter`** — 64-bit UMod port, 120 Hz fix, and ad/promo/daily-mission removal.
- **`v1.2-comp`** — Expanded ad removal and optional competitive board/tile themes.
