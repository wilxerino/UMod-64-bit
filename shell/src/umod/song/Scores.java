package umod.song;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import umod.engine.Engine;

/** Local plays, top scores and favourites, kept in one JSON file. Endless runs have a list of their own. Used from the main thread; writes happen on another. */
public final class Scores {
    public static final int KEEP = 20;

    public static final class Run implements Comparable<Run> {
        public int score, tiles, stars, crowns;
        public float maxTps;
        public long time;
        public float speed = 1;
        public boolean auto, endless;

        private Run() {}

        /** A run that is shown but not recorded, unless given to the store. */
        public Run(Engine.Result r, boolean auto, boolean endless, float speed) {
            this.auto = auto; this.endless = endless; this.speed = speed;
            score = r.score; tiles = r.tiles; stars = r.stars; crowns = r.crowns; maxTps = r.maxTps;
            time = System.currentTimeMillis();
        }

        /** Runs slower than the song are kept, but never beat one at full speed. */
        public boolean slow() { return speed < 0.999f; }

        /** The mods it was played with, or an empty text. */
        public String mods() { return Scores.mods(auto, endless, speed); }

        @Override public int compareTo(Run o) { return slow() != o.slow() ? (slow() ? 1 : -1) : o.score != score ? (o.score > score ? 1 : -1) : Long.compare(time, o.time); }

        /** Letter for the stars and crowns the engine awarded; nothing else goes into it. */
        public String grade() { return Scores.grade(stars, crowns); }
    }

    private static final class Entry {
        int plays;
        long last;
        boolean fav;
        final List<Run> runs = new ArrayList<>(), endless = new ArrayList<>();
    }

    /** Which of the two lists best, runs and add work on. */
    public boolean endless;
    private final android.util.SparseArray<Entry> all = new android.util.SparseArray<>();
    private final File file;
    private final ExecutorService disk = Executors.newSingleThreadExecutor();

    public Scores(Context c) {
        file = new File(c.getFilesDir(), "umod/scores.json");
        file.getParentFile().mkdirs();
        if (!file.isFile()) return;
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            byte[] b = new byte[(int) file.length()];
            in.readFully(b);
            JSONArray a = new JSONArray(new String(b, "UTF-8"));
            for (int i = 0; i < a.length(); i++) read(a.getJSONObject(i));
        } catch (IOException | JSONException e) {
            Log.e("umod", "scores.json is unreadable; kept as scores.bad", e);
            file.renameTo(new File(file.getParentFile(), "scores.bad"));
        }
    }

    public static String grade(int stars, int crowns) {
        return crowns >= 3 ? "SSS" : crowns == 2 ? "SS" : crowns == 1 ? "S" : stars >= 3 ? "A" : stars == 2 ? "B" : stars == 1 ? "C" : "D";
    }

    public static String mods(boolean auto, boolean endless, float speed) {
        String s = (auto ? ", Auto" : "") + (endless ? ", Endless" : "") + (Math.abs(speed - 1) > 0.001f ? ", " + times(speed) : "");
        return s.isEmpty() ? s : s.substring(2);
    }

    /** 1.25x, 0.9x, 1x */
    public static String times(float speed) { return String.valueOf(Math.round(speed * 100) / 100f).replaceAll("\\.0$", "") + "x"; }

    public boolean favourite(int mid) { Entry e = all.get(mid); return e != null && e.fav; }
    public int plays(int mid) { Entry e = all.get(mid); return e == null ? 0 : e.plays; }
    public long last(int mid) { Entry e = all.get(mid); return e == null ? 0 : e.last; }
    /** Best run at full speed or faster; null without one. */
    public Run top(int mid) { List<Run> l = runs(mid); return l.isEmpty() || l.get(0).slow() ? null : l.get(0); }
    public int best(int mid) { Run r = top(mid); return r == null ? 0 : r.score; }
    public List<Run> runs(int mid) { Entry e = all.get(mid); return e == null ? Collections.<Run>emptyList() : endless ? e.endless : e.runs; }

    public void favourite(int mid, boolean on) { entry(mid).fav = on; save(); }

    /** Records a finished run. */
    public void add(int mid, Run n) {
        Entry e = entry(mid);
        e.plays++;
        e.last = n.time;
        List<Run> l = runs(mid);
        l.add(n);
        Collections.sort(l);
        while (l.size() > KEEP) l.remove(KEEP);
        save();
    }

    /** Drops everything about these songs. */
    public void forget(int[] mids) {
        for (int mid : mids) all.remove(mid);
        save();
    }

    /** Forgets plays and scores; favourites stay. */
    public void clear() {
        for (int i = 0; i < all.size(); i++) {
            Entry e = all.valueAt(i);
            e.plays = 0;
            e.last = 0;
            e.runs.clear();
            e.endless.clear();
        }
        save();
    }

    private Entry entry(int mid) {
        Entry e = all.get(mid);
        if (e == null) all.put(mid, e = new Entry());
        return e;
    }

    private void read(JSONObject o) throws JSONException {
        Entry e = entry(o.getInt("mid"));
        e.plays = o.optInt("plays");
        e.last = o.optLong("last");
        e.fav = o.optBoolean("fav");
        read(o.getJSONArray("runs"), e.runs);
        if (o.has("endless")) read(o.getJSONArray("endless"), e.endless);
        for (Run r : e.endless) r.endless = true;
    }

    private static void read(JSONArray a, List<Run> to) throws JSONException {
        for (int i = 0; i < a.length(); i++) {
            JSONArray v = a.getJSONArray(i);
            Run r = new Run();
            r.score = v.getInt(0); r.tiles = v.getInt(1); r.stars = v.getInt(2); r.crowns = v.getInt(3);
            r.maxTps = (float) v.getDouble(4); r.time = v.getLong(5);
            r.speed = (float) v.optDouble(6, 1);
            to.add(r);
        }
    }

    private static JSONArray write(List<Run> l) throws JSONException {
        JSONArray a = new JSONArray();
        for (Run r : l) a.put(new JSONArray().put(r.score).put(r.tiles).put(r.stars).put(r.crowns).put((double) r.maxTps).put(r.time).put((double) r.speed));
        return a;
    }

    /** Waits for the last write. Nothing can be saved afterwards. */
    public void flush() {
        disk.shutdown();
        try { disk.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void save() {
        final JSONArray a = new JSONArray();
        try {
            for (int i = 0; i < all.size(); i++) {
                Entry e = all.valueAt(i);
                if (e.plays == 0 && !e.fav) continue;
                a.put(new JSONObject().put("mid", all.keyAt(i)).put("plays", e.plays).put("last", e.last).put("fav", e.fav).put("runs", write(e.runs)).put("endless", write(e.endless)));
            }
        } catch (JSONException e) { throw new IllegalStateException(e); }
        disk.execute(new Runnable() {
            @Override public void run() {
                File tmp = new File(file.getPath() + ".tmp");
                try (FileOutputStream o = new FileOutputStream(tmp)) {
                    o.write(a.toString().getBytes("UTF-8"));
                    o.getFD().sync();
                } catch (IOException e) { Log.e("umod", "scores not saved", e); return; }
                if (!tmp.renameTo(file)) Log.e("umod", "scores not saved: rename failed");
            }
        });
    }
}
