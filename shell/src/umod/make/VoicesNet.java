package umod.make;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Hears which pitch is sung in a full mix, with a small network of our own (umod/voices.bin, trained from nothing on
 * recordings under CC-BY, see voices.LICENSE.txt): the spectrum in thirds of a semitone, seen at eight harmonics, through a U of convolutions with a second of memory.
 */
final class VoicesNet {
    private static final int FFT = 2048, IN = 264, OUT = VoicesTune.BINS, FRAMES = 640, CONTEXT = 72, KEEP = FRAMES - 2 * CONTEXT;
    private static final int[] HARMONICS = {-36, 0, 36, 57, 72, 84, 93, 108};

    /** Weights with the normalisation folded in, a kernel of f bins by t frames, dilated in time; ends in a ReLU if asked. */
    private final class Conv {
        final int in, out, f, t, stride, wide;
        final boolean each, relu; // each: one filter a channel
        final float[] kernel, bias;

        Conv(DataInputStream d) throws IOException {
            in = d.readShort(); out = d.readShort(); f = d.readByte(); t = d.readByte(); stride = d.readByte(); wide = d.readByte();
            each = d.readBoolean(); relu = d.readBoolean();
            kernel = new float[(each ? 1 : in) * out * f * t];
            bias = new float[out];
            for (int o = 0, n = kernel.length / out; o < out; o++) {
                float scale = d.readFloat();
                bias[o] = d.readFloat();
                for (int i = 0; i < n; i++) kernel[o * n + i] = d.readShort() * scale;
            }
        }

        float[][][] run(float[][][] x) {
            if (stop) throw new CancellationException();
            int bins = x[0].length, rows = (bins - 1) / stride + 1, from = each ? 1 : in;
            float[][][] y = new float[out][rows][FRAMES];
            for (int o = 0; o < out; o++) for (int b = 0; b < rows; b++) {
                float[] to = y[o][b];
                Arrays.fill(to, bias[o]);
                for (int i = 0; i < from; i++) for (int k = 0; k < f; k++) {
                    int at = b * stride + k - f / 2, w = ((o * from + i) * f + k) * t;
                    if (at < 0 || at >= bins) continue;
                    float[] r = x[each ? o : i][at];
                    if (t == 3) three(to, r, wide, kernel[w], kernel[w + 1], kernel[w + 2]);
                    else for (int j = 0; j < t; j++) add(to, r, (j - t / 2) * wide, kernel[w + j]);
                }
                if (relu) for (int n = 0; n < FRAMES; n++) if (to[n] < 0) to[n] = 0;
            }
            return y;
        }

        private void three(float[] to, float[] r, int d, float a, float b, float c) {
            for (int n = 0; n < d; n++) to[n] += r[n] * b + r[n + d] * c;
            for (int n = d; n < FRAMES - d; n++) to[n] += r[n - d] * a + r[n] * b + r[n + d] * c;
            for (int n = FRAMES - d; n < FRAMES; n++) to[n] += r[n - d] * a + r[n] * b;
        }

        private void add(float[] to, float[] r, int shift, float w) {
            for (int n = Math.max(0, -shift), z = Math.min(FRAMES, FRAMES - shift); n < z; n++) to[n] += r[n + shift] * w;
        }
    }

    private final Conv first, down1, own1, down2, own2, down3, flat, unflat, side2, up2, side1, up1, side0, up0, last;
    private final Conv[] memory = new Conv[10];
    private volatile boolean stop;

    VoicesNet(InputStream weights) throws IOException {
        DataInputStream d = new DataInputStream(weights);
        first = new Conv(d); down1 = new Conv(d); own1 = new Conv(d); down2 = new Conv(d); own2 = new Conv(d); down3 = new Conv(d);
        flat = new Conv(d);
        for (int i = 0; i < memory.length; i++) memory[i] = new Conv(d);
        unflat = new Conv(d);
        side2 = new Conv(d); up2 = new Conv(d); side1 = new Conv(d); up1 = new Conv(d); side0 = new Conv(d); up0 = new Conv(d); last = new Conv(d);
    }

    /** How surely each pitch is sung, 0..255, [frame][bin] as VoicesTune wants it. */
    byte[][] hear(float[] audio, Listen.Progress progress) {
        final int frames = audio.length / VoicesTune.STEP + 1;
        final short[][] seen = new short[frames][IN];
        final float[] loud = spectrum(audio, seen);
        final byte[][] sung = new byte[frames][OUT];
        // Each thread takes 18 MB, which a long song cannot spare
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(frames * VoicesTune.FRAME > 300 ? 2 : 4, Runtime.getRuntime().availableProcessors() - 1)));
        try {
            List<Future<Void>> jobs = new ArrayList<>();
            for (int a = 0; a < frames; a += KEEP) {
                final int at = a;
                jobs.add(pool.submit(new Callable<Void>() { @Override public Void call() { part(seen, loud, sung, at); return null; } }));
            }
            for (int i = 0; i < jobs.size(); i++) {
                jobs.get(i).get();
                if (progress != null && !progress.at((i + 1f) / jobs.size())) throw new CancellationException();
            }
        } catch (InterruptedException e) {
            throw new CancellationException();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Error) throw (Error) e.getCause();
            throw new IllegalStateException(e.getCause());
        } finally {
            stop = true;
            pool.shutdownNow();
            try { pool.awaitTermination(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        return sung;
    }

    private void part(short[][] seen, float[] loud, byte[][] sung, int at) {
        int frames = sung.length;
        float[] none = new float[FRAMES];
        Arrays.fill(none, -1);
        float[][] rows = new float[IN][FRAMES];
        for (int b = 0; b < IN; b++) for (int n = 0; n < FRAMES; n++) { int f = at - CONTEXT + n; rows[b][n] = f >= 0 && f < frames ? loud[seen[f][b] + 32768] : -1; }
        float[][][] x = new float[HARMONICS.length][OUT][];
        for (int h = 0; h < HARMONICS.length; h++) for (int b = 0; b < OUT; b++) { int i = b + HARMONICS[h]; x[h][b] = i >= 0 && i < IN ? rows[i] : none; }
        float[][][] a = first.run(x), b = own1.run(down1.run(a)), c = own2.run(down2.run(b)), d = down3.run(c);
        int high = d[0].length;
        float[][][] line = new float[d.length * high][1][];
        for (int i = 0; i < line.length; i++) line[i][0] = d[i / high][i % high];
        line = flat.run(line);
        for (int i = 0; i < memory.length; i += 2) sum(line, memory[i + 1].run(memory[i].run(line)), 1);
        line = unflat.run(line);
        for (int i = 0; i < line.length; i++) { float[] r = d[i / high][i % high], q = line[i][0]; for (int n = 0; n < FRAMES; n++) r[n] = Math.max(0, r[n] + q[n]); }
        sum(c, side2.run(d), 2);
        c = up2.run(c);
        sum(b, side1.run(c), 2);
        b = up1.run(b);
        sum(a, side0.run(b), 3);
        float[][] y = last.run(up0.run(a))[0];
        for (int n = 0; n < KEEP && at + n < frames; n++) for (int i = 0; i < OUT; i++) sung[at + n][i] = (byte) Math.round(255 / (1 + Math.exp(-y[i][n + CONTEXT])));
    }

    /** Adds a map that is `times` coarser. */
    private static void sum(float[][][] to, float[][][] x, int times) {
        for (int c = 0; c < to.length; c++) for (int b = 0; b < to[c].length; b++) { float[] t = to[c][b], r = x[c][b / times]; for (int n = 0; n < FRAMES; n++) t[n] += r[n]; }
    }

    /** Fills out[frame][bin] with the loudness of every third of a semitone from A1 up, in steps of 1/2000 decade; gives back what each step means against the song's mean. */
    private static float[] spectrum(float[] audio, short[][] out) {
        int half = FFT / 2, frames = out.length;
        float[] window = new float[FFT], cos = new float[half], sin = new float[half], re = new float[FFT], im = new float[FFT], size = new float[half + 1];
        for (int i = 0; i < FFT; i++) window[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / FFT));
        for (int i = 0; i < half; i++) { cos[i] = (float) Math.cos(2 * Math.PI * i / FFT); sin[i] = (float) -Math.sin(2 * Math.PI * i / FFT); }
        double[] at = new double[IN + 2];
        for (int b = 0; b < IN + 2; b++) at[b] = 440 * Math.pow(2, (VoicesTune.LOWEST + (b - 1) / 3.0 - 69) / 12) * FFT / Listen.RATE;
        int[] low = new int[IN];
        float[][] part = new float[IN][]; // each a triangle over the spectrum
        for (int b = 0; b < IN; b++) {
            double c = at[b + 1], l = Math.max(1, c - at[b]), r = Math.max(1, at[b + 2] - c), sum = 0;
            low[b] = (int) Math.floor(c - l) + 1;
            part[b] = new float[Math.min(half, (int) Math.ceil(c + r) - 1) - low[b] + 1];
            for (int i = 0; i < part[b].length; i++) { int k = low[b] + i; part[b][i] = (float) (k < c ? 1 - (c - k) / l : 1 - (k - c) / r); sum += part[b][i]; }
            for (int i = 0; i < part[b].length; i++) part[b][i] /= sum;
        }
        double mean = 0;
        for (int f = 0; f < frames; f += 2) { // two real frames in one transform
            for (int i = 0; i < FFT; i++) {
                int k = f * VoicesTune.STEP - half + i, j = k + VoicesTune.STEP;
                re[i] = k >= 0 && k < audio.length ? audio[k] * window[i] : 0;
                im[i] = j >= 0 && j < audio.length ? audio[j] * window[i] : 0;
            }
            transform(re, im, cos, sin);
            for (int g = 0; g < 2 && f + g < frames; g++) {
                for (int k = 0; k <= half; k++) {
                    int m = (FFT - k) % FFT;
                    float p = g == 0 ? re[k] + re[m] : im[k] + im[m], q = g == 0 ? im[k] - im[m] : re[m] - re[k];
                    size[k] = (float) Math.sqrt(p * p + q * q) / 2;
                }
                for (int b = 0; b < IN; b++) {
                    float s = 0;
                    for (int i = 0; i < part[b].length; i++) s += size[low[b] + i] * part[b][i];
                    out[f + g][b] = (short) Math.round(2000 * Math.log10(s + 1e-12f));
                    mean += s;
                }
            }
        }
        float scale = (float) (1 / Math.max(1e-6, mean / frames / IN));
        float[] loud = new float[65536];
        for (int i = 0; i < loud.length; i++) loud[i] = (float) Math.log10(Math.pow(10, (i - 32768) / 2000.0) * scale + 0.01) + 1;
        return loud;
    }

    private static void transform(float[] re, float[] im, float[] cos, float[] sin) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) { float t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
        }
        for (int len = 2; len <= n; len <<= 1) for (int i = 0, step = n / len, h = len / 2; i < n; i += len) for (int k = 0; k < h; k++) {
            int a = i + k, b = a + h;
            float c = cos[k * step], s = sin[k * step], x = re[b] * c - im[b] * s, y = re[b] * s + im[b] * c;
            re[b] = re[a] - x; im[b] = im[a] - y; re[a] += x; im[a] += y;
        }
    }
}
