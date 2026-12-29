package com.liskovsoft.smartyoutubetv2.common.prefs;

import android.annotation.SuppressLint;
import android.content.Context;
import android.util.Pair;

import androidx.annotation.NonNull;

import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.TreeSet;

public class BlockedChannelData {
    private static final String BLOCKED_CHANNEL_DATA = "blocked_channel_data";
    @SuppressLint("StaticFieldLeak")
    private static BlockedChannelData sInstance;
    private final AppPreferences mPrefs;
    private final TreeSet<Channel> mChannels =
            new TreeSet<>((channel1, channel2) -> {
                int result = Helpers.compareToIgnoreCase(channel1.channelName, channel2.channelName);
                // Keep same named channels with different ids
                return result != 0 ? result : String.valueOf(channel1.channelId).compareTo(String.valueOf(channel2.channelId));
            });
    private final Runnable mPersistStateInt = this::persistStateInt;
    private final List<BlockedChannelListener> mListeners = new ArrayList<>();

    private static class Channel {
        public String channelId;
        public String channelName;

        public Channel(String channelId, String channelName) {
            this.channelId = normalizeId(channelId);
            this.channelName = normalizeName(channelName);
        }

        public static Channel fromString(String specs) {
            String[] split = Helpers.splitObj(specs);

            if (split == null || split.length != 2) {
                return null;
            }

            return new Channel(Helpers.parseStr(split[0]), Helpers.parseStr(split[1]));
        }

        @NonNull
        @Override
        public String toString() {
            return Helpers.mergeObj(channelId, channelName);
        }
    }

    public interface BlockedChannelListener {
        void onChanged();
    }

    private BlockedChannelData(Context context) {
        mPrefs = AppPreferences.instance(context);
        restoreState();
    }

    public static BlockedChannelData instance(Context context) {
        if (sInstance == null) {
            sInstance = new BlockedChannelData(context.getApplicationContext());
        }

        return sInstance;
    }

    /**
     * Add a channel to the block list
     */
    public void addChannel(String channelId, String channelName) {
        Channel channel = new Channel(channelId, channelName);

        if (channel.channelId == null && channel.channelName == null) {
            return;
        }

        replaceChannel(channel);

        persistState();
        notifyListeners();
    }

    /**
     * Remove a channel from the list
     */
    public void removeChannel(String channelId, String channelName) {
        Channel channel = new Channel(channelId, channelName);

        if ((channel.channelId == null && channel.channelName == null) || mChannels.isEmpty()) {
            return;
        }

        removeMatchingChannels(channel);

        persistState();
        notifyListeners();
    }

    /**
     * Check if a channel is blocked
     */
    public boolean containsChannel(String channelId, String channelName) {
        String id = normalizeId(channelId);
        String name = normalizeName(channelName);

        if (id == null && name == null) {
            return false;
        }

        for (Channel item : mChannels) {
            if (matches(item, id, name)) {
                return true;
            }
        }

        return false;
    }

    /**
     * Ids decide when both sides have one. Otherwise, fall back to the name.
     */
    private static boolean matches(Channel item, String channelId, String channelName) {
        if (channelId != null && item.channelId != null) {
            return channelId.equals(item.channelId);
        }

        return channelName != null && item.channelName != null && channelName.equalsIgnoreCase(item.channelName);
    }

    /**
     * Strip view count / age suffix glued to the author name
     * (e.g. "Dave's Garage \u00A0 840K \u00A0 2mo ago"). Also cleans up entries stored that way.
     */
    private static String normalizeName(String name) {
        if (name == null) {
            return null;
        }

        for (String part : name.split("\u00A0|\u2022")) {
            String result = part.trim();
            if (!result.isEmpty()) {
                return result;
            }
        }

        return null;
    }

    private static String normalizeId(String id) {
        if (id == null) {
            return null;
        }

        String result = id.trim();
        return result.isEmpty() ? null : result;
    }

    private void removeMatchingChannels(Channel channel) {
        Iterator<Channel> iterator = mChannels.iterator();

        while (iterator.hasNext()) {
            if (matches(iterator.next(), channel.channelId, channel.channelName)) {
                iterator.remove();
            }
        }
    }

    private void replaceChannel(Channel channel) {
        removeMatchingChannels(channel);
        mChannels.add(channel);
    }

    /**
     * Get all blocked channels with their names
     *
     * @return List of channelId -> channel name
     */
    public List<Pair<String, String>> getChannelIdsWithNames() {
        List<Pair<String, String>> result = new ArrayList<>();

        for (Channel item : mChannels) {
            result.add(new Pair<>(item.channelId, item.channelName != null ? item.channelName : item.channelId));
        }

        return result;
    }

    /**
     * Get the count of blacklisted channels
     *
     * @return Number of blacklisted channels
     */
    public int getChannelCount() {
        return mChannels.size();
    }

    public boolean isEmpty() {
        return mChannels.isEmpty();
    }

    /**
     * Clear all blacklisted channels
     */
    public void clear() {
        mChannels.clear();
        persistState();
    }

    private synchronized void restoreState() {
        String data = mPrefs.getData(BLOCKED_CHANNEL_DATA);

        String[] split = Helpers.splitData(data);

        mChannels.clear();

        for (Channel channel : Helpers.parseList(split, 0, Channel::fromString)) {
            if (channel != null && (channel.channelId != null || channel.channelName != null)) {
                replaceChannel(channel);
            }
        }
        // null

        restoreOldData(split);
    }

    private void restoreOldData(String[] split) {
        Map<String, String> channelIdsWithNames = Helpers.parseMap(split, 1, Helpers::parseStr, Helpers::parseStr);

        if (!channelIdsWithNames.isEmpty()) {
            for (Entry<String, String> entry : channelIdsWithNames.entrySet()) {
                Channel channel = new Channel(entry.getKey(), entry.getValue());
                if ((channel.channelId != null || channel.channelName != null) &&
                        !containsChannel(channel.channelId, channel.channelName)) {
                    mChannels.add(channel);
                }
            }
        }
    }

    public void persistNow() {
        Utils.post(mPersistStateInt);
    }

    private void persistState() {
        Utils.postDelayed(mPersistStateInt, 10_000);
    }

    private void persistStateInt() {
        // Convert Set to List for persistence
        mPrefs.setData(BLOCKED_CHANNEL_DATA, Helpers.mergeData(
                mChannels, null));
    }

    public void addListener(BlockedChannelListener listener) {
        if (!mListeners.contains(listener)) {
            mListeners.add(listener);
        }
    }

    public void removeListener(BlockedChannelListener listener) {
        mListeners.remove(listener);
    }

    private void notifyListeners() {
        for (BlockedChannelListener listener : mListeners) {
            listener.onChanged();
        }
    }
}