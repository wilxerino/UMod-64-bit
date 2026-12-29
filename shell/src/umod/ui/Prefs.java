package umod.ui;

import android.content.Context;
import android.content.SharedPreferences;

/** App settings. Every key here is read somewhere; see OptionsPanel for what each one does. */
public final class Prefs {
    public static final String VOLUME = "previewVolume", SCALE = "uiScale", PARALLAX = "parallax", MOTION = "animations",
            HUD = "hud", AWAKE = "keepScreenOn", FPS = "frameRate", SKIN = "skin", SORT = "sort", GROUP = "group",
            LAST = "lastSong", HAPTICS = "haptics", CONFIRM_QUIT = "confirmQuit", AUTO = "auto", ENDLESS = "endless", SPEED = "speed", LEVEL = "importLevel", REVIVE = "revive";

    private static SharedPreferences p;

    private Prefs() {}

    public static void init(Context c) { p = c.getSharedPreferences("umod", Context.MODE_PRIVATE); }

    public static boolean on(String key) { return p.getBoolean(key, !key.equals(CONFIRM_QUIT) && !key.equals(AUTO) && !key.equals(ENDLESS)); }
    public static float num(String key, float def) { return p.getFloat(key, def); }
    public static int whole(String key, int def) { return p.getInt(key, def); }
    public static String text(String key, String def) { return p.getString(key, def); }

    public static void set(String key, boolean v) { p.edit().putBoolean(key, v).apply(); }
    public static void set(String key, float v) { p.edit().putFloat(key, v).apply(); }
    public static void set(String key, int v) { p.edit().putInt(key, v).apply(); }
    public static void set(String key, String v) { p.edit().putString(key, v).apply(); }
}
