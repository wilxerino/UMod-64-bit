package umod.make;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Tells the lead line, the bass and the filling apart in the notes heard in a recording, and adds what was sung but not heard. */
final class Voices {
    // Tuned on the bench's tune clips and odd RWC pieces, for the right lead notes against wrong ones
    private static final double SAME = 0.09; // seconds between two onsets of one note
    // What a second of a note is worth to the lead line
    private static final double SUNG = 1.33, ALONE = 1.2; // sung for sure, less ALONE if nothing is heard there: more ALONE loses soft singing, less lets instruments in
    private static final double BOTH = 1.47; // for being sung and heard
    private static final double TOLD = 1.33, FLOOR = 1.2; // Listen's word for it, less FLOOR: a higher FLOOR leaves more gaps where only the band plays
    private static final double BARE = 0.09; // off every note that is only heard
    private static final double HIGH = 0.08, LOW = 0.05, UNDER = 0.8; // a semitone further out, for the lead and for the bass, and not being the outermost
    private static final double NEAR = 45, LEAST = 0.1, CLEAR = 0.4, KEEP = 0.43; // seconds to either side in which Listen's word is weighed, and how clear it must be to count in full and to take KEEP off loud and high
    private static final double FOLLOW = 8; // Listen's word for the bass
    private static final double ONSET = 0.3; // seconds that a note counts for however short it is
    private static final double CUT = 0.3, STEP = 0.0089; // against cutting the note before short, and for every semitone moved

    private Voices() {}

    /** @param audio mono at Listen.RATE @param notes as heard, sorted @param weights umod/voices.bin; gives back sorted notes, each with its role */
    static List<Note> sort(float[] audio, List<Note> notes, InputStream weights, Listen.Progress progress) throws IOException {
        float[] sure = new float[audio.length / VoicesTune.STEP + 1], pitch = VoicesTune.follow(new VoicesNet(weights).hear(audio, progress), sure);
        return sort(notes, pitch, sure, VoicesHit.find(audio, pitch, pitch.length));
    }

    static List<Note> sort(List<Note> heard, float[] pitch, float[] sure, float[] hit) {
        int n = heard.size();
        List<Note> voice = VoicesTune.notes(pitch, sure, hit, heard), all = new ArrayList<>(voice), rest = new ArrayList<>();
        Map<Note, Double> worth = new IdentityHashMap<>();
        Note[] sung = new Note[n]; // the sung note that each one is, the closest
        for (Note v : voice) {
            worth.put(v, SUNG * v.loud - ALONE);
            int at = -1;
            for (int i = 0; i < n && heard.get(i).start < v.start + SAME; i++) {
                Note a = heard.get(i);
                if (a.pitch == v.pitch && sung[i] == null && Math.abs(a.start - v.start) < (at < 0 ? SAME : Math.abs(heard.get(at).start - v.start))) at = i;
            }
            if (at >= 0) sung[at] = v;
        }
        for (int i = 0, from = 0, to = 0; i < n; i++) {
            Note a = heard.get(i), same = sung[i];
            while (heard.get(from).start < a.start - NEAR) from++;
            while (to < n && heard.get(to).start < a.start + NEAR) to++;
            // Listen's word counts as far as it tells some notes from the others here; else the lead is what is loud and high
            float[] told = new float[to - from];
            for (int k = from; k < to; k++) told[k - from] = heard.get(k).lead;
            Arrays.sort(told);
            double most = Math.max(LEAST, told[told.length - 1 - told.length / 10]), clear = Math.min(1, Math.max(0, most - told[told.length / 2]) / CLEAR);
            double w = (1 - KEEP * clear) * a.loud * a.loud * Math.exp(HIGH * (Math.min(a.pitch, 84) - 60)) * (outer(a, heard, 1) ? 1 : UNDER)
                + clear * (TOLD * Math.min(1, a.lead / most) - FLOOR) - BARE;
            if (same != null) { // one note, and the better clock
                same.start = a.start;
                same.end = Math.max(same.end, a.end);
                worth.put(same, worth.get(same) + Math.max(0, w + BOTH));
            } else if (a.pitch >= 48) { worth.put(a, w); all.add(a); }
        }
        List<Note> lead = line(all, worth);
        for (int i = 0; i + 1 < lead.size(); i++) lead.get(i).end = Math.min(lead.get(i).end, lead.get(i + 1).start);
        for (Note a : lead) a.role = Note.MELODY;
        List<Note> low = new ArrayList<>();
        worth.clear();
        for (Note a : heard) {
            boolean known = a.role == Note.MELODY;
            for (Note v : voice) if (v.role == Note.MELODY && covers(v, a)) known = true;
            if (known) continue;
            a.role = Note.INNER;
            rest.add(a);
        }
        for (Note a : rest) if (a.pitch <= 55) {
            low.add(a);
            worth.put(a, a.loud * a.loud * Math.exp(LOW * (45 - Math.max(a.pitch, 28))) * (outer(a, rest, -1) ? 1 : UNDER) * (1 + FOLLOW * a.bass));
        }
        for (Note a : line(low, worth)) a.role = Note.BASS;
        rest.addAll(lead);
        Collections.sort(rest);
        return rest;
    }

    /** Whether n is the sung note t, a slide into it or one of its overtones. */
    private static boolean covers(Note t, Note n) {
        double both = Math.min(t.end, n.end) - Math.max(t.start, n.start);
        if (both <= 0) return false;
        int d = n.pitch - t.pitch;
        if (Math.abs(d) <= 1) return both > 0.4 * (n.end - n.start) || Math.abs(n.start - t.start) < SAME;
        return (d == 12 || d == 19 || d == 24) && n.loud < t.loud && both > 0.6 * (n.end - n.start);
    }

    /** Whether nothing about as loud sounds further out than a, above it for side 1 and below it for -1. */
    private static boolean outer(Note a, List<Note> all, int side) {
        for (Note b : all) {
            if (b.start > a.start + 0.05) break;
            if (b.end > a.start + 0.05 && side * (b.pitch - a.pitch) > 2 && b.loud > a.loud * 0.8) return false;
        }
        return true;
    }

    /** The one voice through these notes that is worth most, in small steps and with little cut off; it rests where nothing is worth anything. */
    private static List<Note> line(List<Note> notes, Map<Note, Double> worth) {
        List<Note> of = new ArrayList<>(), out = new ArrayList<>();
        for (Note a : notes) if (worth.get(a) > 0) of.add(a);
        Collections.sort(of);
        int n = of.size(), last = -1;
        double[] best = new double[n], w = new double[n];
        int[] back = new int[n];
        for (int i = 0; i < n; i++) {
            Note a = of.get(i);
            w[i] = worth.get(a);
            back[i] = -1;
            double most = 0;
            for (int j = i - 1; j >= 0 && j > i - 80; j--) {
                Note b = of.get(j);
                if (a.start - b.start < 0.05) continue;
                double lost = Math.max(0, Math.min(b.end, b.start + 1.5) - a.start), v = best[j] - (1 + CUT) * w[j] * lost - STEP * Math.min(12, Math.abs(a.pitch - b.pitch)) * w[i];
                if (v > most) { most = v; back[i] = j; }
            }
            best[i] = most + w[i] * (ONSET + Math.min(1.5, a.end - a.start));
            if (last < 0 || best[i] > best[last]) last = i;
        }
        for (int i = last; i >= 0; i = back[i]) out.add(of.get(i));
        Collections.reverse(out);
        return out;
    }
}
