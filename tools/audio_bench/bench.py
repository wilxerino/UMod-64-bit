"""Measures shell/src/umod/make on recordings with known contents. Usage and the meaning of every number: README.md."""
import argparse, fnmatch, glob, json, os, shutil, subprocess, sys, tempfile
from concurrent.futures import ProcessPoolExecutor

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)  # -I leaves it out
import numpy as np, soundfile as sf
import score
from chart import Chart, Game, R

REPO = os.path.dirname(os.path.dirname(HERE))
MAKE = os.path.join(REPO, "shell/src/umod/make")
LEVELS = ["Easy", "Normal", "Hard", "Insane"]
COLUMNS = {
    "listen": ["noteP", "noteR", "noteF", "wrong", "sec"],
    "voices": ["noteP", "noteR", "noteF", "melP", "melR", "melF", "rpa", "rca", "bassF", "wrong", "sec"],
    "beats": ["beatF", "beatAny", "barF", "tempoOk", "tempoOct", "sec"],
    "arrange": ["melP", "melR", "melFold", "rca", "bassF", "wrong", "chordOk", "out", "outRef", "dense", "sec"],
    "chart": ["melR", "melFold", "rca", "bassF", "wrong", "chordOk", "out", "outRef", "chroma", "tuneTile", "onRow", "drift", "like"],
}
COLUMNS["all"] = ["listen.noteF", "voices.noteF", "voices.melF", "voices.bassF", "beats.beatF", "beats.beatAny", "beats.tempoOk", "chart.melR", "chart.melFold", "chart.rca",
                  "chart.bassF", "chart.wrong", "chart.chordOk", "chart.out", "chart.chroma", "chart.tuneTile", "chart.like", "total.sec"]
LOWER = {"wrong", "out", "outRef", "sec", "drift"}


def build(cls, sources):
    """Checkout classes, with files of the same name from other folders on top."""
    files = {os.path.basename(f): f for f in glob.glob(MAKE + "/*.java")}
    for d in sources: files.update({os.path.basename(f): f for f in glob.glob(d + "/*.java")})
    files = [f for n, f in files.items() if n not in ("Sound.java", "Importer.java")] + [HERE + "/Run.java"]
    shutil.rmtree(cls, ignore_errors=True)
    os.makedirs(cls)
    subprocess.run(["javac", "-nowarn", "-d", cls, "-encoding", "UTF-8"] + files, check=True)


def clips(data, which, pattern):
    out = []
    for s in ("tune", "held") if which == "both" else (which,):
        for f in sorted(glob.glob(f"{data}/{s}/*.json")):
            name = os.path.basename(f)[:-5]
            if any(fnmatch.fnmatch(name, p) for p in pattern.split(",")): out.append((s, name, json.load(open(f, encoding="utf8"))))
    if not out: sys.exit(f"no clips match {pattern} in {which}")
    return out


def aligned(chart, notes):
    """Chart time starts at its first row: puts it back on the recording's clock, and tells how far notes then are from where they belong."""
    if not chart.notes or not notes: return [], 0.0, float("nan")
    shift = min(n[0] for n in notes) - chart.notes[0][0]
    for _ in range(2):
        moved = [[n[0] + shift, n[1] + shift, n[2], .6, 0] for n in chart.notes]
        d = [notes[b][0] - moved[a][0] for a, b in score.pairs(moved, notes, 0.25)]
        shift += float(np.median(d)) if d else 0
    moved = [[n[0] + shift, n[1] + shift, n[2], .6, 0] for n in chart.notes]
    return moved, shift, float(np.percentile(np.abs(np.array(d) - np.median(d)), 90)) if d else float("nan")


def judge(meta, wav, out, level, game, ref):
    """{stage: {number: value}} of one clip."""
    if "error" in out: return {}
    seconds, soft = meta["seconds"], meta.get("soft", False)
    true = [n for n in meta.get("notes") or []]
    lead = meta.get("melody") or [n for n in true if n[4] == score.MELODY]
    bass = meta.get("bass") or [n for n in true if n[4] == score.BASS]
    y, _ = sf.read(wav, dtype="f4")
    sound = score.chroma(y)
    chords = meta.get("chords") or (score.chords_of(true, seconds) if true else score.chords_of_audio(sound))
    r = {}

    def common(notes, tops=True):
        s = {}
        if true: s["wrong"] = score.wrong(notes, true)
        if tops and lead: s.update(score.melody(score.part(notes, score.MELODY), lead, seconds, soft))
        if tops and bass: s["bassF"] = score.prf(score.part(notes, score.BASS), bass, 0.1 if soft else 0.05, True)[2]
        return s

    def heard(notes):
        s = common(notes)
        if lead:  # the tune counts wherever it is played
            s["melR"] = score.prf(notes, lead, 0.1 if soft else 0.05)[1]
            s["melFold"] = score.prf(notes, lead, 0.1 if soft else 0.05, True)[1]
        s["chordOk"], s["out"] = score.harmony(notes, chords)
        if true: s["outRef"] = score.harmony(true, chords)[1]
        return s

    for stage in ("listen", "voices"):
        if stage not in out: continue
        r[stage] = common(out[stage], stage == "voices")
        if true and not meta.get("partial"): r[stage].update(zip(("noteP", "noteR", "noteF"), score.prf(out[stage], true)))
    if meta.get("beats"): r["beats"] = score.beats(out["beats"], meta["beats"])
    if meta.get("bars"):
        inside = [out["beats"][i] for i in out["bars"] if meta["beats"][0] - 0.2 < out["beats"][i] < meta["beats"][-1] + 0.2]
        r["beats"]["barF"] = score.beat_f(inside, meta["bars"])
    r["arrange"] = heard(out["arrange"])
    r["arrange"]["dense"] = len(out["arrange"]) / seconds
    for stage in ("listen", "voices", "beats", "arrange"):
        if stage + "Seconds" in out: r.setdefault(stage, {})["sec"] = out[stage + "Seconds"]
    r["total"] = {"sec": sum(v for k, v in out.items() if k.endswith("Seconds"))}
    r["shapes"] = []
    for i, c in enumerate(out["charts"]):
        chart = Chart(c["chart"], tempo=c["tempo"], step=c["step"])
        shape = score.shape(chart)
        r["shapes"].append(shape)
        if i != level: continue
        notes, shift, drift = aligned(chart, out["arrange"])
        r["chart"] = heard(notes)
        r["chart"].update(drift=drift, chroma=score.agree(sound, score.chroma(game.play(notes, seconds)[:len(y)])))
        if lead: r["chart"]["onRow"] = score.on_rows(lead, [t + shift for t in chart.grid])
        if shape: r["chart"]["tuneTile"] = shape["tuneTile%"] / 100
    if ref: r["chart"]["like"] = float(np.mean([likeness(s, ref)[0] for s in r["shapes"] if s]))
    return r


def likeness(shape, ref, genre=None):
    """Share of the numbers that lie within the middle 80 % of the 150 built-in charts closest in difficulty, and those that do not."""
    rows = [s for s in ref if genre is None or s["genre"] == genre]
    rows = sorted(rows, key=lambda s: abs(s["stars"] - shape["stars"]))[:150]
    out = {}
    for k in score.SHAPE[1:]:
        v = np.array([s[k] for s in rows], float)
        lo, hi = np.nanpercentile(v, [10, 90])
        if not lo - 1e-6 <= shape[k] <= hi + 1e-6: out[k] = (shape[k], lo, hi)
    return 1 - len(out) / (len(score.SHAPE) - 1), out


def builtin(job):
    apk, index, mids = job
    from genres import genre
    game, rows = Game(apk, index), []
    for mid in mids:
        try: shape = score.shape(game.chart(mid))
        except (KeyError, IndexError, TypeError, ValueError, ZeroDivisionError) as e: print("  built-in", mid, "skipped:", repr(e)); continue
        if shape: rows.append(dict(shape, mid=mid, genre=genre(game.songs[mid]["artist"])))
    return rows


def reference(work, game):
    path = f"{work}/builtin.json"
    if not os.path.exists(path):
        mids = list(game.songs)
        with ProcessPoolExecutor(2) as pool: rows = [r for part in pool.map(builtin, [(game.apk, game.index, mids[i::16]) for i in range(16)]) for r in part]
        json.dump(sorted(rows, key=lambda r: r["mid"]), open(path, "w"))
    return json.load(open(path))


def mean(rows, col):
    stage, k = col.split(".")
    v = [r[stage][k] for r in rows if k in r.get(stage, {}) and r[stage][k] == r[stage][k]]
    return float(np.mean(v)) if v else float("nan")


def table(res, cols, base=None, each=False):
    """Rows: every clip if asked, genres, the whole set. With a base only clips both runs have are compared."""
    lines = []
    head = f"{'':30}{'n':>4} " + "".join(f"{c.split('.')[1] if len({x.split('.')[0] for x in cols}) == 1 else c.replace('.', chr(10)).split(chr(10))[1]:>9}" for c in cols)
    top = f"{'':35}" + "".join(f"{c.split('.')[0]:>9}" for c in cols)

    def row(name, keys):
        rows = [res[k]["scores"] for k in keys]
        old = [base[k]["scores"] for k in keys] if base else None
        s = f"{name[:30]:30}{len(rows):4} "
        for c in cols:
            v = mean(rows, c)
            s += f"{'-':>9}" if v != v else f"{v:9.3f}"
        lines.append(s)
        if old:
            s = f"{'   change':35}"
            for c in cols:
                d = mean(rows, c) - mean(old, c)
                s += f"{'-':>9}" if d != d else f"{d:+9.3f}" if abs(d) < 0.0005 or c.split('.')[1] == 'like' else f"{d:+8.3f}{'v' if (d < 0) != (c.split('.')[1] in LOWER) else '^'}"
            lines.append(s)

    keys = [k for k in res if res[k]["scores"] and (not base or base.get(k, {}).get("scores"))]
    for which in ("tune", "held"):
        own = [k for k in keys if res[k]["set"] == which]
        if not own: continue
        lines += ["", f"== {which} ==", top, head]
        if each:
            for k in own: row(k.split("/")[1], [k])
            lines.append("")
        for g in sorted({res[k]["genre"] for k in own}): row(g, [k for k in own if res[k]["genre"] == g])
        row("ALL " + which, own)
    for k in res:
        if res[k].get("error"): lines.append(f"FAILED {k}: {res[k]['error'][:600]}")
    return "\n".join(lines)


def shapes(res, ref):
    """Medians of the made charts against built-in ones of like difficulty."""
    lines = []
    for which in ("tune", "held"):
        for l in range(4):
            mine = [r["scores"]["shapes"][l] for r in res.values() if r["set"] == which and r["scores"] and r["scores"]["shapes"][l]]
            if not mine: continue
            near = [s for m in mine for s in sorted(ref, key=lambda s: abs(s["stars"] - m["stars"]))[:60]]
            if l == 0: lines += ["", f"== charts, {which} ({len(mine)}): median, and built-in charts of the same stars: 10% - median - 90% =="]
            lines.append(f"{LEVELS[l]:8}" + "  ".join(f"{k} {np.nanmedian([m[k] for m in mine]):.1f} ({'/'.join(f'{v:.1f}' for v in np.nanpercentile([s[k] for s in near], [10, 50, 90]))})" for k in score.SHAPE))
    return "\n".join(lines)


def run(a, game):
    work = f"{a.data}/runs/{a.me}"
    os.makedirs(work, exist_ok=True)
    cache = f"{a.data}/cache"
    os.makedirs(cache, exist_ok=True)
    build(work + "/cls", a.src)
    todo = clips(a.data, a.set, a.clips)
    ref = reference(a.data, game)
    res = {}
    with tempfile.TemporaryDirectory(dir=work) as tmp:
        for which in dict.fromkeys(t[0] for t in todo):
            own = [t for t in todo if t[0] == which and (a.feed != "truth" or t[2].get("notes") and not t[2].get("partial"))]
            if not own: continue
            wavs = [f"{a.data}/{which}/{n}.wav" for _, n, _ in own]
            if a.feed == "truth":
                for i, (_, n, m) in enumerate(own):
                    wavs[i] = f"{tmp}/{n}.wav"
                    shutil.copy(f"{a.data}/{which}/{n}.wav", wavs[i])
                    open(f"{tmp}/{n}.notes", "w").write("\n".join("%f %f %d %f 0" % tuple(x[:4]) for x in sorted(m["notes"])))
            out = f"{tmp}/{which}"
            os.mkdir(out)
            subprocess.run(
                ["java", "-Xmx" + a.heap, "-XX:ActiveProcessorCount=3", "-Dvoices=" + os.path.join(REPO, "shell/assets/umod/voices.bin"), "-cp", work + "/cls", "umod.make.Run", a.weights, cache, out, a.feed] + wavs,
                check=True, creationflags=getattr(subprocess, "BELOW_NORMAL_PRIORITY_CLASS", 0))  # the PC is shared, and a phone has few cores
            for _, n, m in own:
                o = json.load(open(f"{out}/{n}.json", encoding="utf8"))
                wav = f"{a.data}/{which}/{n}.wav"
                res[f"{which}/{n}"] = dict(set=which, genre=m["genre"], error=o.get("error"), scores=judge(m, wav, o, a.level, game, ref))
                if a.keep or a.stage == "render":
                    os.makedirs(work + "/out", exist_ok=True)
                    json.dump(o, open(f"{work}/out/{which}-{n}.json", "w"))
                if a.stage == "render" and "charts" in o: render(f"{work}/listen", which, n, m, wav, o, a.level, game)
    return res, ref


def level_db(y): return y / max(1e-6, np.sqrt(np.mean(y ** 2))) * 0.1


def save(path, y): sf.write(path, np.clip(y, -1, 1), R, subtype="PCM_16")


def render(folder, which, name, meta, wav, out, level, game):
    """NAME.original, NAME.piano (the chart as the game plays it) and NAME.both (left ear original, right ear piano)."""
    os.makedirs(folder, exist_ok=True)
    c = out["charts"][level]
    notes, _, _ = aligned(Chart(c["chart"], tempo=c["tempo"], step=c["step"]), out["arrange"])
    x, _ = sf.read(wav, dtype="f4")
    x, y = level_db(x), level_db(game.play(notes, meta["seconds"])[:len(x)])
    n = min(len(x), len(y))
    base = f"{folder}/{which}-{name}"
    save(base + ".original.wav", x)
    save(base + ".piano.wav", y)
    save(base + ".both.wav", np.stack([x[:n], y[:n]], 1))
    print("  " + base + ".{original,piano,both}.wav")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("stage", choices=list(COLUMNS) + ["render", "check"])
    p.add_argument("--data", default=os.environ.get("AUDIO_BENCH"), help="folder with tune/, held/ (or set AUDIO_BENCH)")
    p.add_argument("--scratch", help="folder with m1.apk; default: two above --data")
    p.add_argument("--me", default="bench", help="your name: separates class folders and results")
    p.add_argument("--set", default="tune", choices=["tune", "held", "both"])
    p.add_argument("--clips", default="*", help="name patterns, comma separated")
    p.add_argument("--src", action="append", default=[], help="folder whose .java files replace the checkout's; may repeat")
    p.add_argument("--weights", default=os.path.join(REPO, "shell/assets/umod/listen.bin"))
    p.add_argument("--from", dest="feed", default="heard", choices=["heard", "truth", "maker"], help="truth: perfect notes instead of Listen's; maker: Maker.sound itself, last stages only")
    p.add_argument("--level", type=int, default=2, help="chart that is listened to, 0..3")
    p.add_argument("--heap", default="200m", help="Java heap, the phone's budget by default")
    p.add_argument("--save", help="keep the result under this name")
    p.add_argument("--base", help="compare with a kept result: NAME of yours, or WHO/NAME")
    p.add_argument("--each", action="store_true", help="a row per clip")
    p.add_argument("--keep", action="store_true", help="keep every stage's output in runs/ME/out")
    a = p.parse_args()
    if not a.data: p.error("--data or AUDIO_BENCH is needed")
    a.data = a.data.replace("\\", "/")
    game = Game((a.scratch or a.data + "/../..") + "/m1.apk", os.path.join(REPO, "shell/assets/umod/songs.json"))
    if a.stage == "check":
        import check
        return check.main(a, game)
    res, ref = run(a, game)
    if a.save: json.dump(res, open(f"{a.data}/runs/{a.me}/{a.save}.json", "w"))
    base = json.load(open(f"{a.data}/runs/{a.base if '/' in a.base else a.me + '/' + a.base}.json")) if a.base else None
    stage = "all" if a.stage == "render" else a.stage
    print(table(res, [c if "." in c else f"{stage}.{c}" for c in COLUMNS[stage]], base, a.each))
    if stage in ("all", "chart"): print(shapes(res, ref))


if __name__ == "__main__":
    main()
