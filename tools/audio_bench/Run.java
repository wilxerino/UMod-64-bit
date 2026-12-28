package umod.make;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/**
 * Runs the real chain on clips and writes what every stage gave, for bench.py. The steps are those of Maker.sound;
 * after a change there, compare `--from heard` with `--from maker`.
 * usage: Run LISTEN.BIN CACHE OUT heard|truth|maker CLIP.wav...
 */
public final class Run {
    public static void main(String[] a) throws Exception {
        byte[] bin = Files.readAllBytes(Paths.get(a[0]));
        MessageDigest code = MessageDigest.getInstance("SHA-1");
        code.update(bin);
        code.update((byte) 2); // the format of a kept file
        File[] own = new File(Listen.class.getResource("Listen.class").toURI()).getParentFile().listFiles();
        Arrays.sort(own);
        for (File f : own) if (f.getName().startsWith("Listen") || f.getName().startsWith("Note.")) code.update(Files.readAllBytes(f.toPath()));
        for (int i = 4; i < a.length; i++) {
            Path wav = Paths.get(a[i]);
            String name = wav.getFileName().toString().replace(".wav", "");
            StringBuilder s = new StringBuilder("{");
            try { clip(a, bin, (MessageDigest) code.clone(), wav, s); }
            catch (Throwable e) { // a stage under work may fail in any way; the other clips still count
                StringWriter w = new StringWriter();
                e.printStackTrace(new PrintWriter(w));
                s.setLength(0);
                s.append("{\"error\":\"").append(w.toString().replace("\\", "/").replace("\"", "'").replace("\r", "").replace("\n", " | ").replace("\t", " ")).append('"');
            }
            Files.write(Paths.get(a[2], name + ".json"), s.append('}').toString().getBytes("UTF-8"));
            System.err.print('.');
        }
        System.err.println();
    }

    private static void clip(String[] a, byte[] bin, MessageDigest key, Path wav, StringBuilder s) throws Exception {
        byte[] b = Files.readAllBytes(wav);
        ShortBuffer pcm = ByteBuffer.wrap(b, 44, b.length - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        float[] x = new float[pcm.remaining()];
        for (int k = 0; k < x.length; k++) x[k] = pcm.get(k) / 32768f;
        List<Charter> charts;
        if (a[3].equals("maker")) {
            Maker m = Maker.sound(x, new ByteArrayInputStream(bin), voices(), null);
            notes(s, "arrange", m.notes);
            beats(s, m.beats, m.bars);
            charts = m.levels();
        } else {
            long t = System.nanoTime();
            List<Note> notes;
            boolean cached = false;
            if (a[3].equals("truth")) notes = read(Paths.get(wav.toString().replace(".wav", ".notes")));
            else {
                key.update(b);
                Path kept = Paths.get(a[1], String.format("%040x", new java.math.BigInteger(1, key.digest())));
                if (cached = Files.exists(kept)) notes = read(kept);
                else {
                    notes = new Listen(new ByteArrayInputStream(bin)).notes(x, null);
                    StringBuilder o = new StringBuilder();
                    for (Note n : notes) o.append(n.start).append(' ').append(n.end).append(' ').append(n.pitch).append(' ').append(n.loud).append(' ').append(n.role).append(' ').append(n.lead).append(' ').append(n.bass).append('\n');
                    Path part = Files.createTempFile(Paths.get(a[1]), "x", "");
                    Files.write(part, o.toString().getBytes("UTF-8"));
                    Files.move(part, kept, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            if (!cached) t = time(s, "listen", t); else t = System.nanoTime();
            notes(s, "listen", notes);
            notes = Voices.sort(x, notes, voices(), null);
            t = time(s, "voices", t);
            notes(s, "voices", notes);
            double[] beats = Beats.find(notes, x);
            Beats.place(notes, beats);
            int[] bars = Beats.bars(notes, beats);
            t = time(s, "beats", t);
            beats(s, beats, bars);
            notes = Arranger.arrange(notes, beats, x);
            t = time(s, "arrange", t);
            notes(s, "arrange", notes);
            charts = new ArrayList<>();
            for (int l = 0; l < Charter.LEVELS.length; l++) {
                List<Note> own = new ArrayList<>();
                for (Note n : notes) own.add(new Note(n));
                charts.add(new Charter(own, beats, bars, l));
            }
            time(s, "chart", t);
        }
        s.append("\"charts\":[");
        for (Charter c : charts) {
            s.append(c == charts.get(0) ? "" : ",").append("{\"bpm\":").append(c.bpm).append(",\"speed\":").append(c.speed).append(",\"tiles\":").append(c.tiles)
                .append(",\"holds\":").append(c.holds).append(",\"length\":").append(c.length).append(",\"peak\":").append(c.peak).append(",\"stars\":").append(c.stars)
                .append(",\"step\":").append(Charter.STEP).append(",\"tempo\":").append(Arrays.toString(c.tempo)).append(",\"chart\":").append(c.json).append('}');
        }
        s.append(']');
    }

    private static InputStream voices() throws IOException { return new BufferedInputStream(new FileInputStream(System.getProperty("voices"))); }

    private static long time(StringBuilder s, String stage, long since) {
        long now = System.nanoTime();
        s.append("\"").append(stage).append("Seconds\":").append((now - since) / 1e9).append(',');
        return System.nanoTime();
    }

    private static void beats(StringBuilder s, double[] beats, int[] bars) {
        s.append("\"beats\":").append(Arrays.toString(beats)).append(",\"bars\":").append(Arrays.toString(bars)).append(',');
    }

    private static void notes(StringBuilder s, String stage, List<Note> notes) {
        s.append('"').append(stage).append("\":[");
        String sep = "";
        for (Note n : notes) {
            s.append(sep).append('[').append(n.start).append(',').append(n.end).append(',').append(n.pitch).append(',').append(n.loud).append(',').append(n.role).append(']');
            sep = ",";
        }
        s.append("],");
    }

    private static List<Note> read(Path p) throws IOException {
        List<Note> out = new ArrayList<>();
        for (String l : Files.readAllLines(p)) {
            String[] w = l.split(" ");
            Note n = new Note(Double.parseDouble(w[0]), Double.parseDouble(w[1]), Integer.parseInt(w[2]), Float.parseFloat(w[3]));
            n.role = Integer.parseInt(w[4]);
            if (w.length > 5) { n.lead = Float.parseFloat(w[5]); n.bass = Float.parseFloat(w[6]); } // `truth` has neither
            out.add(n);
        }
        return out;
    }
}
