package com.liskovsoft.smartyoutubetv2.common.misc;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build.VERSION;
import android.provider.OpenableColumns;

import com.liskovsoft.sharedutils.helpers.DateHelper;
import com.liskovsoft.sharedutils.helpers.FileHelpers;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.settings.BackupSettingsPresenter;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager.OnError;
import com.liskovsoft.smartyoutubetv2.common.misc.MotherActivity.OnResult;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class BackupAndRestoreHelper implements OnResult {
    public static final String BACKUP_FOLDER_NAME = "SmartTubeBackup";
    private static final int REQ_PICK_FILES = 1001;
    private final Context mContext;
    private Runnable mOnSuccess;
    private final String[] mPreferredFileManagers = {
            "com.ghisler.android.TotalCommander",
            "com.lonelycatgames.Xplore",
            "com.alphainventor.filemanager",
            "pl.solidexplorer2"
    };

    public BackupAndRestoreHelper(Context context) {
        mContext = context;
    }

    public void exportAppMediaFolder() {
        File mediaDir = FileHelpers.getExternalMediaDirectory(mContext);
        File dataDir = new File(mediaDir, "data");
        if (!dataDir.exists() || FileHelpers.isEmpty(dataDir) || VERSION.SDK_INT < 29) return;

        String backupZipName = getSavedBackupZipName();

        MediaStoreFile file = new MediaStoreFile(mContext, backupZipName, BACKUP_FOLDER_NAME);
        if (!file.isWritable()) {
            backupZipName = createBackupZipNameWithTimestamp();
            getGeneralData().setBackupZipName(backupZipName);
            file = new MediaStoreFile(mContext, backupZipName, BACKUP_FOLDER_NAME);
        }

        if (!file.isWritable()) {
            deleteTimeStamp(); // User copied full old media directory (with the old timestamp)
            backupZipName = createBackupZipNameWithTimestamp();
            getGeneralData().setBackupZipName(backupZipName);
            file = new MediaStoreFile(mContext, backupZipName, BACKUP_FOLDER_NAME);
        }

        if (file.isWritable()) {
            final File zipFile = new File(mediaDir, backupZipName);
            ZipHelper2.zipDirectory(dataDir, zipFile);

            if (zipFile.exists()) {
                file.copyFrom(zipFile);
                // Delete temporary zip
                zipFile.delete();
            }
        }

        //Uri uri = FileProvider.getUriForFile(
        //        mContext,
        //        mContext.getPackageName() + ".update_provider",
        //        zipFile
        //);
        //
        //try {
        //    openFileManager(uri);
        //} catch (Exception e) {
        //    // Activity launch may fail if called from background (e.g. WorkManager)
        //    e.printStackTrace();
        //}
    }

    private void openFileManager(Uri uri) {
        Intent intent = new Intent(Intent.ACTION_SEND);
        //intent.setType("application/zip");
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        PackageManager pm = mContext.getPackageManager();

        for (String pkg : mPreferredFileManagers) {
            Intent targeted = new Intent(intent);
            targeted.setPackage(pkg);
            if (targeted.resolveActivity(pm) != null) {
                mContext.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                mContext.startActivity(targeted);
                return;
            }
        }

        mContext.startActivity(Intent.createChooser(intent, mContext.getString(R.string.app_backup)));
    }

    /**
     * NOTE: The file picker relies on apps that support the Storage Access Framework (SAF).
     * At the moment, no known third-party file manager properly supports selecting ZIP
     * archives through this API, so the backup file may not appear in the picker.
     */
    public void importAppMediaFolder(Runnable onSuccess) {
        if (VERSION.SDK_INT < 19 || onSuccess == null) {
            return;
        }

        mOnSuccess = onSuccess;

        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("*/*");
        //intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        //intent.addCategory(Intent.CATEGORY_OPENABLE);
        //intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
        //        "application/zip",
        //        "application/x-zip-compressed"
        //});

        ((MotherActivity) mContext).addOnResult(this);

        ((Activity) mContext).startActivityForResult(intent, REQ_PICK_FILES);
    }

    @Override
    public void onResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_PICK_FILES && resultCode == Activity.RESULT_OK) {
            if (data == null) return;

            Uri uri = data.getData();
            if (uri == null && data.getClipData() != null) {
                uri = data.getClipData().getItemAt(0).getUri();
            }

            unpackTempZip(uri, () -> mOnSuccess.run(), null);
        }
    }

    public void handleIncomingZip(Intent intent) {
        if (intent == null) {
            return;
        }

        Uri zipUri = null;

        if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            zipUri = intent.getData();
        } else if (Intent.ACTION_SEND.equals(intent.getAction())) {
            zipUri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        }

        unpackTempZip(
                zipUri,
                () -> BackupSettingsPresenter.instance(mContext).showLocalRestoreDialogApi30(),
                error -> MessageHelpers.showLongMessage(mContext, "Failed to restore backup: " + error.getMessage())
        );
    }

    public boolean isBackupZip(File zipFile) {
        if (zipFile == null || !zipFile.exists()) {
            return false;
        }

        List<String> entries = ZipHelper2.getEntryNames(zipFile);

        for (String entry : entries) {
            String name = ZipHelper2.normalizeEntryName(entry);

            if (name.isEmpty()) {
                continue;
            }

            if (name.startsWith("data/") || name.startsWith("Backup/")
                    || name.contains("/Backup/") || isPkgBackupEntry(name)
                    || name.startsWith("shared_prefs/") || name.startsWith("files/")
                    || isPrefsXml(name)) {
                return true;
            }
        }

        return false;
    }

    public void unpackTempZip(File tempZip) {
        unpackTempZip(tempZip, FileHelpers.getExternalMediaDirectory(mContext), true);
    }

    public void unpackTempZip(File tempZip, boolean deleteSource) {
        unpackTempZip(tempZip, FileHelpers.getExternalMediaDirectory(mContext), deleteSource);
    }

    public void unpackTempZip(File tempZip, File mediaDir, boolean deleteSource) {
        if (tempZip == null || !tempZip.exists()) {
            return;
        }

        // Target folder: <mediaDir>/data/<package>/Backup
        File dataDir = new File(mediaDir, "data");
        File packageDir = new File(dataDir, mContext.getPackageName());
        File packageBackupDir = new File(packageDir, "Backup");

        List<String> entries = ZipHelper2.getEntryNames(tempZip);
        String wrapperPrefix = findWrapperPrefix(entries);

        boolean hasDataRoot = false;
        boolean hasSharedPrefsRoot = false;
        boolean hasBackupRoot = false;
        boolean hasPkgBackupRoot = false;
        boolean hasRootXml = false;

        for (String entry : entries) {
            String name = ZipHelper2.normalizeEntryName(entry);

            if (wrapperPrefix != null && name.startsWith(wrapperPrefix)) {
                name = name.substring(wrapperPrefix.length());
            }

            if (name.isEmpty()) {
                continue;
            }

            if (name.startsWith("data/")) {
                hasDataRoot = true;
            } else if (name.startsWith("shared_prefs/") || name.startsWith("files/")) {
                hasSharedPrefsRoot = true;
            } else if (name.startsWith("Backup/")) {
                hasBackupRoot = true;
            } else if (isPkgBackupEntry(name)) {
                hasPkgBackupRoot = true;
            } else if (!name.contains("/") && name.endsWith(".xml")) {
                hasRootXml = true;
            }
        }

        File sourceZip = tempZip;
        File restoreTempZip = null;

        if (isInsideDir(tempZip, dataDir)) {
            restoreTempZip = new File(mediaDir, ".restore_temp.zip");
            FileHelpers.copy(tempZip, restoreTempZip);
            sourceZip = restoreTempZip;
        }

        // Remove old backup data for affected packages only
        Set<String> packageNames = getPackageNames(entries, wrapperPrefix);

        if (packageNames.isEmpty()) {
            if (hasDataRoot || hasPkgBackupRoot || hasBackupRoot || hasSharedPrefsRoot || hasRootXml) {
                packageNames.add(mContext.getPackageName());
            } else {
                if (dataDir.exists()) FileHelpers.delete(dataDir);
            }
        }

        for (String packageName : packageNames) {
            FileHelpers.delete(new File(dataDir, packageName));
        }

        if (hasDataRoot) {
            // Official local backup ZIP with data/ root (e.g. data/<pkg>/Backup/...)
            ZipHelper2.unzip(sourceZip, mediaDir, wrapperPrefix);
        } else if (hasPkgBackupRoot) {
            // ZIP contains <pkg>/Backup/...
            ZipHelper2.unzip(sourceZip, dataDir, wrapperPrefix);
        } else if (hasBackupRoot) {
            // ZIP contains Backup/... without package folder
            packageDir.mkdirs();
            ZipHelper2.unzip(sourceZip, packageDir, wrapperPrefix);
        } else if (hasSharedPrefsRoot) {
            // Google Drive backup ZIP layout: shared_prefs/ and files/ at ZIP root
            packageBackupDir.mkdirs();
            ZipHelper2.unzip(sourceZip, packageBackupDir, wrapperPrefix);
        } else if (hasRootXml) {
            // Old Google Drive backup format: XML files at ZIP root
            File sharedPrefsDir = new File(packageBackupDir, "shared_prefs");
            sharedPrefsDir.mkdirs();
            ZipHelper2.unzip(sourceZip, sharedPrefsDir, wrapperPrefix);
        } else if (ZipHelper2.hasRootDir(sourceZip, "data")) {
            // Unpack ZIP with data folder
            ZipHelper2.unzip(sourceZip, mediaDir, wrapperPrefix);
        } else {
            // Seems we've packed the contents of the data dir not data itself
            ZipHelper2.unzip(sourceZip, dataDir, wrapperPrefix);
        }

        if (restoreTempZip != null) {
            restoreTempZip.delete();
        }

        if (deleteSource) {
            // Delete the temporary ZIP
            tempZip.delete();
        }
    }

    private boolean isInsideDir(File file, File dir) {
        return file.getAbsolutePath().startsWith(dir.getAbsolutePath() + File.separator);
    }

    private boolean isPrefsXml(String name) {
        return !name.contains("/") && (name.endsWith("_preferences.xml")
                || name.endsWith(".preferences.xml") || name.endsWith("_prefs.xml")
                || name.endsWith("GlobalPreferences.xml"));
    }

    private Set<String> getPackageNames(List<String> entries, String wrapperPrefix) {
        Set<String> result = new HashSet<>();

        for (String entry : entries) {
            String name = ZipHelper2.normalizeEntryName(entry);

            if (wrapperPrefix != null && name.startsWith(wrapperPrefix)) {
                name = name.substring(wrapperPrefix.length());
            }

            if (name.startsWith("data/")) {
                String[] parts = name.split("/");
                if (parts.length >= 2 && !parts[1].isEmpty()) {
                    result.add(parts[1]);
                }
            } else if (isPkgBackupEntry(name)) {
                result.add(name.split("/")[0]);
            }
        }

        return result;
    }

    private boolean isPkgBackupEntry(String name) {
        String[] parts = name.split("/");
        return parts.length >= 3 && "Backup".equals(parts[1]);
    }

    private String findWrapperPrefix(List<String> entries) {
        String common = null;

        for (String entry : entries) {
            String name = ZipHelper2.normalizeEntryName(entry);

            if (name.isEmpty()) {
                continue;
            }

            int slash = name.indexOf('/');

            if (slash < 0) {
                return null;
            }

            String top = name.substring(0, slash + 1);

            if (common == null) {
                common = top;
            } else if (!common.equals(top)) {
                return null;
            }
        }

        if (common == null) {
            return null;
        }

        String topName = common.substring(0, common.length() - 1);

        if ("data".equals(topName) || "Backup".equals(topName)
                || "shared_prefs".equals(topName) || "files".equals(topName)) {
            return null;
        }

        // Check whether the folder wraps a known backup root
        for (String entry : entries) {
            String name = ZipHelper2.normalizeEntryName(entry);

            if (name.startsWith(common)) {
                String rest = name.substring(common.length());

                if (rest.startsWith("data/") || rest.startsWith("shared_prefs/")
                        || rest.startsWith("files/") || rest.startsWith("Backup/")
                        || (!rest.contains("/") && rest.endsWith(".xml"))) {
                    return common;
                }
            }
        }

        return null;
    }

    private void unpackTempZip(Uri zipUri, Runnable onSuccess, OnError onError) {
        if (zipUri == null) {
            MessageHelpers.showLongMessage(mContext, "No ZIP received");
            return;
        }

        // Cannot use async calls because the app usually isn't started yet.
        try {
            unpackTempZip(zipUri);
            if (onSuccess != null) {
                onSuccess.run();
            }
        } catch (Exception ex) {
            ex.printStackTrace();
            if (onError != null) {
                onError.onError(ex);
            }
        }
    }

    private void unpackTempZip(Uri zipUri) {
        if (zipUri == null) {
            return;
        }

        File mediaDir = FileHelpers.getExternalMediaDirectory(mContext);

        // Copy ZIP from URI to the temporary file
        String backupZipName = getSavedBackupZipName();
        File tempZip = new File(mediaDir, backupZipName);
        copyUriToFile(zipUri, tempZip);

        unpackTempZip(tempZip);
    }

    private void copyUriToDir(Uri uri, File targetDir) {
        try {
            String fileName = getFileName(uri);
            if (fileName == null) fileName = "imported_" + DateHelper.createTimestamp();

            File outFile = new File(targetDir, fileName);

            InputStream in = mContext.getContentResolver().openInputStream(uri);
            OutputStream out = new FileOutputStream(outFile);

            byte[] buffer = new byte[8192];
            int len;
            while ((len = in.read(buffer)) != -1) {
                out.write(buffer, 0, len);
            }

            in.close();
            out.close();

        } catch (Exception e) {
            e.printStackTrace();
            throw new IllegalStateException("Failed to copyUriToDir", e);
        }
    }

    private void copyUriToFile(Uri uri, File outFile) {
        try {
            InputStream in = mContext.getContentResolver().openInputStream(uri);
            OutputStream out = new FileOutputStream(outFile);

            byte[] buffer = new byte[8192];
            int len;
            while ((len = in.read(buffer)) != -1) {
                out.write(buffer, 0, len);
            }

            in.close();
            out.close();

        } catch (Exception e) {
            e.printStackTrace();
            throw new IllegalStateException("Failed to copyUriToFile", e);
        }
    }

    private String getFileName(Uri uri) {
        Cursor cursor = mContext.getContentResolver().query(uri, null, null, null, null);
        if (cursor != null) {
            int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
            cursor.moveToFirst();
            String name = cursor.getString(nameIndex);
            cursor.close();
            return name;
        }
        return null;
    }

    private GeneralData getGeneralData() {
        return GeneralData.instance(mContext);
    }
    
    private String createBackupZipNameWithTimestamp() {
        return mContext.getPackageName() + "_" + getTimeStamp() + ".zip";
    }

    private String getTimeStamp() {
        File timestampFile = getTimestampFile();
        if (timestampFile.exists()) {
            return FileHelpers.getFileContents(timestampFile);
        }

        String timestamp = DateHelper.createTimestamp();
        FileHelpers.stringToFile(timestamp, timestampFile);
        return timestamp;
    }

    private void deleteTimeStamp() {
        File timestampFile = getTimestampFile();
        if (timestampFile.exists()) {
            timestampFile.delete();
        }
    }

    private File getTimestampFile() {
        File mediaDir = FileHelpers.getExternalMediaDirectory(mContext);
        File timestampFile = new File(mediaDir, "timestamp.txt");
        return timestampFile;
    }

    private String getSavedBackupZipName() {
        String oldBackupZipName = getGeneralData().getBackupZipName();
        if (oldBackupZipName == null || !oldBackupZipName.endsWith(".zip")) {
            oldBackupZipName = createBackupZipNameWithTimestamp();
            getGeneralData().setBackupZipName(oldBackupZipName);
        }
        return oldBackupZipName;
    }
}
