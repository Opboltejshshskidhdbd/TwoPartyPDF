package com.twoparty.pdfreader;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.LruCache;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Background rendering of PDF cover thumbnails and page counts.
 * All rendering happens off the main thread and every file descriptor is closed.
 */
public final class ThumbnailUtils {

    private static final int THUMB_WIDTH = 220;
    private static final int THUMB_HEIGHT = 284;

    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final LruCache<String, Bitmap> THUMB_CACHE = new LruCache<>(8 * 1024 * 1024);
    private static final LruCache<String, Integer> PAGE_CACHE = new LruCache<>(256);

    private ThumbnailUtils() {
    }

    public static void loadThumbnail(Context context, Uri uri, ImageView target) {
        if (uri == null || target == null) {
            return;
        }
        final String key = uri.toString();
        target.setTag(R.id.tag_thumbnail, key);

        Bitmap cached = THUMB_CACHE.get(key);
        if (cached != null) {
            target.setImageBitmap(cached);
            return;
        }
        target.setImageDrawable(null);

        final Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            final Bitmap bitmap = renderThumbnail(appContext, uri);
            if (bitmap != null) {
                THUMB_CACHE.put(key, bitmap);
            }
            MAIN.post(() -> {
                if (bitmap != null && key.equals(target.getTag(R.id.tag_thumbnail))) {
                    target.setImageBitmap(bitmap);
                }
            });
        });
    }

    /** Shows "Page n/m" once the page count is known, "Page n" otherwise. */
    public static void loadPageChip(Context context, Uri uri, int lastPage, TextView target) {
        if (target == null) {
            return;
        }
        final int page = Math.max(1, lastPage);
        if (uri == null) {
            target.setText(context.getString(R.string.recent_page_unknown, page));
            return;
        }
        final String key = uri.toString();
        target.setTag(R.id.tag_page_chip, key);

        final Context appContext = context.getApplicationContext();
        final Integer cached = PAGE_CACHE.get(key);
        if (cached != null) {
            target.setText(context.getString(R.string.recent_page_known, page, cached));
            return;
        }
        target.setText(context.getString(R.string.recent_page_unknown, page));

        EXECUTOR.execute(() -> {
            final int count = countPages(appContext, uri);
            if (count > 0) {
                PAGE_CACHE.put(key, count);
            }
            MAIN.post(() -> {
                if (key.equals(target.getTag(R.id.tag_page_chip))) {
                    if (count > 0) {
                        target.setText(context.getString(R.string.recent_page_known, page, count));
                    } else {
                        target.setText(context.getString(R.string.recent_page_unknown, page));
                    }
                }
            });
        });
    }

    private static Bitmap renderThumbnail(Context context, Uri uri) {
        ParcelFileDescriptor descriptor = null;
        PdfRenderer renderer = null;
        try {
            descriptor = context.getContentResolver().openFileDescriptor(uri, "r");
            if (descriptor == null) {
                return null;
            }
            renderer = new PdfRenderer(descriptor);
            if (renderer.getPageCount() == 0) {
                return null;
            }
            PdfRenderer.Page page = renderer.openPage(0);
            try {
                Bitmap bitmap = Bitmap.createBitmap(THUMB_WIDTH, THUMB_HEIGHT, Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(Color.WHITE);
                Canvas canvas = new Canvas(bitmap);
                int pageWidth = page.getWidth();
                int pageHeight = page.getHeight();
                if (pageWidth <= 0 || pageHeight <= 0) {
                    return null;
                }
                float scale = Math.min((float) THUMB_WIDTH / pageWidth, (float) THUMB_HEIGHT / pageHeight);
                float scaledWidth = pageWidth * scale;
                float scaledHeight = pageHeight * scale;
                canvas.translate((THUMB_WIDTH - scaledWidth) / 2f, (THUMB_HEIGHT - scaledHeight) / 2f);
                canvas.scale(scale, scale);
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return bitmap;
            } finally {
                page.close();
            }
        } catch (IOException | SecurityException | IllegalArgumentException e) {
            return null;
        } finally {
            if (renderer != null) {
                try {
                    renderer.close();
                } catch (IllegalStateException ignored) {
                    // already closed
                }
            }
            if (descriptor != null) {
                try {
                    descriptor.close();
                } catch (IOException ignored) {
                    // nothing else to do
                }
            }
        }
    }

    private static int countPages(Context context, Uri uri) {
        ParcelFileDescriptor descriptor = null;
        PdfRenderer renderer = null;
        try {
            descriptor = context.getContentResolver().openFileDescriptor(uri, "r");
            if (descriptor == null) {
                return 0;
            }
            renderer = new PdfRenderer(descriptor);
            return renderer.getPageCount();
        } catch (IOException | SecurityException | IllegalArgumentException e) {
            return 0;
        } finally {
            if (renderer != null) {
                try {
                    renderer.close();
                } catch (IllegalStateException ignored) {
                    // already closed
                }
            }
            if (descriptor != null) {
                try {
                    descriptor.close();
                } catch (IOException ignored) {
                    // nothing else to do
                }
            }
        }
    }

    /** Convenience helper used when a stream is enough to validate a document. */
    public static boolean canOpen(Context context, Uri uri) {
        if (uri == null) {
            return false;
        }
        try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
            return stream != null;
        } catch (IOException | SecurityException e) {
            return false;
        }
    }
}
