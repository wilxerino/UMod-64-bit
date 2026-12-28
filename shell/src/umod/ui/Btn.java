package umod.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.text.TextPaint;
import android.text.TextUtils;

/** Slanted button with an icon, a label or both. */
public final class Btn extends Tap implements Ui.Themed {
    public static final int MAIN = 0, SOFT = 1, BARE = 2, DANGER = 3;
    private final int kind;
    private String icon, label, shown;
    private TextPaint type;

    public Btn(Context c, int kind, String icon, String label, String description, Runnable action) {
        super(c, description, action);
        this.kind = kind;
        this.icon = icon;
        this.label = label;
        theme();
    }

    public void set(String icon, String label, String description) {
        this.icon = icon;
        this.label = label;
        shown = null;
        setContentDescription(description);
        requestLayout();
        invalidate();
    }

    @Override public void theme() { type = Ui.paint(Ui.strong, 15, 0); shown = null; }

    @Override protected void onMeasure(int ws, int hs) {
        float h = Ui.row(48), w = label == null ? h : type.measureText(label) + Ui.dp((icon == null ? 32 : 56) - (kind == BARE ? 12 : 0)) + h * Ui.slant;
        setMeasuredDimension(resolveSize(Math.round(w), ws), resolveSize(Math.round(h), hs));
    }

    @Override protected void paint(Canvas c, float down) {
        float w = getWidth(), h = getHeight(), in = Ui.dp(2) * down;
        int fill = kind == MAIN || isSelected() ? Ui.accent : kind == DANGER ? Ui.BAD : Ui.raised;
        int ink = kind == BARE && !isSelected() ? Ui.text : fill == Ui.raised ? Ui.text : fill == Ui.accent ? Ui.onAccent : Ui.inkOn(fill);
        if (!isEnabled()) ink = Ui.alpha(ink, 0.35f);
        if (kind != BARE || isSelected() || down > 0) {
            P.setColor(kind == BARE && !isSelected() ? Ui.alpha(Ui.raised, down) : Ui.mix(fill, ink | 0xff000000, 0.16f * down));
            c.drawPath(Ui.slab(PATH, in, in, w - in, h - in, Ui.slant, Ui.radius), P);
        }
        float icons = Ui.dp(22);
        if (label == null) { Icon.draw(c, icon, w / 2, h / 2, icons, ink, icon.equals("play")); return; }
        type.setColor(ink);
        float room = w - Ui.dp(icon == null ? 12 : 44) - h * Ui.slant;
        if (shown == null) shown = TextUtils.ellipsize(label, type, Math.max(0, room), TextUtils.TruncateAt.END).toString();
        float tw = type.measureText(shown), x = (w - tw - (icon == null ? 0 : icons + Ui.dp(8))) / 2;
        if (icon != null) { Icon.draw(c, icon, x + icons / 2, h / 2, icons, ink, icon.equals("play")); x += icons + Ui.dp(8); }
        c.drawText(shown, x, Ui.mid(type, h / 2), type);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { shown = null; }
}
