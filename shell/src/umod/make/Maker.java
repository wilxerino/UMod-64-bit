package umod.make;

import java.io.IOException;
import java.io.InputStream;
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
        if (m.onGrid()) return new Maker(m.notes, m.beats, Beats.bars(m.notes, m.beats));
        double[] beats = Beats.find(m.notes);
        Beats.place(m.notes, beats);
        return new Maker(m.notes, beats, Beats.bars(m.notes, beats));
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

    /** One chart for each of Charter.LEVELS. */
    public List<Charter> levels() {
        List<Charter> out = new ArrayList<>();
        for (int i = 0; i < Charter.LEVELS.length; i++) {
            List<Note> own = new ArrayList<>(notes.size()); // a Charter changes its notes
            for (Note n : notes) own.add(new Note(n));
            out.add(new Charter(own, beats, bars, i));
        }
        return out;
    }

    private static Listen.Progress part(final Listen.Progress whole, final float from, final float till) {
        return whole == null ? null : new Listen.Progress() { @Override public boolean at(float done) { return whole.at(from + (till - from) * done); } };
    }

    private static void check(Listen.Progress p) { if (p != null && !p.at(1)) throw new CancellationException(); }
}
