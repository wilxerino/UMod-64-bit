# Audio bench

Runs the real classes of `shell/src/umod/make` on recordings with known contents and scores every stage.

    PY=<venv>/Scripts/python.exe           # numpy, soundfile
    export AUDIO_BENCH=<scratch>/audio/bench
    $PY <scratch>/audio/heavy.py 3 $PY -X utf8 -I tools/audio_bench/bench.py STAGE --me YOU --src YOUR_JAVA_DIR --base voices/g2base

One command to score a new **Listen** or **Voices** against the current `voices/g2base` baseline on `tune` (add `--weights PATH/TO/listen.bin` for new Listen weights; replace `all` with `listen` or `voices` for full per-stage columns, and add `--each` for per-clip rows):

    AUDIO_BENCH=<scratch>/audio/bench <venv>/Scripts/python.exe <scratch>/audio/heavy.py 3 <venv>/Scripts/python.exe -X utf8 -I tools/audio_bench/bench.py all --me YOU --src YOUR_JAVA_DIR [--weights NEW_LISTEN.BIN] --base voices/g2base

`bench.py check` tests the scorers themselves. STAGE is `listen`, `voices`, `beats`, `arrange`, `chart`, `all` (the summary) or `render` (WAVs to listen to, in `runs/YOU/listen`:
`.original`, `.piano` = the chart as the game plays it, `.both` = original left, piano right). All stages always run; it only picks the columns.

| option | |
|---|---|
| `--src DIR` | your `.java` files replace those of the checkout, without touching it |
| `--from truth` | perfect notes instead of Listen's: how good is a later stage on its own |
| `--save NAME`, `--base NAME` or `WHO/NAME` | keep a result; print the change against a kept one (`v` = worse, `^` = better) |
| `--set tune` / `held` / `both` | tune is the default. Do not tune on held |
| `--clips 'a*,b*'`, `--each` | some clips; a row per clip |
| `--level 0..3` | the chart that is scored as sound, default 2 (Hard) |
| `--heap 200m` | Java heap, the phone's budget; a clip that needs more is reported as FAILED |
| `--weights FILE`, `--keep` | other listen.bin; keep all stages' notes in `runs/YOU/out` |

Listen's output is cached by its code, weights and the clip, so runs that do not change Listen take seconds.
Results saved before 28 Dec 13:37 (bench/v4 and earlier) are not comparable: the cache lost Note.lead and Note.bass. `voices/g2base` is the baseline since: lead F .648, bass F .655, chart melR .764, wrong .062 on tune.

## Numbers
All 0..1, higher is better unless marked (low). `-` means that the clip has no such truth.

- noteP/R/F: right pitch and onset within 50 ms, one to one.
- melP/R/F: the same for the lead against the known tune (100 ms on clips marked soft). Until a stage sets roles the highest voice counts as the lead, the lowest as the bass.
  From `arrange` on melR counts the tune wherever it is played, melFold in any octave. rpa / rca: share of the time the tune sounds that the lead has its pitch / pitch class.
- bassF: bass notes by pitch class.
- wrong (low): notes whose pitch class does not sound in the recording at that time. The number to keep down.
- beatF: beats within 70 ms at the annotated level; beatAny: at half, double, triple or off-beat too; tempoOk: tempo within 4 %; tempoOct: or a multiple of it. barF: downbeats within 70 ms.
- chordOk: time with the right root and third. out (low): notes outside the reference chord; outRef is the same for the recording's own notes, so only the excess is bad.
- chroma: correlation of the pitch classes heard over time, recording against rendered chart; unrelated music gives about 0.
- tuneTile: share of the chart's top voice that starts with a tile. onRow: share of the known tune's onsets within 40 ms of a tile row. drift (low): 90 % of chart notes are within so many seconds of where the arrangement has them.
- like: share of 15 properties (density, holds, doubles, repeats, chord sizes, range ...) inside the middle 80 % of the 150 built-in charts of nearest difficulty, mean of the four levels.
- sec: PC seconds, without decoding; 0.0x means that Listen came from the cache.

## Files
Clip: `NAME.wav` + `NAME.json` (title, genre, source, licence, and the known notes `[start, end, pitch, loud, role]`, melody, bass, beats, bars, chords; `partial`: not all instruments are annotated; `soft`: loose onsets).
`Run.java` runs the stages (same steps as Maker.sound), `chart.py` reads and plays charts, `score.py` has all the scores, `material.py` writes clips.
