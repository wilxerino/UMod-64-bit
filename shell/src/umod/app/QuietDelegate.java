package umod.app;

import android.content.Context;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Answers what the C++ engine asks Java. Every static method of com.cmplay.util.NativeUtil forwards to one interface
 * (ads, sharing, login, payment, notifications, telemetry and a few plain device queries). This replaces its
 * implementation: the plain queries below work, everything else does nothing and returns 0, false or "".
 */
final class QuietDelegate implements InvocationHandler {
    /** Answered by the original implementation, which for these only reads local state. */
    private static final Set<String> ORIGINAL = new HashSet<>(Arrays.asList(
            "getPositionX", "getPositionY", "getAssetManager", "getFilesDir", "readFile", "getUUID", "getAndroidId",
            "getAndroidIdLast", "getUniquePsuedoID", "getChannel", "readPhoneCfgFromAsset", "getPhoneCfgVer",
            "getVirtualButton", "isHaveVirtualButton", "getScreenWidth", "getScreenHeight", "hasAccelerometerSensor",
            "getTimeZone", "getTotalPssUsed", "getCpuName", "isWiredHeadsetOn", "isSongUnlocked", "getSongUnlockFlag",
            "setSharedPreferenceBoolean", "setSharedPreferenceInt", "setSharedPreferenceLong", "getUserEnableMix",
            "setUserEnableMix", "getDecodeSimpleTime", "setDecodeSimpleTime", "getAppStartTime", "getAppInitEndTime",
            "getActiveResumeEndTime"));

    private final Context context;
    private final Object original;

    private QuietDelegate(Context context, Object original) { this.context = context; this.original = original; }

    static Object wrap(Context c, Class<?> type, Object original) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, new QuietDelegate(c, original));
    }

    @Override public Object invoke(Object proxy, Method m, Object[] a) {
        String name = m.getName();
        Object r = null;
        try {
            r = ORIGINAL.contains(name) ? m.invoke(original, a) : answer(name, a);
        } catch (Exception e) {
            Log.w("umod", "engine query " + name + " failed", e); // C++ does not check for Java exceptions
        }
        return r != null ? r : nothing(m.getReturnType());
    }

    private Object answer(String name, Object[] a) {
        switch (name) {
            case "isUIProcess": return true;
            case "getLanguageCode": return Locale.getDefault().getLanguage();
            case "getCountryCode": return Locale.getDefault().getCountry();
            case "getVersionCode": return "50101132"; // the engine's own version, whatever ours is
            case "getVersionName": return "3.1.0.1132";
            case "getpkName": return context.getPackageName();
            case "getOSVersion": return String.valueOf(Build.VERSION.SDK_INT);
            case "getSdkVer": return Build.VERSION.SDK_INT;
            case "getPhoneCfg": return phoneConfig();
            case "getSoundOutputSampleReate": return sampleRate();
            case "UrlEncode": return Uri.encode((String) a[0]);
            case "UrlDecode": return Uri.decode((String) a[0]);
            case "getChildChannel": return "0";
            case "getBrand": return Build.BRAND;
            case "getModel": case "getPhoneModel": return Build.MODEL;
            case "getManufacturer": return Build.MANUFACTURER;
            case "getDevice": return Build.DEVICE;
            case "getProduct": return Build.PRODUCT;
            case "getHardware": return Build.HARDWARE;
            case "getBoard": return Build.BOARD;
            case "getDisplay": return Build.DISPLAY;
            case "getID": return Build.ID;
            case "getCodeName": return Build.VERSION.CODENAME;
            case "getStringValue": case "getIntValue": case "getLongValue": case "getBooleanValue": case "getDoubleValue":
                return a[3]; // cloud config: always the caller's default
            default: return null;
        }
    }

    private Object phoneConfig() {
        try {
            Method m = original.getClass().getMethod("readPhoneCfgFromAsset");
            return m.invoke(original);
        } catch (ReflectiveOperationException e) {
            return "";
        }
    }

    private int sampleRate() {
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        String s = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
        return s == null ? 0 : Integer.parseInt(s);
    }

    private static Object nothing(Class<?> t) {
        if (t == String.class) return "";
        if (t == String[].class) return new String[0];
        if (t == boolean.class) return false;
        if (t == int.class) return 0;
        if (t == long.class) return 0L;
        if (t == double.class) return 0d;
        return null;
    }
}
