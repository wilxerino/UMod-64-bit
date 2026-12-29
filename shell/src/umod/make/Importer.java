package umod.make;

import android.content.Context;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.CancellationException;

import umod.song.Imports;
import umod.song.MidiSites;
import umod.song.Song;

/** Makes a playable song from a picked file, in the background. MIDI gives its notes directly; sound is listened to. */
public final class Importer {
    /** Called on the import's own thread. */
    public interface Listener {
        void progress(String stage, float done);
        /** One of the two is null; both are when it was stopped. */
        void done(Song s, String error);
    }

    private static final long MAX_BYTES = 300L << 20;
    private static final int MAX_MIDI = 8 << 20;

    private final Context ctx;
    private final Imports store;
    private final Listener to;
    private final float at;
    private volatile boolean stopped;
    /** Held while notes are worked out: two at a time would not fit in memory, and a stopped import takes a moment to end. */
    private static final Object BUSY = new Object();

    /** @param at the difficulty to choose, 0 (Easy) to 3 (Insane) */
    public Importer(Context c, Imports store, float at, Listener to) { ctx = c.getApplicationContext(); this.store = store; this.at = at; this.to = to; }

    public void stop() { stopped = true; }

    /** Removes copies left by a process that ended during an import. Call before the first import. */
    public static void clean(Context c) {
        File[] all = c.getCacheDir().listFiles();
        if (all != null) for (File f : all) if (f.getName().matches("import\\d*")) f.delete();
    }

    /** @param from a Uri or a MidiSites.Hit */
    public void start(final Object from) {
        new Thread("umod-import") {
            @Override public void run() {
                Song s = null;
                String error = null;
                File copy = new File(ctx.getCacheDir(), "import" + System.nanoTime()); // a stopped import may still be at its own
                try { s = make(from, copy); }
                catch (CancellationException e) { Log.i("umod", "import stopped"); }
                catch (OutOfMemoryError e) { Log.e("umod", "import failed", e); error = "The phone ran out of memory. Try a shorter file"; }
                catch (IOException | RuntimeException e) {
                    Log.e("umod", "import failed", e);
                    error = e instanceof IOException && e.getMessage() != null ? e.getMessage() : "The file could not be read";
                } finally { copy.delete(); }
                to.done(s, error);
            }
        }.start();
    }

    private Song make(Object from, File copy) throws IOException {
        String[] name = {"", ""};
        if (from instanceof MidiSites.Hit) {
            to.progress("Downloading", 0);
            MidiSites.download((MidiSites.Hit) from, copy, new MidiSites.Alive() { @Override public boolean at(String stage) { to.progress(stage, 0); return !stopped; } });
            name[0] = ((MidiSites.Hit) from).title;
        } else {
            to.progress("Reading the file", 0);
            copy((Uri) from, copy); // files from cloud storage cannot be read out of order
            name[0] = title((Uri) from);
        }
        synchronized (BUSY) { return make(copy, name, from instanceof MidiSites.Hit); }
    }

    private Song make(File copy, String[] name, boolean midi) throws IOException {
        check();
        Maker m;
        byte[] head = new byte[78];
        try (InputStream in = new FileInputStream(copy)) { in.read(head); }
        if (Midi.looksLike(head)) {
            if (copy.length() > MAX_MIDI) throw new IOException("This MIDI file is too large");
            byte[] all = new byte[(int) copy.length()];
            try (java.io.DataInputStream in = new java.io.DataInputStream(new FileInputStream(copy))) { in.readFully(all); }
            m = Maker.midi(all);
        } else if (midi) throw new IOException("This is not a MIDI file");
        else {
            tags(copy, name);
            try (InputStream listen = new java.io.BufferedInputStream(ctx.getAssets().open("umod/listen.bin"), 1 << 16);
                 InputStream voices = new java.io.BufferedInputStream(ctx.getAssets().open("umod/voices.bin"), 1 << 16)) {
                m = Maker.sound(Sound.read(copy, stage("Reading the sound", 0, 0.2f)), listen, voices, stage("Listening for the notes", 0.2f, 0.95f));
            }
        }
        to.progress("Laying out the tiles", 0.96f);
        List<Charter> levels = m.levels();
        check();
        Song s = store.add(name[0], name[1], m, levels, Math.round(at));
        if (at != Math.round(at)) try { s = store.own(s, m.level(at), at); } catch (IOException e) { store.delete(s); throw e; }
        if (stopped) { store.delete(s); check(); }
        return s;
    }

    private void check() { if (stopped) throw new CancellationException(); }

    private Listen.Progress stage(final String name, final float from, final float till) {
        return new Listen.Progress() {
            private float shown = -1;
            @Override public synchronized boolean at(float done) { // called for every packet of sound
                if (done - shown >= 0.01f || done >= 1 && shown < 1) to.progress(name, from + (till - from) * (shown = done));
                return !stopped;
            }
        };
    }

    private void copy(Uri uri, File f) throws IOException {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(f)) {
            if (in == null) throw new IOException("The file could not be opened");
            byte[] b = new byte[1 << 16];
            long n = 0;
            for (int k; (k = in.read(b)) > 0; out.write(b, 0, k)) {
                check();
                if ((n += k) > MAX_BYTES) throw new IOException("This file is too large");
            }
        }
    }

    /** The file's name without its type. */
    private String title(Uri uri) {
        String s = null;
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) s = c.getString(0);
        } catch (RuntimeException e) { Log.w("umod", "no file name", e); } // whatever the other app throws
        if (s == null) s = uri.getLastPathSegment();
        s = s == null ? "" : s.replaceAll("^.*/", "").replaceAll("\\.[A-Za-z0-9]{1,5}$", "").replace('_', ' ').trim();
        return s.isEmpty() ? "Imported song" : s;
    }

    private static void tags(File f, String[] name) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(f.getPath());
            String t = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE), a = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            if (t != null && !t.trim().isEmpty()) name[0] = t.trim();
            if (a != null) name[1] = a.trim();
        } catch (RuntimeException e) { Log.i("umod", "no tags", e); }
        finally { try { r.release(); } catch (IOException | RuntimeException e) { Log.i("umod", "tags", e); } }
    }
}
