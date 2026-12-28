package umod.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;

/** Saturation/value field, hue bar, hex input and the colours already used in the skin. */
public final class ColorPicker extends LinearLayout {
    public interface OnColor { /** @param done false while the finger is still dragging */ void set(int color, boolean done); }

    private final float[] hsv = new float[3];
    private final OnColor change;
    private final Sheet.Input hex;
    private final Field field;
    private final Hue hue;
    private int color;
    private boolean typing;

    public ColorPicker(Context c, String title, int initial, int[] used, OnColor change, Runnable done) {
        super(c);
        this.change = change;
        setOrientation(VERTICAL);
        LinearLayout top = new LinearLayout(c);
        top.setGravity(android.view.Gravity.CENTER_VERTICAL);
        top.addView(new Label(c, title, 18, Label.STRONG), Ui.line(0, -2, 1, 16, 0, 8, 0));
        hex = new Sheet.Input(c, "", "Hex colour");
        top.addView(hex, Ui.line(112, 48, 0, 0, 0, 8, 0));
        top.addView(new Btn(c, Btn.MAIN, "check", null, "Done", done), Ui.line(56, 48, 0, 0, 0, 12, 0));
        addView(top, Ui.line(-1, 52, 0, 0, 4, 0, 8));
        field = new Field(c);
        addView(field, Ui.line(-1, 0, 1, 16, 0, 16, 10));
        hue = new Hue(c);
        addView(hue, Ui.line(-1, 48, 0, 16, 0, 16, 4));
        LinearLayout row = new LinearLayout(c);
        for (final int u : used) {
            Tap t = new Tap(c, "Use " + umod.skin.Skin.hex(u), new Runnable() { @Override public void run() { set(u); tell(true); } }) {
                @Override protected void paint(Canvas cv, float down) {
                    float in = Ui.dp(3 + 2 * down);
                    P.setColor(Ui.faint);
                    cv.drawPath(Ui.slab(PATH, in - 2, in - 2, getWidth() - in + 2, getHeight() - in + 2, Ui.slant, Ui.radius), P);
                    P.setColor(u);
                    cv.drawPath(Ui.slab(PATH, in, in, getWidth() - in, getHeight() - in, Ui.slant, Ui.radius), P);
                }
            };
            row.addView(t, Ui.line(0, 48, 1, 0, 0, 0, 0));
        }
        addView(row, Ui.line(-1, 48, 0, 14, 0, 14, 8));
        set(initial);
        hex.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int d) {}
            @Override public void afterTextChanged(Editable e) {
                String s = e.toString().trim();
                if (typing || !s.matches("#?[0-9A-Fa-f]{6}")) return;
                int v = Color.parseColor(s.startsWith("#") ? s : "#" + s);
                if (v == color) return;
                color = v;
                Color.colorToHSV(v, hsv);
                field.invalidate();
                hue.invalidate();
                tell(true);
            }
        });
    }

    private void set(int c) {
        color = c | 0xff000000;
        Color.colorToHSV(color, hsv);
        text();
        field.invalidate();
        hue.invalidate();
    }

    private void text() {
        typing = true;
        hex.setText(umod.skin.Skin.hex(color));
        typing = false;
    }

    private void moved(boolean done) {
        color = Color.HSVToColor(hsv);
        text();
        field.invalidate();
        hue.invalidate();
        tell(done);
    }

    private void tell(boolean done) { change.set(color, done); }

    private static float part(float v, float size) { return Math.max(0, Math.min(1, v / size)); }

    private static boolean ends(MotionEvent e) { return e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL; }

    private final class Field extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float[] pure = {0, 1, 1};
        private Shader dark, shade;
        private float forHue = -1;

        Field(Context c) { super(c); setContentDescription("Saturation and brightness"); ring.setStyle(Paint.Style.STROKE); }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            dark = new LinearGradient(0, 0, 0, h, 0, 0xff000000, Shader.TileMode.CLAMP);
            forHue = -1;
        }

        @Override protected void onDraw(Canvas c) {
            if (forHue != hsv[0]) {
                pure[0] = forHue = hsv[0];
                shade = new LinearGradient(0, 0, getWidth(), 0, 0xffffffff, Color.HSVToColor(pure), Shader.TileMode.CLAMP);
            }
            p.setShader(shade);
            c.drawRect(0, 0, getWidth(), getHeight(), p);
            p.setShader(dark);
            c.drawRect(0, 0, getWidth(), getHeight(), p);
            float x = hsv[1] * getWidth(), y = (1 - hsv[2]) * getHeight();
            ring.setStrokeWidth(Ui.dp(5));
            ring.setColor(0xff000000);
            c.drawCircle(x, y, Ui.dp(11), ring);
            ring.setStrokeWidth(Ui.dp(3));
            ring.setColor(0xffffffff);
            c.drawCircle(x, y, Ui.dp(11), ring);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            getParent().requestDisallowInterceptTouchEvent(true);
            hsv[1] = part(e.getX(), getWidth());
            hsv[2] = 1 - part(e.getY(), getHeight());
            moved(ends(e));
            return true;
        }
    }

    private final class Hue extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Shader shade;

        Hue(Context c) { super(c); setContentDescription("Hue"); }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            int[] c = new int[13];
            for (int i = 0; i < 13; i++) c[i] = Color.HSVToColor(new float[]{i * 30 % 360, 1, 1});
            shade = new LinearGradient(0, 0, w, 0, c, null, Shader.TileMode.CLAMP);
        }

        @Override protected void onDraw(Canvas c) {
            float h = getHeight(), x = hsv[0] / 360 * getWidth(), m = Ui.dp(12);
            p.setShader(shade);
            c.drawRect(0, m, getWidth(), h - m, p);
            p.setShader(null);
            p.setColor(0xff000000);
            c.drawRect(x - Ui.dp(5), m - Ui.dp(6), x + Ui.dp(5), h - m + Ui.dp(6), p);
            p.setColor(0xffffffff);
            c.drawRect(x - Ui.dp(3), m - Ui.dp(4), x + Ui.dp(3), h - m + Ui.dp(4), p);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            getParent().requestDisallowInterceptTouchEvent(true);
            hsv[0] = part(e.getX(), getWidth()) * 359.9f;
            moved(ends(e));
            return true;
        }
    }
}
