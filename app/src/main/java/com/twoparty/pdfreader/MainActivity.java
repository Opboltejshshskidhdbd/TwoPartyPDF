package com.twoparty.pdfreader;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.List;
import java.util.Stack;

public class MainActivity extends AppCompatActivity {
    private static final int PICK_PDF_FILE = 2;
    private static final int PICK_BACKGROUND_FILE = 3;
    private DBHelper dbHelper;
    private RecyclerView recyclerView;
    private RecyclerView recentRecyclerView;
    private StudyAdapter adapter;
    private RecentAdapter recentAdapter;
    private int currentFolderId = 0;
    private Stack<Integer> folderHistory = new Stack<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 100);
        }

        dbHelper = new DBHelper(this);
        
        recyclerView = findViewById(R.id.recyclerView);
        recyclerView.setLayoutManager(new LinearLayoutManager(this));

        recentRecyclerView = findViewById(R.id.recentRecyclerView);
        recentRecyclerView.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));

        findViewById(R.id.fabAdd).setOnClickListener(v -> showAddOptionsDialog());
        findViewById(R.id.btnSettings).setOnClickListener(v -> showBackgroundSettingsDialog());
        applyBackground();
        updateUI();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyBackground();
        updateUI();
    }

    private void applyBackground() {
        BackgroundUtils.apply(
            this,
            findViewById(R.id.mainRoot),
            (ImageView) findViewById(R.id.customBackgroundImage),
            (VideoView) findViewById(R.id.customBackgroundVideo),
            findViewById(R.id.backgroundSoftOverlay),
            false
        );
    }

    private void showBackgroundSettingsDialog() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_background_settings, null);
        builder.setView(dialogView);

        AlertDialog dialog = builder.create();
        SharedPreferences prefs = getSharedPreferences(BackgroundUtils.PREFS_NAME, MODE_PRIVATE);
        CheckBox checkSamePdfBackground = dialogView.findViewById(R.id.checkSamePdfBackground);
        checkSamePdfBackground.setChecked(prefs.getBoolean(BackgroundUtils.KEY_USE_SAME_PDF_BACKGROUND, false));
        checkSamePdfBackground.setOnCheckedChangeListener((buttonView, isChecked) ->
            prefs.edit().putBoolean(BackgroundUtils.KEY_USE_SAME_PDF_BACKGROUND, isChecked).apply()
        );

        dialogView.findViewById(R.id.btnThemeDefault).setOnClickListener(v -> saveTheme(BackgroundUtils.THEME_DEFAULT, dialog));
        dialogView.findViewById(R.id.btnThemeAnime).setOnClickListener(v -> saveTheme(BackgroundUtils.THEME_ANIME, dialog));
        dialogView.findViewById(R.id.btnThemeAurora).setOnClickListener(v -> saveTheme(BackgroundUtils.THEME_AURORA, dialog));
        dialogView.findViewById(R.id.btnThemeOcean).setOnClickListener(v -> saveTheme(BackgroundUtils.THEME_OCEAN, dialog));
        dialogView.findViewById(R.id.btnPickWallpaper).setOnClickListener(v -> {
            dialog.dismiss();
            openBackgroundPicker();
        });

        dialog.show();
    }

    private void saveTheme(String theme, AlertDialog dialog) {
        getSharedPreferences(BackgroundUtils.PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putString(BackgroundUtils.KEY_THEME, theme)
            .apply();
        applyBackground();
        Toast.makeText(this, "Theme applied ✨", Toast.LENGTH_SHORT).show();
        dialog.dismiss();
    }

    private void openBackgroundPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
        startActivityForResult(intent, PICK_BACKGROUND_FILE);
    }

    // --- CLEAN CUSTOM OPTIONS DIALOG (NO MORE PX/SP CRASH) ---
    public void showOptionsDialog(StudyItem item) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_options, null);
        builder.setView(dialogView);

        AlertDialog dialog = builder.create();

        TextView title = dialogView.findViewById(R.id.dialogTitle);
        TextView btnRename = dialogView.findViewById(R.id.btnRename);
        TextView btnDelete = dialogView.findViewById(R.id.btnDelete);

        title.setText(item.name);

        btnRename.setOnClickListener(v -> {
            dialog.dismiss();
            showRenameDialog(item);
        });

        btnDelete.setOnClickListener(v -> {
            dialog.dismiss();
            showDeleteConfirm(item.id);
        });

        dialog.show();
    }

    // --- FIXED RENAME WITH VALIDATION & XML PADDING ---
    private void showRenameDialog(StudyItem item) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle("✏️ Rename Item");

        View view = LayoutInflater.from(this).inflate(R.layout.dialog_input, null);
        final EditText input = view.findViewById(R.id.dialogEditText);
        input.setText(item.name);
        input.setHint("Enter new name...");
        builder.setView(view);

        builder.setPositiveButton("Save", (d, w) -> {
            String newName = input.getText().toString().trim();
            if (TextUtils.isEmpty(newName)) {
                Toast.makeText(MainActivity.this, "Name cannot be empty! ❌", Toast.LENGTH_SHORT).show();
            } else {
                dbHelper.updateItemName(item.id, newName);
                updateUI();
                Toast.makeText(MainActivity.this, "Renamed successfully! 👍", Toast.LENGTH_SHORT).show();
            }
        });
        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    private void showDeleteConfirm(int id) {
        new AlertDialog.Builder(this)
            .setTitle("⚠️ Delete Confirmation")
            .setMessage("Kya aap sach me isko delete karna chahte hain?")
            .setPositiveButton("Yes, Delete", (d, w) -> {
                dbHelper.deleteItem(id);
                updateUI();
                Toast.makeText(MainActivity.this, "Item Deleted! 🗑️", Toast.LENGTH_SHORT).show();
            })
            .setNegativeButton("No", null)
            .show();
    }

    // --- MODERN ACTION CHOICE DIALOG ---
    private void showAddOptionsDialog() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_add_options, null);
        builder.setView(dialogView);

        AlertDialog dialog = builder.create();
        TextView btnCreateFolder = dialogView.findViewById(R.id.btnCreateFolder);
        TextView btnAddPdf = dialogView.findViewById(R.id.btnAddPdf);

        btnCreateFolder.setOnClickListener(v -> {
            dialog.dismiss();
            showCreateFolderDialog();
        });

        btnAddPdf.setOnClickListener(v -> {
            dialog.dismiss();
            openFilePicker();
        });

        dialog.show();
    }

    private void openFilePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/pdf");
        startActivityForResult(intent, PICK_PDF_FILE);
    }

    // --- FIXED FOLDER CREATION WITH XML PADDING ---
    private void showCreateFolderDialog() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_create_folder, null);
        final EditText input = view.findViewById(R.id.folderNameInput);
        TextView btnCancel = view.findViewById(R.id.btnCancelFolder);
        TextView btnCreate = view.findViewById(R.id.btnCreateFolderConfirm);
        builder.setView(view);

        AlertDialog dialog = builder.create();

        btnCancel.setOnClickListener(v -> dialog.dismiss());
        btnCreate.setOnClickListener(v -> {
            String folderName = input.getText().toString().trim();
            if (TextUtils.isEmpty(folderName)) {
                Toast.makeText(MainActivity.this, "Khaali folder nahi ban sakta! ❌", Toast.LENGTH_LONG).show();
            } else {
                dbHelper.insertItem(folderName, null, currentFolderId);
                updateUI();
                Toast.makeText(MainActivity.this, "Folder ready! 🚀", Toast.LENGTH_SHORT).show();
                dialog.dismiss();
            }
        });

        dialog.show();
    }

    public void openFolder(int id, String name) {
        folderHistory.push(currentFolderId);
        currentFolderId = id;
        updateUI();
    }

    public void updateUI() {
        List<StudyItem> items = dbHelper.getItemsInFolder(currentFolderId);
        if (adapter == null) {
            adapter = new StudyAdapter(this, items);
            recyclerView.setAdapter(adapter);
        } else {
            adapter.updateData(items);
        }

        List<StudyItem> recentItems = dbHelper.getRecentItems();
        if (recentItems.isEmpty()) {
            findViewById(R.id.recentTitle).setVisibility(View.GONE);
            recentRecyclerView.setVisibility(View.GONE);
        } else {
            findViewById(R.id.recentTitle).setVisibility(View.VISIBLE);
            recentRecyclerView.setVisibility(View.VISIBLE);
            
            recentAdapter = new RecentAdapter(this, recentItems, dbHelper);
            recentRecyclerView.setAdapter(recentAdapter);
        }
    }

    @Override
    public void onBackPressed() {
        if (!folderHistory.isEmpty()) { 
            currentFolderId = folderHistory.pop();
            updateUI();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            return;
        }

        Uri uri = data.getData();
        if (uri == null) {
            return;
        }

        if (requestCode == PICK_BACKGROUND_FILE) {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            String mimeType = getContentResolver().getType(uri);
            boolean isVideo = mimeType != null && mimeType.startsWith("video/");
            getSharedPreferences(BackgroundUtils.PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(BackgroundUtils.KEY_THEME, BackgroundUtils.THEME_CUSTOM)
                .putString(BackgroundUtils.KEY_CUSTOM_URI, uri.toString())
                .putBoolean(BackgroundUtils.KEY_CUSTOM_IS_VIDEO, isVideo)
                .apply();
            applyBackground();
            Toast.makeText(this, "Custom wallpaper applied ✨", Toast.LENGTH_SHORT).show();
            return;
        }

        if (requestCode == PICK_PDF_FILE) {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);

            String fileName = "Unknown Book";
            Cursor cursor = getContentResolver().query(uri, null, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index != -1) fileName = cursor.getString(index);
                cursor.close();
            }

            dbHelper.insertItem(fileName, uri.toString(), currentFolderId);
            updateUI();
        }
    }
}