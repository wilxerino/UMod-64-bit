package umod.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.view.View;

import java.util.Random;

/** Slanted tiles falling behind the menus, tinted by the accent, shifting slightly as the phone tilts. */
public final class Backdrop extends View implements Ui.Themed, SensorEventListener {
    private static final int N = 26;
    private final float[] x = new float[N], y = new float[N], size = new float[N], shade = new float[N];
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), base = new Paint();
    private final Path tile = new Path();
    private final SensorManager sensors;
    private boolean lively, listening;
    private long last;
    private float tiltX, tiltY, restX, restY;
    private boolean rested;

    public Backdrop(Context c) {
        super(c);
        sensors = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        Random r = new Random(4);
        for (int i = 0; i < N; i++) {
            size[i] = 0.05f + 0.17f * r.nextFloat() * r.nextFloat() + 0.02f * (i % 3);
            x[i] = r.nextFloat() * 1.1f - 0.1f;
            y[i] = r.nextFloat() * 1.4f - 0.2f;
            shade[i] = r.nextFloat();
        }
        theme();
    }

    public void lively(boolean on) {
        lively = on;
        last = 0;
        invalidate();
    }

    /** Tilt sensing runs only while the shell is visible and the setting is on. */
    public void sense(boolean on) {
        on &= Prefs.on(Prefs.PARALLAX) && Prefs.on(Prefs.MOTION);
        if (on == listening) return;
        listening = on;
        rested = false;
        Sensor s = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (on && s != null) sensors.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME);
        else sensors.unregisterListener(this);
        if (!on) { tiltX = tiltY = 0; invalidate(); }
    }

    @Override public void onSensorChanged(SensorEvent e) {
        if (!rested) { restX = e.values[0]; restY = e.values[1]; rested = true; }
        restX += (e.values[0] - restX) * 0.004f;
        restY += (e.values[1] - restY) * 0.004f;
        float nx = tiltX + (Math.max(-4, Math.min(4, e.values[0] - restX)) / 4 - tiltX) * 0.12f;
        float ny = tiltY + (Math.max(-4, Math.min(4, e.values[1] - restY)) / 4 - tiltY) * 0.12f;
        if (Math.abs(nx - tiltX) + Math.abs(ny - tiltY) < 0.002f) return;
        tiltX = nx;
        tiltY = ny;
        invalidate();
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        sense(false);
    }

    @Override public void onAccuracyChanged(Sensor s, int a) {}

    @Override public void theme() {
        Ui.slab(tile, 0, 0, 1 + 1.6f * Ui.slant, 1.6f, Ui.slant, 0.05f);
        base.setShader(getHeight() == 0 ? null : new LinearGradient(0, 0, 0, getHeight(), Ui.mix(Ui.bg, Ui.accent, 0.05f),
                Ui.mix(Ui.bg, 0xff000000, Ui.light ? 0.05f : 0.3f), Shader.TileMode.CLAMP));
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { theme(); }

    @Override protected void onDraw(Canvas c) {
        c.drawPaint(base);
        float w = getWidth(), h = getHeight();
        boolean move = lively && Prefs.on(Prefs.MOTION);
        long now = System.nanoTime();
        float dt = last == 0 ? 0 : Math.min(0.05f, (now - last) / 1e9f);
        last = now;
        for (int i = 0; i < N; i++) {
            float s = size[i];
            if (move) {
                y[i] += dt * (0.02f + s * 0.35f);
                if (y[i] > 1.05f) { y[i] = -0.05f - s; x[i] = (x[i] * 7.13f + 0.37f) % 1.1f - 0.1f; if (x[i] < -0.1f) x[i] += 1.1f; }
            }
            int tint = Ui.mix(Ui.bg, shade[i] > 0.75f ? Ui.accent : Ui.text, 1);
            p.setColor(Ui.alpha(tint, (0.025f + 0.05f * shade[i]) * (Ui.light ? 1.3f : 1)));
            c.save();
            c.translate(x[i] * w + tiltX * s * w * 0.5f, y[i] * h - tiltY * s * w * 0.5f);
            c.scale(s * w, s * w);
            c.drawPath(tile, p);
            c.restore();
        }
        if (move) postInvalidateOnAnimation();
    }
}
