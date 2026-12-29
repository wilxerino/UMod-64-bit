package umod.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import umod.engine.Engine;
import umod.make.Charter;
import umod.make.Importer;
import umod.make.Maker;
import umod.skin.BoardArt;
import umod.skin.Skin;
import umod.skin.SkinCompiler;
import umod.skin.SkinStore;
import umod.song.Imports;
import umod.song.MidiSites;
import umod.song.Preview;
import umod.song.Scores;
import umod.song.Song;
import umod.ui.Backdrop;
import umod.ui.FindScreen;
import umod.ui.Label;
import umod.ui.MenuScreen;
import umod.ui.OptionsPanel;
import umod.ui.PlayLayer;
import umod.ui.Prefs;
import umod.ui.ResultsScreen;
import umod.ui.Rows;
import umod.ui.Screen;
import umod.ui.SelectScreen;
import umod.ui.Sheet;
import umod.ui.SkinEditor;
import umod.ui.Ui;

/**
 * The whole interface, added on top of whatever `root` already holds (the engine's view). The host activity installs
 * an Engine backend first and forwards its callbacks here.
 */
public final class Shell implements Engine.Listener {
    public interface OnUri { void use(Uri uri) throws IOException; }

    public final Activity act;
    public final SkinStore store;
    public final Scores scores;
    public final Preview preview;
    public final Imports imports;
    /** Our own layer inside the host's root. */
    public final FrameLayout root;
    public List<Song> songs = Collections.emptyList();
    public Song current;
    public volatile Skin skin;
    public BoardArt art;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final Deque<Screen> stack = new ArrayDeque<>();
    private final Random dice = new Random();
    private FrameLayout stage, overlays;
    private Backdrop backdrop;
    private PlayLayer play;
    private SelectScreen select;
    private Label toast;
    private int top, bottom, compiling;
    private boolean resumed, playing, waiting, auto;
    private float speed;
    private Engine.Result missed; // the run at the miss a revive is offered for
    private Scores.Run counted;   // the part of this run before its first revive, already recorded
    private int before, revives;
    private OnUri onUri;
    private Object shared;
    private Importer importer;
    private Sheet.Progress progress;
    private String doing = "";
    private float done;

    public Shell(Activity activity, FrameLayout host) {
        act = activity;
        Prefs.init(act);
        store = new SkinStore(act);
        scores = new Scores(act);
        scores.endless = Prefs.on(Prefs.ENDLESS);
        preview = new Preview(act);
        imports = new Imports(act);
        preview.volume(Prefs.num(Prefs.VOLUME, 0.7f));
        skin = store.active();
        art = new BoardArt(skin);
        Ui.apply(act, skin);
        window();
        root = new FrameLayout(act);
        host.addView(root, new FrameLayout.LayoutParams(-1, -1));
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) { insets(in); return in.consumeSystemWindowInsets(); }
        });
        Engine.setListener(this);
        build();
        applySettings();
        compile();
        loadSongs();
    }

    // ---- window

    private void window() {
        act.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        Window w = act.getWindow();
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams p = w.getAttributes();
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(p);
        }
        fullscreen();
    }

    private void fullscreen() {
        act.getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private void insets(WindowInsets in) {
        int cut = Build.VERSION.SDK_INT >= 28 && in.getDisplayCutout() != null ? in.getDisplayCutout().getSafeInsetTop() : 0;
        int below = in.getSystemWindowInsetBottom();
        if (cut == top && below == bottom) return;
        top = cut;
        bottom = below;
        for (Screen s : stack) { s.setPadding(0, top, 0, bottom); s.typing(insetBottom() != bottom); }
        overlays.setPadding(0, 0, 0, below > Ui.dp(120) ? below : 0); // only the keyboard is that tall
    }

    public int insetTop() { return top; }
    /** Bottom inset without the keyboard. */
    public int insetBottom() { return bottom > Ui.dp(120) ? 0 : bottom; }

    /** Applies every option that is not simply read where it is used. */
    /** The display mode for the chosen frame rate at the current resolution; the fastest one when none is chosen or offered. */
    @android.annotation.TargetApi(23)
    static Display.Mode mode(Activity act) {
        int fps = Prefs.whole(Prefs.FPS, 0);
        Display d = act.getWindowManager().getDefaultDisplay();
        Display.Mode now = d.getMode(), best = now;
        for (Display.Mode m : d.getSupportedModes()) {
            if (m.getPhysicalWidth() != now.getPhysicalWidth() || m.getPhysicalHeight() != now.getPhysicalHeight()) continue;
            if (Math.round(m.getRefreshRate()) == fps) return m;
            if (m.getRefreshRate() > best.getRefreshRate()) best = m;
        }
        return best;
    }

    public void applySettings() {
        Window w = act.getWindow();
        if (Prefs.on(Prefs.AWAKE)) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowManager.LayoutParams p = w.getAttributes();
        if (Build.VERSION.SDK_INT >= 23) p.preferredDisplayModeId = mode(act).getModeId();
        else p.preferredRefreshRate = Prefs.whole(Prefs.FPS, 0);
        w.setAttributes(p);
        android.util.DisplayMetrics dm = act.getResources().getDisplayMetrics();
        Engine.setLaneLines(skin.color("line"), skin.num("lineWidth") * dm.density / dm.widthPixels);
        Engine.setHoldLabel(skin.flag("holdCount") ? skin.color("holdLabel") : 0);
        Engine.setFlag("hideEngineHud", Prefs.on(Prefs.HUD));
        Engine.setFlag("noEffects", !skin.flag("effects"));
        backdrop.sense(resumed && !playing);
        backdrop.lively(!stack.isEmpty() && stack.peek().lively());
    }

    // ---- pages

    private void build() {
        root.removeAllViews();
        play = new PlayLayer(this);
        root.addView(play, new FrameLayout.LayoutParams(-1, -1));
        stage = new FrameLayout(act);
        stage.setClickable(true); // the engine below must not see touches meant for a menu
        backdrop = new Backdrop(act);
        stage.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
        root.addView(stage, new FrameLayout.LayoutParams(-1, -1));
        overlays = new FrameLayout(act);
        root.addView(overlays, new FrameLayout.LayoutParams(-1, -1));
        overlays.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            @Override public void onChildViewAdded(View p, View v) { cover(); }
            @Override public void onChildViewRemoved(View p, View v) { cover(); }
            /** Screen readers must not wander into the page under an open sheet. */
            private void cover() {
                int n = overlays.getChildCount();
                stage.setImportantForAccessibility(n > 0 ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                for (int i = 0; i < n; i++) overlays.getChildAt(i).setImportantForAccessibility(i < n - 1 ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            }
        });
        toast = new Label(act, "", 14.5f, Label.STRONG);
        toast.setPadding(Ui.px(18), Ui.px(12), Ui.px(18), Ui.px(12));
        toast.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 19) toast.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(toast, Ui.at(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 24, 0, 24, 96));
        select = null;
        stack.clear();
        show(new MenuScreen(this));
    }

    /** Creates every page again, for settings that change all measurements. The options panel stays open. */
    public void rebuild() {
        Ui.apply(act, skin);
        boolean selecting = stack.peek() == select && select != null;
        build();
        if (selecting) show(select());
        applySettings();
        options();
    }

    public SelectScreen select() {
        if (select == null) select = new SelectScreen(this);
        return select;
    }

    public void show(Screen s) {
        Screen old = stack.peek();
        if (old == s) return;
        stack.push(s);
        swap(old, s, 1);
    }

    /** One step back. Returns false on the first page. */
    public boolean back() {
        if (stack.size() < 2) return false;
        Screen old = stack.pop();
        swap(old, stack.peek(), -1);
        return true;
    }

    private void swap(final Screen old, Screen in, int dir) {
        boolean move = Prefs.on(Prefs.MOTION) && old != null;
        if (old != null) {
            old.hidden();
            old.animate().cancel();
            old.animate().alpha(0).translationX(-dir * Ui.dp(40)).setDuration(move ? 110 : 0).withEndAction(new Runnable() {
                @Override public void run() { if (old != stack.peek()) stage.removeView(old); }
            });
        }
        in.animate().cancel();
        if (in.getParent() != null) stage.removeView(in);
        stage.addView(in, new FrameLayout.LayoutParams(-1, -1));
        in.setPadding(0, top, 0, bottom);
        in.setAlpha(move ? 0 : 1);
        in.setTranslationX(move ? dir * Ui.dp(40) : 0);
        in.animate().alpha(1).translationX(0).setDuration(move ? 180 : 0).setInterpolator(new android.view.animation.DecelerateInterpolator(2)).withEndAction(null);
        in.shown();
        backdrop.lively(in.lively());
    }

    /** Re-reads scores and songs on the open page. */
    public void refresh() { if (!stack.isEmpty()) stack.peek().shown(); }

    public void options() { overlay(new OptionsPanel(this)); }

    public void overlay(View v) { overlays.addView(v, new FrameLayout.LayoutParams(-1, -1)); }

    public void closeOverlay(final View v) {
        keyboard(null);
        v.setEnabled(false); // swallows touches while it fades, see Sheet and OptionsPanel
        v.animate().alpha(0).setDuration(Prefs.on(Prefs.MOTION) ? 120 : 0).withEndAction(new Runnable() { @Override public void run() { overlays.removeView(v); } });
    }

    public void toast(String s) {
        toast.setText(s);
        toast.setTextColor(Ui.onAccent);
        toast.setBackgroundColor(Ui.accent);
        toast.animate().cancel();
        toast.setAlpha(1);
        toast.setVisibility(View.VISIBLE);
        toast.animate().alpha(0).setStartDelay(2600 + 50 * s.length()).setDuration(200).withEndAction(new Runnable() { @Override public void run() { toast.setVisibility(View.GONE); } });
    }

    /** Opens the keyboard for a field, or closes it when given null. */
    public void keyboard(final View field) {
        final InputMethodManager m = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (field == null) m.hideSoftInputFromWindow(root.getWindowToken(), 0);
        else field.postDelayed(new Runnable() { @Override public void run() { m.showSoftInput(field, 0); } }, 120);
    }

    // ---- songs

    private void loadSongs() {
        new Thread("umod-index") {
            @Override public void run() {
                try {
                    Importer.clean(act);
                    final List<Song> l = Song.load(act);
                    for (Song s : imports.load()) insert(l, s);
                    main.post(new Runnable() { @Override public void run() { loaded(l); } });
                } catch (IOException e) { throw new IllegalStateException("songs.json is missing or damaged", e); }
            }
        }.start();
    }

    private void loaded(List<Song> l) {
        songs = l;
        int last = Prefs.whole(Prefs.LAST, 0);
        for (Song s : l) if (s.mid == last) current = s;
        if (current == null) current = l.get(dice.nextInt(l.size()));
        if (resumed && !playing) preview.play(current);
        refresh();
        importShared();
    }

    /** Keeps the list in the order of the index: by title. */
    private static void insert(List<Song> l, Song s) {
        int i = 0;
        String t = s.title.toLowerCase(Locale.ROOT);
        while (i < l.size() && l.get(i).title.toLowerCase(Locale.ROOT).compareTo(t) < 0) i++;
        l.add(i, s);
    }

    // ---- imported songs

    /** The import button: what can be done with the selected import, or a file picker. */
    public void importer() {
        if (importer != null) { follow(); return; }
        final Song s = current;
        if (s == null || s.chart == null) { askFile(); return; }
        Sheet.menu(this, s.title, new String[]{"Import another song", "Difficulty: " + Imports.level(s), "Rename", "Change artist", "Delete"}, -1, new Rows.OnPick() {
            @Override public void set(int i) { if (i == 0) askFile(); else edit(s, i - 1); }
        });
    }

    /** What holding a song in the list offers. The game's own songs are part of the app and can only lose their scores. */
    public void menu(final Song s) {
        final boolean own = s.chart != null, liked = scores.favourite(s.mid);
        List<String> l = new ArrayList<>(Arrays.asList("Play", liked ? "Remove from favourites" : "Add to favourites"));
        if (own) l.addAll(Arrays.asList("Difficulty: " + Imports.level(s), "Rename", "Change artist", "Delete"));
        if (scores.plays(s.mid) > 0) l.add(own ? 5 : 2, "Clear scores");
        final String[] items = l.toArray(new String[0]);
        Sheet.menu(this, s.title, items, -1, new Rows.OnPick() {
            @Override public void set(int i) {
                if (i == 0) play(s);
                else if (i == 1) { scores.favourite(s.mid, !liked); refresh(); }
                else if (items[i].equals("Clear scores")) Sheet.confirm(Shell.this, "Clear the scores of " + s.title + "?", own ? "Every run on this difficulty is removed. The song stays." : "Every run on this song is removed. The song stays.", "Clear", "Keep them", true, new Runnable() {
                    @Override public void run() { scores.forget(new int[]{s.mid}); if (liked) scores.favourite(s.mid, true); refresh(); }
                });
                else edit(s, items[i].equals("Delete") ? 3 : i - 2);
            }
        });
    }

    /** Changes an import. 0 difficulty, 1 title, 2 artist, 3 delete */
    private void edit(final Song s, int what) {
        switch (what) {
            case 0: chooseLevel(s); break;
            case 1: Sheet.prompt(this, "Rename song", s.title, "Rename", new Sheet.OnText() { @Override public void set(String t) { if (!t.trim().isEmpty()) change(s, s, t.trim(), s.artist); } }); break;
            case 2: Sheet.prompt(this, "Artist", s.artist, "Save", new Sheet.OnText() { @Override public void set(String t) { change(s, s, s.title, t.trim()); } }); break;
            default: Sheet.confirm(this, "Delete " + s.title + "?", "The song and its scores on every difficulty are removed. The file you imported is not touched.", "Delete", "Keep it", true, new Runnable() { @Override public void run() { delete(s); } });
        }
    }

    private void askFile() {
        Sheet.choose(this, "Import a song", "MIDI files hold the exact notes and work best. In a recording the notes are worked out by listening, on this phone: solo piano comes out well, a full band only roughly.", new String[][]{
                {"search", "Find MIDI files", "Searches BitMidi and midisfree.com. Needs internet"},
                {"import", "Choose a file", "MIDI, MP3, M4A, OGG, FLAC or WAV from this phone"}}, new Rows.OnPick() {
            @Override public void set(int i) {
                if (i == 0) { if (!(stack.peek() instanceof FindScreen)) show(new FindScreen(Shell.this)); return; }
                // Many file apps do not know .mid as audio, so nothing is filtered
                pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), new OnUri() { @Override public void use(Uri uri) { importSong(uri); } });
            }
        });
    }

    /** @param from a Uri or a MidiSites.Hit */
    public void importSong(final Object from) {
        if (songs.isEmpty()) { shared = from; return; } // until the song list is there, which the result is added to
        if (importer != null) { if (!playing) follow(); return; }
        doing = "Reading the file";
        done = 0;
        final Importer[] me = new Importer[1];
        importer = me[0] = new Importer(act, imports, Prefs.num(Prefs.LEVEL, 1), new Importer.Listener() {
            @Override public void progress(final String name, final float at) {
                main.post(new Runnable() { @Override public void run() { if (importer != me[0]) return; doing = name; done = at; if (progress != null) progress.set(name, at); } });
            }
            @Override public void done(final Song s, final String error) {
                main.post(new Runnable() { @Override public void run() { if (importer == me[0]) imported(from, s, error); else if (s != null) imports.delete(s); } });
            }
        });
        if (!playing) follow();
        importer.start(from);
    }

    private void follow() {
        if (progress != null) progress.close();
        progress = new Sheet.Progress(this, "Making a piano version", "A recording takes from a few seconds to a minute. You can hide this and keep using the app.", new Runnable() {
            /** A stalled download may take a while to notice; it is no longer waited for. */
            @Override public void run() { if (importer != null) importer.stop(); importer = null; progress = null; }
        });
        progress.set(doing, done);
    }

    private void imported(Object from, Song s, String error) {
        importer = null;
        if (progress != null) progress.close();
        progress = null;
        if (error != null) {
            if (from instanceof MidiSites.Hit && !playing) browser((MidiSites.Hit) from, error);
            else toast(error);
        }
        if (s == null) return;
        scores.forget(Imports.mids(s)); // of a deleted import that had this id
        List<Song> l = new ArrayList<>(songs);
        insert(l, s);
        songs = l;
        if (playing || stack.peek() instanceof SkinEditor) { toast(s.title + " is ready under Imported"); return; }
        if (stack.peek() instanceof FindScreen) back();
        if (stack.peek() != select()) show(select());
        select().reveal(s);
        chooseLevel(s);
    }

    /** For when a site does not let the app have a file. */
    private void browser(final MidiSites.Hit h, String error) {
        Sheet.confirm(this, "Download it in your browser?", error + ". You can open its page, download the file there and then open it with UMod, or pick it with Choose a file.", "Open page", "Cancel", false, new Runnable() {
            @Override public void run() {
                try { act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(h.page))); }
                catch (RuntimeException e) { Log.w("umod", "page not opened", e); toast("This phone has no browser"); }
            }
        });
    }

    /** A file another app opened with or shared to this one. */
    public void open(Intent i) {
        if (i == null || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        Uri uri;
        try { uri = Intent.ACTION_VIEW.equals(i.getAction()) ? i.getData() : Intent.ACTION_SEND.equals(i.getAction()) ? (Uri) i.getParcelableExtra(Intent.EXTRA_STREAM) : null; }
        catch (RuntimeException e) { Log.w("umod", "not a file", e); return; } // any app can send anything
        if (uri == null) return;
        // A file: address could name this app's own private files
        if (!"content".equals(uri.getScheme())) { toast("This file cannot be opened from there. Use Import instead"); return; }
        shared = uri;
        importShared();
    }

    /** Waits for the song list, which the finished import is added to. */
    private void importShared() {
        if (shared == null || songs.isEmpty()) return;
        Object from = shared;
        shared = null;
        importSong(from);
    }

    private void chooseLevel(final Song s) {
        final List<Song> levels;
        Maker notes;
        try { levels = imports.levels(s); notes = imports.notes(s); }
        catch (IOException e) { toast(e.getMessage()); return; }
        if (notes != null) {
            new Sheet.Level(this, s.title, notes, levels, s.level, s.tileSpeed, new Sheet.Level.Done() {
                @Override public void set(Song level, Charter own, float at, float tileSpeed) {
                    Prefs.set(Prefs.LEVEL, at); // the next import starts there
                    s.tileSpeed = tileSpeed;
                    if (level != null) { level.tileSpeed = tileSpeed; change(s, level, s.title, s.artist); return; }
                    boolean liked = scores.favourite(s.mid);
                    try {
                        Song n = imports.own(s, own, at);
                        scores.forget(new int[]{n.mid});
                        if (liked) { scores.favourite(s.mid, false); scores.favourite(n.mid, true); }
                        swap(s, n);
                    } catch (IOException e) { toast(e.getMessage()); }
                }
            });
            return;
        }
        String[] names = new String[levels.size()];
        int now = 0;
        for (int i = 0; i < names.length; i++) {
            Song v = levels.get(i);
            if (v.mid == s.mid) now = i;
            names[i] = Imports.level(v) + "   " + Ui.one(v.stars) + " stars, " + Ui.group(v.tiles) + " tiles, " + Ui.one(v.speed) + "/s";
        }
        Sheet.menu(this, "Difficulty", names, now, new Rows.OnPick() { @Override public void set(int i) { change(s, levels.get(i), s.title, s.artist); } });
    }

    private void change(Song old, Song level, String title, String artist) {
        try {
            Song s = imports.save(level, title, artist);
            if (s.mid != old.mid && scores.favourite(old.mid)) { scores.favourite(old.mid, false); scores.favourite(s.mid, true); }
            swap(old, s);
        } catch (IOException e) { toast(e.getMessage()); }
    }

    private void swap(Song old, Song s) {
        List<Song> l = new ArrayList<>(songs);
        l.remove(old);
        insert(l, s);
        songs = l;
        select().reveal(s);
    }

    private void delete(Song s) {
        imports.delete(s);
        scores.forget(Imports.mids(s));
        List<Song> l = new ArrayList<>(songs);
        int i = l.indexOf(s);
        l.remove(s);
        songs = l;
        if (current == s) preview(l.get(Math.min(i, l.size() - 1)));
        refresh();
    }

    /** Makes a song the current one and plays its preview. */
    public void preview(Song s) {
        current = s;
        Prefs.set(Prefs.LAST, s.mid);
        preview.play(s);
    }

    public void random() { if (!songs.isEmpty()) preview(random(current, songs)); }

    /** A random entry of the list that is not `not`, or null when there is none. */
    public Song random(Song not, List<Song> from) {
        if (from.isEmpty() || from.size() == 1 && from.get(0) == not) return null;
        Song s;
        do s = from.get(dice.nextInt(from.size())); while (s == not);
        return s;
    }

    // ---- skins

    /** Makes a skin the active one: our own look now, the engine's textures as soon as they are rendered. */
    public void useSkin(Skin s) {
        skin = s;
        art = new BoardArt(s);
        Prefs.set(Prefs.SKIN, s.id);
        Ui.apply(act, s);
        Ui.retheme(root);
        applySettings();
        compile();
    }

    /** Opens the editor; built-in skins are copied first. */
    public void editSkin(Skin s, String tab) {
        try {
            if (s.preset()) useSkin(store.duplicate(s));
            show(new SkinEditor(this, skin.copy(), tab));
        } catch (IOException e) { toast("Could not copy the skin: " + e.getMessage()); }
    }

    private void compile() {
        final Skin used = skin, s = used.copy();
        android.graphics.Point size = new android.graphics.Point();
        act.getWindowManager().getDefaultDisplay().getRealSize(size);
        final float aspect = Math.max(size.x, size.y) / (float) Math.min(size.x, size.y);
        compiling++;
        work.execute(new Runnable() {
            @Override public void run() {
                String error = null;
                if (used == skin) { // a newer edit makes this one pointless
                    try { if (SkinCompiler.install(act, s, aspect, Engine.overrideDir())) Engine.applySkin(); }
                    catch (IOException | RuntimeException | OutOfMemoryError e) { Log.e("umod", "skin not compiled", e); error = "The board could not be skinned: " + e.getMessage(); }
                }
                final String message = error;
                main.post(new Runnable() { @Override public void run() { compiling--; if (message != null) toast(message); start(); } });
            }
        });
    }

    // ---- playing

    public void play(Song s) {
        current = s;
        Prefs.set(Prefs.LAST, s.mid);
        preview.stop();
        playing = waiting = true;
        missed = null;
        counted = null;
        revives = 0;
        auto = Prefs.on(Prefs.AUTO);
        speed = Prefs.num(Prefs.SPEED, 1);
        play.load(s, auto, Scores.mods(auto, scores.endless, speed));
        stage.setVisibility(View.GONE);
        applySettings();
        start();
    }

    /** Starts the waiting song once the engine has booted and the skin is in place. */
    private void start() {
        if (!waiting || compiling > 0 || !Engine.ready()) return;
        waiting = false;
        Engine.setFlag("autoplay", auto);
        Engine.setFlag("endless", scores.endless);
        Engine.setFlag("revive", Prefs.on(Prefs.REVIVE));
        Engine.setSpeed(speed);
        Engine.setTileSpeed(current.tileSpeed);
        if (current.chart != null) Engine.play(current.mid, current.chart, current.tempo);
        else Engine.play(current.mid);
    }

    /** Gives up on the song, loading or playing; the engine reports no result for it. */
    public void leaveSong() {
        boolean asked = !waiting;
        waiting = false;
        if (asked) Engine.quit();
        leave();
    }

    private void leave() {
        playing = waiting = false;
        play.ended();
        stage.setVisibility(View.VISIBLE);
        if (stack.peek() instanceof ResultsScreen) back();
        refresh();
        applySettings();
        preview.play(current);
    }

    @Override public void onReady() { start(); }

    @Override public void onStarted(int mid) {
        if (!playing) { Engine.quit(); return; } // cancelled while loading
        play.started();
        if (!resumed) play.pause();
    }

    @Override public void onMissed(Engine.Result r) {
        if (!playing) { Engine.quit(); return; }
        missed = r;
        play.offer(r.score, r.tiles);
        if (!resumed) endRun(); // nobody is there to answer
    }

    /** Goes on after a miss. The run counts up to its first revive, and is recorded right then. */
    public void revive() {
        if (counted == null) counted = record(missed);
        revives++;
        Engine.revive(true);
    }

    public void endRun() { Engine.revive(false); }

    private Scores.Run record(Engine.Result r) {
        before = scores.best(r.mid);
        Scores.Run run = new Scores.Run(r, auto, scores.endless, speed);
        if (!auto && run.tiles > 0) scores.add(r.mid, run);
        return run;
    }

    @Override public void onFinished(Engine.Result r) {
        if (!playing) return;
        playing = false;
        Scores.Run run = counted != null ? counted : record(r);
        String after = counted == null ? null : "Revived" + (revives > 1 ? " " + revives + " times" : "") + " and got to " + (r.tiles == 1 ? "1 tile" : Ui.group(r.tiles) + " tiles");
        play.ended();
        stage.setVisibility(View.VISIBLE);
        if (stack.peek() instanceof ResultsScreen) stage.removeView(stack.pop());
        show(new ResultsScreen(this, current, run, before, after));
        applySettings();
        preview.play(current);
    }

    /** Whether the app is in front and no song is being played. */
    public boolean active() { return resumed && !playing; }

    // ---- host callbacks

    public void onResume() {
        resumed = true;
        fullscreen();
        applySettings();
        if (!playing && current != null) preview.play(current);
    }

    public void onPause() {
        resumed = false;
        backdrop.sense(false);
        preview.stop();
        if (playing) play.pause();
    }

    public void onDestroy() {
        if (importer != null) importer.stop();
        if (!stack.isEmpty()) stack.peek().hidden(); // the skin editor keeps its last change
        preview.release();
        work.shutdown();
        scores.flush(); // the process ends right after this
        main.removeCallbacksAndMessages(null);
    }

    /** Returns false when the host should handle back itself (leave the app). */
    public boolean onBackPressed() {
        if (overlays.getChildCount() > 0) { closeOverlay(overlays.getChildAt(overlays.getChildCount() - 1)); return true; }
        if (playing) { play.back(); return true; }
        return stack.peek().back() || back();
    }

    /** Opens a system file picker. */
    public void pick(Intent i, OnUri f) {
        onUri = f;
        try { act.startActivityForResult(i, 7301); }
        catch (android.content.ActivityNotFoundException e) { toast("This phone has no file picker"); }
    }

    public void onActivityResult(int request, int result, Intent data) {
        if (request != 7301 || onUri == null) return;
        OnUri f = onUri;
        onUri = null;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null) return;
        try { f.use(data.getData()); }
        catch (IOException | SecurityException e) { Log.w("umod", "picked file rejected", e); toast(e.getMessage() == null ? "The file could not be read" : e.getMessage()); }
    }
}
