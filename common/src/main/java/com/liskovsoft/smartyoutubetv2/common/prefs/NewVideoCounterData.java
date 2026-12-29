package com.liskovsoft.smartyoutubetv2.common.prefs;

import android.annotation.SuppressLint;
import android.content.Context;

import com.liskovsoft.sharedutils.helpers.Helpers;

import java.util.HashMap;
import java.util.Map;

public class NewVideoCounterData {
    private static final String NEW_VIDEO_COUNTER_DATA = "new_video_counter_data";
    @SuppressLint("StaticFieldLeak")
    private static NewVideoCounterData sInstance;
    private final AppPreferences mPrefs;
    // Map: sectionId -> last known video data (timestamp_videoId)
    private Map<Integer, String> mLastKnownVideoData = new HashMap<>();

    private NewVideoCounterData(Context context) {
        mPrefs = AppPreferences.instance(context);
        restoreState();
    }

    public static synchronized NewVideoCounterData instance(Context context) {
        if (sInstance == null) {
            sInstance = new NewVideoCounterData(context.getApplicationContext());
        }

        return sInstance;
    }

    public synchronized String getLastKnownVideoData(int sectionId) {
        return mLastKnownVideoData.get(sectionId);
    }

    public synchronized void setLastKnownVideoData(int sectionId, String videoData) {
        if (videoData != null) {
            mLastKnownVideoData.put(sectionId, videoData);
            persistState();
        }
    }

    public synchronized void removeChannel(int sectionId) {
        mLastKnownVideoData.remove(sectionId);
        persistState();
    }

    private void restoreState() {
        String data = mPrefs.getData(NEW_VIDEO_COUNTER_DATA);

        mLastKnownVideoData = Helpers.parseMap(data, Helpers::parseInt, val -> val);
    }

    private void persistState() {
        mPrefs.setData(NEW_VIDEO_COUNTER_DATA, Helpers.mergeMap(mLastKnownVideoData));
    }
}
