package com.twoparty.pdfreader;

import android.app.PendingIntent;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.IntentSenderRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.github.barteksc.pdfviewer.PDFView;
import com.google.android.material.progressindicator.LinearProgressIndicator;

/**
 * Full screen PDF reader with page tracking and reading history.
 */
public class PdfViewActivity extends AppCompatActivity {

    public static final String EXTRA_PDF_URI = "extra_pdf_uri";
    public static final String EXTRA_ITEM_ID = "extra_item_id";
    public static final String EXTRA_TITLE = "extra_title";

    private PDFView pdfView;
    private TextView titleView;
    private TextView pageChip;
    private ImageButton previousPageButton;
    private ImageButton nextPageButton;
    private TextView syncStatusView;
    private LinearProgressIndicator readingProgressBar;
    private TextView readingTimeView;
    private DBHelper dbHelper;
    private DriveSyncHelper driveSync;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private ActivityResultLauncher<IntentSenderRequest> consentLauncher;
    private final Handler syncHandler = new Handler(Looper.getMainLooper());
    private final Runnable syncRunnable = this::syncIfOnline;

    private Uri pdfUri;
    private int itemId = -1;
    private int pageCount = 0;
    private int currentPage = 1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        try {
            setContentView(R.layout.activity_pdf_view);
        } catch (Throwable error) {
            // The bundled Pdfium native library does not support every ABI.
            Toast.makeText(this, R.string.error_pdf_engine, Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        dbHelper = new DBHelper(this);
        driveSync = new DriveSyncHelper(this);
        driveSync.setListener(syncListener);
        connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        consentLauncher = registerForActivityResult(
                new ActivityResultContracts.StartIntentSenderForResult(),
                result -> driveSync.onConsentResult(result.getResultCode(), result.getData()));
        pdfUri = getIntent().getParcelableExtra(EXTRA_PDF_URI);
        itemId = getIntent().getIntExtra(EXTRA_ITEM_ID, -1);
        String name = getIntent().getStringExtra(EXTRA_TITLE);

        pdfView = findViewById(R.id.pdfView);
        titleView = findViewById(R.id.txtPdfTitle);
        pageChip = findViewById(R.id.txtPageChip);
        syncStatusView = findViewById(R.id.txtSyncStatus);
        previousPageButton = findViewById(R.id.btnPreviousPage);
        nextPageButton = findViewById(R.id.btnNextPage);
        readingProgressBar = findViewById(R.id.readingProgressBar);
        readingTimeView = findViewById(R.id.txtReadingTime);

        ImageButton back = findViewById(R.id.btnPdfBack);
        back.setOnClickListener(v -> finish());
        previousPageButton.setOnClickListener(v -> changePage(-1));
        nextPageButton.setOnClickListener(v -> changePage(1));

        titleView.setText(name == null || name.trim().isEmpty()
                ? getString(R.string.reader_title_fallback) : name);

        applyWindowInsets();
        applyBackground();
        updatePageChip(1, 0);

        if (pdfUri == null) {
            Toast.makeText(this, R.string.error_file_unavailable, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        loadDocument();
    }

    private void applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.pdfRoot), (view, windowInsets) -> {
            Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
    }

    private void applyBackground() {
        ImageView backgroundImage = findViewById(R.id.bgImage);
        VideoView backgroundVideo = findViewById(R.id.bgVideo);
        android.view.View overlay = findViewById(R.id.bgOverlay);
        BackgroundUtils.applyReader(this, backgroundImage, backgroundVideo, overlay);
    }

    private void loadDocument() {
        int lastPage = itemId > 0 ? dbHelper.getLastPage(itemId) : 1;

        pdfView.fromUri(pdfUri)
                .enableSwipe(true)
                .swipeHorizontal(true)
                .pageSnap(true)
                .pageFling(true)
                .fitEachPage(true)
                .enableAnnotationRendering(false)
                .spacing(16)
                .defaultPage(Math.max(0, lastPage - 1))
                .onLoad(numberOfPages -> {
                    pageCount = numberOfPages;
                    int target = Math.min(Math.max(0, lastPage - 1), Math.max(0, numberOfPages - 1));
                    if (target > 0) {
                        pdfView.jumpTo(target);
                    }
                    currentPage = target + 1;
                    updatePageChip(currentPage, pageCount);
                    updatePageNavigation();
                    saveProgress();
                })
                .onPageChange((page, numberOfPages) -> {
                    pageCount = numberOfPages;
                    currentPage = page + 1;
                    updatePageChip(currentPage, pageCount);
                    updatePageNavigation();
                    saveProgress();
                })
                .onError(error -> {
                    Toast.makeText(this, R.string.error_file_unavailable, Toast.LENGTH_LONG).show();
                    finish();
                })
                .load();
    }

    private void updatePageChip(int page, int total) {
        if (total > 0) {
            // F4: Show page with percentage
            int percentage = (int) ((page * 100.0) / total);
            pageChip.setText(getString(R.string.reader_page_percent, page, total, percentage));
        } else {
            pageChip.setText(getString(R.string.reader_page_indicator, page, page));
        }
        updateReadingProgress(page, total);
    }

    /** F4: Update the reading progress bar and time estimate. */
    private void updateReadingProgress(int page, int total) {
        if (readingProgressBar != null && total > 0) {
            int percentage = (int) ((page * 100.0) / total);
            readingProgressBar.setProgress(percentage);
        }
        if (readingTimeView != null) {
            if (total > 0 && page < total) {
                // Estimate ~1 minute per 2 pages remaining
                int pagesLeft = total - page;
                int minutesLeft = Math.max(1, (pagesLeft + 1) / 2);
                readingTimeView.setText(getString(R.string.reader_reading_time, minutesLeft));
                readingTimeView.setVisibility(android.view.View.VISIBLE);
            } else if (total > 0 && page >= total) {
                readingTimeView.setText(R.string.reader_reading_time_done);
                readingTimeView.setVisibility(android.view.View.VISIBLE);
            } else {
                readingTimeView.setVisibility(android.view.View.GONE);
            }
        }
    }

    private void changePage(int offset) {
        int targetPage = currentPage - 1 + offset;
        if (targetPage >= 0 && targetPage < pageCount) {
            pdfView.jumpTo(targetPage, true);
        }
    }

    private void updatePageNavigation() {
        previousPageButton.setEnabled(currentPage > 1);
        nextPageButton.setEnabled(currentPage < pageCount);
        previousPageButton.setAlpha(currentPage > 1 ? 1f : 0.45f);
        nextPageButton.setAlpha(currentPage < pageCount ? 1f : 0.45f);
    }

    private void saveProgress() {
        if (itemId > 0) {
            dbHelper.updateHistory(itemId, currentPage);
            scheduleSync();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncIfOnline();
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
                scheduleSync();
            }

            @Override
            public void onCapabilitiesChanged(@NonNull Network network,
                                              @NonNull NetworkCapabilities capabilities) {
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    scheduleSync();
                }
            }
        };
        try {
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
        } catch (RuntimeException error) {
            networkCallback = null;
            Toast.makeText(this, "Could not monitor network for sync", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onStop() {
        syncHandler.removeCallbacks(syncRunnable);
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (RuntimeException error) {
                Toast.makeText(this, "Could not stop network sync monitoring", Toast.LENGTH_SHORT).show();
            }
            networkCallback = null;
        }
        super.onStop();
    }

    private void scheduleSync() {
        syncHandler.removeCallbacks(syncRunnable);
        syncHandler.postDelayed(syncRunnable, 2000L);
    }

    private void syncIfOnline() {
        if (driveSync == null || !driveSync.isSignedIn() || connectivityManager == null) {
            return;
        }
        Network network = connectivityManager.getActiveNetwork();
        NetworkCapabilities capabilities = network == null
                ? null : connectivityManager.getNetworkCapabilities(network);
        if (capabilities != null
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            driveSync.syncNow();
        } else {
            showSyncStatus("Offline — waiting to sync");
        }
    }

    private void showSyncStatus(String status) {
        if (syncStatusView == null) {
            return;
        }
        syncStatusView.setText(status);
        syncStatusView.setVisibility(android.view.View.VISIBLE);
        syncHandler.removeCallbacks(hideSyncStatus);
        syncHandler.postDelayed(hideSyncStatus, 3000L);
    }

    private final Runnable hideSyncStatus = () -> {
        if (syncStatusView != null) {
            syncStatusView.setVisibility(android.view.View.GONE);
        }
    };

    private final DriveSyncHelper.OnSyncListener syncListener = new DriveSyncHelper.OnSyncListener() {
        @Override public void onSignedIn(String accountName) { }
        @Override public void onSignedOut() { }
        @Override public void onBackupStarted() { }
        @Override public void onBackupDone() { }
        @Override public void onBackupFailed(String error) { }
        @Override public void onRestoreStarted() { }
        @Override public void onRestoreDone() { }
        @Override public void onRestoreFailed(String error) { }

        @Override
        public void onSyncStarted() {
            showSyncStatus("Syncing…");
        }

        @Override
        public void onSyncDone() {
            showSyncStatus("Synced");
        }

        @Override
        public void onSyncFailed(String error) {
            showSyncStatus("Offline — changes queued");
        }

        @Override
        public void onConsentRequired(PendingIntent consentIntent) {
            consentLauncher.launch(new IntentSenderRequest.Builder(consentIntent).build());
        }
    };

    @Override
    protected void onPause() {
        super.onPause();
        saveProgress();
    }

    @Override
    protected void onDestroy() {
        if (dbHelper != null) {
            dbHelper.close();
        }
        super.onDestroy();
    }
}
