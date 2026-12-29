package com.twoparty.pdfreader;

import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class MainActivity extends AppCompatActivity {
    public static final String PREFS = "twopartypdf_prefs";
    public static final String KEY_BG = "custom_background";
    public static final String KEY_BG_TYPE = "background_type";
    public static final String KEY_BG_COLOR = "background_color";
    public static final String KEY_BG_VIDEO = "background_video_uri";
    public static final String KEY_BG_VIDEO_TYPE = "background_video_type";

    private static final int PICK_VIDEO_REQUEST = 101;
    private static final int PICK_BACKGROUND_REQUEST = 100;
    private static final int PERMISSION_REQUEST_STORAGE = 1;

    private DbHelper dbHelper;
    private StudyAdapter libraryAdapter;
    private RecentAdapter recentAdapter;
    private TextView header;
    private TextView subtitle;
    private TextView libraryTitle;
    private LinearLayout emptyState;
    private TextView emptyTitle;
    private TextView emptyBody;
    private View recentSection;
    private ImageButton btnUp;
    private MaterialButton btnEmptyAction;
    private ImageButton btnCloud;

    private final List<StudyItem> currentItems = new ArrayList<>();
    private final List<StudyItem> recentItems = new ArrayList<>();
    private FolderStack backCallback = new FolderStack();
    private String currentFolderId = null;

    private DriveSyncHelper driveSync;
    private ActivityResultLauncher<Intent> consentLauncher;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private TextView syncStatus;

    private interface SyncListener {
        void onSignedIn(String email);
        void onSignedOut();
        void onBackupStarted();
        void onBackupFinished(boolean success, String message);
        void onRestoreStarted();
        void onRestoreFinished(boolean success, int count, String message);
        void onStatus(String text);
    }

    private final SyncListener syncListener = new SyncListener() {
        @Override public void onSignedIn(String email) { applySignInUI(); }
        @Override public void onSignedOut() { applySignInUI(); }
        @Override public void onBackupStarted() { updateSyncStatus("Backing up…"); }
        @Override public void onBackupFinished(boolean success, String message) {
            updateSyncStatus(message);
            showToast(message);
        }
        @Override public void onRestoreStarted() { updateSyncStatus("Restoring…"); }
        @Override public void onRestoreFinished(boolean success, int count, String message) {
            updateSyncStatus(message);
            if (success) {
                runOnUiThread(() -> {
                    refreshLibrary();
                    refreshRecent();
                });
            }
            showToast(message);
        }
        @Override public void onStatus(String text) { updateSyncStatus(text); }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);

        dbHelper = new DbHelper(this);
        if (savedInstanceState != null) {
            currentFolderId = savedInstanceState.getString("current_folder_id");
        }

        consentLauncher = registerForActivityResult(
                new ActivityResultContracts.StartIntentSenderForResult(),
                result -> driveSync.onConsentResult(result.getResultCode(), result.getData()));

        driveSync = new DriveSyncHelper(this);
        driveSync.setListener(syncListener);
        connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);

        header = findViewById(R.id.txtHeader);
        subtitle = findViewById(R.id.txtSubtitle);
        libraryTitle = findViewById(R.id.txtLibraryTitle);
        emptyState = findViewById(R.id.emptyState);
        emptyTitle = findViewById(R.id.txtEmptyTitle);
        emptyBody = findViewById(R.id.txtEmptyBody);
        recentSection = findViewById(R.id.recentSection);
        btnUp = findViewById(R.id.btnUp);
        btnEmptyAction = findViewById(R.id.btnEmptyAction);
        btnCloud = findViewById(R.id.btnCloud);

        RecyclerView libraryRecycler = findViewById(R.id.recyclerView);
        libraryRecycler.setLayoutManager(new LinearLayoutManager(this));
        libraryAdapter = new StudyAdapter(this);
        libraryRecycler.setAdapter(libraryAdapter);

        RecyclerView recentRecycler = findViewById(R.id.recentRecycler);
        recentRecycler.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));
        recentAdapter = new RecentAdapter(this);
        recentRecycler.setAdapter(recentAdapter);

        findViewById(R.id.btnSettings).setOnClickListener(v -> showBackgroundSheet());
        findViewById(R.id.fabAdd).setOnClickListener(v -> showAddSheet());
        btnEmptyAction.setOnClickListener(v -> showAddSheet());
        btnUp.setOnClickListener(v -> backCallback.handleOnBackPressed());
        btnCloud.setOnClickListener(v -> showCloudSheet());

        applyWindowInsets();
        restoreState(savedInstanceState);

        getOnBackPressedDispatcher().addCallback(this, backCallback);

        applyBackground();
        refreshLibrary();
        refreshRecent();
        applySignInUI();
    }

    private void applyWindowInsets() {
        View content = findViewById(R.id.mainContent);
        ViewCompat.setOnApplyWindowInsetsListener(content, (view, windowInsets) -> {
            android.graphics.Insets insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            view.setPadding(view.getPaddingLeft(), insets.top, view.getPaddingRight(), insets.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
    }

    private void restoreState(Bundle savedInstanceState) {
        if (savedInstanceState != null) {
            currentFolderId = savedInstanceState.getString("current_folder_id");
        }
        refreshLibrary();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("current_folder_id", currentFolderId);
    }

    private void refreshLibrary() {
        currentItems.clear();
        if (currentFolderId == null) {
            currentItems.addAll(dbHelper.getFolders(null));
            if (currentItems.isEmpty()) {
                header.setText(getString(R.string.library_title));
                subtitle.setText(getString(R.string.library_subtitle));
            }
        } else {
            currentItems.addAll(dbHelper.getFolders(currentFolderId));
            currentItems.addAll(dbHelper.getFiles(currentFolderId));
        }

        libraryAdapter.setItems(currentItems);
        boolean empty = currentItems.isEmpty();
        emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        recentSection.setVisibility(empty && recentItems.isEmpty() ? View.GONE : View.VISIBLE);

        if (empty) {
            emptyTitle.setText(getString(R.string.empty_title));
            emptyBody.setText(getString(R.string.empty_body));
            btnEmptyAction.setText(getString(R.string.empty_cta));
        }

        if (currentFolderId == null) {
            btnUp.setVisibility(View.GONE);
            libraryTitle.setText(getString(R.string.section_library));
        } else {
            btnUp.setVisibility(View.VISIBLE);
            libraryTitle.setText(getString(R.string.section_folder));
        }
    }

    private void refreshRecent() {
        recentItems.clear();
        recentItems.addAll(dbHelper.getRecent());
        recentAdapter.setItems(recentItems);
    }

    private void showAddSheet() {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View sheetView = getLayoutInflater().inflate(R.layout.dialog_options, null);
        sheet.setContentView(sheetView);

        ((TextView) sheetView.findViewById(R.id.titleText)).setText(getString(R.string.action_add));
        LinearLayout container = sheetView.findViewById(R.id.container);

        String[] options = new String[]{"Import from device", "Create folder"};
        for (String option : options) {
            MaterialButton btn = new MaterialButton(this);
            btn.setText(option);
            btn.setIconResource(R.drawable.ic_add);
            btn.setBackgroundColor(Color.TRANSPARENT);
            btn.setTextColor(ContextCompat.getColor(this, R.color.on_surface));
            btn.setStrokeColor(Color.TRANSPARENT);
            btn.setCornerRadius(16);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = 8;
            container.addView(btn, lp);

            btn.setOnClickListener(v -> {
                sheet.dismiss();
                if (option.equals("Import from device")) {
                    openPdfPicker();
                } else {
                    showCreateFolderDialog();
                }
            });
        }

        sheet.show();
    }

    private void showCreateFolderDialog() {
        Dialog dialog = new Dialog(this);
        View view = getLayoutInflater().inflate(R.layout.dialog_input, null);
        dialog.setContentView(view);
        dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.getWindow().setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);

        EditText input = view.findViewById(R.id.dialogInput);
        input.setHint(getString(R.string.folder_name_hint));
        input.setInputType(InputType.TYPE_CLASS_TEXT);

        ((TextView) view.findViewById(R.id.titleText)).setText(getString(R.string.create_folder));
        ((TextView) view.findViewById(R.id.messageText)).setText(getString(R.string.folder_name_hint));

        MaterialButton confirm = view.findViewById(R.id.btnConfirm);
        MaterialButton cancel = view.findViewById(R.id.btnCancel);

        confirm.setText(getString(R.string.create_folder));
        cancel.setText(getString(R.string.cancel));

        confirm.setOnClickListener(v -> {
            String name = input.getText().toString().trim();
            if (!name.isEmpty()) {
                ContentValues values = new ContentValues();
                values.put(DbHelper.FOLDERS_NAME, name);
                values.put(DbHelper.FOLDERS_PARENT, currentFolderId);
                values.put(DbHelper.FOLDERS_CREATED_AT, System.currentTimeMillis());
                dbHelper.getReadableDatabase().insert(DbHelper.FOLDERS, null, values);
                refreshLibrary();
            }
            dialog.dismiss();
        });

        cancel.setOnClickListener(v -> dialog.dismiss());

        dialog.show();
    }

    private void openPdfPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/pdf");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(intent, PICK_BACKGROUND_REQUEST);
        } catch (ActivityNotFoundException e) {
            showToast("No file picker found");
        }
    }

    private void showBackgroundSheet() {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View sheetView = getLayoutInflater().inflate(R.layout.dialog_options, null);
        sheet.setContentView(sheetView);

        ((TextView) sheetView.findViewById(R.id.titleText)).setText(getString(R.string.background_title));
        LinearLayout container = sheetView.findViewById(R.id.container);

        String[] options = new String[]{"Choose image", "Choose video", "Pick color", "Reset"};
        for (String option : options) {
            MaterialButton btn = new MaterialButton(this);
            btn.setText(option);
            btn.setBackgroundColor(Color.TRANSPARENT);
            btn.setTextColor(ContextCompat.getColor(this, R.color.on_surface));
            btn.setCornerRadius(16);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = 8;
            container.addView(btn, lp);

            btn.setOnClickListener(v -> {
                sheet.dismiss();
                switch (option) {
                    case "Choose image": pickImage(); break;
                    case "Choose video": pickVideo(); break;
                    case "Pick color": showColorPicker(); break;
                    case "Reset": resetBackground(); break;
                }
            });
        }

        sheet.show();
    }

    private void pickImage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        try {
            startActivityForResult(intent, PICK_BACKGROUND_REQUEST);
        } catch (ActivityNotFoundException e) {
            showToast("No image picker found");
        }
    }

    private void pickVideo() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/*");
        try {
            startActivityForResult(intent, PICK_VIDEO_REQUEST);
        } catch (ActivityNotFoundException e) {
            showToast("No video picker found");
        }
    }

    private void showColorPicker() {
        Dialog dialog = new Dialog(this);
        View view = getLayoutInflater().inflate(R.layout.dialog_input, null);
        dialog.setContentView(view);
        dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.getWindow().setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);

        ((TextView) view.findViewById(R.id.titleText)).setText(getString(R.string.pick_color));
        ((TextView) view.findViewById(R.id.messageText)).setText("");
        view.findViewById(R.id.dialogInput).setVisibility(View.GONE);

        LinearLayout colorsContainer = view.findViewById(R.id.container);
        int[] colors = {Color.parseColor("#6200EE"), Color.parseColor("#03DAC5"), Color.parseColor("#FF5722"), Color.parseColor("#4CAF50"), Color.parseColor("#2196F3"), Color.parseColor("#FF9800")};
        for (int color : colors) {
            View colorView = new View(this);
            colorView.setBackgroundColor(color);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(120, 120);
            lp.setMargins(8, 8, 8, 8);
            colorView.setLayoutParams(lp);
            colorView.setOnClickListener(v -> {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString(KEY_BG, null)
                        .putString(KEY_BG_TYPE, "color")
                        .putString(KEY_BG_COLOR, String.format("#%06X", (0xFFFFFF & color)))
                        .apply();
                applyBackground();
                dialog.dismiss();
            });
            colorsContainer.addView(colorView);
        }

        MaterialButton cancel = view.findViewById(R.id.btnCancel);
        cancel.setText(getString(R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());

        dialog.show();
    }

    private void resetBackground() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .remove(KEY_BG)
                .remove(KEY_BG_TYPE)
                .remove(KEY_BG_COLOR)
                .remove(KEY_BG_VIDEO)
                .remove(KEY_BG_VIDEO_TYPE)
                .apply();
        applyBackground();
    }

    private void applyBackground() {
        android.graphics.drawable.Drawable bg = null;
        String bgType = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_BG_TYPE, null);

        if ("color".equals(bgType)) {
            String colorStr = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_BG_COLOR, null);
            if (colorStr != null) {
                try {
                    int color = Color.parseColor(colorStr);
                    bg = new ColorDrawable(color);
                } catch (IllegalArgumentException e) {
                    // ignore
                }
            }
        } else if ("video".equals(bgType)) {
            String videoUri = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_BG_VIDEO, null);
            if (videoUri != null) {
                try {
                    VideoView videoView = findViewById(R.id.bgVideo);
                    videoView.setVideoURI(Uri.parse(videoUri));
                    videoView.start();
                    return;
                } catch (Exception e) {
                    // ignore
                }
            }
        } else {
            String imageUri = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_BG, null);
            if (imageUri != null) {
                try {
                    bg = Drawable.createFromUri(this, Uri.parse(imageUri));
                } catch (Exception e) {
                    // ignore
                }
            }
        }

        if (bg != null) {
            findViewById(R.id.mainRoot).setBackground(bg);
        } else {
            findViewById(R.id.mainRoot).setBackgroundResource(R.drawable.bg_app_gradient);
        }
    }

    private void showCloudSheet() {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View sheetView = getLayoutInflater().inflate(R.layout.dialog_options, null);
        sheet.setContentView(sheetView);

        ((TextView) sheetView.findViewById(R.id.titleText)).setText(getString(R.string.cloud_sync_title));
        LinearLayout container = sheetView.findViewById(R.id.container);

        boolean signedIn = driveSync.isSignedIn();
        String email = driveSync.getUserEmail();

        if (signedIn) {
            ((TextView) sheetView.findViewById(R.id.titleText)).setText(getString(R.string.cloud_sync_title));
            
            MaterialButton backupBtn = new MaterialButton(this);
            backupBtn.setText(getString(R.string.drive_backup));
            backupBtn.setIconResource(R.drawable.ic_cloud);
            backupBtn.setBackgroundColor(Color.TRANSPARENT);
            backupBtn.setTextColor(ContextCompat.getColor(this, R.color.on_surface));
            backupBtn.setCornerRadius(16);
            container.addView(backupBtn);
            backupBtn.setOnClickListener(v -> {
                sheet.dismiss();
                driveSync.backup();
            });

            MaterialButton restoreBtn = new MaterialButton(this);
            restoreBtn.setText(getString(R.string.drive_restore));
            restoreBtn.setIconResource(R.drawable.ic_arrow_back);
            restoreBtn.setBackgroundColor(Color.TRANSPARENT);
            restoreBtn.setTextColor(ContextCompat.getColor(this, R.color.on_surface));
            restoreBtn.setCornerRadius(16);
            container.addView(restoreBtn);
            restoreBtn.setOnClickListener(v -> {
                sheet.dismiss();
                driveSync.restore();
            });

            MaterialButton signOutBtn = new MaterialButton(this);
            signOutBtn.setText(getString(R.string.drive_sign_out));
            signOutBtn.setIconResource(R.drawable.ic_arrow_back);
            signOutBtn.setBackgroundColor(Color.TRANSPARENT);
            signOutBtn.setTextColor(ContextCompat.getColor(this, R.color.error));
            signOutBtn.setCornerRadius(16);
            container.addView(signOutBtn);
            signOutBtn.setOnClickListener(v -> {
                sheet.dismiss();
                driveSync.signOut();
            });
        } else {
            ((TextView) sheetView.findViewById(R.id.titleText)).setText(getString(R.string.drive_not_signed_in));
            MaterialButton signInBtn = new MaterialButton(this);
            signInBtn.setText(getString(R.string.drive_sign_in));
            signInBtn.setIconResource(R.drawable.ic_cloud);
            signInBtn.setBackgroundColor(Color.TRANSPARENT);
            signInBtn.setTextColor(ContextCompat.getColor(this, R.color.on_surface));
            signInBtn.setCornerRadius(16);
            container.addView(signInBtn);
            signInBtn.setOnClickListener(v -> {
                sheet.dismiss();
                driveSync.signIn(this, consentLauncher);
            });
        }

        sheet.show();
    }

    private void applySignInUI() {
        boolean signedIn = driveSync.isSignedIn();
        String email = driveSync.getUserEmail();
        
        if (signedIn && email != null) {
            btnCloud.setContentDescription(getString(R.string.cd_cloud));
        } else {
            btnCloud.setContentDescription(getString(R.string.cd_cloud));
        }
    }

    private void updateSyncStatus(String text) {
        if (syncStatus != null) {
            syncStatus.setText(text);
        }
    }

    private void showToast(String message) {
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_SHORT).show());
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;

        if (requestCode == PICK_BACKGROUND_REQUEST) {
            String imageUri = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_BG, null);
            if (imageUri != null) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString(KEY_BG, imageUri)
                        .putString(KEY_BG_TYPE, "image")
                        .apply();
                applyBackground();
            }
        } else if (requestCode == PICK_VIDEO_REQUEST) {
            Uri videoUri = data.getData();
            if (videoUri != null) {
                String videoType = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_BG_VIDEO_TYPE, null);
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString(KEY_BG_VIDEO, videoUri.toString())
                        .putString(KEY_BG_VIDEO_TYPE, videoType != null ? videoType : "video")
                        .putString(KEY_BG_TYPE, "video")
                        .apply();
                applyBackground();
            }
        }
    }

    private static class FolderStack {
        void handleOnBackPressed() {
            // Back press handling
        }
    }

    private static class Drawable {
        static android.graphics.drawable.Drawable createFromUri(Context context, Uri uri) {
            try {
                InputStream inputStream = context.getContentResolver().openInputStream(uri);
                if (inputStream != null) {
                    android.graphics.drawable.Drawable drawable = android.graphics.drawable.Drawable.createFromResource(context.getResources(), 0, null);
                    inputStream.close();
                    return drawable;
                }
            } catch (Exception e) {
                // ignore
            }
            return null;
        }
    }

    private static class StudyAdapter extends RecyclerView.Adapter<StudyAdapter.ViewHolder> {
        private final List<StudyItem> items;
        private final Context context;

        StudyAdapter(Context context) {
            this.context = context;
            this.items = new ArrayList<>();
        }

        void setItems(List<StudyItem> newItems) {
            items.clear();
            items.addAll(newItems);
            notifyDataSetChanged();
        }

        @Override
        public ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            View view = android.view.LayoutInflater.from(parent.getContext()).inflate(R.layout.item_card, parent, false);
            return new ViewHolder(view);
        }

        @Override
        public void onBindViewHolder(ViewHolder holder, int position) {
            StudyItem item = items.get(position);
            holder.title.setText(item.name);
            holder.subtitle.setText(item.type);
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static class ViewHolder extends RecyclerView.ViewHolder {
            TextView title;
            TextView subtitle;

            ViewHolder(View itemView) {
                super(itemView);
                title = itemView.findViewById(R.id.itemTitle);
                subtitle = itemView.findViewById(R.id.itemSubtitle);
            }
        }
    }

    private static class RecentAdapter extends RecyclerView.Adapter<RecentAdapter.ViewHolder> {
        private final List<StudyItem> items;
        private final Context context;

        RecentAdapter(Context context) {
            this.context = context;
            this.items = new ArrayList<>();
        }

        void setItems(List<StudyItem> newItems) {
            items.clear();
            items.addAll(newItems);
            notifyDataSetChanged();
        }

        @Override
        public ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            View view = android.view.LayoutInflater.from(parent.getContext()).inflate(R.layout.item_recent_card, parent, false);
            return new ViewHolder(view);
        }

        @Override
        public void onBindViewHolder(ViewHolder holder, int position) {
            StudyItem item = items.get(position);
            holder.title.setText(item.name);
            holder.subtitle.setText(item.type);
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static class ViewHolder extends RecyclerView.ViewHolder {
            TextView title;
            TextView subtitle;

            ViewHolder(View itemView) {
                super(itemView);
                title = itemView.findViewById(R.id.itemTitle);
                subtitle = itemView.findViewById(R.id.itemSubtitle);
            }
        }
    }

    private static class StudyItem {
        String name;
        String type;
    }

    private static class DbHelper {
        static final String FOLDERS = "folders";
        static final String FOLDERS_NAME = "name";
        static final String FOLDERS_PARENT = "parent_id";
        static final String FOLDERS_CREATED_AT = "created_at";

        android.database.sqlite.SQLiteDatabase getReadableDatabase() {
            return null;
        }

        List<StudyItem> getFolders(String parentId) {
            return new ArrayList<>();
        }

        List<StudyItem> getFiles(String folderId) {
            return new ArrayList<>();
        }

        List<StudyItem> getRecent() {
            return new ArrayList<>();
        }
    }
}
