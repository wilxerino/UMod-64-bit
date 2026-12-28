package umod.app;

import com.cmplay.tile2.GameApp;
import com.cmplay.util.ab;
import java.lang.reflect.Field;
import org.cocos2dx.lib.Cocos2dxHelper;
import org.cocos2dx.lib.ICloudConfigGetter;

/**
 * Application of the shell. It performs the part of GameApp.onCreate the engine needs (preferences, native library)
 * and none of the rest: no Facebook, AppsFlyer, push, cloud config, report service or second process.
 */
public final class UmodApp extends GameApp {
    // Not calling super.onCreate() is the point: GameApp starts every SDK there, and Application.onCreate is empty.
    @android.annotation.SuppressLint("MissingSuperCall")
    @Override public void onCreate() {
        umod.song.MidiSites.guard();
        mContext = this;
        nBeginTime = System.currentTimeMillis();
        isQuickLoad = true; // AppActivity then never runs its SDK start-up (only initActive() would)
        ab.init(this, new Prefs(this, ab.getPreferencesName()));
        Cocos2dxHelper.setSharedPreferenceImpl(new Prefs(this, Cocos2dxHelper.getSharedPreferenceName()));
        Cocos2dxHelper.setCloudConfigGetter(new NoCloud());
        try {
            Field instance = GameApp.class.getDeclaredField("a");
            instance.setAccessible(true);
            instance.set(null, this);
            Field delegate = Class.forName("com.cmplay.util.NativeUtil").getDeclaredField("sDelegate");
            delegate.setAccessible(true);
            delegate.set(null, QuietDelegate.wrap(this, delegate.getType(), delegate.get(null)));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("not the game version this shell was built for", e);
        }
        doLoadNativeLibraries();
        if (!loadSo) throw new IllegalStateException("engine library could not be loaded");
    }

    private static final class NoCloud implements ICloudConfigGetter {
        @Override public String getData(int f, String s) { return ""; }
        @Override public String getStringValue(int f, String s, String k, String d) { return d; }
        @Override public int getIntValue(int f, String s, String k, int d) { return d; }
        @Override public long getLongValue(int f, String s, String k, long d) { return d; }
        @Override public boolean getBooleanValue(int f, String s, String k, boolean d) { return d; }
        @Override public double getDoubleValue(int f, String s, String k, double d) { return d; }
    }
}
