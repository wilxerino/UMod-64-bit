package umod.ui;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.List;

import umod.app.Shell;
import umod.make.Charter;
import umod.make.Maker;
import umod.song.Song;

/** Bottom sheet over everything: a menu, a question or a text prompt. Tapping outside or back closes it. */
public final class Sheet extends FrameLayout {
    public interface OnText { void set(String s); }

    private final Shell shell;
    private final LinearLayout box;

    private Sheet(final Shell shell, String title) {
        super(shell.act);
        this.shell = shell;
        setBackgroundColor(0x99000000);
        setClickable(true);
        setContentDescription("Close");
        setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { close(); } });
        box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClickable(true);
        box.setBackgroundColor(Ui.mix(Ui.bg, Ui.text, 0.06f));
        box.setPadding(0, Ui.px(22), 0, Ui.px(16) + shell.insetBottom());
        ScrollView scroll = new ScrollView(getContext());
        scroll.addView(box);
        LayoutParams p = Ui.at(-1, -2, Gravity.BOTTOM, 0, 80, 0, 0);
        addView(scroll, p);
        Label t = new Label(getContext(), title, 24, Label.TITLE);
        box.addView(t, Ui.line(-1, -2, 0, 20, 0, 20, 12));
    }

    private void open() {
        shell.overlay(this);
        setAlpha(0);
        animate().alpha(1).setDuration(140);
        box.setTranslationY(Ui.dp(60));
        box.animate().translationY(0).setDuration(200).setInterpolator(new DecelerateInterpolator(2.5f));
    }

    private void close() { shell.closeOverlay(this); }

    /** Nothing in it reacts while it closes. */
    @Override public boolean onInterceptTouchEvent(android.view.MotionEvent e) { return !isEnabled(); }

    public static void menu(Shell shell, String title, String[] items, int selected, final Rows.OnPick f) {
        final Sheet s = new Sheet(shell, title);
        for (int i = 0; i < items.length; i++) {
            final int at = i;
            Btn b = new Btn(shell.act, Btn.BARE, null, items[i], items[i], new Runnable() { @Override public void run() { s.close(); f.set(at); } });
            b.setSelected(i == selected);
            s.box.addView(b, Ui.line(-1, 48, 0, 12, 0, 12, 4));
        }
        s.open();
    }

    /** An explanation and what can be done; every choice closes the sheet. */
    public static void choose(Shell shell, String title, String text, String[][] choices, final Rows.OnPick f) {
        final Sheet s = new Sheet(shell, title);
        s.box.addView(new Label(shell.act, text, 14.5f, Label.DIM), Ui.line(-1, -2, 0, 20, 0, 20, 12));
        for (int i = 0; i < choices.length; i++) {
            final int at = i;
            s.box.addView(new Rows.Action(shell.act, choices[i][0], choices[i][1], choices[i][2], new Runnable() { @Override public void run() { s.close(); f.set(at); } }), Ui.line(-1, -2, 0, 4, 0, 4, 0));
        }
        s.open();
    }

    /** Rows that act at once; the sheet stays open until it is dismissed. */
    public static void rows(Shell shell, String title, View... rows) {
        Sheet s = new Sheet(shell, title);
        for (View r : rows) s.box.addView(r, Ui.line(-1, -2, 0, r instanceof Label ? 20 : 4, 0, r instanceof Label ? 20 : 4, r instanceof Label ? 8 : 0));
        s.open();
    }

    public static void confirm(Shell shell, String title, String text, String action, String cancel, boolean danger, final Runnable r) {
        final Sheet s = new Sheet(shell, title);
        s.box.addView(new Label(shell.act, text, 15.5f, Label.DIM), Ui.line(-1, -2, 0, 20, 0, 20, 20));
        s.buttons(new Btn(shell.act, danger ? Btn.DANGER : Btn.MAIN, null, action, action, new Runnable() { @Override public void run() { s.close(); r.run(); } }), cancel);
        s.open();
    }

    public static void prompt(final Shell shell, String title, String value, String action, final OnText f) {
        final Sheet s = new Sheet(shell, title);
        final Input in = new Input(shell.act, value, title);
        s.box.addView(in, Ui.line(-1, 52, 0, 16, 0, 16, 20));
        s.buttons(new Btn(shell.act, Btn.MAIN, null, action, action, new Runnable() { @Override public void run() { s.close(); f.set(in.getText().toString()); } }), "Cancel");
        s.open();
        in.requestFocus();
        in.selectAll();
        shell.keyboard(in);
    }

    /** What a long task is doing. Dismissing the sheet does not end the task. */
    public static final class Progress {
        private final Sheet sheet;
        private final Label stage;
        private final View bar;
        private float done;

        public Progress(Shell shell, String title, String text, final Runnable stop) {
            sheet = new Sheet(shell, title);
            stage = new Label(shell.act, "", 15.5f, Label.BODY);
            sheet.box.addView(stage, Ui.line(-1, -2, 0, 20, 0, 20, 10));
            bar = new View(shell.act) {
                private final android.graphics.Paint p = new android.graphics.Paint();
                @Override protected void onDraw(android.graphics.Canvas c) {
                    p.setColor(Ui.faint);
                    c.drawRect(0, 0, getWidth(), getHeight(), p);
                    p.setColor(Ui.accent);
                    c.drawRect(0, 0, getWidth() * done, getHeight(), p);
                }
            };
            sheet.box.addView(bar, Ui.line(-1, 4, 0, 20, 0, 20, 16));
            sheet.box.addView(new Label(shell.act, text, 13, Label.DIM), Ui.line(-1, -2, 0, 20, 0, 20, 20));
            sheet.buttons(new Btn(shell.act, Btn.DANGER, null, "Stop", "Stop", new Runnable() { @Override public void run() { sheet.close(); stop.run(); } }), "Hide");
            sheet.open();
        }

        public void set(String name, float done) {
            this.done = done;
            stage.setText(name + (done > 0 ? ", " + Math.round(done * 100) + "%" : ""));
            bar.invalidate();
        }

        public void close() { if (sheet.getParent() != null) sheet.close(); }
    }

    /** The difficulty of an import on one slider. Every place on it is worked out at once, so the facts under it are true. */
    public static final class Level {
        public interface Done { /** @param own the chart, or null when a level the song already has was chosen */ void set(Song level, Charter own, float at, float tileSpeed); }

        private final Sheet sheet;
        private final Maker notes;
        private final List<Song> levels;
        private final Label facts;
        private final Btn use;
        private float at, tileSpeed, shownAt = -1;
        private boolean busy;
        private Charter own;

        public Level(Shell shell, String title, Maker notes, List<Song> levels, float start, float startSpeed, final Done done) {
            this.notes = notes;
            this.levels = levels;
            at = start;
            tileSpeed = startSpeed;
            sheet = new Sheet(shell, "Difficulty");
            sheet.box.addView(new Label(shell.act, title, 15.5f, Label.BODY), Ui.line(-1, -2, 0, 20, 0, 20, 6));
            sheet.box.addView(new Rows.Slide(shell.act, "Easy to Insane", 0, Charter.LEVELS.length - 1, start, false, 0.01f, new Rows.OnNum() {
                @Override public void set(float v, boolean end) { at = v; work(); }
            }).words(new Rows.Words() { @Override public String of(float v) { return name(v); } }).nudge(), Ui.line(-1, -2, 0, 4, 0, 4, 0));
            sheet.box.addView(new Rows.Slide(shell.act, "Tile speed", 0.5f, 2, startSpeed, false, 0.01f, new Rows.OnNum() {
                @Override public void set(float v, boolean end) { tileSpeed = v; }
            }).nudge(), Ui.line(-1, -2, 0, 4, 0, 4, 6));
            facts = new Label(shell.act, "", 15.5f, Label.BODY);
            sheet.box.addView(facts, Ui.line(-1, -2, 0, 20, 0, 20, 6));
            sheet.box.addView(new Label(shell.act, "Tile speed is how fast the tiles come down; the song keeps its own speed. Every tile plays notes of the song and the rest play by themselves. A custom difficulty has its own scores, which start over when you change it.", 13, Label.DIM), Ui.line(-1, -2, 0, 20, 0, 20, 20));
            use = new Btn(shell.act, Btn.MAIN, null, "Use this", "Use this difficulty", new Runnable() { @Override public void run() { sheet.close(); done.set(ready(), own, at, tileSpeed); } });
            sheet.buttons(use, "Cancel");
            work();
            sheet.open();
        }

        static String name(float v) {
            int i = Math.round(v);
            return v == i ? Charter.LEVELS[i] : Charter.LEVELS[(int) v] + " to " + Charter.LEVELS[(int) v + 1] + ", " + Math.round((v - (int) v) * 100) + "%";
        }

        private Song ready() {
            for (Song s : levels) if (s.level == at) return s;
            return null;
        }

        private void say(float stars, int tiles, float speed) {
            facts.setText(Ui.one(stars) + " stars, " + Ui.group(tiles) + " tiles, " + String.format(java.util.Locale.ROOT, "%.2f", speed) + " rows/s");
            shownAt = at;
            use.setEnabled(true);
            use.invalidate();
        }

        /** One chart at a time; while the finger moves on, only the newest place counts. */
        private void work() {
            final Song s = ready();
            if (s != null) { own = null; say(s.stars, s.tiles, s.speed); return; }
            if (shownAt != at) { use.setEnabled(false); use.invalidate(); }
            if (busy) return;
            busy = true;
            final float v = at;
            new Thread("umod-level") {
                @Override public void run() {
                    Charter c = null;
                    try { c = notes.level(v); } catch (RuntimeException | OutOfMemoryError e) { android.util.Log.e("umod", "no chart at " + v, e); }
                    final Charter made = c;
                    facts.post(new Runnable() { @Override public void run() {
                        busy = false;
                        if (v != at) { work(); return; }
                        if (ready() != null) return;
                        if (made == null) { facts.setText("This difficulty cannot be made. Try another."); return; }
                        own = made;
                        say(made.stars, made.tiles, made.speed);
                    } });
                }
            }.start();
        }
    }

    private void buttons(Btn main, String cancel) {
        LinearLayout l = new LinearLayout(getContext());
        l.addView(new Btn(getContext(), Btn.SOFT, null, cancel, cancel, new Runnable() { @Override public void run() { close(); } }), Ui.line(0, 52, 1, 16, 0, 4, 0));
        l.addView(main, Ui.line(0, 52, 1, 4, 0, 16, 0));
        box.addView(l, Ui.line(-1, -2, 0, 0, 0, 0, 0));
    }

    /** Plain themed text field, also used for hex colours. */
    static final class Input extends android.widget.EditText implements Ui.Themed {
        Input(Context c, String value, String description) {
            super(c);
            setText(value);
            setContentDescription(description);
            setSingleLine();
            setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            theme();
        }

        @Override public void theme() {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(17));
            setTextColor(Ui.text);
            Ui.cursor(this);
            setHighlightColor(Ui.alpha(Ui.accent, 0.4f));
            setBackgroundColor(Ui.raised);
            setPadding(Ui.px(14), 0, Ui.px(14), 0);
        }
    }
}
