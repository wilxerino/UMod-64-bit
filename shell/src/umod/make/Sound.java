package umod.make;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.CancellationException;

/** Decodes whatever audio the phone can play to one channel at Listen.RATE. */
final class Sound {
    /** Longer recordings are cut off here. */
    static final int MAX_SECONDS = 600;
    private static final int TAPS = 24, PHASES = 256; // of the low-pass that comes with changing the rate

    private float[] out;
    private int count;
    private float[] buf = new float[0];  // reusable mix buffer: [0..tailLen) is leftover tail, [tailLen..tailLen+n) is new packet
    private int tailLen;
    private double pos;                  // of the next output sample in buf
    private int rate, lastCh;
    private float[] share;
    private float shareSum;
    private float[][] filter;

    private Sound(int expected) { out = new float[expected]; }

    static float[] read(File f, Listen.Progress progress) throws IOException {
        MediaExtractor in = new MediaExtractor();
        MediaCodec codec = null;
        try {
            try { in.setDataSource(f.getPath()); }
            catch (IOException e) { throw new IOException("This file type cannot be read", e); }
            MediaFormat format = null;
            for (int i = 0; i < in.getTrackCount() && format == null; i++) {
                MediaFormat t = in.getTrackFormat(i);
                String mime = t.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { format = t; in.selectTrack(i); }
            }
            if (format == null) throw new IOException("There is no sound in this file");
            long total = format.containsKey(MediaFormat.KEY_DURATION) ? Math.min(MAX_SECONDS * 1000000L, format.getLong(MediaFormat.KEY_DURATION)) : 0;
            try { codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)); }
            catch (IOException e) { throw new IOException("This phone cannot decode the file", e); }
            codec.configure(format, null, null, 0);
            codec.start();
            int expected = (int) Math.min(MAX_SECONDS * Listen.RATE, total > 0 ? total * Listen.RATE / 1000000L + Listen.RATE / 2 : 60L * Listen.RATE);
            Sound s = new Sound(Math.max(Listen.RATE, expected)); // tightly sized from duration to avoid doubling long songs
            s.decode(in, codec, format, total, progress);
            if (s.count < Listen.RATE) throw new IOException("This recording is too short");
            return s.count == s.out.length ? s.out : Arrays.copyOf(s.out, s.count);
        } catch (CancellationException e) { throw e; // is an IllegalStateException too
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException e) { // how MediaCodec reports formats and data it cannot handle
            throw new IOException("This phone cannot decode the file", e);
        } finally {
            if (codec != null) codec.release();
            in.release();
        }
    }

    private void decode(MediaExtractor in, MediaCodec codec, MediaFormat format, long total, Listen.Progress progress) throws IOException {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean fed = false;
        int idle = 0;
        while (count < MAX_SECONDS * Listen.RATE) {
            int i = fed ? -1 : codec.dequeueInputBuffer(0);
            if (i >= 0) {
                int size = in.readSampleData(codec.getInputBuffer(i), 0);
                fed = size < 0;
                codec.queueInputBuffer(i, 0, Math.max(0, size), fed ? 0 : in.getSampleTime(), fed ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                in.advance();
            }
            int o = codec.dequeueOutputBuffer(info, 5000);
            if (o < 0) {
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = codec.getOutputFormat();
                else if (++idle > 1000) throw new IOException("This phone cannot decode the file");
                if (!progress.at(done(total))) throw new CancellationException();
                continue;
            }
            idle = 0;
            ByteBuffer b = codec.getOutputBuffer(o).order(ByteOrder.nativeOrder());
            b.limit(info.offset + info.size).position(info.offset);
            add(b, format);
            codec.releaseOutputBuffer(o, false);
            if (!progress.at(done(total))) throw new CancellationException();
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
        }
    }

    private float done(long total) { return total > 0 ? Math.min(1, count * 1e6f / Listen.RATE / total) : 0; }

    private void add(ByteBuffer b, MediaFormat format) throws IOException {
        int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), now = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int kind = format.containsKey("pcm-encoding") ? format.getInteger("pcm-encoding") : AudioFormat.ENCODING_PCM_16BIT;
        int bytes = kind == AudioFormat.ENCODING_PCM_FLOAT || kind == 22 ? 4 : kind == 21 ? 3 : kind == AudioFormat.ENCODING_PCM_16BIT ? 2 : 0; // 21, 22: 24 and 32 bit, API 31
        if (bytes == 0) throw new IOException("This kind of recording cannot be read");
        if (channels < 1 || channels > 32 || now < 4000 || now > 768000) throw new IOException("This kind of recording cannot be read");
        if (now != rate) { rate = now; filter(); pos = 0; tailLen = 0; }
        int n = b.remaining() / (bytes * channels), total = tailLen + n;
        if (buf.length < total) buf = Arrays.copyOf(buf, Math.max(total, buf.length * 2));
        if (channels != lastCh) {
            lastCh = channels;
            share = new float[channels];
            shareSum = 0;
            for (int c = 0; c < channels; c++) shareSum += share[c] = channels < 6 ? 1 : c == 2 ? 1.4f : c == 3 ? 0 : c < 2 ? 1 : 0.7f;
        }
        float invAll = 1f / shareSum;
        for (int i = 0; i < n; i++) {
            float sum = 0;
            for (int c = 0; c < channels; c++) {
                float v;
                switch (bytes) {
                    case 2: v = b.getShort() / 32768f; break;
                    case 3: v = ((b.get() & 255) << 8 | (b.get() & 255) << 16 | b.get() << 24) / 2147483648f; break;
                    default: v = kind == 22 ? b.getInt() / 2147483648f : b.getFloat();
                }
                if (v >= -8 && v <= 8) sum += v * share[c]; // leaves out NaN and infinity
            }
            buf[tailLen + i] = sum * invAll;
        }
        double step = rate / (double) Listen.RATE;
        int r = reach();
        for (; pos + r + 1 < total; pos += step) {
            int at = (int) pos;
            float[] w = filter[(int) ((pos - at) * PHASES)];
            float s = 0;
            for (int k = 0, from = at - r; k < w.length; k++) if (from + k >= 0) s += buf[from + k] * w[k];
            if (count == out.length) out = Arrays.copyOf(out, Math.min(MAX_SECONDS * Listen.RATE, out.length + Math.max(out.length / 4, 30 * Listen.RATE)));
            if (count == out.length) return;
            out[count++] = s;
        }
        int drop = Math.min(total, Math.max(0, (int) pos - r));
        tailLen = total - drop;
        if (drop > 0 && tailLen > 0) System.arraycopy(buf, drop, buf, 0, tailLen);
        pos -= drop;
    }

    /** Input samples to either side of an output sample that the filter looks at. */
    private int reach() { return filter[0].length / 2; }

    /** Windowed sinc, cut off below half of the lower rate. */
    private void filter() {
        double cut = 0.92 * Math.min(1, Listen.RATE / (double) rate);
        int half = (int) Math.ceil(TAPS / 2 / cut);
        filter = new float[PHASES][2 * half + 1];
        for (int p = 0; p < PHASES; p++) {
            double sum = 0;
            for (int k = 0; k <= 2 * half; k++) {
                double t = k - half - p / (double) PHASES, a = Math.PI * t * cut;
                double w = Math.abs(t) > half ? 0 : 0.5 + 0.5 * Math.cos(Math.PI * t / half);
                sum += filter[p][k] = (float) ((Math.abs(a) < 1e-9 ? 1 : Math.sin(a) / a) * w);
            }
            for (int k = 0; k <= 2 * half; k++) filter[p][k] /= sum;
        }
    }
}
