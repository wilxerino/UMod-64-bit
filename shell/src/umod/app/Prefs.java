package umod.app;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The engine's key/value store on the same SharedPreferences files the original app uses, so progress is kept.
 * The original goes through a ContentProvider in a second process; that process no longer exists.
 */
final class Prefs implements com.cmplay.util.l {
    private final SharedPreferences p;

    Prefs(Context c, String name) { p = c.getSharedPreferences(name, Context.MODE_PRIVATE); }

    // A value stored with another type reads as the default, like the original (its IPC swallowed the exception).
    @Override public boolean getBooleanValue(String k, boolean d) { try { return p.getBoolean(k, d); } catch (ClassCastException e) { return d; } }
    @Override public float getFloatValue(String k, float d) { try { return p.getFloat(k, d); } catch (ClassCastException e) { return d; } }
    @Override public int getIntValue(String k, int d) { try { return p.getInt(k, d); } catch (ClassCastException e) { return d; } }
    @Override public long getLongValue(String k, long d) { try { return p.getLong(k, d); } catch (ClassCastException e) { return d; } }
    @Override public String getStringValue(String k, String d) { try { return p.getString(k, d); } catch (ClassCastException e) { return d; } }
    @Override public void setBooleanValue(String k, boolean v) { p.edit().putBoolean(k, v).apply(); }
    @Override public void setFloatValue(String k, float v) { p.edit().putFloat(k, v).apply(); }
    @Override public void setIntValue(String k, int v) { p.edit().putInt(k, v).apply(); }
    @Override public void setLongValue(String k, long v) { p.edit().putLong(k, v).apply(); }
    @Override public void setStringValue(String k, String v) { p.edit().putString(k, v).apply(); }
}
