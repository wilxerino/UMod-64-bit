package umod.song;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Search text with filters, a group and a sort order, applied to the song list. */
public final class Query {
    public static final String[] GROUPS = {"All", "Favourites", "Played", "Unplayed", "Imported"};
    public static final int IMPORTED = 4;
    public static final String[] SORTS = {"Title", "Artist", "Difficulty", "Speed", "Length", "Recently played", "Best score"};
    private static final Pattern FILTER = Pattern.compile("(stars|bpm|speed|len|length|tiles|holds)(<=|>=|<|>|=)(\\d+(?:\\.\\d+)?)");

    public String text = "";
    public int group, sort;

    public List<Song> run(List<Song> all, final Scores scores) {
        List<Matcher> filters = new ArrayList<>();
        List<String> words = new ArrayList<>();
        for (String w : text.toLowerCase(Locale.ROOT).trim().split("\\s+")) {
            Matcher m = FILTER.matcher(w);
            if (m.matches()) filters.add(m); else if (!w.isEmpty()) words.add(w);
        }
        List<Song> out = new ArrayList<>();
        next:
        for (Song s : all) {
            if (group == 1 && !scores.favourite(s.mid) || group == 2 && scores.plays(s.mid) == 0 || group == 3 && scores.plays(s.mid) > 0 || group == IMPORTED && s.chart == null) continue;
            for (String w : words) if (!s.text.contains(w)) continue next;
            for (Matcher m : filters) if (!passes(value(s, m.group(1)), m.group(2), Float.parseFloat(m.group(3)))) continue next;
            out.add(s);
        }
        if (sort > 0) Collections.sort(out, order(scores)); // the index is already sorted by title
        return out;
    }

    private Comparator<Song> order(final Scores scores) {
        final int by = sort;
        return new Comparator<Song>() {
            @Override public int compare(Song a, Song b) {
                switch (by) {
                    case 1: return a.artist.isEmpty() != b.artist.isEmpty() ? (a.artist.isEmpty() ? 1 : -1) : a.artist.compareToIgnoreCase(b.artist);
                    case 2: return Float.compare(a.stars, b.stars);
                    case 3: return Float.compare(a.speed, b.speed);
                    case 4: return a.length - b.length;
                    case 5: return Long.compare(scores.last(b.mid), scores.last(a.mid));
                    default: return scores.best(b.mid) - scores.best(a.mid);
                }
            }
        };
    }

    private static float value(Song s, String f) {
        switch (f) {
            case "stars": return s.stars;
            case "bpm": return s.bpm;
            case "speed": return s.speed;
            case "tiles": return s.tiles;
            case "holds": return s.holds;
            default: return s.length;
        }
    }

    private static boolean passes(float v, String op, float to) {
        switch (op) {
            case "<": return v < to;
            case ">": return v > to;
            case "<=": return v <= to;
            case ">=": return v >= to;
            default: return Math.round(v * 10) == Math.round(to * 10) || to == Math.floor(to) && Math.floor(v) == to;
        }
    }
}
