package umod.make;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Rewrites a MIDI file for a band as something one piano can play: the tune on top, a light bass and few notes between.
 * All the notes of a band at once drown the tune, more so in the game, where every note is equally loud and a sound is
 * cut off once twenty others have started. Files with only a piano in them stay as they are.
 */
final class Parts {
    /** What one instrument of the file plays. */
    static final class Part {
        final int program;
        final String name;
        final List<Note> notes = new ArrayList<>();
        List<Note> top;       // the highest note of every onset
        int middle;           // pitch
        double single, seconds;
        double lead;          // how much it looks like the tune
        double[] facts;
        Part(int program, String name) { this.program = program; this.name = name; }
    }

    private static final double CHORD = 0.03;
    /** Of facts(), found on half of the RWC pop songs, whose tunes are labelled, and checked on the other half. */
    private static final double[] WEIGHTS = {2.80, -1.53, -1.76, 0.66, -1.94, 0.18, 2.35, 3.24, -0.35, -0.25};

    private final List<Part> parts;
    private final double[] beats;
    private final int[] bars;
    private final List<Note> out = new ArrayList<>();
    private Part bass;
    private int[] leader; // for every bar the part that has the tune, or -1

    private Parts(List<Part> parts, double[] beats, int[] bars) { this.parts = parts; this.beats = beats; this.bars = bars; }

    /** @param notes sorted, with beats; their `part` counts into parts, which are filled here */
    static List<Note> arrange(List<Note> notes, List<Part> parts, double[] beats, int[] bars) {
        List<Part> used = split(notes, parts);
        boolean piano = true;
        for (Part p : used) piano &= p.program < 8;
        if (used.size() < 2 || piano && used.size() < 4 || bars.length < 2) return notes;
        Parts a = new Parts(used, beats, bars);
        a.judge();
        a.follow();
        a.tune();
        if (a.out.size() < 8) return notes;
        a.low();
        a.fill();
        Collections.sort(a.out);
        return a.out;
    }

    static List<Part> split(List<Note> notes, List<Part> parts) {
        for (Part p : parts) p.notes.clear();
        for (Note n : notes) parts.get(n.part).notes.add(n);
        List<Part> used = new ArrayList<>();
        for (Part p : parts) if (p.notes.size() >= 4) { measure(p); used.add(p); }
        return used;
    }

    private static void measure(Part p) {
        p.top = new ArrayList<>();
        int single = 0;
        for (int i = 0, j; i < p.notes.size(); i = j) {
            Note top = p.notes.get(i);
            for (j = i + 1; j < p.notes.size() && p.notes.get(j).start - p.notes.get(i).start < CHORD; j++) if (p.notes.get(j).pitch > top.pitch) top = p.notes.get(j);
            if (j == i + 1) single++;
            p.top.add(top);
        }
        p.single = single / (double) p.top.size();
        int[] pitch = new int[p.top.size()];
        for (int i = 0; i < pitch.length; i++) pitch[i] = p.top.get(i).pitch;
        Arrays.sort(pitch);
        p.middle = pitch[pitch.length / 2];
        double from = -9;
        for (Note n : p.notes) { // time with something of it to hear, short rests included
            double till = Math.max(n.end, n.start + 0.5);
            if (till > from) { p.seconds += till - Math.max(from, n.start); from = till; }
        }
    }

    /** What tells a tune from the other parts, each about 0..1. */
    void facts(Part p) {
        double loudest = 0, loud = 0, length = 0;
        for (Part q : parts) { double l = 0; for (Note n : q.notes) l += n.loud / q.notes.size(); loudest = Math.max(loudest, l); if (q == p) loud = l; }
        for (Note n : p.notes) length += n.end - n.start;
        int same = 0, step = 0, seen = 0, often = 0;
        for (int i = 1; i < p.top.size(); i++) {
            int d = Math.abs(p.top.get(i).pitch - p.top.get(i - 1).pitch);
            if (d == 0) same++; else if (d <= 2) step++;
        }
        Map<String, Integer> alike = new HashMap<>();
        List<String> all = new ArrayList<>();
        for (int b = 0, i = 0; b < bars.length; b++) {
            double from = bars[b] - 0.1, till = b + 1 < bars.length ? bars[b + 1] - 0.1 : 1e9;
            StringBuilder s = new StringBuilder();
            while (i < p.top.size() && p.top.get(i).beat < from) i++;
            for (; i < p.top.size() && p.top.get(i).beat < till; i++) s.append(Math.round((p.top.get(i).beat - bars[b]) * 4)).append(':').append(p.top.get(i).pitch).append(' ');
            if (s.length() == 0) continue;
            seen++;
            all.add(s.toString());
            Integer k = alike.get(s.toString());
            alike.put(s.toString(), k == null ? 1 : k + 1);
        }
        for (String s : all) if (alike.get(s) >= 4) often++;
        double rate = p.top.size() / Math.max(1, p.seconds), n = Math.max(1, p.top.size() - 1);
        p.facts = new double[]{p.single, Math.min(1, length / Math.max(0.1, p.seconds) / 3), Math.min(2, Math.abs(p.middle - 69) / 12.0), loud / Math.max(1e-6, loudest),
                Math.min(2, Math.abs(Math.log(rate / 2.4))), same / n, step / n, seen / (double) bars.length, often / Math.max(1.0, seen), range(p)};
    }

    private static double range(Part p) {
        boolean[] on = new boolean[128];
        int k = 0;
        for (Note n : p.top) if (!on[n.pitch]) { on[n.pitch] = true; k++; }
        return Math.min(1, k / 16.0);
    }

    private void judge() {
        for (Part p : parts) {
            facts(p);
            p.lead = 0;
            for (int i = 0; i < WEIGHTS.length; i++) p.lead += WEIGHTS[i] * p.facts[i];
            String s = p.name.toLowerCase(java.util.Locale.ROOT);
            if (s.matches(".*(melod|vocal|vox|voice|sing|lyric|karaoke).*") && !s.matches(".*(back|harm|choir|bgv|2nd).*")) p.lead += 3;
            else if (s.matches(".*(lead|solo).*")) p.lead += 1;
            int k = p.program;
            if (k >= 32 && k < 40) p.lead -= 5;                                          // basses
            else if (k >= 48 && k < 52 || k >= 88 && k < 104 || k >= 112) p.lead -= 0.7;  // beds of strings and pads, effects
            else if (k >= 64 && k < 88 || k >= 52 && k < 55 || k == 40 || k == 56) p.lead += 0.5; // what usually stands in for a singer
            if (p.middle < 50) p.lead -= 2;
        }
        double best = 0;
        for (Part p : parts) {
            double w = (p.program >= 32 && p.program < 40 ? 100 : 0) + (p.middle < 48 ? 48 - p.middle : -100) + Math.min(20, p.notes.size() / 20.0);
            if (w > best) { best = w; bass = p; }
        }
    }

    /** Which part has the tune in every bar. It stays where it is unless it rests for longer or another is much more like one. */
    private void follow() {
        int n = bars.length, m = parts.size();
        double[][] heard = new double[m][n]; // share of the bar
        for (int p = 0; p < m; p++) for (Note x : parts.get(p).top) {
            int b = bar(x.beat);
            double long1 = (b + 1 < n ? bars[b + 1] : bars[b] + 4) - bars[b];
            heard[p][b] = Math.min(1, heard[p][b] + Math.max(0.5, Math.min(2, x.beatEnd - x.beat)) / long1);
        }
        double[] cost = new double[m];
        int[][] from = new int[n][m];
        for (int b = 0; b < n; b++) {
            int least = 0;
            for (int p = 1; p < m; p++) if (cost[p] < cost[least]) least = p;
            double[] next = new double[m];
            for (int p = 0; p < m; p++) {
                boolean stay = b == 0 || cost[p] <= cost[least] + 3;
                from[b][p] = stay ? p : least;
                next[p] = (stay ? cost[p] : cost[least] + 3) - (heard[p][b] == 0 ? -2.5 : parts.get(p).lead * Math.min(1, 0.5 + heard[p][b]) );
                if (parts.get(p) == bass) next[p] += 6;
            }
            cost = next;
        }
        int at = 0;
        for (int p = 1; p < m; p++) if (cost[p] < cost[at]) at = p;
        leader = new int[n];
        for (int b = n - 1; b >= 0; b--) { leader[b] = at; at = from[b][at]; }
    }

    private int bar(double beat) {
        int i = Arrays.binarySearch(bars, (int) Math.floor(beat + 0.1));
        return Math.max(0, i < 0 ? -i - 2 : i);
    }

    /** The leading part's top line, in a register where a piano sings. */
    private void tune() {
        for (int p = 0; p < parts.size(); p++) {
            Part part = parts.get(p);
            int up = part.middle < 60 ? 12 * ((71 - part.middle) / 12) : part.middle > 86 ? -12 : 0;
            Note last = null;
            for (Note n : part.top) {
                if (leader[bar(n.beat)] != p) continue;
                Note x = add(n, Math.max(48, Math.min(100, n.pitch + up)), Note.MELODY, 1);
                if (last != null && last.end > x.start) { last.end = x.start; last.beatEnd = x.beat; }
                last = x;
            }
        }
        Collections.sort(out);
    }

    private Note add(Note n, int pitch, int role, float loud) {
        Note x = new Note(n);
        x.pitch = pitch;
        x.role = role;
        x.loud = loud;
        out.add(x);
        return x;
    }

    /** The bass where the harmony moves and on strong beats, not in between: low piano strings ring on. */
    private void low() {
        if (bass == null) return;
        Note last = null;
        int was = -1;

        for (Note n : bass.notes) {
            int pitch = n.pitch;
            while (pitch < 33) pitch += 12;
            while (pitch > 52) pitch -= 12;
            if (last != null) {
                double gone = n.beat - last.beat, time = n.start - last.start;
                boolean strong = Math.abs(n.beat - Math.rint(n.beat)) < 0.12;
                if (time < 0.3 || gone < 0.45) continue;
                if (pitch % 12 == was ? !strong || gone < 1.9 : !strong && gone < 0.95) continue;
                if (last.end > n.start) { last.end = n.start; last.beatEnd = n.beat; }
            }
            last = add(n, pitch, Note.BASS, 0.5f);
            was = pitch % 12;
        }
    }

    /** Between the two: answers of other instruments while the tune rests, and the harmony, thin and below it. */
    private void fill() {
        List<Note> tune = new ArrayList<>(), rest = new ArrayList<>();
        for (Note n : out) if (n.role == Note.MELODY) tune.add(n);
        double[] lead = new double[parts.size()];
        double best = -1e9;
        for (int p = 0; p < lead.length; p++) { lead[p] = parts.get(p).lead; best = Math.max(best, lead[p]); }
        for (int p = 0; p < parts.size(); p++) if (parts.get(p) != bass) for (Note n : parts.get(p).notes) { n.part = p; rest.add(n); }
        Collections.sort(rest);
        int end = (int) Math.ceil(rest.isEmpty() ? 0 : rest.get(rest.size() - 1).beat) + 1, i = 0, t = 0, turn = 0;
        List<Note> sounding = new ArrayList<>();
        int[] before = {-1, -1};
        for (int half = -2; half < end * 2; half++) {
            double from = half / 2.0 - 0.13, till = from + 0.5;
            List<Note> now = new ArrayList<>();
            for (; i < rest.size() && rest.get(i).beat < till; i++) if (rest.get(i).beat >= from) now.add(rest.get(i));
            for (int k = sounding.size() - 1; k >= 0; k--) if (sounding.get(k).beatEnd < from + 0.2) sounding.remove(k);
            sounding.addAll(now);
            if (now.isEmpty()) continue;
            while (t < tune.size() && tune.get(t).beat < from) t++;
            // The closest tune note before, inside and after this half beat
            Note prev = t > 0 ? tune.get(t - 1) : null, here = t < tune.size() && tune.get(t).beat < till ? tune.get(t) : null;
            boolean sung = here != null || prev != null && (prev.beatEnd > from + 0.2 || from - prev.beat < 0.9);
            if (!sung && answer(now, half)) continue;
            int roof = 67;
            if (here != null) roof = Math.min(roof, here.pitch - 3);
            if (prev != null && sung) roof = Math.min(roof, prev.pitch - 3);
            roof = Math.max(roof, 59);
            double[] weight = new double[12];
            for (Note n : sounding) weight[n.pitch % 12] += n.loud * (n.beat >= from ? 1 : 0.4);
            if (here != null) weight[here.pitch % 12] = 0;
            else if (sung) weight[prev.pitch % 12] = 0;
            for (int near : new int[]{here != null ? here.pitch : sung ? prev.pitch : -1}) if (near >= 0) { weight[(near + 1) % 12] *= 0.2; weight[(near + 11) % 12] *= 0.2; }
            int one = most(weight), two;
            if (one < 0) continue;
            double first = weight[one];
            weight[one] = 0; weight[(one + 1) % 12] = 0; weight[(one + 11) % 12] = 0;
            two = most(weight);
            if (two >= 0 && weight[two] < first * 0.25) two = -1;
            int a = fold(one, roof), b = two < 0 ? -1 : fold(two, roof), lo = b < 0 ? a : Math.min(a, b), hi = b < 0 ? a : Math.max(a, b);
            Note when = now.get(0);
            for (Note n : now) if (n.loud > when.loud * 1.2) when = n;
            boolean beat = half % 2 == 0, moved = lo != before[0] || hi != before[1];
            // Both notes on a beat that brings a new harmony, otherwise one after the other
            if (beat && moved && hi != lo) { add(when, lo, Note.INNER, 0.45f); add(when, hi, Note.INNER, 0.45f); turn = 0; }
            else add(when, (turn++ & 1) == 0 ? hi : lo, Note.INNER, 0.4f);
            before[0] = lo; before[1] = hi;
        }
        for (Note n : out) if (n.role == Note.INNER) { n.beatEnd = Math.min(n.beatEnd, n.beat + 1.5); n.end = Math.min(n.end, n.start + 1); }
    }

    /** While the tune rests: the phrase of the part most like one, as it is. */
    private boolean answer(List<Note> now, int half) {
        Part p = null;
        for (Note n : now) { Part q = parts.get(n.part); if (q.single > 0.6 && q.middle >= 55 && (p == null || q.lead > p.lead)) p = q; }
        if (p == null || p.lead < 0) return false;
        double last = -9;
        for (Note n : now) if (parts.get(n.part) == p && n.start - last > 0.09) { add(n, n.pitch, Note.INNER, 0.6f); last = n.start; }
        return true;
    }

    private static int most(double[] w) {
        int k = -1;
        for (int i = 0; i < w.length; i++) if (w[i] > 1e-6 && (k < 0 || w[i] > w[k])) k = i;
        return k;
    }

    /** The highest key of this kind at or under the roof, never in the bass. */
    private static int fold(int kind, int roof) {
        int p = roof - ((roof - kind) % 12 + 12) % 12;
        return p < 50 ? p + 12 : p;
    }
}
