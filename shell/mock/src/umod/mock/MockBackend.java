package umod.mock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;


import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import umod.engine.Engine;

/**
 * A playable stand-in for the engine. It draws only what the engine would: frames cut from the override files, by the
 * original plist, stretched to 4x4 cells. Tap tiles to score; tapping an empty lane or letting a tile pass ends the run.
 */
final class MockBackend implements Engine.Backend {
    private static final String TAG = "umod-mock";
    private static final int LAP = 12;
    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> flags = new HashSet<>();
    private final Board board;
    private Engine.Listener listener;
    private boolean ready;
    private int mid, phase, score, tiles;
    private float maxTps;
    private boolean asked; // the end that follows a declined revive is final

    MockBackend(Context c) {
        ctx = c;
        board = new Board(c);
        main.postDelayed(new Runnable() { @Override public void run() { board.load(); ready = true; if (listener != null) listener.onReady(); } }, 900);
    }

    View view() { return board; }

    @Override public void setListener(Engine.Listener l) { listener = l; }
    @Override public boolean ready() { return ready; }
    @Override public File overrideDir() { return new File(ctx.getFilesDir(), "umod/active"); }
    @Override public void setFlag(String name, boolean on) { if (on ? flags.add(name) : flags.remove(name)) Log.i(TAG, "flag " + name + "=" + on); }
    @Override public void setTileSpeed(float times) { Log.i(TAG, "tile speed " + times); }
    @Override public void setSpeed(float times) { Log.i(TAG, "speed " + times); }
    @Override public void setLaneLines(int argb, float width) { board.line = argb; board.lineWidth = width; board.invalidate(); }
    @Override public void setHoldLabel(int argb) { board.label = argb; }

    @Override public void play(int m, File chart, float[] rows) {
        mid = m;
        phase = 1;
        score = tiles = 0;
        maxTps = 0;
        main.postDelayed(new Runnable() {
            @Override public void run() { if (phase != 1) return; phase = 2; board.reset(); listener.onStarted(mid); }
        }, 700);
    }

    @Override public void pause() { if (phase == 3) phase = 4; }
    @Override public void resume() { if (phase == 4) { phase = 3; board.last = 0; board.invalidate(); } }
    @Override public void quit() { phase = 0; }
    @Override public void revive(boolean yes) {
        if (phase != 6) return;
        phase = yes ? 2 : 3;
        if (yes) board.back(); else end(true);
    }


    @Override public void poll(Engine.State s) {
        s.phase = phase;
        s.score = score;
        s.tiles = tiles;
        s.stars = Math.min(3, tiles / LAP);
        s.crowns = !flags.contains("endless") ? 0 : Math.max(0, Math.min(3, tiles / LAP - 3));
        s.tps = phase == 3 ? board.speed : 0;
        s.progress = tiles % LAP / (float) LAP;
    }

    /** Runs on the shell's worker thread. */
    @Override public void applySkin() {
        Log.i(TAG, "applySkin");
        main.post(new Runnable() { @Override public void run() { board.load(); } });
    }

    private void end(boolean failed) {
        if (phase == 0 || phase >= 5) return;
        final boolean ask = failed && tiles > 0 && flags.contains("revive") && !asked;
        asked = ask;
        phase = ask ? 6 : 5;
        Engine.State s = new Engine.State();
        poll(s);
        final Engine.Result r = new Engine.Result();
        r.mid = mid; r.score = score; r.tiles = tiles; r.stars = s.stars; r.crowns = s.crowns; r.maxTps = maxTps; r.failed = failed;
        main.postDelayed(new Runnable() { @Override public void run() { if (ask) listener.onMissed(r); else listener.onFinished(r); } }, failed ? 600 : 0);
    }

    private final class Board extends View {
        private static final int ROWS = 400;
        private final int[] lane = new int[ROWS];
        private final float[] hitAt = new float[ROWS];
        private final Map<String, Bitmap> frames = new HashMap<>();
        private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF box = new RectF();
        private Bitmap back;
        private int line = Color.WHITE, label, next, wrongLane = -1;
        private float lineWidth, pos, speed;
        private long last;

        Board(Context c) { super(c); reset(); }

        void reset() {
            Random r = new Random(mid);
            for (int i = 0; i < ROWS; i++) { lane[i] = i == 0 ? r.nextInt(4) : (lane[i - 1] + 1 + r.nextInt(3)) % 4; hitAt[i] = -1; }
            next = 0;
            pos = 0;
            speed = 3;
            wrongLane = -1;
            last = 0;
            invalidate();
        }

        void back() { asked = false; pos = next; wrongLane = -1; last = 0; invalidate(); }

        /** A row is a hold of three cells every eighth row; the rows it covers are empty. */
        private int length(int row) { return row % 8 == 5 ? 3 : row % 8 > 5 ? 0 : 1; }

        void load() {
            try {
                atlas("res/gameImage/1");
                back = bitmap("res/UI/Prop/loop1_bg_1.jpg");
            } catch (IOException e) { throw new IllegalStateException(e); }
            invalidate();
        }

        private void atlas(String name) throws IOException {
            Bitmap sheet = bitmap(name + ".png");
            String plist;
            try (InputStream in = ctx.getAssets().open(name + ".plist")) { plist = text(in); }
            Matcher m = Pattern.compile("<key>([^<]+)\\.png</key>\\s*<dict>.*?<key>frame</key>\\s*<string>\\{\\{(\\d+),(\\d+)\\},\\{(\\d+),(\\d+)\\}\\}.*?<key>rotated</key>\\s*<(true|false)/>", Pattern.DOTALL).matcher(plist);
            Matrix ccw = new Matrix();
            ccw.setRotate(-90);
            while (m.find()) {
                boolean turned = m.group(6).equals("true");
                int w = Integer.parseInt(m.group(turned ? 5 : 4)), h = Integer.parseInt(m.group(turned ? 4 : 5));
                frames.put(m.group(1), Bitmap.createBitmap(sheet, Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)), w, h, turned ? ccw : null, false));
            }
            if (!frames.containsKey("tile_black")) throw new IOException("plist not understood");
        }

        private Bitmap bitmap(String n) throws IOException {
            File f = new File(overrideDir(), n);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inScaled = false;
            try (InputStream in = f.isFile() ? new FileInputStream(f) : ctx.getAssets().open(n)) { return BitmapFactory.decodeStream(in, null, o); }
        }

        private String text(InputStream in) throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int k; (k = in.read(buf)) > 0; ) b.write(buf, 0, k);
            return b.toString("UTF-8");
        }

        private void frame(Canvas c, String f, float l, float t, float r, float b) { box.set(l, t, r, b); c.drawBitmap(frames.get(f), null, box, p); }

        @Override protected void onDraw(Canvas c) {
            if (back == null) return;
            long now = System.nanoTime();
            if (phase == 3 && last != 0) {
                float dt = Math.min(0.05f, (now - last) / 1e9f);
                pos += dt * speed;
                speed += dt * 0.12f;
                maxTps = Math.max(maxTps, speed);
                if (flags.contains("autoplay") && next < pos - 1) hit();
                if (next < pos - 1.9f) { wrongLane = lane[next]; end(true); }
            }
            last = now;
            float w = getWidth(), h = getHeight(), cw = w / 4, ch = h / 4;
            box.set(0, 0, w, h);
            c.drawBitmap(back, null, box, p);
            for (int i = Math.max(0, (int) pos - 4); i < Math.min(ROWS, pos + 5); i++) {
                int n = length(i);
                if (n == 0) continue;
                float b = h - ch - (i - pos) * ch, t = b - n * ch, l = lane[i] * cw, age = hitAt[i] < 0 ? 0 : pos - hitAt[i];
                if (hitAt[i] < 0) {
                    if (n == 1) frame(c, i == 0 ? "tile_start" : "tile_black", l, t, l + cw, b);
                    else { frame(c, "long_tap2", l, t, l + cw, b); frame(c, "long_head", l, b - cw / 134 * 324, l + cw, b); }
                } else if (n == 1) frame(c, String.valueOf(1 + Math.min(3, (int) (age * 8))), l, t, l + cw, b);
                else if (age < 1.5f) {
                    frame(c, "long_tap2", l, t, l + cw, b);
                    float fill = b - ch * (1 + age);
                    frame(c, "long_tilelight", l, fill + ch * 0.8f, l + cw, b);
                    frame(c, "long_light", l, fill, l + cw, fill + cw / 134 * 218);
                } else {
                    frame(c, "long_finish", l, t, l + cw, b);
                    p.setColor(label);
                    p.setTextSize(cw * 0.45f);
                    c.drawText("+3", l + cw * 0.25f, t + ch, p);
                    p.setColor(Color.BLACK);
                }
            }
            p.setColor(line);
            float half = w * lineWidth / 2;
            for (int i = 1; i < 4; i++) c.drawRect(cw * i - half, 0, cw * i + half, h, p);
            p.setColor(Color.BLACK);
            if (wrongLane >= 0 && System.currentTimeMillis() / 120 % 2 == 0) frame(c, "tile_miss", wrongLane * cw, h - 2 * ch, wrongLane * cw + cw, h - ch);
            if (phase == 3 || wrongLane >= 0) postInvalidateOnAnimation();
        }

        private void hit() {
            hitAt[next] = pos;
            tiles++;
            score += length(next) == 3 ? 4 : 1;
            do next++; while (length(next) == 0);
            if (tiles == LAP * 3 && !flags.contains("endless")) end(false);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a != MotionEvent.ACTION_DOWN && a != MotionEvent.ACTION_POINTER_DOWN || phase != 2 && phase != 3) return true;
            int col = (int) (e.getX(e.getActionIndex()) / getWidth() * 4);
            if (col == lane[next]) {
                phase = 3;
                hit();
            } else { wrongLane = col; end(true); }
            invalidate();
            return true;
        }
    }
}
