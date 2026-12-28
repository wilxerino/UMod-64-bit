package umod.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;

import umod.skin.BoardArt;

/** A small self-playing board: tiles, doubles, holds, hits and one miss, all drawn from the skin being shown. */
public final class BoardPreview extends View {
    /** row, lane, length in rows; a negative length marks a wrong tap in that lane. */
    private static final int[][] SONG = {{0, 1, 1}, {1, 3, 1}, {2, 0, 3}, {5, 2, 1}, {6, 0, 1}, {6, 3, 1}, {7, 1, 1}, {8, 2, 1}, {9, 3, 3}, {12, 1, 1}, {13, 0, 1}, {13, 2, -1}, {14, 2, 1}, {15, 3, 1}};
    private static final int LOOP = 16;
    private BoardArt art;
    private float pos = 1.4f;
    private long last;

    public BoardPreview(Context c) { super(c); }

    public void set(BoardArt a) { art = a; invalidate(); }

    @Override protected void onDraw(Canvas c) {
        if (art == null) return;
        long now = System.nanoTime();
        if (Prefs.on(Prefs.MOTION)) {
            if (last != 0) pos = (pos + Math.min(0.05f, (now - last) / 1e9f) * 2.6f) % LOOP;
            postInvalidateOnAnimation();
        }
        last = now;
        float w = getWidth(), h = getHeight(), cw = w / 4, ch = h / 4;
        art.board(c, w, h);
        art.lines(c, w, h, w / 411);
        c.save();
        c.clipRect(0, 0, w, h);
        for (int[] n : SONG) for (int turn = -1; turn < 2; turn++) {
            int len = Math.abs(n[2]);
            float age = pos - 1.3f - n[0] - turn * LOOP; // rows since it was played
            float b = h - ch + age * ch, t = b - len * ch, l = n[1] * cw;
            if (b < 0 || t > h) continue;
            if (n[2] < 0) { if (age > 0 && age < 1.6f && (int) (age * 5) % 2 == 0) art.miss(c, l, t, l + cw, b); }
            else if (len == 1) { if (age < 0) art.tile(c, l, t, l + cw, b); else art.hit(c, l, t, l + cw, b, Math.min(1, age * 1.7f)); }
            else if (age < len) art.hold(c, l, t, l + cw, b, ch, Math.max(0, age / len));
            else {
                art.hit(c, l, t, l + cw, b, Math.min(1, (age - len) * 1.7f));
                if (age < len + 1.2f) art.bonus(c, len, l + cw / 2, t - ch * 0.08f, cw * 0.45f);
            }
        }
        c.restore();
    }
}
