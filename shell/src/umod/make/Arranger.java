package umod.make;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Turns the notes heard in a recording into a playable, recognisable piano arrangement.
 * Adapts loudness thresholds to each recording's own distribution. Clean/piano/solo recordings keep their notes with
 * clear artefacts removed. Full mixes keep every reliably heard melody and bass note intact, strip ghosts/clashes and
 * non-chord inner clutter, cap dense inner chatter, and ground sparse beats with confident, phase-aligned piano chords.
 */
final class Arranger {
    /** Chords as pitch classes above the root, the third (or what replaces it) second. The cost keeps rare ones from explaining noise. */
    private static final int[][] SHAPES = {{0, 4, 7}, {0, 3, 7}, {0, 4, 7, 10}, {0, 4, 7, 11}, {0, 3, 7, 10}, {0, 3, 6}, {0, 3, 6, 10}, {0, 3, 6, 9}, {0, 4, 8}, {0, 5, 7}, {0, 2, 7}, {0, 7}};
    private static final double[] RARE = {0, 0, 0.07, 0.07, 0.05, 0.12, 0.12, 0.14, 0.16, 0.1, 0.14, 0.12};
    private static final int CHORDS = SHAPES.length * 12;
    private static final int[] MAJOR = {0, 2, 4, 5, 7, 9, 11}, MINOR = {0, 2, 3, 5, 7, 8, 10, 11};
    /** What a chord change costs on a bar line, in its middle and elsewhere: more is steadier harmony, less follows quick changes. */
    private static final double BAR = 0.25, HALF = 0.4, OFF = 0.9;
    /** Cost of a chord tone outside the key, of a missing chord tone; worth of the bass playing the root. */
    private static final double FOREIGN = 0.06, MISSING = 0.2, ROOT = 0.6;
    private static final int CLEAN_CHORD = 6, MIX_CHORD = 6;

    private final double[] beats;
    private final float[] audio;
    private final int count;
    private final List<Note> orig;
    private List<Note> notes;
    private boolean heardRoles, isClean, monophonic;
    /** Held-note outer-voice flags computed over the current `notes` list (sorted by start). */
    private boolean[] skyTop, skyLow;
    /** Clip-level loudness percentiles so filtering adapts to any Listen/Voices loudness scale. */
    private float p25Loud, medLoud, p75Loud;
    /** Per beat: place in the bar, chord (shape * 12 + root), key (12 and up are minor), lines per beat the notes are played on. */
    private int[] place, chord, key, grid;
    /** Per beat: pitch-class weights (smoothed across repeats, and raw pre-repeat) and bass weights. */
    private double[][] all, low, rawAll, rawLow;
    /** Per beat: share of raw heard weight explained by chord[b], and fit margin over the next distinct root/third. */
    private double[] rawSum, rawIn, margin;
    /** Per sub-beat (count * part): chord aligned to where the recording actually switches harmony. */
    private int[] subChord;
    private int metre = 4;
    /** First beat of every bar and the end; how full each bar is to be played, 0 to 3. */
    private int[] bars, level;
    /** Groups of alike bars from repeat(), used to keep repeated bars arranged consistently. */
    private int[] barGroup;

    static List<Note> arrange(List<Note> notes, double[] beats) {
        return arrange(notes, beats, null);
    }

    static List<Note> arrange(List<Note> notes, double[] beats, float[] audio) {
        return notes.size() < 8 || beats.length < 8 ? notes : new Arranger(notes, beats, audio).run();
    }

    private Arranger(List<Note> notes, double[] beats, float[] audio) { this.orig = notes; this.notes = notes; this.beats = beats; this.audio = audio; count = beats.length; }

    private List<Note> run() {
        loudStats();
        isClean = clean();
        markBass();
        harmony();
        roles();
        if (isClean) {
            List<Note> out = close();
            if (out.isEmpty()) return orig;
            Collections.sort(out);
            return out;
        }
        grid();
        levels();
        List<Note> out = cover();
        if (out.isEmpty()) return orig;
        for (Note n : out) { n.start = Charter.at(beats, n.beat); n.end = Math.max(n.start + 0.05, Charter.at(beats, n.beatEnd)); }
        Collections.sort(out);
        return out;
    }

    /** Computes the clip's own loudness quartiles so thresholds work across different Listen/Voices calibrations. */
    private void loudStats() {
        float[] l = new float[notes.size()];
        for (int i = 0; i < l.length; i++) l[i] = notes.get(i).loud;
        Arrays.sort(l);
        p25Loud = l[l.length / 4];
        medLoud = l[l.length / 2];
        p75Loud = l[(l.length * 3) / 4];
    }

    // ---- What was heard

    /** Tags obvious bass notes before harmony() so chord root estimation gets bass evidence. Skipped on monophonic solo lines. */
    private void markBass() {
        if (monophonic) return;
        boolean hasBass = false, hasBassHint = false;
        for (Note n : notes) {
            if (n.role == Note.BASS) hasBass = true;
            if (n.bass > 0) hasBassHint = true;
        }
        if (hasBass) return;
        for (int i = 0; i < notes.size(); i++) {
            Note n = notes.get(i);
            if (n.role != Note.UNKNOWN) continue;
            if (hasBassHint && n.bass >= 0.45f && n.pitch < 60) { n.role = Note.BASS; continue; }
            boolean lowest = n.pitch < 55;
            for (int j = Math.max(0, i - 6); lowest && j < Math.min(notes.size(), i + 7); j++)
                if (Math.abs(notes.get(j).start - n.start) < 0.06 && notes.get(j).pitch < n.pitch) lowest = false;
            if (lowest) n.role = Note.BASS;
        }
    }

    /** Keeps any roles already set by Voices; fills in MELODY and INNER for remaining UNKNOWN notes. */
    private void roles() {
        boolean hasMel = false, hasLeadHint = false;
        for (Note n : notes) {
            if (n.role == Note.MELODY) hasMel = true;
            if (n.lead > 0) hasLeadHint = true;
        }
        heardRoles = hasMel;
        if (!hasMel) {
            if (monophonic) {
                for (Note n : notes) n.role = Note.MELODY;
            } else if (isClean) {
                for (int i = 0; i < notes.size(); i++) {
                    Note n = notes.get(i);
                    if (n.role == Note.BASS || n.pitch < 52) continue;
                    boolean top = true;
                    for (int j = i - 1; top && j >= 0 && n.start - notes.get(j).start < 1.2; j--) {
                        Note o = notes.get(j);
                        if (o.pitch > n.pitch && o.loud > n.loud * 0.65 && (n.start - o.start < 0.035 || o.end > n.start + 0.05 && o.pitch - n.pitch > 6)) top = false;
                    }
                    for (int j = i + 1; top && j < notes.size() && notes.get(j).start - n.start < 0.035; j++)
                        if (notes.get(j).pitch > n.pitch && notes.get(j).loud > n.loud * 0.65) top = false;
                    if (top) n.role = Note.MELODY;
                }
            } else {
                for (Note n : leadMix(notes, hasLeadHint)) if (n.role != Note.BASS) n.role = Note.MELODY;
            }
        }
        for (Note n : notes) if (n.role == Note.UNKNOWN) n.role = Note.INNER;
    }

    /** Lead line for band/vocal mixes: covers male & female vocal range (MIDI 52..86), stays connected, avoids short off-key glitches. */
    private List<Note> leadMix(List<Note> in, boolean useHint) {
        int n = in.size();
        double[] best = new double[n];
        int[] back = new int[n];
        int end = -1;
        for (int i = 0; i < n; i++) {
            Note a = in.get(i);
            back[i] = -1;
            double reg = a.pitch < 54 ? Math.exp(-Math.pow((54 - a.pitch) / 6.5, 2))
                : a.pitch > 84 ? Math.exp(-Math.pow((a.pitch - 84) / 14.0, 2)) : 1.0;
            double dur = Math.max(0.05, a.end - a.start);
            double own = (a.loud / Math.max(0.2, medLoud)) * 0.55 * Math.pow(Math.min(1.2, dur), 0.34) * reg;
            if (useHint) own *= (0.3 + 1.4 * a.lead) * (1.0 - 0.5 * a.bass);
            if (chord != null && key != null && dur < 0.15) {
                int b = beat(a.beat + 0.05);
                if (!fits(a.pitch, b) && !scale(key[b], a.pitch % 12)) own *= 0.45;
            }
            boolean hasHigher = false, isTop = a.pitch >= 57;
            for (int j = Math.max(0, i - 8); j < Math.min(n, i + 9); j++) {
                if (j == i) continue;
                Note b = in.get(j);
                if (Math.abs(b.start - a.start) < 0.045 && b.pitch > a.pitch) {
                    if (b.loud > a.loud * 0.85 && b.pitch - a.pitch <= 15) hasHigher = true;
                    if (b.loud > a.loud * 0.72) isTop = false;
                }
            }
            if (hasHigher) own *= a.pitch < 55 ? 0.55 : 0.72;
            else if (isTop && a.loud >= medLoud * 0.85) own *= 1.15;
            double bestPrev = 0;
            for (int j = i - 1; j >= 0 && j > i - 50; j--) {
                Note p = in.get(j);
                double gap = a.start - p.start;
                if (gap < 0.05) continue;
                if (gap > 4.0) break;
                int dp = Math.abs(a.pitch - p.pitch);
                double leap = gap > 1.5 ? 0.005 * dp
                    : (dp <= 7 ? 0.015 * dp : 0.105 + 0.030 * (dp - 7)) * Math.min(1.2, 0.45 / Math.max(0.08, gap));
                double overlap = p.end - a.start > 0.25 && gap < 0.2 ? 0.06 : 0;
                double v = best[j] - leap - overlap;
                if (v > bestPrev) { bestPrev = v; back[i] = j; }
            }
            best[i] = bestPrev + own - 0.12;
            if (end < 0 || best[i] > best[end]) end = i;
        }
        List<Note> out = new ArrayList<>();
        for (int i = end; i >= 0; i = back[i]) if (in.get(i).loud >= medLoud * 0.55f) out.add(in.get(i));
        Collections.reverse(out);
        return out;
    }

    /** Computes held-note top and bottom skylines over `notes` (which is sorted by start). */
    private void skylines() {
        int n = notes.size();
        skyTop = new boolean[n];
        skyLow = new boolean[n];
        for (int i = 0; i < n; i++) {
            Note a = notes.get(i);
            boolean hi = true, lo = true;
            for (int j = i - 1; j >= 0 && a.start - notes.get(j).start < 4.0; j--) {
                Note o = notes.get(j);
                if (o.end > a.start + 0.05 || a.start - o.start < 0.03) {
                    if (o.pitch > a.pitch) hi = false;
                    if (o.pitch < a.pitch) lo = false;
                    if (!hi && !lo) break;
                }
            }
            for (int j = i + 1; (hi || lo) && j < n && notes.get(j).start - a.start <= 0.03; j++) {
                Note o = notes.get(j);
                if (o.pitch > a.pitch) hi = false;
                if (o.pitch < a.pitch) lo = false;
            }
            skyTop[i] = hi;
            skyLow[i] = lo;
        }
    }

    /** True if note i carries lead, bass, or a true held-note outer voice and must not be pruned by inner-voice cleanup. */
    private boolean protectedVoice(int i) {
        Note n = notes.get(i);
        return n.role == Note.MELODY || n.role == Note.BASS || n.lead >= 0.35f || n.bass >= 0.35f
            || skyTop != null && i < skyTop.length && (skyTop[i] || skyLow[i]);
    }

    /** True if note i belongs to a moving stepwise upper-register line (protects middle-register synth/instrumental leads under a high pad). */
    private boolean stepwiseUpper(int i) {
        Note n = notes.get(i);
        if (n.pitch < 68 || n.loud < medLoud * 0.96f) return false;
        for (int j = i - 1; j >= 0 && n.start - notes.get(j).start < 0.34; j--) {
            Note o = notes.get(j);
            int dp = Math.abs(o.pitch - n.pitch);
            if (n.start - o.start >= 0.045 && dp >= 1 && dp <= 4 && o.loud >= medLoud * 0.94f) return true;
        }
        for (int j = i + 1; j < notes.size() && notes.get(j).start - n.start < 0.34; j++) {
            Note o = notes.get(j);
            int dp = Math.abs(o.pitch - n.pitch);
            if (o.start - n.start >= 0.045 && dp >= 1 && dp <= 4 && o.loud >= medLoud * 0.94f) return true;
        }
        return false;
    }

    /** Drops ringing re-strikes and faint upper overtones on unprotected INNER notes; never touches outer, lead, or bass voices. */
    private void ghosts() {
        skylines();
        List<Note> out = new ArrayList<>();
        for (int i = 0; i < notes.size(); i++) {
            Note n = notes.get(i);
            boolean ghost = false;
            if (n.role == Note.INNER && !protectedVoice(i)) {
                boolean core = fitsTriad(n.pitch, chord[beat(n.beat + 0.05)]);
                for (int j = i - 1; !ghost && j >= 0 && n.start - notes.get(j).start < 1.2; j--) {
                    Note o = notes.get(j);
                    if (o.pitch == n.pitch && n.start - o.end < 0.08) {
                        ghost = n.loud < o.loud * (core ? 0.68f : 0.80f);
                    }
                }
                for (int j = i - 1; !ghost && j >= 0 && n.start - notes.get(j).start < 0.045; j--) ghost = overtone(n, notes.get(j), core);
                for (int j = i + 1; !ghost && j < notes.size() && notes.get(j).start - n.start < 0.045; j++) ghost = overtone(n, notes.get(j), core);
            }
            if (!ghost) out.add(n);
        }
        notes = out;
    }

    private boolean overtone(Note n, Note of, boolean core) {
        int d = n.pitch - of.pitch;
        if (d == 12) return !core && n.loud < of.loud * 0.72f && n.loud < medLoud;
        return (d == 19 || d == 24 || d == 28 || d == 31) && n.loud < of.loud * (core ? 0.70f : 0.84f) && n.loud < medLoud * 1.05f;
    }

    // ---- Bars, chords, key

    private void harmony() {
        all = new double[count][12];
        low = new double[count][12];
        for (Note n : notes) {
            double len = n.beatEnd - n.beat, w = n.loud * n.loud * (n.role == Note.MELODY ? 0.6 : 1) * Math.min(1, 0.3 + len);
            int pc = n.pitch % 12;
            for (int b = Math.max(0, (int) (n.beat + 0.1)); b < count && b < n.beatEnd; b++) {
                double over = Math.min(b + 1, n.beatEnd) - Math.max(b, n.beat), age = Math.max(0, b - n.beat);
                if (over <= 0.05) continue;
                double v = w * Math.min(1, over + 0.3) * Math.exp(-age / 4);
                all[b][pc] += v;
                if (n.role == Note.BASS) low[b][pc] += v * (age == 0 && n.beat - b < 0.3 ? 1.5 : 1);
                else if (n.role != Note.MELODY && (n.pitch < 55 || n.bass >= 0.35f)) low[b][pc] += v * 0.55;
            }
        }
        rawAll = new double[count][];
        rawLow = new double[count][];
        for (int b = 0; b < count; b++) { rawAll[b] = all[b].clone(); rawLow[b] = low[b].clone(); }
        place = new int[count];
        key = new int[count];
        Arrays.fill(key, -1);
        chord = chords(false);
        measure();
        repeat();
        keys();
        chord = chords(true);
    }

    /** The likeliest chord of every beat, changing where changes are cheap; computes confidence on the final pass. */
    private int[] chords(boolean scoreConf) {
        double[][] fit = new double[count][CHORDS];
        for (int b = 0; b < count; b++) {
            double sum = 0.3, bass = 0.1; // the constants keep a nearly silent beat from deciding anything
            for (int i = 0; i < 12; i++) { sum += all[b][i]; bass += low[b][i]; }
            for (int c = 0; c < CHORDS; c++) {
                int[] shape = SHAPES[c / 12];
                double in = 0, miss = 0, foreign = 0;
                for (int s : shape) {
                    int pc = (s + c) % 12;
                    double v = all[b][pc] / sum;
                    in += v;
                    miss += Math.max(0, 1 - v / 0.12);
                    if (key[b] >= 0 && !scale(key[b], pc)) foreign++;
                }
                double heard = 1 - 0.3 / sum, lowest = low[b][c % 12] + 0.3 * low[b][(c + 7) % 12] + 0.4 * low[b][(c + shape[1]) % 12];
                fit[b][c] = 2 * in - heard - heard * (MISSING * miss + RARE[c / 12]) - FOREIGN * foreign + ROOT * lowest / bass;
            }
        }
        double[] change = new double[count];
        double beatSec = (beats[count - 1] - beats[0]) / Math.max(1, count - 1);
        double offCost = beatSec > 0.72 ? HALF : OFF;
        for (int b = 0; b < count; b++) change[b] = key[b] < 0 ? (BAR + HALF) / 2 : place[b] == 0 ? BAR : metre == 4 && place[b] == 2 ? HALF : offCost;
        int[] out = path(fit, change);
        if (scoreConf) {
            rawSum = new double[count];
            rawIn = new double[count];
            margin = new double[count];
            for (int b = 0; b < count; b++) {
                double rs = 0, ri = 0;
                for (int i = 0; i < 12; i++) rs += rawAll[b][i];
                rawSum[b] = rs;
                int c = out[b], r = c % 12, th = (r + SHAPES[c / 12][1]) % 12;
                for (int s : SHAPES[c / 12]) ri += rawAll[b][(s + r) % 12];
                rawIn[b] = rs > 1e-6 ? ri / rs : 0;
                double second = -1e9;
                for (int k = 0; k < CHORDS; k++) {
                    if (k % 12 == r && (k % 12 + SHAPES[k / 12][1]) % 12 == th) continue;
                    if (fit[b][k] > second) second = fit[b][k];
                }
                margin[b] = fit[b][c] - second;
            }
        }
        return out;
    }

    /** Aligns chord changes to where the accompaniment actually switches harmony: song-wide phase offset first, then clear local shifts. */
    private void alignChords() {
        int slots = count * part;
        subChord = new int[slots];
        for (int b = 0; b < count; b++) Arrays.fill(subChord, b * part, (b + 1) * part, chord[b]);
        double[][] slotW = new double[slots][12];
        for (Note n : notes) {
            if (n.role == Note.MELODY) continue;
            double w = n.loud * n.loud * (n.role == Note.BASS ? 1.5 : 1.0);
            int pc = n.pitch % 12;
            int s0 = Math.max(0, (int) Math.floor(n.beat * part + 0.15));
            int s1 = Math.min(slots, (int) Math.ceil(n.beatEnd * part));
            for (int s = s0; s < s1; s++) {
                double age = (s - s0) / (double) part;
                slotW[s][pc] += w * Math.exp(-age * 0.8);
            }
        }
        int halfP = part / 2, hiOff = (part * 3) / 4;
        int phaseOff = 0;
        double bestGlobal = 0;
        for (int off = -halfP; off <= hiOff; off++) {
            if (off == 0) continue;
            double gain = 0, shiftedW = 0;
            for (int b = 1; b < count; b++) {
                if (chord[b] == chord[b - 1]) continue;
                int prev = chord[b - 1], next = chord[b], base = b * part;
                int a = Math.max(0, Math.min(base, base + off)), z = Math.min(slots, Math.max(base, base + off));
                for (int s = a; s < z; s++) {
                    for (int pc = 0; pc < 12; pc++) {
                        double w = slotW[s][pc];
                        if (w == 0) continue;
                        shiftedW += w;
                        boolean inPrev = fitsChord(pc, prev), inNext = fitsChord(pc, next);
                        if (inPrev != inNext) gain += (off > 0 ? (inPrev ? w : -w) : (inNext ? w : -w));
                    }
                }
            }
            if (shiftedW > 0.5 && gain > 0.16 * shiftedW && gain > bestGlobal) { bestGlobal = gain; phaseOff = off; }
        }
        for (int b = 1; b < count; b++) {
            if (chord[b] == chord[b - 1]) continue;
            int prev = chord[b - 1], next = chord[b], base = b * part;
            int lo = Math.max(0, base - halfP), hi = Math.min(slots - 1, base + hiOff);
            double totalW = 0;
            for (int s = lo; s < hi; s++) for (int pc = 0; pc < 12; pc++) totalW += slotW[s][pc];
            int defK = Math.max(lo, Math.min(hi, base + phaseOff));
            int bestK = defK;
            if (totalW >= 0.25) {
                double defScore = -1e9, bestScore = -1e9;
                for (int k = lo; k <= hi; k++) {
                    double sc = 0;
                    for (int s = lo; s < hi; s++) {
                        int target = s < k ? prev : next;
                        for (int pc = 0; pc < 12; pc++) if (slotW[s][pc] > 0) sc += (fitsChord(pc, target) ? 1.0 : -0.9) * slotW[s][pc];
                    }
                    if (k == defK) defScore = sc;
                    if (sc > bestScore) { bestScore = sc; bestK = k; }
                }
                if (bestScore <= defScore + 0.20 * totalW) bestK = defK;
            }
            if (bestK < base) Arrays.fill(subChord, bestK, base, next);
            else if (bestK > base) Arrays.fill(subChord, base, bestK, prev);
        }
    }

    /** Active chord at beat position x (sub-beat aligned when available). */
    private int chordAt(double x) {
        if (subChord != null && part > 0) {
            int s = Math.max(0, Math.min(subChord.length - 1, (int) Math.floor(x * part + 1e-6)));
            return subChord[s];
        }
        return chord[beat(x)];
    }

    /** Share of heard note weight in a tight window around x explained by chord c. */
    private double localFit(double x, int c) {
        double sum = 0, in = 0;
        for (Note n : notes) {
            if (n.beatEnd < x - 0.05 || n.beat > x + 0.35) continue;
            double over = Math.min(x + 0.35, n.beatEnd) - Math.max(x - 0.05, n.beat);
            if (over <= 0.02) continue;
            double w = n.loud * n.loud * over * (n.role == Note.BASS ? 1.4 : n.role == Note.MELODY ? 0.45 : 1.0);
            sum += w;
            if (fitsChord(n.pitch, c)) in += w;
        }
        return sum < 0.04 ? 0.5 : in / sum;
    }

    /** The best path through states when any switch at step i costs change[i]. */
    private static int[] path(double[][] fit, double[] change) {
        int n = fit.length, m = fit[0].length;
        int[][] back = new int[n][m];
        double[] best = fit[0].clone();
        for (int i = 1; i < n; i++) {
            int top = 0;
            for (int s = 1; s < m; s++) if (best[s] > best[top]) top = s;
            double from = best[top] - change[i];
            for (int s = 0; s < m; s++) {
                back[i][s] = best[s] >= from ? s : top;
                best[s] = Math.max(best[s], from) + fit[i][s];
            }
        }
        int[] out = new int[n];
        for (int s = 1; s < m; s++) if (best[s] > best[out[n - 1]]) out[n - 1] = s;
        for (int i = n - 1; i > 0; i--) out[i - 1] = back[i][out[i]];
        return out;
    }

    /** Finds the bar lines: where chords change and the bass and most else come in. Three or four beats, whichever stands out more. */
    private void measure() {
        double[] accent = new double[count];
        double mean = 0;
        for (Note n : notes) {
            int b = (int) Math.rint(n.beat);
            if (b >= 0 && b < count && Math.abs(n.beat - b) < 0.17) accent[b] += n.loud * (n.role == Note.BASS ? 1.2 : 0.3) * Math.min(1, n.beatEnd - n.beat);
        }
        for (double v : accent) mean += v / count;
        for (int b = 0; b < count; b++) accent[b] = Math.min(2.5, accent[b] / Math.max(1e-6, mean)) * 0.35 + (b > 0 && chord[b] != chord[b - 1] ? 1.5 : 0);
        double most = -1e9;
        for (int m = 3; m <= 4; m++) {
            double all = 0;
            for (double v : accent) all += v / m;
            double[] best = new double[m];
            int[][] back = new int[count][m];
            for (int b = 0; b < count; b++) {
                double[] next = new double[m];
                int top = 0;
                for (int s = 1; s < m; s++) if (best[s] > best[top]) top = s;
                for (int s = 0; s < m; s++) {
                    int p = (s + m - 1) % m;
                    boolean on = best[p] >= best[top] - 6; // a beat too many or too few costs as much as four missed changes
                    back[b][s] = on ? p : top;
                    next[s] = (on ? best[p] : best[top] - 6) + (s == 0 ? accent[b] : m == 4 && s == 2 ? accent[b] * 0.3 : 0);
                }
                best = next;
            }
            int at = 0;
            for (int s = 1; s < m; s++) if (best[s] > best[at]) at = s;
            double score = best[at] / (m == 4 ? all * 1.3 : all * 1.08); // over an even spread; most music has four
            if (score <= most) continue;
            most = score;
            metre = m;
            for (int b = count - 1; b >= 0; b--) { place[b] = at; at = back[b][at]; }
        }
        List<Integer> l = new ArrayList<>();
        l.add(0);
        for (int b = 1; b < count; b++) if (place[b] == 0) l.add(b);
        l.add(count);
        bars = new int[l.size()];
        for (int i = 0; i < bars.length; i++) bars[i] = l.get(i);
    }

    /** Bars that sound the same within their surroundings share what was heard in them, so that one hearing corrects another. */
    private void repeat() {
        int n = bars.length - 1;
        barGroup = new int[n];
        for (int i = 0; i < n; i++) barGroup[i] = i;
        double[][] v = new double[n][metre * 24];
        for (int i = 0; i < n; i++) {
            double s = 1e-6;
            for (int b = bars[i]; b < Math.min(bars[i + 1], bars[i] + metre); b++) for (int p = 0; p < 12; p++) {
                v[i][(b - bars[i]) * 24 + p] = all[b][p];
                v[i][(b - bars[i]) * 24 + 12 + p] = low[b][p];
            }
            for (double x : v[i]) s += x * x;
            for (int k = 0; k < v[i].length; k++) v[i][k] /= Math.sqrt(s);
        }
        double[][] sum = new double[count][], bass = new double[count][];
        for (int b = 0; b < count; b++) { sum[b] = all[b].clone(); bass[b] = low[b].clone(); }
        for (int i = 0; i < n; i++) {
            List<Integer> like = new ArrayList<>();
            for (int j = 0; j < n; j++) {
                if (j == i || bars[j + 1] - bars[j] != bars[i + 1] - bars[i]) continue;
                double near = 0, w = 0;
                for (int k = -1; k <= 1; k++) {
                    if (i + k < 0 || j + k < 0 || i + k >= n || j + k >= n) continue;
                    double dot = 0;
                    for (int x = 0; x < v[i].length; x++) dot += v[i + k][x] * v[j + k][x];
                    near += dot * (k == 0 ? 2 : 1);
                    w += k == 0 ? 2 : 1;
                }
                if (near / w > 0.8) {
                    like.add(j);
                    if (j < i && barGroup[i] == i) barGroup[i] = barGroup[j];
                }
            }
            for (int j : like) for (int b = 0; b < bars[i + 1] - bars[i]; b++) for (int p = 0; p < 12; p++) {
                sum[bars[i] + b][p] += all[bars[j] + b][p] / like.size();
                bass[bars[i] + b][p] += low[bars[j] + b][p] / like.size();
            }
        }
        all = sum;
        low = bass;
    }

    private static boolean scale(int key, int pc) {
        for (int s : key < 12 ? MAJOR : MINOR) if ((s + key) % 12 == pc) return true;
        return false;
    }

    private void keys() {
        double[][] fit = new double[count][24];
        for (int b = 0; b < count; b++) {
            double sum = 0.3;
            for (double x : all[b]) sum += x;
            for (int k = 0; k < 24; k++) {
                int[] s = k < 12 ? MAJOR : MINOR;
                for (int i = 0; i < s.length; i++) fit[b][k] += all[b][(s[i] + k) % 12] / sum * (i == 0 ? 1.3 : i == 4 ? 1.15 : i == 2 ? 1.1 : k >= 12 && i > 5 ? 0.75 : 1);
            }
        }
        double[] change = new double[count];
        Arrays.fill(change, 2.5); // about four bars of clearly better fit
        key = path(fit, change);
    }

    private int beat(double x) { return (int) Math.max(0, Math.min(count - 1, Math.floor(x + 1e-6))); }

    private boolean fits(int pitch, int b) { return fitsChord(pitch, chord[b]); }

    private static boolean fitsChord(int pitch, int c) {
        for (int s : SHAPES[c / 12]) if ((s + c) % 12 == pitch % 12) return true;
        return false;
    }

    /** Triad core of chord c (root, 3rd/sus, 5th): used when thinning dense inner clutter to core harmony. */
    private static boolean fitsTriad(int pitch, int c) {
        int[] s = SHAPES[c / 12];
        int lim = Math.min(3, s.length);
        for (int i = 0; i < lim; i++) if ((s[i] + c) % 12 == pitch % 12) return true;
        return false;
    }

    // ---- Rhythm

    /** Chooses for every beat how it is divided, from what falls on the lines; neighbours tend to agree. */
    private void grid() {
        int[] ways = {4, 3, 8, 6, 2};
        double[] cost = {0, 0.03, 0.12, 0.12, 0.05};
        double[][] fit = new double[count][ways.length];
        double[] weight = new double[count];
        for (Note n : notes) if (n.loud > 0) weight[beat(n.beat)] += n.loud;
        for (Note n : notes) {
            int b = beat(n.beat);
            if (n.loud <= 0 || weight[b] <= 0) continue;
            for (int w = 0; w < ways.length; w++) {
                double off = Math.abs(n.beat * ways[w] - Math.rint(n.beat * ways[w])) / ways[w];
                fit[b][w] -= n.loud / weight[b] * Math.min(1, off / 0.125) * Math.min(1, weight[b]);
            }
        }
        double[] change = new double[count];
        Arrays.fill(change, 0.5);
        for (int b = 0; b < count; b++) {
            double beat = beats[Math.min(count - 1, b + 1)] - beats[Math.min(count - 2, b)];
            for (int w = 0; w < ways.length; w++) fit[b][w] -= cost[w] + (beat / ways[w] < 0.075 ? 1 : 0);
        }
        grid = path(fit, change);
        for (int b = 0; b < count; b++) grid[b] = ways[grid[b]];
    }

    // ---- How full

    private void levels() {
        int n = bars.length - 1;
        double[] e = new double[n];
        if (audio != null && audio.length > 0) {
            for (int i = 0; i < n; i++) {
                int from = (int) Math.max(0, beats[bars[i]] * Listen.RATE), to = (int) Math.min(audio.length, Charter.at(beats, bars[i + 1]) * Listen.RATE);
                double s = 1e-7;
                for (int k = from; k < to; k++) s += audio[k] * audio[k] / Math.max(1, to - from);
                e[i] = 10 * Math.log10(s);
            }
        } else {
            for (int i = 0; i < n; i++) {
                double s = 1e-5;
                for (Note x : notes) if (x.beat >= bars[i] && x.beat < bars[i + 1]) s += x.loud * x.loud * Math.min(2, x.beatEnd - x.beat);
                e[i] = 10 * Math.log10(s / Math.max(1, bars[i + 1] - bars[i]));
            }
        }
        double[] smooth = new double[n];
        for (int i = 0; i < n; i++) { // the median of five bars keeps the edges of sections sharp
            double[] w = Arrays.copyOfRange(e, Math.max(0, i - 2), Math.min(n, i + 3));
            Arrays.sort(w);
            smooth[i] = w[w.length / 2];
        }
        double[] order = smooth.clone();
        Arrays.sort(order);
        double top = order[(int) (n * 0.9)], span = Math.max(3, top - order[(int) (n * 0.15)]);
        level = new int[n];
        for (int i = 0; i < n; i++) { double d = (top - smooth[i]) / Math.min(12, span); level[i] = d < 0.3 ? 3 : d < 0.65 ? 2 : d < 1.4 ? 1 : 0; }
        if (barGroup != null) {
            int[] gSum = new int[n], gCnt = new int[n];
            for (int i = 0; i < n; i++) { gSum[barGroup[i]] += level[i]; gCnt[barGroup[i]]++; }
            for (int i = 0; i < n; i++) if (gCnt[barGroup[i]] > 1) level[i] = (int) Math.round(gSum[barGroup[i]] / (double) gCnt[barGroup[i]]);
        }
    }

    /**
     * Whether the recording is clean (solo piano, organ, acoustic solo/trio, or solo voice) rather than a drum/band mix.
     * Measured by high-frequency burst flux in 10 ms frames: solo piano and clean acoustic sources stay below 0.0065,
     * pop/rock/EDM mixes are 0.008 and up. Also treats nearly monophonic solo sources and rubato solo piano (when audio
     * is absent) as clean so no beat-grid chords are invented over them.
     */
    private boolean clean() {
        int overlap = 0;
        for (int i = 0; i < notes.size(); i++) {
            Note n = notes.get(i);
            for (int j = i + 1; j < notes.size() && notes.get(j).start < n.end - 0.05; j++) {
                if (Math.abs(notes.get(j).pitch - n.pitch) > 2) { overlap++; break; }
            }
        }
        monophonic = overlap < notes.size() * 0.18;
        if (monophonic) return true;
        if (audio != null && audio.length >= 440) {
            double bursts = 0, whole = 1e-9, last = 1e9;
            for (int k = 2; k + 220 <= audio.length; k += 220) {
                double high = 0;
                for (int i = k; i < k + 220; i++) {
                    double d = audio[i] - 2 * audio[i - 1] + audio[i - 2];
                    high += d * d;
                    whole += audio[i] * audio[i];
                }
                bursts += Math.max(0, high - last);
                last = high;
            }
            return bursts / whole < 0.0065;
        }
        return Math.min(Charter.miss(notes, 4), Charter.miss(notes, 3)) > 0.36;
    }

    // ---- A clean recording: keeps outer/lead/bass voices intact, removes clear faint artefacts and clashes only

    private List<Note> close() {
        skylines();
        List<Note> out = new ArrayList<>();
        for (int i = 0; i < notes.size(); i++) {
            Note n = new Note(notes.get(i));
            if (!protectedVoice(i)) {
                boolean ring = false;
                for (int j = i - 1; !ring && j >= 0 && n.start - notes.get(j).start < 1.2; j--) {
                    Note o = notes.get(j);
                    ring = o.pitch == n.pitch && n.loud < o.loud * 0.72f && n.start - o.end < 0.07;
                }
                if (ring) continue;
                int b = beat(n.beat + 0.08), bEnd = beat(n.beatEnd - 0.08);
                boolean odd = !fits(n.pitch, b) && !fits(n.pitch, bEnd);
                double dur = n.end - n.start;
                if (odd) {
                    boolean hasSim = false, clash = false;
                    for (int j = Math.max(0, i - 6); j < Math.min(notes.size(), i + 7); j++) {
                        Note o = notes.get(j);
                        if (j != i && Math.abs(o.start - n.start) < 0.045) {
                            hasSim = true;
                            if (Math.abs(o.pitch - n.pitch) == 1 && (o.role == Note.MELODY || o.role == Note.BASS || fits(o.pitch, b) || o.loud > n.loud * 1.08f)) clash = true;
                        }
                    }
                    if (clash) continue;
                    boolean inKey = scale(key[b], n.pitch % 12);
                    double pcShare = rawSum[b] > 1e-6 ? rawAll[b][n.pitch % 12] / rawSum[b] : 0;
                    // On clean recordings, only drop clearly spurious quiet/short out-of-chord inner artefacts
                    if (!inKey && rawIn[b] >= 0.72 && pcShare < 0.14 && dur < 0.16 && n.loud < medLoud) continue;
                    if (inKey && rawIn[b] >= 0.76 && pcShare < 0.10 && hasSim && dur < 0.14 && n.loud < p25Loud) continue;
                }
            }
            out.add(n);
        }
        if (monophonic) dropScoops(out);
        return few(out, CLEAN_CHORD);
    }

    /** Drops tiny out-of-key vocal-scoop/vibrato glitches right beside a longer in-key semitone neighbour. */
    private void dropScoops(List<Note> list) {
        for (int i = 0; i < list.size(); i++) {
            Note a = list.get(i);
            int b = beat(a.beat + 0.05);
            if (a.end - a.start >= 0.10 || a.loud >= medLoud * 0.95f || fits(a.pitch, b) || scale(key[b], a.pitch % 12)) continue;
            boolean scoop = false;
            if (i + 1 < list.size()) {
                Note nxt = list.get(i + 1);
                if (nxt.start - a.end < 0.045 && Math.abs(nxt.pitch - a.pitch) == 1 && nxt.end - nxt.start > 0.16
                    && (fits(nxt.pitch, b) || scale(key[b], nxt.pitch % 12))) scoop = true;
            }
            if (!scoop && i > 0) {
                Note prv = list.get(i - 1);
                if (a.start - prv.end < 0.045 && Math.abs(a.pitch - prv.pitch) == 1 && prv.end - prv.start > 0.16
                    && (fits(prv.pitch, b) || scale(key[b], prv.pitch % 12))) scoop = true;
            }
            if (scoop) list.remove(i--);
        }
    }

    // ---- Mixes: preserve reliable heard tune & bass, clean ghosts and non-chord inner clutter, ground sparse harmony

    private int part; // lines per beat of the accompaniment
    private boolean swing;

    private List<Note> cover() {
        ghosts();
        int three = 0, middle = 0, late = 0;
        for (int g : grid) if (g % 3 == 0) three++;
        part = three * 2 > count ? 3 : 4;
        for (Note n : notes) { long s = Math.round(n.beat * 3) % 3; if (s == 1) middle++; else if (s == 2) late++; }
        swing = part == 3 && middle < late * 0.5;
        alignChords();
        skylines();

        // 1. Clean heard notes: keep ALL reliable MELODY, BASS, held-note outer voices, and strong Listen lead/bass hints; strip non-chord INNER clutter
        List<Note> mel = new ArrayList<>();
        List<Note> kept = new ArrayList<>();
        for (int i = 0; i < notes.size(); i++) {
            Note n = new Note(notes.get(i));
            if (n.role == Note.MELODY) { mel.add(n); continue; }
            if (n.role == Note.BASS) { kept.add(n); continue; }
            if (!protectedVoice(i)) {
                int b = beat(n.beat + 0.05);
                int c0 = chordAt(n.beat + 0.05), c1 = chordAt(Math.max(n.beat + 0.05, n.beatEnd - 0.05));
                boolean fitsFull = fitsChord(n.pitch, c0) || fitsChord(n.pitch, c1);
                boolean fitsCore = fitsTriad(n.pitch, c0) || fitsTriad(n.pitch, c1);
                double dur = n.end - n.start;
                boolean hasSim = false, clash = false;
                for (int j = Math.max(0, i - 6); j < Math.min(notes.size(), i + 7); j++) {
                    if (j == i) continue;
                    Note o = notes.get(j);
                    if (Math.abs(o.start - n.start) < 0.045) {
                        hasSim = true;
                        if (Math.abs(o.pitch - n.pitch) == 1 && (o.role == Note.MELODY || o.role == Note.BASS || fitsChord(o.pitch, c0) || o.loud > n.loud * 1.05f)) clash = true;
                    }
                }
                double pcShare = rawSum[b] > 1e-6 ? rawAll[b][n.pitch % 12] / rawSum[b] : 0;
                if (!fitsFull) {
                    if (clash) continue;
                    boolean inKey = scale(key[b], n.pitch % 12);
                    // Guard against deleting a real chord tone if harmony() confused a relative chord (pcShare >= 0.18)
                    if (!inKey && pcShare < 0.18 && (hasSim || dur < 0.32 || n.loud < p75Loud || rawIn[b] >= 0.52)) continue;
                    if (inKey && rawIn[b] >= 0.56 && pcShare < 0.16) {
                        boolean keep = stepwiseUpper(i) || !hasSim && dur >= 0.28 && n.loud >= p75Loud;
                        if (!keep) continue;
                    } else if (inKey && pcShare < 0.14 && !stepwiseUpper(i) && (hasSim && n.loud < medLoud * 0.98f || dur < 0.16 && n.loud < medLoud)) {
                        continue;
                    }
                } else if (!fitsCore) {
                    // 7th/extension on a 4-note chord: only drop faint masked inner clutter
                    if (!stepwiseUpper(i) && pcShare < 0.12 && !seventhSafe(b, c0) && hasSim && n.loud < medLoud) continue;
                }
            }
            kept.add(n);
        }
        if (!heardRoles) dropScoops(mel);
        mel = tidyLead(mel);

        // Only fold MELODY if genuinely outside piano singing range [45, 95], keeping every pitch inside piano range [21, 108]
        int shift = fold(mel, 0, mel.size(), 46, 92);
        if (shift != 0) for (Note n : mel) n.pitch = clampPiano(n.pitch + shift);
        for (int i = 0, j; i < mel.size(); i = j) {
            for (j = i + 1; j < mel.size() && mel.get(j).beat - mel.get(j - 1).beatEnd < 1.2; ) j++;
            int ps = fold(mel, i, j, 45, 95);
            if (ps != 0) for (int k = i; k < j; k++) mel.get(k).pitch = clampPiano(mel.get(k).pitch + ps);
        }
        // Re-strike very long held melody notes on bar lines (> 2.6 s sample decay)
        for (int i = 0; i < mel.size(); i++) {
            Note n = mel.get(i);
            if (Charter.at(beats, n.beatEnd) - Charter.at(beats, n.beat) < 2.6) continue;
            for (int b = beat(n.beat) + 2; b < count && b < n.beatEnd - 0.9; b++) if (place[b] == 0) {
                Note again = new Note(n);
                again.beat = b;
                n.beatEnd = b;
                mel.add(i + 1, again);
                break;
            }
        }

        // Measure per-beat heard accompaniment coverage after cleaning
        int[] bassCount = new int[count], innerCount = new int[count];
        int[] pcMask = new int[count];
        for (Note n : kept) {
            int b = beat(n.beat);
            if (n.role == Note.BASS) {
                bassCount[b]++;
                int slot = Math.min(subChord.length - 1, Math.max(0, (int) Math.floor(n.beat * part)));
                if (fitsChord(n.pitch, subChord[slot])) n.beatEnd = Math.max(n.beatEnd, Math.min(subEnd(slot), n.beat + 1.5));
            } else {
                innerCount[b]++;
            }
            for (int k = b; k < count && k < n.beatEnd - 0.1; k++) pcMask[k] |= 1 << (n.pitch % 12);
        }

        List<Note> out = new ArrayList<>(mel);
        out.addAll(kept);

        // 2. Ground sparse or harmonically incomplete confident beats with idiomatic piano bass & chord accompaniment
        ground(out, mel, bassCount, innerCount, pcMask);
        out = few(out, MIX_CHORD);

        // When Voices did not set roles, also mark top-voice skyline notes as MELODY so Charter puts the top voice on tiles consistently
        if (!heardRoles) {
            Collections.sort(out, new Comparator<Note>() {
                @Override public int compare(Note a, Note b) { return a.beat != b.beat ? Double.compare(a.beat, b.beat) : a.pitch - b.pitch; }
            });
            for (int i = 0; i < out.size(); i++) {
                Note n = out.get(i);
                if (n.role == Note.MELODY || n.role == Note.BASS || n.pitch < 55) continue;
                boolean top = true;
                for (int j = i - 1; top && j >= 0 && n.beat - out.get(j).beat < 2.0; j--) {
                    Note o = out.get(j);
                    if (o.pitch > n.pitch && o.loud > n.loud * 0.65 && (n.beat - o.beat < 0.06 || o.beatEnd > n.beat + 0.1 && o.pitch - n.pitch > 6)) top = false;
                }
                for (int j = i + 1; top && j < out.size() && out.get(j).beat - n.beat < 0.06; j++)
                    if (out.get(j).pitch > n.pitch && out.get(j).loud > n.loud * 0.65) top = false;
                if (top) n.role = Note.MELODY;
            }
        }
        return out;
    }

    /** Tidies a lead line: preserves exact heard timing and deduplicates exact-pitch doubles within 40 ms. */
    private List<Note> tidyLead(List<Note> in) {
        List<Note> out = new ArrayList<>();
        for (int i = 0; i < in.size(); i++) {
            Note n = new Note(in.get(i));
            Note last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && n.pitch == last.pitch && Math.abs(n.start - last.start) < 0.04) {
                last.beatEnd = Math.max(last.beatEnd, n.beatEnd);
                continue;
            }
            n.beatEnd = Math.max(n.beat + 0.08, n.beatEnd);
            out.add(n);
        }
        for (int i = 0; i + 1 < out.size(); i++) {
            Note a = out.get(i), b = out.get(i + 1);
            if (b.beat > a.beat + 0.05) a.beatEnd = Math.min(a.beatEnd, b.beat);
        }
        return out;
    }

    /** Adds grounded piano bass and chord support on confident beats where the heard accompaniment is sparse or missing chord tones. */
    private void ground(List<Note> out, List<Note> tune, int[] bassCount, int[] innerCount, int[] pcMask) {
        if (Math.min(Charter.miss(notes, 4), Charter.miss(notes, 3)) > 0.34) return;
        double beatSec = (beats[count - 1] - beats[0]) / Math.max(1, count - 1);
        int at = 0, lastBass = 42, lastFresh = -99;
        for (int i = 0; i + 1 < bars.length; i++) {
            int l = level[i], lines = (bars[i + 1] - bars[i]) * part;
            int turn = 0;
            for (int s = 0; s < lines; s++) {
                int slot = bars[i] * part + s;
                if (slot >= subChord.length) break;
                double x = slot / (double) part;
                int b = beat(x);
                if (x > lastNote() + 0.01 || !sounds(b)) continue;
                int c = subChord[slot];
                if (!confident(b, c, x)) continue;
                boolean changed = slot == 0 || subChord[slot - 1] != c;
                boolean fresh = changed || s == 0 && slot - lastFresh >= part / 2;
                if (fresh) { turn = 0; lastFresh = slot; }
                int rootPc = c % 12, thirdPc = (c + SHAPES[c / 12][1]) % 12;
                boolean hasRoot = (pcMask[b] & (1 << rootPc)) != 0;
                boolean hasThird = (pcMask[b] & (1 << thirdPc)) != 0;
                boolean needBass = (bassCount[b] == 0 || !hasRoot && fresh) && (fresh || s % part == 0 && l >= 2 && (s / part) % 2 == 0) && localToneHeard(x, rootPc, b);
                boolean needChord = innerCount[b] == 0 || !hasRoot || !hasThird;
                if (!needBass && !needChord) continue;

                while (at + 1 < tune.size() && tune.get(at + 1).beat <= x + 1e-6) at++;
                int top = tune.isEmpty() ? 80 : tune.get(at).pitch;
                for (int k = at + 1; k < tune.size() && tune.get(k).beat < x + 1; k++) top = Math.min(top, tune.get(k).pitch);
                int root = near(rootPc, lastBass, 36, 48);
                double stopAt = subEnd(slot);
                double gx = lockOnset(x);
                double end = Math.min(stopAt, gx + (l <= 1 ? 2.0 : 1.0));

                if (needBass) {
                    boolean lowNear = false;
                    double gxSec = Charter.at(beats, gx);
                    for (Note o : notes) if (o.pitch < 52 && Math.abs(o.start - gxSec) < 0.08) { lowNear = true; break; }
                    if (!lowNear) {
                        int p = bassAt(b, c, root);
                        if (localToneHeard(x, p % 12, b)) {
                            lastBass = p;
                            add(out, gx, Math.min(stopAt, gx + (l == 0 ? 4 : 2)), p, Note.BASS);
                            bassCount[b]++;
                            pcMask[b] |= 1 << (p % 12);
                        }
                    }
                }
                if (needChord) {
                    boolean onPulse = fresh || (s % part == 0 && (innerCount[b] == 0 || !hasThird))
                        || (part == 3 ? (swing ? s % 3 == 2 : s % 3 != 0) : s % 4 == 2) && beatSec > 0.36;
                    if (!onPulse) continue;
                    int ceil = Math.min(top - 3, 66);
                    if (ceil < 48) continue;
                    int[] tones = l <= 1 ? open(b, c, root, ceil) : close(b, c, ceil, 2);
                    if (l <= 1) {
                        for (int t = 0; t < tones.length; t++) {
                            int p = tones[(turn + t) % tones.length];
                            if (!localToneHeard(x, p % 12, b)) continue;
                            if ((pcMask[b] & (1 << (p % 12))) != 0 && innerCount[b] > 0) continue;
                            add(out, gx, end, p, Note.INNER);
                            pcMask[b] |= 1 << (p % 12);
                            innerCount[b]++;
                            turn++;
                            break;
                        }
                    } else {
                        for (int p : tones) {
                            if (!localToneHeard(x, p % 12, b)) continue;
                            if ((pcMask[b] & (1 << (p % 12))) != 0 && innerCount[b] > 0) continue;
                            add(out, gx, end, p, Note.INNER);
                            pcMask[b] |= 1 << (p % 12);
                            innerCount[b]++;
                        }
                    }
                }
            }
        }
    }

    /** If a heard note starts within 35 ms of beat position x, returns that note's exact beat so added chord tones lock cleanly onto the performance. */
    private double lockOnset(double x) {
        double sec = Charter.at(beats, x), best = x, bestDt = 0.035;
        for (int i = 0; i < notes.size(); i++) {
            double dt = Math.abs(notes.get(i).start - sec);
            if (dt < bestDt) { bestDt = dt; best = notes.get(i).beat; }
        }
        return best;
    }

    /** True only if pitch class pc is actually sounding in the recording right around x (or strongly heard in beat b). */
    private boolean localToneHeard(double x, int pc, int b) {
        for (Note n : notes) {
            if (n.pitch % 12 == pc && n.beat <= x + 0.22 && n.beatEnd >= x - 0.10 && n.loud >= p25Loud) return true;
        }
        return rawSum[b] > 0.28 && rawAll[b][pc] >= 0.12 * rawSum[b] && rawIn[b] >= 0.80;
    }

    /** Folds a pitch by octaves so it stays within piano range 21..108. */
    private static int clampPiano(int p) {
        while (p < 21) p += 12;
        while (p > 108) p -= 12;
        return p;
    }

    /** Octaves that bring the middle of these notes between two pitches. */
    private static int fold(List<Note> l, int from, int to, int low, int high) {
        if (from >= to) return 0;
        int[] p = new int[to - from];
        for (int i = from; i < to; i++) p[i - from] = l.get(i).pitch;
        Arrays.sort(p);
        int mid = p[p.length / 2], shift = 0;
        while (mid + shift < low) shift += 12;
        while (mid + shift > high) shift -= 12;
        return shift;
    }

    /** Whether chord c at beat b is well-supported by what was actually heard. */
    private boolean confident(int b, int c, double x) {
        if (rawSum[b] < 0.25) return false;
        double lf = localFit(x, c);
        if (lf < 0.70) return false;
        if (c == chord[b]) return rawIn[b] >= 0.76 || rawIn[b] >= 0.66 && margin[b] >= 0.08;
        return lf >= 0.78;
    }

    /** Whether pitch class pc was genuinely heard around beat b (prevents inventing unheard tones on relative-chord confusions). */
    private boolean toneHeard(int b, int pc) {
        double rs = Math.max(1e-6, rawSum[b]);
        if (rawAll[b][pc] >= 0.05 * rs) return true;
        if (rawIn[b] >= 0.88 && margin[b] >= 0.15) return true;
        double s = 1e-6;
        for (double v : all[b]) s += v;
        return all[b][pc] >= 0.12 * s && rawIn[b] >= 0.78;
    }

    /** Exact beat position where subChord[slot] changes. */
    private double subEnd(int slot) {
        int c = subChord[slot], k = slot + 1;
        while (k < subChord.length && subChord[k] == c) k++;
        return k / (double) part;
    }

    private double lastNote() { return notes.isEmpty() ? 0 : notes.get(notes.size() - 1).beat; }

    /** Whether anything was heard around a beat. */
    private boolean sounds(int b) {
        double s = 0;
        for (int k = Math.max(0, b - 1); k <= Math.min(count - 1, b + 1); k++) for (double v : all[k]) s += v;
        return s > 0.15;
    }

    /** Trust a clearly heard dominant bass pitch class; otherwise use the chord tone strongest in the bass, or the root. */
    private int bassAt(int b, int c, int root) {
        double lowSum = 0;
        int dom = -1;
        for (int p = 0; p < 12; p++) {
            lowSum += rawLow[b][p];
            if (dom < 0 || rawLow[b][p] > rawLow[b][dom]) dom = p;
        }
        if (lowSum >= 0.35 && rawLow[b][dom] >= 0.55 * lowSum && (fitsChord(dom, c) || scale(key[b], dom))) {
            return near(dom, root, 36, 48);
        }
        int most = c % 12;
        for (int s : SHAPES[c / 12]) if (low[b][(s + c) % 12] > low[b][most] * 1.6 + 0.05) most = (s + c) % 12;
        return near(most, root, 36, 48);
    }

    /** Whether chord c's third is supported rather than contradicted by raw heard sound in beat b. */
    private boolean thirdSafe(int b, int c) {
        int[] s = SHAPES[c / 12];
        int pc3 = (c + s[1]) % 12;
        double sum = Math.max(1e-6, rawSum[b]), w3 = rawAll[b][pc3] / sum;
        if (s[1] == 3 || s[1] == 4) {
            int opp = (c + (s[1] == 3 ? 4 : 3)) % 12;
            if (rawAll[b][opp] / sum > w3 + 0.08) return false;
        }
        return w3 >= 0.06 || rawIn[b] >= 0.74 && margin[b] >= 0.08;
    }

    /** Whether a 4-note chord's 7th/6th was strongly heard in beat b. */
    private boolean seventhSafe(int b, int c) {
        int[] s = SHAPES[c / 12];
        if (s.length < 4) return false;
        int pc7 = (c + s[3]) % 12;
        return rawAll[b][pc7] >= 0.14 * Math.max(1e-6, rawSum[b]);
    }

    /** The pitch of a class closest to another within a range of at least an octave. */
    private static int near(int pc, int to, int low, int high) {
        int best = -1;
        for (int p = low; p <= high; p++) if (p % 12 == pc && (best < 0 || Math.abs(p - to) < Math.abs(best - to))) best = p;
        return best;
    }

    /** Chord tones for a broken chord above the bass: wide at the bottom, closer further up; omits unsupported/unheard tones. */
    private int[] open(int b, int c, int root, int top) {
        int[] s = SHAPES[c / 12];
        int fifth = s.length > 2 ? s[2] : s[1];
        boolean use3 = thirdSafe(b, c) && toneHeard(b, (c + s[1]) % 12);
        boolean use5 = s.length > 2 && toneHeard(b, (c + fifth) % 12);
        boolean use7 = seventhSafe(b, c);
        int[] want = new int[5];
        int m = 0;
        if (use5) want[m++] = root + fifth;
        want[m++] = root + 12;
        if (use3) want[m++] = root + 12 + s[1];
        if (use5) want[m++] = root + 12 + fifth;
        if (use7) want[m++] = root + 12 + s[3];
        else if (m < 3) want[m++] = root + 24;
        int[] out = new int[m];
        int n = 0;
        for (int i = 0; i < m; i++) { int p = want[i]; if (p >= 48 && p <= top && (n == 0 || p > out[n - 1])) out[n++] = p; }
        return Arrays.copyOf(out, n);
    }

    /** A close chord of `size` notes under `top`, always above C3 (48) so thirds never muddy the bass. */
    private int[] close(int b, int c, int top, int size) {
        int[] s = SHAPES[c / 12];
        boolean use3 = thirdSafe(b, c) && toneHeard(b, (c + s[1]) % 12);
        boolean use5 = s.length > 2 && toneHeard(b, (c + s[2]) % 12);
        boolean use7 = seventhSafe(b, c);
        int[] order = new int[4];
        int m = 0;
        if (use3) order[m++] = s[1];
        if (use5) order[m++] = s[2];
        if (use7) order[m++] = s[3];
        if (m < size && toneHeard(b, c % 12)) order[m++] = 0;
        if (m == 0) order[m++] = 0;
        int lo = Math.max(48, top - 13), hi = Math.max(lo + 11, top - 1);
        int n = Math.min(size, m);
        int[] out = new int[n];
        for (int i = 0; i < n; i++) out[i] = near((order[i] + c) % 12, Math.max(54, top - 7), lo, hi);
        return out;
    }

    private void add(List<Note> out, double beat, double end, int pitch, int role) {
        if (pitch < 21 || pitch > 108) return;
        float ld = role == Note.INNER ? medLoud * 0.96f : Math.min(0.95f, medLoud * 1.05f);
        Note n = new Note(0, 0, pitch, ld);
        n.beat = beat;
        n.beatEnd = Math.max(beat + 0.1, end);
        n.role = role;
        out.add(n);
    }

    // ---- Playable

    /** Groups onsets within 30 ms, drops duplicate pitches, and caps chord size while preserving outer voices, MELODY, BASS, and lead/bass hints. */
    private List<Note> few(List<Note> in, int maxChord) {
        for (Note n : in) n.start = Charter.at(beats, n.beat);
        Collections.sort(in, new Comparator<Note>() {
            @Override public int compare(Note a, Note b) { return Double.compare(a.start, b.start); }
        });
        List<Note> out = new ArrayList<>();
        double[] lastPitch = new double[128];
        Arrays.fill(lastPitch, -9);
        for (int i = 0, j; i < in.size(); i = j) {
            for (j = i + 1; j < in.size() && in.get(j).start - in.get(i).start < 0.03; j++);
            List<Note> grp = new ArrayList<>(in.subList(i, j));
            int hiP = -1, loP = 999;
            for (Note x : grp) { if (x.pitch > hiP) hiP = x.pitch; if (x.pitch < loP) loP = x.pitch; }
            final int topP = hiP, botP = loP;
            Collections.sort(grp, new Comparator<Note>() {
                @Override public int compare(Note a, Note b) {
                    int pa = prio(a, topP, botP), pb = prio(b, topP, botP);
                    return pa != pb ? pb - pa : Float.compare(b.loud, a.loud);
                }
            });
            int kept = 0;
            for (Note x : grp) {
                if (x.pitch < 21 || x.pitch > 108) continue;
                if (x.role != Note.MELODY && x.start - lastPitch[x.pitch] < 0.045) continue;
                boolean keepOuter = x.role == Note.MELODY || x.role == Note.BASS || x.lead >= 0.35f || x.bass >= 0.35f || x.pitch == topP || x.pitch == botP;
                if (!keepOuter && kept >= maxChord) continue;
                lastPitch[x.pitch] = x.start;
                out.add(x);
                kept++;
            }
        }
        return out;
    }

    private int prio(Note n, int topP, int botP) {
        if (n.role == Note.MELODY) return 5;
        if (n.role == Note.BASS) return 4;
        if (n.lead >= 0.35f || n.bass >= 0.35f || n.pitch == topP || n.pitch == botP) return 3;
        return fitsTriad(n.pitch, chordAt(n.beat + 0.05)) ? 2 : fitsChord(n.pitch, chordAt(n.beat + 0.05)) ? 1 : 0;
    }
}
