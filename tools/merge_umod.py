"""Build an unsigned APK: official Piano Tiles 2 (64-bit) + UMod content and song tables.

usage: python3 -I merge_umod.py OFFICIAL.apk UMOD.apk OUT_unsigned.apk
"""
import sys, zipfile

OFFICIAL, UMOD, OUT = sys.argv[1:4]

# Mod content: UMod's copy wins over the official one.
CONTENT_DIRS = (
    "assets/res/song/", "assets/res/music/", "assets/res/UI/selection/",
    "assets/res/UI/CDCollection/", "assets/res/UI/UIAlbum/cover/", "assets/res/UI/UIHome/CardImage/",
)
DB = "assets/res/DB/"
# turntable: lucky-wheel schema changed (new type/rewardId columns); font*: not row-keyed, UMod copies are older
# String tables keyed by TID (not column 0) with duplicates even upstream: only add UMod's new strings.
ADD_ONLY_KEY_COL = {"language.csv": 4, "language_music.csv": 1}
KEEP_OFFICIAL_TABLES = {"turntable.csv", "fontInheritance.csv", "fontdata.csv", "fontname.csv"}


def raw_name(info):
    # UMod stores UTF-8 names without the UTF-8 flag; zipfile then decodes them as cp437.
    if info.flag_bits & 0x800:
        return info.filename
    try:
        return info.filename.encode("cp437").decode("utf-8")
    except UnicodeError:
        return info.filename


def split_lines(text):
    nl = "\r\n" if "\r\n" in text else "\n"
    lines = text.split(nl)
    trailing = lines and lines[-1] == ""
    return nl, [l for l in lines if l != ""] if trailing else lines, trailing


def merge_table(name, off_bytes, um_bytes):
    # surrogateescape keeps any non-UTF-8 bytes (UMod has some) byte-for-byte
    dec = lambda b: b.removeprefix(b"\xef\xbb\xbf").decode("utf-8", "surrogateescape")
    off_t, um_t = dec(off_bytes), dec(um_bytes)
    bom = off_bytes.startswith(b"\xef\xbb\xbf")
    nl, off, trailing = split_lines(off_t)
    _, um, _ = split_lines(um_t)
    if any(l.count('"') % 2 for l in off + um):
        raise SystemExit(f"{name}: multi-line quoted fields; merge by hand")
    ncols = off[0].count(",")
    if um[0].count(",") > ncols:
        raise SystemExit(f"{name}: UMod has more columns than official; merge by hand")
    col = ADD_ONLY_KEY_COL.get(name, 0)
    key = lambda l: (l.split(",") + [""] * (col + 1))[col]
    pad = lambda l: l + "," * (ncols - l.count(","))
    if name in ADD_ONLY_KEY_COL:
        have = {key(l) for l in off}
        added = list(dict.fromkeys(pad(l) for l in um[1:] if key(l) and key(l) not in have))
        print(f"  {name}: {len(added)} strings added")
        text = nl.join(off + added) + (nl if trailing else "")
        return (b"\xef\xbb\xbf" if bom else b"") + text.encode("utf-8", "surrogateescape")
    um_rows = {}
    for l in um[1:]:
        k = key(l)
        if k:
            if k in um_rows:
                raise SystemExit(f"{name}: duplicate key {k} in UMod; merge by hand")
            um_rows[k] = pad(l)
    out, seen = [off[0]], set()
    for l in off[1:]:
        k = key(l)
        if k in um_rows:
            out.append(um_rows[k]); seen.add(k)
        else:
            out.append(l)
    added = [v for k, v in um_rows.items() if k not in seen]
    out += added
    text = nl.join(out) + (nl if trailing else "")
    print(f"  {name}: {len(seen)} rows replaced, {len(added)} added")
    return (b"\xef\xbb\xbf" if bom else b"") + text.encode("utf-8", "surrogateescape")


def main():
    zo, zu = zipfile.ZipFile(OFFICIAL), zipfile.ZipFile(UMOD)
    um = {raw_name(i): i for i in zu.infolist() if not i.is_dir()}
    written = set()
    stats = {"umod_content_replaced": 0, "umod_only_added": 0, "tables": 0}
    with zipfile.ZipFile(OUT, "w") as zout:
        for info in zo.infolist():
            n = info.filename
            if n.startswith("META-INF/") and n.upper().endswith((".SF", ".RSA", ".DSA", ".EC", "MANIFEST.MF")):
                continue  # old signature; re-signed later
            data = zo.read(info)
            if n.startswith(DB) and n.endswith(".csv") and n in um and n[len(DB):] not in KEEP_OFFICIAL_TABLES:
                udata = zu.read(um[n])
                if udata != data:
                    data = merge_table(n[len(DB):], data, udata); stats["tables"] += 1
            elif n.startswith(CONTENT_DIRS) and n in um:
                udata = zu.read(um[n])
                if udata != data:
                    data = udata; stats["umod_content_replaced"] += 1
            zi = zipfile.ZipInfo(n, info.date_time)
            zi.compress_type, zi.external_attr = info.compress_type, info.external_attr
            zout.writestr(zi, data)
            written.add(n)
        for n, info in um.items():
            if n in written or not n.startswith("assets/"):
                continue  # code, manifest, resources and native libs stay official
            zi = zipfile.ZipInfo(n, info.date_time)
            zi.compress_type = info.compress_type
            zout.writestr(zi, zu.read(info))
            stats["umod_only_added"] += 1
    print(stats)


main()
