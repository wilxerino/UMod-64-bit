package umod.ui;

/** Critically damped spring: quick, interruptible, never overshoots a text-bearing element by much. */
public final class Spring {
    public float x, to;
    private float v;
    private final float w;
    private long last;

    /** @param w stiffness in rad/s; 26 settles in about 200 ms */
    public Spring(float w) { this.w = w; }

    public void snap(float value) { x = to = value; v = 0; }

    /** Advances to now and returns true while still moving. */
    public boolean step() {
        long now = System.nanoTime();
        float dt = Math.min(0.032f, (now - last) / 1e9f);
        last = now;
        if (!Prefs.on(Prefs.MOTION)) snap(to);
        if (x == to && v == 0) return false;
        float d = x - to, e = (float) Math.exp(-w * dt), k = v + w * d;
        x = to + (d + k * dt) * e;
        v = (v - w * k * dt) * e;
        if (Math.abs(x - to) < 0.001f && Math.abs(v) < 0.01f) snap(to);
        return true;
    }
}
