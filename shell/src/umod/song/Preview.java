package umod.song;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import umod.make.Charter;

/**
 * Plays the start of a song's real chart with the game's own instrument samples. See tools/song_index.py for the format.
 * All notes are mixed here into one AudioTrack: Android allows an app 40 tracks, and the engine's own sound pool needs
 * them. The track only exists while a preview sounds.
 */
public final class Preview {
    private static final int MAX_MS = 45000, RATE = 44100, BLOCK = 1024, VOICES = 48, SAMPLE_MAX = RATE * 3, FADE = 2048, GAP_MS = 1800;
    private static final long CACHE_MAX = 24L << 20; // samples, two bytes each
    private static final Pattern ITEM = Pattern.compile("(\\d+)<([^>]*)>|([^,;<>]+)"), NOTE = Pattern.compile("^\\(?([^\\[()]*)\\)?\\[(.*)\\]$");

    private static final class Note implements Comparable<Note> {
        int at;
        String sample;
        float gain;
        @Override public int compareTo(Note o) { return at - o.at; }
    }

    private static final class Voice {
        final short[] pcm;
        final float gain;
        int pos; // negative: starts later in this block
        Voice(short[] pcm, float gain, int pos) { this.pcm = pcm; this.gain = gain; this.pos = pos; }
    }

    private final Context ctx;
    private final Handler h;
    private final Map<String, short[]> samples = new HashMap<>();
    private long cached;
    private MediaCodec codec;
    private int codecRate, codecChannels;
    private volatile int turn;
    private volatile float volume = 0.7f;
    private volatile long beatStart;
    private volatile float beatMs;

    public Preview(Context c) {
        ctx = c.getApplicationContext();
        HandlerThread t = new HandlerThread("umod-preview", android.os.Process.THREAD_PRIORITY_AUDIO);
        t.start();
        h = new Handler(t.getLooper());
    }

    public void volume(float v) { volume = v; }

    /** Told on the main thread whenever what() changed. */
    public Runnable changed;
    private Object what;

    /** The song or search result last given to play, null after stop. Main thread. */
    public Object what() { return what; }

    private void what(Object o) { what = o; if (changed != null) changed.run(); }

    private interface Source { List<Note> notes() throws IOException, JSONException; }

    public void play(final Song s) { play(s, new Source() { @Override public List<Note> notes() throws IOException, JSONException { return parse(s); } }); }

    /** Plays notes that are no song yet, on the piano. @param key what() while it plays */
    public void play(Object key, final List<umod.make.Note> notes) { play(key, new Source() { @Override public List<Note> notes() { return piano(notes); } }); }

    private void play(final Object key, final Source from) {
        final int mine = ++turn;
        beatMs = 0;
        h.removeCallbacksAndMessages(null);
        h.postDelayed(new Runnable() {
            @Override public void run() {
                if (mine != turn) return;
                try { render(from.notes(), mine); }
                catch (IOException | JSONException | RuntimeException e) { Log.w("umod", "no preview", e); }
            }
        }, 220);
        what(key);
    }

    /** Falls silent and gives the audio track back within a few hundredths of a second. */
    public void stop() {
        turn++;
        beatMs = 0;
        h.removeCallbacksAndMessages(null);
        what(null);
    }

    public void release() {
        stop();
        h.post(new Runnable() { @Override public void run() { closeCodec(); h.getLooper().quit(); } });
    }

    /** Milliseconds since the last beat of the playing preview and the beat length, or false when silent. */
    public boolean beat(float[] out) {
        float ms = beatMs;
        long t = SystemClock.uptimeMillis() - beatStart;
        if (ms <= 0 || t < 0) return false;
        out[0] = t % ms;
        out[1] = ms;
        return true;
    }

    /** Mixes and plays until another call of play or stop, over and over. */
    private void render(List<Note> notes, int mine) throws IOException {
        if (cached > CACHE_MAX) { samples.clear(); cached = 0; }
        for (Note n : notes) if (n.at < 2000) { if (mine != turn) return; sample(n.sample); }
        if (notes.isEmpty() || mine != turn) return;
        int buffer = Math.max(AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE / 4 * 2);
        AudioTrack track = new AudioTrack(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(), new AudioFormat.Builder().setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
                buffer, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
        try {
            List<Voice> voices = new ArrayList<>();
            float[] mix = new float[BLOCK];
            short[] out = new short[BLOCK];
            long end = frame(notes.get(notes.size() - 1).at + GAP_MS), at = 0;
            int next = 0, ahead = 0, written = 0;
            boolean started = false;
            while (mine == turn) {
                // One sample per block is decoded early, so a new one rarely has to be waited for
                while (ahead < notes.size() && notes.get(ahead).at < at * 1000 / RATE + 6000)
                    if (!samples.containsKey(notes.get(ahead++).sample)) { sample(notes.get(ahead - 1).sample); break; }
                for (; next < notes.size() && frame(notes.get(next).at) < at + BLOCK; next++) {
                    Note n = notes.get(next);
                    short[] pcm = sample(n.sample);
                    if (pcm.length == 0) continue;
                    if (voices.size() == VOICES) voices.remove(0);
                    voices.add(new Voice(pcm, n.gain * Math.min(1, 0.35f + n.at / 1500f), -(int) (frame(n.at) - at)));
                }
                java.util.Arrays.fill(mix, 0);
                for (int i = voices.size() - 1; i >= 0; i--) {
                    Voice v = voices.get(i);
                    for (int k = Math.max(0, -v.pos), stop = Math.min(BLOCK, v.pcm.length - v.pos); k < stop; k++) mix[k] += v.pcm[v.pos + k] * v.gain;
                    v.pos += BLOCK;
                    if (v.pos >= v.pcm.length) voices.remove(i);
                }
                for (int k = 0; k < BLOCK; k++) { // bends loud chords instead of clipping them
                    float x = mix[k] / 32768f;
                    out[k] = (short) (32767 * x / Math.sqrt(1 + x * x));
                }
                track.setVolume(volume);
                if (track.write(out, 0, BLOCK) < BLOCK) return;
                written += BLOCK;
                if (!started && written * 2 >= buffer - BLOCK * 2) {
                    started = true;
                    if (mine != turn) return;
                    track.play();
                    beatStart = SystemClock.uptimeMillis() + 60;
                    beatMs = pulse;
                    if (mine != turn) beatMs = 0; // stopped in between
                }
                at += BLOCK;
                if (at >= end) { at = 0; next = 0; ahead = 0; beatStart = SystemClock.uptimeMillis() + buffer * 500L / RATE; }
            }
            track.pause();
            track.flush();
        } finally { track.release(); }
    }

    private static long frame(int ms) { return (long) ms * RATE / 1000; }

    /** A decoded instrument sample, empty when the game has none of that name. */
    private short[] sample(String path) {
        short[] pcm = samples.get(path);
        if (pcm != null) return pcm;
        try (AssetFileDescriptor f = ctx.getAssets().openFd(path)) { pcm = decode(f); }
        catch (IOException | RuntimeException e) { // some charts name notes the game has no sample for
            closeCodec();
            pcm = new short[0];
        }
        samples.put(path, pcm);
        cached += pcm.length;
        return pcm;
    }

    /** To mono at RATE, at most SAMPLE_MAX long. One decoder serves all files of a format: creating one takes longest. */
    private short[] decode(AssetFileDescriptor f) throws IOException {
        MediaExtractor in = new MediaExtractor();
        try {
            in.setDataSource(f.getFileDescriptor(), f.getStartOffset(), f.getLength());
            MediaFormat format = in.getTrackFormat(0);
            in.selectTrack(0);
            int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE), channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            if (codec != null && (rate != codecRate || channels != codecChannels)) closeCodec();
            if (codec == null) {
                codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
                codec.configure(format, null, null, 0);
                codec.start();
                codecRate = rate;
                codecChannels = channels;
            } else codec.flush();
            short[] pcm = new short[SAMPLE_MAX * (rate / RATE + 1)];
            int n = 0, limit = (int) ((long) SAMPLE_MAX * rate / RATE), idle = 0;
            boolean fed = false;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (n < limit) {
                int i = fed ? -1 : codec.dequeueInputBuffer(0);
                if (i >= 0) {
                    int size = in.readSampleData(codec.getInputBuffer(i), 0);
                    fed = size < 0;
                    codec.queueInputBuffer(i, 0, Math.max(0, size), fed ? 0 : in.getSampleTime(), fed ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                    in.advance();
                }
                int o = codec.dequeueOutputBuffer(info, 2000);
                if (o < 0) { if (++idle > 500) throw new IOException("decoder stuck"); continue; }
                idle = 0;
                ShortBuffer b = codec.getOutputBuffer(o).order(ByteOrder.nativeOrder()).asShortBuffer();
                b.limit((info.offset + info.size) / 2).position(info.offset / 2);
                while (b.remaining() >= channels && n < limit) {
                    int sum = 0;
                    for (int c = 0; c < channels; c++) sum += b.get();
                    pcm[n++] = (short) (sum / channels);
                }
                codec.releaseOutputBuffer(o, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
            short[] out = new short[(int) ((long) n * RATE / rate)];
            for (int k = 0; k < out.length; k++) out[k] = pcm[(int) ((long) k * rate / RATE)];
            for (int k = Math.max(0, out.length - FADE); k < out.length; k++) out[k] = (short) (out[k] * (out.length - k) / FADE);
            return out;
        } finally { in.release(); }
    }

    private void closeCodec() {
        if (codec != null) codec.release();
        codec = null;
    }

    private float pulse;

    /** How loud imports play a key: the low samples are the loudest and would cover the tune. The same in umod.cpp. */
    private static float soft(int pitch) { return pitch < 48 ? 0.6f : pitch < 60 ? 0.75f : 1; }

    private List<Note> piano(List<umod.make.Note> in) {
        List<Note> out = new ArrayList<>();
        double from = in.get(0).start; // they are sorted
        float mean = 0;
        for (umod.make.Note n : in) mean += n.loud / in.size();
        for (umod.make.Note n : in) {
            if (n.start - from > MAX_MS / 1000.0) break;
            Note o = new Note();
            int p = n.pitch;
            while (p < 21) p += 12;
            while (p > 108) p -= 12;
            o.at = (int) Math.round((n.start - from) * 1000);
            o.sample = "res/music/piano/" + Charter.name(p) + ".mp3";
            o.gain = soft(p) * 0.4f * Math.max(0.5f, Math.min(1.5f, n.loud / Math.max(0.01f, mean)));
            out.add(o);
        }
        pulse = 0; // the logo rests
        return out;
    }

    private List<Note> parse(Song s) throws IOException, JSONException {
        JSONArray laps;
        try (InputStream in = s.chart != null ? new java.io.FileInputStream(s.chart) : ctx.getAssets().open("res/song/" + s.file + ".json")) {
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int k; (k = in.read(buf)) > 0; ) b.write(buf, 0, k);
            String text = b.toString("UTF-8");
            laps = new JSONObject(text.startsWith("\ufeff") ? text.substring(1) : text).getJSONArray("musics");
        }
        List<Note> out = new ArrayList<>();
        float clock = 0;
        for (int i = Math.min(s.lap, laps.length() - 1); i < laps.length() && clock < MAX_MS; i++) {
            JSONObject lap = laps.getJSONObject(i);
            JSONArray tracks = lap.getJSONArray("scores"), inst = lap.optJSONArray("instruments");
            float base = (float) lap.optDouble("baseBeats", 0.5);
            float beat = s.tempo != null ? 1000 : 1000 / (s.speed * base), end = 0; // imports are read in beats first
            if (out.isEmpty()) { pulse = beat; while (pulse < 380) pulse *= 2; }
            // The audition start is an item of the tile track; other tracks start at the same beat.
            float from = i == s.lap && s.item > 0 ? offset(tracks.getString(0), s.item) : 0;
            for (int t = 0; t < tracks.length(); t++) {
                String set = inst == null ? "piano" : inst.optString(t, "piano");
                end = Math.max(end, track(tracks.getString(t), set.isEmpty() ? "piano" : set, clock, from, beat, out));
            }
            clock = end;
        }
        if (s.tempo != null) {
            for (Note n : out) {
                n.at = time(s.tempo, n.at / 500f);
                String name = n.sample.substring(n.sample.lastIndexOf('/') + 1);
                n.gain *= name.indexOf('-') > 0 ? soft(0) : name.matches("#?[a-g]\\.mp3") ? soft(48) : 1;
            }
            pulse = 60000f / s.bpm;
            while (pulse > 0 && pulse < 380) pulse *= 2;
        }
        Collections.sort(out);
        while (s.tempo != null && !out.isEmpty() && out.get(out.size() - 1).at > MAX_MS) out.remove(out.size() - 1);
        // Chart time may start with silence; a preview should not.
        int lead = out.isEmpty() ? 0 : out.get(0).at;
        for (Note n : out) n.at -= lead;
        return out;
    }

    /** Milliseconds from the start to a tile row of an import. */
    private static int time(float[] tempo, float row) {
        float s = 0;
        for (int i = 0; ; i++) {
            float left = row - i * Charter.STEP;
            if (left <= Charter.STEP || i == tempo.length - 1) return Math.round((s + left / tempo[i]) * 1000);
            s += Charter.STEP / tempo[i];
        }
    }

    private static float offset(String track, int item) {
        Matcher m = ITEM.matcher(track);
        float t = 0;
        for (int i = 0; i < item && m.find(); i++) for (String p : (m.group(1) != null ? m.group(2) : m.group(3)).split("[,;]")) t += beats(p);
        return t;
    }

    /** Adds one track's notes and returns its end in ms. */
    private float track(String track, String set, float clock, float from, float beat, List<Note> out) {
        Matcher m = ITEM.matcher(track);
        float t = 0;
        while (m.find()) {
            for (String p : (m.group(1) != null ? m.group(2) : m.group(3)).split("[,;]")) {
                float len = beats(p), at = clock + (t - from) * beat;
                t += len;
                if (at < 0) continue;
                if (at > MAX_MS) return at;
                Matcher n = NOTE.matcher(p.trim());
                if (n.matches()) chord(n.group(1), set, at, len * beat, out);
            }
        }
        return clock + (t - from) * beat;
    }

    /** "." sounds together, "~" and "$" spread over the length, every other separator is a quick roll. */
    private void chord(String s, String set, float at, float len, List<Note> out) {
        String[] pitch = s.split("[.~$@%!^&]");
        boolean spread = s.indexOf('~') >= 0 || s.indexOf('$') >= 0, together = !spread && !s.matches(".*[@%!^&].*");
        float step = together ? 0 : spread ? len / pitch.length : 35, gain = together ? 0.55f / (float) Math.sqrt(pitch.length) : 0.45f;
        for (int i = 0; i < pitch.length; i++) {
            if (pitch[i].isEmpty() || pitch[i].equals("mute") || pitch[i].equals("empty")) continue;
            Note n = new Note();
            n.at = Math.round(at + i * step);
            n.sample = "res/music/" + set + "/" + pitch[i] + ".mp3";
            n.gain = gain + 0.12f;
            out.add(n);
        }
    }

    private static float beats(String token) {
        int a = token.indexOf('['), b = token.indexOf(']');
        float sum = 0;
        for (int i = a + 1, end = a < 0 ? token.length() : b; i < end; i++) {
            int k = token.charAt(i);
            k = k >= 'H' && k <= 'P' ? k - 'H' : k >= 'Q' && k <= 'Y' ? k - 'Q' : 99;
            if (k < 99) sum += 8f / (1 << k);
        }
        return sum;
    }
}
