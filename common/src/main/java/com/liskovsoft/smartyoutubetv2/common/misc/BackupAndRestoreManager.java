package com.liskovsoft.smartyoutubetv2.common.misc;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build.VERSION;
import android.os.Environment;
import android.os.Handler;

import com.liskovsoft.sharedutils.helpers.AppInfoHelpers;
import com.liskovsoft.sharedutils.helpers.FileHelpers;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.helpers.PermissionHelpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;
import com.liskovsoft.smartyoutubetv2.common.prefs.HiddenPrefs;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import io.reactivex.disposables.Disposable;

public class BackupAndRestoreManager implements MotherActivity.OnPermissions {
    private static final String TAG = BackupAndRestoreManager.class.getSimpleName();
    private static final String BACKUP_DIR_NAME = "Backup";
    private final Context mContext;
    private static final String SHARED_PREFS_SUBDIR = "shared_prefs";
    private static final String FILES_SUBDIR = "files";
    private static final String ANONYMOUS_PROFILE_NAME = "anonymous";
    private static final String LAST_PROFILE_NAME = "last_profile_name";
    private static final String MULTI_PROFILES = "multi_profiles";
    private static final String[] PROFILE_PREF_KEYS = {
            "general_data", "main_ui_data2", "video_player_data", "video_player_tweaks_data", "blocked_channel_data"
    };
    private static final String[] ALWAYS_PROFILE_PREF_KEYS = {
            "state_updater_data", "channel_group_data", "sidebar_data"
    };
    private static final String[] PLAIN_PREF_KEYS = {
            "search_data", "content_block_data", "device_link_data", "new_video_counter_data",
            "NetworkData", "DeArrowData"
    };
    private static final String[] MEDIA_SERVICE_PREF_KEYS = {
            "channel_group_data", "notification_data", "playlist_group_data", "search_tag_data"
    };
    private final File mSharedPrefsDir;
    private final File mFilesDir;
    private final List<File> mBackupDirs;
    private final BackupAndRestoreHelper mHelper;
    private final boolean mForceApi30;
    private Runnable mPendingHandler;
    private Disposable mZipAction;

    public interface OnBackupNames {
        void onBackupNames(List<String> backupNames);
    }

    public BackupAndRestoreManager(Context context) {
        this(context, false);
    }

    public BackupAndRestoreManager(Context context, boolean forceApi30) {
        mContext = context;
        mForceApi30 = forceApi30;

        mHelper = new BackupAndRestoreHelper(context);

        mSharedPrefsDir = new File(mContext.getApplicationInfo().dataDir, SHARED_PREFS_SUBDIR);
        mFilesDir = FileHelpers.getFilesDir(context);

        mBackupDirs = new ArrayList<>();
    }

    private void initBackupDirs() {
        if (!mBackupDirs.isEmpty()) {
            return;
        }

        addBackupDirs(getExternalStorageDirectory());

        File mediaDir = FileHelpers.getExternalMediaDirectory(mContext);

        if (mediaDir != null && !mediaDir.equals(getExternalStorageDirectory())) {
            addBackupDirs(mediaDir);
        }
    }

    private void addBackupDirs(File externalDir) {
        // Main backup dir
        File mainBackupDir = createBackupDir(new File(externalDir, String.format("data/%s", mContext.getPackageName())));
        if (!mBackupDirs.contains(mainBackupDir)) {
            mBackupDirs.add(mainBackupDir);
        }

        File dataDir = new File(externalDir, "data");

        if (!dataDir.exists()) {
            dataDir.mkdirs();
        }

        File[] appDirs = dataDir.listFiles();

        if (appDirs == null) {
            return;
        }

        // Fallback dirs: in case multiple app flavors installed
        for (File appDir : appDirs) {
            File backupDir = createBackupDir(appDir);
            if (!mBackupDirs.contains(backupDir)) {
                mBackupDirs.add(backupDir);
            }
        }
    }

    private File createBackupDir(File appDir) {
        return new File(appDir, BACKUP_DIR_NAME);
    }

    private File getExternalStorageDirectory() {
        File result;

        if (hasAccessOnlyToAppFolders()) {
            result = FileHelpers.getExternalMediaDirectory(mContext);
        } else {
            result = Environment.getExternalStorageDirectory();
        }

        return result;
    }

    public void checkPermAndRestore() {
        List<String> backupNames = getBackupNames();

        if (!backupNames.isEmpty()) {
            checkPermAndRestore(backupNames.get(0));
        }
    }

    public void checkPermAndRestore(String backupName) {
        if (backupName == null) {
            return;
        }

        if (FileHelpers.isExternalStorageReadable()) {
            if (hasStoragePermissions(mContext)) {
                restoreData(backupName);
            } else {
                mPendingHandler = () -> restoreData(backupName);
                verifyStoragePermissionsAndReturn();
            }
        }
    }

    public void checkPermAndBackup() {
        if (FileHelpers.isExternalStorageWritable()) {
            if (hasStoragePermissions(mContext)) {
                backupData();
            } else {
                mPendingHandler = this::backupData;
                verifyStoragePermissionsAndReturn();
            }
        }
    }

    public void backupData() {
        Log.d(TAG, "App has been updated or installed. Doing data backup...");

        File currentBackup = getBackup();

        if (currentBackup == null || !hasStoragePermissions(mContext)) {
            Log.d(TAG, "Oops. Backup location not writable.");
            return;
        }

        //if (hasAccessOnlyToAppFolders()) {
        //    File mediaDir = FileHelpers.getExternalMediaDirectory(mContext);
        //    File dataDir = new File(mediaDir, "data");
        //    FileHelpers.delete(dataDir);
        //} else if (currentBackup.isDirectory()) { // plain sdcard storage
        //    // remove old backup <app_id>/Backup
        //    FileHelpers.delete(currentBackup);
        //}
        //
        //if (mSharedPrefsDir.isDirectory() && !FileHelpers.isEmpty(mSharedPrefsDir)) {
        //    File destination = new File(currentBackup, mSharedPrefsDir.getName());
        //    FileHelpers.copy(mSharedPrefsDir, destination, fileName -> Helpers.endsWithAny(fileName.toString(), Utils.BACKUP_PATTERNS), null);
        //
        //    // Don't store unique id
        //    FileHelpers.delete(new File(destination, HiddenPrefs.SHARED_PREFERENCES_NAME + ".xml"));
        //}
        //
        //if (mFilesDir.isDirectory() && !FileHelpers.isEmpty(mFilesDir)) {
        //    File destination = new File(currentBackup, mFilesDir.getName());
        //    FileHelpers.copy(mFilesDir, destination, null, fileName -> Helpers.endsWithAny(fileName.toString(), Utils.BACKUP_DIR_PATTERNS));
        //}

        backupToDir(currentBackup);

        if (hasAccessOnlyToAppFolders()) {
            mHelper.exportAppMediaFolder();
        } else {
            RxHelper.disposeActions(mZipAction);
            mZipAction = RxHelper.runAsync(this::saveDataToZip);
        }
    }

    public void backupToDir(File target) {
        if (target.isDirectory()) { // plain sdcard storage
            // remove old backup <app_id>/Backup
            FileHelpers.delete(target);
        }

        if (mSharedPrefsDir.isDirectory() && !FileHelpers.isEmpty(mSharedPrefsDir)) {
            File destination = new File(target, mSharedPrefsDir.getName());
            FileHelpers.copy(mSharedPrefsDir, destination, file -> Helpers.endsWithAny(file.getName(), Utils.BACKUP_PREFS), null);

            // Don't store unique id
            FileHelpers.delete(new File(destination, HiddenPrefs.SHARED_PREFERENCES_NAME + ".xml"));
        }

        if (mFilesDir.isDirectory() && !FileHelpers.isEmpty(mFilesDir)) {
            File destination = new File(target, mFilesDir.getName());
            FileHelpers.copy(mFilesDir, destination, null, dir -> Helpers.equalsAny(dir.getName(), Utils.BACKUP_DIRS));
        }
    }

    private void restoreData(String backupName) {
        Log.d(TAG, "App just updated. Restoring data...");

        File currentBackup = getBackupCheck(backupName);

        if (currentBackup == null) {
            Log.d(TAG, "Oops. Backup folder not found.");
            return;
        }

        File sharedPrefsBackupDir = new File(currentBackup, SHARED_PREFS_SUBDIR);
        File filesBackupDir = new File(currentBackup, FILES_SUBDIR);
        boolean hasFilesBackup = !FileHelpers.isEmpty(filesBackupDir);

        if (FileHelpers.isEmpty(sharedPrefsBackupDir) && FileHelpers.isEmpty(filesBackupDir)) {
            Log.d(TAG, "Oops. Backup folder is empty.");
            MessageHelpers.showLongMessage(mContext, "Oops. Backup folder is empty.");
            return;
        }

        if (mSharedPrefsDir.isDirectory() && !FileHelpers.isEmpty(sharedPrefsBackupDir)) {
            // remove old data
            FileHelpers.delete(mSharedPrefsDir);
        }

        if (!FileHelpers.isEmpty(sharedPrefsBackupDir)) {
            FileHelpers.copy(sharedPrefsBackupDir, mSharedPrefsDir);
        }

        if (!FileHelpers.isEmpty(filesBackupDir)) {
            FileHelpers.copy(filesBackupDir, mFilesDir);
        }

        fixFileNames(mSharedPrefsDir);
        normalizeRestoredPrefs(!hasFilesBackup);

        MessageHelpers.showMessage(mContext, R.string.msg_done);

        // NOTE: Don't restart the app, just kill. The reboot will broke the files.
        // To apply settings we need to kill the app
        new Handler(mContext.getMainLooper()).postDelayed(() -> Runtime.getRuntime().exit(0), 1_000);
    }

    /**
     * Fix file names from other app versions
     */
    private void fixFileNames(File dataDir) {
        Collection<File> files = FileHelpers.listFileTree(dataDir);

        String suffix = "_preferences.xml";
        String targetName = mContext.getPackageName() + suffix;

        for (File file : files) {
            if (file.getName().endsWith(suffix) && !file.getName().endsWith(targetName)) {
                FileHelpers.copy(file, new File(file.getParentFile(), targetName));
                FileHelpers.delete(file);
            }
        }
    }

    /**
     * Convert profile-prefixed official SmartTube data into the plain keys used by this build.
     */
    private void normalizeRestoredPrefs(boolean preferXml) {
        File prefsXml = findRestoredPrefsXml();
        Map<String, String> xmlPrefs = new HashMap<>();

        if (prefsXml != null) {
            readPrefsXml(prefsXml, xmlPrefs);
        }

        String profileName = xmlPrefs.get(LAST_PROFILE_NAME);

        if (profileName != null && profileName.isEmpty()) {
            profileName = null;
        }

        boolean multiProfiles = "true".equalsIgnoreCase(xmlPrefs.get(MULTI_PROFILES));

        normalizeAppPrefsDir(new File(mFilesDir, "app_prefs"), profileName, multiProfiles, xmlPrefs, preferXml);
        normalizeYtServicePrefs(new File(mFilesDir, "yt_service_prefs"), profileName);
    }

    private void normalizeAppPrefsDir(File appPrefsDir, String profileName, boolean multiProfiles, Map<String, String> xmlPrefs, boolean preferXml) {
        if (!appPrefsDir.exists()) {
            appPrefsDir.mkdirs();
        }

        File[] files = appPrefsDir.listFiles();
        Set<String> existingKeys = new HashSet<>();

        if (files != null) {
            for (File file : files) {
                if (file.isFile()) {
                    existingKeys.add(file.getName());
                }
            }
        }

        List<String> keys = new ArrayList<>();
        Collections.addAll(keys, PROFILE_PREF_KEYS);
        Collections.addAll(keys, ALWAYS_PROFILE_PREF_KEYS);
        Collections.addAll(keys, PLAIN_PREF_KEYS);

        for (String key : keys) {
            boolean alwaysProfile = Helpers.equalsAny(key, ALWAYS_PROFILE_PREF_KEYS);
            boolean preferProfile = multiProfiles || alwaysProfile;

            if (preferXml) {
                String xmlData = findXmlPrefValue(xmlPrefs, key, profileName, preferProfile);

                if (xmlData != null) {
                    FileHelpers.stringToFile(xmlData, new File(appPrefsDir, key));
                    existingKeys.add(key);
                    continue;
                }
            }

            File sourceFile = null;

            if (preferProfile) {
                sourceFile = findPrefixedFile(appPrefsDir, key, profileName, existingKeys);
            } else if (!existingKeys.contains(key)) {
                sourceFile = findPrefixedFile(appPrefsDir, key, profileName, existingKeys);
            }

            if (sourceFile != null) {
                String data = FileHelpers.getFileContents(sourceFile);

                if (data != null) {
                    FileHelpers.stringToFile(data, new File(appPrefsDir, key));
                    existingKeys.add(key);
                }
                continue;
            }

            if (existingKeys.contains(key)) {
                continue;
            }

            if (!preferXml) {
                String xmlData = findXmlPrefValue(xmlPrefs, key, profileName, preferProfile);

                if (xmlData != null) {
                    FileHelpers.stringToFile(xmlData, new File(appPrefsDir, key));
                    existingKeys.add(key);
                }
            }
        }
    }

    private String findXmlPrefValue(Map<String, String> xmlPrefs, String key, String profileName, boolean preferProfile) {
        if (preferProfile) {
            String value = findPrefixedXmlValue(xmlPrefs, key, profileName);
            return value != null ? value : xmlPrefs.get(key);
        } else {
            String value = xmlPrefs.get(key);
            return value != null ? value : findPrefixedXmlValue(xmlPrefs, key, profileName);
        }
    }

    private File findPrefixedFile(File appPrefsDir, String key, String profileName, Set<String> existingKeys) {
        String suffix = "_" + key;

        if (profileName != null) {
            String name = profileName + suffix;
            if (existingKeys.contains(name)) {
                return new File(appPrefsDir, name);
            }
        }

        String anonymousName = ANONYMOUS_PROFILE_NAME + suffix;
        if (existingKeys.contains(anonymousName)) {
            return new File(appPrefsDir, anonymousName);
        }

        for (String name : existingKeys) {
            if (name.endsWith(suffix)) {
                return new File(appPrefsDir, name);
            }
        }

        return null;
    }

    private String findPrefixedXmlValue(Map<String, String> xmlPrefs, String key, String profileName) {
        if (profileName != null) {
            String value = xmlPrefs.get(profileName + "_" + key);
            if (value != null) {
                return value;
            }
        }

        String anonymousValue = xmlPrefs.get(ANONYMOUS_PROFILE_NAME + "_" + key);
        if (anonymousValue != null) {
            return anonymousValue;
        }

        String suffix = "_" + key;

        for (Map.Entry<String, String> entry : xmlPrefs.entrySet()) {
            if (entry.getKey().endsWith(suffix)) {
                return entry.getValue();
            }
        }

        return null;
    }

    private void normalizeYtServicePrefs(File dir, String profileName) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }

        for (String key : MEDIA_SERVICE_PREF_KEYS) {
            String suffix = "_" + key;
            File anonymousFile = new File(dir, ANONYMOUS_PROFILE_NAME + suffix);
            File sourceFile = null;

            if (profileName != null) {
                File namedFile = new File(dir, profileName + suffix);
                if (namedFile.isFile()) {
                    sourceFile = namedFile;
                }
            }

            if (sourceFile == null && anonymousFile.isFile()) {
                sourceFile = anonymousFile;
            }

            if (sourceFile == null) {
                File[] files = dir.listFiles();

                if (files != null) {
                    for (File file : files) {
                        if (file.isFile() && file.getName().endsWith(suffix)) {
                            sourceFile = file;
                            break;
                        }
                    }
                }
            }

            if (sourceFile != null && !sourceFile.equals(anonymousFile)) {
                FileHelpers.copy(sourceFile, anonymousFile);
            }
        }
    }

    private File findRestoredPrefsXml() {
        File target = new File(mSharedPrefsDir, mContext.getPackageName() + "_preferences.xml");

        if (target.isFile()) {
            return target;
        }

        Collection<File> files = FileHelpers.listFileTree(mSharedPrefsDir);

        for (File file : files) {
            if (file.getName().endsWith("_preferences.xml")) {
                return file;
            }
        }

        return null;
    }

    private void readPrefsXml(File xmlFile, Map<String, String> result) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document document = builder.parse(xmlFile);

            NodeList strings = document.getElementsByTagName("string");
            for (int i = 0; i < strings.getLength(); i++) {
                Node node = strings.item(i);

                if (node instanceof Element) {
                    Element element = (Element) node;
                    String name = element.getAttribute("name");

                    if (name != null && !name.isEmpty()) {
                        result.put(name, element.getTextContent());
                    }
                }
            }

            NodeList booleans = document.getElementsByTagName("boolean");
            for (int i = 0; i < booleans.getLength(); i++) {
                Node node = booleans.item(i);

                if (node instanceof Element) {
                    Element element = (Element) node;
                    String name = element.getAttribute("name");

                    if (name != null && !name.isEmpty()) {
                        result.put(name, element.getAttribute("value"));
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void verifyStoragePermissionsAndReturn() {
        if (mContext instanceof MotherActivity) {
            ((MotherActivity) mContext).addOnPermissions(this);

            PermissionHelpers.verifyStoragePermissions(mContext);
        }
    }

    private File getBackup() {
        File currentBackup = null;

        for (File backupDir : getBackupDirs()) {
            currentBackup = backupDir;
            break;
        }

        return currentBackup;
    }

    private File getBackupCheck(String backupName) {
        File currentBackup = null;

        for (File backupDir : getBackupDirs()) {
            File parentFile = backupDir.getParentFile(); // backupDir: /data/<app_id>/Backup

            if (parentFile == null) {
                continue;
            }

            if (backupDir.exists() && Helpers.equals(parentFile.getName(), backupName)) {
                currentBackup = backupDir;
                break;
            }
        }

        return currentBackup;
    }

    private File getBackupCheck() {
        for (File backupDir : getBackupDirs()) {
            if (backupDir.exists()) {
                return backupDir.getParentFile();
            }
        }

        return null;
    }

    @Override
    public void onPermissions(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == PermissionHelpers.REQUEST_EXTERNAL_STORAGE) {
            if (grantResults.length >= 1 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Log.d(TAG, "REQUEST_EXTERNAL_STORAGE permission has been granted");

                if (mPendingHandler != null) {
                    mPendingHandler.run();
                    mPendingHandler = null;
                }
            }
        }
    }

    public String getBackupRootPath() {
        // NOTE: Android 11+ only backup through the file manager (no shared dir)
        if (hasAccessOnlyToAppFolders() && VERSION.SDK_INT > 29) {
            String backupZipName = GeneralData.instance(mContext).getBackupZipName();
            backupZipName = backupZipName != null ? "/" + backupZipName : "";
            return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS).getAbsolutePath()
                    + "/" + BackupAndRestoreHelper.BACKUP_FOLDER_NAME + backupZipName;
        }

        return getRestoreRootPath();
    }

    public String getRestoreRootPath() {
        // NOTE: Android 11+ only restore through the file manager (no shared dir)
        if (hasAccessOnlyToAppFolders()) {
            return getExternalStorageDirectory().toString();
        }

        return String.format("%s/data", getExternalStorageDirectory());
    }

    public void getBackupNames(OnBackupNames callback) {
        if (FileHelpers.isExternalStorageReadable()) {
            if (hasStoragePermissions(mContext)) {
                unpackBackupZips();
                callback.onBackupNames(getBackupNames());
            } else {
                mPendingHandler = () -> getBackupNames(callback);
                verifyStoragePermissionsAndReturn();
            }
        }
    }

    private List<String> getBackupNames() {
        List<String> names = new ArrayList<>();

        for (File backupDir : getBackupDirs()) {
            File parentFile = backupDir.getParentFile();

            if (parentFile == null) {
                continue;
            }

            if (backupDir.exists() && !names.contains(parentFile.getName())) {
                names.add(parentFile.getName());
            }
        }

        return names;
    }

    private List<File> getBackupDirs() {
        initBackupDirs();

        return mBackupDirs;
    }

    private boolean hasStoragePermissions(Context context) {
        return hasAccessOnlyToAppFolders() || PermissionHelpers.hasStoragePermissions(context);
    }

    public boolean hasBackup() {
        return getBackupCheck() != null;
    }

    // Android 11+: only backup through the file manager (no shared dir)
    private boolean hasAccessOnlyToAppFolders() {
        //return AppInfoHelpers.getRealSdkVersion(mContext) > 29 || mForceApi30;
        return mForceApi30;
    }

    private void saveDataToZip() {
        File mediaDir = getExternalStorageDirectory();
        File dataDir = new File(mediaDir, "data");
        if (dataDir.exists()) {
            File zipFile = new File(mediaDir,  "SmartTubeBackup.zip");
            ZipHelper2.zipDirectory(dataDir, zipFile);
        }
    }

    private void saveDataToZip(File currentBackup) { // /data/<app_id>/Backup
        if (!FileHelpers.isEmpty(currentBackup)) {
            File source = currentBackup.getParentFile();
            if (source != null) {
                File zipFile = new File(source.getParentFile(), source.getName() + ".zip");
                ZipHelper2.zipDirectory(source, zipFile);
            }
        }
    }

    private void unpackBackupZips() {
        File mediaDir = FileHelpers.getExternalMediaDirectory(mContext);
        File marker = new File(mediaDir, ".unzipped_backups");
        Set<String> processed = new HashSet<>();
        String markerData = FileHelpers.getFileContents(marker);

        if (markerData != null) {
            for (String line : markerData.split("\n")) {
                if (!line.isEmpty()) {
                    processed.add(line);
                }
            }
        }

        File latestZip = null;
        Set<String> newIds = new HashSet<>();

        for (File dir : getZipScanDirs()) {
            File[] files = dir.listFiles();

            if (files == null) {
                continue;
            }

            for (File file : files) {
                if (!file.isFile() || !file.getName().toLowerCase(Locale.US).endsWith(".zip")) {
                    continue;
                }

                String id = file.getAbsolutePath() + "|" + file.length() + "|" + file.lastModified();

                if (processed.contains(id) || newIds.contains(id)) {
                    continue;
                }

                if (!mHelper.isBackupZip(file)) {
                    continue;
                }

                newIds.add(id);

                if (latestZip == null || file.lastModified() > latestZip.lastModified()) {
                    latestZip = file;
                }
            }
        }

        if (!newIds.isEmpty()) {
            if (latestZip != null) {
                mHelper.unpackTempZip(latestZip, getExternalStorageDirectory(), false);
            }

            processed.addAll(newIds);

            StringBuilder builder = new StringBuilder();
            for (String line : processed) {
                builder.append(line).append('\n');
            }
            FileHelpers.stringToFile(builder.toString(), marker);
        }
    }

    private List<File> getZipScanDirs() {
        List<File> dirs = new ArrayList<>();

        if (mForceApi30) {
            addDir(dirs, getRestoreRootPath());
            addDir(dirs, FileHelpers.getExternalMediaDirectory(mContext));
            return dirs;
        }

        File externalDir = Environment.getExternalStorageDirectory();

        addDir(dirs, getRestoreRootPath());
        addDir(dirs, FileHelpers.getExternalMediaDirectory(mContext));
        addDir(dirs, new File(externalDir, "Download"));
        addDir(dirs, new File(externalDir, "Downloads"));
        if (VERSION.SDK_INT >= 19) {
            addDir(dirs, new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), BackupAndRestoreHelper.BACKUP_FOLDER_NAME));
        }
        addDir(dirs, new File(externalDir, "data"));
        addDir(dirs, externalDir);

        return dirs;
    }

    private void addDir(List<File> dirs, String path) {
        if (path != null) {
            addDir(dirs, new File(path));
        }
    }

    private void addDir(List<File> dirs, File dir) {
        if (dir != null && dir.isDirectory() && !dirs.contains(dir)) {
            dirs.add(dir);
        }
    }
}
