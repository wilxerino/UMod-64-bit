"""Data-side declutter for Piano Tiles 2 3.1.0.1132 APK assets.

- banner.csv: every promotional banner's display count -> 0 (0 = never shown, as the game already uses for 1008)
- check-in / daily-task home icons -> fully transparent PNGs of the same size (taps are already no-ops)
- red notification dots -> sprite frames repointed to one fully transparent pixel of the same atlas

usage: python3 -I declutter_assets.py IN.apk OUT.apk
"""
import sys, zipfile, struct, zlib, re

R = "assets/res/"
BANNER = R + "DB/banner.csv"
BLANK_PNGS = [R + "UI/CheckIn/img_checkIn_008.png", R + "UI/UIHome/task_home_enter.png"]
ATLAS_DIR = R + "UI/UIPlist/"
DOT_FRAMES = ["icon_message_redpot.png", "icon_message_redpotbig.png"]


def png_chunk(t, data):
    return struct.pack(">I", len(data)) + t + data + struct.pack(">I", zlib.crc32(t + data) & 0xFFFFFFFF)


def transparent_png(w, h):
    raw = b"".join(b"\0" + b"\0" * (4 * w) for _ in range(h))
    return (b"\x89PNG\r\n\x1a\n" + png_chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
            + png_chunk(b"IDAT", zlib.compress(raw, 9)) + png_chunk(b"IEND", b""))


def png_size(data):
    assert data[:8] == b"\x89PNG\r\n\x1a\n"
    return struct.unpack(">II", data[16:24])


def find_transparent_pixel(data):
    """First fully transparent pixel of an 8-bit RGBA, non-interlaced PNG."""
    w, h = png_size(data)
    depth, ctype, interlace = data[24], data[25], data[28]
    assert (depth, ctype, interlace) == (8, 6, 0), "expected 8-bit RGBA non-interlaced atlas"
    idat, pos = b"", 8
    while pos < len(data):
        n, t = struct.unpack(">I4s", data[pos:pos + 8])
        if t == b"IDAT": idat += data[pos + 8:pos + 8 + n]
        pos += 12 + n
    raw, stride, prev = zlib.decompress(idat), w * 4, bytearray(w * 4)
    for y in range(h):
        ft, line = raw[y * (stride + 1)], bytearray(raw[y * (stride + 1) + 1:(y + 1) * (stride + 1)])
        for i in range(stride):
            a = line[i - 4] if i >= 4 else 0
            b = prev[i]
            c = prev[i - 4] if i >= 4 else 0
            if ft == 1: line[i] = (line[i] + a) & 255
            elif ft == 2: line[i] = (line[i] + b) & 255
            elif ft == 3: line[i] = (line[i] + (a + b) // 2) & 255
            elif ft == 4:
                p = a + b - c; pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                line[i] = (line[i] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        for x in range(w):
            if line[x * 4 + 3] == 0: return x, y
        prev = line
    raise SystemExit("no transparent pixel in atlas")


def declutter_banner(data):
    lines = data.decode("utf-8").split("\r\n" if b"\r\n" in data else "\n")
    nl = "\r\n" if b"\r\n" in data else "\n"
    out = []
    for l in lines:
        cols = l.split(",")
        if len(cols) > 4 and cols[0].isdigit():
            cols[4] = "0"  # 显示次数 (display count)
        out.append(",".join(cols))
    return nl.join(out).encode("utf-8")


def declutter_plist(data, px):
    s = data.decode("utf-8")
    for name in DOT_FRAMES:
        m = re.search(r"(<key>%s</key>\s*<dict>)(.*?)(</dict>)" % re.escape(name), s, re.S)
        if not m: continue
        body = m.group(2)
        body = re.sub(r"(<key>frame</key>\s*<string>)[^<]*", r"\g<1>{{%d,%d},{1,1}}" % px, body)
        body = re.sub(r"(<key>rotated</key>\s*)<true/>", r"\1<false/>", body)
        body = re.sub(r"(<key>offset</key>\s*<string>)[^<]*", r"\g<1>{0,0}", body)
        body = re.sub(r"(<key>sourceColorRect</key>\s*<string>)[^<]*", r"\g<1>{{0,0},{1,1}}", body)
        body = re.sub(r"(<key>sourceSize</key>\s*<string>)[^<]*", r"\g<1>{1,1}", body)
        s = s[:m.start(2)] + body + s[m.end(2):]
    return s.encode("utf-8")


def main(src, dst):
    zi = zipfile.ZipFile(src)
    names = set(zi.namelist())
    atlases = {}  # plist -> transparent pixel of its png, for sheets that hold a dot frame
    for n in names:
        if n.startswith(ATLAS_DIR) and n.endswith(".plist"):
            text = zi.read(n)
            if any(b"<key>%s</key>" % d.encode() in text for d in DOT_FRAMES):
                atlases[n] = find_transparent_pixel(zi.read(n[:-6] + ".png"))
    found = sum(any(b"<key>%s</key>" % d.encode() in zi.read(n) for n in atlases) for d in DOT_FRAMES)
    assert found == len(DOT_FRAMES), "a red-dot frame was not found"
    print("dot atlases", atlases)
    with zipfile.ZipFile(dst, "w") as zo:
        for info in zi.infolist():
            data = zi.read(info)
            if info.filename == BANNER: data = declutter_banner(data)
            elif info.filename in BLANK_PNGS: data = transparent_png(*png_size(data))
            elif info.filename in atlases: data = declutter_plist(data, atlases[info.filename])
            zo.writestr(info, data)
    print("assets decluttered")


main(*sys.argv[1:3])
