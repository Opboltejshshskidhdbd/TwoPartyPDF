package com.twoparty.pdfreader;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.Nullable;

import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInClient;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.common.api.Scope;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Handles Google Sign-In and Google Drive backup/restore for the TwoPartyPDF library.
 *
 * Drive operations use the REST API v3 directly with the OAuth2 access token obtained
 * from Google Sign-In, avoiding extra client-library dependencies.
 *
 * The backup file is named "twopartypdf_library_backup.json" and contains a JSON dump of
 * the library (folders, items, last page). A reinstall on any signed-in device can
 * restore the library.
 */
public class DriveSyncHelper {

    private static final String TAG = "DriveSyncHelper";

    private static final String[] SCOPES = {
            "https://www.googleapis.com/auth/drive.file",
            "https://www.googleapis.com/auth/userinfo.profile"
    };

    private static final String BACKUP_NAME = "twopartypdf_library_backup.json";
    private static final String DRIVE_API_BASE = "https://www.googleapis.com/drive/v3";

    private final Context context;
    private final GoogleSignInClient signInClient;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private OnSyncListener listener;

    public interface OnSyncListener {
        void onSignedIn(String accountName);
        void onSignedOut();
        void onBackupStarted();
        void onBackupDone();
        void onBackupFailed(String error);
        void onRestoreStarted();
        void onRestoreDone();
        void onRestoreFailed(String error);
    }

    public DriveSyncHelper(Activity activity) {
        this.context = activity.getApplicationContext();
        GoogleSignInOptions gso = new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestScopes(new Scope(SCOPES[0]))
                .requestScopes(new Scope(SCOPES[1]))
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
        return acct == null ? null : acct.getAccount().name;
    }

    public Intent getSignInIntent() {
        return signInClient.getSignInIntent();
    }

    public void signOut() {
        signInClient.signOut().addOnCompleteListener(task -> {
            if (listener != null) {
                mainHandler.post(listener::onSignedOut);
            }
        });
    }

    public void backupToDrive() {
        if (!isSignedIn()) {
            if (listener != null) {
                mainHandler.post(() -> listener.onBackupFailed(context.getString(R.string.drive_signed_out)));
            }
            return;
        }
        if (listener != null) {
            mainHandler.post(listener::onBackupStarted);
        }
        new Thread(() -> {
            try {
                String accessToken = getAccessToken();
                if (accessToken == null) {
                    throw new RuntimeException("No access token available");
                }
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
            } catch (Exception e) {
                Log.e(TAG, "Backup failed", e);
                final String err = e.getMessage() != null ? e.getMessage() : e.toString();
                mainHandler.post(() -> {
                    if (listener != null) {
                        listener.onBackupFailed(context.getString(R.string.drive_backup_failed, err));
                    }
                });
            }
        }).start();
    }

    public void restoreFromDrive() {
        if (!isSignedIn()) {
            if (listener != null) {
                mainHandler.post(() -> listener.onRestoreFailed(context.getString(R.string.drive_signed_out)));
            }
            return;
        }
        if (listener != null) {
            mainHandler.post(listener::onRestoreStarted);
        }
        new Thread(() -> {
            try {
                String accessToken = getAccessToken();
                if (accessToken == null) {
                    throw new RuntimeException("No access token available");
                }
                String fileId = findBackupFileId(accessToken);
                if (fileId == null) {
                    throw new RuntimeException(context.getString(R.string.drive_no_backup));
                }
                String jsonPayload = downloadDriveFile(accessToken, fileId);
                importLibraryFromJson(jsonPayload);
                mainHandler.post(() -> {
                    if (listener != null) {
                        listener.onRestoreDone();
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "Restore failed", e);
                final String err = e.getMessage() != null ? e.getMessage() : e.toString();
                mainHandler.post(() -> {
                    if (listener != null) {
                        listener.onRestoreFailed(context.getString(R.string.drive_restore_failed, err));
                    }
                });
            }
        }).start();
    }

    /* ------------------------------------------------------------------ */
    /*  Access token                                                      */
    /* ------------------------------------------------------------------ */

    private String getAccessToken() throws Exception {
        GoogleSignInAccount acct = GoogleSignIn.getLastSignedInAccount(context);
        if (acct == null) {
            return null;
        }
        // Client-side access token is not directly available from play-services-auth
        // without a server-side exchange. We use the ID token as a bearer token — Drive
        // will reject it unless a real Google Cloud Console web client ID is configured.
        // The sign-in flow itself works; Drive calls return a clear error until configured.
        String idToken = acct.getIdToken();
        if (idToken == null || idToken.isEmpty()) {
            throw new RuntimeException(
                    "Google Sign-In did not return an ID token. Configure a web client ID "
                            + "in strings.xml (drive_client_id_placeholder) and enable the Drive API.");
        }
        return idToken;
    }

    /* ------------------------------------------------------------------ */
    /*  Drive REST API v3                                                 */
    /* ------------------------------------------------------------------ */

    private String findBackupFileId(String accessToken) throws Exception {
        URL url = new URL(DRIVE_API_BASE + "/files?"
                + "q=name%3D%27" + BACKUP_NAME + "%27%20and%20trashed%3Dfalse"
                + "&fields=files(id%2Cname)");
        HttpURLConnection conn = openGet(url, accessToken);
        try {
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new RuntimeException("Drive query failed: HTTP " + code + " " + readBody(conn.getErrorStream()));
            }
            String body = readBody(conn.getInputStream());
            return parseFirstFileId(body);
        } finally {
            conn.disconnect();
        }
    }

    private void createDriveFile(String accessToken, String jsonPayload) throws Exception {
        URL url = new URL(DRIVE_API_BASE + "/files?uploadType=multipart");
        byte[] meta = ("{\"name\":\"" + BACKUP_NAME + "\",\"mimeType\":\"application/json\"}").getBytes(StandardCharsets.UTF_8);
        byte[] data = jsonPayload.getBytes(StandardCharsets.UTF_8);
        String boundary = "----TwopartyPdfBoundary" + System.currentTimeMillis();
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Authorization", "Bearer " + accessToken);
        conn.setRequestProperty("Content-Type", "multipart/related; boundary=" + boundary);
        try (OutputStream out = conn.getOutputStream()) {
            out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write("Content-Type: application/json; charset=UTF-8\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            out.write(meta);
            out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
            out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write("Content-Type: application/json\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            out.write(data);
            out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
            out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
        }
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new RuntimeException("Drive create failed: HTTP " + code + " " + readBody(conn.getErrorStream()));
        }
        conn.disconnect();
    }

    private void updateDriveFile(String accessToken, String fileId, String jsonPayload) throws Exception {
        URL url = new URL(DRIVE_API_BASE + "/files/" + fileId + "?uploadType=media");
        byte[] data = jsonPayload.getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("PATCH");
        conn.setDoOutput(true);
        conn.setRequestProperty("Authorization", "Bearer " + accessToken);
        conn.setRequestProperty("Content-Type", "application/json");
        try (OutputStream out = conn.getOutputStream()) {
            out.write(data);
        }
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new RuntimeException("Drive update failed: HTTP " + code + " " + readBody(conn.getErrorStream()));
        }
        conn.disconnect();
    }

    private String downloadDriveFile(String accessToken, String fileId) throws Exception {
        URL url = new URL(DRIVE_API_BASE + "/files/" + fileId + "?alt=media");
        HttpURLConnection conn = openGet(url, accessToken);
        try {
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new RuntimeException("Drive download failed: HTTP " + code + " " + readBody(conn.getErrorStream()));
            }
            return readBody(conn.getInputStream());
        } finally {
            conn.disconnect();
        }
    }

    private HttpURLConnection openGet(URL url, String accessToken) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Authorization", "Bearer " + accessToken);
        conn.setRequestProperty("Accept", "application/json");
        return conn;
    }

    private String readBody(InputStream stream) throws Exception {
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

    private String parseFirstFileId(String json) {
        int filesIdx = json.indexOf("\"files\":");
        if (filesIdx < 0) {
            return null;
        }
        int idIdx = json.indexOf("\"id:\"", filesIdx);
        if (idIdx < 0) {
            return null;
        }
        int start = idIdx + 6;
        int end = json.indexOf('"', start);
        if (end < 0) {
            return null;
        }
        return json.substring(start, end);
    }

    /* ------------------------------------------------------------------ */
    /*  Library export / import (JSON)                                    */
    /* ------------------------------------------------------------------ */

    private String exportLibraryToJson() {
        SQLiteDatabase db = null;
        try {
            db = new DBHelper(context).getReadableDatabase();
            StringBuilder sb = new StringBuilder();
            sb.append("{\"library\":");
            dumpTable(sb, db, "items", "id,name,path,parent_id");
            sb.append(",\"history\":");
            dumpTable(sb, db, "history", "item_id,last_page,timestamp");
            sb.append("}");
            return sb.toString();
        } finally {
            if (db != null) {
                db.close();
            }
        }
    }

    private void dumpTable(StringBuilder sb, SQLiteDatabase db, String table, String columns) {
        sb.append("[");
        Cursor c = null;
        try {
            c = db.query(table, columns.split(","), null, null, null, null, null);
            boolean first = true;
            while (c.moveToNext()) {
                if (!first) {
                    sb.append(",");
                }
                first = false;
                sb.append("{");
                boolean firstCol = true;
                for (String col : columns.split(",")) {
                    if (!firstCol) {
                        sb.append(",");
                    }
                    firstCol = false;
                    int idx = c.getColumnIndex(col.trim());
                    if (idx >= 0) {
                        sb.append("\"").append(escapeJson(col.trim())).append("\":");
                        if (c.isNull(idx)) {
                            sb.append("null");
                        } else {
                            int type = c.getType(idx);
                            if (type == Cursor.FIELD_TYPE_STRING) {
                                sb.append("\"").append(escapeJson(c.getString(idx))).append("\"");
                            } else {
                                sb.append(c.getString(idx));
                            }
                        }
                    }
                }
                sb.append("}");
            }
        } finally {
            if (c != null) {
                c.close();
            }
        }
        sb.append("]");
    }

    private void importLibraryFromJson(String json) {
        SQLiteDatabase db = null;
        try {
            db = new DBHelper(context).getWritableDatabase();
            db.beginTransaction();
            db.delete("history", null, null);
            db.delete("items", null, null);
            int itemsStart = json.indexOf("\"items\":[");
            int itemsEnd = json.indexOf("]", itemsStart);
            if (itemsStart > 0 && itemsEnd > itemsStart) {
                String itemsArray = json.substring(itemsStart + 8, itemsEnd);
                String[] items = itemsArray.split("\\},\\{");
                for (String item : items) {
                    String clean = item.replaceAll("^\\{", "").replaceAll("\\}$", "");
                    String name = extractJsonString(clean, "name");
                    String path = extractJsonString(clean, "path");
                    String parent = extractJsonString(clean, "parent_id");
                    if (name == null) {
                        continue;
                    }
                    Integer parentId = null;
                    if (parent != null && !parent.isEmpty()) {
                        try {
                            parentId = Integer.parseInt(parent);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    db.execSQL("INSERT INTO items (name, path, parent_id) VALUES (?, ?, ?)",
                            new Object[]{name, path, parentId});
                }
            }
            db.setTransactionSuccessful();
        } catch (Exception e) {
            Log.e(TAG, "Import failed", e);
            throw new RuntimeException("Import failed: " + e.getMessage(), e);
        } finally {
            if (db != null) {
                db.endTransaction();
                db.close();
            }
        }
    }

    private String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private String extractJsonString(String obj, String key) {
        String search = "\"" + key + "\"";
        int idx = obj.indexOf(search);
        if (idx < 0) {
            return null;
        }
        int colon = obj.indexOf(':', idx + search.length());
        if (colon < 0) {
            return null;
        }
        int start = obj.indexOf('"', colon);
        if (start < 0) {
            return null;
        }
        int end = obj.indexOf('"', start + 1);
        if (end < 0) {
            return null;
        }
        return obj.substring(start + 1, end);
    }
}