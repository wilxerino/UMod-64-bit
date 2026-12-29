package umod.skin;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import umod.ui.Prefs;

/** Built-in and user skins on disk, and the zip exchange format (skin.json plus the two optional images). */
public final class SkinStore {
    private static final String JSON = "skin.json", PRESETS = "umod/skins";
    private static final List<String> IMAGES = Arrays.asList("tileImage.png", "boardImage.png");
    private static final int MAX_JSON = 64 << 10, MAX_IMAGE = 12 << 20, MAX_SIDE = 1440, MAX_SOURCE_SIDE = 12000;

    private final Context ctx;
    private final File root;

    public SkinStore(Context c) {
        ctx = c;
        root = new File(c.getFilesDir(), "umod/skins");
        root.mkdirs();
        if (BoardArt.originalBoard == null) {
            try (InputStream in = ctx.getAssets().open(BoardArt.ORIGINAL_BOARD)) { BoardArt.originalBoard = BitmapFactory.decodeStream(in); }
            catch (IOException e) { throw new IllegalStateException(e); }
        }
    }

    /** The user's skins, then the built-in ones. */
    public List<Skin> all() {
        List<Skin> out = new ArrayList<>();
        File[] dirs = root.listFiles();
        if (dirs != null) {
            Arrays.sort(dirs);
            for (File d : dirs) if (new File(d, JSON).isFile()) out.add(open(d.getName()));
        }
        try {
            String[] presets = ctx.getAssets().list(PRESETS);
            Arrays.sort(presets, new Comparator<String>() { @Override public int compare(String a, String b) { return number(a) - number(b); } });
            for (String f : presets) out.add(open("preset-" + f.replace(".json", "")));
        } catch (IOException e) { throw new IllegalStateException(e); }
        return out;
    }

    /** Preset files are named "12-name.json". */
    private static int number(String file) { return Integer.parseInt(file.substring(0, file.indexOf('-'))); }

    /** The skin in use; falls back to the default one when its files are gone. */
    public Skin active() {
        String id = Prefs.text(Prefs.SKIN, "");
        return open(id.startsWith("preset-") || new File(root, id + "/" + JSON).isFile() ? id : "preset-1-lacquer");
    }

    private Skin open(String id) {
        boolean preset = id.startsWith("preset-");
        File dir = preset ? null : new File(root, id);
        try (InputStream in = preset ? ctx.getAssets().open(PRESETS + "/" + id.substring(7) + ".json") : new FileInputStream(new File(dir, JSON))) {
            return new Skin(id, dir, Skin.parse(new String(read(in, MAX_JSON), "UTF-8")));
        } catch (IOException e) {
            return new Skin(id, dir, Skin.parse("{}"));
        }
    }

    public void save(Skin s) throws IOException {
        File tmp = new File(s.dir, JSON + ".tmp");
        try (OutputStream o = new FileOutputStream(tmp)) { o.write(s.toJson().getBytes("UTF-8")); }
        if (!tmp.renameTo(new File(s.dir, JSON))) throw new IOException("rename");
    }

    public Skin duplicate(Skin s) throws IOException {
        File dir = fresh();
        if (s.dir != null) for (String n : IMAGES) if (new File(s.dir, n).isFile()) copy(new FileInputStream(new File(s.dir, n)), new FileOutputStream(new File(dir, n)));
        Skin d = new Skin(dir.getName(), dir, Skin.parse(s.toJson()));
        if (s.original()) { // the copy is an ordinary skin that starts from the game's background
            try (InputStream in = ctx.getAssets().open(BoardArt.ORIGINAL_BOARD)) { store(read(in, MAX_IMAGE), new File(dir, IMAGES.get(1))); }
            d.set("boardImage", IMAGES.get(1));
        }
        d.rename(free(s.name().replaceAll(" copy( \\d+)?$", "") + " copy"));
        save(d);
        return d;
    }

    /** The name, numbered when another skin already has it. */
    private String free(String name) {
        List<String> taken = new ArrayList<>();
        for (Skin s : all()) taken.add(s.name());
        String n = name;
        for (int i = 2; taken.contains(n); i++) n = name + " " + i;
        return n;
    }

    public void delete(Skin s) {
        for (File f : s.dir.listFiles()) f.delete();
        s.dir.delete();
    }

    /** Skin made of the given JSON over the same images; used for undo. */
    public Skin with(Skin s, String json) { return new Skin(s.id, s.dir, Skin.parse(json)); }

    private File fresh() throws IOException {
        File d = new File(root, "s" + System.currentTimeMillis());
        while (!d.mkdir()) {
            if (!d.exists()) throw new IOException("Could not create " + d);
            d = new File(root, d.getName() + "x");
        }
        return d;
    }

    // ---- images and zips from outside the app

    /** Stores a picked picture as image `key`, scaled down and re-encoded. */
    public void setImage(Skin s, String key, Uri uri) throws IOException {
        byte[] raw;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) { raw = read(in, 40 << 20); }
        store(raw, new File(s.dir, key + ".png"));
    }

    private static void store(byte[] raw, File to) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
        if (o.outWidth < 1 || o.outHeight < 1) throw new IOException("This is not a picture Android can read");
        if (o.outWidth > MAX_SOURCE_SIDE || o.outHeight > MAX_SOURCE_SIDE) throw new IOException("The picture is too large");
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > MAX_SIDE) o.inSampleSize *= 2;
        Bitmap b = BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
        if (b == null) throw new IOException("The picture is damaged");
        File tmp = new File(to.getPath() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) { b.compress(Bitmap.CompressFormat.PNG, 100, out); }
        if (!tmp.renameTo(to)) throw new IOException("Could not save the picture");
    }

    public void exportTo(Skin s, Uri uri) throws IOException {
        try (ZipOutputStream z = new ZipOutputStream(ctx.getContentResolver().openOutputStream(uri, "wt"))) {
            z.putNextEntry(new ZipEntry(JSON));
            z.write(s.toJson().getBytes("UTF-8"));
            for (String n : IMAGES) {
                File f = s.image(n.replace(".png", ""));
                if (f == null || !f.isFile()) continue;
                z.putNextEntry(new ZipEntry(n));
                try (InputStream in = new FileInputStream(f)) { z.write(read(in, MAX_IMAGE)); }
            }
        }
    }

    /** Only exact known names are accepted, everything is size-limited while inflating, and images are re-encoded. */
    public Skin importFrom(Uri uri) throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        try (ZipInputStream z = new ZipInputStream(ctx.getContentResolver().openInputStream(uri))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                boolean json = e.getName().equals(JSON);
                if (!json && !IMAGES.contains(e.getName())) throw new IOException("Unexpected file in the skin: " + short_(e.getName()));
                if (files.put(e.getName(), read(z, json ? MAX_JSON : MAX_IMAGE)) != null) throw new IOException("The skin contains a file twice");
            }
        } catch (IllegalArgumentException | EOFException | ZipException e) { throw new IOException("The zip file is damaged"); }
        if (!files.containsKey(JSON)) throw new IOException("This is not a skin: it has no skin.json");
        String text = new String(files.get(JSON), "UTF-8");
        if (Skin.parse(text).length() == 0) throw new IOException("The skin.json in this file is damaged");
        File dir = fresh();
        Skin s = new Skin(dir.getName(), dir, Skin.parse(text));
        try {
            for (String n : IMAGES) if (files.containsKey(n)) store(files.get(n), new File(dir, n));
            s.rename(free(s.name()));
            for (String n : IMAGES) if (!files.containsKey(n)) s.set(n.replace(".png", ""), "");
            save(s);
        } catch (IOException e) { delete(s); throw e; }
        return s;
    }

    private static String short_(String s) { return s.length() > 40 ? s.substring(0, 40) + "…" : s; }

    static byte[] read(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        for (int n; (n = in.read(b)) > 0; ) {
            out.write(b, 0, n);
            if (out.size() > max) throw new IOException("The file is too large");
        }
        return out.toByteArray();
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        try (InputStream i = in; OutputStream o = out) { o.write(read(i, MAX_IMAGE)); }
    }
}
