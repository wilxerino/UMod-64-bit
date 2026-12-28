# Board visuals: engine reference

Static analysis of arm64 `libcocos2dcpp.so`, build id `8de1ce78...` (cocos2d-x 3.4, gnustl). Addresses are file-relative virtual addresses; add the load base. Nothing here has been run on a device.

Confidence: **V** = read in the disassembly/decompile (or in the asset file), **I** = inferred. Unmarked rows are V.

`std::string` is the old COW type: one 8-byte pointer. Construct with `0x13dd478(out, cstr, alloc)`. Node vtable offsets used here: setVisible +0x160, isVisible +0x168, visit(renderer) +0x340, update +0x3c0, setOpacity +0x470, setColor +0x4a0.

## 1. Assets and frames

### Rules for the skin compiler

- Every tile is a plain sprite. There is **no 9-slice**. Sprites are stretched non-uniformly to the cell (`cellW/contentW`, `cellH/contentH`); long rows are stretched further by the row length. Borders and corners distort on a hold body.
- All frames in both atlases are untrimmed: offset 0, source size = frame size. `Rect` is the size of the upright frame. If rotated, the atlas region is `h x w` (swap it), stored turned 90 degrees clockwise (TexturePacker convention; rotating the crop 90 degrees counter-clockwise gave upright art).
- **Keep the plists, frame rects, and image sizes unchanged and only repaint the PNGs.** That is what makes the in-place reload in section 2 work.
- Tile colours come from the PNGs. The only direct setColor call in the row code (0x565000-0x5a5000) is 0x566594, on the "+N" label of accompaniment holds. Exceptions are listed under "Colours set in code".
- `slide_light.png` and `slide_tile_base.png` exist both in the atlas and as standalone files. The game draws the **standalone** files. Repaint those (repainting both is harmless).
- The original and UMod copies of `gameImage`, `UI/UIPlist` and `UI/Prop/Plist_particle_bgani` are equivalent: images in `gameImage` are byte-identical and the plists parse to the same data. Real differences: 22 re-encoded or changed images in `UI/UIBattle/Effect` (same sizes, contents not compared), `UI/Prop/image_props_finger.png` (156x200 vs 124x94), `Node_props_miss.csb`, `Node_props_ftue_finger.csb`; `UI/StarChest` is absent from UMod's copy, as are the two `Plist_guide_girl*` atlases.

### Atlas frames

`1` = `res/gameImage/1.png` (1024x1024), `Plist_2` = `res/gameImage/Plist_2.png` (736x486). x,y is the top-left corner in the atlas.

| Atlas | Frame | x,y | w x h (upright) | Rotated | Use |
|---|---|---|---|---|---|
| 1 | `1.png` | 546,244 | 134x240 |  | press animation step 1 (0-33 ms) |
| 1 | `2.png` | 544,2 | 134x240 |  | press step 2 |
| 1 | `3.png` | 842,758 | 134x240 |  | press step 3 |
| 1 | `4.png` | 706,758 | 134x240 |  | press step 4 (stays) |
| 1 | `black.png` | 622,622 | 134x240 | yes | initial frame of accompaniment nodes |
| 1 | `bonus_tile_life.png` | 516,486 | 134x240 | yes | no reference found |
| 1 | `bonus_tile_music.png` | 410,244 | 134x240 |  | bonus tile default (0x4fbf34) |
| 1 | `bonus_tile_music2.png` | 408,2 | 134x240 |  | no reference found |
| 1 | `dot.png` | 89,986 | 30x30 |  | accompaniment dots (x10) |
| 1 | `dot_light.png` | 331,950 | 60x60 |  | `dot_accompaniment.csb`, `Node_baolie_animation.csb` |
| 1 | `img_baolie.png` | 2,2 | 268x330 |  | burst hexagon |
| 1 | `img_baolie_icon.png` | 393,950 | 56x56 |  | `Node_baolie_animation.csb` |
| 1 | `img_baolie_title.png` | 570,758 | 134x240 |  | burst child tiles (x20) |
| 1 | `long_finish.png` | 2,334 | 134x474 |  | hold after completion |
| 1 | `long_head.png` | 138,334 | 134x324 |  | hold head (lower part, over body) |
| 1 | `long_head_purple.png` | 2,810 | 134x324 | yes | accompaniment-hold head |
| 1 | `long_head_purple_1.png` | 380,622 | 134x240 | yes | no reference found |
| 1 | `long_light.png` | 818,242 | 134x218 |  | leading cap of the fill |
| 1 | `long_tap2.png` | 274,486 | 134x240 | yes | hold body |
| 1 | `long_tilelight.png` | 816,2 | 134x238 |  | hold fill while pressed |
| 1 | `mark.png` | 2,946 | 74x85 | yes | ring on accompaniment tile |
| 1 | `purple_long_light.png` | 758,482 | 134x238 | yes | accompaniment-hold leading cap |
| 1 | `purple_long_light_2.png` | 682,242 | 134x238 |  | accompaniment-hold fill |
| 1 | `slide_light.png` | 89,946 | 134x32 |  | NOT used from the atlas; standalone file is |
| 1 | `slide_tile_base.png` | 225,946 | 2x324 | yes | NOT used from the atlas; standalone file is |
| 1 | `slide_tile_dot.png` | 266,950 | 14x12 | yes | slide path dots |
| 1 | `slide_tile_line.png` | 89,980 | 4x240 | yes | slide guide line |
| 1 | `slide_tile_start.png` | 225,950 | 39x28 |  | slide start chevron |
| 1 | `slide_tilelight.png` | 680,2 | 134x238 |  | only in 0x596238, which loads it as a standalone file that does not exist; looks dead (I) |
| 1 | `slide_tri_blast.png` | 864,618 | 113x94 | yes | slide burst particles (x20) |
| 1 | `tile_black.png` | 274,244 | 134x240 |  | normal tile, double, big; pre-press |
| 1 | `tile_miss.png` | 272,2 | 134x240 |  | wrong-lane tile (blinks) |
| 1 | `tile_purple.png` | 328,796 | 134x240 | yes | accompaniment tile |
| 1 | `tile_start.png` | 138,660 | 134x240 | yes | START row tile |
| Plist_2 | `long_head_4.png` | 2,328 | 134x324 | yes | hold head, slow prop |
| Plist_2 | `long_head_4_1.png` | 464,244 | 134x240 |  | hold body, slow prop |
| Plist_2 | `long_head_5.png` | 2,2 | 134x324 |  | hold head, speed prop |
| Plist_2 | `long_head_5_1.png` | 410,2 | 134x240 |  | hold body, speed prop |
| Plist_2 | `long_light_4.png` | 600,242 | 134x218 |  | leading cap of the fill, slow prop |
| Plist_2 | `long_tap2_faded.png` | 328,244 | 134x240 |  | hold body when Faded/Alone/Spectre flag |
| Plist_2 | `long_tilelight_4.png` | 600,2 | 134x238 |  | hold fill, slow prop |
| Plist_2 | `tile_black_4.png` | 274,2 | 134x240 |  | normal tile, slow prop |
| Plist_2 | `tile_black_5.png` | 138,2 | 134x240 |  | normal tile, speed prop |
Also loaded on battle enter: `UI/UIPlist/Plist_bonus.plist` and `UI/Prop/Plist_particle_bgani.plist` (background bubbles, `image_speed_line.png`, `image_miss*.png`, `snow6.png`).

### Standalone files

| File | Size | Use |
|---|---|---|
| `gameImage/tile_white.png` | 270x480 | transparent cell with thin white side edges, one per lane, uniform scale `cellW/contentW`, created invisible (0x57ae94) |
| `gameImage/slide_light.png` | 134x32 | slide fill cap, custom GL quad, clamp to edge |
| `gameImage/slide_tile_base.png` | 2x324 | slide body gradient, custom GL strip, clamp to edge |
| `gameImage/image_slow_long_back.png` | 134x240 | hold overlay during the slow prop, `u_grayscale` shader |
| `Animation/dot_light.png`, `Animation/circle_light.png` | | hold dots, through `Animation/dot.csb` (not the atlas `dot_light`) |
| `gameImage/img_baolie_bo.png`, `glow.png` | 268x217, 245x267 | no reference found |
| `gameImage/particle_1.png` | 32x32 | texture of `baolie_particle.plist` |
| `UI/Prop/loop1_bg_1.jpg` .. `loop1_bg_5.jpg` | 270x480 each | default backgrounds, see section 4 |

### How each element is drawn

`cellW = winSize.w / columns`, `cellH = winSize.h / rows` (section 6). Offsets are fields of the row object (`BattleRowLayer`, vtable 0x17ed2d0).

| Element | Frames and layering | Code |
|---|---|---|
| Normal tile | `tile_black` at +0x350, one cell | create 0x576c58, reset 0x577bd8 / 0x57796c |
| Start tile | `tile_start` + a separate text label | 0x577bd8 |
| Pressed | swaps to `1`..`4`: `n = clamp((now - t0) / 0.0333, 1, 4)`; no fade or scale on a normal tile | row vtable +0x678 (0x578e80); accompaniment 0x57c458, burst 0x57e1a8 |
| Miss | `tile_miss` at +0x358 in the touched lane, then a blink action (blink: I) | 0x576a64, 0x58a3a8, 0x5919cc |
| Double | two `tile_black` nodes, +0x350 and +0x3b0 | 0x58df28 |
| Big | `tile_black` over 2x2 cells, press scale 1.03 / 1.05, count label +0x3b0 | 0x589000, 0x588a9c |
| Burst | `img_baolie` at uniform scale `2*cellW/268`, count label +0x3b8, 20 `img_baolie_title` tiles, `Node_baolie_animation.csb`, `baolie_particle.plist` | 0x58a6a8, 0x58b010, 0x57cf64 |
| Hold body | `long_tap2` at +0x350, stretched to `cellW x length*cellH` | create 0x5925c8, frames 0x591c74, refresh 0x594f38 |
| Hold head | `long_head` at +0x3b0, z10, uniform scale `cellW/134`, anchored at the bottom, drawn over the body | same |
| Hold fill | `long_tilelight` at +0x3c0, z15, height = progress minus `26*w/640` px; fades out in 0.14 s | 0x593aa0 |
| Hold fill cap | `long_light` at +0x3b8, z20, y = `(progress-1)*cellH` | 0x593aa0, 0x5918f0 |
| Hold finished | `long_finish` at +0x3d0, stretched to the full length | 0x593aa0 |
| Hold dots | `dot.csb` at +0x3c8, z30, row types 5/9/12 | 0x5925c8 |
| Accompaniment tile | `tile_purple`, `mark` (+0x3d8), `dot_accompaniment_f.csb` | 0x57ba64, 0x57b888 |
| Accompaniment hold | `long_tap2`, `long_head_purple`, `purple_long_light_2` (fill), `purple_long_light` (cap), `tile_purple`, 10 `dot` z13, `dot_accompaniment.csb` | 0x567618, 0x565b38 |
| Slide | standalone base + light, `slide_tile_line`, `slide_tile_start`, `slide_tile_dot` (180 pooled sprites, global vector 0x1938d40), count label | 0x59a2b0, 0x59df38, 0x597a30, 0x59899c |
| Slide burst | `slide_tri_blast` x20 (`TileEffectLayer`, vtable 0x17f4730) | 0x599600 |
| Lane lines | **no texture**: `DrawNode`, lines at `x = w*i/4`, i = 1..3, white, alpha 1.0 (0.5 on Faded, Rain, Alone, Spectre), main layer +0x370, z16 | inside init 0x572408 |

The head sprite is translucent at its top, so the hold body shows through it. A flat skin needs `long_head`, `long_tap2`, `long_tilelight`, `long_light` and `long_finish` to agree in colour.

### Colours set in code

| What | Value |
|---|---|
| "+N" hold label, row +0x3e8 | Color3B(0, 0x9c, 0xee), Futura condensed, 80pt * w/640 |
| Slide count label, +0x4f0 or +0x3e8 | from (0xed, 0x53, 0x83), 80pt |
| Slide shaders | `slideTileBase.fsh` samples the texture; `slideTileOverlay.fsh` multiplies by `u_alpha`. No tint |

## 2. Texture reload

### Recommended sequence (GL thread, no song running)

```
FileUtils* fu = 0xf014b0();                 // getInstance
(*(void(**)(void*))(*(char**)fu + 0x10))(fu); // purgeCachedEntries, 0x107e2a8
0x10c9054();                                // GL::invalidateStateCache
Director* d = 0x1092498();
TextureCache* tc = 0x1092ab4(d);            // getTextureCache
for each repainted PNG/JPG that the skin adds, changes or removes:
    string p; 0x13dd478(&p, "res/gameImage/1.png", alloc);
    0x10c8d6c(tc, &p);                      // bool reloadTexture(const string&)
```

- `reloadTexture` re-reads the file and re-initialises the **existing** `Texture2D`; `initWithMipmaps` (0x10c2524) deletes the old GL name, creates a new one in the same object and keeps the antialias flag. All live sprites and retained frames show the new pixels, so nothing has to be removed from any cache.
- If the texture is not cached, the file simply loads fresh at its next use.
- The image size must not change: frame rects are stored in pixels and are not recomputed.
- Include the originals of files that the new skin no longer overrides, otherwise the old skin's pixels stay.
- Untested risk: cache keys are full paths. Pass the path the game uses (`res/...`); `reloadTexture` resolves it.

If a plist really must change: `removeSpriteFramesFromFile`, then `addSpriteFramesWithFile`, before battle enter. Sprites that already exist keep the old frame.

### Why not clear the caches

- Entering battle (0x4e0ed8, through 0x4e0690) loads the plists and retains each frame. Leaving battle (0x4dd23c, through 0x4dd080) releases each of those frames once. So the frames are balanced and droppable after battle exit, but not during a song.
- The slide dot pool (0x1938d40) retains 180 sprites permanently once a slide row has existed, so their texture is never unused.
- `removeAllTextures` and `removeSpriteFrames` were not found as separate functions.

### Addresses

| Function | Address |
|---|---|
| Director getInstance / getTextureCache / getWinSize (returns Size&) / getVisibleSize (sret) / purgeCachedData | 0x1092498 / 0x1092ab4 / 0x109362c / 0x1093670 / 0x10931b8 |
| TextureCache reloadTexture(const string&) | 0x10c8d6c |
| TextureCache getTextureForKey / removeTextureForKey / removeTexture / removeUnusedTextures | 0x10c8468 / 0x10c7848 / 0x10c76c4 / 0x10c765c |
| TextureCache addImage(path) / addImage(Image*, key) | 0x10c8b60 / 0x10c8ed0 |
| SpriteFrameCache getInstance / getSpriteFrameByName | 0x106c650 / 0x106c890 |
| addSpriteFramesWithFile (plist) / (plist, texture path) / (plist, Texture2D*) | 0x106ea54 / 0x106ea04 / 0x106e8d8 |
| removeSpriteFramesFromFile / removeUnusedSpriteFrames | 0x106ce6c / 0x106c998 |
| VolatileTextureMgr::reloadAllTextures (list 0x1967220, busy flag 0x1967230) | 0x10c6d14 |
| Image ctor / initWithImageFile / initWithImageData | 0x1080248 / 0x1083140 / 0x1082f2c |
| Texture2D ctor / initWithImage / initWithMipmaps / releaseGLTexture | 0x10c16d0 / 0x10c3128 / 0x10c2524 / 0x10c1734 |
| FileUtils::getInstance | 0xf014b0 |
| FileUtilsAndroid vtable 0x18be1f0 | purgeCachedEntries +0x10 (0x107e2a8), getStringFromFile +0x18 (0xf01a64), getDataFromFile +0x20 (0xf01b10), getFileData +0x28 (0xf00fe8), fullPathForFilename +0x38 (0x107ef14) |
| GL::invalidateStateCache | 0x10c9054 |
| GLProgramCache getInstance / reloadDefaultGLPrograms | 0x10b98d8 / 0x10b99b4 |

Whole-engine fallback, the game's own context-loss path in `nativeInit` (0xf023c0): 0x10c9054, 0x10b98d8 + 0x10b99b4, 0x1032314, 0x10c6d14, then the `event_renderer_recreated` event and 0x109330c. It assumes that the GL context was lost, so prefer the per-texture route.

## 3. HUD

The whole in-song HUD is one object, `UIBattleMaster` (vtable 0x186baa0). It is created before the board layer (0x4e9a6c) and can be fetched with `0xd27bc4(*(void**)0x1935840, 0x102)`; NULL when no battle is open. It holds score, high score, song title, stars, crowns, bonus time, coins, lives, chest progress, record/download buttons, and prop buttons.

### Hide it: recommended

Replace the init slot and hide the object once:

```
slot 0x186bf78 (vtable +0x4d8), original 0xbc8120
bool hudInit(void* self){ bool ok = ((bool(*)(void*))0xbc8120)(self);
                          if (ok && hide) ((void(*)(void*,bool))0x10455ac)(self, false); // Node::setVisible
                          return ok; }
```

- Drawing stops because `Node::visit` (0x104b3e8) returns early on `_visible == false`.
- Its buttons become inert: `Widget::onTouchBegan` (0xfe1f80) calls 0xfe13c4, which walks the parents and rejects the touch if any `isVisible()` is false.
- Tile input is unaffected: the HUD's own `onTouchBegan` (0xbba094) returns false. Scoring is unaffected: the HUD's refresh (0xbc4b40) receives values and only displays them.
- No code that shows the HUD object again was found in its init or refresh, or at the `0xd27bc4(.., 0x102)` call sites checked. If one turns up, use the harder variant: slot 0x186bc08 (isVisible) -> return 0, and slot 0x186bde0 (visit) -> no-op.

### Pause

**There is no pause button.** Pausing during a song is the hardware/gesture BACK key: vtable +0x600 (slot 0x186c0a0, 0xbc2078), key code 6 -> 0x785fbc -> 0x4dceb4, which opens `UIPause` (id 0x80c, `paused.csb`). In other battle states the same handler leaves the song.

To make BACK inert, write 0x474524 (the base class's empty handler, a single `ret`) into slot **0x186c0a0**. The frontend must then provide its own way out.

### Not part of the HUD object

| Item | Where | How to hide |
|---|---|---|
| START label, main layer +0x410 | text key `game_start`; update sets its visibility every frame | setVisible(false) after the original update (section 4) |
| Resume START labels | `std::vector<Node*>` at main layer +0x3b8 (begin) / +0x3c0 (end), made in 0x570444 | same |
| Loading node, +0x3b0 | `Node_Loading.csb`, pointer may be NULL | same |
| "+N" hold label, row +0x3e8 | visibility, opacity and scale are rewritten, Y is not | wrap the create slots (+0x688) 0x17f3308 (`LongRowLayer`) and 0x17ebdd0 (`AccompnyRowLayer`), both original 0x5925c8, and 0x17eb700 (`AccompnyAndBlockRowLayer`), original 0x565b38. Call the original, then move the label to y = -10000 with setPosition(xy) (vtable +0xb8, floats in s0/s1). For `LongRowLayer`, refresh 0x594f38 only changes X; the `AccompnyAndBlock` refresh was not checked |
| Burst count, row +0x3b8 | `BurstRowLayer`; position is rewritten each refresh | wrap refresh slot 0x17f1088 (0x58b3d8, time in s0), then setVisible(false). Hiding also hides the tap count |
| Big-tile count, row +0x3b0 | `BigRowLayer`, create slot 0x17f09c0 (0x589000) | not traced further |
| Slide count, +0x4f0 / +0x3e8 | create 0x59a2b0 (slot 0x17f5428) and 0x59df38 | not traced further |

No combo or "perfect" text was found in the battle code (absence is I).

## 4. Backgrounds and effects

`BattleMainLayer`: vtable 0x17ecb88, constructor 0x56baec. Containers: +0x330 default background (z1), +0x338 special background (z1), +0x340 effects (z100), +0x348 theme particles (z99), +0x370 lane lines (z16), +0x320 tiles (z20).

### Recommended: two vtable wrappers and one integer, no code patching

**(a) init, slot 0x17ed060, original 0x572408.** Runs after the constructor has picked the theme and before the theme is built.

```
bool boardInit(char* L){
  if (noEffects){
    memset(L+0x354, 0, 4);  L[0x358]=1;  L[0x359]=L[0x35a]=L[0x35b]=0;   // no special theme
    memset((char*)0x73bc00() + 0x90, 0, 5);                             // theme flags read by rows
  }
  bool ok = 0x572408(L);
  if (ok && noEffects){ setVisible(*(void**)(L+0x340),0); setVisible(*(void**)(L+0x348),0); }
  return ok; }
```

Every song then uses the default background, opaque lane lines, `long_tap2` and hold dots.

**(b) update, slot 0x17ecf48, original 0x5716c0, `void(void* self, float dt)`.**

```
void boardUpdate(char* L, float dt){
  if (noEffects) *(int*)(L+0x4ac) = 2;   // the lap counter becomes 3; 3 % 3 == 0 means "no background change"
  0x5716c0(L, dt);
  if (hideHud){ hide L+0x410, L+0x3b0 (if not NULL), and the vector at L+0x3b8 } }
```

Holding the counter is better than stubbing 0x56e294, because that function also removes the lap event from its queue (0x4ee6cc) and is the only caller that does.

**(c) low-effects switch.** Write int `1` to **0x193ae68**. That is the cached result of the game's own low-end-device test (0x665df0: 0 = not tested, 1 = low-end, 2 = normal). It disables slide burst particles (0x59afac, 0x59b5a0, 0x59d378, 0x59d97c, 0x5a0e90) and the background fade-in (0x56cd4c). It also affects a few screens outside the board (0xd49f9c, 0xd61b2c, 0xe0c520, 0xe0cca8; effect not examined).

### What each effect is

| Effect | Trigger and code | Covered by |
|---|---|---|
| Background change at each lap | 0x56e294 -> 0x56cd4c(layer, step) loads `bg_animation_step%d.csb`; 1 s cross-fade; the cycle is 2, 3, no change | (b) |
| Background 4 / 5, speed lines (0x56ec70), ice overlay, miss animation (0x56eff8) | only when a prop is used, 0x56f68c | (a) hides the +0x340 effects; background 4/5 still changes, so do not enable props |
| Theme pulses and tap particles | `EVENT_FIGHT_SYMBOL` -> 0x569f04; returns at once when no theme flag or layer is set | (a) |
| Slide burst | `TileEffectLayer` | (c) |
| Burst-tile particles | 0x58b010, `baolie_particle.plist` (100 particles, `particle_1.png`) | not covered; override that asset with a transparent `particle_1.png` (I) |
| Tile press frames 1..4, hold glow | part of the skin | repaint transparent |

### Default background files

- Step 1 is a single stretched picture, `UI/Prop/loop1_bg_1.jpg` (270x480, stretched non-uniformly to the full screen). With (a) and (b) it is the **only** background a song shows.
- Steps 4 and 5 are also single pictures. Step 2 adds bubbles from `Plist_particle_bgani`; step 3 adds shapes and `snow1_1.plist` particles.
- For an asset-only solution, repaint all five pictures. Do not swap the csb files: 0x56cd4c looks up the child `loop_bg_<step>` by name, and a missing child crashes at the next change (NULL runAction).

### Special themes (chosen in 0x56baec by song id)

| Mid | Song | Layer flag | State flag (`0x73bc00()` +) | Images |
|---|---|---|---|---|
| 100788 | Faded | +0x355 | 0x90 | `UI/UIBattle/Effect/faded_*` |
| 100614 | Kiss The Rain | +0x356 | 0x91 | `KissTheRain_*` |
| 100789, 100790 | Despacito-Remix, Despacito | +0x357 (+0x358 = 0 for 100790) | 0x92 | `despacito_*` |
| 100959 | Alone | +0x35a | 0x93 | `alone_*` |
| 100799 | The Spectre | +0x35b | 0x94 | theme layer 0xbb2d80 |
| others of type 16 | | +0x354 | none | generic, only if the setting `battle_show_neweffect` (default 1) is above 0 |

+0x359 selects `BattleDefaultBackground` (`loop1_bg_2.png`, `loop1_bg_3.png`, `new_default_bokeh4.png`), but nothing was found that sets it, so it looks unused (I).

## 5. Per-song background (AniID / BridgeAniID / Animation.csv)

**No action needed (I).** The board layer keeps the AniID at +0x380 and its layer at +0x360. The constructor sets +0x380 to -1, init sets +0x360 to NULL, and no later write was found in the board code. The only consumer found, 0x56e670 (background tint by speed), returns when +0x360 is NULL. Row lookup in the table is 0x4ce590(*(void**)0x1936250, id). The only live per-song choice is the theme table above.

## 6. Geometry

- Grid: 4 columns (`BattleField` +0x204) and 4 rows (+0x200), set in 0x4ef12c and 0x4f0d7c. `BattleField` = 0x4f103c(). `cellW = winSize.w/4`, `cellH = winSize.h/4`: a tile is always a quarter of the screen height.
- App start (0x46ef08) sets the design resolution to 640x1136, policy 4 = FIXED_WIDTH; the home screen (0x4e433c) sets that again.
- **Battle uses 640x1136, policy 3 = FIXED_HEIGHT**, set by the HUD's init (0xbc819c) before the board layer is created. So do not skip HUD creation; only hide it. The setter is GLView vtable +0xa0 (0x1077ca8, floats in s0/s1, policy in w1).

| Screen | winSize in battle | Cell | Cell aspect (h/w) |
|---|---|---|---|
| 16:9 | 639 x 1136 | 159.75 x 284 | 1.78 |
| 18:9 | 568 x 1136 | 142 x 284 | 2.00 |
| 20:9 | 511 x 1136 | 127.75 x 284 | 2.22 |

Computed from 0x1077b6c, which truncates the width to an integer. The policy fills the whole GL surface: no black bars and no cropping. On 20:9 a 134x240 tile picture is scaled by 0.953 x 1.183, so circles in it look about 24% too tall. Hold heads and burst hexagons keep their proportions because they use a uniform scale.

Lane i covers x from `i*cellW` to `(i+1)*cellW`, in design units with the origin at the bottom left. Screen pixels = design units * (surface height / 1136).

## Not determined

- Runtime behaviour: nothing here has been tested on a device.
- Whether the 22 differing theme images between the original and UMod copies look different.
- Use of `gameImage/img_baolie_bo.png`, `glow.png` and atlas `long_head_purple_1.png` (no string reference in the library). `bonus_tile_life.png` and `bonus_tile_music2.png` have no confirmed use either.
- What the low-effects switch changes outside the board.
