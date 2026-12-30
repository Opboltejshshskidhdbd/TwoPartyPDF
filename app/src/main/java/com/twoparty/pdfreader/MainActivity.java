package com.twoparty.pdfreader;

import androidx.appcompat.app.AlertDialog;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.IntentSenderRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInStatusCodes;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.tasks.Task;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Set;

/**
 * Library screen: folders, books, recently read and background settings.
 */
public class MainActivity extends AppCompatActivity implements StudyAdapter.Listener, RecentAdapter.Listener {

    private static final String TAG = "MainActivity";
    private static final String STATE_FOLDER_ID = "state_folder_id";
    private static final String STATE_FOLDER_NAME = "state_folder_name";
    private static final String STATE_FOLDER_STACK = "state_folder_stack";
    private static final String STATE_NAME_STACK = "state_name_stack";

    private DBHelper dbHelper;
    private StudyAdapter libraryAdapter;
    private RecentAdapter recentAdapter;

    private TextView header;
    private TextView subtitle;
    private TextView libraryTitle;
    private TextView emptyTitle;
    private TextView emptyBody;
    private View emptyState;
    private View recentSection;
    private ImageButton btnUp;
    private MaterialButton btnEmptyAction;

    private final Deque<Integer> folderStack = new ArrayDeque<>();
    private final Deque<String> folderNameStack = new ArrayDeque<>();
    private int currentFolderId = 0;
    private String currentFolderName = "";

    private ActivityResultLauncher<String[]> pdfPicker;
    private ActivityResultLauncher<String[]> wallpaperPicker;
    private ActivityResultLauncher<Intent> signInLauncher;
    private ActivityResultLauncher<IntentSenderRequest> consentLauncher;

    private DriveSyncHelper driveSync;
    private ImageButton btnCloud;
    private TextView cloudStatus;
    private MaterialButton btnCloudSignIn;
    private int pendingCloudAction;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private String cloudSyncStatus;

    private static final int CLOUD_NONE = 0;
    private static final int CLOUD_BACKUP = 1;
    private static final int CLOUD_RESTORE = 2;

    private SharedPreferences prefs;
    private static final String PREFS_NAME = "twopartypdf_prefs";
    private static final String KEY_ONBOARDING_DONE = "onboarding_done";

    // F5: Bulk select state lives in StudyAdapter; these mirror it for the action bar.
    private View bulkActionBar;
    private TextView bulkSelectedCount;
    private View fabAdd;

    private final OnBackPressedCallback backCallback = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            if (!folderStack.isEmpty()) {
                currentFolderId = folderStack.pop();
                currentFolderName = folderNameStack.isEmpty() ? "" : folderNameStack.pop();
                refreshLibrary();
                refreshRecent();
            } else {
                setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);

        dbHelper = new DBHelper(this);

        pdfPicker = registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
            if (uri == null) {
                return;
            }
            persistReadPermission(uri);
            addPdfToLibrary(uri);
        });

        wallpaperPicker = registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
            if (uri == null) {
                return;
            }
            persistReadPermission(uri);
            String mimeType = getContentResolver().getType(uri);
            boolean isVideo = mimeType != null && mimeType.startsWith("video/");
            BackgroundUtils.setCustomWallpaper(this, uri, isVideo);
            applyBackground();
            toast(getString(R.string.toast_wallpaper_applied));
        });

        signInLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getData() == null) {
                        pendingCloudAction = CLOUD_NONE;
                        toast(getString(result.getResultCode() == Activity.RESULT_CANCELED
                                ? R.string.drive_sign_in_cancelled
                                : R.string.drive_sign_in_no_account));
                        return;
                    }
                    try {
                        Task<GoogleSignInAccount> signInTask =
                                GoogleSignIn.getSignedInAccountFromIntent(result.getData());
                        if (!signInTask.isSuccessful()) {
                            Exception signInError = signInTask.getException();
                            if (signInError instanceof ApiException
                                    && ((ApiException) signInError).getStatusCode()
                                    == GoogleSignInStatusCodes.SIGN_IN_CANCELLED) {
                                pendingCloudAction = CLOUD_NONE;
                                toast(getString(R.string.drive_sign_in_cancelled));
                                return;
                            }
                            throw signInError != null
                                    ? signInError
                                    : new IllegalStateException("Google Sign-In failed without an error");
                        }
                        GoogleSignInAccount acct = signInTask.getResult();
                        if (acct == null) {
                            pendingCloudAction = CLOUD_NONE;
                            toast(getString(R.string.drive_sign_in_no_account));
                            return;
                        }
                        driveSync.setListener(syncListener);
                        String accountName = acct.getAccount() != null && acct.getAccount().name != null
                                ? acct.getAccount().name
                                : acct.getEmail();
                        updateSignInUI(true, accountName);
                        toast(getString(R.string.signed_in_as, accountName));
                        runPendingCloudAction();
                    } catch (Exception e) {
                        pendingCloudAction = CLOUD_NONE;
                        String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                        if (e instanceof ApiException) {
                            ApiException apiException = (ApiException) e;
                            String statusMessage = apiException.getStatus().getStatusMessage();
                            if (statusMessage == null || statusMessage.trim().isEmpty()) {
                                statusMessage = error;
                            }
                            error = getString(R.string.drive_sign_in_status,
                                    apiException.getStatusCode(), statusMessage);
                        }
                        Toast.makeText(MainActivity.this,
                                getString(R.string.drive_sign_in_failed, error), Toast.LENGTH_LONG).show();
                    }
                });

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
        fabAdd = findViewById(R.id.fabAdd);
        fabAdd.setOnClickListener(v -> showAddSheet());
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

        // F1: Show onboarding on first launch
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (!prefs.getBoolean(KEY_ONBOARDING_DONE, false)) {
            showOnboarding();
        }

        // F5: Initialize bulk action bar
        bulkActionBar = findViewById(R.id.bulkActionBar);
        bulkSelectedCount = findViewById(R.id.txtBulkSelectedCount);
        if (bulkActionBar != null) {
            bulkActionBar.setVisibility(View.GONE);
        }

        View btnBulkDelete = findViewById(R.id.btnBulkDelete);
        View btnBulkCancel = findViewById(R.id.btnBulkCancel);
        if (btnBulkDelete != null) {
            btnBulkDelete.setOnClickListener(v -> showBulkDeleteDialog());
        }
        if (btnBulkCancel != null) {
            btnBulkCancel.setOnClickListener(v -> exitSelectionMode());
        }
    }

    private void applyWindowInsets() {
        View content = findViewById(R.id.mainContent);
        ViewCompat.setOnApplyWindowInsetsListener(content, (view, windowInsets) -> {
            Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
    }

    private void restoreState(Bundle savedInstanceState) {
        if (savedInstanceState == null) {
            return;
        }
        currentFolderId = savedInstanceState.getInt(STATE_FOLDER_ID, 0);
        currentFolderName = savedInstanceState.getString(STATE_FOLDER_NAME, "");
        int[] ids = savedInstanceState.getIntArray(STATE_FOLDER_STACK);
        String[] names = savedInstanceState.getStringArray(STATE_NAME_STACK);
        if (ids != null) {
            for (int id : ids) {
                folderStack.push(id);
            }
        }
        if (names != null) {
            for (String name : names) {
                folderNameStack.push(name);
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_FOLDER_ID, currentFolderId);
        outState.putString(STATE_FOLDER_NAME, currentFolderName);
        int[] stackArray = new int[folderStack.size()];
        int si = 0;
        for (int id : folderStack) {
            stackArray[si++] = id;
        }
        outState.putIntArray(STATE_FOLDER_STACK, stackArray);
        outState.putStringArray(STATE_NAME_STACK, folderNameStack.toArray(new String[0]));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshLibrary();
        refreshRecent();
        syncWhenOnline();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (connectivityManager == null || networkCallback != null) {
            return;
        }
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                runOnUiThread(MainActivity.this::syncWhenOnline);
            }

            @Override
            public void onCapabilitiesChanged(@NonNull Network network,
                                              @NonNull NetworkCapabilities capabilities) {
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    runOnUiThread(MainActivity.this::syncWhenOnline);
                }
            }
        };
        try {
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
        } catch (RuntimeException e) {
            networkCallback = null;
            Log.w(TAG, "Could not monitor network changes for Drive sync", e);
        }
    }

    @Override
    protected void onStop() {
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (RuntimeException e) {
                Log.w(TAG, "Could not unregister the Drive sync network callback", e);
            }
            networkCallback = null;
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (dbHelper != null) {
            dbHelper.close();
        }
        super.onDestroy();
    }

    private void refreshLibrary() {
        List<StudyItem> items = dbHelper.getItemsInFolder(currentFolderId);
        libraryAdapter.submitList(items);

        boolean insideFolder = currentFolderId != 0;
        header.setText(insideFolder ? currentFolderName : getString(R.string.library_title));
        String headerSubtitle = insideFolder ? buildBreadcrumb() : getString(R.string.library_subtitle);
        if (!insideFolder && cloudSyncStatus != null) {
            headerSubtitle += "\n" + cloudSyncStatus;
        }
        subtitle.setText(headerSubtitle);
        libraryTitle.setText(R.string.section_library);
        btnUp.setVisibility(insideFolder ? View.VISIBLE : View.GONE);
        backCallback.setEnabled(insideFolder);

        boolean empty = items.isEmpty();
        emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        findViewById(R.id.recyclerView).setVisibility(empty ? View.GONE : View.VISIBLE);
        if (empty) {
            emptyTitle.setText(insideFolder ? R.string.folder_empty_title : R.string.empty_title);
            emptyBody.setText(insideFolder ? R.string.folder_empty_body : R.string.empty_body);
            btnEmptyAction.setText(insideFolder ? R.string.action_add : R.string.empty_cta);
        }
    }

    private void refreshRecent() {
        List<StudyItem> recent = dbHelper.getRecentItems();
        recentAdapter.submitList(recent);
        recentSection.setVisibility(recent.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private String buildBreadcrumb() {
        return getString(R.string.library_title) + " " + getString(R.string.breadcrumb_separator) + " " + currentFolderName;
    }

    @Override
    public void onOpen(StudyItem item) {
        if (item.isFolder()) {
            folderStack.push(currentFolderId);
            folderNameStack.push(currentFolderName);
            currentFolderId = item.getId();
            currentFolderName = item.getName();
            refreshLibrary();
        } else {
            openPdf(item);
        }
    }

    @Override
    public void onMore(StudyItem item, View anchor) {
        showItemOptionsSheet(item);
    }

    @Override
    public void onLongPress(StudyItem item) {
        // F5: A long press starts (or continues) multi-select; the adapter owns the state.
        if (!libraryAdapter.isSelecting()) {
            libraryAdapter.setSelecting(true);
            setBulkBarVisible(true);
        }
        int position = positionOf(item);
        if (position < 0) {
            return;
        }
        libraryAdapter.toggle(position);
        updateBulkActionBar();

        if (libraryAdapter.selectedCount() == 0) {
            exitSelectionMode();
        }
    }

    /** Resolves a row index without re-querying the database. */
    private int positionOf(StudyItem item) {
        List<StudyItem> items = dbHelper.getItemsInFolder(currentFolderId);
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).getId() == item.getId()) {
                return i;
            }
        }
        return RecyclerView.NO_POSITION;
    }

    private void setBulkBarVisible(boolean visible) {
        if (bulkActionBar != null) {
            bulkActionBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        // The FAB would sit underneath the bar, so hide it while selecting.
        if (fabAdd != null) {
            fabAdd.setVisibility(visible ? View.GONE : View.VISIBLE);
        }
    }

    private void updateBulkActionBar() {
        if (bulkSelectedCount != null) {
            bulkSelectedCount.setText(
                    getString(R.string.bulk_selected_count, libraryAdapter.selectedCount()));
        }
    }

    private void exitSelectionMode() {
        libraryAdapter.setSelecting(false);
        setBulkBarVisible(false);
        updateBulkActionBar();
    }

    private void showBulkDeleteDialog() {
        final Set<Integer> ids = libraryAdapter.selectedIds();
        if (ids.isEmpty()) {
            return;
        }

        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.bulk_confirm_delete, ids.size()))
                .setMessage(R.string.bulk_confirm_message)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_delete, (dialog, which) -> {
                    for (Integer itemId : ids) {
                        dbHelper.deleteItemRecursive(itemId);
                    }
                    exitSelectionMode();
                    refreshLibrary();
                    refreshRecent();
                    toast(getString(R.string.toast_bulk_deleted, ids.size()));
                    syncAfterLocalChange();
                })
                .show();
    }

    @Override
    public void onInfo(StudyItem item) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.pdf_info_title)
                .setMessage(getString(R.string.pdf_info_name, item.getName()))
                .setPositiveButton(R.string.action_cancel, null)
                .show();
    }

    private void openPdf(StudyItem item) {
        if (item.getPath() == null) {
            return;
        }
        Uri uri = Uri.parse(item.getPath());
        if (!ThumbnailUtils.canOpen(this, uri)) {
            toast(getString(R.string.error_file_unavailable));
            return;
        }
        Intent intent = new Intent(this, PdfViewActivity.class);
        intent.putExtra(PdfViewActivity.EXTRA_PDF_URI, uri);
        intent.putExtra(PdfViewActivity.EXTRA_ITEM_ID, item.getId());
        intent.putExtra(PdfViewActivity.EXTRA_TITLE, item.getName());
        startActivity(intent);
    }

    private void addPdfToLibrary(Uri uri) {
        String name = displayName(uri);
        if (name == null || name.trim().isEmpty()) {
            name = uri.getLastPathSegment();
        }
        dbHelper.insertItem(name, uri.toString(), currentFolderId);
        refreshLibrary();
        toast(getString(R.string.toast_pdf_added, name));
        syncAfterLocalChange();
    }

    private String displayName(Uri uri) {
        String name = null;
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    name = cursor.getString(index);
                }
            }
        } catch (RuntimeException ignored) {
            // fall back to the last path segment
        }
        return name;
    }

    private void persistReadPermission(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (RuntimeException ignored) {
            // the grant is not persistable, the session still works
        }
    }

    // F1: Onboarding flow
    private void showOnboarding() {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View view = LayoutInflater.from(this).inflate(R.layout.sheet_onboarding, null);
        sheet.setContentView(view);

        TextView titleView = view.findViewById(R.id.txtOnboardingTitle);
        TextView bodyView = view.findViewById(R.id.txtOnboardingBody);
        MaterialButton nextButton = view.findViewById(R.id.btnOnboardingNext);
        MaterialButton skipButton = view.findViewById(R.id.btnOnboardingSkip);

        final int[] step = {0};
        String[] titles = {
            getString(R.string.onboarding_step1_title),
            getString(R.string.onboarding_step2_title),
            getString(R.string.onboarding_step3_title)
        };
        String[] bodies = {
            getString(R.string.onboarding_step1_body),
            getString(R.string.onboarding_step2_body),
            getString(R.string.onboarding_step3_body)
        };

        titleView.setText(titles[0]);
        bodyView.setText(bodies[0]);

        nextButton.setOnClickListener(v -> {
            step[0]++;
            if (step[0] < titles.length) {
                titleView.setText(titles[step[0]]);
                bodyView.setText(bodies[step[0]]);
                if (step[0] == titles.length - 1) {
                    nextButton.setText(R.string.onboarding_get_started);
                }
            } else {
                completeOnboarding();
                sheet.dismiss();
            }
        });

        skipButton.setOnClickListener(v -> {
            completeOnboarding();
            sheet.dismiss();
        });

        sheet.show();
    }

    private void completeOnboarding() {
        prefs.edit().putBoolean(KEY_ONBOARDING_DONE, true).apply();
    }

    private void showAddSheet() {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View view = LayoutInflater.from(this).inflate(R.layout.sheet_add_options, null);
        sheet.setContentView(view);

        view.findViewById(R.id.rowAddPdf).setOnClickListener(v -> {
            sheet.dismiss();
            try {
                pdfPicker.launch(new String[]{"application/pdf"});
            } catch (RuntimeException e) {
                toast(getString(R.string.error_no_picker));
            }
        });
        view.findViewById(R.id.rowCreateFolder).setOnClickListener(v -> {
            sheet.dismiss();
            showNameDialog(true);
        });
        view.findViewById(R.id.btnCancel).setOnClickListener(v -> sheet.dismiss());

        sheet.show();
    }

    private void showItemOptionsSheet(StudyItem item) {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View view = LayoutInflater.from(this).inflate(R.layout.sheet_item_options, null);
        sheet.setContentView(view);

        view.findViewById(R.id.rowRename).setOnClickListener(v -> {
            sheet.dismiss();
            showNameDialog(false, item);
        });
        view.findViewById(R.id.rowDelete).setOnClickListener(v -> {
            sheet.dismiss();
            showDeleteDialog(item);
        });
        view.findViewById(R.id.btnCancel).setOnClickListener(v -> sheet.dismiss());

        sheet.show();
    }

    /** Shared rename / create-folder dialog. */
    private void showNameDialog(boolean createFolder) {
        showNameDialog(createFolder, null);
    }

    private void showNameDialog(boolean createFolder, StudyItem item) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_input, null);
        TextInputLayout inputLayout = view.findViewById(R.id.inputLayout);
        TextInputEditText field = view.findViewById(R.id.inputField);

        inputLayout.setHint(createFolder ? getString(R.string.folder_hint) : getString(R.string.rename_hint));
        if (item != null) {
            field.setText(item.getName());
            field.setSelection(field.getText() == null ? 0 : field.getText().length());
        }

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(createFolder ? R.string.folder_title : R.string.rename_title)
                .setView(view)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(createFolder ? R.string.action_create : R.string.action_save, null);

        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = field.getText() == null ? "" : field.getText().toString().trim();
            if (name.isEmpty()) {
                inputLayout.setError(getString(R.string.toast_name_empty));
                return;
            }
            if (createFolder) {
                dbHelper.insertItem(name, null, currentFolderId);
                toast(getString(R.string.toast_folder_created, name));
            } else if (item != null) {
                dbHelper.updateItemName(item.getId(), name);
                toast(getString(R.string.toast_renamed, name));
            }
            dialog.dismiss();
            refreshLibrary();
            refreshRecent();
            syncAfterLocalChange();
        }));
        dialog.show();
    }

    private void showDeleteDialog(StudyItem item) {
        String message = item.isFolder()
                ? getString(R.string.delete_folder_message, item.getName())
                : getString(R.string.delete_message, item.getName());

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.delete_title)
                .setMessage(message)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_delete, (dialog, which) -> {
                    // Store deleted item for undo
                    final StudyItem deletedItem = item;
                    dbHelper.deleteItemRecursive(item.getId());
                    refreshLibrary();
                    refreshRecent();

                    // F2: Show snackbar with undo
                    View rootView = findViewById(R.id.mainRoot);
                    if (rootView != null) {
                        Snackbar snackbar = Snackbar.make(rootView,
                                getString(R.string.toast_deleted_undo, deletedItem.getName()),
                                Snackbar.LENGTH_LONG);
                        snackbar.setAction(R.string.action_undo, v -> {
                            // Restore the deleted item
                            long newId = dbHelper.insertItem(deletedItem.getName(),
                                    deletedItem.getPath(), deletedItem.getParentId());
                            refreshLibrary();
                            refreshRecent();
                            toast(getString(R.string.toast_restored, deletedItem.getName()));
                            syncAfterLocalChange();
                        });
                        snackbar.show();
                    } else {
                        toast(getString(R.string.toast_deleted));
                    }
                    syncAfterLocalChange();
                })
                .show();
    }

    private void showBackgroundSheet() {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View view = LayoutInflater.from(this).inflate(R.layout.sheet_background, null);
        sheet.setContentView(view);

        tintSwatch(view.findViewById(R.id.swatchClean), 0xFFEEF5FF);
        tintSwatch(view.findViewById(R.id.swatchAnime), 0xFF1A1035);
        tintSwatch(view.findViewById(R.id.swatchAurora), 0xFF2B1055);
        tintSwatch(view.findViewById(R.id.swatchOcean), 0xFF0C3B5A);

        String theme = BackgroundUtils.getTheme(this);
        boolean customSelected = BackgroundUtils.THEME_CUSTOM.equals(theme)
                && BackgroundUtils.getCustomUri(this) != null;
        setChecked(view.findViewById(R.id.checkClean), BackgroundUtils.THEME_DEFAULT.equals(theme));
        setChecked(view.findViewById(R.id.checkAnime), BackgroundUtils.THEME_ANIME.equals(theme));
        setChecked(view.findViewById(R.id.checkAurora), BackgroundUtils.THEME_AURORA.equals(theme));
        setChecked(view.findViewById(R.id.checkOcean), BackgroundUtils.THEME_OCEAN.equals(theme));
        setChecked(view.findViewById(R.id.checkCustom), customSelected);

        MaterialSwitch sameBackground = view.findViewById(R.id.switchSameBackground);
        sameBackground.setChecked(BackgroundUtils.useSameBackgroundInReader(this));
        sameBackground.setOnCheckedChangeListener((buttonView, isChecked) ->
                BackgroundUtils.setUseSameBackgroundInReader(this, isChecked));

        view.findViewById(R.id.rowClean).setOnClickListener(v -> {
            applyTheme(BackgroundUtils.THEME_DEFAULT);
            sheet.dismiss();
        });
        view.findViewById(R.id.rowAnime).setOnClickListener(v -> {
            applyTheme(BackgroundUtils.THEME_ANIME);
            sheet.dismiss();
        });
        view.findViewById(R.id.rowAurora).setOnClickListener(v -> {
            applyTheme(BackgroundUtils.THEME_AURORA);
            sheet.dismiss();
        });
        view.findViewById(R.id.rowOcean).setOnClickListener(v -> {
            applyTheme(BackgroundUtils.THEME_OCEAN);
            sheet.dismiss();
        });
        view.findViewById(R.id.rowCustom).setOnClickListener(v -> {
            sheet.dismiss();
            try {
                wallpaperPicker.launch(new String[]{"image/*", "video/*"});
            } catch (RuntimeException e) {
                toast(getString(R.string.error_no_picker));
            }
        });
        view.findViewById(R.id.btnCancel).setOnClickListener(v -> sheet.dismiss());

        sheet.show();
    }

    private void applyTheme(String theme) {
        BackgroundUtils.setTheme(this, theme);
        applyBackground();
        toast(getString(R.string.toast_theme_applied));
    }

    private void applyBackground() {
        ImageView backgroundImage = findViewById(R.id.bgImage);
        VideoView backgroundView = findViewById(R.id.bgVideo);
        View overlay = findViewById(R.id.bgOverlay);
        BackgroundUtils.applyLibrary(this, backgroundImage, backgroundView, overlay);
    }

    private void tintSwatch(View swatch, int color) {
        swatch.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));
    }

    private void setChecked(View check, boolean visible) {
        check.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    /* ------------------------------------------------------------------ */
    /*  Google Sign-In / Drive backup UI                                  */
    /* ------------------------------------------------------------------ */

    /** Opens the cloud sheet: account, backup and restore in one place. */
    private void showCloudSheet() {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View view = LayoutInflater.from(this).inflate(R.layout.sheet_cloud, null);
        sheet.setContentView(view);

        cloudStatus = view.findViewById(R.id.txtCloudStatus);
        btnCloudSignIn = view.findViewById(R.id.btnCloudSignIn);

        btnCloudSignIn.setOnClickListener(v -> {
            if (driveSync.isSignedIn()) {
                driveSync.signOut();
            } else {
                pendingCloudAction = CLOUD_NONE;
                startGoogleSignIn();
            }
        });

        view.findViewById(R.id.rowBackup).setOnClickListener(v -> {
            sheet.dismiss();
            startCloudSync();
        });
        view.findViewById(R.id.btnCancel).setOnClickListener(v -> sheet.dismiss());

        sheet.setOnDismissListener(dialog -> {
            cloudStatus = null;
            btnCloudSignIn = null;
        });

        applySignInUI();
        sheet.show();
    }

    private void startCloudAction(int action) {
        if (!driveSync.isSignedIn()) {
            pendingCloudAction = action;
            toast(getString(R.string.drive_signed_out));
            startGoogleSignIn();
            return;
        }
        pendingCloudAction = CLOUD_NONE;
        if (action == CLOUD_BACKUP) {
            driveSync.backupToDrive();
        } else if (action == CLOUD_RESTORE) {
            driveSync.restoreFromDrive();
        }
    }

    private void startCloudSync() {
        if (!driveSync.isSignedIn()) {
            pendingCloudAction = CLOUD_NONE;
            startGoogleSignIn();
            return;
        }
        driveSync.syncNow();
    }

    private void startGoogleSignIn() {
        try {
            signInLauncher.launch(driveSync.getSignInIntent());
        } catch (RuntimeException e) {
            pendingCloudAction = CLOUD_NONE;
            toast(getString(R.string.drive_sign_in_failed, String.valueOf(e.getMessage())));
        }
    }

    /** Continues a backup/restore the user asked for before signing in. */
    private void runPendingCloudAction() {
        int action = pendingCloudAction;
        pendingCloudAction = CLOUD_NONE;
        if (action == CLOUD_BACKUP) {
            driveSync.backupToDrive();
        } else if (action == CLOUD_RESTORE) {
            driveSync.restoreFromDrive();
        } else {
            driveSync.syncNow();
        }
    }

    private final DriveSyncHelper.OnSyncListener syncListener = new DriveSyncHelper.OnSyncListener() {
        @Override
        public void onSignedIn(String accountName) {
            updateSignInUI(true, accountName);
        }

        @Override
        public void onSignedOut() {
            cloudSyncStatus = getString(R.string.not_signed_in);
            updateSignInUI(false, null);
            refreshLibrary();
        }

        @Override
        public void onBackupStarted() {
            toast(getString(R.string.drive_backing_up));
        }

        @Override
        public void onBackupDone() {
            toast(getString(R.string.drive_backup_done));
        }

        @Override
        public void onBackupFailed(String error) {
            toast(error);
        }

        @Override
        public void onRestoreStarted() {
            toast(getString(R.string.drive_restoring));
        }

        @Override
        public void onRestoreDone() {
            toast(getString(R.string.drive_restore_done));
            refreshLibrary();
            refreshRecent();
        }

        @Override
        public void onRestoreFailed(String error) {
            toast(error);
        }

        @Override
        public void onSyncStarted() {
            cloudSyncStatus = getString(R.string.drive_syncing);
            updateSignInUI(driveSync.isSignedIn(), driveSync.getAccountName());
            refreshLibrary();
        }

        @Override
        public void onSyncDone() {
            cloudSyncStatus = getString(R.string.drive_sync_done);
            updateSignInUI(driveSync.isSignedIn(), driveSync.getAccountName());
            refreshLibrary();
            refreshRecent();
        }

        @Override
        public void onSyncFailed(String error) {
            cloudSyncStatus = isOnline()
                    ? getString(R.string.drive_sync_failed, error)
                    : getString(R.string.drive_sync_offline);
            updateSignInUI(driveSync.isSignedIn(), driveSync.getAccountName());
            refreshLibrary();
        }

        @Override
        public void onConsentRequired(PendingIntent consentIntent) {
            try {
                consentLauncher.launch(new IntentSenderRequest.Builder(consentIntent).build());
            } catch (RuntimeException e) {
                toast(getString(R.string.drive_backup_failed, String.valueOf(e.getMessage())));
            }
        }
    };

    private void applySignInUI() {
        boolean signedIn = driveSync.isSignedIn();
        updateSignInUI(signedIn, signedIn ? driveSync.getAccountName() : null);
    }

    private void updateSignInUI(boolean signedIn, @Nullable String accountName) {
        if (btnCloud != null) {
            btnCloud.setContentDescription(getString(R.string.cd_cloud));
        }
        if (cloudStatus != null) {
            String accountStatus = signedIn && accountName != null
                    ? getString(R.string.signed_in_as, accountName)
                    : getString(R.string.not_signed_in);
            cloudStatus.setText(cloudSyncStatus == null
                    ? accountStatus : accountStatus + "\n" + cloudSyncStatus);
        }

        if (btnCloudSignIn != null) {
            btnCloudSignIn.setText(signedIn ? R.string.sign_out : R.string.sign_in);
        }

        // F3: Update sync status chip
        updateSyncStatusChip(signedIn);
    }

    private void updateSyncStatusChip(boolean signedIn) {
        TextView syncChip = findViewById(R.id.txtSyncStatusChip);
        if (syncChip == null) {
            return;
        }

        if (!signedIn) {
            syncChip.setVisibility(View.GONE);
            return;
        }

        if (cloudSyncStatus == null) {
            syncChip.setVisibility(View.GONE);
        } else {
            syncChip.setText(cloudSyncStatus);
            syncChip.setVisibility(View.VISIBLE);
        }
    }

    private boolean isOnline() {
        if (connectivityManager == null) {
            return false;
        }
        Network network = connectivityManager.getActiveNetwork();
        NetworkCapabilities capabilities = network == null
                ? null : connectivityManager.getNetworkCapabilities(network);
        return capabilities != null
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    private void syncWhenOnline() {
        if (driveSync == null || !driveSync.isSignedIn()) {
            return;
        }
        if (isOnline()) {
            driveSync.syncNow();
        } else {
            cloudSyncStatus = getString(R.string.drive_sync_offline);
            updateSignInUI(true, driveSync.getAccountName());
            refreshLibrary();
        }
    }

    private void syncAfterLocalChange() {
        if (driveSync == null || !driveSync.isSignedIn()) {
            return;
        }
        syncWhenOnline();
    }

    @NonNull
    @Override
    public String toString() {
        return "MainActivity";
    }
}
