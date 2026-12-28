package umod.skin;

import android.graphics.Color;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;

/** A skin: a flat, validated JSON document. KEYS is the whole format, the defaults and the editor's layout. */
public final class Skin {
    /** Value types: colour "#RRGGBB", switch, number in [min,max], image file name, one of several options. */
    public enum Type { COLOR, FLAG, NUM, IMAGE, PICK }

    public static final class Key {
        public final String section, id, label, when;
        public final Type type;
        public final Object def;
        public final float min, max;
        public final String[] options;

        Key(String section, String id, String label, Type type, Object def, float min, float max, String when, String... options) {
            this.section = section; this.id = id; this.label = label; this.type = type; this.def = def;
            this.min = min; this.max = max; this.when = when; this.options = options;
        }
    }

    public static final class Hud {
        public final String id, label;
        final float x, y;
        final boolean on;
        Hud(String id, String label, float x, float y, boolean on) { this.id = id; this.label = label; this.x = x; this.y = y; this.on = on; }
    }

    private static Key color(String sec, String id, String label, String def, String when) { return new Key(sec, id, label, Type.COLOR, def, 0, 0, when); }
    private static Key flag(String sec, String id, String label, boolean def) { return new Key(sec, id, label, Type.FLAG, def, 0, 0, null); }
    private static Key num(String sec, String id, String label, double def, float min, float max, String when) { return new Key(sec, id, label, Type.NUM, def, min, max, when); }
    private static Key image(String sec, String id, String label) { return new Key(sec, id, label, Type.IMAGE, "", 0, 0, null); }

    public static final Key[] KEYS = {
            color("Tiles", "tile", "Tile colour", "#10181C", null),
            flag("Tiles", "tileGrad", "Fade to a second colour", false),
            color("Tiles", "tile2", "Second colour", "#24404A", "tileGrad"),
            num("Tiles", "tileRadius", "Corner radius", 0.06, 0, 0.5f, null),
            num("Tiles", "tileGap", "Gap between tiles", 0.02, 0, 0.12f, null),
            num("Tiles", "tileBorder", "Border width", 0, 0, 0.1f, null),
            color("Tiles", "tileEdge", "Border colour", "#FFC93C", "tileBorder"),
            num("Tiles", "tileGloss", "Gloss", 0, 0, 1, null),
            image("Tiles", "tileImage", "Tile image"),
            color("Holds", "holdHead", "Head colour", "#10181C", null),
            color("Holds", "holdBody", "Body colour", "#2C4852", null),
            color("Holds", "holdMark", "Ring and guide line", "#FFC93C", null),
            color("Holds", "holdOn", "While held", "#FF7A5C", null),
            flag("Holds", "holdCount", "Show the hold bonus", true),
            color("Holds", "holdLabel", "Hold bonus", "#FFC93C", "holdCount"),
            color("Board", "board", "Background colour", "#E9ECE4", null),
            flag("Board", "boardGrad", "Fade to a second colour", true),
            color("Board", "board2", "Second colour", "#CFD8D3", "boardGrad"),
            image("Board", "boardImage", "Background image"),
            num("Board", "boardDim", "Image dim", 0.3, 0, 0.95f, "boardImage"),
            num("Board", "boardBlur", "Image blur", 0, 0, 1, "boardImage"),
            color("Board", "line", "Lane line colour", "#A9B8B4", null),
            num("Board", "lineWidth", "Lane line width", 1, 0, 6, null),
            flag("Effects", "effects", "Hit effects", true),
            color("Effects", "hit", "Hit effect", "#FFC93C", "effects"),
            color("Effects", "miss", "Missed tile", "#FF5A4F", null),
            color("Interface", "accent", "Accent", "#FFC93C", null),
            color("Interface", "bg", "Background tint", "#0C2A33", null),
            num("Interface", "surface", "Panel opacity", 0.92, 0.35f, 1, null),
            num("Interface", "radius", "Corner radius", 5, 0, 24, null),
            num("Interface", "slant", "Slant", 0.2, 0, 0.4f, null),
            num("Interface", "density", "Row height", 1, 0.85f, 1.3f, null),
            new Key("Interface", "weight", "Text weight", Type.PICK, 2d, 0, 3, null, "Light", "Medium", "Bold", "Heavy"),
    };

    public static final Hud[] HUD = {
            new Hud("score", "Score", 0.5f, 0.05f, true),
            new Hud("speed", "Speed", 0.03f, 0.012f, true),
            new Hud("progress", "Progress", 0.5f, 0, true),
            new Hud("stars", "Stars and crowns", 0.5f, 0.125f, true),
            new Hud("tiles", "Tiles", 0.03f, 0.055f, false),
            new Hud("title", "Song title", 0.5f, 0.99f, false),
            new Hud("fps", "Screen rate", 0.02f, 0.99f, false),
            new Hud("clock", "Clock", 0.98f, 0.99f, false),
            new Hud("pause", "Pause button", 0.98f, 0.012f, true),
    };

    public static Key key(String id) {
        for (Key k : KEYS) if (k.id.equals(id)) return k;
        throw new IllegalArgumentException(id);
    }

    /** "preset-…" for the built-in ones; otherwise the directory name. */
    public final String id;
    /** Where images live; null for presets. */
    public final File dir;
    private final JSONObject json;

    Skin(String id, File dir, JSONObject raw) {
        this.id = id;
        this.dir = dir;
        json = clean(raw);
    }

    public boolean preset() { return dir == null; }
    /** The game's own artwork: the engine gets no replacements, and the colours only serve previews and our interface. */
    public boolean original() { return id.equals("preset-0-original"); }
    public String name() { return json.optString("name"); }
    public int color(String id) { return Color.parseColor(json.optString(id)); }
    public float num(String id) { return (float) json.optDouble(id); }
    public boolean flag(String id) { return json.optBoolean(id); }

    public File image(String id) {
        String n = json.optString(id);
        return n.isEmpty() || dir == null ? null : new File(dir, n);
    }

    /** True when the key's switch, size or image it depends on is set. */
    public boolean active(Key k) {
        if (k.when == null) return true;
        Object v = json.opt(k.when);
        return v instanceof Boolean ? (Boolean) v : v instanceof Number ? ((Number) v).doubleValue() > 0 : !"".equals(v);
    }

    public void set(String id, Object v) { put(json, id, valid(key(id), v)); }
    public void rename(String name) { put(json, "name", title(name)); }

    public float hudX(String e) { return (float) hud(e).optDouble("x"); }
    public float hudY(String e) { return (float) hud(e).optDouble("y"); }
    public float hudScale(String e) { return (float) hud(e).optDouble("s"); }
    public boolean hudOn(String e) { return hud(e).optBoolean("on"); }
    /** 0 means "whatever reads best on this board". */
    public int hudColor(String e) { String c = hud(e).optString("c"); return c.isEmpty() ? 0 : Color.parseColor(c); }
    public void setHud(String e, String field, Object v) { put(hud(e), field, v); }
    private JSONObject hud(String e) { return json.optJSONObject("hud").optJSONObject(e); }

    public String toJson() { return json.toString(); }
    public Skin copy() { return new Skin(id, dir, parse(json.toString())); }

    public static String hex(int c) { return String.format("#%06X", c & 0xffffff); }

    static JSONObject parse(String s) {
        try { return new JSONObject(s); } catch (JSONException e) { return new JSONObject(); }
    }

    /** Copies only known keys, with every value forced into range: files from other people end up here. */
    private static JSONObject clean(JSONObject raw) {
        JSONObject out = new JSONObject();
        put(out, "name", title(raw.optString("name")));
        for (Key k : KEYS) put(out, k.id, valid(k, raw.opt(k.id)));
        if (!isColor(raw.opt("holdLabel"))) put(out, "holdLabel", out.optString("accent"));
        JSONObject in = raw.optJSONObject("hud"), hud = new JSONObject();
        for (Hud h : HUD) {
            JSONObject a = in == null ? null : in.optJSONObject(h.id), b = new JSONObject();
            if (a == null) a = new JSONObject();
            put(b, "x", range(a.optDouble("x", h.x), 0, 1, h.x));
            put(b, "y", range(a.optDouble("y", h.y), 0, 1, h.y));
            put(b, "s", range(a.optDouble("s", 1), 0.5, 2.5, 1));
            put(b, "on", h.id.equals("pause") || a.optBoolean("on", h.on));
            put(b, "c", isColor(a.opt("c")) ? a.optString("c") : "");
            put(hud, h.id, b);
        }
        put(out, "hud", hud);
        return out;
    }

    private static Object valid(Key k, Object v) {
        switch (k.type) {
            case COLOR: return isColor(v) ? v : k.def;
            case FLAG: return v instanceof Boolean ? v : k.def;
            case IMAGE: return (k.id + ".png").equals(v) ? v : "";
            default: return v instanceof Number ? range(((Number) v).doubleValue(), k.min, k.max, ((Number) k.def).doubleValue()) : k.def;
        }
    }

    private static boolean isColor(Object v) { return v instanceof String && ((String) v).matches("#[0-9A-Fa-f]{6}"); }
    private static double range(double v, double min, double max, double def) { return Double.isNaN(v) ? def : Math.max(min, Math.min(max, v)); }

    private static String title(String s) {
        s = s.replaceAll("\\p{Cntrl}", " ").trim();
        return s.isEmpty() ? "Untitled skin" : s.length() > 40 ? s.substring(0, 40) : s;
    }

    private static void put(JSONObject o, String k, Object v) {
        try { o.put(k, v); } catch (JSONException e) { throw new IllegalArgumentException(k, e); }
    }
}
