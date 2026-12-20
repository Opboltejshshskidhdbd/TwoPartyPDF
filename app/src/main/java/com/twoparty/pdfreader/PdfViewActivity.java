package com.twoparty.pdfreader;

import android.net.Uri;
import android.os.Bundle;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.github.barteksc.pdfviewer.PDFView;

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
    private DBHelper dbHelper;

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
        pdfUri = getIntent().getParcelableExtra(EXTRA_PDF_URI);
        itemId = getIntent().getIntExtra(EXTRA_ITEM_ID, -1);
        String name = getIntent().getStringExtra(EXTRA_TITLE);

        pdfView = findViewById(R.id.pdfView);
        titleView = findViewById(R.id.txtPdfTitle);
        pageChip = findViewById(R.id.txtPageChip);
        previousPageButton = findViewById(R.id.btnPreviousPage);
        nextPageButton = findViewById(R.id.btnNextPage);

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
            pageChip.setText(getString(R.string.reader_page_indicator, page, total));
        } else {
            pageChip.setText(getString(R.string.reader_page_indicator, page, page));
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
        }
    }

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
