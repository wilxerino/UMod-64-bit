package com.cmplay.util;

/** ISharedPreferences */
public interface l {
    boolean getBooleanValue(String key, boolean def);
    float getFloatValue(String key, float def);
    int getIntValue(String key, int def);
    long getLongValue(String key, long def);
    String getStringValue(String key, String def);
    void setBooleanValue(String key, boolean value);
    void setFloatValue(String key, float value);
    void setIntValue(String key, int value);
    void setLongValue(String key, long value);
    void setStringValue(String key, String value);
}
