package com.twoparty.pdfreader;

import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.VideoView;
import androidx.appcompat.app.AppCompatActivity;
import com.github.barteksc.pdfviewer.PDFView;
import com.github.barteksc.pdfviewer.util.FitPolicy;

public class PdfViewActivity extends AppCompatActivity {
    private DBHelper dbHelper;
    private int itemId;
    private final Handler overlayHandler = new Handler(Looper.getMainLooper());
    private View topScrim;
    private TextView pdfTitle;
    private final Runnable hideOverlayRunnable = () -> setOverlayVisible(false);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_pdf_view);
        dbHelper = new DBHelper(this);

        BackgroundUtils.apply(
            this,
            findViewById(R.id.pdfRoot),
            (ImageView) findViewById(R.id.pdfCustomBackgroundImage),
            (VideoView) findViewById(R.id.pdfCustomBackgroundVideo),
            findViewById(R.id.pdfBackgroundSoftOverlay),
            true
        );

        PDFView pdfView = findViewById(R.id.pdfView);
        topScrim = findViewById(R.id.pdfTopScrim);
        pdfTitle = findViewById(R.id.pdfTitle);
        pdfView.setBackgroundColor(Color.TRANSPARENT);

        String uriString = getIntent().getStringExtra("pdf_uri");
        itemId = getIntent().getIntExtra("item_id", -1);

        int savedPage = 0;
        if (itemId != -1) {
            savedPage = dbHelper.getLastPage(itemId);
        }

        if (uriString != null) {
            Uri uri = Uri.parse(uriString);
            String displayName = getDisplayName(uri);
            showOverlay(displayName);
            pdfView.fromUri(uri)
                .defaultPage(savedPage)
                .enableSwipe(true)
                .swipeHorizontal(true)
                .pageSnap(true)
                .pageFling(true)
                .autoSpacing(false)
                .spacing(0)
                .nightMode(false)
                .pageFitPolicy(FitPolicy.WIDTH)
                .onPageChange((page, pageCount) -> {
                    if (itemId != -1) {
                        dbHelper.updateHistory(itemId, page);
                    }
                    showOverlay(displayName + "  •  " + (page + 1) + "/" + pageCount);
                })
                .load();
        }
    }

    private void showOverlay(String title) {
        pdfTitle.setText(title);
        setOverlayVisible(true);
        overlayHandler.removeCallbacks(hideOverlayRunnable);
        overlayHandler.postDelayed(hideOverlayRunnable, 1800);
    }

    private void setOverlayVisible(boolean visible) {
        float alpha = visible ? 1f : 0f;
        topScrim.animate().alpha(alpha).setDuration(180).start();
        pdfTitle.animate().alpha(alpha).setDuration(180).start();
    }

    @Override
    protected void onDestroy() {
        overlayHandler.removeCallbacks(hideOverlayRunnable);
        super.onDestroy();
    }

    private String getDisplayName(Uri uri) {
        String fallback = "Reading PDF";
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index != -1) {
                    String name = cursor.getString(index);
                    if (name != null && !name.trim().isEmpty()) {
                        return name;
                    }
                }
            }
        } catch (Exception ignored) {
            // Keep the viewer clean even if a content provider does not expose a title.
        }
        return fallback;
    }
}
