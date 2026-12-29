package umod.engine;

import java.io.File;

/** The playing engine as the UI sees it. All work is done by a Backend, installed before Shell is created. */
public final class Engine {
    /** Always called on the main thread. */
    public interface Listener {
        void onReady();
        void onStarted(int mid);
        /** After a miss, with the flag "revive": the board stands still until revive() is called. r is the run so far. */
        void onMissed(Result r);
        void onFinished(Result r);
    }

    public static final class Result {
        public int mid, score, stars, crowns, tiles;
        public boolean failed;
        public float maxTps;
    }

    public static final class State {
        public static final int IDLE = 0, LOADING = 1, WAITING = 2, PLAYING = 3, PAUSED = 4, OVER = 5, MISSED = 6;
        /** One of the above; WAITING is for the first tap. */
        public int phase;
        public int score, tiles, stars, crowns;
        /** Tiles per second now; 0 when unknown. */
        public float tps;
        /** 0..1 through the current lap; -1 when unknown. */
        public float progress = -1;
    }

    /** Implemented by NativeBackend (libumod.so) and by the mock app. Called on the main thread, except applySkin. */
    public interface Backend {
        void setListener(Listener l);
        boolean ready();
        void play(int mid, File chart, float[] rows);
        void pause();
        void resume();
        void revive(boolean yes);
        void quit();
        void poll(State out);
        void applySkin();
        File overrideDir();
        void setFlag(String name, boolean on);
        void setSpeed(float times);
        void setTileSpeed(float times);
        void setLaneLines(int argb, float width);
        void setHoldLabel(int argb);
    }

    private static Backend backend;

    private Engine() {}

    public static void use(Backend b) { backend = b; }

    public static void setListener(Listener l) { backend.setListener(l); }
    public static boolean ready() { return backend.ready(); }
    public static void play(int mid) { backend.play(mid, null, null); }
    /** Plays an imported chart file (baseBeats 0.5, three parts) with these tile rows per second for every 4 rows; mid is only reported back. */
    public static void play(int mid, File chart, float[] rows) { backend.play(mid, chart, rows); }
    public static void pause() { backend.pause(); }
    public static void resume() { backend.resume(); }
    /** Answers onMissed: goes on from the missed tile once it is tapped, or ends the run. */
    public static void revive(boolean yes) { backend.revive(yes); }
    public static void quit() { backend.quit(); }
    public static void poll(State out) { backend.poll(out); }
    public static void applySkin() { backend.applySkin(); }
    public static File overrideDir() { return backend.overrideDir(); }
    public static void setFlag(String name, boolean on) { backend.setFlag(name, on); }
    /** Song speed, 1 = as charted. State.tps and Result.maxTps include it. */
    public static void setSpeed(float times) { backend.setSpeed(times); }
    /** 0.5 to 2, from the next play: taller tiles that pass faster, without a change to the song. */
    public static void setTileSpeed(float times) { backend.setTileSpeed(times); }
    /** Lines between the lanes, width as a fraction of the screen's width (0 = none). From the next play. */
    public static void setLaneLines(int argb, float width) { backend.setLaneLines(argb, width); }
    /** Colour of the "+N" shown on a finished hold tile; alpha 0 hides it. */
    public static void setHoldLabel(int argb) { backend.setHoldLabel(argb); }
}
