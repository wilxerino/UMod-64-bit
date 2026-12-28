package umod.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Choreographer;
import android.view.View;

import java.util.Calendar;

import umod.engine.Engine;
import umod.skin.Skin;

/** Draws the HUD elements of a skin from engine state. Used in play and, with sample values, in the skin editor. */
public final class HudView extends View implements Choreographer.FrameCallback {
    private static final int SCORE = 0, SPEED = 1, PROGRESS = 2, STARS = 3, TILES = 4, TITLE = 5, FPS = 6, CLOCK = 7, PAUSE = 8;
    private static final int N = Skin.HUD.length;

    private static final Paint EDGE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path BARS = new Path();
    static { EDGE.setStyle(Paint.Style.STROKE); EDGE.setStrokeJoin(Paint.Join.ROUND); }

    private final Engine.State now = new Engine.State(), shown = new Engine.State();
    private final RectF[] bounds = new RectF[N];
    private final TextPaint text = Ui.paint(Ui.display, 10, 0);
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final char[] buf = new char[48];
    private final float[] x = new float[N], y = new float[N], scale = new float[N];
    private final int[] color = new int[N];
    private final boolean[] on = new boolean[N];
    private final boolean editor;
    private int len, frames, rate, minute = -1, hours, minutes, ink, fillInk;
    private long since;
    private String title = "", cut;
    private boolean running, ghosts;
    private Runnable phaseChanged;
    private float unit = 1;

    public HudView(Context c, boolean editor) {
        super(c);
        this.editor = editor;
        for (int i = 0; i < N; i++) bounds[i] = new RectF();
        if (!editor) { setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); return; }
        shown.score = 1284;
        shown.tiles = 356;
        shown.stars = 2;
        shown.tps = 7.4f;
        shown.progress = 0.62f;
        rate = 120;
        title = "Song title";
        clock();
    }

    /** @param back colour of the board behind the HUD, for elements with automatic colour */
    public void skin(Skin s, int back) {
        ink = Ui.lum(back) > 0.4f ? 0xff1a1f22 : 0xffffffff;
        for (int i = 0; i < N; i++) {
            String id = Skin.HUD[i].id;
            x[i] = s.hudX(id);
            y[i] = s.hudY(id);
            scale[i] = s.hudScale(id);
            on[i] = s.hudOn(id);
            color[i] = s.hudColor(id) == 0 ? ink : s.hudColor(id);
        }
        cut = null;
        text.setTypeface(Ui.display);
        invalidate();
    }

    /** Pixels per dp; smaller than Ui.D when the editor shows a scaled-down board. */
    public void unit(float u) { unit = u; cut = null; invalidate(); }

    /** Shows hidden elements faintly, so the layout editor can find them. */
    public void ghosts(boolean on) { ghosts = on; invalidate(); }

    public void title(String t) { title = t; cut = null; }

    public RectF bounds(int element) { return bounds[element]; }

    public void run(boolean on) {
        if (on == running) return;
        running = on;
        if (on) { since = 0; shown.phase = -1; Choreographer.getInstance().postFrameCallback(this); }
        else Choreographer.getInstance().removeFrameCallback(this);
    }

    /** One of the Engine.State phases, kept current while running even if the view is hidden. */
    public int phase() { return shown.phase; }

    public void onPhase(Runnable r) { phaseChanged = r; }

    @Override public void doFrame(long t) {
        if (!running) return;
        Choreographer.getInstance().postFrameCallback(this);
        Engine.poll(now);
        boolean dirty = now.score != shown.score || now.tiles != shown.tiles || now.stars != shown.stars || now.crowns != shown.crowns
                || Math.abs(now.tps - shown.tps) >= 0.05f || Math.abs(now.progress - shown.progress) >= 0.001f;
        frames++;
        if (since == 0) { since = t; frames = 0; }
        else if (t - since >= 500_000_000L) {
            int r = Math.round(frames * 1e9f / (t - since));
            dirty |= on[FPS] && r != rate;
            rate = r;
            since = t;
            frames = 0;
            dirty |= clock() && on[CLOCK];
        }
        if (shown.phase != now.phase) {
            shown.phase = now.phase;
            phaseChanged.run();
        }
        if (!dirty) return;
        shown.score = now.score; shown.tiles = now.tiles; shown.stars = now.stars; shown.crowns = now.crowns;
        shown.tps = now.tps; shown.progress = now.progress;
        invalidate();
    }

    private boolean clock() {
        long m = System.currentTimeMillis() / 60000;
        if ((int) m == minute) return false;
        minute = (int) m;
        Calendar c = Calendar.getInstance();
        hours = c.get(Calendar.HOUR_OF_DAY);
        minutes = c.get(Calendar.MINUTE);
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        for (int i = 0; i < N; i++) {
            if (!on[i]) { bounds[i].setEmpty(); if (!ghosts) continue; }
            float u = unit * scale[i];
            text.setColor(on[i] ? color[i] : Ui.alpha(color[i], 0.25f));
            p.setColor(text.getColor());
            len = 0;
            switch (i) {
                case SCORE: number(shown.score); text(c, i, 46 * u); break;
                case SPEED:
                    if (shown.tps <= 0) { bounds[i].setEmpty(); break; }
                    int tenths = Math.round(shown.tps * 10);
                    number(tenths / 10); buf[len++] = '.'; buf[len++] = (char) ('0' + tenths % 10); put("/s");
                    text(c, i, 22 * u);
                    break;
                case PROGRESS:
                    if (shown.progress < 0) { bounds[i].setEmpty(); break; }
                    float w = Math.min(1, 0.7f * scale[i]) * getWidth(), h = 4 * unit * Math.max(1, scale[i]);
                    place(i, w, h);
                    int full = p.getColor();
                    p.setColor(against(full));
                    c.drawRect(bounds[i].left - unit, bounds[i].top - unit, bounds[i].right + unit, bounds[i].bottom + unit, p);
                    p.setColor(Ui.alpha(full, 0.22f * (full >>> 24) / 255f));
                    c.drawRect(bounds[i], p);
                    p.setColor(full);
                    c.drawRect(bounds[i].left, bounds[i].top, bounds[i].left + w * shown.progress, bounds[i].bottom, p);
                    break;
                case STARS:
                    float r = 9 * u;
                    place(i, r * 7.2f, r * 2.1f);
                    boolean crowns = shown.crowns > 0;
                    int got = crowns ? shown.crowns : shown.stars;
                    for (int k = 0; k < 3; k++) {
                        float cx = bounds[i].left + r * (1.1f + 2.5f * k);
                        EDGE.setColor(against(text.getColor()));
                        EDGE.setStrokeWidth(r * 0.4f);
                        mark(c, crowns, cx, bounds[i].centerY(), r, EDGE);
                        p.setColor(k < got ? text.getColor() : Ui.mix(against(text.getColor()), text.getColor(), 0.25f));
                        mark(c, crowns, cx, bounds[i].centerY(), r, p);
                    }
                    break;
                case TILES: number(shown.tiles); put(" tiles"); text(c, i, 18 * u); break;
                case TITLE:
                    text.setTextSize(17 * u);
                    if (cut == null) cut = TextUtils.ellipsize(title, text, getWidth() * 0.7f, TextUtils.TruncateAt.END).toString();
                    place(i, text.measureText(cut), text.getTextSize() * 1.2f);
                    outline();
                    c.drawText(cut, bounds[i].left, Ui.mid(text, bounds[i].centerY()), text);
                    solid();
                    c.drawText(cut, bounds[i].left, Ui.mid(text, bounds[i].centerY()), text);
                    break;
                case FPS: number(rate); put(" Hz"); text(c, i, 15 * u); break;
                case CLOCK:
                    buf[len++] = (char) ('0' + hours / 10); buf[len++] = (char) ('0' + hours % 10); buf[len++] = ':';
                    buf[len++] = (char) ('0' + minutes / 10); buf[len++] = (char) ('0' + minutes % 10);
                    text(c, i, 15 * u);
                    break;
                case PAUSE:
                    place(i, 48 * u, 48 * u);
                    if (editor) pause(c, bounds[i], text.getColor());
            }
        }
    }

    /** Two bars with an outline, like every HUD element: tiles of any colour pass behind it. */
    static void pause(Canvas c, RectF b, int color) {
        float w = b.width() * 0.1f, h = b.width() * 0.38f, x = b.centerX(), y = b.centerY();
        BARS.rewind();
        BARS.addRect(x - w * 1.8f, y - h / 2, x - w * 0.7f, y + h / 2, Path.Direction.CW);
        BARS.addRect(x + w * 0.7f, y - h / 2, x + w * 1.8f, y + h / 2, Path.Direction.CW);
        EDGE.setColor(against(color));
        EDGE.setStrokeWidth(w * 0.8f);
        c.drawPath(BARS, EDGE);
        EDGE.setStyle(Paint.Style.FILL);
        EDGE.setColor(color);
        c.drawPath(BARS, EDGE);
        EDGE.setStyle(Paint.Style.STROKE);
    }

    private static int against(int color) { return Ui.alpha(Ui.lum(color) > 0.3f ? 0xff101416 : 0xffffffff, 0.9f * (color >>> 24) / 255f); }

    /** Element box: at 0 it touches the left/top edge, at 1 the right/bottom one. */
    private void place(int i, float w, float h) {
        float l = getPaddingLeft() + x[i] * (getWidth() - getPaddingLeft() - getPaddingRight() - w), t = getPaddingTop() + y[i] * (getHeight() - getPaddingTop() - getPaddingBottom() - h);
        bounds[i].set(l, t, l + w, t + h);
    }

    private void text(Canvas c, int i, float size) {
        text.setTextSize(size);
        place(i, text.measureText(buf, 0, len), size);
        outline();
        c.drawText(buf, 0, len, bounds[i].left, Ui.mid(text, bounds[i].centerY()), text);
        solid();
        c.drawText(buf, 0, len, bounds[i].left, Ui.mid(text, bounds[i].centerY()), text);
    }

    private void outline() {
        fillInk = text.getColor();
        text.setStyle(Paint.Style.STROKE);
        text.setStrokeJoin(Paint.Join.ROUND);
        text.setStrokeWidth(Math.max(unit * 2, text.getTextSize() * 0.12f));
        text.setColor(against(fillInk));
    }

    private void solid() { text.setStyle(Paint.Style.FILL); text.setColor(fillInk); }

    private static void mark(Canvas c, boolean crown, float x, float y, float r, Paint p) { if (crown) Ui.crown(c, x, y, r, p); else Ui.star(c, x, y, r, p); }

    private void put(String s) { for (int i = 0; i < s.length(); i++) buf[len++] = s.charAt(i); }

    private void number(int v) {
        int digits = 1;
        for (int k = v; k >= 10; k /= 10) digits++;
        for (int i = len + digits - 1; i >= len; i--, v /= 10) buf[i] = (char) ('0' + v % 10);
        len += digits;
    }

    /** Where the pause button goes for a skin, in px of a w-by-h view with these insets. */
    static void pauseBox(Skin s, RectF out, float w, float h, int top, int bottom) {
        float side = Math.max(Ui.dp(48), Ui.dp(48) * s.hudScale("pause")), l = s.hudX("pause") * (w - side), t = top + s.hudY("pause") * (h - top - bottom - side);
        out.set(l, t, l + side, t + side);
    }
}
