package umod.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

import umod.song.Preview;

/** Our mark: a round board with four lanes and four tiles, one letter each. It moves with the previewed song's beat. */
public final class Logo extends Tap {
    private static final float[][] LETTERS = {
            {0, 0, 0, 1, 1, 1, 1, 0}, {0, 1, 0, 0, 0.5f, 0.5f, 1, 0, 1, 1},
            {0, 0, 0, 1, 1, 1, 1, 0, 0, 0, 0, 1}, {0, 0, 0, 1, 0.65f, 1, 1, 0.75f, 1, 0.25f, 0.65f, 0, 0, 0, 0, 1}};
    private static final float[] DROP = {-0.1f, 0.07f, -0.05f, 0.11f};
    private final Preview preview;
    private final Path[] letters = new Path[4];
    private final Path disc = new Path();
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] beat = new float[2];

    public Logo(Context c, Preview preview, String description, Runnable action) {
        super(c, description, action);
        this.preview = preview;
        stroke.setStyle(Paint.Style.STROKE);
        for (int i = 0; i < 4; i++) {
            Path p = letters[i] = new Path();
            for (int k = 0; k < LETTERS[i].length; k += 2) if (k == 0) p.moveTo(LETTERS[i][0], LETTERS[i][1]); else p.lineTo(LETTERS[i][k], LETTERS[i][k + 1]);
        }
    }

    @Override public void setVisibility(int v) { super.setVisibility(v); invalidate(); }

    @Override protected void paint(Canvas c, float down) {
        float w = getWidth(), cx = w / 2, r = w * 0.4f, age = 1;
        boolean live = Prefs.on(Prefs.MOTION) && preview.beat(beat);
        if (live) { age = beat[0] / beat[1]; postInvalidateOnAnimation(); }
        float hit = (1 - age) * (1 - age);
        c.save();
        float k = 1 - 0.05f * down + 0.025f * hit;
        c.scale(k, k, cx, cx);
        if (live) {
            stroke.setColor(Ui.alpha(Ui.accent, 0.35f * (1 - age)));
            stroke.setStrokeWidth(w * 0.012f);
            c.drawCircle(cx, cx, r * (1.04f + 0.2f * age), stroke);
        }
        P.setColor(Ui.accent);
        c.drawCircle(cx, cx, r * 1.045f, P);
        int board = Ui.mix(Ui.bg, 0xff000000, Ui.light ? 0.82f : 0.45f);
        P.setColor(board);
        c.drawCircle(cx, cx, r * 0.965f, P);
        disc.rewind();
        disc.addCircle(cx, cx, r * 0.965f, Path.Direction.CW);
        c.save();
        c.clipPath(disc);
        c.translate(cx, cx);
        c.skew(-Ui.slant, 0);
        float lane = r * 0.43f, tw = lane * 0.88f, th = lane * 1.5f;
        P.setColor(Ui.mix(board, 0xffffffff, 0.1f));
        for (int i = 1; i < 4; i++) c.drawRect((i - 2) * lane - r * 0.006f, -r * 1.2f, (i - 2) * lane + r * 0.006f, r * 1.2f, P);
        for (int i = 0; i < 4; i++) {
            float late = Math.max(0, 1 - Math.abs(age - i * 0.14f) * 5), x = (i - 2) * lane + (lane - tw) / 2, y = DROP[i] * r - th / 2 + (live ? late * r * 0.035f : 0);
            P.setColor(Ui.accent);
            float rad = Math.min(Ui.radius * 1.5f, tw * 0.2f);
            c.drawRoundRect(x, y, x + tw, y + th, rad, rad, P);
            c.save();
            c.translate(x + tw * 0.27f, y + th * 0.3f);
            c.scale(tw * 0.46f, tw * 0.46f * 1.45f);
            stroke.setColor(board);
            stroke.setStrokeWidth(0.36f);
            c.drawPath(letters[i], stroke);
            c.restore();
        }
        c.restore();
        c.restore();
    }
}
