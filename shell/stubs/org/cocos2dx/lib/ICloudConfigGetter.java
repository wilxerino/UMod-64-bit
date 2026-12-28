package org.cocos2dx.lib;

public interface ICloudConfigGetter {
    String getData(int function, String section);
    String getStringValue(int function, String section, String key, String def);
    int getIntValue(int function, String section, String key, int def);
    long getLongValue(int function, String section, String key, long def);
    boolean getBooleanValue(int function, String section, String key, boolean def);
    double getDoubleValue(int function, String section, String key, double def);
}
