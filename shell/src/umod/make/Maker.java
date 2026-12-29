package umod.make;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

/** The whole way from a file's contents to charts. Plain Java without Android, so the same code can be measured on a PC. */
public final class Maker {
    /** What is played, sorted, with beats. */
    public final List<Note> notes;
    /** Seconds of every beat. */
    public final double[] beats;
    /** Which of them begin a bar. */
    public final int[] bars;

    private Maker(List<Note> notes, double[] beats, int[] bars) { this.notes = notes; this.beats = beats; this.bars = bars; }

    public static Maker midi(byte[] file) throws IOException {
        Midi m = new Midi(file);
        if (m.notes.size() < 8) throw new IOException("This MIDI file is too short to play");
        double[] beats = m.beats;
        if (!m.onGrid()) { beats = Beats.find(m.notes); Beats.place(m.notes, beats); }
        int[] bars = Beats.bars(m.notes, beats);
        return new Maker(Parts.arrange(m.notes, m.parts, beats, bars), beats, bars);
    }

    /** @param audio mono at Listen.RATE @param listen umod/listen.bin @param voices umod/voices.bin */
    public static Maker sound(float[] audio, InputStream listen, InputStream voices, Listen.Progress progress) throws IOException {
        List<Note> notes = new Listen(listen).notes(audio, part(progress, 0, 0.8f));
        if (notes.size() < 8) throw new IOException("No notes were found in this recording");
        notes = Voices.sort(audio, notes, voices, part(progress, 0.8f, 1));
        check(progress);
        double[] beats = Beats.find(notes, audio);
        Beats.place(notes, beats);
        int[] bars = Beats.bars(notes, beats);
        check(progress);
        notes = Arranger.arrange(notes, beats, audio);
        check(progress);
        if (notes.isEmpty()) throw new IOException("No notes were found in this recording");
        return new Maker(notes, beats, bars);
    }

    /** A chart for any difficulty from 0 (Easy) to 3 (Insane). */
    public Charter level(double at) { return new Charter(copy(), beats, bars, at, true); }

    /** Everything level() needs, for later. */
    public void save(OutputStream to) throws IOException {
        DataOutputStream o = new DataOutputStream(new BufferedOutputStream(to));
        o.writeInt(1);
        o.writeInt(notes.size());
        for (Note n : notes) {
            o.writeDouble(n.start); o.writeDouble(n.end); o.writeDouble(n.beat); o.writeDouble(n.beatEnd);
            o.writeByte(n.pitch); o.writeFloat(n.loud); o.writeByte(n.role);
        }
        o.writeInt(beats.length);
        for (double b : beats) o.writeDouble(b);
        o.writeInt(bars.length);
        for (int b : bars) o.writeInt(b);
        o.flush();
    }

    public static Maker load(InputStream from) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(from));
        if (in.readInt() != 1) throw new IOException("This import is damaged");
        List<Note> notes = new ArrayList<>();
        for (int n = in.readInt(); n > 0; n--) {
            double start = in.readDouble(), end = in.readDouble(), beat = in.readDouble(), beatEnd = in.readDouble();
            Note x = new Note(start, end, in.readByte(), in.readFloat());
            x.beat = beat; x.beatEnd = beatEnd; x.role = in.readByte();
            notes.add(x);
        }
        double[] beats = new double[in.readInt()];
        for (int i = 0; i < beats.length; i++) beats[i] = in.readDouble();
        int[] bars = new int[in.readInt()];
        for (int i = 0; i < bars.length; i++) bars[i] = in.readInt();
        return new Maker(notes, beats, bars);
    }

    /** One chart for each of Charter.LEVELS. */
    public List<Charter> levels() {
        List<Charter> out = new ArrayList<>();
        for (int i = 0; i < Charter.LEVELS.length; i++) {
            out.add(new Charter(copy(), beats, bars, i));
        }
        return out;
    }

    /** A Charter changes its notes. */
    private List<Note> copy() {
        List<Note> own = new ArrayList<>(notes.size());
        for (Note n : notes) own.add(new Note(n));
        return own;
    }

    private static Listen.Progress part(final Listen.Progress whole, final float from, final float till) {
        return whole == null ? null : new Listen.Progress() { @Override public boolean at(float done) { return whole.at(from + (till - from) * done); } };
    }

    private static void check(Listen.Progress p) { if (p != null && !p.at(1)) throw new CancellationException(); }
}
