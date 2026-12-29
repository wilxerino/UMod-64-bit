package umod.song;

import android.content.Context;
import android.util.JsonReader;

import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One entry of assets/umod/songs.json (made by tools/song_index.py, which documents each number). */
public final class Song {
    public int mid, bpm, tiles, holds, length, lap, item;
    public String title, alt, artist, file;
    /** Tile rows per second at the start; busiest two seconds in tiles per second; estimated difficulty 0..10. */
    public float speed, peak, stars;
    /** Tile density along the song, 0..99. */
    public int[] density;
    /** Only for imported songs (see Imports): the chart's file, and tile rows per second for every Charter.STEP rows. */
    public java.io.File chart;
    public float[] tempo;
    /** Difficulty of an import on the slider, 0 (Easy) to 3 (Insane). */
    public float level;
    /** How fast the tiles of an import pass, 1 as in the game. The song plays at its own speed all the same. */
    public float tileSpeed = 1;
    /** Lower-case text the search box looks in. */
    String text;

    public String subtitle() { return alt.isEmpty() ? artist : artist.isEmpty() ? alt : alt + "  " + artist; }

    /** Fields come in the order the generator lists them in "fields"; that list is checked here. */
    public static List<Song> load(Context c) throws IOException {
        List<Song> out = new ArrayList<>(1600);
        try (JsonReader r = new JsonReader(new InputStreamReader(c.getAssets().open("umod/songs.json"), "UTF-8"))) {
            r.beginObject();
            List<String> fields = new ArrayList<>();
            while (r.hasNext()) {
                if (r.nextName().equals("fields")) {
                    r.beginArray();
                    while (r.hasNext()) fields.add(r.nextString());
                    r.endArray();
                } else {
                    r.beginArray();
                    while (r.hasNext()) out.add(read(r, fields));
                    r.endArray();
                }
            }
        }
        return out;
    }

    private static Song read(JsonReader r, List<String> fields) throws IOException {
        Song s = new Song();
        r.beginArray();
        for (String f : fields) {
            switch (f) {
                case "mid": s.mid = r.nextInt(); break;
                case "title": s.title = r.nextString(); break;
                case "alt": s.alt = r.nextString(); break;
                case "artist": s.artist = r.nextString(); break;
                case "file": s.file = r.nextString(); break;
                case "speed": s.speed = (float) r.nextDouble(); break;
                case "bpm": s.bpm = r.nextInt(); break;
                case "tiles": s.tiles = r.nextInt(); break;
                case "holds": s.holds = r.nextInt(); break;
                case "length": s.length = r.nextInt(); break;
                case "stars": s.stars = (float) r.nextDouble(); break;
                case "peak": s.peak = (float) r.nextDouble(); break;
                case "density":
                    List<Integer> d = new ArrayList<>();
                    r.beginArray();
                    while (r.hasNext()) d.add(r.nextInt());
                    r.endArray();
                    s.density = new int[d.size()];
                    for (int i = 0; i < s.density.length; i++) s.density[i] = d.get(i);
                    break;
                case "audition":
                    r.beginArray();
                    s.lap = r.nextInt();
                    s.item = r.nextInt();
                    r.endArray();
                    break;
                default: r.skipValue();
            }
        }
        r.endArray();
        s.index();
        return s;
    }

    void index() { text = (title + "\n" + alt + "\n" + artist + "\n" + mid).toLowerCase(Locale.ROOT); }
}
