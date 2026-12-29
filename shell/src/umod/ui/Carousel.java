package umod.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Shader;
import android.os.Bundle;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.widget.OverScroller;

import java.util.Collections;
import java.util.List;

import umod.song.Scores;
import umod.song.Song;

/** Curved, right-aligned list of slanted song cards. Only the visible ones exist; text is cut once per card. */
public final class Carousel extends View implements Ui.Themed {
    public interface Listener {
        void selected(Song s);
        void activated(Song s);
        void held(Song s);
    }

    private static final class Card { String title, large, sub, stars, best, info; float starsW, bestW; int heat; }

    private final Listener listener;
    private final Scores scores;
    private final OverScroller scroller;
    private final int slop, minFling, maxFling;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint();
    private final Path path = new Path(), cardPath = new Path(), barPath = new Path();
    private final Spring open = new Spring(26), press = new Spring(38), jump = new Spring(16);
    private List<Song> list = Collections.emptyList();
    private Card[] cards = {};
    private TextPaint title, big, sub, num;
    private int sel = -1, old = -1, pressed = -1;
    private float scroll, downX, downY, lastY, rowH, extra;
    private boolean shaded = true, dragging, thumbing, held, settled = true;
    private VelocityTracker velocity;
    private final Runnable hold = new Runnable() { @Override public void run() { hold(); } };

    public Carousel(Context c, Scores scores, Listener l) {
        super(c);
        this.scores = scores;
        listener = l;
        scroller = new OverScroller(c);
        ViewConfiguration v = ViewConfiguration.get(c);
        slop = v.getScaledTouchSlop();
        minFling = v.getScaledMinimumFlingVelocity();
        maxFling = v.getScaledMaximumFlingVelocity();
        setFocusable(true);
        theme();
    }

    @Override public void theme() {
        title = Ui.paint(Ui.display, 19, 0);
        big = Ui.paint(Ui.display, 24, 0);
        sub = Ui.paint(Ui.body, 13.5f, 0);
        num = Ui.paint(Ui.display, 17, 0);
        rowH = Ui.row(66);
        extra = Ui.row(56);
        int ground = Ui.mix(Ui.bg, 0xff000000, Ui.light ? 0.05f : 0.3f);
        shade.setShader(new LinearGradient(0, 0, 0, Ui.dp(70), Ui.alpha(ground, 0), Ui.alpha(ground, 0.94f), Shader.TileMode.CLAMP));
        shapes();
        cards = new Card[list.size()];
        if (sel >= 0) { scroll = clamp(centre(sel)); jump.snap(scroll); }
        invalidate();
    }

    /** Darkens the lower end, where buttons lie over the cards. */
    public void shaded(boolean on) { shaded = on; invalidate(); }

    /** Shows a new result list, keeping `keep` selected when it is part of it. */
    public void show(List<Song> songs, Song keep) {
        removeCallbacks(hold);
        list = songs;
        cards = new Card[songs.size()];
        scroller.forceFinished(true);
        old = pressed = -1;
        sel = songs.indexOf(keep);
        open.snap(1);
        scroll = clamp(sel >= 0 ? centre(sel) : 0);
        jump.snap(scroll);
        settled = true;
        invalidate();
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
    }

    public Song selected() { return sel < 0 ? null : list.get(sel); }

    /** Selects a song from outside the list (random button) and glides to it. */
    public void select(Song s) {
        int i = list.indexOf(s);
        if (i >= 0) pick(i);
    }

    public void refresh(Song s) {
        int i = list.indexOf(s);
        if (i >= 0) { cards[i] = null; invalidate(); }
    }

    private void pick(int i) {
        if (i != sel) {
            old = sel;
            sel = i;
            open.snap(0);
            open.to = 1;
            listener.selected(list.get(i));
        }
        scroller.forceFinished(true);
        jump.snap(scroll);
        jump.to = Math.max(0, Math.min(i * rowH + (rowH + extra) / 2, range()));
        settled = false;
        invalidate();
    }

    // ---- geometry: scroll is the content position at the vertical centre of the view

    private float top(int i) {
        float t = i * rowH;
        if (sel >= 0 && i > sel) t += extra * open.x;
        if (old >= 0 && i > old) t += extra * (1 - open.x);
        return t;
    }

    private float height(int i) { return rowH + (i == sel ? extra * open.x : i == old ? extra * (1 - open.x) : 0); }
    private float range() { return list.size() * rowH + (sel >= 0 ? extra : 0); }
    private float centre(int i) { return i * rowH + (rowH + extra) / 2; }
    private float clamp(float s) { return Math.max(0, Math.min(range(), s)); }

    private int indexAt(float y) {
        float at = y - getHeight() / 2f + scroll;
        for (int i = Math.max(0, (int) ((at - 2 * extra) / rowH) - 1); i < list.size(); i++) {
            float t = top(i);
            if (at < t) return -1;
            if (at < t + height(i)) return i;
        }
        return -1;
    }

    private float left(int i, float y, float h) {
        float half = getHeight() / 2f, d = (y + h / 2 - half) / half;
        float base = getWidth() * (0.115f + 0.2f * d * d);
        if (i == sel) base -= getWidth() * 0.075f * open.x;
        else if (i == old) base -= getWidth() * 0.075f * (1 - open.x);
        return base + (i == pressed ? Ui.dp(6) * press.x : 0);
    }

    // ---- drawing

    @Override public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scroll = clamp(scroller.getCurrY());
            postInvalidateOnAnimation();
        } else if (!settled) {
            if (jump.step()) { scroll = jump.x; postInvalidateOnAnimation(); } else settled = true;
        }
        if (open.step() | press.step()) postInvalidateOnAnimation();
        if (open.x == 1) old = -1;
        float half = getHeight() / 2f;
        for (int i = first(); i < list.size() && top(i) < scroll + half; i++) if (cards[i] == null) cards[i] = card(list.get(i));
    }

    private int first() { return Math.max(0, (int) ((scroll - getHeight() / 2f - 2 * extra) / rowH)); }

    /** Resting cards share these two shapes: drawing an unchanged path is far cheaper than a new one each frame. */
    private void shapes() {
        Ui.slab(cardPath, 0, 0, getWidth() + Ui.dp(120), rowH - Ui.dp(6), Ui.slant, Ui.radius);
        bar(barPath, rowH - Ui.dp(6));
    }

    private static Path bar(Path out, float h) {
        float w = Ui.dp(5), m = Ui.dp(8);
        return Ui.slab(out, Ui.dp(7), m, Ui.dp(7) + w + (h - 2 * m) * Ui.slant, h - m, Ui.slant, w / 2);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { cards = new Card[list.size()]; shapes(); }

    private Card card(Song s) {
        Card c = new Card();
        c.stars = Ui.one(s.stars);
        c.starsW = num.measureText(c.stars);
        c.heat = Ui.heat(s.stars);
        Scores.Run top = scores.top(s.mid);
        c.best = top == null ? null : top.grade();
        c.bestW = c.best == null ? 0 : num.measureText(c.best);
        c.info = Ui.one(s.speed) + " tiles/s    " + Ui.time(s.length) + "    " + Ui.group(s.tiles) + " tiles";
        float room = getWidth() * 0.885f - Ui.dp(104);
        // Cut in the middle: the number at the end is often all that tells two movements apart.
        float w = getWidth(), side = Ui.dp(24 + 14 + 6) + (rowH / 2 + Ui.dp(8)) * Ui.slant + c.starsW;
        c.title = TextUtils.ellipsize(s.title, title, w * 0.7f - side, TextUtils.TruncateAt.MIDDLE).toString();
        c.large = TextUtils.ellipsize(s.title, big, w * 0.955f - side - extra * Ui.slant, TextUtils.TruncateAt.MIDDLE).toString();
        c.sub = TextUtils.ellipsize(s.subtitle(), sub, room - c.bestW, TextUtils.TruncateAt.END).toString();
        return c;
    }

    @Override protected void onDraw(Canvas c) {
        float half = getHeight() / 2f, foot = Ui.dp(110);
        c.clipRect(0, 0, getWidth(), getHeight());
        for (int i = first(); i < list.size(); i++) {
            float y = top(i) - scroll + half, h = height(i);
            if (y > getHeight()) break;
            if (y + h > 0 && cards[i] != null) draw(c, i, y, h);
        }
        if (shaded) { // the action buttons sit here
            c.save();
            c.translate(0, getHeight() - foot);
            c.drawRect(0, 0, getWidth(), foot, shade);
            c.restore();
        }
        if (range() > getHeight() * 3) thumb(c);
    }

    private void draw(Canvas c, int i, float y, float h) {
        Card k = cards[i];
        Song s = list.get(i);
        float on = i == sel ? open.x : i == old ? 1 - open.x : 0, gap = Ui.dp(3), x = left(i, y, h), sl = Ui.slant;
        float t = y + gap, b = y + h - gap, down = i == pressed ? press.x : 0;
        int fill = on > 0 ? Ui.mix(Ui.surface | 0xff000000, Ui.accent, on) : Ui.mix(Ui.surface | 0xff000000, Ui.text, 0.1f * down);
        int ink = on > 0.5f ? Ui.onAccent : Ui.text, soft = on > 0.5f ? Ui.alpha(Ui.onAccent, 0.78f) : Ui.dim;
        p.setColor(Ui.alpha(fill, Math.max(on, (Ui.surface >>> 24) / 255f)));
        c.save();
        c.translate(x, t);
        c.drawPath(on == 0 ? cardPath : Ui.slab(path, 0, 0, getWidth() + Ui.dp(120), b - t, sl, Ui.radius), p);
        p.setColor(on > 0.5f ? Ui.onAccent : k.heat);
        c.drawPath(on == 0 ? barPath : bar(path, b - t), p);
        c.restore();
        // All text lines start on the card's slanted edge.
        float mid = y + rowH / 2 + Ui.dp(5) * on, tx = x + Ui.dp(24), line = Ui.dp(10.5f);
        TextPaint tp = on > 0.5f ? big : title;
        float y1 = mid - line, y2 = mid + line + Ui.dp(2) * on, y3 = b - Ui.dp(24);
        float end = getWidth() - Ui.dp(14), room = end - Ui.dp(6) - tx - (b - y1) * sl - k.starsW;
        num.setColor(ink);
        c.drawText(k.stars, end - k.starsW, Ui.mid(num, y1), num);
        tp.setColor(ink);
        clipped(c, on > 0.5f ? k.large : k.title, tx + (b - y1) * sl, y1, room, tp, Ui.mix(Ui.bg, fill, Math.max(on, (Ui.surface >>> 24) / 255f)));
        sub.setColor(soft);
        c.drawText(k.sub, tx + (b - y2) * sl, Ui.mid(sub, y2), sub);
        if (k.best != null) { num.setColor(on > 0.5f ? ink : Ui.accent); c.drawText(k.best, end - k.bestW, Ui.mid(num, y2), num); }
        if (scores.favourite(s.mid) && on < 0.5f) Icon.draw(c, "heart", x + Ui.dp(24) + (b - y1) * sl + Math.min(room, title.measureText(k.title)) + Ui.dp(12), y1, Ui.dp(12), Ui.accent, true);
        if (on > 0.6f) {
            sub.setColor(Ui.alpha(ink, (on - 0.6f) * 2.5f));
            c.drawText(k.info, tx + (b - y3) * sl, Ui.mid(sub, y3), sub);
            Icon.draw(c, "heart", end - Ui.dp(12), y3, Ui.dp(24), Ui.alpha(ink, (on - 0.6f) * 2.5f), scores.favourite(s.mid));
        }
    }

    /** One line of text; what does not fit fades into the card instead of being cut hard. */
    private void clipped(Canvas c, String s, float x, float cy, float room, TextPaint tp, int fill) {
        if (tp.measureText(s) <= room) { c.drawText(s, x, Ui.mid(tp, cy), tp); return; }
        c.save();
        c.clipRect(x, cy - tp.getTextSize(), x + room, cy + tp.getTextSize());
        c.drawText(s, x, Ui.mid(tp, cy), tp);
        for (int i = 0; i < 8; i++) {
            p.setColor(Ui.alpha(fill, (i + 1) / 8f));
            c.drawRect(x + room - Ui.dp(3) * (8 - i), cy - tp.getTextSize(), x + room - Ui.dp(3) * (7 - i), cy + tp.getTextSize(), p);
        }
        c.restore();
    }

    private void thumb(Canvas c) {
        float h = Ui.dp(52), y = (getHeight() - h) * scroll / range(), w = Ui.dp(thumbing ? 8 : 4);
        p.setColor(thumbing ? Ui.accent : Ui.alpha(Ui.text, 0.45f));
        c.drawRect(getWidth() - w, y, getWidth(), y + h, p);
        if (!thumbing || list.isEmpty()) return;
        Song s = list.get(Math.max(0, Math.min(list.size() - 1, (int) (scroll / rowH))));
        float bw = Ui.dp(64), bx = getWidth() - w - Ui.dp(16) - bw;
        p.setColor(Ui.accent);
        c.drawPath(Ui.slab(path, bx, y, bx + bw, y + h, Ui.slant, Ui.radius), p);
        big.setColor(Ui.onAccent);
        c.drawText(s.title, 0, s.title.offsetByCodePoints(0, 1), bx + bw / 2 - Ui.dp(8), Ui.mid(big, y + h / 2), big);
    }

    // ---- touch

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(e);
        float y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = lastY = y;
                dragging = !scroller.isFinished() && Math.abs(scroller.getCurrVelocity()) > minFling * 4;
                scroller.forceFinished(true);
                settled = true;
                thumbing = downX > getWidth() - Ui.dp(28) && range() > getHeight() * 3 && Math.abs(y - Ui.dp(26) - (getHeight() - Ui.dp(52)) * scroll / range()) < Ui.dp(48);
                pressed = dragging || thumbing ? -1 : indexAt(y);
                if (pressed >= 0 && downX < left(pressed, top(pressed) - scroll + getHeight() / 2f, height(pressed))) pressed = -1;
                press.to = 1;
                held = false;
                if (pressed >= 0) postDelayed(hold, ViewConfiguration.getLongPressTimeout());
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (held) return true;
                if (thumbing) scroll = clamp((y - Ui.dp(26)) / (getHeight() - Ui.dp(52)) * range());
                else if (dragging || Math.abs(y - downY) > slop) {
                    dragging = true;
                    removeCallbacks(hold);
                    press.to = 0;
                    scroll = clamp(scroll + lastY - y);
                }
                lastY = y;
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                if (dragging) {
                    velocity.computeCurrentVelocity(1000, maxFling);
                    float v = velocity.getYVelocity();
                    if (Math.abs(v) > minFling) scroller.fling(0, Math.round(scroll), 0, Math.round(-v), 0, 0, 0, Math.round(range()));
                } else if (!thumbing && !held && pressed >= 0) tap(pressed, e.getX(), y);
                // fall through
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(hold);
                velocity.recycle();
                velocity = null;
                dragging = thumbing = false;
                press.to = 0;
                invalidate();
        }
        return true;
    }

    private void hold() {
        if (pressed < 0) return;
        held = true;
        press.to = 0;
        invalidate();
        if (Prefs.on(Prefs.HAPTICS)) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        listener.held(list.get(pressed));
    }

    private void tap(int i, float x, float y) {
        Song s = list.get(i);
        if (Prefs.on(Prefs.HAPTICS)) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (i != sel) { pick(i); return; }
        float bottom = top(i) - scroll + getHeight() / 2f + height(i);
        if (x > getWidth() - Ui.dp(60) && y > bottom - Ui.dp(56)) favourite(s); else listener.activated(s);
    }

    private void favourite(Song s) {
        scores.favourite(s.mid, !scores.favourite(s.mid));
        sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
        invalidate();
    }

    // ---- accessibility: each visible card is a virtual button

    @Override public AccessibilityNodeProvider getAccessibilityNodeProvider() { return nodes; }

    private final AccessibilityNodeProvider nodes = new AccessibilityNodeProvider() {
        @Override public AccessibilityNodeInfo createAccessibilityNodeInfo(int id) {
            if (id == HOST_VIEW_ID) {
                AccessibilityNodeInfo n = AccessibilityNodeInfo.obtain(Carousel.this);
                onInitializeAccessibilityNodeInfo(n);
                n.setClassName("android.widget.ListView");
                n.setScrollable(true);
                n.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                n.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
                for (int i = first(); i < list.size() && top(i) < scroll + getHeight() / 2f; i++) n.addChild(Carousel.this, i);
                return n;
            }
            if (id < 0 || id >= list.size()) return null;
            Song s = list.get(id);
            AccessibilityNodeInfo n = AccessibilityNodeInfo.obtain(Carousel.this, id);
            n.setParent(Carousel.this);
            n.setPackageName(getContext().getPackageName());
            n.setClassName("android.widget.Button");
            n.setContentDescription(s.title + ", " + (s.artist.isEmpty() ? "" : s.artist + ", ") + Ui.one(s.stars) + " stars" + (scores.favourite(s.mid) ? ", favourite" : "") + (id == sel ? ", selected, tap to play" : ""));
            int[] at = new int[2];
            getLocationOnScreen(at);
            float y = top(id) - scroll + getHeight() / 2f, x = left(id, y, height(id));
            Rect r = new Rect((int) x, (int) Math.max(0, y), getWidth(), (int) Math.min(getHeight(), y + height(id)));
            n.setBoundsInParent(r);
            r.offset(at[0], at[1]);
            n.setBoundsInScreen(r);
            n.setVisibleToUser(r.height() > 0);
            n.setEnabled(true);
            n.setClickable(true);
            n.setLongClickable(true);
            n.setFocusable(true);
            n.setSelected(id == sel);
            n.addAction(AccessibilityNodeInfo.ACTION_CLICK);
            n.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, "Show what can be done with it"));
            return n;
        }

        @Override public boolean performAction(int id, int action, Bundle args) {
            if (id == HOST_VIEW_ID && (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
                scroll = clamp(scroll + (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 1 : -1) * getHeight() * 0.8f);
                invalidate();
                return true;
            }
            if (id < 0 || id >= list.size()) return false;
            if (action == AccessibilityNodeInfo.ACTION_LONG_CLICK) { listener.held(list.get(id)); return true; }
            if (action != AccessibilityNodeInfo.ACTION_CLICK) return false;
            tap(id, 0, 0);
            return true;
        }
    };
}
