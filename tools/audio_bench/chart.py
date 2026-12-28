"""Charts as data: what sounds when, and which tiles are tapped (format: tools/song_index.py)."""
import bisect, csv, io, json, re, zipfile
import numpy as np, soundfile as sf

R = 22050
LAG = 0.051  # silence at the start of every piano sample; it delays the whole song alike, so it is cut off here
LEN = {c: 2.0 ** (3 - i) for s in ("HIJKLMNOP", "QRSTUVWXY") for i, c in enumerate(s)}
ITEM = re.compile(r"(\d+)<([^>]*)>|([^,;<>]+)")
NAMES = ["c", "#c", "d", "#d", "e", "f", "#f", "g", "#g", "a", "#a", "b"]
PITCH = re.compile(r"(#?)([a-gA-G])(-?\d*)$")


def pitch(name):
    m = PITCH.match(name)
    return 48 + NAMES.index(m[1] + m[2].lower()) + 12 * int(m[3] or 0) if m else None


def token(x):
    """(beats, pitches) of one note or rest."""
    m = re.search(r"\[([^\]]*)\]", x)
    length = sum(LEN.get(c, 0) for c in (m[1] if m else x))
    q = re.match(r"\(?([^\[()]*)\)?\[", x.strip())
    return length, [p for p in map(pitch, re.split(r"[.~$@%!^&]", q[1])) if p is not None] if q else []


class Chart:
    """notes: [start s, end s, pitch, track]; tiles: [start s, end s, rows, tiles in the row]; rate: tile rows a second"""

    def __init__(self, d, rates=None, tempo=None, step=4):
        self.notes, self.tiles, rows0 = [], [], 0.0
        if tempo is None:  # one rate per lap
            edge, clock = [0.0], [0.0]
        else:
            edge = [i * step for i in range(len(tempo) + 1)]
            clock = [0.0] + list(np.cumsum([step / v for v in tempo]))

        def at(row): return float(np.interp(row, edge, clock)) if row <= edge[-1] else clock[-1] + (row - edge[-1]) / (tempo[-1] if tempo is not None else rate)

        for i, m in enumerate(d["musics"]):
            base = float(m.get("baseBeats") or 0.5)
            if not m.get("scores"): continue
            rate = None if tempo is not None else rates[i]
            tracks, longest = [], 0.0
            for text in m["scores"]:
                t, items = 0.0, []
                for kind, group, single in ITEM.findall(text):
                    parts = [token(x) for x in re.split("[,;]", group if kind else single)]
                    items.append((t, kind, parts, "[" in (group or single)))
                    t += sum(p[0] for p in parts)
                tracks.append(items)
                longest = max(longest, t)
                if len(tracks) == 1: lap = t
            others = sorted(t for items in tracks[1:] for t, _, parts, _ in items if parts and parts[0][1])
            for k, items in enumerate(tracks):
                for t, kind, parts, sounds in items:
                    at0 = t
                    for length, ps in parts:
                        self.notes += [[at(rows0 + at0 / base), at(rows0 + (at0 + length) / base), p, k] for p in ps]
                        at0 += length
                    first = bisect.bisect_left(others, t - 1e-6)
                    if k == 0 and at0 > t and (kind or sounds or first < len(others) and others[first] < at0 - 1e-6):
                        self.tiles.append([at(rows0 + t / base), at(rows0 + at0 / base), (at0 - t) / base, 2 if kind == "5" else 1])
            rows0 += lap / base
            if tempo is None: edge.append(rows0); clock.append(clock[-1] + lap / base / rate)
        self.notes.sort()
        self.rows, self.seconds = rows0, at(rows0)
        self.grid = [at(r) for r in range(int(rows0) + 1)]  # seconds of every tile row


class Game:
    """The merged APK: its charts, tables and piano."""

    def __init__(self, apk, index):
        self.apk, self.index, self.z = apk, index, zipfile.ZipFile(apk)
        j = json.load(open(index, encoding="utf8"))
        self.songs = {s[0]: dict(zip(j["fields"], s)) for s in j["songs"]}
        text = self.z.read("assets/res/DB/music_json.csv").decode("utf-8-sig", "replace")
        self.ratio = {}
        for r in list(csv.reader(io.StringIO(text)))[2:]:
            if len(r) > 6 and r[1]: self.ratio.setdefault(int(r[1]), []).append((float(r[2] or 0), float(r[4] or 0)))
        self.samples = {}

    def chart(self, mid):
        d = json.loads(self.z.read(f"assets/res/song/{self.songs[mid]['file']}.json").decode("utf-8-sig"), strict=False)
        rates = []
        for i, m in enumerate(d["musics"]):
            bpm, ratio = self.ratio[mid][i] if i < len(self.ratio[mid]) else (0, 0)
            rates.append((ratio or float(m.get("bpm") or bpm or d.get("baseBpm")) / float(m.get("baseBeats") or 0.5)) / 60)
        return Chart(d, rates)

    def sample(self, p):
        if p not in self.samples:
            o, n = p // 12 - 4, NAMES[p % 12]
            n = n + str(o) if o > 0 else n if o == 0 else n.upper() + str(o)
            d, r = sf.read(io.BytesIO(self.z.read(f"assets/res/music/piano/{n}.mp3")), dtype="f4")
            d = d.mean(1) if d.ndim > 1 else d
            self.samples[p] = np.interp(np.arange(0, len(d) - 1, r / R), np.arange(len(d)), d).astype("f4")[int(LAG * R):]
        return self.samples[p]

    def play(self, notes, seconds):
        """Every sample rings out, as in the engine."""
        y = np.zeros(int((seconds + 2) * R), "f4")
        for n in notes:
            p, i = n[2], int(max(0, n[0]) * R)
            if i >= len(y): continue
            while p < 21: p += 12
            while p > 108: p -= 12
            s = self.sample(p)[:len(y) - i]
            y[i:i + len(s)] += s * .3
        return y
