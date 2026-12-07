"""Competitive / modern theme for Piano Tiles 2 3.1.0.1132 assets (needs Pillow).

Gameplay board: the five bokeh backgrounds the game cross-fades through as speed rises become one calm,
flat, light cool-gray board (max contrast with black tiles, nothing changes mid-song). Floating bubbles,
sparkles, snow, speed lines and the speed-burst flash become transparent. The miss marker stays.

Menus: the animated nebula/starfield behind every menu (fadedTitleBG shader + star sprites) becomes a flat
dark gradient; the wavy pastel song cards become flat off-white cards (same shape, dark text stays readable).

Themes: a preset name, or custom colors. The tile color replaces the black/gray of normal and long tiles
(highlights and colored effects are kept).

usage: python3 modernize_assets.py IN.apk OUT.apk [THEME | BG_HEX[:BG2_HEX] TILE_HEX]
       themes: light (default), paper, dark, neon, amber, slate
"""
import sys, io, re, zipfile, colorsys
from PIL import Image

R = "assets/res/"

THEMES = {  # name: (board top, board bottom, tile)
    "light": ((224, 228, 235), (208, 213, 222), (14, 14, 18)),
    "paper": ((242, 242, 244), (230, 230, 234), (28, 28, 32)),
    "dark":  ((12, 12, 16), (22, 22, 28), (0, 220, 255)),
    "neon":  ((6, 6, 10), (16, 10, 24), (255, 40, 170)),
    "amber": ((14, 14, 18), (26, 24, 22), (255, 190, 0)),
    "slate": ((38, 42, 50), (28, 31, 38), (245, 245, 250)),
}
MENU_SHADER = R + "UI/Shader/fadedTitleBG.fsh"
MENU_SHADER_SRC = b"""#ifdef GL_ES
precision mediump float;
varying highp vec4 v_color;
#else
varying vec4 v_color;
#endif
varying vec2 v_texCoord;

void main()
{
    gl_FragColor = vec4(mix(vec3(0.106, 0.118, 0.149), vec3(0.063, 0.071, 0.094), v_texCoord.y), 1.);
}
"""
CLEAR_IMAGES_MENU = [R + "UI/UIBattle/Effect/fade_star.png", R + "UI/UIBattle/Effect/faded_shootingstar3.png"]
FLAT_CARDS = [R + f"UI/UIHome/{n}.png" for n in ("img_card_5", "img_card_005", "bg_card_try")]
CARD_COLOR = (246, 247, 249, 255)
TILE_ATLAS = "gameImage/1"
TILE_FRAMES = {"tile_black.png", "black.png", "long_head.png", "long_finish.png", "long_tap2.png"}

BOARDS = [R + f"UI/Prop/loop1_bg_{i}.jpg" for i in range(1, 6)]
CLEAR_IMAGES = [R + "UI/Prop/loop1_bg_41.png", R + "UI/Prop/image_speed_bo_animation.png"]
PARTICLE_SHEET = R + "UI/Prop/Plist_particle_bgani"
CLEAR_FRAMES = re.compile(r"^(loop1_.*|loop2_.*|snow\d*|image_speed_line)\.png$")


def gradient(size, top, bottom):
    w, h = size
    col = Image.new("RGB", (1, h))
    for y in range(h):
        t = y / max(1, h - 1)
        col.putpixel((0, y), tuple(round(a + (b - a) * t) for a, b in zip(top, bottom)))
    return col.resize((w, h))


def encode(im, name):
    buf = io.BytesIO()
    if name.endswith(".jpg"): im.convert("RGB").save(buf, "JPEG", quality=95)
    else: im.save(buf, "PNG", optimize=True)
    return buf.getvalue()


def frames(plist_text, want):
    """(name, box) of each atlas frame whose name matches want(name)."""
    for m in re.finditer(r"<key>([^<]+\.png)</key>\s*<dict>(.*?)</dict>", plist_text, re.S):
        name, body = m.groups()
        if not want(name): continue
        x, y, w, h = map(int, re.findall(r"-?\d+", re.search(r"<key>(?:frame|textureRect)</key>\s*<string>([^<]*)", body).group(1)))
        if re.search(r"<key>(?:rotated|textureRotated)</key>\s*<true/>", body): w, h = h, w
        yield name, (x, y, x + w, y + h)


def clear_frames(png_bytes, plist_text):
    im = Image.open(io.BytesIO(png_bytes)).convert("RGBA")
    cleared = []
    for name, box in frames(plist_text, CLEAR_FRAMES.match):
        im.paste((0, 0, 0, 0), box); cleared.append(name)
    return im, cleared


def tint(px, tile):
    """Gray/black pixel -> tile color; its lightness becomes a highlight toward white. Colored pixels kept."""
    r, g, b, a = px
    _, l, sat = colorsys.rgb_to_hls(r / 255, g / 255, b / 255)
    if a == 0 or (sat > 0.25 and l > 0.08): return px
    k = min(1.0, l * 1.4)
    return tuple(round(c + (255 - c) * k) for c in tile) + (a,)


def recolor_tiles(png_bytes, plist_text, tile):
    im = Image.open(io.BytesIO(png_bytes)).convert("RGBA")
    done = []
    for name, box in frames(plist_text, TILE_FRAMES.__contains__):
        px = im.load()
        for y in range(box[1], box[3]):
            for x in range(box[0], box[2]): px[x, y] = tint(px[x, y], tile)
        done.append(name)
    assert len(done) == len(TILE_FRAMES), done
    return im


def flat_card(png_bytes):
    """Solid card in the original card's outline (columns filled top-of-shape to bottom, so wave cut-outs close)."""
    a = Image.open(io.BytesIO(png_bytes)).convert("RGBA").getchannel("A")
    w, h = a.size
    px, mask = a.load(), Image.new("L", a.size, 0)
    mp = mask.load()
    for x in range(w):
        ys = [y for y in range(h) if px[x, y] > 16]
        if not ys: continue
        for y in range(min(ys), h if max(ys) > h - 8 else max(ys) + 1): mp[x, y] = 255
    out = Image.new("RGBA", a.size, CARD_COLOR); out.putalpha(mask)
    return out


def parse_theme(args):
    if not args: args = ["light"]
    if len(args) == 1:
        return THEMES[args[0]]
    rgb = lambda h: tuple(int(h.lstrip("#")[i:i + 2], 16) for i in (0, 2, 4))
    bg = [rgb(h) for h in args[0].split(":")]
    return bg[0], bg[-1], rgb(args[1])


def main(src, dst, *theme):
    top, bottom, tile = parse_theme(theme)
    zi = zipfile.ZipFile(src)
    names = set(zi.namelist())
    atlas = R + TILE_ATLAS
    for n in BOARDS + CLEAR_IMAGES + CLEAR_IMAGES_MENU + FLAT_CARDS + [MENU_SHADER, PARTICLE_SHEET + ".png", PARTICLE_SHEET + ".plist", atlas + ".png", atlas + ".plist"]:
        assert n in names, n
    sheet, cleared = clear_frames(zi.read(PARTICLE_SHEET + ".png"), zi.read(PARTICLE_SHEET + ".plist").decode())
    tiles = recolor_tiles(zi.read(atlas + ".png"), zi.read(atlas + ".plist").decode(), tile)
    print("cleared particle frames:", len(cleared), "| board", top, bottom, "| tile", tile)
    with zipfile.ZipFile(dst, "w") as zo:
        for info in zi.infolist():
            n, data = info.filename, zi.read(info)
            if n in BOARDS:
                data = encode(gradient(Image.open(io.BytesIO(data)).size, top, bottom), n)
            elif n == MENU_SHADER:
                data = MENU_SHADER_SRC
            elif n in FLAT_CARDS:
                data = encode(flat_card(data), n)
            elif n in CLEAR_IMAGES or n in CLEAR_IMAGES_MENU:
                data = encode(Image.new("RGBA", Image.open(io.BytesIO(data)).size, (0, 0, 0, 0)), n)
            elif n == PARTICLE_SHEET + ".png":
                data = encode(sheet, n)
            elif n == atlas + ".png":
                data = encode(tiles, n)
            zo.writestr(info, data)


main(*sys.argv[1:])
