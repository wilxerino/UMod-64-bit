package umod.skin;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import umod.ui.Ui;

/**
 * Repaints the engine's board textures for a skin. Plists, frame rectangles and image sizes never change
 * (docs/BOARD.md explains why), only pixels do. "umod.json" next to "res" holds the cache key.
 * Lane lines and the hold bonus are drawn by the engine; Shell passes their colours on.
 */
public final class SkinCompiler {
    private static final int VERSION = 4;
    private static final String ATLAS = "res/gameImage/1", PROPS = "res/gameImage/Plist_2", PARTICLES = "res/UI/Prop/Plist_particle_bgani";
    private static final Pattern FRAME = Pattern.compile("<key>([^<]+)\\.png</key>\\s*<dict>(.*?)</dict>", Pattern.DOTALL);
    private static final Pattern RECT = Pattern.compile("<key>(?:frame|textureRect)</key>\\s*<string>\\{\\{(\\d+),\\s*(\\d+)\\},\\s*\\{(\\d+),\\s*(\\d+)\\}\\}");
    private static final Pattern ROTATED = Pattern.compile("<key>(?:rotated|textureRotated)</key>\\s*<true/>");

    private final AssetManager assets;
    private final Skin skin;
    private final BoardArt art;
    /** Height/width of the screen, which is also that of one of the 4x4 cells the engine stretches a tile to. */
    private final float aspect;
    private final Map<String, byte[]> out = new LinkedHashMap<>();

    private SkinCompiler(Context c, Skin s, float aspect) {
        this.aspect = aspect;
        assets = c.getAssets();
        skin = s;
        art = new BoardArt(s);
    }

    /** Engine asset path (below assets/) to file content. */
    public static Map<String, byte[]> compile(Context c, Skin s, float aspect) throws IOException {
        if (s.original()) return new LinkedHashMap<>();
        SkinCompiler k = new SkinCompiler(c, s, aspect);
        k.atlas(ATLAS);
        k.atlas(PROPS);
        k.atlas(PARTICLES);
        k.boards();
        k.slides();
        return k.out;
    }

    /** Brings dir up to date with the skin. Returns false when it already was. Call off the main thread. */
    public static boolean install(Context c, Skin s, float aspect, File dir) throws IOException {
        long stamp = VERSION;
        for (String k : new String[]{"tileImage", "boardImage"}) if (s.image(k) != null) stamp = stamp * 31 + s.image(k).lastModified();
        String key = s.toJson().hashCode() + "." + s.id + "." + stamp + "." + Math.round(aspect * 100);
        File info = new File(dir, "umod.json");
        if (info.isFile()) {
            try (InputStream in = new FileInputStream(info)) {
                if (key.equals(Skin.parse(new String(SkinStore.read(in, 4096), "UTF-8")).optString("key"))) return false;
            }
        }
        Map<String, byte[]> files = compile(c, s, aspect);
        files.put("umod.json", ("{\"key\":" + JSONObject.quote(key) + "}").getBytes("UTF-8"));

        File tmp = new File(dir.getPath() + ".new"), old = new File(dir.getPath() + ".old");
        remove(tmp);
        for (Map.Entry<String, byte[]> f : files.entrySet()) {
            File to = new File(tmp, f.getKey());
            to.getParentFile().mkdirs();
            try (FileOutputStream o = new FileOutputStream(to)) { o.write(f.getValue()); }
        }
        remove(old);
        if (dir.exists() && !dir.renameTo(old)) throw new IOException("Could not replace the active skin");
        if (!tmp.renameTo(dir)) { old.renameTo(dir); throw new IOException("Could not install the skin"); }
        remove(old);
        return true;
    }

    private static void remove(File f) {
        File[] in = f.listFiles();
        if (in != null) for (File x : in) remove(x);
        f.delete();
    }

    private void atlas(String name) throws IOException {
        Bitmap src = decode(name + ".png"), b = src.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(b);
        Paint wipe = new Paint();
        wipe.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        String plist;
        try (InputStream in = assets.open(name + ".plist")) { plist = new String(SkinStore.read(in, 1 << 20), "UTF-8"); }
        for (Matcher m = FRAME.matcher(plist); m.find(); ) {
            Matcher r = RECT.matcher(m.group(2));
            if (!r.find()) throw new IOException("No rectangle for " + m.group(1) + " in " + name);
            int x = Integer.parseInt(r.group(1)), y = Integer.parseInt(r.group(2)), w = Integer.parseInt(r.group(3)), h = Integer.parseInt(r.group(4));
            boolean turned = ROTATED.matcher(m.group(2)).find();
            Rect at = new Rect(x, y, x + (turned ? h : w), y + (turned ? w : h));
            int tint = tint(m.group(1));
            if (tint == 0 && !paints(m.group(1))) continue;
            c.save();
            c.clipRect(at);
            c.drawRect(at, wipe);
            if (tint != 0) {
                Paint p = new Paint();
                p.setColorFilter(new PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN));
                c.drawBitmap(src, 0, 0, p);
            } else {
                c.translate(x + (turned ? h : 0), y);
                if (turned) c.rotate(90); // upright art is stored turned clockwise
                // Drawn in the proportions it will have on screen, then squeezed into the frame. Heads and caps scale evenly.
                boolean even = m.group(1).matches("long_head(_4|_5|_purple)?|.*long_light(_4)?");
                int tall = even ? h : Math.round(aspect * w * h / 240f);
                c.scale(1, h / (float) tall);
                paint(m.group(1), c, w, tall);
            }
            c.restore();
        }
        png(name + ".png", b);
    }

    /** Colour for frames whose shape is kept, or 0. */
    private int tint(String f) {
        switch (f) {
            case "dot": case "dot_light": case "mark": case "slide_tile_line": case "slide_tile_start": case "slide_tile_dot": return skin.color("holdMark");
            case "slide_tri_blast": return skin.color("hit");
            default: return 0;
        }
    }

    private boolean paints(String f) {
        return f.matches("[1-4]|black|tile_(black.*|miss|purple|start)|long_.*|purple_long_.*|slide_tilelight|loop[12]_.*|snow\\d*") || f.equals("image_speed_line") && !skin.flag("effects");
    }

    private void paint(String f, Canvas c, int w, int h) {
        int on = skin.color("holdOn");
        switch (f) {
            case "1": case "2": case "3": case "4": art.hit(c, 0, 0, w, h, (Integer.parseInt(f) - 0.7f) / 3.3f); break;
            case "tile_black": case "tile_black_4": case "tile_black_5": art.tile(c, 0, 0, w, h); break;
            case "tile_purple": art.body(c, w, h, Ui.mix(skin.color("tile"), skin.color("holdMark"), 0.35f)); break;
            case "tile_start": art.body(c, w, h, start()); break;
            case "tile_miss": art.miss(c, 0, 0, w, h); break;
            case "long_finish": art.body(c, w, h, Ui.alpha(skin.color("tile"), 0.12f)); break;
            case "long_tilelight": case "long_tilelight_4": case "purple_long_light_2": case "slide_tilelight": art.body(c, w, h, on, false, -1, 0.5f); break;
            case "long_light": case "long_light_4": case "purple_long_light": art.body(c, w, h, on, true, -1, -1); break;
            case "long_head": case "long_head_4": case "long_head_5": case "long_head_purple": art.headFrame(c, w, h); break;
            case "long_tap2": case "long_tap2_faded": case "long_head_4_1": case "long_head_5_1": case "long_head_purple_1": case "black":
                art.body(c, w, h, skin.color("holdBody"), true, 0.4f, 0.4f); break;
            default: // bubbles, snow and speed lines: the frame stays empty
        }
    }

    /** The engine writes a white START on this tile, so the colour is darkened until that is readable. */
    private int start() {
        int c = skin.color("hit");
        while (Ui.lum(c) > 0.22f) c = Ui.mix(c, 0xff000000, 0.12f);
        return c;
    }

    private void boards() throws IOException {
        Bitmap b = null;
        byte[] jpg = null;
        for (int i = 1; i <= 5; i++) {
            String n = "res/UI/Prop/loop1_bg_" + i + ".jpg";
            BitmapFactory.Options o = size(n);
            if (b == null || b.getWidth() != o.outWidth || b.getHeight() != o.outHeight) {
                b = Bitmap.createBitmap(o.outWidth, o.outHeight, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(b);
                c.scale(1, b.getHeight() / (aspect * b.getWidth()));
                art.board(c, b.getWidth(), aspect * b.getWidth());
                ByteArrayOutputStream s = new ByteArrayOutputStream();
                b.compress(Bitmap.CompressFormat.JPEG, 97, s);
                jpg = s.toByteArray();
            }
            out.put(n, jpg);
        }
        empty("res/UI/Prop/loop1_bg_41.png");
        if (!skin.flag("effects")) empty("res/UI/Prop/image_speed_bo_animation.png");
    }

    private void slides() throws IOException {
        Bitmap b = blank("res/gameImage/slide_tile_base.png");
        for (int y = 0; y < b.getHeight(); y++) {
            int c = Ui.mix(skin.color("holdBody"), skin.color("holdHead"), y / (float) b.getHeight());
            for (int x = 0; x < b.getWidth(); x++) b.setPixel(x, y, c);
        }
        png("res/gameImage/slide_tile_base.png", b);
        tinted("res/gameImage/slide_light.png", skin.color("holdOn"));
        for (String ring : new String[]{"res/Animation/circle_light.png", "res/Animation/dot_light.png"}) { // around a finished hold
            if (skin.flag("effects")) tinted(ring, skin.color("hit")); else empty(ring);
        }
    }

    /** Keeps the picture's shape and gives it one colour. */
    private void tinted(String n, int color) throws IOException {
        Bitmap b = blank(n);
        Paint p = new Paint();
        p.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
        new Canvas(b).drawBitmap(decode(n), 0, 0, p);
        png(n, b);
    }

    private void empty(String n) throws IOException { png(n, blank(n)); }

    private Bitmap blank(String n) throws IOException {
        BitmapFactory.Options o = size(n);
        return Bitmap.createBitmap(o.outWidth, o.outHeight, Bitmap.Config.ARGB_8888);
    }

    private BitmapFactory.Options size(String n) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = assets.open(n)) { BitmapFactory.decodeStream(in, null, o); }
        return o;
    }

    private Bitmap decode(String n) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inScaled = false;
        try (InputStream in = assets.open(n)) { return BitmapFactory.decodeStream(in, null, o); }
    }

    private void png(String n, Bitmap b) {
        ByteArrayOutputStream s = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, s);
        out.put(n, s.toByteArray());
    }
}
