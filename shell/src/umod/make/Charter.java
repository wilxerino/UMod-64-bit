package umod.make;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Turns notes on a beat grid into a chart for the engine (format: tools/song_index.py).
 *
 * The level decides how fine the tile rows are and how close together tiles come. The tune (Note.MELODY or outer voice)
 * is tapped first; where it leaves room the accompaniment is. A tile is held until the next one, as in the game's own
 * songs, which have hardly any gaps. Every other note goes to a second track at its exact time and plays by itself, so
 * easy levels sound the same. The engine turns a gap into a tile when that track has a note in it, so the tile before is
 * held over those. Lengths are counted in ticks, 16 to a tile row; a row is half an engine beat (baseBeats 0.5).
 */
public final class Charter {
    public static final String[] LEVELS = {"Easy", "Normal", "Hard", "Insane"};
    // Aimed at built-in charts of about 1.7, 2.8, 4.0 and 5.5 stars, with clear separation across levels. Between two levels every value is mixed
    private static final double[] ROWS = {4.0, 6.4, 8.6, 10.6};        // target rows per second
    private static final double[] MAX_RPS = {4.95, 7.45, 10.65, 13.10}; // comfortable upper rows/s per level
    private static final double[] MIN_TUNE = {0.25, 0.35, 0.45, 0.45}; // min tuneHit for a grid <= MAX_RPS to be acceptable
    private static final double[] APART = {0.35, 0.21, 0.056, 0.020};  // seconds; closer tiles pay a steeper cost
    private static final double[] PEN = {0.82, 0.58, 0.32, 0.13};      // DP closeness penalty scale
    private static final double[] EXP = {1.20, 1.20, 0.60, 0.50};      // DP closeness exponent (higher keeps Easy/Normal calm)
    private static final double[] TUNE = {1.60, 2.00, 2.50, 2.40};     // worth of a tile carrying the tune
    private static final double[] BACKING = {0.06, 0.32, 1.00, 1.45};  // worth of an accompaniment-only tile
    private static final double[] FILLED = {0.48, 0.60, 0.70, 0.76};   // target share of rows with a tile
    private static final double[] DOUBLES = {0, 0, 0.10, 0.32};  // share of tiles as doubles (within built-in p90)
    private static final double[] NEAR = {0.32, 0.38, 0.46, 0.46};       // how far off its row, in rows, backing may be tapped
    private static final double[] HASTE = {1.8, 1.8, 1.25, 1.25};        // extra cost of rows faster than aimed at
    private static final double[] FULL = {0.25, 0.25, 1, 1};                // cost of more tiles than aimed at: fine on a calm grid
    private static final double[] EMPTY = {1.2, 1.2, 3.0, 3.0};           // cost of fine grids with many empty rows
    private static final double[] CARRY = {0.35, 0.55, 1.25, 1.25};      // worth of a grid that carries the tune
    // Max snap onto a tile row: <= 42 ms stays inside the 50 ms timing window while keeping tune on tiles
    private static final double FLAM = 0.042, BREAK = 1.2;
    private static final int ROW = 16, PART = 16, CHORD = 6, BUCKETS = 32;
    /** Rows that share one tempo value. */
    public static final int STEP = 4;

    public String json;
    /** Tile rows per second, for every STEP rows. */
    public float[] tempo;
    public int tiles, holds, bpm, length;
    public float speed, peak, stars;
    public int[] density = new int[BUCKETS];

    private static final class Tile {
        final int row;
        int len = 1;
        double at, weight, best; // seconds, what it is worth, and the best sum of a choice that ends with it
        Tile before;
        boolean tune, pair;
        final List<Note> notes = new ArrayList<>(2);
        Tile(int row, double at) { this.row = row; this.at = at; }
    }

    /** The song cut into rows of one length. */
    private static final class Layout {
        double rpb, start, tuneHit; // rows per beat, beat of row 0, share of tune notes placed on a tile row
        int rows;
        List<Tile> tiles = new ArrayList<>();
        final List<Note> free = new ArrayList<>(); // what the second track plays
        double row(double beat) { return (beat - start) * rpb; }
    }

    private List<Tile> list;
    private int total;
    private final double[] beats;
    private final int[] bars;

    /** @param in sorted by start, with beats set @param beats seconds of every beat @param bars the beats that begin a bar */
    public Charter(List<Note> in, double[] beats, int[] bars, int level) { this(in, beats, bars, level, false); }

    /** @param level 0..3 @param own false for one of the four levels, which repeats the one below when it has nothing more to give */
    Charter(List<Note> in, double[] beats, int[] bars, double level, boolean own) {
        this.beats = beats;
        this.bars = bars;
        List<Note> notes = thin(in);
        if (notes.isEmpty()) throw new IllegalArgumentException("There are no notes to play");
        boolean[] tune = tune(notes);
        double first = notes.get(0).beat, last = 0;
        for (Note n : notes) last = Math.max(last, n.beat);
        double perBeat = (at(beats, last) - at(beats, first)) / Math.max(1e-6, last - first); // seconds
        if (!(perBeat > 0.05)) perBeat = 0.5;
        bpm = (int) Math.round(60 / perBeat);

        double m3 = miss(notes, 3), m4 = miss(notes, 4);
        boolean ternary = m3 < m4 * 0.80;
        boolean testBoth = Math.min(m3, m4) >= Math.max(m3, m4) * 0.72;

        // Build levels from 0 up to `level`; if a higher level adds < 15 % tiles AND < 0.4 stars over the last kept
        // level, emit the prior level unchanged so Imports drops it as an exact duplicate.
        Layout kept = build(notes, tune, first, last, perBeat, ternary, testBoth, own ? level : 0);
        double[] keptF = level > 0 && !own ? summary(kept) : null;
        for (int lvl = 1; lvl <= level && !own; lvl++) {
            Layout cand = build(notes, tune, first, last, perBeat, ternary, testBoth, lvl);
            double[] candF = summary(cand);
            double td = (candF[0] - keptF[0]) / Math.max(1.0, Math.max(keptF[0], candF[0]));
            double sd = candF[1] - keptF[1];
            if (td >= 0.155 || sd >= 0.41) { kept = cand; keptF = candF; }
        }
        write(kept);
    }

    private static double mix(double[] a, double lvl) {
        int i = (int) Math.min(a.length - 2, lvl);
        return a[i] + (lvl - i) * (a[i + 1] - a[i]);
    }

    /** Picks the grid, tiles and holds for one difficulty level without mutating `notes`. */
    private Layout build(List<Note> notes, boolean[] tune, double first, double last, double perBeat, boolean ternary, boolean testBoth, double lvl) {
        // Evaluate duple/triple grids; test both when rhythm is close so 3/4, 6/8, triplets and swing land cleanly.
        // Stay at or below MAX_RPS whenever a slower grid carries the tune acceptably (track 2 keeps remaining notes exact).
        double[] duple = {0.5, 1, 2, 4, 8, 16}, triple = {0.75, 1.5, 3, 6, 12};
        double rows = mix(ROWS, lvl), most = mix(MAX_RPS, lvl), filled = mix(FILLED, lvl);
        Layout bestSafe = null, bestAny = null;
        double leastSafe = 1e9, leastAny = 1e9;
        for (int g = 0; g < 2; g++) {
            if (!testBoth && (g == 1) != ternary) continue;
            double[] options = g == 0 ? duple : triple;
            double subPen = (g == 1) == ternary ? 0.0 : 0.18;
            for (double rpb : options) {
                double rps = rpb / perBeat;
                if (rps < 1.1 || rps > 22.0) continue;
                double ratio = rps / rows;
                double speedCost = Math.abs(Math.log(ratio));
                if (speedCost > 1.05) continue;
                if (ratio > 1.0) speedCost *= mix(HASTE, lvl);
                Layout l = lay(notes, tune, rpb, first, last, lvl);
                double fill = Math.max(0.05, l.tiles.size() / (double) l.rows);
                // On Easy/Normal, high fill on a calm grid is fine; don't jump to 2x speed just to reduce fill
                double fillErr = fill > filled ? mix(FULL, lvl) * Math.log(fill / filled) : Math.abs(Math.log(fill / filled));
                // Avoid overly fine grids with <50% fill that turn taps into holds and starve double tiles
                double lowFillPen = fill < 0.50 ? (0.50 - fill) * mix(EMPTY, lvl) : 0.0;
                double cost = speedCost + 0.85 * fillErr + lowFillPen - mix(CARRY, lvl) * l.tuneHit + subPen;
                int minTiles = Math.min(8, Math.max(2, notes.size() / 4));
                boolean okTune = l.tuneHit >= mix(MIN_TUNE, lvl) && l.tiles.size() >= minTiles;
                if (rps <= most && okTune && cost < leastSafe) {
                    leastSafe = cost; bestSafe = l;
                }
                double missPen = l.tuneHit < 0.20 ? 4.0 * (0.20 - l.tuneHit) : 0.0;
                if (l.tiles.size() < minTiles) missPen += 3.0;
                double overPen = rps > most ? 1.8 * Math.log(rps / most) : 0.0;
                if (cost + missPen + overPen < leastAny) {
                    leastAny = cost + missPen + overPen; bestAny = l;
                }
            }
        }
        Layout best = bestSafe != null ? bestSafe : bestAny;
        if (best == null) best = lay(notes, tune, 1, first, last, lvl);
        lengths(best, lvl);
        return best;
    }

    /** Exact (tiles, stars) of a finished Layout without writing JSON. */
    private double[] summary(Layout l) {
        List<Tile> list = l.tiles;
        int total = Math.max(l.rows, 3 * PART);
        for (Tile t : list) total = Math.max(total, t.row + t.len);
        float[] tmp = new float[(total + STEP - 1) / STEP];
        for (int i = 0; i < tmp.length; i++) {
            double from = l.start + i * STEP / l.rpb, till = from + STEP / l.rpb;
            tmp[i] = (float) Math.max(1, Math.min(24, STEP / Math.max(1e-3, at(beats, till) - at(beats, from))));
        }
        double[] row = new double[total + 1];
        for (int i = 0; i < total; i++) row[i + 1] = row[i] + 1 / tmp[i / STEP];
        double seconds = row[total];
        double[] times = new double[list.size() * 2];
        int count = 0;
        for (Tile t : list) {
            times[count++] = row[t.row];
            if (t.pair) times[count++] = row[t.row];
        }
        int lo = 0, most = 0;
        for (int hi = 0; hi < count; hi++) {
            while (times[hi] - times[lo] > 2) lo++;
            most = Math.max(most, hi - lo + 1);
        }
        double pk = most / 2.0;
        double st = 10 * (1 - Math.exp(-Math.pow((0.55 * count / seconds + 0.45 * pk) / 13, 1.25)));
        return new double[]{list.size(), st};
    }

    private Layout lay(List<Note> notes, boolean[] tune, double rpb, double first, double last, double lvl) {
        Layout l = new Layout();
        l.rpb = rpb;
        double origin = Math.rint(first * rpb), shift = first * rpb - origin; // a pickup far off the grid moves it
        l.start = (Math.abs(shift) < 0.3 ? origin : first * rpb) / rpb;
        l.rows = Math.max(1, (int) Math.round(l.row(last)) + 1);
        Tile[] slots = new Tile[l.rows];
        float mean = 0;
        for (Note n : notes) mean += n.loud / notes.size();
        if (mean < 1e-6f) mean = 0.5f;
        double backNear = mix(NEAR, lvl), tuneWorth = mix(TUNE, lvl), backing = mix(BACKING, lvl);
        int tuneTotal = 0, tunePlaced = 0;
        for (int i = 0; i < notes.size(); i++) {
            Note n = notes.get(i);
            if (tune[i]) tuneTotal++;
            double x = l.row(n.beat);
            int r = (int) Math.max(0, Math.min(l.rows - 1, Math.rint(x)));
            double at = at(beats, l.start + r / rpb), off = Math.abs(at - n.start), near = Math.abs(x - r);
            // Tune notes snap up to FLAM (42 ms); backing stays tight (<= 38 ms) so off-grid notes keep exact track-2 timing
            double backOff = 0.038;
            if (i > 0 && (tune[i] ? (off > FLAM || near > 0.48) : (near > backNear || off > backOff))) {
                l.free.add(n);
                continue;
            }
            if (tune[i]) tunePlaced++;
            if (slots[r] == null) slots[r] = new Tile(r, at);
            Tile t = slots[r];
            double loudScale = tune[i]
                ? Math.max(0.85, Math.min(1.15, 0.85 + 0.25 * n.loud / mean))
                : Math.max(0.55, Math.min(1.45, 0.55 + 0.50 * n.loud / mean));
            double worth = loudScale * (tune[i] ? tuneWorth * (1.0 - off / FLAM * 0.20) : backing);
            if (tune[i] && !t.tune) { t.tune = true; t.weight = 0; }
            if (tune[i] || !t.tune) t.weight = Math.max(t.weight, worth);
            t.notes.add(n);
        }
        l.tuneHit = tuneTotal > 0 ? tunePlaced / (double) tuneTotal : 1.0;

        // Stronger beats matter more
        boolean[] bar = new boolean[beats.length];
        for (int b : bars) if (b >= 0 && b < bar.length) bar[b] = true;
        for (Tile t : slots) if (t != null) {
            double b = l.start + t.row / rpb;
            int k = (int) Math.rint(b);
            t.weight *= Math.abs(b - k) < 0.01 ? (k >= 0 && k < bar.length && bar[k] ? 1.25 : 1.1)
                      : Math.abs(b * 2 - Math.rint(b * 2)) < 0.02 ? 1.0 : 0.88;
        }
        repeats(l, slots);

        // The most valuable choice of tiles, where close ones cost
        Tile[] c = new Tile[l.rows];
        int n = 0;
        Tile end = null;
        double pen = mix(PEN, lvl), apart = mix(APART, lvl), exp = mix(EXP, lvl);
        for (Tile t : slots) if (t != null) {
            for (int j = n - 1; j >= 0 && t.at - c[j].at < 2; j--) {
                double v = c[j].best - pen * Math.pow(apart / Math.max(0.01, t.at - c[j].at), exp);
                if (t.before == null || v > t.best) { t.best = v; t.before = c[j]; }
            }
            if (t.before == null && n > 0) { t.before = c[n - 1]; t.best = c[n - 1].best; }
            t.best += t.weight;
            c[n++] = t;
            if (end == null || t.best >= end.best) end = t;
        }
        for (Tile t = end; t != null; t = t.before) l.tiles.add(t);
        Collections.reverse(l.tiles);
        java.util.HashSet<Tile> taken = new java.util.HashSet<>(l.tiles);
        for (int i = 0; i < n; i++) if (!taken.contains(c[i])) l.free.addAll(c[i].notes);
        return l;
    }

    /** Lets bars that sound alike agree on what matters, so that they get the same tiles. */
    private void repeats(Layout l, Tile[] slots) {
        int n = bars.length;
        float[][] sound = new float[n][];
        List<List<Integer>> alike = new ArrayList<>();
        for (int b = 0; b + 1 < n; b++) {
            int from = (int) Math.rint(l.row(bars[b])), rows = (int) Math.rint(l.row(bars[b + 1])) - from;
            if (from < 0 || rows <= 0 || from + rows > l.rows) continue;
            float[] s = sound[b] = new float[rows * 12];
            double power = 0;
            for (int r = 0; r < rows; r++) if (slots[from + r] != null) for (Note x : slots[from + r].notes) s[r * 12 + x.pitch % 12] = 1;
            for (float v : s) power += v * v;
            if (power == 0) { sound[b] = null; continue; }
            for (int i = 0; i < s.length; i++) s[i] /= Math.sqrt(power);
            List<Integer> mine = null;
            double most = 0.65;
            for (List<Integer> a : alike) {
                float[] o = sound[a.get(0)];
                if (o.length != s.length) continue;
                double same = 0;
                for (int i = 0; i < s.length; i++) same += s[i] * o[i];
                if (same > most) { most = same; mine = a; }
            }
            if (mine == null) alike.add(mine = new ArrayList<>());
            mine.add(b);
        }
        for (List<Integer> a : alike) for (int r = 0; r < sound[a.get(0)].length / 12; r++) {
            double sum = 0;
            for (int b : a) { Tile t = slots[(int) Math.rint(l.row(bars[b])) + r]; if (t != null) sum += t.weight; }
            double avg = sum / a.size();
            for (int b : a) { Tile t = slots[(int) Math.rint(l.row(bars[b])) + r]; if (t != null) t.weight = 0.35 * t.weight + 0.65 * avg; }
        }
    }

    /** Holds every tile until the next, except over silence, and settles which of its notes the player plays. */
    private void lengths(Layout l, double lvl) {
        List<Tile> tiles = l.tiles;
        for (int i = 0; i < tiles.size(); i++) tiles.get(i).len = (i + 1 < tiles.size() ? tiles.get(i + 1).row : l.rows + 8) - tiles.get(i).row;
        if (lvl > 2) {
            pulse(l, lvl - 2);
            tiles = l.tiles;
            for (int i = 0; i < tiles.size(); i++) tiles.get(i).len = (i + 1 < tiles.size() ? tiles.get(i + 1).row : l.rows + 8) - tiles.get(i).row;
        }
        pairs(tiles, lvl);
        for (Tile t : tiles) if (t.tune && !t.pair && t.notes.size() > 1 && lvl < 3) { // deep bass & staggered notes ring on track 2; simultaneous harmony & MELODY stay on tile
            int top = 0;
            double at = t.at;
            boolean hasMel = false;
            for (Note n : t.notes) if (n.role == Note.MELODY) { hasMel = true; if (n.pitch > top) { top = n.pitch; at = n.start; } }
            if (!hasMel) for (Note n : t.notes) if (n.pitch > top && n.role != Note.BASS && n.role != Note.INNER) { top = n.pitch; at = n.start; }
            for (int i = t.notes.size() - 1; i >= 0 && t.notes.size() > 1; i--) {
                Note n = t.notes.get(i);
                if (n.role == Note.MELODY || (!hasMel && n.pitch == top)) continue;
                if (n.role == Note.BASS || (top > 0 && n.pitch < top - 19) || Math.abs(n.start - at) > 0.032)
                    l.free.add(t.notes.remove(i));
            }
        }
        boolean[] busy = new boolean[l.rows + 1];
        for (Note n : l.free) busy[(int) Math.max(0, Math.min(l.rows, Math.floor(l.row(n.beat) + 0.5 / ROW)))] = true;
        for (Tile t : tiles) {
            int room = t.len;
            double till = 0;
            for (Note n : t.notes) till = Math.max(till, l.row(n.beatEnd) - t.row);
            int k = Math.min(l.rows, t.row + room - 1);
            while (k > t.row && !busy[k]) k--;
            int need = Math.max(k + 1 - t.row, (int) Math.min(room, Math.max(1, Math.floor(till + 0.35))));
            if (at(beats, l.start + (t.row + room) / l.rpb) - at(beats, l.start + (t.row + need) / l.rpb) > BREAK || t == tiles.get(tiles.size() - 1)) t.len = need;
        }
    }

    /**
     * From Hard to Insane, turns more and more sustained multi-row holds (2..6 rows) into rhythmic accompaniment pulses using only notes already
     * sounding in that chord, so Insane hits ~5.5 stars and ~25% holds without adding any out-of-chord notes.
     */
    private void pulse(Layout l, double share) {
        List<Tile> src = l.tiles;
        if (src.isEmpty()) return;
        double least = -1; // the strongest tiles come first: bars that sound alike have the same strengths
        if (share < 1) {
            double[] w = new double[src.size()];
            for (int i = 0; i < w.length; i++) w[i] = src.get(i).weight;
            Arrays.sort(w);
            least = w[(int) ((1 - share) * (w.length - 1))];
        }
        List<Tile> out = new ArrayList<>(src.size() * 2);
        for (int i = 0; i < src.size(); i++) {
            Tile t = src.get(i);
            out.add(t);
            if (t.len < 2 || t.len > 6 || i + 1 >= src.size() || t.weight < least) continue;
            // Only pulse chords with >= 2 distinct pitches so we alternate voices (low repeat%, musical arpeggio)
            java.util.LinkedHashMap<Integer, Note> byPitch = new java.util.LinkedHashMap<>();
            int top = 0;
            double endRow = t.row;
            for (Note n : t.notes) {
                endRow = Math.max(endRow, l.row(n.beatEnd));
                if (n.pitch > top) top = n.pitch;
                byPitch.put(n.pitch, n);
            }
            if (byPitch.size() < 2) continue;
            double rowSec = (at(beats, l.start + (t.row + t.len) / l.rpb) - t.at) / t.len;
            if (rowSec < 0.075) continue; // keep pulse rate <= ~13.3 rows/s (humanly playable)
            int sustainRows = (int) Math.min(t.len, Math.max(Math.min(t.len, 4), Math.floor(endRow - t.row + 0.35)));
            if (sustainRows < 2) continue;
            List<Note> comp = new ArrayList<>();
            for (Note n : byPitch.values()) if (n.pitch < top) comp.add(n);
            Collections.sort(comp, new Comparator<Note>() { @Override public int compare(Note a, Note b) { return a.pitch - b.pitch; } });
            if (comp.size() == 1) comp.add(byPitch.get(top)); // alternate bass and upper chord tone without repeating same pitch
            int step = rowSec < 0.092 ? 2 : 1;
            int prevRow = t.row;
            Tile prevTile = t;
            for (int r = t.row + step, idx = 0; r < t.row + sustainRows; r += step, idx++) {
                if (r >= t.row + t.len) break;
                double rt = at(beats, l.start + r / l.rpb);
                Tile p = new Tile(r, rt);
                p.weight = t.weight * 0.72;
                Note pick = comp.get(idx % comp.size());
                Note copy = new Note(rt, rt + rowSec * step, pick.pitch, pick.loud * 0.85f);
                copy.beat = l.start + r / l.rpb;
                copy.beatEnd = l.start + (r + step) / l.rpb;
                copy.role = Note.INNER;
                p.notes.add(copy);
                if (comp.size() >= 2 && idx % 2 == 1) {
                    Note pick2 = comp.get((idx + 1) % comp.size());
                    if (pick2.pitch != pick.pitch) {
                        Note copy2 = new Note(rt, rt + rowSec * step, pick2.pitch, pick2.loud * 0.80f);
                        copy2.beat = copy.beat; copy2.beatEnd = copy.beatEnd; copy2.role = Note.INNER;
                        p.notes.add(copy2);
                    }
                }
                prevTile.len = r - prevRow;
                prevRow = r;
                prevTile = p;
                out.add(p);
            }
            prevTile.len = (t.row + t.len) - prevRow;
        }
        l.tiles = out;
    }

    /** Double tiles on the strongest chords of the harder levels. */
    private void pairs(List<Tile> tiles, double lvl) {
        if (mix(DOUBLES, lvl) <= 0) return;
        List<Tile> strong = new ArrayList<>();
        for (Tile t : tiles) if (t.len == 1 && t.notes.size() >= 2) strong.add(t);
        Collections.sort(strong, new Comparator<Tile>() { @Override public int compare(Tile a, Tile b) { return Double.compare(b.weight, a.weight); } });
        int left = (int) (tiles.size() * mix(DOUBLES, lvl));
        java.util.HashSet<Integer> taken = new java.util.HashSet<>();
        for (Tile t : strong) {
            if (left <= 0) break;
            if (lvl < 3 && (taken.contains(t.row - 1) || taken.contains(t.row + 1))) continue;
            if (lvl >= 3 && taken.contains(t.row - 1) && taken.contains(t.row - 2)) continue; // at most 2 consecutive doubles on Insane
            taken.add(t.row);
            t.pair = true;
            left--;
        }
    }

    private void write(Layout l) {
        List<Tile> tiles = l.tiles;
        int total = Math.max(l.rows, 3 * PART);
        for (Tile t : tiles) total = Math.max(total, t.row + t.len);
        // Three parts, cut at bars; the game awards a star for each
        int[] cut = {0, nearest(total / 3, l), nearest(total * 2 / 3, l), total};
        if (!fits(cut, tiles)) { cut[1] = free(total / 3, tiles); cut[2] = free(total * 2 / 3, tiles); }
        if (!fits(cut, tiles) && tiles.size() >= 3) { cut[1] = tiles.get(tiles.size() / 3).row; cut[2] = tiles.get(tiles.size() * 2 / 3).row; }
        if (cut[1] < 1 || cut[2] <= cut[1] || cut[2] >= total) { cut[1] = total / 3; cut[2] = total * 2 / 3; } // one or two tiles
        // Sort track-2 notes by quantized tick directly (avoids allocating a total*ROW array on long songs)
        int maxTick = total * ROW - 1;
        final int[] fTicks = new int[l.free.size()];
        Integer[] order = new Integer[l.free.size()];
        for (int i = 0; i < fTicks.length; i++) {
            fTicks[i] = (int) Math.max(0, Math.min(maxTick, Math.rint(l.row(l.free.get(i).beat) * ROW)));
            order[i] = i;
        }
        Arrays.sort(order, new Comparator<Integer>() { @Override public int compare(Integer a, Integer b) { return fTicks[a] - fTicks[b]; } });
        StringBuilder s = new StringBuilder(tiles.size() * 14 + l.free.size() * 12 + 256);
        s.append("{\"baseBpm\":240,\"musics\":[");
        int fi = 0;
        List<Note> group = new ArrayList<>(4);
        for (int p = 0; p < 3; p++) {
            s.append(p > 0 ? "," : "").append("{\"id\":").append(p + 1).append(",\"bpm\":240,\"baseBeats\":0.5,\"scores\":[\"");
            int at = cut[p];
            for (Tile t : tiles) {
                if (t.row < cut[p] || t.row >= cut[p + 1]) continue;
                if (t.row > at) { length(s, (t.row - at) * ROW, 'Q'); s.append(','); }
                if (t.pair) {
                    // Put MELODY / highest notes in the first half so the tune sounds at the exact row start
                    Collections.sort(t.notes, new Comparator<Note>() {
                        @Override public int compare(Note a, Note b) {
                            boolean am = a.role == Note.MELODY, bm = b.role == Note.MELODY;
                            return am != bm ? (am ? -1 : 1) : b.pitch - a.pitch;
                        }
                    });
                    int half = (t.notes.size() + 1) / 2;
                    s.append("5<");
                    chord(s, t.notes.subList(0, half));
                    s.append("[M],");
                    chord(s, t.notes.subList(half, t.notes.size()));
                    s.append("[M]>");
                } else { chord(s, t.notes); s.append('['); length(s, (Math.min(t.row + t.len, cut[p + 1]) - t.row) * ROW, 'H'); s.append(']'); }
                s.append(',');
                at = Math.min(t.row + t.len, cut[p + 1]);
            }
            if (cut[p + 1] > at) { length(s, (cut[p + 1] - at) * ROW, 'Q'); s.append(','); }
            s.append("\",\"");
            int from = cut[p] * ROW, end = cut[p + 1] * ROW;
            while (fi < order.length && fTicks[order[fi]] < from) fi++;
            while (fi < order.length && fTicks[order[fi]] < end) {
                int tick = fTicks[order[fi]];
                if (tick > from) { length(s, tick - from, 'Q'); s.append(','); }
                group.clear();
                while (fi < order.length && fTicks[order[fi]] == tick) group.add(l.free.get(order[fi++]));
                int nextTick = (fi < order.length && fTicks[order[fi]] < end) ? fTicks[order[fi]] : end;
                chord(s, group); s.append('['); length(s, nextTick - tick, 'H'); s.append("],");
                from = nextTick;
            }
            if (end > from) { length(s, end - from, 'Q'); s.append(','); }
            s.append("\"]}");
        }
        json = s.append("],\"audition\":{\"start\":[0,0],\"end\":[0,8]}}").toString();

        tempo = new float[(total + STEP - 1) / STEP];
        for (int i = 0; i < tempo.length; i++) {
            double from = l.start + i * STEP / l.rpb, till = from + STEP / l.rpb;
            tempo[i] = (float) Math.max(1, Math.min(24, STEP / Math.max(1e-3, at(beats, till) - at(beats, from))));
        }
        list = tiles;
        this.total = total;
        facts();
    }

    /** Seconds of a beat position, continued evenly past the ends of the grid. */
    static double at(double[] beats, double x) {
        int i = (int) Math.max(0, Math.min(beats.length - 2, Math.floor(x)));
        return beats[i] + (x - i) * (beats[i + 1] - beats[i]);
    }

    /** Drops doubled notes, folds the ends of the range onto the piano and keeps the engine's sound pool from running out. */
    private static List<Note> thin(List<Note> in) {
        List<Note> out = new ArrayList<>();
        double[] last = new double[128];
        Arrays.fill(last, -9);
        for (Note n : in) {
            while (n.pitch < 21) n.pitch += 12;
            while (n.pitch > 108) n.pitch -= 12;
            if (n.start - last[n.pitch] < 0.045) continue;
            last[n.pitch] = n.start;
            out.add(n);
        }
        List<Note> kept = new ArrayList<>();
        for (int i = 0; i < out.size(); ) {
            int j = i;
            while (j < out.size() && out.get(j).start - out.get(i).start < 0.03) j++;
            List<Note> chord = new ArrayList<>(out.subList(i, j));
            if (chord.size() > CHORD) { // keeps MELODY first, then outer voices, then loudest
                Collections.sort(chord, new Comparator<Note>() { @Override public int compare(Note a, Note b) { return a.pitch - b.pitch; } });
                final Note low = chord.get(0), high = chord.get(chord.size() - 1);
                Collections.sort(chord, new Comparator<Note>() {
                    @Override public int compare(Note a, Note b) {
                        boolean am = a.role == Note.MELODY, bm = b.role == Note.MELODY;
                        if (am != bm) return am ? -1 : 1;
                        boolean x = a == low || a == high, y = b == low || b == high;
                        return x != y ? (x ? -1 : 1) : Float.compare(b.loud, a.loud);
                    }
                });
                chord = chord.subList(0, CHORD);
            }
            kept.addAll(chord);
            i = j;
        }
        Collections.sort(kept);
        return kept;
    }

    /** Average distance to a grid of n lines a beat, in halves of its cell. */
    static double miss(List<Note> notes, int n) {
        double s = 0;
        for (Note x : notes) s += Math.abs(x.beat * n - Math.rint(x.beat * n)) * 2;
        return s / notes.size();
    }

    /** The notes marked as the tune, or else the highest voice: a note counts unless a higher one still sounds or starts with it. */
    private static boolean[] tune(List<Note> notes) {
        boolean[] out = new boolean[notes.size()];
        boolean known = false;
        for (int i = 0; i < out.length; i++) known |= out[i] = notes.get(i).role == Note.MELODY;
        if (known) return out;
        for (int i = 0; i < out.length; i++) {
            Note n = notes.get(i);
            boolean top = n.pitch >= 45;
            for (int j = i - 1; top && j >= 0 && n.start - notes.get(j).start < 1.5; j--) {
                Note o = notes.get(j);
                if (o.pitch > n.pitch && o.loud > n.loud * 0.5 && (n.start - o.start < 0.03 || o.end > n.start + 0.05 && o.pitch - n.pitch > 7)) top = false;
            }
            for (int j = i + 1; top && j < out.length && notes.get(j).start - n.start < 0.03; j++) if (notes.get(j).pitch > n.pitch && notes.get(j).loud > n.loud * 0.5) top = false;
            out[i] = top;
        }
        return out;
    }

    /** The bar line closest to a row that no hold crosses, or any free row. */
    private int nearest(int row, Layout l) {
        int best = -1;
        for (int b : bars) {
            int r = (int) Math.rint(l.row(b));
            if (r > 0 && free(r, l.tiles) == r && (best < 0 || Math.abs(r - row) < Math.abs(best - row))) best = r;
        }
        return best < 0 || Math.abs(best - row) > row / 4 ? free(row, l.tiles) : best;
    }

    /** The first row from here on that is not inside a hold. */
    /** Whether every part has a tile and none is cut through. */
    private static boolean fits(int[] cut, List<Tile> tiles) {
        int[] n = new int[3];
        for (Tile t : tiles) {
            int p = t.row < cut[1] ? 0 : t.row < cut[2] ? 1 : 2;
            if (t.row + t.len > cut[p + 1]) return false;
            n[p]++;
        }
        return cut[1] > 0 && cut[2] > cut[1] && cut[3] > cut[2] && n[0] > 0 && n[1] > 0 && n[2] > 0;
    }

    private static int free(int row, List<Tile> tiles) {
        for (Tile t : tiles) if (t.row < row && t.row + t.len > row) return t.row + t.len;
        return row;
    }

    private static void length(StringBuilder s, int ticks, char first) {
        for (; ticks >= 256; ticks -= 256) s.append(first);
        for (int k = 1; k <= 8; k++) if ((ticks & 256 >> k) != 0) s.append((char) (first + k));
    }

    private static final String[] NAMES = {"c", "#c", "d", "#d", "e", "f", "#f", "g", "#g", "a", "#a", "b"};

    /** What the game calls a piano key, 21 to 108. */
    public static String name(int pitch) {
        String n = NAMES[pitch % 12];
        int octave = pitch / 12 - 4; // 60 is c1
        return octave > 0 ? n + octave : octave == 0 ? n : n.toUpperCase(java.util.Locale.ROOT) + octave;
    }

    private static void chord(StringBuilder s, List<Note> l) {
        if (l.size() == 1) { s.append(name(l.get(0).pitch)); return; }
        java.util.TreeSet<Integer> p = new java.util.TreeSet<>(Collections.reverseOrder());
        for (Note n : l) p.add(n.pitch);
        String sep = "(";
        for (int x : p) { s.append(sep).append(name(x)); sep = "."; }
        s.append(')');
    }

    /** The same numbers tools/song_index.py works out for the game's songs. */
    private void facts() {
        tiles = holds = 0;
        double[] row = new double[total + 1];
        for (int i = 0; i < total; i++) row[i + 1] = row[i] + 1 / tempo[i / STEP];
        double seconds = row[total];
        List<Double> times = new ArrayList<>();
        for (Tile t : list) {
            tiles++;
            if (t.len > 1) holds++;
            for (int k = t.pair ? 2 : 1; k > 0; k--) times.add(row[t.row]);
        }
        int lo = 0, most = 0;
        for (int hi = 0; hi < times.size(); hi++) {
            while (times.get(hi) - times.get(lo) > 2) lo++;
            most = Math.max(most, hi - lo + 1);
        }
        int[] d = new int[BUCKETS];
        int top = 1;
        for (double t : times) top = Math.max(top, ++d[(int) Math.min(BUCKETS - 1, t / seconds * BUCKETS)]);
        for (int i = 0; i < BUCKETS; i++) density[i] = d[i] * 99 / top;
        peak = most / 2f;
        length = (int) Math.round(seconds);
        speed = (float) (total / seconds);
        stars = (float) (10 * (1 - Math.exp(-Math.pow((0.55 * times.size() / seconds + 0.45 * peak) / 13, 1.25))));
    }
}
