package umod.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.MotionEvent;

import java.util.List;

import umod.song.Scores;
import umod.song.Song;

/** Panel at the top left of song select: the selected song's facts, or its local scores. Tap switches between them. */
public final class Wedge extends Tap implements Ui.Themed {
    private static final String[] NAMES = {"Speed", "BPM", "Length", "Tiles", "Holds"};
    private final Scores scores;
    private final Spring grow = new Spring(20), page = new Spring(30);
    private final String[] values = new String[5];
    private final String[][] rows = new String[4][];
    private int runs;
    private Song song;
    private TextPaint title, artist, value, name, small, letter;
    private StaticLayout head;
    private String by = "", stars = "", tabs = "Scores";

    public Wedge(Context c, Scores scores) {
        super(c, "Song details", null);
        this.scores = scores;
        setClickable(true);
        theme();
    }

    @Override public void theme() {
        title = Ui.paint(Ui.display, 26, Ui.text);
        artist = Ui.paint(Ui.body, 14.5f, Ui.dim);
        value = Ui.paint(Ui.display, 20, Ui.text);
        name = Ui.paint(Ui.body, 12.5f, Ui.dim);
        small = Ui.paint(Ui.strong, 13.5f, Ui.text);
        letter = Ui.paint(Ui.display, 22, Ui.accent);
        set(song);
    }

    public void set(Song s) {
        if (s != song) grow.snap(0);
        grow.to = 1;
        song = s;
        if (s == null || getWidth() == 0) { invalidate(); return; }
        int room = Math.round(getWidth() - Ui.dp(40) - getHeight() * Ui.slant);
        title.setTextSize(Ui.dp(title.measureText(s.title) > room * 1.65f ? 21.5f : 26));
        // StaticLayout.Builder with maxLines needs API 23; long titles are cut to two lines by hand instead.
        CharSequence t = TextUtils.ellipsize(s.title, title, room * 1.86f, TextUtils.TruncateAt.END);
        head = new StaticLayout(t, title, room, Layout.Alignment.ALIGN_NORMAL, 0.95f, 0, false);
        by = TextUtils.ellipsize(s.subtitle(), artist, room, TextUtils.TruncateAt.END).toString();
        stars = Ui.one(s.stars);
        values[0] = Ui.one(s.speed) + "/s";
        values[1] = "" + s.bpm;
        values[2] = Ui.time(s.length);
        values[3] = Ui.group(s.tiles);
        values[4] = Ui.group(s.holds);
        List<Scores.Run> best = scores.runs(s.mid);
        runs = Math.min(rows.length, best.size());
        for (int i = 0; i < runs; i++) {
            Scores.Run r = best.get(i);
            rows[i] = new String[]{r.grade(), Ui.group(r.score), (r.tiles == 1 ? "1 tile" : Ui.group(r.tiles) + " tiles") + (r.maxTps > 0 ? ", " + Ui.one(r.maxTps) + "/s" : "") + (r.speed != 1 ? ", " + Scores.times(r.speed) : ""),
                    System.currentTimeMillis() - r.time < DateUtils.MINUTE_IN_MILLIS ? "Just now" : DateUtils.getRelativeTimeSpanString(r.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_ALL).toString()};
        }
        int plays = scores.plays(s.mid);
        tabs = plays == 0 ? "Not played" : plays == 1 ? "1 play" : plays + " plays";
        setContentDescription(s.title + (s.artist.isEmpty() ? "" : " by " + s.artist) + ", " + stars + " stars, " + Ui.time(s.length) + ". Tap to switch between details and scores");
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { set(song); }

    @Override public boolean onTouchEvent(MotionEvent e) {
        return e.getX() <= getWidth() && super.onTouchEvent(e);
    }

    @Override public boolean performClick() {
        page.to = page.to == 0 ? 1 : 0;
        Ui.buzz(this);
        invalidate();
        return super.performClick();
    }

    @Override protected void paint(Canvas c, float down) {
        if (grow.step() | page.step()) postInvalidateOnAnimation();
        float w = getWidth(), h = getHeight(), x = Ui.dp(20), s = h * Ui.slant;
        P.setColor(Ui.surface);
        c.drawPath(Ui.slab(PATH, -s - Ui.dp(20), -Ui.dp(60), w, h, Ui.slant, Ui.radius), P);
        if (song == null) { c.drawText("No song selected", x, Ui.dp(38), title); return; }
        P.setColor(Ui.heat(song.stars));
        c.drawPath(Ui.slab(PATH, -s, h - Ui.dp(5), w - s + Ui.dp(5) * Ui.slant, h, Ui.slant, 0), P);
        c.save();
        c.translate(x, Ui.dp(9));
        head.draw(c);
        c.restore();
        float y = Ui.dp(9) + head.getHeight() + Ui.dp(12);
        c.drawText(by, x, Ui.mid(artist, y), artist);
        float top = h - Ui.dp(132);
        // Tabs: which of the two pages is showing.
        float half = Ui.dp(64);
        small.setColor(Ui.mix(Ui.text, Ui.dim, page.x));
        c.drawText("Details", x, Ui.mid(small, top), small);
        small.setColor(Ui.mix(Ui.dim, Ui.text, page.x));
        c.drawText(tabs, x + half, Ui.mid(small, top), small);
        P.setColor(Ui.accent);
        float from = x, len = small.measureText("Details"), len2 = small.measureText(tabs);
        c.drawRect(from + half * page.x, top + Ui.dp(11), from + half * page.x + len + (len2 - len) * page.x, top + Ui.dp(13), P);
        c.save();
        c.clipRect(0, top + Ui.dp(16), w - Ui.dp(4), h - Ui.dp(6));
        if (page.x < 1) { c.save(); c.translate(-w * page.x, 0); details(c, x, top + Ui.dp(20), w - s - Ui.dp(12), h - Ui.dp(5)); c.restore(); }
        if (page.x > 0) { c.save(); c.translate(w * (1 - page.x), 0); scores(c, x, top + Ui.dp(20), w - s - Ui.dp(12)); c.restore(); }
        c.restore();
    }

    private void details(Canvas c, float x, float top, float right, float bottom) {
        // Density of tiles along the song, as the ground the numbers stand on.
        int n = song.density.length;
        float step = (right - x) / n, base = bottom, tall = Ui.dp(32);
        for (int i = 0; i < n; i++) {
            float v = song.density[i] / 99f, bh = Math.max(Ui.dp(2), tall * v * Math.min(1, grow.x * 1.6f - 0.6f * i / n));
            P.setColor(Ui.alpha(Ui.heat(song.stars), 0.28f + 0.5f * v));
            c.drawRect(x + i * step, base - bh, x + (i + 0.78f) * step, base, P);
        }
        float col = (right - x) / 5, y = top + Ui.dp(14);
        for (int i = 0; i < 5; i++) {
            c.drawText(values[i], x + i * col, Ui.mid(value, y), value);
            c.drawText(NAMES[i], x + i * col, Ui.mid(name, y + Ui.dp(18)), name);
        }
        float ty = top + Ui.dp(53);
        value.setColor(Ui.heat(song.stars));
        c.drawText(stars, x, Ui.mid(value, ty + Ui.dp(4)), value);
        value.setColor(Ui.text);
        Ui.ticks(c, x + col, ty, (right - x) - col - Ui.dp(6), Ui.dp(9), song.stars * grow.x, Ui.heat(song.stars), Ui.faint, P);
    }

    private void scores(Canvas c, float x, float top, float right) {
        if (runs == 0) {
            c.drawText(scores.endless ? "No endless scores yet." : "No scores yet.", x, Ui.mid(small, top + Ui.dp(26)), small);
            c.drawText("Finish a run and it shows up here.", x, Ui.mid(artist, top + Ui.dp(48)), artist);
            return;
        }
        for (int i = 0; i < runs; i++) {
            float y = top + Ui.dp(12 + 25.5f * i);
            c.drawText(rows[i][0], x, Ui.mid(letter, y), letter);
            c.drawText(rows[i][1], x + Ui.dp(50), Ui.mid(value, y), value);
            c.drawText(rows[i][2], x + Ui.dp(118), Ui.mid(name, y), name);
            c.drawText(rows[i][3], right - name.measureText(rows[i][3]), Ui.mid(name, y), name);
        }
    }
}
