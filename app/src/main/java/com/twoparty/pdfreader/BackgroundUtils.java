package com.twoparty.pdfreader;

import android.app.Activity;
import android.content.SharedPreferences;
import android.net.Uri;
import android.view.View;
import android.widget.ImageView;
import android.widget.MediaController;
import android.widget.VideoView;

/**
 * Theme and wallpaper preferences shared by the library and the reader.
 */
public final class BackgroundUtils {

    public static final String THEME_DEFAULT = "default";
    public static final String THEME_ANIME = "anime";
    public static final String THEME_AURORA = "aurora";
    public static final String THEME_OCEAN = "ocean";
    public static final String THEME_CUSTOM = "custom";

    private static final String PREFS = "background_settings";
    private static final String KEY_THEME = "theme";
    private static final String KEY_CUSTOM_URI = "custom_uri";
    private static final String KEY_CUSTOM_IS_VIDEO = "custom_is_video";
    private static final String KEY_USE_SAME_PDF_BACKGROUND = "use_same_pdf_background";

    private BackgroundUtils() {
    }

    private static SharedPreferences prefs(Activity activity) {
        return activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE);
    }

    public static String getTheme(Activity activity) {
        return prefs(activity).getString(KEY_THEME, THEME_DEFAULT);
    }

    public static void setTheme(Activity activity, String theme) {
        prefs(activity).edit().putString(KEY_THEME, theme).apply();
    }

    public static String getCustomUri(Activity activity) {
        return prefs(activity).getString(KEY_CUSTOM_URI, null);
    }

    public static boolean isCustomVideo(Activity activity) {
        return prefs(activity).getBoolean(KEY_CUSTOM_IS_VIDEO, false);
    }

    public static void setCustomWallpaper(Activity activity, Uri uri, boolean isVideo) {
        prefs(activity).edit()
                .putString(KEY_CUSTOM_URI, uri == null ? null : uri.toString())
                .putBoolean(KEY_CUSTOM_IS_VIDEO, isVideo)
                .putString(KEY_THEME, THEME_CUSTOM)
                .apply();
    }

    public static boolean useSameBackgroundInReader(Activity activity) {
        return prefs(activity).getBoolean(KEY_USE_SAME_PDF_BACKGROUND, false);
    }

    public static void setUseSameBackgroundInReader(Activity activity, boolean enabled) {
        prefs(activity).edit().putBoolean(KEY_USE_SAME_PDF_BACKGROUND, enabled).apply();
    }

    /** Theme gradient used by the library screen. */
    public static void applyLibrary(Activity activity, ImageView backgroundImage, VideoView backgroundVideo, View overlay) {
        apply(activity, backgroundImage, backgroundVideo, overlay, false);
    }

    /** Theme gradient or wallpaper used behind the reader. */
    public static void applyReader(Activity activity, ImageView backgroundImage, VideoView backgroundVideo, View overlay) {
        apply(activity, backgroundImage, backgroundVideo, overlay, true);
    }

    private static void apply(Activity activity, ImageView backgroundImage, VideoView backgroundVideo,
                              View overlay, boolean readerMode) {
        String theme = getTheme(activity);
        String customUriString = getCustomUri(activity);
        boolean customIsVideo = isCustomVideo(activity);
        boolean sameInReader = useSameBackgroundInReader(activity);

        if (backgroundVideo != null) {
            backgroundVideo.stopPlayback();
            backgroundVideo.setVisibility(View.GONE);
        }
        if (backgroundImage != null) {
            backgroundImage.setVisibility(View.GONE);
        }

        boolean useCustom = customUriString != null
                && THEME_CUSTOM.equals(theme)
                && (!readerMode || sameInReader);

        if (useCustom) {
            Uri uri = Uri.parse(customUriString);
            if (customIsVideo) {
                if (showVideo(activity, backgroundVideo, uri)) {
                    setOverlay(overlay, readerMode);
                    return;
                }
            } else {
                if (backgroundImage != null) {
                    backgroundImage.setImageURI(uri);
                    backgroundImage.setVisibility(View.VISIBLE);
                    setOverlay(overlay, readerMode);
                    return;
                }
            }
        }

        if (backgroundImage != null) {
            backgroundImage.setImageResource(themeDrawable(theme));
            backgroundImage.setVisibility(View.VISIBLE);
        }
        setOverlay(overlay, readerMode);
    }

    private static boolean showVideo(Activity activity, VideoView videoView, Uri uri) {
        if (videoView == null) {
            return false;
        }
        try {
            videoView.setVideoURI(uri);
            videoView.setOnPreparedListener(player -> {
                player.setLooping(true);
                player.setVolume(0f, 0f);
                videoView.start();
            });
            videoView.setOnErrorListener((player, what, extra) -> {
                videoView.setVisibility(View.GONE);
                return true;
            });
            videoView.setVisibility(View.VISIBLE);
            return true;
        } catch (RuntimeException e) {
            videoView.setVisibility(View.GONE);
            return false;
        }
    }

    private static void setOverlay(View overlay, boolean readerMode) {
        if (overlay == null) {
            return;
        }
        overlay.setBackgroundResource(readerMode ? R.color.reader_overlay : R.color.soft_overlay);
        overlay.setVisibility(View.VISIBLE);
    }

    public static int themeDrawable(String theme) {
        if (THEME_ANIME.equals(theme)) {
            return R.drawable.bg_theme_anime_dusk;
        }
        if (THEME_AURORA.equals(theme)) {
            return R.drawable.bg_theme_aurora;
        }
        if (THEME_OCEAN.equals(theme)) {
            return R.drawable.bg_theme_ocean;
        }
        return R.drawable.bg_app_gradient;
    }
}
