package com.twoparty.pdfreader;

import android.accounts.Account;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.Log;

import androidx.annotation.Nullable;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInClient;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.common.api.Scope;
import com.twoparty.pdfreader.sync.SyncManifest;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Google Sign-In and Google Drive backup/restore for the TwoPartyPDF library.
 *
 * Sign-in only establishes which Google account is used. The OAuth2 access token that
 * Drive actually accepts is minted separately through the Identity AuthorizationClient
 * for the drive.file scope; an ID token is never used as a bearer token.
 *
 * The library index is stored in "twopartypdf_library_backup.json"; each PDF is uploaded as a
 * separate Drive file and its Drive ID is recorded in that index. Later backups update those
 * files in place. Only files this app created are visible, because of the drive.file scope.
 */
public class DriveSyncHelper {

    private static final String TAG = "DriveSyncHelper";

    private static final String SCOPE_DRIVE_FILE = "https://www.googleapis.com/auth/drive.file";
    private static final String BACKUP_NAME = "twopartypdf_library_backup.json";

    private static final String DRIVE_API_BASE = "https://www.googleapis.com/drive/v3";
    private static final String DRIVE_UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3";

    private static final int ACTION_NONE = 0;
    private static final int ACTION_BACKUP = 1;
    private static final int ACTION_RESTORE = 2;
    private static final int ACTION_SYNC = 3;
    private static final String SYNC_FILE_PREFIX = "twopartypdf_sync_";
    private static final String LEGACY_SYNC_FILE = "twopartypdf_library_backup.json";

    private final Context context;
    private final GoogleSignInClient signInClient;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean syncRunning = new AtomicBoolean(false);
    private final AtomicBoolean syncRequested = new AtomicBoolean(false);
    private final AtomicBoolean syncAgain = new AtomicBoolean(false);

    private OnSyncListener listener;
    private int pendingAction = ACTION_NONE;

    private static final class RemoteSyncFile {
        final String id;
        final String name;

        RemoteSyncFile(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    public interface OnSyncListener {
        void onSignedIn(String accountName);
        void onSignedOut();
        void onBackupStarted();
        void onBackupDone();
        void onBackupFailed(String error);
        void onRestoreStarted();
        void onRestoreDone();
        void onRestoreFailed(String error);
        void onSyncStarted();
        void onSyncDone();
        void onSyncFailed(String error);

        /** Drive needs the user's consent; launch this intent and report the result back. */
        void onConsentRequired(PendingIntent consentIntent);
    }

    public DriveSyncHelper(Activity activity) {
        this.context = activity.getApplicationContext();
        GoogleSignInOptions gso = new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestEmail()
                .build();
        this.signInClient = GoogleSignIn.getClient(activity, gso);
    }

    public void setListener(OnSyncListener listener) {
        this.listener = listener;
    }

    public boolean isSignedIn() {
        return GoogleSignIn.getLastSignedInAccount(context) != null;
    }

    @Nullable
    public String getAccountName() {
        GoogleSignInAccount acct = GoogleSignIn.getLastSignedInAccount(context);
        if (acct == null) {
            return null;
        }
        Account account = acct.getAccount();
        if (account != null && account.name != null) {
            return account.name;
        }
        return acct.getEmail();
    }

    public Intent getSignInIntent() {
        return signInClient.getSignInIntent();
    }

    public void signOut() {
        pendingAction = ACTION_NONE;
        syncRequested.set(false);
        syncAgain.set(false);
        signInClient.signOut().addOnCompleteListener(task -> {
            if (listener != null) {
                mainHandler.post(listener::onSignedOut);
            }
        });
    }

    /* ------------------------------------------------------------------ */
    /*  Backup / restore entry points                                     */
    /* ------------------------------------------------------------------ */

    public void backupToDrive() {
        if (!requireSignIn(ACTION_BACKUP)) {
            return;
        }
        pendingAction = ACTION_BACKUP;
        requestDriveAccess();
    }

    public void restoreFromDrive() {
        if (!requireSignIn(ACTION_RESTORE)) {
            return;
        }
        pendingAction = ACTION_RESTORE;
        requestDriveAccess();
    }

    public void syncNow() {
        if (!requireSignIn(ACTION_SYNC)) {
            return;
        }
        if (!syncRequested.compareAndSet(false, true)) {
            syncAgain.set(true);
            return;
        }
        pendingAction = ACTION_SYNC;
        requestDriveAccess();
    }

    private boolean requireSignIn(int action) {
        if (isSignedIn()) {
            return true;
        }
        String message = context.getString(R.string.drive_signed_out);
        if (listener != null) {
            mainHandler.post(() -> {
                if (action == ACTION_BACKUP) {
                    listener.onBackupFailed(message);
                } else if (action == ACTION_SYNC) {
                    listener.onSyncFailed(message);
                } else {
                    listener.onRestoreFailed(message);
                }
            });
        }
        return false;
    }

    /* ------------------------------------------------------------------ */
    /*  OAuth2 access token via the Identity AuthorizationClient          */
    /* ------------------------------------------------------------------ */

    private void requestDriveAccess() {
        GoogleSignInAccount acct = GoogleSignIn.getLastSignedInAccount(context);
        if (acct == null) {
            pendingAction = ACTION_NONE;
            syncRequested.set(false);
            return;
        }
        AuthorizationRequest.Builder builder = AuthorizationRequest.builder()
                .setRequestedScopes(Collections.singletonList(new Scope(SCOPE_DRIVE_FILE)));
        if (acct.getAccount() != null) {
            builder.setAccount(acct.getAccount());
        }
        AuthorizationRequest request = builder.build();

        Identity.getAuthorizationClient(context).authorize(request).addOnCompleteListener(task -> {
            if (!task.isSuccessful()) {
                Exception e = task.getException();
                Log.e(TAG, "Drive authorization failed", e);
                failPending(e == null ? "Authorization failed" : String.valueOf(e.getMessage()));
                return;
            }
            AuthorizationResult result = task.getResult();
            if (result == null) {
                failPending("Authorization returned no result");
                return;
            }
            if (result.hasResolution() && result.getPendingIntent() != null) {
                if (listener != null) {
                    listener.onConsentRequired(result.getPendingIntent());
                } else {
                    failPending("Drive permission required");
                }
                return;
            }
            String token = result.getAccessToken();
            if (token == null || token.isEmpty()) {
                failPending(context.getString(R.string.drive_no_token));
                return;
            }
            runPendingAction(token);
        });
    }

    /** Called by the activity after the consent intent launched by onConsentRequired returns. */
    public void onConsentResult(int resultCode, @Nullable Intent data) {
        if (resultCode != Activity.RESULT_OK) {
            failPending(context.getString(R.string.drive_consent_cancelled));
            return;
        }
        try {
            AuthorizationResult result = Identity.getAuthorizationClient(context)
                    .getAuthorizationResultFromIntent(data);
            String token = result == null ? null : result.getAccessToken();
            if (token == null || token.isEmpty()) {
                failPending(context.getString(R.string.drive_no_token));
                return;
            }
            runPendingAction(token);
        } catch (Exception e) {
            Log.e(TAG, "Consent result could not be read", e);
            failPending(String.valueOf(e.getMessage()));
        }
    }

    private void runPendingAction(String accessToken) {
        final int action = pendingAction;
        pendingAction = ACTION_NONE;
        if (action == ACTION_BACKUP) {
            if (listener != null) {
                mainHandler.post(listener::onBackupStarted);
            }
        } else if (action == ACTION_RESTORE) {
            if (listener != null) {
                mainHandler.post(listener::onRestoreStarted);
            }
        } else if (action == ACTION_SYNC) {
            if (listener != null) {
                mainHandler.post(listener::onSyncStarted);
            }
        } else {
            return;
        }
        new Thread(() -> {
            try {
                if (action == ACTION_BACKUP) {
                    runBackup(accessToken);
                } else if (action == ACTION_RESTORE) {
                    runRestore(accessToken);
                } else {
                    runSync(accessToken);
                }
            } catch (Exception e) {
                Log.e(TAG, "Drive operation failed", e);
                fail(action, e.getMessage() == null ? e.toString() : e.getMessage());
            }
        }).start();
    }

    private void runBackup(String accessToken) throws Exception {
        String fileId = findBackupFileId(accessToken);
        Map<Integer, String> previousPdfIds = fileId == null
                ? Collections.emptyMap()
                : readPdfIds(downloadDriveFile(accessToken, fileId));
        String jsonPayload = exportLibraryToJson(accessToken, previousPdfIds);
        if (fileId != null) {
            updateDriveFile(accessToken, fileId, jsonPayload);
        } else {
            createDriveFile(accessToken, jsonPayload);
        }
        mainHandler.post(() -> {
            if (listener != null) {
                listener.onBackupDone();
            }
        });
    }

    private void runRestore(String accessToken) throws Exception {
        String fileId = findBackupFileId(accessToken);
        if (fileId == null) {
            throw new IOException(context.getString(R.string.drive_no_backup));
        }
        String jsonPayload = downloadDriveFile(accessToken, fileId);
        File restoreDirectory = new File(context.getFilesDir(),
                "drive-restored-" + System.currentTimeMillis());
        if (!restoreDirectory.mkdirs()) {
            throw new IOException("Could not prepare local PDF storage for restore");
        }
        try {
            String restoredJson = downloadPdfFiles(accessToken, jsonPayload, restoreDirectory);
            importLibraryFromJson(restoredJson);
            removeOldRestoreDirectories(restoreDirectory);
        } catch (Exception e) {
            deleteDirectory(restoreDirectory);
            throw e;
        }
        mainHandler.post(() -> {
            if (listener != null) {
                listener.onRestoreDone();
            }
        });
    }

    private void runSync(String accessToken) throws Exception {
        if (!syncRunning.compareAndSet(false, true)) {
            syncRequested.set(false);
            syncAgain.set(true);
            return;
        }
        try {
            String deviceId = getDeviceId();
            List<RemoteSyncFile> remoteFiles = listSyncFiles(accessToken);
            List<String> remoteManifests = new java.util.ArrayList<>();
            for (RemoteSyncFile file : remoteFiles) {
                remoteManifests.add(downloadDriveFile(accessToken, file.id));
            }

            String legacyId = findBackupFileId(accessToken);
            if (legacyId != null) {
                String legacyJson = downloadDriveFile(accessToken, legacyId);
                adoptLegacySyncIds(legacyJson);
                remoteManifests.add(convertLegacyBackup(legacyJson));
            }

            String remoteMerged = SyncManifest.mergeJson(remoteManifests, deviceId);
            String localManifest = exportLocalSyncManifest(remoteMerged, deviceId);
            List<String> allManifests = new java.util.ArrayList<>(remoteManifests);
            allManifests.add(localManifest);
            String mergedJson = SyncManifest.mergeJson(allManifests, deviceId);
            mergedJson = uploadMissingSyncPdfs(accessToken, mergedJson);

            applyMergedSyncManifest(accessToken, mergedJson);
            String fileName = SYNC_FILE_PREFIX + deviceId + ".json";
            RemoteSyncFile ownFile = null;
            for (RemoteSyncFile file : remoteFiles) {
                if (file.name.equals(fileName)) {
                    ownFile = file;
                    break;
                }
            }
            if (ownFile == null) {
                createNamedDriveFile(accessToken, fileName, mergedJson);
            } else {
                updateDriveFile(accessToken, ownFile.id, mergedJson);
            }
            mainHandler.post(() -> {
                if (listener != null) {
                    listener.onSyncDone();
                }
            });
        } finally {
            syncRunning.set(false);
            syncRequested.set(false);
            if (syncAgain.getAndSet(false)) {
                mainHandler.postDelayed(this::syncNow, 1000L);
            }
        }
    }

    private String getDeviceId() {
        android.content.SharedPreferences prefs =
                context.getSharedPreferences("drive_sync_state", Context.MODE_PRIVATE);
        String deviceId = prefs.getString("device_id", null);
        if (deviceId == null || deviceId.trim().isEmpty()) {
            deviceId = UUID.randomUUID().toString();
            prefs.edit().putString("device_id", deviceId).apply();
        }
        return deviceId;
    }

    private List<RemoteSyncFile> listSyncFiles(String accessToken) throws Exception {
        String query = "name contains '" + SYNC_FILE_PREFIX + "' and trashed = false";
        URL url = new URL(DRIVE_API_BASE + "/files?q=" + URLEncoder.encode(query, "UTF-8")
                + "&spaces=drive&pageSize=1000&fields="
                + URLEncoder.encode("files(id,name)", "UTF-8"));
        HttpURLConnection conn = openGet(url, accessToken);
        try {
            JSONObject json = new JSONObject(checkedBody(conn, "Drive sync query"));
            JSONArray files = json.optJSONArray("files");
            List<RemoteSyncFile> result = new java.util.ArrayList<>();
            if (files == null) {
                return result;
            }
            for (int i = 0; i < files.length(); i++) {
                JSONObject file = files.optJSONObject(i);
                if (file == null) {
                    continue;
                }
                String name = file.optString("name", "");
                if (name.startsWith(SYNC_FILE_PREFIX)) {
                    result.add(new RemoteSyncFile(file.optString("id", ""), name));
                }
            }
            return result;
        } finally {
            conn.disconnect();
        }
    }

    private String convertLegacyBackup(String jsonPayload) throws Exception {
        JSONObject root = new JSONObject(jsonPayload);
        JSONArray oldItems = root.optJSONArray("items");
        if (oldItems == null) {
            oldItems = root.optJSONArray("library");
        }
        if (oldItems == null) {
            throw new IOException(context.getString(R.string.drive_invalid_backup));
        }
        Map<Integer, String> syncIds = new HashMap<>();
        for (int i = 0; i < oldItems.length(); i++) {
            JSONObject item = oldItems.optJSONObject(i);
            if (item == null) {
                continue;
            }
            int itemId = item.optInt("id", 0);
            String syncId = item.optString("syncId", "");
            if (syncId.isEmpty()) {
                String driveFileId = item.optString("driveFileId", "");
                syncId = driveFileId.isEmpty() ? "legacy-item:" + itemId : "legacy-pdf:" + driveFileId;
            }
            syncIds.put(itemId, syncId);
        }

        JSONArray items = new JSONArray();
        for (int i = 0; i < oldItems.length(); i++) {
            JSONObject oldItem = oldItems.optJSONObject(i);
            if (oldItem == null) {
                continue;
            }
            JSONObject item = new JSONObject();
            item.put("syncId", syncIds.get(oldItem.optInt("id", 0)));
            item.put("name", oldItem.optString("name", ""));
            item.put("isFolder", oldItem.isNull("path"));
            item.put("parentSyncId", syncIds.get(oldItem.optInt("parentId", 0)));
            String driveFileId = oldItem.optString("driveFileId", "");
            item.put("driveFileId", driveFileId.isEmpty() ? JSONObject.NULL : driveFileId);
            item.put("contentHash", JSONObject.NULL);
            item.put("updatedAt", oldItem.optLong("updatedAt",
                    root.optLong("exportedAt", System.currentTimeMillis())));
            items.put(item);
        }

        JSONArray progress = new JSONArray();
        JSONArray oldHistory = root.optJSONArray("history");
        if (oldHistory != null) {
            for (int i = 0; i < oldHistory.length(); i++) {
                JSONObject entry = oldHistory.optJSONObject(i);
                if (entry == null) {
                    continue;
                }
                String syncId = syncIds.get(entry.optInt("itemId", 0));
                if (syncId == null) {
                    continue;
                }
                progress.put(new JSONObject()
                        .put("syncId", syncId)
                        .put("lastPage", Math.max(1, entry.optInt("lastPage", 1)))
                        .put("updatedAt", Math.max(1L, entry.optLong("timestamp", 1L))));
            }
        }
        return new JSONObject()
                .put("version", 1)
                .put("deviceId", "legacy-backup")
                .put("items", items)
                .put("progress", progress)
                .put("tombstones", new JSONArray())
                .toString();
    }

    private void adoptLegacySyncIds(String jsonPayload) throws Exception {
        JSONObject root = new JSONObject(jsonPayload);
        JSONArray items = root.optJSONArray("items");
        if (items == null) {
            items = root.optJSONArray("library");
        }
        if (items == null) {
            return;
        }
        DBHelper helper = new DBHelper(context);
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                int id = item.optInt("id", 0);
                String syncId = item.optString("syncId", "");
                if (syncId.isEmpty()) {
                    String driveFileId = item.optString("driveFileId", "");
                    syncId = driveFileId.isEmpty() ? "legacy-item:" + id : "legacy-pdf:" + driveFileId;
                }
                ContentValues values = new ContentValues();
                values.put("SYNC_ID", syncId);
                db.update("items", values, "ID = ?", new String[]{String.valueOf(id)});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
            helper.close();
        }
    }

    private String exportLocalSyncManifest(String mergedRemoteJson, String deviceId) throws Exception {
        JSONObject remote = new JSONObject(mergedRemoteJson);
        JSONArray remoteItems = remote.optJSONArray("items");
        Map<String, JSONObject> remoteById = new HashMap<>();
        if (remoteItems != null) {
            for (int i = 0; i < remoteItems.length(); i++) {
                JSONObject item = remoteItems.optJSONObject(i);
                if (item != null) {
                    remoteById.put(item.optString("syncId", ""), item);
                }
            }
        }

        DBHelper helper = new DBHelper(context);
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            Map<Integer, String> syncIdsByLocalId = new HashMap<>();
            try (Cursor cursor = db.query("items", new String[]{"ID", "SYNC_ID"},
                    null, null, null, null, null)) {
                while (cursor.moveToNext()) {
                    syncIdsByLocalId.put(cursor.getInt(0), cursor.getString(1));
                }
            }

            JSONArray items = new JSONArray();
            try (Cursor cursor = db.query("items",
                    new String[]{"ID", "NAME", "PATH", "PARENT_ID", "SYNC_ID", "UPDATED_AT"},
                    null, null, null, null, "ID ASC")) {
                while (cursor.moveToNext()) {
                    String syncId = cursor.getString(4);
                    JSONObject prior = remoteById.get(syncId);
                    String driveFileId = prior == null ? "" : prior.optString("driveFileId", "");
                    JSONObject item = new JSONObject()
                            .put("syncId", syncId)
                            .put("name", cursor.getString(1))
                            .put("isFolder", cursor.isNull(2))
                            .put("parentSyncId", syncIdsByLocalId.get(cursor.getInt(3)))
                            .put("driveFileId", driveFileId.isEmpty() ? JSONObject.NULL : driveFileId)
                            .put("contentHash", prior == null || prior.isNull("contentHash")
                                    ? JSONObject.NULL : prior.optString("contentHash"))
                            .put("updatedAt", cursor.getLong(5));
                    items.put(item);
                }
            }

            JSONArray progress = new JSONArray();
            try (Cursor cursor = db.query("history", new String[]{"ITEM_ID", "LAST_PAGE", "TIMESTAMP"},
                    null, null, null, null, null)) {
                while (cursor.moveToNext()) {
                    String syncId = syncIdsByLocalId.get(cursor.getInt(0));
                    if (syncId != null) {
                        progress.put(new JSONObject()
                                .put("syncId", syncId)
                                .put("lastPage", Math.max(1, cursor.getInt(1)))
                                .put("updatedAt", Math.max(1L, cursor.getLong(2))));
                    }
                }
            }

            JSONArray tombstones = new JSONArray();
            try (Cursor cursor = db.query("sync_tombstones", new String[]{"SYNC_ID", "DELETED_AT"},
                    null, null, null, null, null)) {
                while (cursor.moveToNext()) {
                    tombstones.put(new JSONObject()
                            .put("syncId", cursor.getString(0))
                            .put("deletedAt", cursor.getLong(1)));
                }
            }
            return new JSONObject()
                    .put("version", 1)
                    .put("deviceId", deviceId)
                    .put("items", items)
                    .put("progress", progress)
                    .put("tombstones", tombstones)
                    .toString();
        } finally {
            helper.close();
        }
    }

    private String uploadMissingSyncPdfs(String accessToken, String manifestJson) throws Exception {
        JSONObject root = new JSONObject(manifestJson);
        JSONArray items = root.optJSONArray("items");
        if (items == null) {
            throw new IOException(context.getString(R.string.drive_invalid_backup));
        }
        DBHelper helper = new DBHelper(context);
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null || item.optBoolean("isFolder", false)
                        || !item.isNull("driveFileId")) {
                    continue;
                }
                String syncId = item.optString("syncId", "");
                int localId = 0;
                String path = null;
                try (Cursor cursor = db.query("items", new String[]{"ID", "PATH"},
                        "SYNC_ID = ?", new String[]{syncId}, null, null, null)) {
                    if (cursor.moveToFirst()) {
                        localId = cursor.getInt(0);
                        path = cursor.isNull(1) ? null : cursor.getString(1);
                    }
                }
                if (localId <= 0 || path == null) {
                    throw new IOException("A synced PDF has no Drive copy and is not available locally: "
                            + item.optString("name", "PDF"));
                }
                String driveId = uploadPdfFile(accessToken, localId,
                        item.optString("name", "PDF"), path, null);
                item.put("driveFileId", driveId);
            }
        } finally {
            helper.close();
        }
        return root.toString();
    }

    private void applyMergedSyncManifest(String accessToken, String manifestJson) throws Exception {
        JSONObject root = new JSONObject(manifestJson);
        JSONArray items = root.optJSONArray("items");
        JSONArray progress = root.optJSONArray("progress");
        JSONArray tombstones = root.optJSONArray("tombstones");
        if (items == null || progress == null || tombstones == null) {
            throw new IOException(context.getString(R.string.drive_invalid_backup));
        }

        Map<String, String> localPaths = new HashMap<>();
        DBHelper helper = new DBHelper(context);
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            try (Cursor cursor = db.query("items", new String[]{"SYNC_ID", "PATH"},
                    null, null, null, null, null)) {
                while (cursor.moveToNext()) {
                    localPaths.put(cursor.getString(0), cursor.isNull(1) ? null : cursor.getString(1));
                }
            }
        } finally {
            helper.close();
        }

        File syncDirectory = new File(context.getFilesDir(), "drive-sync");
        if (!syncDirectory.exists() && !syncDirectory.mkdirs()) {
            throw new IOException("Could not prepare local PDF storage for sync");
        }
        Map<String, String> resolvedPaths = new HashMap<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null || item.optBoolean("isFolder", false)) {
                continue;
            }
            String syncId = item.optString("syncId", "");
            String existingPath = localPaths.get(syncId);
            boolean available = existingPath != null
                    && ThumbnailUtils.canOpen(context, Uri.parse(existingPath));
            if (available) {
                resolvedPaths.put(syncId, existingPath);
                continue;
            }
            String driveFileId = item.optString("driveFileId", "");
            if (driveFileId.isEmpty()) {
                throw new IOException("A PDF is missing from Google Drive: "
                        + item.optString("name", "PDF"));
            }
            File destination = new File(syncDirectory, UUID.nameUUIDFromBytes(
                    syncId.getBytes(StandardCharsets.UTF_8)) + ".pdf");
            downloadDrivePdf(accessToken, driveFileId, destination);
            resolvedPaths.put(syncId, Uri.fromFile(destination).toString());
        }

        DBHelper writableHelper = new DBHelper(context);
        SQLiteDatabase db = writableHelper.getWritableDatabase();
        db.beginTransaction();
        try {
            Map<String, Integer> localIds = new HashMap<>();
            Map<String, Long> localItemUpdatedAt = new HashMap<>();
            Map<String, Long> itemUpdatedAt = new HashMap<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item != null) {
                    itemUpdatedAt.put(item.optString("syncId", ""), item.optLong("updatedAt", 0L));
                }
            }
            try (Cursor cursor = db.query("items", new String[]{"ID", "SYNC_ID", "UPDATED_AT"},
                    null, null, null, null, null)) {
                while (cursor.moveToNext()) {
                    localIds.put(cursor.getString(1), cursor.getInt(0));
                    localItemUpdatedAt.put(cursor.getString(1), cursor.getLong(2));
                }
            }
            Map<String, Long> localDeletedAt = new HashMap<>();
            try (Cursor cursor = db.query("sync_tombstones", new String[]{"SYNC_ID", "DELETED_AT"},
                    null, null, null, null, null)) {
                while (cursor.moveToNext()) {
                    localDeletedAt.put(cursor.getString(0), cursor.getLong(1));
                }
            }

            for (int i = 0; i < tombstones.length(); i++) {
                JSONObject tombstone = tombstones.optJSONObject(i);
                if (tombstone == null) {
                    continue;
                }
                String syncId = tombstone.optString("syncId", "");
                long deletedAt = tombstone.optLong("deletedAt", 0L);
                long effectiveDeletedAt = Math.max(deletedAt, localDeletedAt.getOrDefault(syncId, 0L));
                if (itemUpdatedAt.getOrDefault(syncId, 0L) > effectiveDeletedAt
                        || localItemUpdatedAt.getOrDefault(syncId, 0L) > effectiveDeletedAt) {
                    continue;
                }
                ContentValues values = new ContentValues();
                values.put("SYNC_ID", syncId);
                values.put("DELETED_AT", effectiveDeletedAt);
                db.insertWithOnConflict("sync_tombstones", null, values, SQLiteDatabase.CONFLICT_REPLACE);
                Integer localId = localIds.get(syncId);
                if (localId != null) {
                    db.delete("history", "ITEM_ID = ?", new String[]{String.valueOf(localId)});
                    db.delete("items", "ID = ?", new String[]{String.valueOf(localId)});
                    localIds.remove(syncId);
                }
            }

            Map<String, String> parentIds = new HashMap<>();
            java.util.Set<String> preserveLocalItems = new java.util.HashSet<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String syncId = item.optString("syncId", "");
                if (syncId.isEmpty()) {
                    throw new IOException(context.getString(R.string.drive_invalid_backup));
                }
                long updatedAt = Math.max(1L, item.optLong("updatedAt", 1L));
                if (localDeletedAt.getOrDefault(syncId, 0L) >= updatedAt) {
                    continue;
                }
                ContentValues values = new ContentValues();
                values.put("NAME", item.optString("name", ""));
                if (item.optBoolean("isFolder", false)) {
                    values.putNull("PATH");
                } else {
                    String path = resolvedPaths.get(syncId);
                    if (path == null) {
                        throw new IOException("Could not locate synced PDF: " + item.optString("name", "PDF"));
                    }
                    values.put("PATH", path);
                }
                values.put("SYNC_ID", syncId);
                values.put("UPDATED_AT", Math.max(1L, item.optLong("updatedAt", 1L)));
                values.put("PARENT_ID", 0);
                Integer localId = localIds.get(syncId);
                if (localId == null) {
                    long inserted = db.insertOrThrow("items", null, values);
                    localId = (int) inserted;
                    localIds.put(syncId, localId);
                } else if (localItemUpdatedAt.getOrDefault(syncId, 0L) > updatedAt) {
                    preserveLocalItems.add(syncId);
                } else {
                    db.update("items", values, "ID = ?", new String[]{String.valueOf(localId)});
                }
                parentIds.put(syncId, item.optString("parentSyncId", ""));
            }

            for (Map.Entry<String, String> parent : parentIds.entrySet()) {
                if (preserveLocalItems.contains(parent.getKey())) {
                    continue;
                }
                Integer childId = localIds.get(parent.getKey());
                Integer parentId = localIds.get(parent.getValue());
                if (childId != null && parentId != null) {
                    ContentValues values = new ContentValues();
                    values.put("PARENT_ID", parentId);
                    db.update("items", values, "ID = ?", new String[]{String.valueOf(childId)});
                }
            }

            Map<String, JSONObject> mergedProgress = new HashMap<>();
            for (int i = 0; i < progress.length(); i++) {
                JSONObject entry = progress.optJSONObject(i);
                if (entry == null) {
                    continue;
                }
                String syncId = entry.optString("syncId", "");
                mergedProgress.put(syncId, entry);
            }
            try (Cursor cursor = db.rawQuery(
                    "SELECT i.SYNC_ID, h.LAST_PAGE, h.TIMESTAMP FROM history h "
                            + "JOIN items i ON i.ID = h.ITEM_ID", null)) {
                while (cursor.moveToNext()) {
                    String syncId = cursor.getString(0);
                    JSONObject current = mergedProgress.get(syncId);
                    if (current == null || cursor.getLong(2) > current.optLong("updatedAt", 0L)) {
                        mergedProgress.put(syncId, new JSONObject()
                                .put("syncId", syncId)
                                .put("lastPage", Math.max(1, cursor.getInt(1)))
                                .put("updatedAt", cursor.getLong(2)));
                    }
                }
            }
            db.delete("history", null, null);
            for (JSONObject entry : mergedProgress.values()) {
                Integer itemId = localIds.get(entry.optString("syncId", ""));
                if (itemId == null || !localIds.containsKey(entry.optString("syncId", ""))) {
                    continue;
                }
                ContentValues values = new ContentValues();
                values.put("ITEM_ID", itemId);
                values.put("LAST_PAGE", Math.max(1, entry.optInt("lastPage", 1)));
                values.put("TIMESTAMP", Math.max(1L, entry.optLong("updatedAt", 1L)));
                db.insertWithOnConflict("history", null, values, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
            writableHelper.close();
        }
    }

    private void createNamedDriveFile(String accessToken, String name, String jsonPayload) throws Exception {
        String boundary = "----TwoPartyPdf" + System.currentTimeMillis();
        String metadata = new JSONObject()
                .put("name", name)
                .put("mimeType", "application/json")
                .toString();
        byte[] prefix = ("--" + boundary + "\r\n"
                + "Content-Type: application/json; charset=UTF-8\r\n\r\n"
                + metadata + "\r\n"
                + "--" + boundary + "\r\n"
                + "Content-Type: application/json; charset=UTF-8\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8);
        byte[] payload = jsonPayload.getBytes(StandardCharsets.UTF_8);
        byte[] suffix = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream body = new ByteArrayOutputStream(prefix.length + payload.length + suffix.length);
        body.write(prefix);
        body.write(payload);
        body.write(suffix);

        URL url = new URL(DRIVE_UPLOAD_BASE + "/files?uploadType=multipart");
        HttpURLConnection conn = openWrite(url, accessToken, "POST",
                "multipart/related; boundary=" + boundary, body.size());
        try {
            try (OutputStream out = conn.getOutputStream()) {
                body.writeTo(out);
            }
            checkedBody(conn, "Drive sync manifest create");
        } finally {
            conn.disconnect();
        }
    }

    private String downloadPdfFiles(String accessToken, String jsonPayload, File restoreDirectory)
            throws Exception {
        JSONObject root = new JSONObject(jsonPayload);
        JSONArray items = root.optJSONArray("items");
        if (items == null) {
            items = root.optJSONArray("library");
        }
        if (items == null) {
            throw new IOException(context.getString(R.string.drive_invalid_backup));
        }
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) {
                continue;
            }
            String driveFileId = item.optString("driveFileId", "");
            if (driveFileId.isEmpty()) {
                if (!item.isNull("path") && !item.optString("path", "").isEmpty()) {
                    validateLegacyPdfPath(item);
                }
                continue;
            }
            int itemId = item.optInt("id", 0);
            if (itemId <= 0) {
                throw new IOException(context.getString(R.string.drive_invalid_backup));
            }
            File pdf = new File(restoreDirectory, "pdf-" + itemId + ".pdf");
            downloadDrivePdf(accessToken, driveFileId, pdf);
            item.put("path", Uri.fromFile(pdf).toString());
        }
        root.put("items", items);
        root.remove("library");
        return root.toString();
    }

    private void validateLegacyPdfPath(JSONObject item) throws IOException {
        String path = item.optString("path", "");
        try (InputStream input = context.getContentResolver().openInputStream(Uri.parse(path))) {
            if (input == null) {
                throw new IOException("No PDF stream");
            }
        } catch (Exception e) {
            String name = item.optString("name", "PDF");
            throw new IOException(context.getString(R.string.drive_legacy_pdf_missing, name), e);
        }
    }

    private void removeOldRestoreDirectories(File keepDirectory) {
        File[] children = context.getFilesDir().listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory() && child.getName().startsWith("drive-restored-")
                    && !child.equals(keepDirectory) && !deleteDirectory(child)) {
                Log.w(TAG, "Could not remove an older restored-PDF directory");
            }
        }
    }

    private boolean deleteDirectory(File directory) {
        File[] children = directory.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) {
                    if (!deleteDirectory(child)) {
                        return false;
                    }
                } else if (!child.delete()) {
                    return false;
                }
            }
        }
        return directory.delete();
    }

    private void failPending(String error) {
        int action = pendingAction;
        pendingAction = ACTION_NONE;
        if (action == ACTION_NONE) {
            action = ACTION_BACKUP;
        }
        fail(action, error);
    }

    private void fail(int action, String error) {
        if (action == ACTION_SYNC) {
            syncRequested.set(false);
            mainHandler.post(() -> {
                if (listener != null) {
                    listener.onSyncFailed(error);
                }
            });
            return;
        }
        String message = context.getString(
                action == ACTION_RESTORE ? R.string.drive_restore_failed : R.string.drive_backup_failed, error);
        mainHandler.post(() -> {
            if (listener == null) {
                return;
            }
            if (action == ACTION_RESTORE) {
                listener.onRestoreFailed(message);
            } else {
                listener.onBackupFailed(message);
            }
        });
    }

    /* ------------------------------------------------------------------ */
    /*  Drive REST API v3                                                 */
    /* ------------------------------------------------------------------ */

    @Nullable
    private String findBackupFileId(String accessToken) throws Exception {
        String query = "name = '" + BACKUP_NAME + "' and trashed = false";
        URL url = new URL(DRIVE_API_BASE + "/files?q=" + URLEncoder.encode(query, "UTF-8")
                + "&spaces=drive&fields=" + URLEncoder.encode("files(id,name)", "UTF-8"));
        HttpURLConnection conn = openGet(url, accessToken);
        try {
            String body = checkedBody(conn, "Drive query");
            JSONObject json = new JSONObject(body);
            JSONArray files = json.optJSONArray("files");
            if (files == null || files.length() == 0) {
                return null;
            }
            JSONObject first = files.optJSONObject(0);
            return first == null ? null : first.optString("id", null);
        } finally {
            conn.disconnect();
        }
    }

    private void createDriveFile(String accessToken, String jsonPayload) throws Exception {
        String boundary = "----TwoPartyPdf" + System.currentTimeMillis();
        String metadata = new JSONObject()
                .put("name", BACKUP_NAME)
                .put("mimeType", "application/json")
                .toString();
        byte[] prefix = ("--" + boundary + "\r\n"
                + "Content-Type: application/json; charset=UTF-8\r\n\r\n"
                + metadata + "\r\n"
                + "--" + boundary + "\r\n"
                + "Content-Type: application/json; charset=UTF-8\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8);
        byte[] payload = jsonPayload.getBytes(StandardCharsets.UTF_8);
        byte[] suffix = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);

        ByteArrayOutputStream body = new ByteArrayOutputStream(prefix.length + payload.length + suffix.length);
        body.write(prefix);
        body.write(payload);
        body.write(suffix);
        byte[] bytes = body.toByteArray();

        URL url = new URL(DRIVE_UPLOAD_BASE + "/files?uploadType=multipart");
        HttpURLConnection conn = openWrite(url, accessToken, "POST",
                "multipart/related; boundary=" + boundary, bytes.length);
        try {
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            checkedBody(conn, "Drive create");
        } finally {
            conn.disconnect();
        }
    }

    private void updateDriveFile(String accessToken, String fileId, String jsonPayload) throws Exception {
        byte[] bytes = jsonPayload.getBytes(StandardCharsets.UTF_8);
        URL url = new URL(DRIVE_UPLOAD_BASE + "/files/" + Uri.encode(fileId) + "?uploadType=media");
        HttpURLConnection conn = openWrite(url, accessToken, "PATCH",
                "application/json; charset=UTF-8", bytes.length);
        try {
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            checkedBody(conn, "Drive update");
        } finally {
            conn.disconnect();
        }
    }

    private String downloadDriveFile(String accessToken, String fileId) throws Exception {
        URL url = new URL(DRIVE_API_BASE + "/files/" + Uri.encode(fileId) + "?alt=media");
        HttpURLConnection conn = openGet(url, accessToken);
        try {
            return checkedBody(conn, "Drive download");
        } finally {
            conn.disconnect();
        }
    }

    private void downloadDrivePdf(String accessToken, String fileId, File destination) throws Exception {
        URL url = new URL(DRIVE_API_BASE + "/files/" + Uri.encode(fileId) + "?alt=media");
        HttpURLConnection conn = openGet(url, accessToken);
        try {
            conn.setReadTimeout(120000);
            conn.setRequestProperty("Accept", "application/pdf");
            int responseCode = conn.getResponseCode();
            if (responseCode < 200 || responseCode >= 300) {
                throw new IOException("Drive PDF download failed: HTTP " + responseCode + " "
                        + readBody(conn.getErrorStream()));
            }
            try (InputStream input = conn.getInputStream();
                 OutputStream output = new FileOutputStream(destination)) {
                copyStream(input, output);
            }
        } catch (Exception e) {
            if (destination.exists() && !destination.delete()) {
                Log.w(TAG, "Could not remove a partial restored PDF");
            }
            throw e;
        } finally {
            conn.disconnect();
        }
    }

    private HttpURLConnection openGet(URL url, String accessToken) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("Authorization", "Bearer " + accessToken);
        conn.setRequestProperty("Accept", "application/json");
        return conn;
    }

    private HttpURLConnection openWrite(URL url, String accessToken, String method,
                                        String contentType, int contentLength) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(30000);
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(contentLength);
        conn.setRequestProperty("Authorization", "Bearer " + accessToken);
        conn.setRequestProperty("Content-Type", contentType);
        return conn;
    }

    private String checkedBody(HttpURLConnection conn, String operation) throws IOException {
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            String error = readBody(conn.getErrorStream());
            throw new IOException(operation + " failed: HTTP " + code + " " + error);
        }
        return readBody(conn.getInputStream());
    }

    private String readBody(InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString();
    }

    /* ------------------------------------------------------------------ */
    /*  Library export / import                                           */
    /* ------------------------------------------------------------------ */

    private String exportLibraryToJson(String accessToken, Map<Integer, String> previousPdfIds) throws Exception {
        DBHelper helper = new DBHelper(context);
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            JSONObject root = new JSONObject();
            root.put("version", 2);
            root.put("app", context.getPackageName());
            root.put("exportedAt", System.currentTimeMillis());

            JSONArray items = new JSONArray();
            try (Cursor c = db.query("items", new String[]{"ID", "NAME", "PATH", "PARENT_ID"},
                    null, null, null, null, "ID ASC")) {
                while (c.moveToNext()) {
                    int itemId = c.getInt(0);
                    String name = c.getString(1);
                    String path = c.isNull(2) ? null : c.getString(2);
                    JSONObject item = new JSONObject();
                    item.put("id", itemId);
                    item.put("name", name);
                    item.put("parentId", c.getInt(3));
                    if (path == null) {
                        item.put("path", JSONObject.NULL);
                    } else {
                        String driveFileId = uploadPdfFile(accessToken, itemId, name, path,
                                previousPdfIds.get(itemId));
                        item.put("path", JSONObject.NULL);
                        item.put("driveFileId", driveFileId);
                    }
                    items.put(item);
                }
            }
            root.put("items", items);

            JSONArray history = new JSONArray();
            try (Cursor c = db.query("history", new String[]{"ITEM_ID", "LAST_PAGE", "TIMESTAMP"},
                    null, null, null, null, null)) {
                while (c.moveToNext()) {
                    JSONObject entry = new JSONObject();
                    entry.put("itemId", c.getInt(0));
                    entry.put("lastPage", c.getInt(1));
                    entry.put("timestamp", c.getLong(2));
                    history.put(entry);
                }
            }
            root.put("history", history);
            return root.toString();
        } finally {
            helper.close();
        }
    }

    private Map<Integer, String> readPdfIds(String jsonPayload) throws Exception {
        JSONObject root = new JSONObject(jsonPayload);
        JSONArray items = root.optJSONArray("items");
        if (items == null) {
            items = root.optJSONArray("library");
        }
        Map<Integer, String> fileIds = new HashMap<>();
        if (items == null) {
            return fileIds;
        }
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) {
                continue;
            }
            int itemId = item.optInt("id", 0);
            String driveFileId = item.optString("driveFileId", "");
            if (itemId > 0 && !driveFileId.isEmpty()) {
                fileIds.put(itemId, driveFileId);
            }
        }
        return fileIds;
    }

    private String uploadPdfFile(String accessToken, int itemId, String name, String path,
                                 @Nullable String existingFileId) throws Exception {
        Uri uri = Uri.parse(path);
        long size = getContentSize(uri);
        File stagedFile = null;
        InputStream input = null;
        try {
            if (size < 0) {
                stagedFile = File.createTempFile("twopartypdf-", ".pdf", context.getCacheDir());
                try (InputStream source = context.getContentResolver().openInputStream(uri);
                     OutputStream output = new FileOutputStream(stagedFile)) {
                    if (source == null) {
                        throw new IOException("Could not read PDF: " + name);
                    }
                    copyStream(source, output);
                }
                size = stagedFile.length();
                input = new FileInputStream(stagedFile);
            } else {
                input = context.getContentResolver().openInputStream(uri);
            }
            if (input == null || size <= 0) {
                throw new IOException("Could not read PDF: " + name);
            }
            String driveName = name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")
                    ? "TwoPartyPDF " + itemId + " - " + name
                    : "TwoPartyPDF " + itemId + " - " + name + ".pdf";
            return resumableUpload(accessToken, input, size, itemId, driveName, existingFileId);
        } finally {
            if (input != null) {
                input.close();
            }
            if (stagedFile != null && !stagedFile.delete()) {
                Log.w(TAG, "Could not remove a staged PDF after upload");
            }
        }
    }

    private long getContentSize(Uri uri) {
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                return cursor.getLong(0);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not read PDF size from its provider", e);
        }
        return -1;
    }

    private String resumableUpload(String accessToken, InputStream input, long totalSize, int itemId,
                                   String fileName, @Nullable String existingFileId) throws Exception {
        JSONObject metadata = new JSONObject()
                .put("name", fileName)
                .put("mimeType", "application/pdf")
                .put("appProperties", new JSONObject().put("twoPartyItemId", String.valueOf(itemId)));
        String uploadPath = existingFileId == null
                ? "/files?uploadType=resumable&fields=id"
                : "/files/" + Uri.encode(existingFileId) + "?uploadType=resumable&fields=id";
        URL initiationUrl = new URL(DRIVE_UPLOAD_BASE + uploadPath);
        HttpURLConnection initiation = (HttpURLConnection) initiationUrl.openConnection();
        String sessionUrl;
        try {
            initiation.setRequestMethod(existingFileId == null ? "POST" : "PATCH");
            initiation.setConnectTimeout(20000);
            initiation.setReadTimeout(120000);
            initiation.setDoOutput(true);
            initiation.setRequestProperty("Authorization", "Bearer " + accessToken);
            initiation.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            initiation.setRequestProperty("X-Upload-Content-Type", "application/pdf");
            initiation.setRequestProperty("X-Upload-Content-Length", String.valueOf(totalSize));
            byte[] metadataBytes = metadata.toString().getBytes(StandardCharsets.UTF_8);
            initiation.setFixedLengthStreamingMode(metadataBytes.length);
            try (OutputStream out = initiation.getOutputStream()) {
                out.write(metadataBytes);
            }
            int responseCode = initiation.getResponseCode();
            if (responseCode == 404 && existingFileId != null) {
                return resumableUpload(accessToken, input, totalSize, itemId, fileName, null);
            }
            if (responseCode < 200 || responseCode >= 300) {
                throw new IOException("Drive upload session failed: HTTP " + responseCode + " "
                        + readBody(initiation.getErrorStream()));
            }
            sessionUrl = initiation.getHeaderField("Location");
            if (sessionUrl == null || sessionUrl.isEmpty()) {
                throw new IOException("Drive did not return an upload session");
            }
        } finally {
            initiation.disconnect();
        }

        final int chunkSize = 8 * 1024 * 1024;
        long offset = 0;
        while (offset < totalSize) {
            int length = (int) Math.min(chunkSize, totalSize - offset);
            byte[] chunk = readChunk(input, length);
            int chunkOffset = 0;
            int retriesWithoutProgress = 0;
            while (chunkOffset < length) {
                long requestStart = offset + chunkOffset;
                int requestLength = length - chunkOffset;
                HttpURLConnection upload = (HttpURLConnection) new URL(sessionUrl).openConnection();
                try {
                    upload.setRequestMethod("PUT");
                    upload.setInstanceFollowRedirects(false);
                    upload.setConnectTimeout(20000);
                    upload.setReadTimeout(120000);
                    upload.setDoOutput(true);
                    upload.setFixedLengthStreamingMode(requestLength);
                    upload.setRequestProperty("Authorization", "Bearer " + accessToken);
                    upload.setRequestProperty("Content-Type", "application/pdf");
                    upload.setRequestProperty("Content-Range", "bytes " + requestStart + "-"
                            + (requestStart + requestLength - 1) + "/" + totalSize);
                    try (OutputStream out = upload.getOutputStream()) {
                        out.write(chunk, chunkOffset, requestLength);
                    }
                    int responseCode = upload.getResponseCode();
                    if (responseCode == 308) {
                        long acknowledged = parseAcknowledgedBytes(upload.getHeaderField("Range"));
                        if (acknowledged < requestStart) {
                            if (++retriesWithoutProgress > 2) {
                                throw new IOException("Drive upload did not accept the PDF chunk");
                            }
                            continue;
                        }
                        retriesWithoutProgress = 0;
                        chunkOffset = (int) Math.min(length, acknowledged - offset + 1);
                    } else if (responseCode >= 200 && responseCode < 300) {
                        String response = readBody(upload.getInputStream());
                        JSONObject result = new JSONObject(response);
                        String uploadedId = result.optString("id", existingFileId);
                        if (uploadedId == null || uploadedId.isEmpty()) {
                            throw new IOException("Drive uploaded the PDF without returning its file id");
                        }
                        return uploadedId;
                    } else {
                        throw new IOException("Drive PDF upload failed: HTTP " + responseCode + " "
                                + readBody(upload.getErrorStream()));
                    }
                } finally {
                    upload.disconnect();
                }
            }
            offset += length;
        }
        throw new IOException("Drive did not complete the PDF upload");
    }

    private long parseAcknowledgedBytes(@Nullable String range) {
        if (range == null) {
            return -1;
        }
        int separator = range.lastIndexOf('-');
        if (separator < 0) {
            return -1;
        }
        try {
            return Long.parseLong(range.substring(separator + 1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private byte[] readChunk(InputStream input, int length) throws IOException {
        byte[] chunk = new byte[length];
        int offset = 0;
        while (offset < length) {
            int count = input.read(chunk, offset, length - offset);
            if (count < 0) {
                throw new IOException("PDF ended before Drive upload completed");
            }
            offset += count;
        }
        return chunk;
    }

    private void copyStream(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[32 * 1024];
        int count;
        while ((count = input.read(buffer)) != -1) {
            output.write(buffer, 0, count);
        }
    }

    /**
     * Replaces the local library with the backup contents. Rows keep their original ids, so
     * folder nesting and reading history stay linked without any id remapping. Everything runs
     * in one transaction: a malformed backup leaves the existing library untouched.
     */
    private void importLibraryFromJson(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONArray items = root.optJSONArray("items");
        if (items == null) {
            // Backups written by the first Drive implementation used "library".
            items = root.optJSONArray("library");
        }
        if (items == null) {
            throw new IOException(context.getString(R.string.drive_invalid_backup));
        }
        JSONArray history = root.optJSONArray("history");

        DBHelper helper = new DBHelper(context);
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("history", null, null);
            db.delete("items", null, null);
            db.delete("sync_tombstones", null, null);

            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String name = item.optString("name", "").trim();
                if (name.isEmpty()) {
                    continue;
                }
                ContentValues values = new ContentValues();
                int itemId = item.optInt("id", 0);
                if (itemId > 0) {
                    values.put("ID", itemId);
                }
                String syncId = item.optString("syncId", "");
                if (syncId.isEmpty()) {
                    String driveFileId = item.optString("driveFileId", "");
                    syncId = driveFileId.isEmpty() ? "legacy-item:" + itemId : "legacy-pdf:" + driveFileId;
                }
                values.put("NAME", name);
                values.put("SYNC_ID", syncId);
                values.put("UPDATED_AT", Math.max(1L,
                        item.optLong("updatedAt", root.optLong("exportedAt", System.currentTimeMillis()))));
                if (item.isNull("path")) {
                    values.putNull("PATH");
                } else {
                    values.put("PATH", item.optString("path"));
                }
                values.put("PARENT_ID", item.optInt("parentId", item.optInt("parent_id", 0)));
                db.insertOrThrow("items", null, values);
            }

            if (history != null) {
                for (int i = 0; i < history.length(); i++) {
                    JSONObject entry = history.optJSONObject(i);
                    if (entry == null) {
                        continue;
                    }
                    int itemId = entry.optInt("itemId", entry.optInt("item_id", 0));
                    if (itemId == 0) {
                        continue;
                    }
                    ContentValues values = new ContentValues();
                    values.put("ITEM_ID", itemId);
                    values.put("LAST_PAGE", Math.max(1, entry.optInt("lastPage", entry.optInt("last_page", 1))));
                    values.put("TIMESTAMP", entry.optLong("timestamp", 0L));
                    db.insertWithOnConflict("history", null, values, SQLiteDatabase.CONFLICT_REPLACE);
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
            helper.close();
        }
    }
}
