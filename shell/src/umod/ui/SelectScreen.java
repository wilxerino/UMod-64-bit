package umod.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

import umod.app.Shell;
import umod.song.Query;
import umod.song.Scores;
import umod.song.Song;

/** Song select: facts on top, search, order and groups under it, the carousel below, actions at the bottom. */
public final class SelectScreen extends Screen implements Carousel.Listener {
    private final Query query = new Query();
    private final Wedge wedge;
    private final Carousel carousel;
    private final Field search;
    private final Btn[] groups = new Btn[Query.GROUPS.length];
    private final Btn sort, clear, mods, importing;
    private final LinearLayout empty, actions;
    private final Logo go;
    private final HorizontalScrollView strip;
    private final Label emptyTitle, emptyText;
    private final Runnable refresh = new Runnable() { @Override public void run() { refresh(); } };

    public SelectScreen(final Shell shell) {
        super(shell);
        Context c = getContext();
        query.sort = Prefs.whole(Prefs.SORT, 0);
        query.group = Prefs.whole(Prefs.GROUP, 0);
        carousel = new Carousel(c, shell.scores, this);
        addView(carousel, Ui.at(-1, -1, 0, 0, 336, 0, 0));
        wedge = new Wedge(c, shell.scores);
        addView(wedge, Ui.at(-1, 240, 0, 0, 0, 10, 0));

        LinearLayout bar = new LinearLayout(c);
        search = new Field(c, "Search or stars>5");
        FrameLayout box = new FrameLayout(c);
        box.addView(search, Ui.at(-1, -1, 0, 0, 0, 0, 0));
        clear = new Btn(c, Btn.BARE, "close", null, "Clear search", new Runnable() { @Override public void run() { search.setText(""); } });
        box.addView(clear, Ui.at(48, 48, Gravity.RIGHT, 0, 0, 2, 0));
        bar.addView(box, Ui.line(0, 48, 1, 12, 0, 6, 0));
        sort = new Btn(c, Btn.SOFT, "sort", Query.SORTS[query.sort], "", new Runnable() { @Override public void run() { chooseSort(); } });
        bar.addView(sort, Ui.line(-2, 48, 0, 0, 0, 12, 0));
        addView(bar, Ui.at(-1, 48, 0, 0, 246, 0, 0));

        LinearLayout tabs = new LinearLayout(c);
        for (int i = 0; i < groups.length; i++) {
            final int g = i;
            groups[i] = new Btn(c, Btn.BARE, null, Query.GROUPS[i], Query.GROUPS[i], new Runnable() {
                @Override public void run() { query.group = g; Prefs.set(Prefs.GROUP, g); refresh(); }
            });
            tabs.addView(groups[i], Ui.line(-2, 48, 0, 0, 0, 0, 0));
        }
        strip = new HorizontalScrollView(c) { // the page lets its children draw outside themselves
            @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); setClipBounds(new android.graphics.Rect(0, 0, w, h)); }
        };
        strip.setHorizontalScrollBarEnabled(false);
        strip.addView(tabs);
        addView(strip, Ui.at(-1, 48, 0, 8, 294, 60, 0));
        addView(new Btn(c, Btn.BARE, "plus", null, "Import a song", new Runnable() { @Override public void run() { closeKeyboard(); shell.importer(); } }),
                Ui.at(48, 48, Gravity.RIGHT, 0, 294, 8, 0));

        empty = new LinearLayout(c);
        empty.setOrientation(LinearLayout.VERTICAL);
        emptyTitle = new Label(c, "", 24, Label.TITLE);
        emptyText = new Label(c, "", 15, Label.DIM);
        empty.addView(emptyTitle, Ui.line(-1, -2, 0, 0, 0, 0, 8));
        empty.addView(emptyText, Ui.line(-1, -2, 0, 0, 0, 0, 20));
        importing = new Btn(c, Btn.MAIN, "import", "Import a song", "Import a song", new Runnable() { @Override public void run() { shell.importer(); } });
        empty.addView(importing, Ui.line(-2, 48, 0, 0, 0, 0, 10));
        empty.addView(new Btn(c, Btn.SOFT, null, "Show all songs", "Show all songs", new Runnable() {
            @Override public void run() { query.group = 0; Prefs.set(Prefs.GROUP, 0); search.setText(""); refresh(); }
        }), Ui.line(-2, 48, 0, 0, 0, 0, 0));
        addView(empty, Ui.at(-1, -2, Gravity.TOP, 32, 390, 32, 0));

        actions = new LinearLayout(c);
        // Narrow phones and large interface sizes squeeze the buttons rather than push one under the logo.
        float side = Math.min(60, (getResources().getDisplayMetrics().widthPixels / Ui.dp(1) - 166) / 4);
        actions.addView(new Btn(c, Btn.SOFT, "back", null, "Back", new Runnable() { @Override public void run() { shell.back(); } }), Ui.line(side, 52, 0, 12, 0, 6, 0));
        actions.addView(new Btn(c, Btn.SOFT, "random", null, "Random song", new Runnable() { @Override public void run() { random(); } }), Ui.line(side, 52, 0, 0, 0, 6, 0));
        actions.addView(new Btn(c, Btn.SOFT, "gear", null, "Options", new Runnable() { @Override public void run() { shell.options(); } }), Ui.line(side, 52, 0, 0, 0, 6, 0));
        mods = new Btn(c, Btn.SOFT, null, "Mods", "", new Runnable() { @Override public void run() { chooseMods(); } });
        markMods();
        actions.addView(mods, Ui.line(side + 12, 52, 0, 0, 0, 0, 0));
        addView(actions, Ui.at(-2, 52, Gravity.BOTTOM, 0, 0, 0, 14));
        go = new Logo(c, shell.preview, "Play selected song", new Runnable() {
            @Override public void run() { if (carousel.selected() != null) activated(carousel.selected()); }
        });
        addView(go, Ui.at(150, 150, Gravity.BOTTOM | Gravity.RIGHT, 0, 0, -26, -34));

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int d) {}
            @Override public void afterTextChanged(Editable e) {
                query.text = e.toString();
                removeCallbacks(refresh);
                postDelayed(refresh, 90);
            }
        });
        search.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int a, KeyEvent e) { closeKeyboard(); return true; }
        });
    }

    @Override public void shown() { refresh(); }
    @Override public void hidden() { closeKeyboard(); }

    /** Leaves the little room above the keyboard to the list. */
    @Override public void typing(boolean on) {
        actions.setVisibility(on ? GONE : VISIBLE);
        go.setVisibility(on ? GONE : VISIBLE);
        carousel.shaded(!on);
    }

    @Override public boolean back() {
        if (search.length() == 0) return false;
        search.setText("");
        closeKeyboard();
        return true;
    }

    /** Shows a song wherever it is hidden by the group or the search text. */
    public void reveal(Song s) {
        query.group = s.chart != null ? Query.IMPORTED : 0;
        Prefs.set(Prefs.GROUP, query.group);
        search.setText("");
        query.text = "";
        shell.preview(s);
        refresh();
    }

    /** Runs the query again, keeping the current song when it is still listed. */
    public void refresh() {
        List<Song> found = query.run(shell.songs, shell.scores);
        Song keep = shell.current;
        if (!found.contains(keep)) keep = found.isEmpty() ? null : found.get(0);
        carousel.show(found, keep);
        wedge.set(keep);
        if (keep != null && keep != shell.current) shell.preview(keep);
        for (int i = 0; i < groups.length; i++) {
            groups[i].setSelected(i == query.group);
            groups[i].set(null, i == query.group ? Query.GROUPS[i] + " " + Ui.group(found.size()) : Query.GROUPS[i], Query.GROUPS[i] + (i == query.group ? ", " + found.size() + (found.size() == 1 ? " song" : " songs") : ""));
        }
        strip.post(new Runnable() { @Override public void run() { Btn b = groups[query.group]; strip.requestChildRectangleOnScreen(b, new android.graphics.Rect(0, 0, b.getWidth(), 1), false); } });
        sort.set("sort", Query.SORTS[query.sort], "Sort by " + Query.SORTS[query.sort]);
        clear.setVisibility(query.text.isEmpty() ? GONE : VISIBLE);
        boolean none = found.isEmpty() && !shell.songs.isEmpty();
        empty.setVisibility(none ? VISIBLE : GONE);
        carousel.setVisibility(none ? INVISIBLE : VISIBLE);
        if (!none) return;
        importing.setVisibility(query.group == Query.IMPORTED ? VISIBLE : GONE);
        boolean typed = !query.text.trim().isEmpty();
        emptyTitle.setText(typed ? "Nothing matches" : query.group == 1 ? "No favourites yet" : query.group == 2 ? "No songs played yet" : query.group == Query.IMPORTED ? "No imported songs yet" : "You have played everything");
        emptyText.setText(typed ? "Try fewer words. Filters look like stars>5, bpm<200, speed>=8, len>60, tiles>500 or holds=0."
                : query.group == 1 ? "Hold a song to add it, or select it and tap the heart on its card." : query.group == 2 ? "Songs you finish are collected here." : query.group == Query.IMPORTED ? "Pick a MIDI file or a recording and it is turned into a piano song you can play." : "Every song has at least one run.");
    }

    private void chooseMods() {
        closeKeyboard();
        Sheet.rows(shell, "Mods", new Rows.Switch(getContext(), "Auto", "The song plays itself and the run is not recorded", Prefs.on(Prefs.AUTO), new Rows.OnFlag() {
            @Override public void set(boolean v) { Prefs.set(Prefs.AUTO, v); markMods(); }
        }), new Rows.Switch(getContext(), "Endless", "After three stars the song starts over and earns crowns until you miss. Scores have a list of their own", Prefs.on(Prefs.ENDLESS), new Rows.OnFlag() {
            @Override public void set(boolean v) { Prefs.set(Prefs.ENDLESS, v); shell.scores.endless = v; markMods(); refresh(); }
        }), new Rows.Slide(getContext(), "Speed", 0.5f, 1.5f, Prefs.num(Prefs.SPEED, 1), false, 0.01f, new Rows.OnNum() {
            @Override public void set(float v, boolean done) { if (done) { Prefs.set(Prefs.SPEED, v); markMods(); } }
        }).nudge(), new Label(getContext(), "Runs slower than 1x are kept but never count as your best.", 13, Label.DIM));
    }

    private void markMods() {
        String on = Scores.mods(Prefs.on(Prefs.AUTO), Prefs.on(Prefs.ENDLESS), Prefs.num(Prefs.SPEED, 1));
        mods.setSelected(!on.isEmpty());
        mods.setContentDescription("Mods: " + (on.isEmpty() ? "none" : on));
        mods.invalidate();
    }

    private void random() {
        Song s = shell.random(carousel.selected(), query.run(shell.songs, shell.scores));
        if (s != null) carousel.select(s);
    }

    private void chooseSort() {
        closeKeyboard();
        Sheet.menu(shell, "Sort by", Query.SORTS, query.sort, new Rows.OnPick() {
            @Override public void set(int i) { query.sort = i; Prefs.set(Prefs.SORT, i); refresh(); }
        });
    }

    @Override public void selected(Song s) {
        wedge.set(s);
        shell.preview(s);
        closeKeyboard();
    }

    @Override public void activated(Song s) { closeKeyboard(); shell.play(s); }
    @Override public void held(Song s) { closeKeyboard(); shell.menu(s); }

    private void closeKeyboard() {
        search.clearFocus();
        ((InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(getWindowToken(), 0);
    }

    /** Themed single-line text field with a search icon. */
    static final class Field extends EditText implements Ui.Themed {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        Field(Context c, String hint) {
            super(c);
            setHint(hint);
            setContentDescription(hint);
            setSingleLine();
            setEllipsize(TextUtils.TruncateAt.END);
            setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            setGravity(Gravity.CENTER_VERTICAL);
            theme();
        }

        @Override public void theme() {
            setBackground(null);
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(15));
            setTypeface(Ui.body, Typeface.NORMAL);
            setTextColor(Ui.text);
            setHintTextColor(Ui.dim);
            Ui.cursor(this);
            setHighlightColor(Ui.alpha(Ui.accent, 0.4f));
            setPadding(Ui.px(48), 0, Ui.px(50), 0);
        }

        @Override protected void onDraw(Canvas c) {
            c.save();
            c.translate(getScrollX(), 0);
            p.setColor(Ui.surface | 0xff000000);
            c.drawPath(Ui.slab(path, 0, 0, getWidth(), getHeight(), Ui.slant, Ui.radius), p);
            Icon.draw(c, "search", Ui.dp(30), getHeight() / 2f, Ui.dp(20), isFocused() ? Ui.accent : Ui.dim, false);
            c.restore();
            super.onDraw(c);
        }
    }
}
