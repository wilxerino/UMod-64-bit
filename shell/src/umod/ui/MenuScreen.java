package umod.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;

import umod.app.Shell;
import umod.song.Song;

/** The logo; tapping it moves it aside and fans out the four ways on. */
public final class MenuScreen extends Screen {
    private final Logo logo;
    private final Entry[] entries;
    private final Label hint;
    private final Now now;
    private final Spring open = new Spring(22);

    public MenuScreen(final Shell shell) {
        super(shell);
        Context c = getContext();
        entries = new Entry[]{
                new Entry(c, "play", "Play", new Runnable() { @Override public void run() { shell.show(shell.select()); } }),
                new Entry(c, "skins", "Skins", new Runnable() { @Override public void run() { shell.show(new SkinsScreen(shell)); } }),
                new Entry(c, "gear", "Options", new Runnable() { @Override public void run() { shell.options(); } }),
                new Entry(c, "exit", "Exit", new Runnable() { @Override public void run() { shell.act.finish(); } })};
        for (Entry e : entries) addView(e, new LayoutParams(0, 0));
        logo = new Logo(c, shell.preview, "Open menu", new Runnable() { @Override public void run() { toggle(open.to == 0); } });
        addView(logo, new LayoutParams(0, 0));
        hint = new Label(c, "Tap to begin", 15, Label.DIM);
        addView(hint, Ui.at(-2, -2, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM, 0, 0, 0, 96));
        now = new Now(c);
        addView(now, Ui.at(-1, 64, Gravity.TOP, 0, 8, 0, 0));
        setWillNotDraw(false);
    }

    @Override public boolean lively() { return true; }

    @Override public void shown() {
        entries[0].sub = shell.songs.isEmpty() ? "Loading songs" : Ui.group(shell.songs.size()) + " songs";
        entries[1].sub = shell.skin.name();
        entries[2].sub = "Sound, interface, HUD";
        now.set(shell.current);
        for (Entry e : entries) e.invalidate();
    }

    @Override public boolean back() {
        if (open.to == 0) return false;
        toggle(false);
        return true;
    }

    private void toggle(boolean on) {
        open.to = on ? 1 : 0;
        logo.setContentDescription(on ? "Close menu" : "Open menu");
        place();
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        float w = r - l, h = b - t;
        int size = Math.round(Math.min(w * 1.02f, h * 0.62f));
        logo.layout(0, 0, size, size);
        int eh = Math.round(Ui.dp(76) * Ui.density);
        for (Entry e : entries) {
            e.measure(MeasureSpec.makeMeasureSpec(Math.round(w), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(eh, MeasureSpec.EXACTLY));
            e.layout(0, 0, Math.round(w), eh);
        }
        place();
    }

    /** Positions everything for the current opening fraction; runs until the spring rests. */
    private void place() {
        boolean moving = open.step();
        float o = open.x, w = getWidth(), h = getHeight(), s = logo.getWidth(), scale = 1 - 0.12f * o;
        float cy = h * 0.5f, cx = w * (0.5f - 0.52f * o);
        logo.setTranslationX(cx - s / 2);
        logo.setTranslationY(cy - s / 2);
        logo.setScaleX(scale);
        logo.setScaleY(scale);
        float r = s * 0.42f * scale, eh = entries[0].getHeight(), step = eh + Ui.dp(10);
        for (int i = 0; i < entries.length; i++) {
            float y = (i - 1.5f) * step, mine = Math.max(0, Math.min(1, o * 1.6f - i * 0.15f));
            float edge = cx + (float) Math.sqrt(Math.max(0, r * r - y * y)) + Ui.dp(14);
            Entry e = entries[i];
            e.setTranslationX(edge + (w - edge) * (1 - mine));
            e.setTranslationY(cy + y - eh / 2);
            e.width = w * 1.02f - (float) Math.sqrt(Math.max(0, r * r - y * y)) - Ui.dp(14); // once fully open
            e.setAlpha(mine);
            e.setVisibility(mine > 0.01f ? VISIBLE : INVISIBLE);
        }
        hint.setAlpha(1 - Math.min(1, o * 3));
        hint.setVisibility(o * 3 < 1 ? VISIBLE : INVISIBLE);
        if (moving) postOnAnimation(new Runnable() { @Override public void run() { place(); } });
    }

    private static final class Entry extends Tap implements Ui.Themed {
        final String icon, label;
        String sub = "", cut, cutOf;
        float width;
        private TextPaint big, small;

        Entry(Context c, String icon, String label, Runnable r) {
            super(c, label, r);
            this.icon = icon;
            this.label = label;
            theme();
        }

        @Override public void theme() { big = Ui.paint(Ui.display, 28, 0); small = Ui.paint(Ui.body, 13.5f, 0); cutOf = null; }

        @Override protected void paint(Canvas c, float down) {
            boolean main = icon.equals("play");
            int fill = main ? Ui.accent : Ui.raised, ink = main ? Ui.onAccent : Ui.text;
            float h = getHeight(), x = -Ui.dp(8) * down, s = h * Ui.slant;
            P.setColor(Ui.mix(fill, ink, 0.12f * down));
            c.drawPath(Ui.slab(PATH, x, 0, getWidth() + Ui.dp(40), h, Ui.slant, Ui.radius), P);
            Icon.draw(c, icon, x + s / 2 + Ui.dp(34), h / 2, Ui.dp(28), ink, main);
            float tx = x + s / 2 + Ui.dp(64);
            big.setColor(ink);
            small.setColor(Ui.alpha(ink, 0.75f));
            if (cutOf != sub) { cutOf = sub; cut = TextUtils.ellipsize(sub, small, Math.max(0, width - s / 2 - Ui.dp(76)), TextUtils.TruncateAt.END).toString(); }
            c.drawText(label, tx, Ui.mid(big, h / 2 - (sub.isEmpty() ? 0 : Ui.dp(9))), big);
            c.drawText(cut, tx, Ui.mid(small, h / 2 + Ui.dp(16)), small);
        }
    }

    /** Song being previewed; tap for another one. */
    private final class Now extends Tap implements Ui.Themed {
        private Song song;
        private TextPaint title, artist;
        private String cutTitle = "", cutArtist = "";

        Now(Context c) {
            super(c, "Play another song", new Runnable() { @Override public void run() { shell.random(); now.set(shell.current); } });
            theme();
        }

        @Override public void theme() { title = Ui.paint(Ui.strong, 15, Ui.text); artist = Ui.paint(Ui.body, 13, Ui.dim); set(song); }

        void set(Song s) {
            song = s;
            setVisibility(s == null ? INVISIBLE : VISIBLE);
            if (s == null || getWidth() == 0) return;
            float room = getWidth() - Ui.dp(88);
            cutTitle = TextUtils.ellipsize(s.title, title, room, TextUtils.TruncateAt.END).toString();
            cutArtist = TextUtils.ellipsize(s.subtitle(), artist, room, TextUtils.TruncateAt.END).toString();
            setContentDescription("Now playing " + s.title + ". Play another song");
            invalidate();
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { set(song); }

        @Override protected void paint(Canvas c, float down) {
            float h = getHeight(), x = Ui.dp(20);
            Icon.draw(c, "random", getWidth() - Ui.dp(32), h / 2, Ui.dp(22 + 3 * down), down > 0 ? Ui.accent : Ui.dim, false);
            P.setColor(Ui.accent);
            c.drawPath(Ui.slab(PATH, x, h / 2 - Ui.dp(16), x + Ui.dp(4) + Ui.dp(32) * Ui.slant, h / 2 + Ui.dp(16), Ui.slant, 0), P);
            c.drawText(cutTitle, x + Ui.dp(20), Ui.mid(title, h / 2 - Ui.dp(10)), title);
            c.drawText(cutArtist, x + Ui.dp(20), Ui.mid(artist, h / 2 + Ui.dp(11)), artist);
        }
    }
}
