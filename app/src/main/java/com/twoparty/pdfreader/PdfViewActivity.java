package com.twoparty.pdfreader;

import android.graphics.Color;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.github.barteksc.pdfviewer.PDFView;
import com.github.barteksc.pdfviewer.util.FitPolicy;

public class PdfViewActivity extends AppCompatActivity {
    private DBHelper dbHelper;
    private int itemId;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_pdf_view);
        dbHelper = new DBHelper(this);

        PDFView pdfView = findViewById(R.id.pdfView);
        TextView pdfTitle = findViewById(R.id.pdfTitle);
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
            pdfTitle.setText(displayName);
            pdfView.fromUri(uri)
                .defaultPage(savedPage)
                .enableSwipe(true)
                .swipeHorizontal(true)
                .pageSnap(true)
                .pageFling(true)
                .autoSpacing(false)
                .spacing(10)
                .nightMode(false)
                .pageFitPolicy(FitPolicy.WIDTH)
                .onPageChange((page, pageCount) -> {
                    if (itemId != -1) {
                        dbHelper.updateHistory(itemId, page);
                    }
                    pdfTitle.setText(displayName + "  •  " + (page + 1) + "/" + pageCount);
                })
                .load();
        }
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
