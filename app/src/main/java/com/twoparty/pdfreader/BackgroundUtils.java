package com.twoparty.pdfreader;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.view.View;
import android.widget.ImageView;
import android.widget.VideoView;

public class BackgroundUtils {
    public static final String PREFS_NAME = "background_settings";
    public static final String KEY_THEME = "theme";
    public static final String KEY_CUSTOM_URI = "custom_uri";
    public static final String KEY_CUSTOM_IS_VIDEO = "custom_is_video";
    public static final String KEY_USE_SAME_PDF_BACKGROUND = "use_same_pdf_background";
    public static final String THEME_DEFAULT = "default";
    public static final String THEME_ANIME = "anime";
    public static final String THEME_AURORA = "aurora";
    public static final String THEME_OCEAN = "ocean";
    public static final String THEME_CUSTOM = "custom";

    public static void apply(Context context, View root, ImageView imageView, VideoView videoView, View overlay, boolean pdfReader) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean useSamePdfBackground = prefs.getBoolean(KEY_USE_SAME_PDF_BACKGROUND, false);
        String theme = prefs.getString(KEY_THEME, THEME_DEFAULT);
        String customUri = prefs.getString(KEY_CUSTOM_URI, null);
        boolean customIsVideo = prefs.getBoolean(KEY_CUSTOM_IS_VIDEO, false);

        hideCustomBackground(imageView, videoView, overlay);

        if (pdfReader && !useSamePdfBackground) {
            root.setBackgroundResource(R.drawable.bg_pdf_viewer);
            return;
        }

        if (THEME_CUSTOM.equals(theme) && customUri != null) {
            root.setBackgroundResource(R.drawable.bg_app_gradient);
            showCustomBackground(customUri, customIsVideo, imageView, videoView, overlay);
            return;
        }

        root.setBackgroundResource(getThemeDrawable(theme));
        if (!pdfReader && !THEME_DEFAULT.equals(theme)) {
            overlay.setVisibility(View.VISIBLE);
        }
    }

    public static int getThemeDrawable(String theme) {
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

    private static void showCustomBackground(String customUri, boolean customIsVideo, ImageView imageView, VideoView videoView, View overlay) {
        if (customIsVideo) {
            videoView.setVideoURI(Uri.parse(customUri));
            videoView.setOnPreparedListener(mediaPlayer -> {
                mediaPlayer.setLooping(true);
                mediaPlayer.setVolume(0f, 0f);
                videoView.start();
            });
            videoView.setVisibility(View.VISIBLE);
        } else {
            imageView.setImageURI(Uri.parse(customUri));
            imageView.setVisibility(View.VISIBLE);
        }
        overlay.setVisibility(View.VISIBLE);
    }

    private static void hideCustomBackground(ImageView imageView, VideoView videoView, View overlay) {
        imageView.setVisibility(View.GONE);
        videoView.stopPlayback();
        videoView.setVisibility(View.GONE);
        overlay.setVisibility(View.GONE);
    }
}
