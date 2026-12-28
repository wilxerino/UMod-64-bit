package umod.make;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Finds the beat and bar grid of a performance from note onsets and (when available) the recording itself.
 * Audio mode extracts multi-band SuperFlux spectral flux, kick/snare/chroma novelty, local tempo curves, and
 * tracks beats + bar phase with dynamic programming. Notes-only mode keeps MIDI import fast and intact.
 */
public final class Beats {
    private static final double STEP = 0.01;
    private static final int FFT = 1024, HALF = FFT / 2, HOP = 220, MAX_BIN = 466;
    private static final int AC_FFT = 2048, AC_HALF = AC_FFT / 2;
    private static final double DT = HOP / (double) Listen.RATE; // ~9.977 ms per audio frame
    private static final int MIN_LAG = 28, MAX_LAG = 115;        // ~52 to ~215 BPM
    private static final int[] BANDS = {2, 6, 16, 70, 209, 465}; // 30-130, 130-350, 350-1500, 1500-4500, 4500-10000 Hz
    private static final float[] HANN = new float[FFT];
    private static final int[] BITREV = new int[FFT], AC_REV = new int[AC_FFT], BIN_PC = new int[205];
    private static final float[] TW_COS = new float[HALF], TW_SIN = new float[HALF];
    private static final float[] AC_COS = new float[AC_HALF], AC_SIN = new float[AC_HALF];
    private static final double[] LOG = new double[MAX_LAG * 2 + 8];

    /** Per-beat audio evidence remembered for the returned beats array so bars(notes, beats) can use it. */
    private static final Map<double[], BeatInfo> AUDIO_INFO = Collections.synchronizedMap(new WeakHashMap<double[], BeatInfo>());

    static {
        for (int i = 0; i < FFT; i++) HANN[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / FFT));
        for (int i = 0; i < FFT; i++) {
            int x = i, r = 0;
            for (int b = 0; b < 10; b++) { r = (r << 1) | (x & 1); x >>= 1; }
            BITREV[i] = r;
        }
        for (int i = 0; i < HALF; i++) {
            double a = -2 * Math.PI * i / FFT;
            TW_COS[i] = (float) Math.cos(a);
            TW_SIN[i] = (float) Math.sin(a);
        }
        for (int i = 0; i < AC_FFT; i++) {
            int x = i, r = 0;
            for (int b = 0; b < 11; b++) { r = (r << 1) | (x & 1); x >>= 1; }
            AC_REV[i] = r;
        }
        for (int i = 0; i < AC_HALF; i++) {
            double a = -2 * Math.PI * i / AC_FFT;
            AC_COS[i] = (float) Math.cos(a);
            AC_SIN[i] = (float) Math.sin(a);
        }
        for (int i = 1; i < LOG.length; i++) LOG[i] = Math.log(i);
        Arrays.fill(BIN_PC, -1);
        for (int k = 3; k < BIN_PC.length; k++) {
            double freq = k * (double) Listen.RATE / FFT;
            int midi = (int) Math.round(69 + 12 * Math.log(freq / 440.0) / Math.log(2.0));
            if (midi >= 36 && midi <= 96) BIN_PC[k] = midi % 12;
        }
    }

    private static final class BeatInfo {
        final float[] kick, snare, harm, loud, crash;
        final float perc;
        BeatInfo(float[] kick, float[] snare, float[] harm, float[] loud, float[] crash, float perc) {
            this.kick = kick; this.snare = snare; this.harm = harm; this.loud = loud; this.crash = crash; this.perc = perc;
        }
    }

    private Beats() {}

    public static double[] find(List<Note> notes) { return find(notes, null); }

    /** Seconds of every beat from before the first note to past the last one. @param audio the recording at Listen.RATE, or null */
    public static double[] find(List<Note> notes, float[] audio) {
        if (audio == null || audio.length < Listen.RATE * 2) return findNotes(notes);
        return findAudio(notes, audio);
    }

    /** Notes-only beat tracker for MIDI files. */
    private static double[] findNotes(List<Note> notes) {
        if (notes == null || notes.isEmpty()) return new double[]{0, 0.5, 1.0};
        double first = notes.get(0).start, last = first;
        for (Note n : notes) last = Math.max(last, n.start);
        int pad = 100, len = (int) Math.min(200000, (last - first) / STEP + 2 * pad + 1);
        float[] raw = new float[len], env = new float[len];
        for (Note n : notes) {
            int i = (int) Math.round((n.start - first) / STEP) + pad;
            if (i >= 0 && i < len) raw[i] += n.loud * (n.pitch < 55 ? 1.5f : 1);
        }
        for (int i = 0; i < len; i++) raw[i] = (float) Math.sqrt(raw[i]);
        for (int i = 0; i < len; i++) for (int k = -4; k <= 4; k++) if (i + k >= 0 && i + k < len) env[i] += raw[i + k] * Math.exp(-k * k / 5.0);
        double[] best = null;
        double least = 1e9;
        for (int period : periods(env)) {
            double[] grid = follow(env, period, first, last, pad);
            place(notes, grid);
            double octave = Math.log(period / 52.0) / Math.log(2);
            double miss = Math.min(Charter.miss(notes, 4), Charter.miss(notes, 3) * 1.1) + 0.03 * octave * octave;
            if (miss < least) { least = miss; best = grid; }
        }
        return best;
    }

    /** Audio + notes beat tracker: multi-band SuperFlux, kick/snare/chroma, local tempo curves, phase/octave disambiguation. */
    private static double[] findAudio(List<Note> notes, float[] audio) {
        int nFrames = Math.max(1, audio.length / HOP);
        float[][] band = new float[5][nFrames];
        float[] rms = new float[nFrames];
        int cFrames = (nFrames + 1) / 2;
        float[] chroma = new float[cFrames * 12]; // flat 50 fps chroma (~1.4 MB for 10 min)
        extractFeatures(audio, nFrames, band, rms, chroma);

        // Adaptive local normalization in-place per band using two reusable prefix-sum buffers
        double[] ps = new double[nFrames + 1], ps2 = new double[nFrames + 1];
        for (int m = 0; m < 5; m++) adaptiveNormInPlace(band[m], 35, 200, ps, ps2);
        float[][] norm = band;
        float[] kick = new float[nFrames], snare = new float[nFrames];
        for (int i = 0; i < nFrames; i++) {
            float k = norm[0][i] * 0.72f + norm[1][i] * 0.28f;
            if (norm[0][i] > norm[4][i]) k *= 1.15f;
            kick[i] = k;
            snare[i] = Math.max(0f, norm[2][i] * 0.45f + norm[3][i] * 0.55f - 0.35f * norm[0][i]);
        }
        float[] harm = chromaNovelty(chroma, cFrames, nFrames, ps, ps2);
        ps = null; ps2 = null;

        // Estimate percussiveness (0 = smooth piano/classical/strings, 1 = drums)
        float perc = percussiveness(norm[0], norm[3], rms);

        // Note onset and bass-note curves (if notes exist)
        float[] noteOss = new float[nFrames], bassNote = new float[nFrames];
        boolean hasNotes = notes != null && !notes.isEmpty();
        if (hasNotes) {
            for (Note x : notes) {
                int f = (int) Math.round(x.start / DT);
                if (f >= 0 && f < nFrames) {
                    noteOss[f] += x.loud * (x.pitch < 55 ? 1.4f : 1.0f);
                    if (x.pitch < 55) bassNote[f] += x.loud;
                }
            }
            for (int i = 0; i < nFrames; i++) { noteOss[i] = (float) Math.sqrt(noteOss[i]); bassNote[i] = (float) Math.sqrt(bassNote[i]); }
            smooth(noteOss, 2, 1.5);
            smooth(bassNote, 2, 1.5);
            normalizeRms(noteOss);
            normalizeRms(bassNote);
        }

        // Combined onset strength function and beat observation curve
        float[] oss = new float[nFrames], obs = new float[nFrames];
        float noteW = hasNotes ? (0.38f - 0.22f * perc) : 0f;
        float harmW = 0.24f - 0.10f * perc;
        for (int i = 0; i < nFrames; i++) {
            float a = 0.30f * norm[0][i] + 0.22f * norm[1][i] + 0.24f * norm[2][i] + 0.18f * norm[3][i] + 0.06f * norm[4][i];
            oss[i] = a + noteW * noteOss[i] + harmW * harm[i];
            // Beat observation emphasizes on-beat anchors (kick, bass, harmony, snare) over off-beat hi-hat/skank
            obs[i] = oss[i] + (0.55f * perc + 0.15f) * kick[i] + (0.25f * perc) * snare[i]
                   + 0.15f * harm[i] + (hasNotes ? 0.30f * bassNote[i] : 0f);
        }
        smooth(oss, 2, 1.2);
        smooth(obs, 2, 1.2);

        // Local tempogram over 8 s windows every 2 s
        int win = Math.min(nFrames, 800), hop = 200;
        int nWin = Math.max(1, (nFrames - win) / hop + 1);
        float[][] comb = new float[nWin][MAX_LAG + 1];
        float[] winWeight = new float[nWin];
        double[] globalComb = new double[MAX_LAG + 1];
        float maxRms = 1e-6f;
        for (float v : rms) if (v > maxRms) maxRms = v;
        float[] acRe = new float[AC_FFT], acIm = new float[AC_FFT];
        double[] ac = new double[MAX_LAG * 4 + 5];
        for (int w = 0; w < nWin; w++) {
            int from = Math.min(nFrames - win, w * hop);
            localAutocorrFft(oss, from, win, ac, acRe, acIm);
            float wRms = 0;
            for (int i = from; i < from + win; i++) wRms += rms[i];
            wRms /= win;
            double maxC = 0, sumC = 0;
            for (int lag = MIN_LAG; lag <= MAX_LAG; lag++) {
                double a1 = Math.max(0.0, acPeak(ac, lag));
                double a2 = Math.max(0.0, acPeak(ac, lag * 2));
                double a3 = Math.max(0.0, acPeak(ac, lag * 3));
                double a4 = Math.max(0.0, acPeak(ac, lag * 4));
                // Multiplicative gating by a1 kills 1.5*T (3/2 lag) where a1 is near zero even if 2*lag/4*lag align
                double v = a1 * (0.65 + 0.55 * a2 + 0.30 * Math.max(a4, 0.90 * a3));
                comb[w][lag] = (float) v;
                if (v > maxC) maxC = v;
                sumC += v;
            }
            double sharp = maxC / (sumC / (MAX_LAG - MIN_LAG + 1) + 1e-6);
            float wt = (wRms < maxRms * 0.06f) ? 0f : (float) (maxC * Math.max(0.2, sharp - 1.0));
            winWeight[w] = wt;
            for (int lag = MIN_LAG; lag <= MAX_LAG; lag++) globalComb[lag] += wt * comb[w][lag];
        }

        double maxGlobal = 1e-9;
        for (int lag = MIN_LAG; lag <= MAX_LAG; lag++) if (globalComb[lag] > maxGlobal) maxGlobal = globalComb[lag];

        // Candidate global periods: top peaks + explicit octave/triple relatives
        List<Integer> cands = candidatePeriods(globalComb);

        double firstT = hasNotes ? Math.min(0, notes.get(0).start) : 0;
        double lastT = audio.length / (double) Listen.RATE;
        if (hasNotes) for (Note x : notes) if (x.start > lastT) lastT = x.start;

        // Track beats for each candidate tempo + phase 0 & phase 0.5, reusing DP scratch buffers
        double[] bestGrid = null;
        double bestScore = -1e18;
        double[] dpBest = new double[nFrames];
        int[] dpBack = new int[nFrames];
        for (int p0 : cands) {
            double tempStr = globalComb[p0] / maxGlobal;
            if (tempStr < 0.12) continue;
            float steady = tempoSteadiness(comb, winWeight, p0, nWin);
            float driftBound = 0.16f - 0.10f * steady;
            float tight = 50f + 220f * steady;
            float[] localP = localTempoCurve(comb, winWeight, p0, nWin, driftBound, steady);
            double[] rawGrid = trackDP(obs, rms, maxRms, localP, p0, win, hop, nFrames, tight, steady, dpBest, dpBack);
            double[] grid0 = extendGrid(rawGrid, obs, firstT, lastT, p0 * DT);
            double[] grid1 = halfShift(grid0, firstT, lastT);
            double ph0 = phaseScore(grid0, oss, kick, snare, harm, bassNote, noteOss, rms, maxRms, perc);
            double ph1 = phaseScore(grid1, oss, kick, snare, harm, bassNote, noteOss, rms, maxRms, perc);
            double[] g = ph1 > ph0 ? grid1 : grid0;
            double sc = scoreGrid(g, tempStr, oss, kick, snare, harm, bassNote, rms, maxRms, perc, hasNotes ? notes : null);
            if (sc > bestScore) { bestScore = sc; bestGrid = g; }
        }
        if (bestGrid == null || bestGrid.length < 2) bestGrid = hasNotes ? findNotes(notes) : uniform(firstT, lastT, 0.5); // as good as silent
        // Compute bar features on the unshifted STFT clock, then apply +10 ms STFT leading-edge bias compensation
        BeatInfo info = beatFeatures(bestGrid, kick, snare, chroma, cFrames, oss, norm[4], nFrames, perc);
        for (int i = 0; i < bestGrid.length; i++) bestGrid[i] += 0.010;
        AUDIO_INFO.put(bestGrid, info);
        return bestGrid;
    }

    /** Streaming 1024-pt FFT centered at f * HOP: extracts 5-band SuperFlux flux, RMS, and 50 fps chroma. */
    private static void extractFeatures(float[] audio, int nFrames, float[][] band, float[] rms, float[] chroma) {
        float[] re = new float[FFT], im = new float[FFT];
        float[] cur = new float[MAX_BIN], prev1 = new float[MAX_BIN], prev2 = new float[MAX_BIN];
        int nAudio = audio.length;
        for (int f = 0; f < nFrames; f++) {
            int center = f * HOP, start = center - HALF;
            double e = 0;
            for (int i = 0; i < FFT; i++) {
                int idx = start + i;
                float s = (idx >= 0 && idx < nAudio) ? audio[idx] : 0f;
                e += s * s;
                re[i] = s * HANN[i];
                im[i] = 0f;
            }
            rms[f] = (float) Math.sqrt(e / FFT);
            fft(re, im);
            for (int k = 1; k < MAX_BIN; k++) {
                float mag = (float) Math.sqrt(re[k] * re[k] + im[k] * im[k]) * (1f / 256f);
                cur[k] = (float) Math.log(1.0 + 100.0 * mag);
            }
            // Accumulate 50 fps chroma from magnitude
            int cf = (f >> 1) * 12;
            for (int k = 3; k < BIN_PC.length; k++) {
                int pc = BIN_PC[k];
                if (pc >= 0) chroma[cf + pc] += cur[k];
            }
            if (f >= 2) {
                for (int m = 0; m < 5; m++) {
                    int lo = BANDS[m], hi = BANDS[m + 1];
                    float sum = 0;
                    for (int k = lo; k < hi; k++) {
                        // 3-bin SuperFlux vibrato suppression
                        float ref1 = Math.max(prev1[k], Math.max(prev1[k - 1], prev1[k + 1]));
                        float ref2 = Math.max(prev2[k], Math.max(prev2[k - 1], prev2[k + 1]));
                        float d1 = cur[k] - ref1, d2 = cur[k] - ref2;
                        if (d1 > 0) sum += d1;
                        if (d2 > 0) sum += 0.5f * d2;
                    }
                    band[m][f] = sum / (hi - lo);
                }
            }
            float[] tmp = prev2; prev2 = prev1; prev1 = cur; cur = tmp;
        }
    }

    /** In-place radix-2 Cooley-Tukey FFT of size FFT = 1024. */
    private static void fft(float[] re, float[] im) {
        for (int i = 0; i < FFT; i++) {
            int j = BITREV[i];
            if (i < j) {
                float tr = re[i]; re[i] = re[j]; re[j] = tr;
                float ti = im[i]; im[i] = im[j]; im[j] = ti;
            }
        }
        for (int size = 2; size <= FFT; size <<= 1) {
            int half = size >> 1, step = FFT / size;
            for (int i = 0; i < FFT; i += size) {
                for (int j = 0, tw = 0; j < half; j++, tw += step) {
                    float wr = TW_COS[tw], wi = TW_SIN[tw];
                    int u = i + j, v = u + half;
                    float tr = wr * re[v] - wi * im[v];
                    float ti = wr * im[v] + wi * re[v];
                    re[v] = re[u] - tr; im[v] = im[u] - ti;
                    re[u] += tr; im[u] += ti;
                }
            }
        }
    }

    /** Subtract local mean and divide by local RMS in-place using reusable prefix-sum buffers. */
    private static void adaptiveNormInPlace(float[] x, int meanHalf, int rmsHalf, double[] ps, double[] ps2) {
        int n = x.length;
        ps[0] = 0; ps2[0] = 0;
        for (int i = 0; i < n; i++) { ps[i + 1] = ps[i] + x[i]; ps2[i + 1] = ps2[i] + (double) x[i] * x[i]; }
        double gMean = ps[n] / Math.max(1, n);
        for (int i = 0; i < n; i++) {
            int a1 = Math.max(0, i - meanHalf), b1 = Math.min(n, i + meanHalf + 1);
            int a2 = Math.max(0, i - rmsHalf), b2 = Math.min(n, i + rmsHalf + 1);
            double mu = (ps[b1] - ps[a1]) / (b1 - a1);
            double r = Math.sqrt((ps2[b2] - ps2[a2]) / (b2 - a2));
            double v = Math.max(0.0, x[i] - 0.85 * mu) / (r + 0.15 * gMean + 1e-6);
            x[i] = (float) Math.log1p(2.0 * Math.min(8.0, v));
        }
    }

    /** Harmonic change curve from 50 fps chroma (200 ms before vs 200 ms after), upsampled to 100 fps. */
    private static float[] chromaNovelty(float[] chroma, int cFrames, int nFrames, double[] ps, double[] ps2) {
        int w = 10; // 10 frames at 50 fps = 200 ms
        double[][] cps = new double[12][cFrames + 1];
        for (int f = 0; f < cFrames; f++) {
            int off = f * 12;
            for (int p = 0; p < 12; p++) cps[p][f + 1] = cps[p][f] + chroma[off + p];
        }
        float[] raw = new float[cFrames];
        for (int f = w; f + w < cFrames; f++) {
            double dot = 0, na = 1e-9, nb = 1e-9;
            for (int p = 0; p < 12; p++) {
                double a = cps[p][f] - cps[p][f - w], b = cps[p][f + w] - cps[p][f];
                dot += a * b; na += a * a; nb += b * b;
            }
            raw[f] = (float) Math.max(0.0, 1.0 - dot / Math.sqrt(na * nb));
        }
        adaptiveNormInPlace(raw, 25, 100, ps, ps2);
        float[] out = new float[nFrames];
        for (int i = 0; i < nFrames; i++) out[i] = raw[Math.min(cFrames - 1, i >> 1)];
        return out;
    }

    /** 0..1 estimate of how percussive/drummed the recording is (peakiness of low & high-mid flux). */
    private static float percussiveness(float[] b0, float[] b3, float[] rms) {
        float maxR = 1e-6f;
        for (float v : rms) if (v > maxR) maxR = v;
        int n = b0.length, count = 0;
        double sum = 0, sum2 = 0;
        for (int i = 0; i < n; i++) if (rms[i] > maxR * 0.08f) {
            float v = 0.6f * b0[i] + 0.4f * b3[i];
            sum += v; sum2 += v * v; count++;
        }
        if (count < 50) return 0.5f;
        double mu = sum / count, sd = Math.sqrt(Math.max(0, sum2 / count - mu * mu));
        double cv = sd / (mu + 1e-6); // ~1.0 for smooth classical, ~2.0+ for punchy drums
        return (float) Math.max(0.0, Math.min(1.0, (cv - 1.15) / 1.1));
    }

    private static void smooth(float[] x, int half, double sigma) {
        float[] w = new float[2 * half + 1];
        float sum = 0;
        for (int k = -half; k <= half; k++) sum += w[k + half] = (float) Math.exp(-0.5 * k * k / (sigma * sigma));
        for (int k = 0; k < w.length; k++) w[k] /= sum;
        float[] src = x.clone();
        int n = x.length;
        for (int i = 0; i < n; i++) {
            float s = 0;
            for (int k = -half; k <= half; k++) {
                int j = i + k;
                if (j >= 0 && j < n) s += src[j] * w[k + half];
            }
            x[i] = s;
        }
    }

    private static void normalizeRms(float[] x) {
        double s2 = 0;
        for (float v : x) s2 += v * v;
        float r = (float) Math.sqrt(s2 / Math.max(1, x.length));
        if (r > 1e-6f) for (int i = 0; i < x.length; i++) x[i] /= r;
    }

    /** Exact biased autocorrelation via zero-padded 2048-pt FFT: O(W log W) instead of O(W * maxLag). */
    private static void localAutocorrFft(float[] oss, int from, int win, double[] ac, float[] re, float[] im) {
        double mean = 0;
        for (int i = from; i < from + win; i++) mean += oss[i];
        mean /= win;
        double var = 1e-9;
        for (int i = 0; i < win; i++) {
            float d = (float) (oss[from + i] - mean);
            re[i] = d; im[i] = 0f;
            var += (double) d * d;
        }
        for (int i = win; i < AC_FFT; i++) { re[i] = 0f; im[i] = 0f; }
        fft2048(re, im, false);
        for (int i = 0; i < AC_FFT; i++) { re[i] = re[i] * re[i] + im[i] * im[i]; im[i] = 0f; }
        fft2048(re, im, true);
        double scale = 1.0 / (AC_FFT * var);
        int lim = Math.min(ac.length - 1, win - 1);
        Arrays.fill(ac, 0.0);
        for (int lag = MIN_LAG - 2; lag <= lim; lag++) ac[lag] = re[lag] * scale;
    }

    private static void fft2048(float[] re, float[] im, boolean inv) {
        for (int i = 0; i < AC_FFT; i++) {
            int j = AC_REV[i];
            if (i < j) {
                float tr = re[i]; re[i] = re[j]; re[j] = tr;
                float ti = im[i]; im[i] = im[j]; im[j] = ti;
            }
        }
        float sign = inv ? -1f : 1f;
        for (int size = 2; size <= AC_FFT; size <<= 1) {
            int half = size >> 1, step = AC_FFT / size;
            for (int i = 0; i < AC_FFT; i += size) {
                for (int j = 0, tw = 0; j < half; j++, tw += step) {
                    float wr = AC_COS[tw], wi = AC_SIN[tw] * sign;
                    int u = i + j, v = u + half;
                    float tr = wr * re[v] - wi * im[v];
                    float ti = wr * im[v] + wi * re[v];
                    re[v] = re[u] - tr; im[v] = im[u] - ti;
                    re[u] += tr; im[u] += ti;
                }
            }
        }
    }

    private static double acPeak(double[] ac, int i) {
        if (i < 1 || i >= ac.length) return 0;
        double m = ac[i];
        if (i - 1 >= 0 && ac[i - 1] > m) m = ac[i - 1];
        if (i + 1 < ac.length && ac[i + 1] > m) m = ac[i + 1];
        return m;
    }

    /** Top peaks from global tempogram + explicit octave and triple/compound relatives. */
    private static List<Integer> candidatePeriods(double[] globalComb) {
        final double[] score = new double[MAX_LAG + 1];
        List<Integer> peaks = new ArrayList<>();
        for (int lag = MIN_LAG; lag <= MAX_LAG; lag++) {
            double oct = Math.log(lag / 50.0) / Math.log(2.0); // 120 BPM center
            score[lag] = globalComb[lag] * Math.exp(-0.5 * oct * oct / (0.65 * 0.65));
        }
        for (int lag = MIN_LAG; lag <= MAX_LAG; lag++) {
            boolean loOk = lag == MIN_LAG || score[lag] >= score[lag - 1];
            boolean hiOk = lag == MAX_LAG || score[lag] > score[lag + 1];
            if (loOk && hiOk && score[lag] > 0) peaks.add(lag);
        }
        Collections.sort(peaks, new Comparator<Integer>() {
            @Override public int compare(Integer a, Integer b) { return Double.compare(score[b], score[a]); }
        });
        if (peaks.isEmpty()) peaks.add(50);
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < Math.min(6, peaks.size()); i++) addNear(out, peaks.get(i));
        // Always include 2x, 0.5x, 3/2x, 2/3x of top 2 peaks so octave/triple competitors are scored directly
        double[] mults = {0.5, 2.0, 2.0 / 3.0, 1.5};
        for (int i = 0; i < Math.min(2, peaks.size()); i++) {
            int p = peaks.get(i);
            for (double m : mults) {
                int q = (int) Math.round(p * m);
                if (q >= MIN_LAG && q <= MAX_LAG) {
                    // Refine q to local peak of globalComb within +-2 frames
                    int bestQ = q;
                    for (int k = Math.max(MIN_LAG, q - 2); k <= Math.min(MAX_LAG, q + 2); k++)
                        if (globalComb[k] > globalComb[bestQ]) bestQ = k;
                    addNear(out, bestQ);
                }
            }
        }
        return out;
    }

    private static void addNear(List<Integer> out, int p) {
        for (int x : out) if (Math.abs(x - p) <= 2) return;
        out.add(p);
    }

    /** Viterbi-smoothed local tempo curve around p0 so songs with tempo drift or rubato stay locked. */
    private static float[] localTempoCurve(float[][] comb, float[] winWeight, int p0, int nWin, float driftBound, float perc) {
        int lo = Math.max(MIN_LAG, (int) Math.round(p0 * (1.0 - driftBound)));
        int hi = Math.min(MAX_LAG, (int) Math.round(p0 * (1.0 + driftBound)));
        int m = hi - lo + 1;
        double[] dp = new double[m], next = new double[m];
        int[][] back = new int[nWin][m];
        double smoothPen = 12.0 + 28.0 * perc; // higher for drums, looser for rubato
        double pullPen = 2.0 + 4.0 * perc;
        for (int w = 0; w < nWin; w++) {
            float maxC = 1e-6f;
            for (int k = lo; k <= hi; k++) if (comb[w][k] > maxC) maxC = comb[w][k];
            double wt = winWeight[w] > 0 ? 1.0 : 0.0;
            for (int i = 0; i < m; i++) {
                int lag = lo + i;
                double r0 = Math.log(lag / (double) p0);
                double emit = wt * (comb[w][lag] / maxC) - pullPen * r0 * r0;
                if (w == 0) { next[i] = emit; back[w][i] = i; }
                else {
                    double best = -1e18;
                    int bestJ = i;
                    int jLo = Math.max(0, i - 6), jHi = Math.min(m - 1, i + 6);
                    for (int j = jLo; j <= jHi; j++) {
                        double dr = Math.log(lag / (double) (lo + j));
                        double v = dp[j] - smoothPen * dr * dr;
                        if (v > best) { best = v; bestJ = j; }
                    }
                    next[i] = emit + best;
                    back[w][i] = bestJ;
                }
            }
            double[] tmp = dp; dp = next; next = tmp;
        }
        int end = 0;
        for (int i = 1; i < m; i++) if (dp[i] > dp[end]) end = i;
        float[] curve = new float[nWin];
        for (int w = nWin - 1; w >= 0; w--) { curve[w] = lo + end; end = back[w][end]; }
        return curve;
    }

    /** 0..1 fraction of active windows whose local tempogram stays tightly locked to p0 (+-3%). */
    private static float tempoSteadiness(float[][] comb, float[] winWeight, int p0, int nWin) {
        double matched = 0, total = 0;
        int tol = Math.max(2, (int) Math.round(p0 * 0.035));
        int lo = Math.max(MIN_LAG, (int) Math.round(p0 * 0.78)), hi = Math.min(MAX_LAG, (int) Math.round(p0 * 1.25));
        for (int w = 0; w < nWin; w++) {
            if (winWeight[w] <= 0) continue;
            int bestK = p0;
            for (int k = lo; k <= hi; k++) if (comb[w][k] > comb[w][bestK]) bestK = k;
            total += 1.0;
            if (Math.abs(bestK - p0) <= tol) matched += 1.0;
        }
        if (total < 3) return 0.5f;
        double frac = matched / total; // ~0.8-1.0 for steady grooves, ~0.2-0.5 for rubato
        return (float) Math.max(0.0, Math.min(1.0, (frac - 0.35) / 0.50));
    }

    /** Tempo-adaptive dynamic programming beat tracker using precomputed log table and reusable buffers. */
    private static double[] trackDP(float[] obs, float[] rms, float maxRms, float[] localP, int p0, int win, int hop, int nFrames, float tight, float steady, double[] best, int[] back) {
        double mean = 0;
        int active = 0;
        for (int i = 0; i < nFrames; i++) if (rms[i] > maxRms * 0.05f) { mean += obs[i]; active++; }
        mean = active > 0 ? mean / active : 1.0;

        double loMul = 0.66 + 0.18 * steady;
        double hiMul = 1.44 - 0.26 * steady;
        double penScale = tight * mean;
        int nWin = localP.length;
        for (int i = 0; i < nFrames; i++) {
            double wf = (i - win * 0.5) / hop;
            int w0 = Math.max(0, Math.min(nWin - 1, (int) Math.floor(wf)));
            int w1 = Math.min(nWin - 1, w0 + 1);
            double frac = Math.max(0.0, Math.min(1.0, wf - w0));
            double p = localP[w0] * (1.0 - frac) + localP[w1] * frac;
            double logP = Math.log(p);
            int dLo = Math.max(12, (int) Math.round(p * loMul));
            int dHi = Math.min(MAX_LAG * 2, (int) Math.round(p * hiMul));
            double top = 0;
            int prev = -1;
            int jMin = Math.max(0, i - dHi), jMax = i - dLo;
            for (int j = jMin; j <= jMax; j++) {
                double r = LOG[i - j] - logP;
                double v = best[j] - penScale * r * r;
                if (prev < 0 || v > top) { top = v; prev = j; }
            }
            best[i] = obs[i] + (prev >= 0 ? top : 0);
            back[i] = prev;
        }
        int lastActive = nFrames - 1;
        while (lastActive > p0 && rms[lastActive] < maxRms * 0.04f) lastActive--;
        int end = lastActive;
        for (int i = Math.max(0, lastActive - (int) (p0 * 1.5)); i <= lastActive; i++)
            if (best[i] > best[end]) end = i;

        int[] rev = new int[nFrames / Math.max(1, p0 / 2) + 8];
        int n = 0;
        for (int i = end; i >= 0 && n < rev.length; i = back[i]) rev[n++] = i;
        double[] t = new double[n];
        for (int i = 0; i < n; i++) t[i] = rev[n - 1 - i] * DT;
        return t;
    }

    /** Cleans beatless intro/outro drift by anchoring on confident beats and extending smoothly. */
    private static double[] extendGrid(double[] t, float[] obs, double firstT, double lastT, double fallbackBeat) {
        int n = t.length;
        if (n < 4) return uniform(firstT, lastT, fallbackBeat);
        double[] val = new double[n];
        double sum = 0;
        for (int i = 0; i < n; i++) { val[i] = localMax(obs, t[i], 2); sum += val[i]; }
        double thr = 0.28 * (sum / n);
        // Find first/last stretch of 3 confident beats so beatless intros don't pull the grid
        int lo = 0;
        while (lo + 2 < n && !(val[lo] > thr && val[lo + 1] > thr && val[lo + 2] > thr)) lo++;
        if (lo > n / 3) lo = 0;
        int hi = n - 1;
        while (hi - 2 > lo && !(val[hi] > thr && val[hi - 1] > thr && val[hi - 2] > thr)) hi--;
        if (hi < n * 2 / 3) hi = n - 1;

        int m = hi - lo + 1;
        double[] core = new double[m];
        for (int i = 0; i < m; i++) core[i] = t[lo + i];
        // Gentle 3-point smoothing (keeps tempo drift while cutting single-frame jitter)
        double[] sm = core.clone();
        for (int i = 1; i + 1 < m; i++) sm[i] = 0.6 * core[i] + 0.2 * (core[i - 1] + core[i + 1]);

        double beatStart = medianStep(sm, 0, Math.min(m, 12), fallbackBeat);
        double beatEnd = medianStep(sm, Math.max(0, m - 12), m, fallbackBeat);
        int before = (int) Math.max(0, Math.ceil((sm[0] - firstT) / beatStart));
        int after = 2 + (int) Math.max(0, Math.ceil((lastT - sm[m - 1]) / beatEnd));
        double[] out = new double[before + m + after];
        for (int i = 0; i < before; i++) out[i] = sm[0] - (before - i) * beatStart;
        System.arraycopy(sm, 0, out, before, m);
        for (int i = 0; i < after; i++) out[before + m + i] = sm[m - 1] + (i + 1) * beatEnd;
        return out;
    }

    private static double[] halfShift(double[] g, double firstT, double lastT) {
        if (g.length < 3) return g;
        double[] mid = new double[g.length - 1];
        for (int i = 0; i < mid.length; i++) mid[i] = 0.5 * (g[i] + g[i + 1]);
        double step0 = g[1] - g[0], step1 = g[g.length - 1] - g[g.length - 2];
        int before = mid[0] > firstT ? 1 : 0, after = mid[mid.length - 1] < lastT ? 2 : 1;
        double[] out = new double[before + mid.length + after];
        if (before > 0) out[0] = mid[0] - step0;
        System.arraycopy(mid, 0, out, before, mid.length);
        for (int i = 0; i < after; i++) out[before + mid.length + i] = mid[mid.length - 1] + (i + 1) * step1;
        return out;
    }

    private static double[] uniform(double firstT, double lastT, double step) {
        int n = Math.max(3, (int) Math.ceil((lastT - firstT) / step) + 3);
        double[] out = new double[n];
        for (int i = 0; i < n; i++) out[i] = firstT + i * step;
        return out;
    }

    private static double medianStep(double[] t, int a, int b, double fallback) {
        int n = b - a - 1;
        if (n <= 0) return fallback;
        double[] d = new double[n];
        for (int i = 0; i < n; i++) d[i] = t[a + i + 1] - t[a + i];
        Arrays.sort(d);
        double m = d[n / 2];
        return m > 0.2 && m < 1.5 ? m : fallback;
    }

    /** Phase alignment score (on-beat vs off-beat) at a fixed tempo: kick/snare alternation, bass, harmony, notes. */
    private static double phaseScore(double[] g, float[] oss, float[] kick, float[] snare, float[] harm,
                                     float[] bassNote, float[] noteOss, float[] rms, float maxRms, float perc) {
        int n = g.length, cnt = 0, cE = 0, cO = 0;
        double sum = 0, eK = 0, oK = 0, eS = 0, oS = 0;
        for (int i = 0; i + 1 < n; i++) {
            double t = g[i];
            int fi = (int) Math.round(t / DT);
            if (fi < 0 || fi >= rms.length || rms[fi] < maxRms * 0.06f) continue;
            double k = localMax(kick, t, 2), s = localMax(snare, t, 2);
            sum += 0.65 * localMax(oss, t, 2)
                 + (0.95 * perc + 0.30) * k
                 + (0.65 * perc) * s
                 + 0.70 * localMax(harm, t, 3)
                 + 0.65 * localMax(bassNote, t, 2)
                 + 0.35 * localMax(noteOss, t, 2);
            if ((i & 1) == 0) { eK += k; eS += s; cE++; } else { oK += k; oS += s; cO++; }
            cnt++;
        }
        if (cnt < 2) return -1e9;
        double alt = 0;
        if (cE > 0 && cO > 0) {
            eK /= cE; oK /= cO; eS /= cE; oS /= cO;
            double a = Math.max(0.0, (eK - oK) * (oS - eS)) + Math.max(0.0, (oK - eK) * (eS - oS));
            alt = 1.20 * perc * Math.sqrt(a);
        }
        return sum / cnt + alt;
    }

    /** Scores a candidate beat grid across tempos: tempogram strength, on-beat energy, octave & 3/2 disambiguation. */
    private static double scoreGrid(double[] g, double tempStr, float[] oss, float[] kick, float[] snare, float[] harm,
                                    float[] bassNote, float[] rms, float maxRms, float perc, List<Note> notes) {
        int n = g.length;
        if (n < 6) return -1e9;
        double onOss = 0, offOss = 0, offThird = 0, onKick = 0, offKick = 0, onSnare = 0, offSnare = 0;
        double onHarm = 0, onBass = 0, offBass = 0;
        double evenOss = 0, oddOss = 0, evenKick = 0, oddKick = 0, evenSnare = 0, oddSnare = 0;
        int cnt = 0, cEven = 0, cOdd = 0;
        for (int i = 0; i + 1 < n; i++) {
            double t = g[i], dt = g[i + 1] - t, m = t + 0.5 * dt;
            int fi = (int) Math.round(t / DT);
            if (fi < 0 || fi >= rms.length || rms[fi] < maxRms * 0.06f) continue;
            double o = localMax(oss, t, 2), om = localMax(oss, m, 2);
            double o3 = 0.5 * (localMax(oss, t + dt / 3.0, 2) + localMax(oss, t + 2.0 * dt / 3.0, 2));
            double k = localMax(kick, t, 2), km = localMax(kick, m, 2);
            double s = localMax(snare, t, 2), sm = localMax(snare, m, 2);
            double h = localMax(harm, t, 3);
            double b = localMax(bassNote, t, 2), bm = localMax(bassNote, m, 2);
            onOss += o; offOss += om; offThird += o3;
            onKick += k; offKick += km;
            onSnare += s; offSnare += sm;
            onHarm += h; onBass += b; offBass += bm;
            if ((i & 1) == 0) { evenOss += o; evenKick += k; evenSnare += s; cEven++; }
            else { oddOss += o; oddKick += k; oddSnare += s; cOdd++; }
            cnt++;
        }
        if (cnt < 4 || cEven < 2 || cOdd < 2) return -1e9;
        onOss /= cnt; offOss /= cnt; offThird /= cnt;
        onKick /= cnt; offKick /= cnt;
        onSnare /= cnt; offSnare /= cnt;
        onHarm /= cnt; onBass /= cnt; offBass /= cnt;
        evenOss /= cEven; oddOss /= cOdd;
        evenKick /= cEven; oddKick /= cOdd;
        evenSnare /= cEven; oddSnare /= cOdd;

        // 1. On-beat energy + tempogram periodicity (gentle weighting so 2T cherry-picking doesn't dominate)
        double beatEnergy = 0.45 * onOss + (0.35 * perc + 0.10) * onKick + (0.35 * perc) * onSnare
                          + 0.15 * onHarm + 0.15 * onBass;
        double tempBonus = 1.25 * Math.sqrt(tempStr);

        double step = medianStep(g, 0, n, 0.5);
        double bpm = 60.0 / step;

        // 2. 3/2-lag (0.67x) detector: at 1.5*T, true beats land on 1/3 and 2/3 of each interval (offThird / onOss > 0.6)
        double thirdRatio = offThird / (onOss + 1e-6);
        double thirdPen = 3.20 * Math.max(0.0, thirdRatio - 0.52);

        // 3. Half-tempo (0.5x) detector: only active when 2*bpm is still a plausible tapping tempo (<= 185 BPM)
        double dblPlausible = Math.max(0.0, Math.min(1.0, (190.0 - 2.0 * bpm) / 45.0));
        double halfRatio = offOss / (onOss + 1e-6);
        double halfPen = dblPlausible * (
                1.80 * Math.max(0.0, halfRatio - 0.50)
              + (offSnare > onSnare * 0.70 ? 1.10 * perc * (offSnare - onSnare * 0.70) : 0.0)
              + (offKick > onKick * 0.70 ? 0.90 * perc * (offKick - onKick * 0.70) : 0.0)
              + (offBass > onBass * 0.65 ? 0.50 * (offBass - onBass * 0.65) : 0.0));

        // 4. Double-tempo (2.0x) detector: penalize strong even/odd drop, especially when bpm > 150
        double hiE = Math.max(evenOss, oddOss), loE = Math.min(evenOss, oddOss);
        double asym = (hiE - loE) / (hiE + 1e-6);
        double hiKick = Math.max(evenKick, oddKick), loKick = Math.min(evenKick, oddKick);
        double hiSnare = Math.max(evenSnare, oddSnare), loSnare = Math.min(evenSnare, oddSnare);
        // If one parity has neither strong kick nor strong snare nor strong oss, it's an empty 8th-note subdivision
        double dblPen = 1.60 * Math.max(0.0, asym - 0.30) * hiE
                      + (bpm > 155 ? 0.35 * Math.max(0.0, (hiKick - loKick) / (hiKick + 1e-6) - 0.45)
                                     * Math.max(0.0, (hiSnare - loSnare) / (hiSnare + 1e-6) - 0.45) : 0.0);

        // 5. Kick/snare alternation bonus: kick on one parity, snare on the other = classic backbeat at true tempo
        double alt = Math.max(0.0, (evenKick - oddKick) * (oddSnare - evenSnare))
                   + Math.max(0.0, (oddKick - evenKick) * (evenSnare - oddSnare));
        double altBonus = 0.45 * perc * Math.sqrt(alt);

        // 6. Note grid fit (helps drumless/piano/classical music)
        double noteFit = 0;
        if (notes != null && !notes.isEmpty()) {
            place(notes, g);
            double m4 = Charter.miss(notes, 4), m3 = Charter.miss(notes, 3);
            noteFit = (0.45 - 0.25 * perc) * (0.5 - Math.min(m4, m3 * 1.05));
        }

        // 7. Human tempo prior centered around 120 BPM (log-normal, breaks true 2:1 octave ties cleanly)
        double oct = Math.log(bpm / 120.0) / Math.log(2.0);
        double prior = -1.05 * oct * oct;
        if (bpm < 58 || bpm > 205) prior -= 0.8;

        return tempBonus + beatEnergy + altBonus + noteFit - thirdPen - halfPen - dblPen + prior;
    }

    private static double localMax(float[] a, double sec, int rad) {
        int c = (int) Math.round(sec / DT), n = a.length;
        float m = 0;
        for (int k = Math.max(0, c - rad); k <= Math.min(n - 1, c + rad); k++) if (a[k] > m) m = a[k];
        return m;
    }

    /** Extracts per-beat kick, snare, multi-scale audio chroma change, loudness, and crash for Beats.bars(). */
    private static BeatInfo beatFeatures(double[] beats, float[] kick, float[] snare, float[] chroma, int cFrames, float[] oss, float[] high, int nFrames, float perc) {
        int n = beats.length;
        float[] bk = new float[n], bs = new float[n], bh = new float[n], bl = new float[n], bc4 = new float[n];
        double[][] bc = new double[n][12];
        for (int b = 0; b < n; b++) {
            double t = beats[b];
            bk[b] = (float) localMax(kick, t, 3);
            bs[b] = (float) localMax(snare, t, 3);
            bl[b] = (float) localMax(oss, t, 3);
            bc4[b] = (float) localMax(high, t, 3);
            double tEnd = (b + 1 < n) ? beats[b + 1] : t + (b > 0 ? t - beats[b - 1] : 0.5);
            int c0 = Math.max(0, Math.min(cFrames - 1, (int) Math.round(t / (2 * DT))));
            int c1 = Math.max(c0 + 1, Math.min(cFrames, (int) Math.round(tEnd / (2 * DT))));
            for (int f = c0; f < c1; f++) {
                int off = f * 12;
                for (int p = 0; p < 12; p++) bc[b][p] += chroma[off + p];
            }
            double inv = 1.0 / (c1 - c0);
            for (int p = 0; p < 12; p++) bc[b][p] *= inv;
        }
        for (int b = 1; b < n; b++) {
            double d1 = apart(bc[b - 1], bc[b]);
            double d2 = (b >= 2 && b + 1 < n) ? apart(sum2(bc[b - 2], bc[b - 1]), sum2(bc[b], bc[b + 1])) : d1;
            double d4 = (b >= 4 && b + 3 < n) ? apart(sum4(bc, b - 4), sum4(bc, b)) : d2;
            bh[b] = (float) (0.30 * d1 + 0.40 * d2 + 0.30 * d4);
        }
        return new BeatInfo(bk, bs, bh, bl, bc4, perc);
    }

    private static double[] sum2(double[] a, double[] b) {
        double[] o = new double[12];
        for (int i = 0; i < 12; i++) o[i] = a[i] + b[i];
        return o;
    }

    private static double[] sum4(double[][] c, int from) {
        double[] o = new double[12];
        for (int k = 0; k < 4; k++) for (int i = 0; i < 12; i++) o[i] += c[from + k][i];
        return o;
    }

    private static double[] follow(float[] env, int period, double first, double last, int pad) {
        int len = env.length;
        float mean = 0;
        for (float v : env) mean += v / len;
        double[] best = new double[len];
        int[] back = new int[len];
        for (int i = 0; i < len; i++) {
            double top = 0;
            back[i] = -1;
            for (int j = i - period * 2; j <= i - period / 2; j++) {
                if (j < 0) continue;
                double r = Math.log((i - j) / (double) period), v = best[j] - 60 * mean * r * r * 4;
                if (v > top) { top = v; back[i] = j; }
            }
            best[i] = env[i] + top;
        }
        int end = len - 1;
        for (int i = Math.max(0, len - period - pad); i < len; i++) if (best[i] > best[end]) end = i;
        int n = 0;
        int[] chain = new int[len / Math.max(1, period / 2) + 2];
        for (int i = end; i >= 0 && n < chain.length; i = back[i]) chain[n++] = i;
        double[] t = new double[n];
        for (int i = 0; i < n; i++) t[i] = first + (chain[n - 1 - i] - pad) * STEP;
        double[] even = t.clone();
        for (int i = 1; i + 1 < n; i++) even[i] = t[i] / 2 + (t[i - 1] + t[i + 1]) / 4;
        double beat = period * STEP;
        int before = n == 0 ? 0 : (int) Math.max(0, Math.ceil((even[0] - first) / beat)), after = 3 + (n == 0 ? (int) ((last - first) / beat) : (int) Math.max(0, (last - even[n - 1]) / beat));
        double[] out = new double[before + n + after];
        for (int i = 0; i < out.length; i++)
            out[i] = i < before ? even[0] - (before - i) * beat : i < before + n ? even[i - before] : (n == 0 ? first : even[n - 1]) + (i - before - n + (n == 0 ? 0 : 1)) * beat;
        return out;
    }

    /** Candidate beat lengths in frames, 40 to 220 beats a minute (notes-only). */
    private static List<Integer> periods(float[] env) {
        float mean = 0;
        for (float v : env) mean += v / env.length;
        int lo = 27, hi = 150, len = env.length;
        double[] ac = new double[hi * 4 + 4];
        for (int lag = lo - 2; lag < ac.length && lag < len; lag++) {
            double s = 0;
            for (int i = lag; i < len; i++) s += (env[i] - mean) * (env[i - lag] - mean);
            ac[lag] = s / (len - lag * 0.5);
        }
        final double[] score = new double[hi + 1];
        List<Integer> out = new ArrayList<>();
        for (int lag = lo; lag <= hi; lag++) {
            double octave = Math.log(lag / 52.0) / Math.log(2);
            score[lag] = (peak(ac, lag) + 0.5 * peak(ac, lag * 2) + 0.25 * peak(ac, lag * 4)) * Math.exp(-0.5 * octave * octave / 0.8);
        }
        for (int lag = lo; lag <= hi; lag++)
            if ((lag == lo || score[lag] >= score[lag - 1]) && (lag == hi || score[lag] > score[lag + 1])) out.add(lag);
        Collections.sort(out, new Comparator<Integer>() { @Override public int compare(Integer a, Integer b) { return Double.compare(score[b], score[a]); } });
        if (out.isEmpty()) out.add(50);
        return new ArrayList<>(out.subList(0, Math.min(12, out.size())));
    }

    private static double peak(double[] a, int i) { return Math.max(a[i], Math.max(a[i - 1], i + 1 < a.length ? a[i + 1] : 0)); }

    /** Gives every note its place on the grid. */
    public static void place(List<Note> notes, double[] beats) {
        for (Note n : notes) { n.beat = at(n.start, beats); n.beatEnd = Math.max(n.beat, at(n.end, beats)); }
    }

    /**
     * The beats that begin a bar: fuses audio kick/snare/chroma evidence (when available) with note bass/accent/harmony
     * using a Viterbi bar-pointer over 4/4 and 3/4 (allowing genuine mid-song bar shifts or meter changes).
     */
    public static int[] bars(List<Note> notes, double[] beats) {
        int n = beats.length;
        if (n <= 1) return new int[]{0};
        double[] nAccent = new double[n], nBass = new double[n];
        double[][] nChroma = new double[n][12];
        double loud = 1e-9;
        if (notes != null && !notes.isEmpty()) {
            for (Note x : notes) loud += x.loud / notes.size();
            for (Note x : notes) {
                int b = (int) Math.rint(x.beat);
                if (b < 0 || b >= n) continue;
                if (Math.abs(x.beat - b) < 0.14) {
                    double w = x.loud / loud * (0.5 + Math.min(2, x.beatEnd - x.beat) / 2);
                    nAccent[b] += w * (x.pitch < 52 ? 1.2 : 0.45);
                    if (x.pitch < 55) nBass[b] += w;
                }
                for (int k = (int) Math.max(0, Math.floor(x.beat + 0.1)); k < n && k < x.beatEnd - 0.1; k++)
                    nChroma[k][x.pitch % 12] += Math.min(1, x.beatEnd - k) * (x.pitch < 60 ? 1 : 0.6);
            }
        }
        double[] nHarm = new double[n];
        for (int b = 1; b < n; b++) {
            double d1 = apart(nChroma[b - 1], nChroma[b]);
            double d2 = (b >= 2 && b + 1 < n) ? apart(sum2(nChroma[b - 2], nChroma[b - 1]), sum2(nChroma[b], nChroma[b + 1])) : d1;
            nHarm[b] = 0.45 * d1 + 0.55 * d2;
        }
        zScore(nAccent); zScore(nBass); zScore(nHarm);

        BeatInfo info = AUDIO_INFO.get(beats);
        double[] bass = new double[n], snare = new double[n], harm = new double[n], acc = new double[n], crash = new double[n];
        if (info != null && info.kick.length == n) {
            double[] ak = toDouble(info.kick), as = toDouble(info.snare), ah = toDouble(info.harm), al = toDouble(info.loud), ac = toDouble(info.crash);
            zScore(ak); zScore(as); zScore(ah); zScore(al); zScore(ac);
            double p = info.perc;
            for (int b = 0; b < n; b++) {
                bass[b] = (0.65 * p + 0.30) * ak[b] + (0.70 - 0.35 * p) * nBass[b];
                snare[b] = (0.85 * p + 0.15) * as[b];
                harm[b] = 0.65 * ah[b] + 0.35 * nHarm[b];
                acc[b] = 0.55 * al[b] + 0.45 * nAccent[b];
                crash[b] = Math.max(0.0, ac[b] - 0.8); // only strong cymbal crashes / bright bar-1 bursts
            }
        } else {
            for (int b = 0; b < n; b++) {
                bass[b] = nBass[b];
                snare[b] = 0;
                harm[b] = nHarm[b];
                acc[b] = nAccent[b];
            }
        }

        // States 0..3 = 4/4 positions 0..3; states 4..6 = 3/4 positions 0..2
        final int S = 7;
        double[] dp = new double[S], next = new double[S];
        int[][] back = new int[n][S];
        double slipPen = 20.0, meterPen = 32.0;
        for (int b = 0; b < n; b++) {
            double[] emit = {
                1.00 * bass[b] + 1.50 * harm[b] + 0.45 * acc[b] - 0.65 * snare[b],          // 4/4 beat 1
                0.85 * snare[b] - 0.55 * harm[b] - 0.40 * bass[b],                         // 4/4 beat 2
                0.45 * bass[b] + 0.15 * harm[b] - 0.45 * snare[b],                         // 4/4 beat 3
                0.85 * snare[b] - 0.55 * harm[b] - 0.40 * bass[b],                         // 4/4 beat 4
                1.00 * bass[b] + 1.50 * harm[b] + 0.45 * acc[b] - 0.50 * snare[b] - 0.18,  // 3/4 beat 1
                0.40 * snare[b] - 0.45 * harm[b] - 0.35 * bass[b] - 0.18,                  // 3/4 beat 2
                0.40 * snare[b] - 0.45 * harm[b] - 0.35 * bass[b] - 0.18                   // 3/4 beat 3
            };
            if (b == 0) {
                for (int s = 0; s < S; s++) { dp[s] = emit[s]; back[0][s] = s; }
            } else {
                for (int s = 0; s < S; s++) {
                    int m = s < 4 ? 4 : 3, base = s < 4 ? 0 : 4, pos = s - base;
                    int normalPrev = base + (pos + m - 1) % m;
                    double best = dp[normalPrev];
                    int bestPrev = normalPrev;
                    for (int p = 0; p < S; p++) {
                        if (p == normalPrev) continue;
                        double pen = ((p < 4) == (s < 4)) ? slipPen : meterPen;
                        double v = dp[p] - pen;
                        if (v > best) { best = v; bestPrev = p; }
                    }
                    next[s] = best + emit[s];
                    back[b][s] = bestPrev;
                }
                double[] tmp = dp; dp = next; next = tmp;
            }
        }
        int cur = 0;
        for (int s = 1; s < S; s++) if (dp[s] > dp[cur]) cur = s;
        int[] state = new int[n];
        for (int b = n - 1; b >= 0; b--) { state[b] = cur; cur = back[b][cur]; }
        int count = 0;
        for (int b = 0; b < n; b++) if (state[b] == 0 || state[b] == 4) count++;
        if (count == 0) return new int[]{0};
        int[] out = new int[count];
        for (int b = 0, k = 0; b < n; b++) if (state[b] == 0 || state[b] == 4) out[k++] = b;
        return out;
    }

    private static double[] toDouble(float[] a) {
        double[] o = new double[a.length];
        for (int i = 0; i < a.length; i++) o[i] = a[i];
        return o;
    }

    private static void zScore(double[] a) {
        int n = a.length;
        double mu = 0, v = 0;
        for (double x : a) mu += x / n;
        for (double x : a) v += (x - mu) * (x - mu) / n;
        double sd = Math.sqrt(v);
        if (sd < 1e-6) { Arrays.fill(a, 0); return; }
        for (int i = 0; i < n; i++) a[i] = Math.max(-2.5, Math.min(3.5, (a[i] - mu) / sd));
    }

    /** 0 for the same harmony, 1 for nothing in common. */
    private static double apart(double[] a, double[] b) {
        double x = 1e-9, y = 1e-9, s = 0;
        for (int i = 0; i < a.length; i++) { x += a[i] * a[i]; y += b[i] * b[i]; s += a[i] * b[i]; }
        return x < 1e-6 || y < 1e-6 ? 0.5 : 1 - s / Math.sqrt(x * y);
    }

    private static double at(double t, double[] beats) {
        int i = Arrays.binarySearch(beats, t);
        if (i < 0) i = -i - 2;
        i = Math.max(0, Math.min(beats.length - 2, i));
        return i + (t - beats[i]) / Math.max(1e-3, beats[i + 1] - beats[i]);
    }
}
