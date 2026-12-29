package umod.engine;

import android.opengl.GLSurfaceView;
import android.view.Choreographer;
import java.io.File;

/** Drives the real engine through libumod.so. Commands run on the engine's GL thread; state is polled every frame. */
public final class NativeBackend implements Engine.Backend, Choreographer.FrameCallback {
    private static final int BOOTING = -1, IDLE = 0, LOADING = 1, WAITING = 2, PAUSED = 4, OVER = 5, MISSED = 6;
    /** Tile rows per second of the song whose chart file imports stand in for (see umod.cpp). */
    private static final float HOST_ROWS = 8;

    private final GLSurfaceView view;
    private final File overrides;
    private final int[] ints = new int[6];
    private final float[] floats = new float[3];
    private Engine.Listener listener;
    private boolean ready, asleep, missed;
    private int pending;                // plays still queued: the polled phase is stale
    private int startedSerial, finishedSerial;

    /** Call once, before the GL thread starts (from Activity.onCreate). */
    public NativeBackend(GLSurfaceView view, File filesDir) {
        this.view = view;
        overrides = new File(filesDir, "umod/active");
        System.loadLibrary("umod");
        if (!nInstall(overrides.getPath())) throw new IllegalStateException("this engine build is not supported");
        Choreographer.getInstance().postFrameCallback(this);
    }

    @Override public void setListener(Engine.Listener l) { listener = l; if (ready && l != null) l.onReady(); }
    @Override public boolean ready() { return ready; }

    @Override public void play(final int mid, final File chart, float[] rows) {
        final float[] tempo = rows == null ? null : rows.clone();
        if (tempo != null) for (int i = 0; i < tempo.length; i++) tempo[i] /= HOST_ROWS;
        pending++;
        view.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        run(new Runnable() {
            @Override public void run() {
                final boolean ok = nPlay(mid, chart == null ? null : chart.getPath(), tempo);
                view.post(new Runnable() {
                    @Override public void run() {
                        pending--;
                        if (ok || pending > 0 || listener == null) return; // a newer play has taken over
                        Engine.Result none = new Engine.Result();
                        none.mid = mid;
                        none.failed = true;
                        listener.onFinished(none);
                    }
                });
            }
        });
    }

    @Override public void pause() { run(new Runnable() { @Override public void run() { nPause(true); } }); }
    @Override public void resume() { run(new Runnable() { @Override public void run() { nPause(false); } }); }
    @Override public void revive(final boolean yes) { run(new Runnable() { @Override public void run() { nRevive(yes); } }); }
    @Override public void quit() { run(new Runnable() { @Override public void run() { nQuit(); } }); }
    @Override public void applySkin() { run(new Runnable() { @Override public void run() { nReload(); } }); }

    @Override public void setFlag(final String name, final boolean on) {
        run(new Runnable() { @Override public void run() { nFlag(name, on); } });
    }

    @Override public void setTileSpeed(final float times) { run(new Runnable() { @Override public void run() { nTileSpeed(times); } }); }
    @Override public void setSpeed(final float times) {
        run(new Runnable() { @Override public void run() { nSpeed(times); } });
    }

    @Override public void setLaneLines(final int argb, final float width) {
        run(new Runnable() { @Override public void run() { nLaneLines(argb, width); } });
    }

    @Override public void setHoldLabel(final int argb) {
        run(new Runnable() { @Override public void run() { nHoldLabel(argb); } });
    }

    @Override public File overrideDir() { return overrides; }

    @Override public void poll(Engine.State s) {
        s.phase = pending > 0 ? LOADING : Math.max(IDLE, ints[0]);
        s.score = ints[3];
        s.tiles = ints[4];
        s.stars = Math.min(3, ints[5]);
        s.crowns = Math.max(0, ints[5] - 3);
        s.tps = floats[0];
        s.progress = floats[2];
    }

    private void run(Runnable r) { view.queueEvent(r); }

    /** Call from onPause (before super) and onResume (after super). Rendering in the background would drain the battery. */
    public void foreground(boolean on) {
        if (asleep != on) return;
        asleep = !on;
        Choreographer.getInstance().removeFrameCallback(this);
        if (!on) return;
        Choreographer.getInstance().postFrameCallback(this);
        run(new Runnable() { @Override public void run() { nForeground(); } });
    }

    @Override public void doFrame(long now) {
        if (asleep) return;
        Choreographer.getInstance().postFrameCallback(this);
        nPoll(ints, floats);
        if (pending > 0) return;
        int phase = ints[0], serial = ints[2];
        if (!ready && phase != BOOTING) {
            ready = true;
            if (listener != null) listener.onReady();
        }
        // An idle engine draws nothing new: let it sleep behind the menus.
        int mode = phase == IDLE || phase == PAUSED || phase == OVER || phase == MISSED ? GLSurfaceView.RENDERMODE_WHEN_DIRTY : GLSurfaceView.RENDERMODE_CONTINUOUSLY;
        if (view.getRenderMode() != mode) view.setRenderMode(mode);
        if (phase >= WAITING && phase < OVER && startedSerial != serial) {
            startedSerial = serial;
            if (listener != null) listener.onStarted(ints[1]);
        }
        if (phase == MISSED && !missed && listener != null) listener.onMissed(result());
        missed = phase == MISSED;
        if (phase == OVER && finishedSerial != serial) {
            finishedSerial = serial;
            if (listener != null) listener.onFinished(result());
        }
    }

    private Engine.Result result() {
        Engine.Result r = new Engine.Result();
        r.mid = ints[1];
        r.score = ints[3];
        r.tiles = ints[4];
        r.stars = Math.min(3, ints[5]);
        r.crowns = Math.max(0, ints[5] - 3);
        r.failed = ints[5] == 0;
        r.maxTps = floats[1];
        return r;
    }

    private static native boolean nInstall(String overrideDir);
    private static native boolean nPlay(int mid, String chart, float[] tempo);
    private static native void nPause(boolean on);
    private static native void nRevive(boolean yes);
    private static native void nQuit();
    private static native void nForeground();
    private static native void nReload();
    private static native void nFlag(String name, boolean on);
    private static native void nSpeed(float times);
    private static native void nTileSpeed(float times);
    private static native void nLaneLines(int argb, float width);
    private static native void nHoldLabel(int argb);
    private static native void nPoll(int[] ints, float[] floats);
}
