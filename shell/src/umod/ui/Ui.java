package umod.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.text.TextPaint;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import umod.skin.Skin;

/** Theme tokens derived from the active skin, plus the few shapes every screen is made of. */
public final class Ui {
    /** Views that keep skin-derived state implement this; everything else just repaints. */
    public interface Themed { void theme(); }

    /** Pixels per dp, including the user's interface scale. */
    public static float D = 1;
    public static int bg, text, dim, faint, surface, raised, accent, onAccent;
    public static final int BAD = 0xffff5a4f;
    public static boolean light;
    /** Corner radius in px, slant as horizontal shift per px of height, row height multiplier. */
    public static float radius, slant, density;
    public static Typeface display, strong, body;

    private Ui() {}

    public static float dp(float v) { return v * D; }
    public static int px(float v) { return Math.round(v * D); }
    public static int row(float v) { return Math.max(Math.round(48 * D), Math.round(v * D * density)); }

    public static void apply(Context c, Skin s) {
        D = c.getResources().getDisplayMetrics().density * Prefs.num(Prefs.SCALE, 1);
        bg = s.color("bg");
        accent = s.color("accent");
        light = lum(bg) > 0.45f;
        int ink = light ? 0xff000000 : 0xffffffff;
        text = mix(bg, ink, 0.93f);
        dim = mix(bg, ink, light ? 0.68f : 0.7f);
        faint = mix(bg, ink, 0.22f);
        int solid = mix(bg, light ? 0xffffffff : ink, light ? 0.6f : 0.09f);
        surface = alpha(solid, s.num("surface"));
        raised = mix(bg, ink, light ? 0.1f : 0.17f);
        onAccent = lum(accent) > 0.32f ? mix(accent, 0xff000000, 0.86f) : 0xffffffff;
        radius = dp(s.num("radius"));
        slant = s.num("slant");
        density = s.num("density");
        int w = (int) s.num("weight");
        display = face("sans-serif-condensed", 500 + w * 100, w > 0);
        strong = face("sans-serif", 400 + w * 100, w > 1);
        body = face("sans-serif", 400, false);
    }

    private static Typeface face(String family, int weight, boolean bold) {
        Typeface t = Typeface.create(family, bold ? Typeface.BOLD : Typeface.NORMAL);
        return Build.VERSION.SDK_INT >= 28 ? Typeface.create(Typeface.create(family, Typeface.NORMAL), weight, false) : t;
    }

    /** Re-reads the theme in a whole view tree. */
    public static void retheme(View v) {
        if (v instanceof Themed) ((Themed) v).theme();
        v.invalidate();
        v.requestLayout();
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) retheme(((ViewGroup) v).getChildAt(i));
    }

    // ---- colour

    public static float lum(int c) {
        return 0.2126f * lin(Color.red(c)) + 0.7152f * lin(Color.green(c)) + 0.0722f * lin(Color.blue(c));
    }

    private static float lin(int v) { return (float) Math.pow(v / 255f, 2.2); }

    public static int mix(int a, int b, float t) {
        return Color.argb(255, Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    public static int alpha(int c, float a) { return (c & 0xffffff) | Math.round(Math.max(0, Math.min(1, a)) * 255) << 24; }

    /** Best readable ink on a colour. */
    public static int inkOn(int c) { return lum(c) > 0.32f ? 0xff15181a : 0xffffffff; }

    private static final int[] HEAT = {0xff4fc3a1, 0xff62c8dc, 0xfff2d14b, 0xffff9a3d, 0xffff5a4f, 0xffe8437f, 0xffa04be0};

    /** Colour of a difficulty in stars: green, blue, yellow, orange, red, magenta, violet. */
    public static int heat(float stars) {
        float f = Math.max(0, Math.min(HEAT.length - 1.001f, (stars - 1) * 0.95f));
        int c = mix(HEAT[(int) f], HEAT[(int) f + 1], f - (int) f);
        return light ? mix(c, 0xff000000, 0.3f) : c;
    }

    // ---- shapes

    private static final float[] QUAD = new float[8];

    /** Rounded parallelogram; the top edge is shifted right by slant*height. Main thread only. */
    public static Path slab(Path out, float l, float t, float r, float b, float slant, float radius) {
        float s = (b - t) * slant;
        float[] q = QUAD;
        q[0] = l + s; q[1] = t; q[2] = r; q[3] = t; q[4] = r - s; q[5] = b; q[6] = l; q[7] = b;
        return round(out, q, Math.min(radius, Math.min(b - t, r - l - s) / 2));
    }

    private static Path round(Path out, float[] q, float radius) {
        out.rewind();
        int n = q.length / 2;
        for (int i = 0; i < n; i++) {
            int a = (i + n - 1) % n * 2, c = i * 2, d = (i + 1) % n * 2;
            float ax = q[a] - q[c], ay = q[a + 1] - q[c + 1], dx = q[d] - q[c], dy = q[d + 1] - q[c + 1];
            float ka = radius / Math.max(1, (float) Math.hypot(ax, ay)), kd = radius / Math.max(1, (float) Math.hypot(dx, dy));
            if (i == 0) out.moveTo(q[c] + ax * ka, q[c + 1] + ay * ka);
            else out.lineTo(q[c] + ax * ka, q[c + 1] + ay * ka);
            out.quadTo(q[c], q[c + 1], q[c] + dx * kd, q[c + 1] + dy * kd);
        }
        out.close();
        return out;
    }

    private static final Path STAR = new Path();

    public static void star(android.graphics.Canvas c, float cx, float cy, float r, Paint p) {
        STAR.rewind();
        for (int i = 0; i < 10; i++) {
            double a = -Math.PI / 2 + i * Math.PI / 5;
            float k = i % 2 == 0 ? r : r * 0.46f, x = cx + (float) Math.cos(a) * k, y = cy + (float) Math.sin(a) * k;
            if (i == 0) STAR.moveTo(x, y); else STAR.lineTo(x, y);
        }
        STAR.close();
        c.drawPath(STAR, p);
    }

    public static void crown(android.graphics.Canvas c, float cx, float cy, float r, Paint p) {
        STAR.rewind();
        STAR.moveTo(cx - r, cy - r * 0.55f);
        STAR.lineTo(cx - r * 0.45f, cy);
        STAR.lineTo(cx, cy - r * 0.9f);
        STAR.lineTo(cx + r * 0.45f, cy);
        STAR.lineTo(cx + r, cy - r * 0.55f);
        STAR.lineTo(cx + r * 0.8f, cy + r * 0.75f);
        STAR.lineTo(cx - r * 0.8f, cy + r * 0.75f);
        STAR.close();
        c.drawPath(STAR, p);
    }

    private static final RectF TICK = new RectF();
    private static final Path TICKS = new Path();

    /** Difficulty as ten slanted tiles, filled up to the value. */
    public static void ticks(android.graphics.Canvas c, float x, float y, float w, float h, float stars, int on, int off, Paint p) {
        float step = w / 10, tw = step * 0.72f;
        for (int i = 0; i < 10; i++) {
            float l = x + i * step;
            slab(TICKS, l, y, l + tw + h * slant, y + h, slant, h * 0.15f);
            p.setColor(off);
            c.drawPath(TICKS, p);
            float f = Math.min(1, stars - i);
            if (f <= 0) continue;
            p.setColor(on);
            TICK.set(l, y, l + (tw + h * slant) * f, y + h);
            c.save();
            c.clipRect(TICK);
            c.drawPath(TICKS, p);
            c.restore();
        }
    }

    // ---- small helpers

    public static TextPaint paint(Typeface f, float size, int color) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setTypeface(f);
        p.setTextSize(dp(size));
        p.setColor(color);
        return p;
    }

    /** Baseline that centres capital letters on y. */
    public static float mid(Paint p, float y) { return y + p.getTextSize() * 0.355f; }

    /** Text cursor in the accent colour, where Android lets an app set it. */
    public static void cursor(android.widget.EditText e) {
        if (Build.VERSION.SDK_INT < 29) return;
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(accent);
        d.setSize(px(2), 0);
        e.setTextCursorDrawable(d);
    }

    public static void buzz(View v) {
        if (Prefs.on(Prefs.HAPTICS)) v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
    }

    public static FrameLayout.LayoutParams at(float w, float h, int gravity, float l, float t, float r, float b) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(size(w), size(h), gravity);
        p.setMargins(px(l), px(t), px(r), px(b));
        return p;
    }

    public static LinearLayout.LayoutParams line(float w, float h, float weight, float l, float t, float r, float b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(size(w), size(h), weight);
        p.setMargins(px(l), px(t), px(r), px(b));
        return p;
    }

    private static int size(float v) { return v < 0 ? (int) v : px(v); }

    public static String time(int seconds) {
        return seconds >= 3600 ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    public static String one(float v) { return String.format(java.util.Locale.ROOT, "%.1f", v); }
    public static String group(int v) { return String.format(java.util.Locale.US, "%,d", v); }
}
