package umod.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.os.Bundle;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;

/** Setting rows shared by the options panel and the skin editor. */
public final class Rows {
    public interface OnFlag { void set(boolean v); }
    public interface OnNum { /** @param done false while the finger is still dragging */ void set(float v, boolean done); }
    public interface OnPick { void set(int i); }
    public interface Words { String of(float v); }

    private Rows() {}

    private abstract static class Row extends Tap implements Ui.Themed {
        final String label, hint;
        TextPaint name, note;
        String cut;
        private StaticLayout lines;

        Row(Context c, String label, String hint, Runnable r) {
            super(c, hint == null ? label : label + ". " + hint, r);
            this.label = label;
            this.hint = hint;
            theme();
        }

        @Override public void theme() {
            name = Ui.paint(Ui.body, 15.5f, Ui.text);
            note = Ui.paint(Ui.body, 13, Ui.dim);
            cut = null;
            requestLayout(); // the wrapped hint holds the old paint
        }

        float tall() { return 52; }

        /** Width in dp the control on the right needs beside a hint. */
        float side() { return 56; }

        @Override protected void onMeasure(int ws, int hs) {
            int w = getDefaultSize(0, ws);
            lines = hint == null ? null : new StaticLayout(hint, note, Math.max(1, w - Ui.px(16 + side())), Layout.Alignment.ALIGN_NORMAL, 1, 0, false);
            setMeasuredDimension(w, Ui.row(hint == null ? tall() : 48) + (hint == null ? 0 : lines.getHeight()));
        }

        /** Draws press feedback and the texts, leaving `room` px free on the right. */
        void texts(Canvas c, float down, float room, float cy) {
            if (down > 0) { P.setColor(Ui.alpha(Ui.raised, down * 0.8f)); c.drawRect(0, 0, getWidth(), getHeight(), P); }
            float x = Ui.dp(16), w = Math.max(0, getWidth() - x - room);
            if (cut == null) cut = TextUtils.ellipsize(label, name, w, TextUtils.TruncateAt.END).toString();
            if (hint == null) { c.drawText(cut, x, Ui.mid(name, cy), name); return; }
            c.drawText(cut, x, Ui.mid(name, Ui.dp(22)), name);
            c.save();
            c.translate(x, Ui.dp(34));
            lines.draw(c);
            c.restore();
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { cut = null; }
    }

    /** Label with an icon at the right; the whole row acts. */
    public static final class Action extends Row {
        private final String icon;
        public Action(Context c, String icon, String label, String hint, Runnable r) { super(c, label, hint, r); this.icon = icon; }
        @Override protected void paint(Canvas c, float down) {
            texts(c, down, Ui.dp(56), getHeight() / 2f);
            Icon.draw(c, icon, getWidth() - Ui.dp(32), getHeight() / 2f, Ui.dp(22), Ui.dim, false);
        }
    }

    public static final class Switch extends Row {
        private final Spring pos = new Spring(34);
        private final boolean[] state;

        public Switch(Context c, String label, String hint, boolean on, OnFlag f) { this(c, label, hint, new boolean[]{on}, f); }

        private Switch(Context c, String label, String hint, final boolean[] state, final OnFlag f) {
            super(c, label, hint, new Runnable() { @Override public void run() { state[0] = !state[0]; f.set(state[0]); } });
            this.state = state;
            pos.snap(state[0] ? 1 : 0);
        }

        @Override float side() { return 76; }

        @Override protected void paint(Canvas c, float down) {
            pos.to = state[0] ? 1 : 0;
            if (pos.step()) postInvalidateOnAnimation();
            texts(c, down, Ui.dp(76), getHeight() / 2f);
            float w = Ui.dp(46), h = Ui.dp(24), x = getWidth() - Ui.dp(16) - w, y = (getHeight() - h) / 2, r = Math.min(Ui.radius, h / 2), k = Ui.dp(3);
            P.setColor(Ui.mix(Ui.faint, Ui.accent, pos.x));
            c.drawPath(Ui.slab(PATH, x, y, x + w, y + h, Ui.slant, r), P);
            float kw = Ui.dp(20), kx = x + k + (w - kw - k * 2) * pos.x;
            P.setColor(Ui.mix(Ui.text, Ui.onAccent, pos.x));
            c.drawPath(Ui.slab(PATH, kx, y + k, kx + kw, y + h - k, Ui.slant, Math.max(0, r - k / 2)), P);
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo i) {
            super.onInitializeAccessibilityNodeInfo(i);
            i.setClassName("android.widget.Switch");
            i.setCheckable(true);
            i.setChecked(state[0]);
        }
    }

    /** Colour swatch row. */
    public static final class Swatch extends Row {
        private int color;
        private final RectF box = new RectF();
        public Swatch(Context c, String label, int color, Runnable r) { super(c, label, null, r); set(color); }
        public void set(int color) {
            this.color = color;
            setContentDescription(label + ", " + (color == 0 ? "automatic" : umod.skin.Skin.hex(color)));
            invalidate();
        }
        @Override protected void paint(Canvas c, float down) {
            texts(c, down, Ui.dp(170), getHeight() / 2f);
            float h = Ui.dp(30), w = Ui.dp(56), x = getWidth() - Ui.dp(16) - w, y = (getHeight() - h) / 2;
            String s = color == 0 ? "Automatic" : umod.skin.Skin.hex(color);
            c.drawText(s, x - Ui.dp(12) - note.measureText(s), Ui.mid(note, getHeight() / 2f), note);
            box.set(x, y, x + w, y + h);
            Ui.slab(PATH, x, y, x + w, y + h, Ui.slant, Ui.radius);
            P.setColor(Ui.faint);
            c.drawPath(PATH, P);
            float in = Ui.dp(1.5f);
            P.setColor(color == 0 ? Ui.surface | 0xff000000 : color);
            c.drawPath(Ui.slab(PATH, x + in, y + in, x + w - in, y + h - in, Ui.slant, Math.max(0, Ui.radius - in)), P);
        }
    }

    /** Label, value and a track. Horizontal drags are taken, vertical ones still scroll the list. */
    public static final class Slide extends Row {
        private final float min, max, step;
        private final boolean percent;
        private final OnNum f;
        private Words words;
        private float value, downX, downY;
        private boolean dragging, nudge;
        private String shown;

        public Slide(Context c, String label, float min, float max, float value, boolean percent, OnNum f) { this(c, label, min, max, value, percent, 0, f); }

        /** @param step snaps to its multiples and shows a factor such as 1.25x; 0 slides freely */
        public Slide(Context c, String label, float min, float max, float value, boolean percent, float step, OnNum f) {
            super(c, label, null, null);
            this.step = step;
            this.min = min; this.max = max; this.percent = percent; this.f = f;
            setClickable(true);
            put(value);
        }

        @Override float tall() { return 64; }

        /** Shows what w makes of the value instead of the number. */
        public Slide words(Words w) { words = w; put(value); return this; }

        /** Adds a minus and a plus beside the track that move it by one step. */
        public Slide nudge() { nudge = true; invalidate(); return this; }

        private float inset() { return nudge ? Ui.dp(56) : Ui.dp(16); }

        private void put(float v) {
            value = Math.max(min, Math.min(max, step > 0 ? Math.round(Math.round(v / step) * step * 100) / 100f : v));
            shown = words != null ? words.of(value) : step > 0 ? umod.song.Scores.times(value) : percent ? Math.round(value * 100) + "%" : Ui.one(value);
            setContentDescription(label + ", " + shown);
            invalidate();
        }

        @Override protected void paint(Canvas c, float down) {
            texts(c, 0, words == null ? Ui.dp(72) : Ui.dp(28) + note.measureText(shown), getHeight() * 0.3f);
            c.drawText(shown, getWidth() - Ui.dp(16) - note.measureText(shown), Ui.mid(note, getHeight() * 0.3f), note);
            float x0 = inset(), x1 = getWidth() - inset(), y = getHeight() * 0.7f, t = Ui.dp(2), kw = Ui.dp(12 + 3 * down), kh = Ui.dp(22 + 4 * down);
            float x = x0 + (x1 - x0 - kw) * (value - min) / (max - min);
            if (nudge) {
                float in = Ui.dp(30), r = Ui.dp(7);
                P.setColor(value > min ? Ui.text : Ui.faint);
                c.drawRect(in - r, y - t / 2, in + r, y + t / 2, P);
                P.setColor(value < max ? Ui.text : Ui.faint);
                c.drawRect(getWidth() - in - r, y - t / 2, getWidth() - in + r, y + t / 2, P);
                c.drawRect(getWidth() - in - t / 2, y - r, getWidth() - in + t / 2, y + r, P);
            }
            P.setColor(Ui.faint);
            c.drawRect(x0, y - t, x1, y + t, P);
            P.setColor(Ui.accent);
            c.drawRect(x0, y - t, x, y + t, P);
            c.drawPath(Ui.slab(PATH, x - kh * Ui.slant / 2, y - kh / 2, x + kw + kh * Ui.slant / 2, y + kh / 2, Ui.slant, Math.min(Ui.radius, kw / 2)), P);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float x0 = inset() + Ui.dp(6), v = min + (max - min) * (e.getX() - x0) / (getWidth() - 2 * x0);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX(); downY = e.getY();
                    setPressed(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging && Math.abs(e.getX() - downX) > ViewConfiguration.get(getContext()).getScaledTouchSlop() / 2f
                            && Math.abs(e.getX() - downX) > Math.abs(e.getY() - downY)) {
                        dragging = true;
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (dragging) { put(v); f.set(value, false); }
                    return true;
                case MotionEvent.ACTION_UP:
                    int by = !nudge || dragging ? 0 : downX < Ui.dp(50) ? -1 : downX > getWidth() - Ui.dp(50) ? 1 : 0;
                    if (by != 0) Ui.buzz(this);
                    put(by == 0 ? v : value + by * step);
                    f.set(value, true);
                    break;
                case MotionEvent.ACTION_CANCEL:
                    if (dragging) f.set(value, true);
            }
            dragging = false;
            setPressed(false);
            return true;
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo i) {
            super.onInitializeAccessibilityNodeInfo(i);
            i.setClassName("android.widget.SeekBar");
            i.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            i.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        }

        @Override public boolean performAccessibilityAction(int a, Bundle b) {
            int d = a == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 1 : a == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD ? -1 : 0;
            if (d == 0) return super.performAccessibilityAction(a, b);
            put(value + d * (step > 0 ? step : (max - min) / 20));
            f.set(value, true);
            return true;
        }
    }

    /** One of a few options side by side; tapping a segment picks it. */
    public static final class Pick extends Row {
        private final String[] options;
        private final OnPick f;
        private int at;
        private final Spring pos = new Spring(34);

        public Pick(Context c, String label, String[] options, int at, OnPick f) {
            super(c, label, null, null);
            this.options = options; this.f = f;
            setClickable(true);
            pos.snap(at);
            put(at);
        }

        private void put(int i) { at = i; pos.to = i; setContentDescription(label + ", " + options[i]); invalidate(); }

        @Override float tall() { return 84; }

        @Override protected void paint(Canvas c, float down) {
            if (pos.step()) postInvalidateOnAnimation();
            texts(c, 0, 0, Ui.dp(18));
            float x0 = Ui.dp(16), w = (getWidth() - 2 * x0) / options.length, t = Ui.dp(34), b = getHeight() - Ui.dp(6), s = (b - t) * Ui.slant;
            P.setColor(Ui.raised);
            c.drawPath(Ui.slab(PATH, x0, t, getWidth() - x0, b, Ui.slant, Ui.radius), P);
            P.setColor(Ui.accent);
            float x = x0 + pos.x * (w - s / options.length);
            c.drawPath(Ui.slab(PATH, x, t, x + w - s / options.length + s, b, Ui.slant, Ui.radius), P);
            for (int i = 0; i < options.length; i++) {
                note.setColor(i == at ? Ui.onAccent : Ui.text);
                c.drawText(options[i], x0 + (i + 0.5f) * (w - s / options.length) + s / 2 - note.measureText(options[i]) / 2, Ui.mid(note, (t + b) / 2), note);
            }
            note.setColor(Ui.dim);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                int i = (int) ((e.getX() - Ui.dp(16)) / (getWidth() - Ui.dp(32)) * options.length);
                choose(Math.max(0, Math.min(options.length - 1, i)));
            }
            return true;
        }

        private void choose(int i) { if (i != at) { Ui.buzz(this); put(i); f.set(i); } }

        @Override public boolean performAccessibilityAction(int a, Bundle b) {
            if (a != AccessibilityNodeInfo.ACTION_CLICK) return super.performAccessibilityAction(a, b);
            choose((at + 1) % options.length);
            return true;
        }
    }
}
