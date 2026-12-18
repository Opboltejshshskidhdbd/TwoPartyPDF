package com.twoparty.pdfreader;

import android.accounts.Account;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;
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

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

/**
 * Google Sign-In and Google Drive backup/restore for the TwoPartyPDF library.
 *
 * Sign-in only establishes which Google account is used. The OAuth2 access token that
 * Drive actually accepts is minted separately through the Identity AuthorizationClient
 * for the drive.file scope; an ID token is never used as a bearer token.
 *
 * The backup is a single JSON document ("twopartypdf_library_backup.json") created in the
 * user's Drive and updated in place on later backups. Only files this app created are
 * visible, because of the drive.file scope.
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

    private final Context context;
    private final GoogleSignInClient signInClient;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private OnSyncListener listener;
    private int pendingAction = ACTION_NONE;

    public interface OnSyncListener {
        void onSignedIn(String accountName);
        void onSignedOut();
        void onBackupStarted();
        void onBackupDone();
        void onBackupFailed(String error);
        void onRestoreStarted();
        void onRestoreDone();
        void onRestoreFailed(String error);

        /** Drive needs the user's consent; launch this intent and report the result back. */
        void onConsentRequired(PendingIntent consentIntent);
    }

    public DriveSyncHelper(Activity activity) {
        this.context = activity.getApplicationContext();
        GoogleSignInOptions gso = new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestEmail()
                .requestScopes(new Scope(SCOPE_DRIVE_FILE))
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

    private boolean requireSignIn(int action) {
        if (isSignedIn()) {
            return true;
        }
        String message = context.getString(R.string.drive_signed_out);
        if (listener != null) {
            mainHandler.post(() -> {
                if (action == ACTION_BACKUP) {
                    listener.onBackupFailed(message);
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
        } else {
            return;
        }
        new Thread(() -> {
            try {
                if (action == ACTION_BACKUP) {
                    runBackup(accessToken);
                } else {
                    runRestore(accessToken);
                }
            } catch (Exception e) {
                Log.e(TAG, "Drive operation failed", e);
                fail(action, e.getMessage() == null ? e.toString() : e.getMessage());
            }
        }).start();
    }

    private void runBackup(String accessToken) throws Exception {
        String jsonPayload = exportLibraryToJson();
        String fileId = findBackupFileId(accessToken);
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
        importLibraryFromJson(jsonPayload);
        mainHandler.post(() -> {
            if (listener != null) {
                listener.onRestoreDone();
            }
        });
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
        URL url = new URL(DRIVE_UPLOAD_BASE + "/files/" + fileId + "?uploadType=media");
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
        URL url = new URL(DRIVE_API_BASE + "/files/" + fileId + "?alt=media");
        HttpURLConnection conn = openGet(url, accessToken);
        try {
            return checkedBody(conn, "Drive download");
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

    private String exportLibraryToJson() throws Exception {
        DBHelper helper = new DBHelper(context);
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("app", context.getPackageName());
            root.put("exportedAt", System.currentTimeMillis());

            JSONArray items = new JSONArray();
            try (Cursor c = db.query("items", new String[]{"ID", "NAME", "PATH", "PARENT_ID"},
                    null, null, null, null, "ID ASC")) {
                while (c.moveToNext()) {
                    JSONObject item = new JSONObject();
                    item.put("id", c.getInt(0));
                    item.put("name", c.getString(1));
                    item.put("path", c.isNull(2) ? JSONObject.NULL : c.getString(2));
                    item.put("parentId", c.getInt(3));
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
                values.put("NAME", name);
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
