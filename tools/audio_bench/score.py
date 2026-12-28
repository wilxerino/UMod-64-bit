"""Scores for every stage. Times in seconds, notes are [start, end, pitch, loud, role]; nothing here knows the code under test."""
import math
import numpy as np

MELODY, BASS = 1, 2
NAN = float("nan")


def pairs(found, true, near=0.05, fold=False):
    """Largest one-to-one matching of equal pitches (or pitch classes) with onsets within `near`: indices into both."""
    key = (lambda p: round(p) % 12) if fold else round
    a, b, out = {}, {}, []
    for d, l in ((a, found), (b, true)):
        for i, n in enumerate(l): d.setdefault(key(n[2]), []).append((n[0], i))
    for p in a.keys() & b.keys():
        x, y, i, j = sorted(a[p]), sorted(b[p]), 0, 0
        while i < len(x) and j < len(y):
            if x[i][0] < y[j][0] - near: i += 1
            elif y[j][0] < x[i][0] - near: j += 1
            else: out.append((x[i][1], y[j][1])); i += 1; j += 1
    return out


def prf(found, true, near=0.05, fold=False):
    h = len(pairs(found, true, near, fold))
    p, r = h / max(1, len(found)), h / max(1, len(true))
    return p, r, 2 * p * r / max(1e-9, p + r)


def skyline(notes, low=False):
    """The outer voice: notes with nothing beyond them starting along or sounding on."""
    out, s, held = [], -1 if low else 1, []
    notes = sorted(notes)
    for i, n in enumerate(notes):
        held = [m for m in held if m[1] > n[0] + 0.05]
        ok = all((m[2] - n[2]) * s <= 0 for m in held)
        for m in notes[i + 1:]:
            if m[0] > n[0] + 0.03: break
            ok &= (m[2] - n[2]) * s <= 0
        if ok: out.append(n)
        held.append(n)
    return out


def part(notes, role):
    """Notes of a role; the outer voice while a stage does not set roles yet."""
    own = [n for n in notes if n[4] == role]
    return own or skyline(notes, role == BASS)


def frames(notes, seconds, low=False):
    """Pitch of the voice in every 10 ms, 0 where silent."""
    f = np.zeros(int(seconds * 100) + 1)
    for n in sorted(notes, key=lambda n: n[2], reverse=low): f[int(max(0, n[0]) * 100):int(n[1] * 100) + 1] = n[2]
    return f


def melody(found, true, seconds, soft):
    """Onsets of the tune as notes, and (as in MIREX melody extraction) pitch and pitch class over the time it sounds."""
    near = 0.1 if soft else 0.05
    p, r, f = prf(found, true, near)
    fold = prf(found, true, near, True)[1]
    t, g = frames(true, seconds), frames(found, seconds)
    on = t > 0
    d = np.abs(t - g)[on]
    hit = (g[on] > 0) & (np.abs(d - 12 * np.round(d / 12)) <= 0.5)
    return dict(melP=p, melR=r, melF=f, melFold=fold, rpa=float(((g[on] > 0) & (d <= 0.5)).mean()) if on.any() else NAN, rca=float(hit.mean()) if on.any() else NAN)


def beat_f(found, true, near=0.07):
    if not len(found) or not len(true): return 0.0
    i = j = h = 0
    while i < len(found) and j < len(true):
        if found[i] < true[j] - near: i += 1
        elif true[j] < found[i] - near: j += 1
        else: h += 1; i += 1; j += 1
    return 2 * h / (len(found) + len(true))


def beats(found, true):
    """beatF at the annotated level; beatAny at the best of it, half, double and triple; tempo is found / true."""
    true = np.asarray(true, float)
    found = np.asarray(found, float)
    found = found[(found > true[0] - 0.2) & (found < true[-1] + 0.2)]
    if len(found) < 2: return dict(beatF=0.0, beatAny=0.0, tempo=0.0, tempoOk=0.0, tempoOct=0.0)
    mid = (true[1:] + true[:-1]) / 2
    third = np.sort(np.concatenate([true] + [true[:-1] + np.diff(true) * k / 3 for k in (1, 2)]))
    levels = [true, true[::2], true[1::2], mid, np.sort(np.concatenate([true, mid])), third, true[::3], true[1::3], true[2::3]]
    ratio = float(np.median(np.diff(true)) / np.median(np.diff(found)))
    close = lambda k: abs(ratio / k - 1) < 0.04
    return dict(beatF=beat_f(found, true), beatAny=max(beat_f(found, l) for l in levels), tempo=ratio, tempoOk=float(close(1)),
                tempoOct=float(any(close(k) for k in (0.5, 1, 2, 3, 1 / 3))))


def on_rows(lead, rows, near=0.04):
    """Share of the tune's true onsets that a tile row of the chart falls on."""
    rows = np.asarray(rows)
    return float(np.mean([np.abs(rows - n[0]).min() <= near for n in lead]))


def chroma(y, rate=22050, size=8192, hop=2205):
    """12 x frames (10 a second): the strongest partial within each semitone, compressed, C1..B6."""
    n = max(1, len(y) // hop)
    y = np.concatenate([np.zeros(size // 2, "f4"), y, np.zeros(size, "f4")])
    f = np.fft.rfftfreq(size, 1 / rate)
    key = np.full(len(f), -1)
    key[1:] = np.round(69 + 12 * np.log2(f[1:] / 440)).astype(int)
    window, out = np.hanning(size), np.zeros((12, n))
    cols = [(p % 12, np.nonzero(key == p)[0]) for p in range(36, 96)]
    cols = [(c, k[0], k[-1] + 1) for c, k in cols if len(k)]
    for i in range(n):
        m = np.abs(np.fft.rfft(y[i * hop:i * hop + size] * window))
        for c, a, b in cols: out[c, i] += math.log1p(m[a:b].max())
    k = np.ones(5) / 5
    return np.array([np.convolve(r, k, "same") for r in out])


def agree(a, b):
    """Mean correlation of two chromagrams over time, where the first is not silent. Unrelated music gives about 0."""
    n = min(a.shape[1], b.shape[1])
    a, b = a[:, :n], b[:, :n]
    loud = a.sum(0) > 0.1 * a.sum(0).max()
    a, b = a - a.mean(0), b - b.mean(0)
    c = (a * b).sum(0) / np.maximum(1e-9, np.sqrt((a * a).sum(0) * (b * b).sum(0)))
    return float(c[loud].mean())


KINDS = {"maj": (0, 4, 7), "min": (0, 3, 7), "dim": (0, 3, 6), "aug": (0, 4, 8), "7": (0, 4, 7, 10), "maj7": (0, 4, 7, 11), "min7": (0, 3, 7, 10), "dim7": (0, 3, 6, 9),
         "hdim7": (0, 3, 6, 10), "minmaj7": (0, 3, 7, 11), "maj6": (0, 4, 7, 9), "min6": (0, 3, 7, 9), "sus4": (0, 5, 7), "sus2": (0, 2, 7), "9": (0, 4, 7, 10, 2),
         "maj9": (0, 4, 7, 11, 2), "min9": (0, 3, 7, 10, 2), "5": (0, 7), "1": (0,)}
ROOT = {"C": 0, "D": 2, "E": 4, "F": 5, "G": 7, "A": 9, "B": 11}


def chord(label):
    """(root, pitch classes) of a Harte label such as F#:min7/b3; None for no chord."""
    if not label or label[0] in "NX": return None
    root, _, kind = label.partition(":")
    root = root.split("/")[0]
    r = (ROOT[root[0]] + root.count("#") - root.count("b")) % 12
    kind = kind.split("/")[0].split("(")[0] or "maj"
    return r, [(r + k) % 12 for k in KINDS.get(kind, KINDS["min"] if kind.startswith("min") else KINDS["maj"])]


def histogram(notes, a, z):
    h = np.zeros(12)
    for n in notes:
        d = min(n[1], z) - max(n[0], a)
        if d > 0: h[round(n[2]) % 12] += d ** 0.5 * (1.5 if n[2] < 55 else 1)
    return h


def triad(h):
    """The major or minor triad that explains a pitch class histogram best, as a Harte label."""
    if h.sum() <= 0: return "N"
    best = max(((h[(r + 0) % 12] * 1.2 + h[(r + t) % 12] + h[(r + 7) % 12] - 0.5 * (h.sum() - h[r] - h[(r + t) % 12] - h[(r + 7) % 12])), -r, t) for r in range(12) for t in (3, 4))
    return "C C# D D# E F F# G G# A A# B".split()[-best[1]] + (":min" if best[2] == 3 else ":maj")


def chords_of(notes, seconds, step=1.0):
    """Reference chords where nobody annotated any: one per `step`, from the notes that sound."""
    return [[t, t + step, triad(histogram(notes, t, t + step))] for t in np.arange(0, seconds, step)]


def chords_of_audio(c):
    """The same from a chromagram, for recordings with no notes known."""
    return [[i / 10, i / 10 + 1, triad(np.maximum(0, c[:, i:i + 10].mean(1) - np.median(c[:, i:i + 10].mean(1))))] for i in range(0, c.shape[1] - 9, 10)]


def harmony(notes, ref):
    """chordOk: time share with the reference's root and third; out: share of notes that are not in the chord they start in."""
    same = total = out = count = 0
    for a, z, label in ref:
        c = chord(label)
        if not c: continue
        mine = chord(triad(histogram(notes, a, z)))
        total += z - a
        if mine and mine[0] == c[0] and ((c[0] + 3) % 12 in mine[1]) == ((c[0] + 3) % 12 in c[1]): same += z - a
        for n in notes:
            if a <= n[0] + 0.03 < z: count += 1; out += round(n[2]) % 12 not in c[1]
    return same / total if total else NAN, out / count if count else NAN


def wrong(found, true, near=0.08):
    """Share of notes whose pitch class does not sound in the truth around their start: what a listener hears as wrong."""
    by = {}
    for n in true: by.setdefault(round(n[2]) % 12, []).append((n[0] - near, n[1] + near))
    return sum(not any(a <= n[0] <= z for a, z in by.get(round(n[2]) % 12, ())) for n in found) / max(1, len(found))


SHAPE = ["stars", "rows/s", "tiles/s", "sounds/s", "peak", "hold%", "double%", "repeat%", "gap%", "chord", "bigchord%", "low", "high", "tuneRange", "tuneTile%", "leap"]


def shape(c):
    """What a chart is like to play and hear, whoever made it."""
    from collections import Counter
    n, tiles, sec = c.notes, c.tiles, max(1e-6, c.seconds)
    if not n or len(tiles) < 2: return None
    at = np.array([t[0] for t in tiles])
    times = [t[0] for t in tiles for _ in range(t[3])]
    lo = peak = 0
    for hi, t in enumerate(times):
        while t - times[lo] > 2: lo += 1
        peak = max(peak, hi - lo + 1)
    peak /= 2
    starts = Counter(round(x[0], 2) for x in n)
    lead = skyline(n)
    close = lambda t: np.abs(at[max(0, np.searchsorted(at, t) - 1):np.searchsorted(at, t) + 1] - t).min(initial=9) < 0.02
    tops = {}
    for x in n: tops[round(x[0], 2)] = max(tops.get(round(x[0], 2), 0), x[2])
    onTile = [tops.get(round(t, 2), 0) for t in at]
    same = [a == b for a, b in zip(onTile, onTile[1:]) if a and b]
    p, q = np.array([x[2] for x in n]), np.array([x[2] for x in lead])
    return {"stars": 10 * (1 - math.exp(-((0.55 * len(times) / sec + 0.45 * peak) / 13) ** 1.25)), "rows/s": c.rows / sec, "tiles/s": len(times) / sec, "sounds/s": len(n) / sec,
            "peak": peak, "hold%": 100 * np.mean([t[2] > 1.01 and t[3] == 1 for t in tiles]), "double%": 100 * np.mean([t[3] == 2 for t in tiles]),
            "repeat%": 100 * np.mean(same) if same else NAN, "gap%": 100 * max(0, 1 - sum(max(1, t[2]) for t in tiles) / c.rows),
            "chord": len(n) / len(starts), "bigchord%": 100 * np.mean([v >= 4 for v in starts.values()]), "low": np.percentile(p, 5), "high": np.percentile(p, 95),
            "tuneRange": np.percentile(q, 95) - np.percentile(q, 5), "tuneTile%": 100 * np.mean([close(x[0]) for x in lead]),
            "leap": float(np.mean(np.abs(np.diff(q)))) if len(q) > 1 else 0.0}
