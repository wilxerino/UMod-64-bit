package umod.make;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Finds the notes in recorded music with a small neural network of our own (made and explained by tools/listen_model.py):
 * spectra on a pitch scale, two convolutions on them, the harmonics of each key gathered, then blocks along time and keys.
 */
public final class Listen {
    public static final int RATE = 22050;
    public interface Progress { /** @return false to give up */ boolean at(float done); }

    private static final int HOP = 441, KEYS = 88, LOWEST = 21, BINS = 292; // 50 frames a second; 3 bins a semitone, bin 1 is A0
    private static final int KEEP = 300, REACH = 50; // frames of one job, and how far the network looks to each side
    private static final int M = 16; // zeros around every row, so that no loop has to look out for its ends
    private static final int[] SIZES = {8192, 4096, 2048, 1024};
    /** Channel, spectrum, first bin, bin after the last: once sharp in pitch, once sharp in time. */
    private static final int[][] PARTS = {{0, 0, 0, 118}, {0, 1, 118, 183}, {0, 2, 183, BINS}, {1, 2, 0, 154}, {1, 3, 154, BINS}};
    private static final int[] HARMONICS = {-57, -36, 0, 36, 57, 72, 84, 93, 101, 108}; // bins to 1/3, 1/2, 1, 2 .. 8 times the pitch
    private static final float STRUCK = 0.6f, SOUNDS = 0.4f, CLEAR = 0.8f; // higher: fewer wrong notes, more missing ones
    static final int ONSET = 0, FRAME = 1, LEAD = 2, BASS = 3, LOUD = 4, HEADS = 5, ONE = 32767;

    /** Weights [out][in * keys * frames] and one bias for each output. */
    private static final class Layer {
        final float[][] w;
        final float[] bias;
        Layer(DataInputStream d, int out, int in) throws IOException {
            w = new float[out][in];
            for (float[] r : w) for (int i = 0; i < in; i++) r[i] = d.readFloat();
            bias = new float[out];
            for (int i = 0; i < out; i++) bias[i] = d.readFloat();
        }
    }

    private static final class Block { int frames, step, keys, apart; Layer own, mix, room, back; }

    private final int first, wide, last;
    private final Layer spectral1, spectral2, gather, head1, head2;
    private final float[][] key;
    private final Block[] blocks;

    public Listen(InputStream weights) throws IOException {
        DataInputStream d = new DataInputStream(new BufferedInputStream(weights, 1 << 16));
        first = d.readInt(); wide = d.readInt(); last = d.readInt();
        blocks = new Block[d.readInt()];
        spectral1 = new Layer(d, first, 2 * 5 * 3);
        spectral2 = new Layer(d, first, first * 3 * 3);
        gather = new Layer(d, wide, first * HARMONICS.length * 3);
        key = new float[wide][KEYS];
        for (float[] r : key) for (int k = 0; k < KEYS; k++) r[k] = d.readFloat();
        for (int i = 0; i < blocks.length; i++) {
            Block b = blocks[i] = new Block();
            b.frames = d.readInt(); b.step = d.readInt(); b.keys = d.readInt(); b.apart = d.readInt();
            int room = d.readInt();
            b.own = new Layer(d, wide, b.keys * b.frames);
            b.mix = new Layer(d, wide, wide);
            if (room > 0) { b.room = new Layer(d, room, 2 * wide * 3); b.back = new Layer(d, wide, room); }
        }
        head1 = new Layer(d, last, wide * 3);
        head2 = new Layer(d, HEADS, last);
    }

    /** @param audio mono at RATE. Uses all but one of the processor's cores. */
    public List<Note> notes(final float[] audio, final Progress progress) {
        return decode(activations(audio, tuning(audio), progress));
    }

    /** [head][key][frame], ONE = 1: short, as ten minutes of them have to fit beside the recording. */
    short[][][] activations(final float[] audio, float tuning, final Progress progress) {
        final int frames = Math.max(1, audio.length / HOP), jobs = (frames + KEEP - 1) / KEEP;
        final short[][][] all = new short[HEADS][KEYS][frames];
        final float gain = gain(audio);
        final Spectrum[] banks = new Spectrum[SIZES.length];
        for (int i = 0; i < banks.length; i++) banks[i] = new Spectrum(SIZES[i], i, tuning);
        final AtomicInteger done = new AtomicInteger();
        int most = audio.length > 300 * RATE ? 3 : 4; // 20 MB each, beside 8 MB for every minute of the recording
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(most, Runtime.getRuntime().availableProcessors() - 1)));
        List<Future<Void>> work = new ArrayList<>();
        try {
            for (int i = 0; i < jobs; i++) {
                final int from = i * KEEP;
                work.add(pool.submit(new Callable<Void>() {
                    @Override public Void call() {
                        int a = Math.max(0, from - REACH), z = Math.min(frames, from + KEEP + REACH), n = Math.min(KEEP, frames - from);
                        float[][][] r = network(front(audio, gain, banks, a, z - a), z - a);
                        for (int h = 0; h < HEADS; h++) for (int k = 0; k < KEYS; k++) {
                            float[] x = r[h][k];
                            short[] to = all[h][k];
                            for (int f = 0, at = M + from - a; f < n; f++) to[from + f] = (short) (Math.max(0, Math.min(1, x[at + f])) * ONE + 0.5f);
                        }
                        done.incrementAndGet();
                        return null;
                    }
                }));
            }
            for (Future<Void> j : work) for (boolean ended = false; !ended; ) {
                try { j.get(200, TimeUnit.MILLISECONDS); ended = true; } catch (TimeoutException e) { /* only a chance to stop */ }
                if (progress != null && !progress.at(done.get() / (float) jobs)) throw new CancellationException();
            }
        } catch (InterruptedException e) {
            throw new CancellationException();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Error) throw (Error) e.getCause();
            throw new IllegalStateException(e.getCause());
        } finally {
            pool.shutdownNow();
            // Their memory has to be free before the next recording starts
            try { pool.awaitTermination(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        return all;
    }

    /** shutdownNow() interrupts the workers; they look here every few milliseconds. */
    private static void stopped() { if (Thread.currentThread().isInterrupted()) throw new CancellationException(); }

    /** One gain for the whole recording: the mean power of its louder half seconds becomes -20 dB. */
    static float gain(float[] x) {
        int n = RATE / 2, count = Math.max(1, x.length / n);
        double[] e = new double[count];
        double most = 0, sum = 0;
        int loud = 0;
        for (int i = 0; i < count; i++) {
            int z = Math.min(x.length, (i + 1) * n);
            for (int k = i * n; k < z; k++) e[i] += x[k] * (double) x[k];
            e[i] /= Math.max(1, z - i * n);
            most = Math.max(most, e[i]);
        }
        for (double v : e) if (v > most * 1e-3) { sum += v; loud++; }
        return loud == 0 ? 1 : (float) (0.1 / Math.sqrt(sum / loud + 1e-12));
    }

    /** Power spectra of one size, and the triangles that turn them into pitch bins. */
    private static final class Spectrum {
        final int n;
        final float[] window, cos, sin;
        final int[] flip, start = new int[BINS];
        final float[][] bank = new float[BINS][];

        Spectrum(int n, int index, float tuning) {
            this.n = n;
            window = new float[n]; cos = new float[n / 2]; sin = new float[n / 2]; flip = new int[n];
            for (int i = 0; i < n; i++) {
                window[i] = (float) ((1 - Math.cos(2 * Math.PI * i / n)) / n);
                flip[i] = Integer.reverse(i) >>> 32 - Integer.numberOfTrailingZeros(n);
            }
            for (int i = 0; i < n / 2; i++) { cos[i] = (float) Math.cos(2 * Math.PI * i / n); sin[i] = (float) -Math.sin(2 * Math.PI * i / n); }
            double apart = RATE / (double) n;
            for (int[] p : PARTS) if (p[1] == index) for (int b = p[2]; b < p[3]; b++) {
                double at = 27.5 * Math.pow(2, (b - 1) / 36.0 + tuning / 12), half = Math.max(apart, at * (Math.pow(2, 1 / 36.0) - 1)), sum = 0;
                int lo = (int) Math.ceil((at - half) / apart), hi = (int) Math.floor((at + half) / apart);
                float[] w = new float[hi - lo + 1];
                for (int k = lo; k <= hi; k++) sum += 1 - Math.abs(k * apart - at) / half;
                for (int k = lo; k <= hi; k++) w[k - lo] = (float) ((1 - Math.abs(k * apart - at) / half) / sum);
                start[b] = lo; bank[b] = w;
            }
        }

        /** Two frames at once, as the real and the imaginary part of one transform; their powers go to p and q. */
        void powers(float[] x, float gain, int a, int b, float[] re, float[] im, float[] p, float[] q) {
            for (int i = 0; i < n; i++) {
                int j = flip[i], s = a - n / 2 + i, t = b - n / 2 + i;
                re[j] = s >= 0 && s < x.length ? x[s] * gain * window[i] : 0;
                im[j] = t >= 0 && t < x.length ? x[t] * gain * window[i] : 0;
            }
            for (int half = 1, step = n / 2; half < n; half *= 2, step /= 2)
                for (int o = 0; o < n; o += 2 * half) for (int k = 0, w = 0; k < half; k++, w += step) {
                    int i = o + k, j = i + half;
                    float c = cos[w], s = sin[w], r = re[j] * c - im[j] * s, m = re[j] * s + im[j] * c;
                    re[j] = re[i] - r; im[j] = im[i] - m; re[i] += r; im[i] += m;
                }
            for (int k = 1; k < n / 2; k++) {
                float a1 = re[k] + re[n - k], a2 = im[k] - im[n - k], b1 = im[k] + im[n - k], b2 = re[n - k] - re[k];
                p[k] = (a1 * a1 + a2 * a2) / 4; q[k] = (b1 * b1 + b2 * b2) / 4;
            }
        }
    }

    private static float[][][] front(float[] x, float gain, Spectrum[] banks, int from, int frames) {
        float[][][] y = new float[2][BINS][frames + 2 * M];
        float[] re = new float[SIZES[0]], im = new float[SIZES[0]];
        float[][] pq = new float[2][SIZES[0] / 2];
        for (int i = 0; i < banks.length; i++) for (int f = 0; f < frames; f += 2) {
            stopped();
            Spectrum s = banks[i];
            s.powers(x, gain, (from + f) * HOP, (from + f + 1) * HOP, re, im, pq[0], pq[1]);
            for (int[] part : PARTS) if (part[1] == i) for (int b = part[2]; b < part[3]; b++) for (int two = 0; two < 2 && f + two < frames; two++) {
                float sum = 0;
                float[] w = s.bank[b], p = pq[two];
                for (int k = 0, at = s.start[b]; k < w.length; k++) sum += p[at + k] * w[k];
                y[part[0]][b][M + f + two] = (float) Math.log10(sum + 1e-9f) / 3 + 2;
            }
        }
        return y;
    }

    /** Rows are [..][channel][M + frame]. Every key is finished before the next one, so what it needs stays in the cache. */
    private float[][][] network(float[][][] x, int frames) {
        int end = M + frames, size = end + M;
        float[][][] a = new float[BINS][first][size], b = new float[BINS][first][size];
        for (int f = 0; f < BINS; f++) for (int o = 0; o < first; o++) {
            if (o == 0) stopped();
            float[] to = a[f][o], w = spectral1.w[o];
            Arrays.fill(to, M, end, spectral1.bias[o]);
            for (int i = 0; i < 2; i++) for (int k = Math.max(0, 2 - f); k < 5 && f + k - 2 < BINS; k++) add3(to, x[i][f + k - 2], 1, w, (i * 5 + k) * 3, end);
            relu(to, end);
        }
        for (int f = 0; f < BINS; f++) for (int o = 0; o < first; o++) {
            if (o == 0) stopped();
            float[] to = b[f][o], w = spectral2.w[o];
            Arrays.fill(to, M, end, spectral2.bias[o]);
            for (int k = Math.max(0, 1 - f); k < 3 && f + k - 1 < BINS; k++) for (int i = 0; i < first; i++) add3(to, a[f + k - 1][i], 1, w, (i * 3 + k) * 3, end);
            relu(to, end);
        }
        float[] none = new float[size];
        float[][] from = new float[gather.w[0].length][];
        a = null; // before the next one is made
        a = new float[KEYS][wide][size];
        for (int k = 0; k < KEYS; k++) {
            stopped();
            for (int h = 0, n = 0; h < HARMONICS.length; h++) for (int i = 0; i < first; i++) for (int j = 0; j < 3; j++, n++) {
                int at = 3 * k + j + HARMONICS[h];
                from[n] = at >= 0 && at < BINS ? b[at][i] : none;
            }
            mix(a[k], from, gather, end);
            for (int o = 0; o < wide; o++) { relu(a[k][o], end); for (int n = M; n < end; n++) a[k][o][n] += key[o][k]; }
        }
        b = null; from = null;
        b = new float[KEYS][wide][size];
        float[][] own = new float[wide][size];
        for (Block l : blocks) {
            for (int k = 0; k < KEYS; k++) {
                stopped();
                for (int c = 0; c < wide; c++) {
                    float[] to = own[c];
                    Arrays.fill(to, M, end, l.own.bias[c]);
                    for (int j = 0; j < l.keys; j++) {
                        int at = k + (j - l.keys / 2) * l.apart;
                        if (at >= 0 && at < KEYS) add5(to, a[at][c], l.step, l.own.w[c], j * 5, end);
                    }
                    relu(to, end);
                }
                mix(b[k], own, l.mix, end);
                for (int c = 0; c < wide; c++) { float[] to = b[k][c], x0 = a[k][c]; for (int n = M; n < end; n++) to[n] += x0[n]; }
            }
            if (l.room != null) room(b, l, end);
            float[][][] t = a; a = b; b = t;
        }
        b = null;
        float[][][] y = new float[HEADS][KEYS][];
        float[][] h = new float[last][size];
        for (int k = 0; k < KEYS; k++) {
            stopped();
            for (float[] r : a[k]) relu(r, end);
            for (int o = 0; o < last; o++) {
                Arrays.fill(h[o], M, end, head1.bias[o]);
                for (int i = 0; i < wide; i++) add3(h[o], a[k][i], 1, head1.w[o], i * 3, end);
                relu(h[o], end);
            }
            float[][] to = new float[HEADS][size];
            mix(to, h, head2, end);
            for (int o = 0; o < HEADS; o++) { if (o != LOUD) for (int n = M; n < end; n++) to[o][n] = (float) (1 / (1 + Math.exp(-to[o][n]))); y[o][k] = to[o]; }
        }
        return y;
    }

    /** Tells every key what sounds at the same moment on all of them: mean and maximum. */
    private static void room(float[][][] x, Block l, int end) {
        int wide = x[0].length;
        float[][] all = new float[2 * wide][x[0][0].length], small = new float[l.room.w.length][x[0][0].length], back = new float[wide][x[0][0].length];
        for (int c = 0; c < wide; c++) {
            float[] mean = all[c], most = all[wide + c];
            Arrays.fill(most, M, end, -Float.MAX_VALUE);
            for (float[][] k : x) { float[] r = k[c]; for (int n = M; n < end; n++) { mean[n] += r[n] / KEYS; most[n] = Math.max(most[n], r[n]); } }
        }
        for (int o = 0; o < small.length; o++) {
            Arrays.fill(small[o], M, end, l.room.bias[o]);
            for (int i = 0; i < all.length; i++) add3(small[o], all[i], 1, l.room.w[o], i * 3, end);
            relu(small[o], end);
        }
        mix(back, small, l.back, end);
        for (float[][] k : x) for (int c = 0; c < wide; c++) { float[] to = k[c], r = back[c]; for (int n = M; n < end; n++) to[n] += r[n]; }
    }

    /** to = bias + weights x from; four rows at a time, which saves most of the loading and storing. */
    private static void mix(float[][] to, float[][] from, Layer l, int end) {
        for (int o = 0; o < to.length; o++) {
            float[] y = to[o], w = l.w[o];
            Arrays.fill(y, M, end, l.bias[o]);
            int i = 0;
            for (; i + 4 <= w.length; i += 4) {
                float[] p = from[i], q = from[i + 1], r = from[i + 2], s = from[i + 3];
                float a = w[i], b = w[i + 1], c = w[i + 2], d = w[i + 3];
                for (int n = M; n < end; n++) y[n] += p[n] * a + q[n] * b + r[n] * c + s[n] * d;
            }
            for (; i < w.length; i++) { float[] p = from[i]; float a = w[i]; for (int n = M; n < end; n++) y[n] += p[n] * a; }
        }
    }

    private static void add3(float[] to, float[] x, int d, float[] w, int at, int end) {
        float a = w[at], b = w[at + 1], c = w[at + 2];
        for (int n = M; n < end; n++) to[n] += x[n - d] * a + x[n] * b + x[n + d] * c;
    }

    private static void add5(float[] to, float[] x, int d, float[] w, int at, int end) {
        float a = w[at], b = w[at + 1], c = w[at + 2], e = w[at + 3], f = w[at + 4];
        int d2 = 2 * d;
        for (int n = M; n < end; n++) to[n] += x[n - d2] * a + x[n - d] * b + x[n] * c + x[n + d] * e + x[n + d2] * f;
    }

    private static void relu(float[] x, int end) { for (int n = M; n < end; n++) x[n] = Math.max(0, x[n]); }

    /** How many semitones (-0.5 .. 0.5) the recording is above A = 440 Hz, from the peaks of its spectrum between 200 and 1500 Hz. */
    static float tuning(float[] x) {
        int n = SIZES[0], count = Math.min(300, x.length / n);
        Spectrum s = new Spectrum(n, 0, 0);
        float[] re = new float[n], im = new float[n];
        float[][] pq = new float[2][n / 2];
        double c = 0, d = 0, all = 0;
        int lo = 200 * n / RATE, hi = 1500 * n / RATE;
        for (int i = 0; i + 1 < count; i += 2) {
            s.powers(x, 1, (int) ((i + 0.5) * x.length / count), (int) ((i + 1.5) * x.length / count), re, im, pq[0], pq[1]);
            for (float[] p : pq) {
                float most = 0;
                for (int k = lo; k < hi; k++) most = Math.max(most, p[k]);
                for (int k = lo; k < hi; k++) {
                    if (p[k] < most * 1e-3f || p[k] <= p[k - 1] || p[k] < p[k + 1] || most == 0) continue;
                    double l = Math.log(p[k - 1] + 1e-20), m = Math.log(p[k] + 1e-20), r = Math.log(p[k + 1] + 1e-20);
                    double at = 12 * Math.log((k + 0.5 * (l - r) / (l - 2 * m + r - 1e-9)) * RATE / n / 440) / Math.log(2) * 2 * Math.PI, w = Math.sqrt(p[k] / most);
                    c += w * Math.cos(at); d += w * Math.sin(at); all += w;
                }
            }
        }
        // Without a clear answer, or with NaN in the recording, the usual tuning is the better guess
        return all > 0 && Math.hypot(c, d) >= 0.15 * all ? (float) (Math.atan2(d, c) / (2 * Math.PI)) : 0;
    }

    /** Every peak of the onsets starts a note, and so does a key that sounds without one; it lasts while the key sounds, or until it is struck again. */
    static List<Note> decode(short[][][] a) {
        int frames = a[0][0].length, struck = (int) (STRUCK * ONE), sounds = (int) (SOUNDS * ONE), sure = (int) (CLEAR * ONE);
        List<Note> out = new ArrayList<>();
        for (int p = 0; p < KEYS; p++) {
            short[] on = a[ONSET][p], fr = a[FRAME][p];
            List<Integer> starts = new ArrayList<>();
            int last = -9;
            for (int t = 1; t < frames - 1; t++) {
                if (on[t] < struck || on[t] < on[t - 1] || on[t] <= on[t + 1]) continue;
                if (t - last >= 3) starts.add(last = t);
                else if (on[t] > on[last]) starts.set(starts.size() - 1, last = t);
            }
            List<Integer> soft = new ArrayList<>();
            for (int t = 0; t < frames; t++) {
                if (fr[t] < sure) continue;
                int b = t, e = t;
                while (b > 0 && fr[b - 1] >= sounds) b--;
                while (e < frames && fr[e] >= sounds) e++;
                boolean known = e - b < 6;
                for (int q : starts) known |= q >= b - 4 && q < e;
                if (!known) soft.add(b);
                t = e;
            }
            starts.addAll(soft);
            Collections.sort(starts);
            for (int i = 0; i < starts.size(); i++) {
                int t = starts.get(i), stop = i + 1 < starts.size() ? starts.get(i + 1) : frames, e = t + 1, gap = 0;
                for (; e < stop && gap < 3; e++) gap = fr[e] < sounds ? gap + 1 : 0;
                e = Math.max(e - gap, t + 2);
                double at = t;
                // The network learned a triangle around each onset, so the difference of its sides tells the time between two frames
                if (t > 0 && t < frames - 1 && on[t] >= on[t - 1] && on[t] > on[t + 1])
                    at += 0.5 * (on[t + 1] - on[t - 1]) / Math.max(on[t] - Math.min(on[t - 1], on[t + 1]), 1);
                float loud = 0, sum = 0, lead = 0, bass = 0; // in units of ONE
                for (int k = Math.max(0, t - 1); k < Math.min(frames, t + 2); k++) { float w = on[k] + 0.1f; loud += a[LOUD][p][k] * w; sum += w; }
                int z = Math.min(e, frames);
                for (int k = t; k < z; k++) { lead += a[LEAD][p][k]; bass += a[BASS][p][k]; }
                Note n = new Note(at * HOP / RATE, e * (double) HOP / RATE, p + LOWEST, loud / sum / ONE);
                n.lead = lead / (z - t) / ONE; n.bass = bass / (z - t) / ONE;
                out.add(n);
            }
        }
        Collections.sort(out);
        return out;
    }

}
