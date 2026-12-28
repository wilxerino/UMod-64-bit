package umod.make;

import java.util.ArrayList;
import java.util.List;

/** From how strongly each pitch is sung, frame by frame, to the notes that are meant: vibrato, slides and scoops go, repeated syllables stay. */
final class VoicesTune {
    static final int BINS = 180, LOWEST = 33, STEP = 441, BLOCK = 100; // thirds of a semitone from A1, frames of 20 ms
    static final double FRAME = STEP / (double) Listen.RATE;
    // Tuned like those of Voices. Costs are in units of a frame that is sung for sure
    private static final double JUMP = 0.09, LEAP = 1.8; // of moving the pitch by a bin, and by any distance: lower follows accompaniment, higher misses leaps
    private static final double NEW = 1.7, AGAIN = 2.6; // of another note, and of the same once more: lower turns vibrato and slides into notes
    private static final double HIT = 3.5; // how much of that a clear syllable takes away
    private static final double VOICED = 0.14; // how sure singing must be: lower sings through rests
    private static final double OFF = 0.55; // semitones; being further off costs no more, so that scoops stay inside their note
    private static final double EARLY = 0.03; // seconds that a sung note is written before its pitch is reached
    private static final double FOREIGN = 5, USUAL = 0.25; // of a pitch class that is used less than this share of the commonest one: higher bends blue notes
    private static final int SHORT = 5; // frames

    private VoicesTune() {}

    /** The sung pitch in semitones of every frame, and in sure[] how certain it is that somebody sings there. */
    static float[] follow(byte[][] sung, float[] sure) {
        int frames = sung.length;
        short[][] back = new short[frames][BINS];
        double[] cost = new double[BINS], near = new double[BINS];
        short[] from = new short[BINS];
        double[] cheap = new double[256];
        for (int i = 0; i < 256; i++) cheap[i] = Math.log(i / 255.0 + 0.02);
        for (int f = 0; f < frames; f++) {
            // cheapest way here: neighbours cost JUMP a bin, any distance at most LEAP
            int best = 0;
            for (int b = 0; b < BINS; b++) { near[b] = cost[b]; from[b] = (short) b; if (cost[b] < cost[best]) best = b; }
            for (int b = 1; b < BINS; b++) if (near[b - 1] + JUMP < near[b]) { near[b] = near[b - 1] + JUMP; from[b] = from[b - 1]; }
            for (int b = BINS - 2; b >= 0; b--) if (near[b + 1] + JUMP < near[b]) { near[b] = near[b + 1] + JUMP; from[b] = from[b + 1]; }
            double leap = cost[best] + LEAP;
            for (int b = 0; b < BINS; b++) {
                boolean far = leap < near[b];
                back[f][b] = far ? (short) best : from[b];
                cost[b] = (far ? leap : near[b]) - cheap[sung[f][b] & 255];
            }
        }
        float[] pitch = new float[frames];
        int b = 0;
        for (int i = 1; i < BINS; i++) if (cost[i] < cost[b]) b = i;
        for (int f = frames - 1; f >= 0; f--) {
            float sum = 0, at = 0, top = 0;
            for (int i = Math.max(0, b - 2); i <= Math.min(BINS - 1, b + 2); i++) { float v = (sung[f][i] & 255) / 255f; sum += v; at += v * i; top = Math.max(top, v); }
            pitch[f] = LOWEST + (sum > 0 ? at / sum : b) / 3;
            sure[f] = top;
            b = back[f][b];
        }
        return pitch;
    }

    /** What it costs to start a note on each pitch class, for every block of two seconds: 0 where the music around uses it, FOREIGN where it never does. */
    private static float[][] foreign(List<Note> heard, int blocks) {
        double[][] use = new double[blocks][12];
        double[] song = new double[12];
        for (Note n : heard) {
            double w = n.loud * Math.min(1, n.end - n.start);
            song[n.pitch % 12] += w;
            int at = (int) (n.start / FRAME / BLOCK);
            for (int b = Math.max(0, at - 3); b <= Math.min(blocks - 1, at + 3); b++) use[b][n.pitch % 12] += w;
        }
        float[][] out = new float[blocks][12];
        for (int b = 0; b < blocks; b++) {
            double most = 1e-9;
            for (int p = 0; p < 12; p++) { use[b][p] += song[p] * 3.5 / blocks; most = Math.max(most, use[b][p]); }
            for (int p = 0; p < 12; p++) out[b][p] = (float) (FOREIGN * Math.max(0, 1 - use[b][p] / most / USUAL));
        }
        return out;
    }

    /** Semitones by which the singer is above A 440's scale, -0.5..0.5. */
    static double tuning(float[] pitch, float[] sure) {
        double re = 0, im = 0;
        for (int f = 0; f < pitch.length; f++) { double a = 2 * Math.PI * pitch[f]; re += sure[f] * Math.cos(a); im += sure[f] * Math.sin(a); }
        return Math.atan2(im, re) / (2 * Math.PI);
    }

    /** @param hit 0..1, how likely a syllable starts in a frame @param heard the other notes, whose keys a sung note is likely to be on too */
    static List<Note> notes(float[] pitch, float[] sure, float[] hit, List<Note> heard) {
        int frames = pitch.length, keys = BINS / 3, rest = keys;
        double off = tuning(pitch, sure);
        float[][] odd = foreign(heard, frames / BLOCK + 1);
        // The cheapest row of held notes and rests
        double[] cost = new double[keys + 1], next = new double[keys + 1];
        short[][] back = new short[frames][keys + 1]; // where from; -1 - key: the same key struck again
        for (int f = 0; f < frames; f++) {
            int best = 0;
            for (int k = 1; k < keys; k++) if (cost[k] < cost[best]) best = k;
            double ease = HIT * hit[f], v = sure[f];
            float[] strange = odd[f / BLOCK];
            for (int k = 0; k < keys; k++) {
                double stay = cost[k], again = cost[k] + AGAIN - ease, far = strange[(k + LOWEST) % 12], change = cost[best] + NEW - ease + far, begin = cost[rest] + NEW / 2 + far;
                double c = stay; int w = k;
                if (again < c) { c = again; w = -1 - k; }
                if (best != k && change < c) { c = change; w = best; }
                if (begin < c) { c = begin; w = rest; }
                back[f][k] = (short) w;
                next[k] = c + v * Math.min(OFF, Math.abs(pitch[f] - off - LOWEST - k)) + Math.max(0, VOICED - v);
            }
            boolean stop = cost[best] < cost[rest];
            back[f][rest] = (short) (stop ? best : rest);
            next[rest] = Math.min(cost[best], cost[rest]) + Math.max(0, v - VOICED);
            double[] t = cost; cost = next; next = t;
        }
        List<Note> out = new ArrayList<>();
        int k = rest, end = frames;
        for (int i = 0; i < keys; i++) if (cost[i] < cost[k]) k = i;
        for (int f = frames - 1; f >= 0; f--) {
            int w = back[f][k];
            if (w == k && f > 0) continue;
            if (k != rest && end - f >= SHORT) {
                float sum = 0;
                for (int i = f; i < end; i++) sum += sure[i];
                Note n = new Note(Math.max(0, f * FRAME - EARLY), end * FRAME, k + LOWEST, sum / (end - f));
                out.add(0, n);
            }
            end = f;
            k = w < 0 ? -1 - w : w;
        }
        return out;
    }
}
