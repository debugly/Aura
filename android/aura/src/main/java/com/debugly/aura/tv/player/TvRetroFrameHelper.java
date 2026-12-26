package com.debugly.aura.tv.player;

import android.app.Activity;
import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.debugly.aura.R;
import com.debugly.aura.tv.ui.TvUiKit;

/**
 * 4K TV Retro CRT Frame Mode helper.
 *
 * On 4K displays (3840x2160+), shrinking 1080p or lower-resolution video into a
 * centered retro CRT television frame (~51% width) improves perceived sharpness
 * while providing a dark-room friendly nostalgic border.
 */
public final class TvRetroFrameHelper {

    public static final String PREF_KEY_RETRO_TV_MODE = "retro_tv_mode";

    // Natural pixel dimensions of R.drawable.bg_retro_tv_silver (exact 16:9)
    private static final float IMAGE_WIDTH = 1344f;
    private static final float IMAGE_HEIGHT = 756f;

    // Measured inner pitch-black CRT screen rectangle (inset by 2px to avoid bezel edge bleed)
    private static final float INNER_LEFT_FRAC = 333f / 1344f;
    private static final float INNER_TOP_FRAC = 178f / 756f;
    private static final float INNER_RIGHT_FRAC = 1010f / 1344f;
    private static final float INNER_BOTTOM_FRAC = 567f / 756f;

    private TvRetroFrameHelper() {
    }

    /**
     * Detects whether the current device display supports / runs at 4K resolution (>= 3840x2160).
     * Checks physical Display.Mode first because many 4K Android TVs render UI at 1080p
     * while outputting 4K video on the physical panel.
     */
    @SuppressWarnings("deprecation")
    public static boolean is4kDisplay(Activity activity) {
        if (activity == null) return false;
        Display display = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display = activity.getDisplay();
        }
        if (display == null) {
            WindowManager wm = activity.getWindowManager();
            if (wm != null) {
                display = wm.getDefaultDisplay();
            }
        }
        if (display == null) return false;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Display.Mode activeMode = display.getMode();
            if (activeMode != null
                    && is4kDimensions(activeMode.getPhysicalWidth(), activeMode.getPhysicalHeight())) {
                return true;
            }
            Display.Mode[] supportedModes = display.getSupportedModes();
            if (supportedModes != null) {
                for (Display.Mode mode : supportedModes) {
                    if (mode != null
                            && is4kDimensions(mode.getPhysicalWidth(), mode.getPhysicalHeight())) {
                        return true;
                    }
                }
            }
        }

        DisplayMetrics metrics = new DisplayMetrics();
        display.getRealMetrics(metrics);
        if (is4kDimensions(metrics.widthPixels, metrics.heightPixels)) {
            return true;
        }

        // Many 4K Android TVs (e.g. Xiaomi MiTV / Amlogic / MediaTek) render Android UI
        // at 1920x1080 and only expose 1080p via Display.Mode, while reporting the true
        // 3840x2160 physical panel resolution in system properties.
        return has4kPanelSystemProperty();
    }

    private static boolean has4kPanelSystemProperty() {
        final String[] resolutionKeys = new String[]{
                "ro.boot.mi.panel_resolution",
                "sys.display-size",
                "vendor.display-size",
                "persist.vendor.sys.display-size",
                "persist.sys.display.resolution",
                "ro.tv.panel.resolution"
        };
        for (String key : resolutionKeys) {
            String value = readSystemProperty(key);
            if (is4kResolutionString(value)) {
                return true;
            }
        }
        return false;
    }

    private static String readSystemProperty(String key) {
        try {
            Class<?> spClass = Class.forName("android.os.SystemProperties");
            Object result = spClass.getMethod("get", String.class, String.class)
                    .invoke(null, key, "");
            return result != null ? result.toString().trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean is4kResolutionString(String value) {
        if (value == null || value.isEmpty()) return false;
        String lower = value.toLowerCase(java.util.Locale.US);
        int sep = lower.indexOf('x');
        if (sep < 0) sep = lower.indexOf('*');
        if (sep <= 0 || sep >= lower.length() - 1) return false;
        try {
            int w = Integer.parseInt(lower.substring(0, sep).trim());
            String rest = lower.substring(sep + 1).trim();
            int end = 0;
            while (end < rest.length() && Character.isDigit(rest.charAt(end))) {
                end++;
            }
            if (end == 0) return false;
            int h = Integer.parseInt(rest.substring(0, end));
            return is4kDimensions(w, h);
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static boolean is4kDimensions(int width, int height) {
        int maxDim = Math.max(width, height);
        int minDim = Math.min(width, height);
        return maxDim >= 3840 && minDim >= 2160;
    }

    /**
     * Creates the full-viewport retro TV frame ImageView (placed behind SurfaceView).
     */
    public static ImageView createFrameView(Context context) {
        ImageView frameView = new ImageView(context);
        frameView.setImageResource(R.drawable.bg_retro_tv_silver);
        frameView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frameView.setClickable(false);
        frameView.setFocusable(false);
        frameView.setVisibility(View.GONE);
        return frameView;
    }

    /**
     * Computes the exact inner screen rectangle inside a container of (containerW, containerH)
     * matching ImageView.ScaleType.CENTER_CROP rendering of bg_retro_tv_silver.
     */
    public static Rect computeInnerScreenRect(int containerW, int containerH) {
        float scale = Math.max(containerW / IMAGE_WIDTH, containerH / IMAGE_HEIGHT);
        float drawW = IMAGE_WIDTH * scale;
        float drawH = IMAGE_HEIGHT * scale;
        float offsetX = (containerW - drawW) * 0.5f;
        float offsetY = (containerH - drawH) * 0.5f;

        int left = Math.round(offsetX + drawW * INNER_LEFT_FRAC);
        int top = Math.round(offsetY + drawH * INNER_TOP_FRAC);
        int right = Math.round(offsetX + drawW * INNER_RIGHT_FRAC);
        int bottom = Math.round(offsetY + drawH * INNER_BOTTOM_FRAC);

        left = Math.max(0, Math.min(left, containerW));
        top = Math.max(0, Math.min(top, containerH));
        right = Math.max(left + 1, Math.min(right, containerW));
        bottom = Math.max(top + 1, Math.min(bottom, containerH));
        return new Rect(left, top, right, bottom);
    }

    /**
     * Applies layout params to SurfaceView and visibility to the retro TV frame ImageView.
     */
    public static void applySurfaceLayout(SurfaceView surfaceView,
                                          ImageView frameView,
                                          int parentW,
                                          int parentH,
                                          int aspectRatioMode,
                                          boolean retroActive) {
        if (surfaceView == null || parentW <= 0 || parentH <= 0) return;

        if (frameView != null) {
            frameView.setVisibility(retroActive ? View.VISIBLE : View.GONE);
        }

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
        if (lp == null) {
            lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
            );
        }

        if (retroActive) {
            Rect inner = computeInnerScreenRect(parentW, parentH);
            int boxW = inner.width();
            int boxH = inner.height();
            int targetW;
            int targetH;
            if (aspectRatioMode == 0) {
                targetW = boxW;
                targetH = boxH;
            } else {
                float targetRatio = (aspectRatioMode == 1) ? (4f / 3f)
                        : ((aspectRatioMode == 2) ? (16f / 9f) : 1.0f);
                float boxRatio = (float) boxW / (float) boxH;
                if (boxRatio > targetRatio) {
                    targetH = boxH;
                    targetW = Math.round(boxH * targetRatio);
                } else {
                    targetW = boxW;
                    targetH = Math.round(boxW / targetRatio);
                }
            }
            lp.width = targetW;
            lp.height = targetH;
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = inner.left + (boxW - targetW) / 2;
            lp.topMargin = inner.top + (boxH - targetH) / 2;
            lp.rightMargin = 0;
            lp.bottomMargin = 0;
        } else {
            if (aspectRatioMode == 0) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            } else {
                float targetRatio = (aspectRatioMode == 1) ? (4f / 3f)
                        : ((aspectRatioMode == 2) ? (16f / 9f) : 1.0f);
                float screenRatio = (float) parentW / (float) parentH;
                if (screenRatio > targetRatio) {
                    lp.height = parentH;
                    lp.width = (int) (parentH * targetRatio);
                } else {
                    lp.width = parentW;
                    lp.height = (int) (parentW / targetRatio);
                }
            }
            lp.gravity = Gravity.CENTER;
            lp.leftMargin = 0;
            lp.topMargin = 0;
            lp.rightMargin = 0;
            lp.bottomMargin = 0;
        }

        surfaceView.setLayoutParams(lp);
    }

    /**
     * Adjusts TimedText subtitle overlay margins so subtitles remain inside the retro TV screen.
     */
    public static void applySubtitleLayout(TextView subtitleOverlay,
                                           int parentW,
                                           int parentH,
                                           boolean retroActive) {
        if (subtitleOverlay == null) return;
        Context ctx = subtitleOverlay.getContext();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) subtitleOverlay.getLayoutParams();
        if (lp == null) return;

        if (retroActive && parentW > 0 && parentH > 0) {
            Rect inner = computeInnerScreenRect(parentW, parentH);
            int padH = TvUiKit.dp(ctx, 16);
            lp.leftMargin = inner.left + padH;
            lp.rightMargin = Math.max(0, parentW - inner.right) + padH;
            lp.bottomMargin = Math.max(0, parentH - inner.bottom) + TvUiKit.dp(ctx, 14);
            subtitleOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        } else {
            int padH = TvUiKit.dp(ctx, 60);
            lp.leftMargin = padH;
            lp.rightMargin = padH;
            lp.bottomMargin = TvUiKit.dp(ctx, 86);
            subtitleOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        }
        subtitleOverlay.setLayoutParams(lp);
    }
}
