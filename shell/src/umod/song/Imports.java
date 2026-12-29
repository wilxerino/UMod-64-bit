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
import java.util.List;

import umod.make.Charter;
import umod.make.Maker;

/**
 * The songs the player imported: files/umod/imports/ID/ with info.json (names, chosen level, facts and tempo of every
 * level), one chart per level and notes.bin, from which charts of any other difficulty are made (Maker). One of those can
 * be kept, as level OWN. The song list holds each import once, at its chosen level; scores are kept per level.
 */
public final class Imports {
    private static final int FIRST = 2000000; // the game's own ids are far lower
    private static final int OWN = 4;
    private static final String NOTES = "notes.bin";

    private final File dir;

    public Imports(Context c) { dir = new File(c.getFilesDir(), "umod/imports"); }

    public synchronized List<Song> load() {
        List<Song> out = new ArrayList<>();
        File[] all = dir.listFiles();
        if (all != null) for (File f : all) {
            if (!f.getName().matches("\\d+")) { delete(f); continue; } // an import that was cut short
            try { out.add(song(f, info(f))); }
            catch (IOException | JSONException | RuntimeException e) { Log.e("umod", "import " + f.getName() + " is damaged", e); }
        }
        return out;
    }

    /** @param level the one to choose, or the next easier when it has no chart of its own */
    public synchronized Song add(String title, String artist, Maker notes, List<Charter> levels, int level) throws IOException {
        int id = 1;
        if (dir.list() != null) for (String n : dir.list()) if (n.matches("\\d+")) id = Math.max(id, Integer.parseInt(n) + 1);
        File tmp = new File(dir, "new"), to = new File(dir, String.valueOf(id));
        delete(tmp);
        if (!tmp.mkdirs()) throw new IOException("There is no room to save the song");
        try {
            JSONArray l = new JSONArray();
            Charter last = null;
            int chosen = 0;
            for (int i = 0; i < levels.size(); i++) {
                Charter c = levels.get(i);
                if (last != null && c.json.equals(last.json)) continue; // simple songs have nothing more to give
                last = c;
                write(new File(tmp, i + ".json"), c.json);
                l.put(facts(c).put("level", i));
                if (i <= level) chosen = i;
            }
            JSONObject o = new JSONObject().put("title", name(title, "Imported song")).put("artist", name(artist, "")).put("level", chosen).put("levels", l);
            write(new File(tmp, "info.json"), o.toString());
            try (FileOutputStream n = new FileOutputStream(new File(tmp, NOTES))) { notes.save(n); n.getFD().sync(); }
            if (!tmp.renameTo(to)) throw new IOException("The song could not be saved");
            return song(to, o);
        } catch (JSONException e) { throw new IllegalStateException(e); }
        finally { delete(tmp); }
    }

    private static JSONObject facts(Charter c) throws JSONException {
        JSONArray tempo = new JSONArray(), density = new JSONArray();
        for (float v : c.tempo) tempo.put(Math.round(v * 1000) / 1000.0);
        for (int v : c.density) density.put(v);
        return new JSONObject().put("bpm", c.bpm).put("tiles", c.tiles).put("holds", c.holds).put("length", c.length).put("speed", (double) c.speed)
                .put("peak", (double) c.peak).put("stars", (double) c.stars).put("density", density).put("tempo", tempo);
    }

    /** The notes of an import, or null when it was made before they were kept. */
    public synchronized Maker notes(Song s) throws IOException {
        File f = new File(folder(s), NOTES);
        if (!f.isFile()) return null;
        try (FileInputStream in = new FileInputStream(f)) { return Maker.load(in); }
    }

    /** Keeps a chart of the player's own difficulty in place of an earlier one, chooses it and returns it. */
    public synchronized Song own(Song s, Charter c, float at) throws IOException {
        try {
            File f = folder(s);
            JSONObject o = info(f);
            JSONArray l = o.getJSONArray("levels"), keep = new JSONArray();
            String old = null, name = "own" + System.currentTimeMillis() + ".json";
            for (int i = 0; i < l.length(); i++) if (l.getJSONObject(i).getInt("level") == OWN) old = l.getJSONObject(i).getString("file"); else keep.put(l.getJSONObject(i));
            write(new File(f, name), c.json);
            replace(f, o.put("tileSpeed", (double) s.tileSpeed).put("level", OWN).put("levels", keep.put(facts(c).put("level", OWN).put("at", (double) at).put("file", name))));
            if (old != null) new File(f, old).delete();
            return song(f, o);
        } catch (JSONException e) { throw new IOException("This import is damaged", e); }
    }

    private static void replace(File f, JSONObject o) throws IOException {
        File tmp = new File(f, "info.tmp");
        write(tmp, o.toString());
        if (!tmp.renameTo(new File(f, "info.json"))) throw new IOException("The change could not be saved");
    }

    /** Every level this import has, as songs. */
    public synchronized List<Song> levels(Song s) throws IOException {
        try {
            File f = folder(s);
            JSONObject o = info(f);
            List<Song> out = new ArrayList<>();
            JSONArray l = o.getJSONArray("levels");
            for (int i = 0; i < l.length(); i++) out.add(song(f, o.put("level", l.getJSONObject(i).getInt("level"))));
            return out;
        } catch (JSONException e) { throw new IOException("This import is damaged", e); }
    }

    /** Keeps the names, tile speed and the level of a changed song and returns it as the list should show it. */
    public synchronized Song save(Song s, String title, String artist) throws IOException {
        try {
            File f = folder(s);
            JSONObject o = info(f).put("title", name(title, "Imported song")).put("artist", name(artist, "")).put("level", (s.mid - FIRST) % 10).put("tileSpeed", (double) s.tileSpeed);
            replace(f, o);
            return song(f, o);
        } catch (JSONException e) { throw new IOException("This import is damaged", e); }
    }

    public synchronized void delete(Song s) { delete(folder(s)); }

    /** The ids its levels use, for their scores. */
    public static int[] mids(Song s) {
        int[] out = new int[OWN + 1];
        for (int i = 0; i < out.length; i++) out[i] = s.mid - (s.mid - FIRST) % 10 + i;
        return out;
    }

    /** Names come from files, web sites and the player: one line of sensible length. */
    static String name(String s, String none) {
        s = s.replaceAll("[\\s\\p{Cntrl}]+", " ").trim();
        if (s.length() > 200) s = s.substring(0, s.offsetByCodePoints(0, s.codePointCount(0, 200))).trim();
        return s.isEmpty() ? none : s;
    }

    public static String level(Song s) { return level((s.mid - FIRST) % 10); }
    private static String level(int i) { return i == OWN ? "Custom" : Charter.LEVELS[i]; }

    private File folder(Song s) { return new File(dir, String.valueOf((s.mid - FIRST) / 10)); }

    private static Song song(File f, JSONObject o) throws JSONException {
        int level = o.getInt("level");
        JSONArray l = o.getJSONArray("levels");
        for (int i = 0; i < l.length(); i++) {
            JSONObject v = l.getJSONObject(i);
            if (v.getInt("level") != level) continue;
            Song s = new Song();
            s.mid = FIRST + Integer.parseInt(f.getName()) * 10 + level;
            s.title = name(o.getString("title"), "Imported song");
            s.artist = o.getString("artist");
            s.alt = level(level);
            s.level = (float) v.optDouble("at", level);
            s.tileSpeed = (float) o.optDouble("tileSpeed", 1);
            s.file = "";
            s.chart = new File(f, new File(v.optString("file", level + ".json")).getName());
            s.bpm = v.getInt("bpm"); s.tiles = v.getInt("tiles"); s.holds = v.getInt("holds"); s.length = v.getInt("length");
            s.speed = (float) v.getDouble("speed"); s.peak = (float) v.getDouble("peak"); s.stars = (float) v.getDouble("stars");
            JSONArray d = v.getJSONArray("density"), t = v.getJSONArray("tempo");
            s.density = new int[d.length()];
            for (int k = 0; k < s.density.length; k++) s.density[k] = d.getInt(k);
            s.tempo = new float[t.length()];
            for (int k = 0; k < s.tempo.length; k++) s.tempo[k] = (float) t.getDouble(k);
            s.index();
            return s;
        }
        throw new JSONException("no level " + level);
    }

    private static JSONObject info(File f) throws IOException, JSONException {
        File i = new File(f, "info.json");
        byte[] b = new byte[(int) i.length()];
        try (DataInputStream in = new DataInputStream(new FileInputStream(i))) { in.readFully(b); }
        return new JSONObject(new String(b, "UTF-8"));
    }

    private static void write(File f, String s) throws IOException {
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(s.getBytes("UTF-8")); o.getFD().sync(); }
    }

    private static void delete(File f) {
        File[] in = f.listFiles();
        if (in != null) for (File x : in) delete(x);
        f.delete();
    }
}
