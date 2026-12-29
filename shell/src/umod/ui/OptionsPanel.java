package umod.ui;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Display;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

import umod.app.Shell;
import umod.engine.Engine;

/** Settings, sliding in from the left: section icons on the edge, one searchable list beside them. */
public final class OptionsPanel extends FrameLayout {
    private static final class Entry {
        final View view; final String words; final Label head;
        Entry(View view, String words, Label head) { this.view = view; this.words = words; this.head = head; }
    }

    private final Shell shell;
    private final LinearLayout panel, list, rail;
    private final ScrollView scroll;
    private final List<Entry> entries = new ArrayList<>();
    private final SelectScreen.Field search;
    private final Label none;
    private Label head;

    /** Nothing in it reacts while it closes. */
    @Override public boolean onInterceptTouchEvent(android.view.MotionEvent e) { return !isEnabled(); }

    public OptionsPanel(final Shell shell) {
        super(shell.act);
        this.shell = shell;
        final Context c = getContext();
        setBackgroundColor(0x80000000);
        setClickable(true);
        setContentDescription("Close options");
        setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { shell.closeOverlay(OptionsPanel.this); } });

        panel = new LinearLayout(c);
        panel.setClickable(true);
        panel.setBackgroundColor(Ui.mix(Ui.bg, Ui.text, 0.05f));
        panel.setPadding(0, shell.insetTop(), 0, 0);
        int width = Math.min(Math.round(getResources().getDisplayMetrics().widthPixels * 0.9f), Ui.px(440));
        addView(panel, new LayoutParams(width, -1));
        rail = new LinearLayout(c);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setBackgroundColor(Ui.mix(Ui.bg, 0xff000000, 0.25f));
        rail.setPadding(0, Ui.px(12), 0, 0);
        panel.addView(rail, Ui.line(56, -1, 0, 0, 0, 0, 0));

        LinearLayout right = new LinearLayout(c);
        right.setOrientation(LinearLayout.VERTICAL);
        panel.addView(right, Ui.line(0, -1, 1, 0, 0, 0, 0));
        right.addView(new Label(c, "Options", 30, Label.TITLE), Ui.line(-1, -2, 0, 16, 20, 16, 14));
        search = new SelectScreen.Field(c, "Search options");
        right.addView(search, Ui.line(-1, 48, 0, 8, 0, 12, 8));
        scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, 0, 0, Ui.px(32) + shell.insetBottom());
        scroll.addView(list);
        right.addView(scroll, Ui.line(-1, 0, 1, 0, 0, 0, 0));
        none = new Label(c, "No option matches.", 15, Label.DIM);
        none.setVisibility(GONE);
        list.addView(none, Ui.line(-1, -2, 0, 16, 20, 16, 0));
        fill(c);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int d) {}
            @Override public void afterTextChanged(Editable e) { filter(e.toString().toLowerCase(Locale.ROOT).trim()); }
        });

        setAlpha(0);
        animate().alpha(1).setDuration(140);
        panel.setTranslationX(-width * 0.6f);
        panel.animate().translationX(0).setDuration(Prefs.on(Prefs.MOTION) ? 220 : 0).setInterpolator(new DecelerateInterpolator(2.5f));
    }

    private void fill(final Context c) {
        section("volume", "Sound");
        add(new Rows.Slide(c, "Preview volume", 0, 1, Prefs.num(Prefs.VOLUME, 0.7f), true, new Rows.OnNum() {
            @Override public void set(float v, boolean done) { shell.preview.volume(v); if (done) Prefs.set(Prefs.VOLUME, v); }
        }), "preview volume music sound");

        section("gear", "Interface");
        add(new Rows.Slide(c, "Interface size", 0.85f, 1.2f, Prefs.num(Prefs.SCALE, 1), true, new Rows.OnNum() {
            @Override public void set(float v, boolean done) { if (done) { Prefs.set(Prefs.SCALE, Math.round(v * 20) / 20f); shell.rebuild(); } }
        }), "interface size ui scale text");
        toggle("Animations", "Off makes every change instant", Prefs.MOTION, new Runnable() { @Override public void run() { shell.applySettings(); } });
        toggle("Tilt parallax", "Background shifts as the phone tilts", Prefs.PARALLAX, new Runnable() { @Override public void run() { shell.applySettings(); } });
        toggle("Vibrate on tap", null, Prefs.HAPTICS, null);
        add(new Rows.Action(c, "skins", "Skins", "Tiles, board and interface colours", new Runnable() {
            @Override public void run() { shell.closeOverlay(OptionsPanel.this); shell.show(new SkinsScreen(shell)); }
        }), "skins theme colour tiles board");

        section("tiles", "Gameplay");
        toggle("Show HUD", "Off shows the game's own score", Prefs.HUD, new Runnable() { @Override public void run() { shell.applySettings(); } });
        add(new Rows.Action(c, "edit", "HUD layout", "Move, resize and recolour it", new Runnable() {
            @Override public void run() { shell.closeOverlay(OptionsPanel.this); shell.editSkin(shell.skin, "HUD"); }
        }), "hud layout score speed position");
        toggle("Offer a revive", "After a miss you have 5 seconds to go on. Only the part before it is scored", Prefs.REVIVE, null);
        toggle("Ask before quitting", "Confirm Quit in the pause menu", Prefs.CONFIRM_QUIT, null);

        section("screen", "Display");
        toggle("Keep screen on", "No dimming while UMOD is open", Prefs.AWAKE, new Runnable() { @Override public void run() { shell.applySettings(); } });
        final List<Integer> rates = rates();
        String[] names = new String[rates.size()];
        for (int i = 0; i < names.length; i++) names[i] = rates.get(i) == 0 ? "Highest" : rates.get(i) + " Hz";
        add(new Rows.Pick(c, "Frame rate", names, Math.max(0, rates.indexOf(Prefs.whole(Prefs.FPS, 0))), new Rows.OnPick() {
            @Override public void set(int i) { Prefs.set(Prefs.FPS, rates.get(i)); shell.applySettings(); }
        }), "frame rate fps hz refresh 60 90 120");

        section("data", "Data");
        add(new Rows.Action(c, "trash", "Clear scores", "Removes every local score and play count", new Runnable() {
            @Override public void run() {
                Sheet.confirm(shell, "Clear all scores?", "Every local score and play count is removed. Favourites and skins stay.", "Clear scores", "Keep them", true, new Runnable() {
                    @Override public void run() { shell.scores.clear(); shell.refresh(); shell.toast("Scores cleared"); }
                });
            }
        }), "clear scores delete reset data");

        section("info", "About");
        String version = "";
        try { version = " " + c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException e) { throw new IllegalStateException(e); }
        add(new Label(c, "UMOD" + version + "\n" + Ui.group(shell.songs.size()) + " songs. Engine " + (Engine.ready() ? "ready" : "still starting")
                + ".\n\nDifficulty stars are our own estimate from tile density and speed. Grades come only from the stars and crowns the game awards: three stars are an A, and the crowns of an Endless run lead from S to SSS.\n\nImported recordings are turned into notes on this phone by two networks of our own. The one that hears notes was trained on Slakh2100, the Lakh MIDI Dataset, GuitarSet, vocadito and VocalSet, the one that hears singing on the same and on URSing (all CC BY 4.0; authors in assets/umod/listen.LICENSE.txt and voices.LICENSE.txt).", 14.5f, Label.DIM), "about version difficulty grades import licence license slakh lakh guitarset ursing vocalset vocadito slakh");
    }

    /** 0 (highest) and the refresh rates this display really offers. */
    private List<Integer> rates() {
        TreeSet<Integer> found = new TreeSet<>();
        Display d = shell.act.getWindowManager().getDefaultDisplay();
        if (Build.VERSION.SDK_INT >= 23) for (Display.Mode m : d.getSupportedModes()) { // only those at the current resolution are used
            if (m.getPhysicalWidth() == d.getMode().getPhysicalWidth() && m.getPhysicalHeight() == d.getMode().getPhysicalHeight()) found.add(Math.round(m.getRefreshRate()));
        }
        else found.add(Math.round(d.getRefreshRate()));
        List<Integer> out = new ArrayList<>(found);
        while (out.size() > 4) out.remove(1);
        out.add(0, 0);
        return out;
    }

    private void section(String icon, String name) {
        final Label h = head = new Label(getContext(), name, 20, Label.TITLE);
        list.addView(h, Ui.line(-1, -2, 0, 16, 24, 16, 6));
        rail.addView(new Btn(getContext(), Btn.BARE, icon, null, name, new Runnable() {
            @Override public void run() {
                search.setText(""); // a filtered list may not hold this section
                scroll.post(new Runnable() { @Override public void run() { scroll.smoothScrollTo(0, h.getTop() - Ui.px(12)); } });
            }
        }), Ui.line(48, 52, 0, 4, 0, 4, 0));
    }

    private void add(View v, String words) {
        boolean text = v instanceof Label;
        list.addView(v, Ui.line(-1, -2, 0, text ? 16 : 0, text ? 4 : 0, text ? 16 : 0, 0));
        entries.add(new Entry(v, words + " " + head.getText().toString().toLowerCase(Locale.ROOT), head));
    }

    private void toggle(String label, String hint, final String key, final Runnable after) {
        add(new Rows.Switch(getContext(), label, hint, Prefs.on(key), new Rows.OnFlag() {
            @Override public void set(boolean v) { Prefs.set(key, v); if (after != null) after.run(); }
        }), (label + " " + hint).toLowerCase(Locale.ROOT));
    }

    private void filter(String q) {
        for (Entry e : entries) e.head.setVisibility(GONE);
        boolean any = false;
        for (Entry e : entries) {
            boolean hit = e.words.contains(q);
            e.view.setVisibility(hit ? VISIBLE : GONE);
            if (hit) { e.head.setVisibility(VISIBLE); any = true; }
        }
        none.setVisibility(any ? GONE : VISIBLE);
    }
}
