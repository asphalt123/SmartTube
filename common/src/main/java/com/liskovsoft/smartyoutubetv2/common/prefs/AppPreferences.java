package com.liskovsoft.smartyoutubetv2.common.prefs;

import android.annotation.SuppressLint;
import android.content.Context;

import com.liskovsoft.sharedutils.prefs.SharedPreferencesBase;

public class AppPreferences extends SharedPreferencesBase {
    @SuppressLint("StaticFieldLeak")
    private static AppPreferences sInstance;
    private static final String STATE_UPDATER_DATA = "state_updater_data";
    private static final String CHANNEL_GROUP_DATA = "channel_group_data";
    private static final String SIDEBAR_DATA = "sidebar_data";
    private static final String WEB_PROXY_URI = "web_proxy_uri";
    private static final String WEB_PROXY_ENABLED = "web_proxy_enabled";
    private String mBootResolution;

    private AppPreferences(Context context) {
        super(context);
    }

    public static AppPreferences instance(Context context) {
        if (sInstance == null) {
            sInstance = new AppPreferences(context);
        }

        return sInstance;
    }

    public String getData(String key) {
        return getString(key, null);
    }

    public void setData(String key, String data) {
        putString(key, data);
    }

    public String getBootResolution() {
        return mBootResolution;
    }

    public void setBootResolution(String resolution) {
        mBootResolution = resolution;
    }

    public String getStateUpdaterData() {
        return getData(STATE_UPDATER_DATA);
    }

    public void setStateUpdaterData(String data) {
        setData(STATE_UPDATER_DATA, data);
    }

    public String getChannelGroupData() {
        return getData(CHANNEL_GROUP_DATA);
    }

    public void setChannelGroupData(String data) {
        setData(CHANNEL_GROUP_DATA, data);
    }

    public String getSidebarData() {
        return getData(SIDEBAR_DATA);
    }

    public void setSidebarData(String data) {
        setData(SIDEBAR_DATA, data);
    }

    public String getWebProxyUri() {
        return getString(WEB_PROXY_URI, "");
    }

    public void setWebProxyUri(String uri) {
        putString(WEB_PROXY_URI, uri);
    }

    public boolean isWebProxyEnabled() {
        return getBoolean(WEB_PROXY_ENABLED, false);
    }

    public void setWebProxyEnabled(boolean enabled) {
        putBoolean(WEB_PROXY_ENABLED, enabled);
    }
}
