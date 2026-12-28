"""Build the song index the app ships with: one compact JSON from the merged tables and charts.

usage: python3 -I song_index.py MERGED.apk OUT.json

Chart format (assets/res/song/<name>.json): "musics" are the laps, "scores"[0] is the tile track and the other
scores are accompaniment. Items are separated by , or ; (bar line). A note is pitches[lengths], a rest is only
lengths. Lengths add up: H I J K L M N O P = 8 4 2 1 1/2 1/4 1/8 1/16 1/32 beats, Q..Y the same for rests.
"baseBeats" is one tile row. n<...> makes one special tile: 5 = double (two tiles in one row), others = one tile.
The index's "tiles" counts a double once, as the engine does in its results; difficulty counts both.
A rest of the tile track is a gap, unless a note of another track starts during it: then the engine makes it a (silent)
tile, and a hold when it is longer than a row. Many UMod charts are written that way, with the music in the other tracks
and only rests or mute[...] in the first. (Checked against the engine's own count for 66 charts: 65 agree exactly; for
Little Star it counts 547 tiles instead of 80.)

Difficulty is OUR ESTIMATE, not game data. With avg = tiles per second over the whole song, peak = the busiest
2 seconds and d = 0.55*avg + 0.45*peak:  stars = 10 * (1 - exp(-(d / 13) ** 1.25)), so 4.5 tiles/s is about 2.3
stars, 9 is about 4.7 and 18 about 7.8.
"""
import bisect, collections, csv, io, json, math, os, re, sys, zipfile
from concurrent.futures import ProcessPoolExecutor

R = "assets/res/"
BUCKETS = 32
LEN = {c: 2.0 ** (3 - i) for s in ("HIJKLMNOP", "QRSTUVWXY") for i, c in enumerate(s)}
ITEM = re.compile(r"(\d+)<([^>]*)>|([^,;<>]+)")
LAST = re.compile(r"\[([^\]]*)\]")
NOTE = re.compile(r"^(?!\s*(?:mute|empty)\[).*\[")
FIELDS = ["mid", "title", "alt", "artist", "file", "speed", "bpm", "tiles", "holds", "length", "stars", "peak", "density", "audition"]


def beats(tok):
    m = LAST.search(tok)
    return sum(LEN.get(c, 0) for c in (m.group(1) if m else tok))


def onsets(track):
    """Beats at which a track has a note, in order."""
    t, out = 0.0, []
    for kind, group, single in ITEM.findall(track):
        for x in re.split("[,;]", group if kind else single):
            dur = beats(x)
            if dur and NOTE.search(x): out.append(t)
            t += dur
    return out


def lap_tiles(tracks, base):
    """([(start beat, tiles, is_hold)], total beats) of one lap."""
    others = sorted(x for track in tracks[1:] for x in onsets(track))
    t, out = 0.0, []
    for kind, group, single in ITEM.findall(tracks[0]):
        dur = sum(beats(x) for x in re.split("[,;]", group if kind else single))
        if not dur: continue
        first = bisect.bisect_left(others, t - 1e-6)
        if kind or "[" in single or first < len(others) and others[first] < t + dur - 1e-6:
            out.append((t, 2 if kind == "5" else 1, kind != "5" and dur > base * 1.01))
        t += dur
    return out, t


def analyse(raw, ratios):
    d = json.loads(raw.decode("utf-8-sig"), strict=False)
    clock, times, tiles, notes, holds, speed, bpms = 0.0, [], 0, 0, 0, 0.0, []
    for i, m in enumerate(d["musics"]):
        base = float(m.get("baseBeats") or 0.5)
        table_bpm, ratio = ratios[i] if i < len(ratios) else (0, 0)
        bpm = float(m.get("bpm") or table_bpm or d.get("baseBpm") or 0)
        rows = ratio or bpm / base                       # tile rows per minute; the table is what the engine uses
        if not rows or not m.get("scores"): continue
        lap, total = lap_tiles(m["scores"], base)
        sec = 60.0 / rows / base                         # seconds per beat
        for at, n, hold in lap:
            times += [clock + at * sec] * n
            holds += hold
            tiles += n
            notes += 1
        clock += total * sec
        speed = speed or rows / 60
        bpms.append(rows * base)
    if not tiles or clock <= 0: return None
    lo = peak = 0
    for hi, at in enumerate(times):
        while at - times[lo] > 2: lo += 1
        peak = max(peak, hi - lo + 1)
    peak /= 2
    dens = [0] * BUCKETS
    for at in times: dens[min(BUCKETS - 1, int(at / clock * BUCKETS))] += 1
    top = max(dens)
    x = 0.55 * tiles / clock + 0.45 * peak
    a = d.get("audition") or {}
    return dict(speed=round(speed, 2), bpm=round(bpms[0]), tiles=notes, holds=holds, length=round(clock),
                stars=round(10 * (1 - math.exp(-(x / 13) ** 1.25)), 2), peak=round(peak, 1),
                density=[round(v * 99 / top) for v in dens],
                audition=(a.get("start") or [0, 0])[:2])


def batch(job):
    apk, work = job
    with zipfile.ZipFile(apk) as z:
        return [(mid, analyse(z.read(R + f"song/{name}.json"), ratios)) for mid, name, ratios in work]


def table(z, name):
    text = z.read(R + "DB/" + name).decode("utf-8-sig", "replace")
    return list(csv.reader(io.StringIO(text)))


def num(s):
    try: return float(s)
    except ValueError: return 0.0


def main(apk, out):
    with zipfile.ZipFile(apk) as z:
        names = set(z.namelist())
        lang = {r[1]: r for r in table(z, "language_music.csv")[1:] if len(r) > 4}
        rows = collections.defaultdict(list)
        for r in table(z, "music_json.csv")[2:]:
            if len(r) > 6: rows[r[1]].append(r)
        mids = list(dict.fromkeys(r[1] for r in table(z, "level.csv")[2:] if len(r) > 1 and r[1]))
    skipped = collections.Counter()
    songs, work = {}, []
    for mid in mids:
        rs = rows.get(mid)
        if not rs: skipped["not in music_json.csv"] += 1; continue
        name = rs[0][5]
        if f"{R}song/{name}.json" not in names:
            skipped["chart missing"] += 1; print("  chart missing:", mid, name); continue
        t = lang.get(name)
        title = (t[4] if t else "") or name
        alt = t[2] if t and t[2] != title else ""
        songs[mid] = dict(mid=int(mid), title=title, alt=alt, artist=rs[0][6], file=name)
        work.append((mid, name, [(num(r[2]), num(r[4])) for r in rs]))
    n = min(8, os.cpu_count() or 1)
    with ProcessPoolExecutor(n) as pool:
        for part in pool.map(batch, [(apk, work[i::n]) for i in range(n)]):
            for mid, info in part:
                if info: songs[mid].update(info)
                else: del songs[mid]; skipped["chart has no tiles"] += 1; print("  no tiles:", mid)
    result = sorted(songs.values(), key=lambda s: (s["title"].casefold(), s["mid"]))
    with open(out, "w", encoding="utf-8") as f:
        json.dump({"fields": FIELDS, "songs": [[s[k] for k in FIELDS] for s in result]}, f, ensure_ascii=False, separators=(",", ":"))
    print(f"{len(result)} songs of {len(mids)} levels, {os.path.getsize(out) // 1024} KB; skipped {dict(skipped)}")


if __name__ == "__main__":
    main(*sys.argv[1:])
