package umod.make;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Reads standard MIDI files. Drums and sound effects are left out: everything will be played on a piano. */
public final class Midi {
    private static final int MAX_NOTES = 200000, MAX_BEATS = 20000, MAX_SECONDS = 1800; // later notes are left out

    public final List<Note> notes = new ArrayList<>();
    /** The instruments, which Note.part counts into. */
    final List<Parts.Part> parts = new ArrayList<>();
    /** Seconds of every beat the file's tempo map gives, from beat 0 to past the last note. */
    public double[] beats;

    private static final class Tempo { long tick; double micros; Tempo(long t, double m) { tick = t; micros = m; } }

    private final byte[] b;
    private final List<long[]> raw = new ArrayList<>(); // start tick, end tick, pitch, loudness in thousandths, part
    private final List<Tempo> tempos = new ArrayList<>();
    private int at;

    public static boolean looksLike(byte[] b) { return find(b) >= 0; }

    /** RIFF files (.rmi) wrap a plain one. */
    private static int find(byte[] b) {
        for (int i = 0; i + 14 <= b.length && i <= 64; i++) if (b[i] == 'M' && b[i + 1] == 'T' && b[i + 2] == 'h' && b[i + 3] == 'd') return i;
        return -1;
    }

    public Midi(byte[] bytes) throws IOException {
        b = bytes;
        at = find(b);
        if (at < 0) throw new IOException("This is not a MIDI file");
        at += 4;
        long header = number(4);
        int next = (int) Math.min(b.length, at + header);
        number(2);
        int tracks = (int) number(2), division = (int) number(2);
        at = next;
        for (int t = 0; t < tracks && at + 8 <= b.length; ) {
            boolean track = b[at] == 'M' && b[at + 1] == 'T' && b[at + 2] == 'r' && b[at + 3] == 'k';
            at += 4;
            int end = (int) Math.min(b.length, number(4) + at);
            if (track) { t++; try { track(end); } catch (ArrayIndexOutOfBoundsException e) { /* cut off: keep what was read */ } }
            at = end;
        }
        if (raw.isEmpty()) throw new IOException("This MIDI file has no notes to play");
        times(division);
    }

    private long number(int n) throws IOException {
        if (at + n > b.length) throw new IOException("This MIDI file is cut off");
        long v = 0;
        for (int i = 0; i < n; i++) v = v << 8 | b[at++] & 255;
        return v;
    }

    private int varying() {
        int v = 0, c;
        do { c = b[at++]; v = v << 7 | c & 127; } while (c < 0);
        return v & 0x0fffffff;
    }

    private void track(int end) throws IOException {
        long tick = 0;
        int status = 0;
        int[] program = new int[16], volume = new int[16], swell = new int[16];
        java.util.Arrays.fill(volume, 100);
        java.util.Arrays.fill(swell, 127);
        java.util.Map<Integer, Integer> own = new java.util.HashMap<>();
        String name = "";
        long[][] open = new long[16 * 128][];
        boolean[] pedal = new boolean[16], effect = new boolean[16];
        List<List<long[]>> held = new ArrayList<>();
        for (int i = 0; i < 16; i++) held.add(new ArrayList<long[]>());
        try { while (at < end) {
            tick += varying();
            int c = b[at] & 255;
            if (c >= 128) { at++; if (c < 0xf0) status = c; } else c = status;
            if (c == 0xff) {
                int type = b[at++] & 255, len = varying(), next = at + len;
                if (type == 0x51 && len == 3) { double m = number(3); if (m > 0) tempos.add(new Tempo(tick, m)); }
                if (type == 3 && len < 200 && next <= b.length) name = new String(b, at, len, java.nio.charset.StandardCharsets.ISO_8859_1);
                at = next;
                if (type == 0x2f) break;
                continue;
            }
            if (c >= 0xf0) { at += varying(); continue; }
            if (c < 128) throw new IOException("This MIDI file is damaged");
            int ch = c & 15, kind = c >> 4, one = b[at++] & 127, two = kind == 12 || kind == 13 ? 0 : b[at++] & 127;
            if (kind == 12) { effect[ch] = one >= 112; program[ch] = one; }
            else if (kind == 11 && one == 7) volume[ch] = two;
            else if (kind == 11 && one == 11) swell[ch] = two;
            else if (kind == 11 && one == 64) {
                pedal[ch] = two >= 64;
                if (!pedal[ch]) { for (long[] n : held.get(ch)) n[1] = tick; held.get(ch).clear(); }
            } else if (kind == 9 || kind == 8) {
                int key = ch * 128 + one;
                if (open[key] != null) {
                    open[key][1] = tick;
                    if (pedal[ch]) held.get(ch).add(open[key]);
                    open[key] = null;
                }
                if (kind == 9 && two > 0 && ch != 9 && !effect[ch]) {
                    if (raw.size() >= MAX_NOTES) throw new IOException("This MIDI file has too many notes");
                    Integer part = own.get(ch * 128 + program[ch]);
                    if (part == null) { own.put(ch * 128 + program[ch], part = parts.size()); parts.add(new Parts.Part(program[ch], name)); }
                    // A swell often begins at nothing
                    long loud = Math.round(1000 * two / 127.0 * Math.max(0.15, volume[ch] / 127.0 * swell[ch] / 127.0));
                    raw.add(open[key] = new long[]{tick, tick, one, loud, part});
                }
            }
        } } finally { // also when the track is cut off
            for (long[] n : open) if (n != null) n[1] = Math.max(n[0], tick);
            for (List<long[]> l : held) for (long[] n : l) n[1] = Math.max(n[1], tick);
        }
    }

    private void times(int division) throws IOException {
        // Negative divisions count frames of film: there are no beats then, so half a second stands in for one
        boolean film = (division & 0x8000) != 0;
        double perBeat = Math.max(1, film ? (256 - (division >> 8 & 255)) * (division & 255) * 0.5 : division);
        if (film) tempos.clear();
        tempos.add(new Tempo(-1, 500000)); // the default, unless the file sets another at the start
        Collections.sort(tempos, new Comparator<Tempo>() { @Override public int compare(Tempo a, Tempo b) { return Long.compare(a.tick, b.tick); } });
        double[] from = new double[tempos.size()];
        for (int i = 1; i < from.length; i++) from[i] = from[i - 1] + (Math.max(0, tempos.get(i).tick) - Math.max(0, tempos.get(i - 1).tick)) / perBeat * tempos.get(i - 1).micros / 1e6;
        double last = 0;
        for (long[] n : raw) {
            if (n[0] / perBeat > MAX_BEATS || seconds(n[0], perBeat, from) > MAX_SECONDS) continue;
            n[1] = Math.max(n[0] + 1, (long) Math.min(n[1], n[0] + 64 * perBeat)); // a note that never ends
            last = Math.max(last, n[1] / perBeat);
            Note x = new Note(seconds(n[0], perBeat, from), seconds(n[1], perBeat, from), (int) n[2], n[3] / 1000f);
            x.part = (int) n[4];
            x.beat = n[0] / perBeat;
            x.beatEnd = n[1] / perBeat;
            notes.add(x);
        }
        if (notes.isEmpty()) throw new IOException("This MIDI file has no notes to play");
        Collections.sort(notes);
        beats = new double[(int) last + 3];
        for (int i = 0; i < beats.length; i++) beats[i] = seconds(i * perBeat, perBeat, from);
    }

    private double seconds(double tick, double perBeat, double[] from) {
        int lo = 0, hi = tempos.size() - 1;
        while (lo < hi) { int m = (lo + hi + 1) / 2; if (tempos.get(m).tick <= tick) lo = m; else hi = m - 1; }
        return from[lo] + (tick - Math.max(0, tempos.get(lo).tick)) / perBeat * tempos.get(lo).micros / 1e6;
    }

    /** Whether the notes follow the file's own beats. Recorded performances usually ignore them. */
    public boolean onGrid() {
        int[] hit = new int[2];
        for (Note n : notes) for (int k = 0; k < 2; k++) {
            double x = n.beat * (4 - k);
            if (Math.abs(x - Math.rint(x)) < 0.12) hit[k]++;
        }
        return Math.max(hit[0], hit[1]) > notes.size() * 0.6;
    }
}
