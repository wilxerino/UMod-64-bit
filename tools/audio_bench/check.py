"""Do the scores mean what they say? Perfect notes must score 1, shuffled ones near 0, built-in charts must look built-in."""
import random
import numpy as np
import score
from chart import Chart


def main(a, game):
    import bench
    rnd, bad = random.Random(1), 0

    def expect(name, v, lo, hi):
        nonlocal bad
        ok = lo <= v <= hi
        bad += not ok
        print(f"{'ok ' if ok else 'BAD'} {name:44} {v:6.3f}  expected {lo} .. {hi}")

    rows = {}
    for which, name, m in bench.clips(a.data, a.set, a.clips):
        true, sec = m.get("notes"), m["seconds"]
        if not true: continue
        lead = [n for n in true if n[4] == score.MELODY]
        times = [rnd.uniform(0, sec) for _ in true]
        noise = [[t, t + n[1] - n[0], rnd.randint(36, 84)] + n[3:] for t, n in zip(times, true)]
        chords = score.chords_of(true, sec)
        heard = score.chroma(game.play(true, sec))
        for kind, notes in (("perfect", true), ("shuffled", noise)):
            r = rows.setdefault(kind, {})
            own = [n for n in notes if n[4] == score.MELODY]
            for k, v in dict(noteF=score.prf(notes, true)[2], wrong=score.wrong(notes, true), chordOk=score.harmony(notes, chords)[0], chroma=score.agree(heard, score.chroma(game.play(notes, sec))),
                             **{k: v for k, v in score.melody(own, lead, sec, False).items() if k in ("melF", "rpa")}).items(): r.setdefault(k, []).append(v)
        if m.get("beats"):
            b = np.array(m["beats"])
            for kind, x in (("perfect", b), ("double", np.arange(b[0], b[-1], np.diff(b).mean() / 2)), ("shuffled", np.sort([rnd.uniform(b[0], b[-1]) for _ in b]))):
                for k, v in score.beats(x, b).items(): rows.setdefault(kind, {}).setdefault(k, []).append(v)
    limits = {"perfect": dict(noteF=(1, 1), melF=(1, 1), rpa=(.99, 1), wrong=(0, 0), chordOk=(1, 1), chroma=(.999, 1.001), beatF=(1, 1), tempoOk=(1, 1)),
              "shuffled": dict(noteF=(0, .15), melF=(0, .1), rpa=(0, .15), wrong=(.4, 1), chordOk=(0, .3), chroma=(-.2, .3), beatF=(0, .45)),
              "double": dict(beatF=(.6, .72), beatAny=(.95, 1), tempoOk=(0, 0), tempoOct=(1, 1))}
    for kind, l in limits.items():
        for k, (lo, hi) in l.items(): expect(f"{kind}: {k}", float(np.mean(rows[kind][k])), lo, hi)
    ref = bench.reference(a.data, game)
    like = [bench.likeness(s, [r for r in ref if r is not s])[0] for s in rnd.sample(ref, 100)]
    expect("built-in charts: like", float(np.mean(like)), .75, .85)
    # our own reading of a chart against the game's index, which was checked against the engine
    some = rnd.sample(ref, 40)
    tiles = [len(game.chart(r["mid"]).tiles) / game.songs[r["mid"]]["tiles"] for r in some]
    expect("built-in charts: tiles as in songs.json", float(np.mean([abs(t - 1) < 1e-9 for t in tiles])), 1, 1)
    odd = dict(rnd.choice(ref), **{"tiles/s": 40, "sounds/s": .1, "chord": 9, "tuneRange": 0, "hold%": 100, "double%": 100, "repeat%": 100, "gap%": 90, "leap": 60})
    expect("absurd chart: like", bench.likeness(odd, ref)[0], 0, .5)
    print("scorers are sound" if not bad else f"{bad} expectations missed")
