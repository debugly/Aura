package com.debugly.aura.mobile;

import android.app.Activity;
import android.app.Dialog;
import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import com.debugly.aura.ui.AuraAmbientBackdrop;
import com.debugly.aura.ui.AuraFonts;
import com.debugly.aura.ui.AuraPalette;
import com.debugly.aura.ui.AuraShapes;

/**
 * Shared mobile design system & adaptive helpers for Aura's dedicated phone/tablet UI.
 * Touch-first (ripple feedback, bottom sheets, safe-area insets, dynamic portrait/landscape metrics).
 */
public final class MobileUiKit {

    // Apple iOS 26 OLED dark system palette (ported from aerial-tv)
    public static final int COLOR_BG_CANVAS = AuraPalette.BG_BLACK;
    public static final int COLOR_BG_SURFACE = AuraPalette.BG_SURFACE;
    public static final int COLOR_BG_ELEVATED = AuraPalette.BG_ELEVATED;
    public static final int COLOR_BG_SHEET = AuraPalette.BG_SHEET;
    public static final int COLOR_BG_INPUT = AuraPalette.FILL_INPUT;
    public static final int COLOR_BG_CHIP = AuraPalette.FILL;

    public static final int COLOR_ACCENT = AuraPalette.BLUE;
    public static final int COLOR_ACCENT_SOFT = AuraPalette.BLUE_SOFT;
    public static final int COLOR_ACCENT_BRIGHT = AuraPalette.CYAN;
    public static final int COLOR_LIVE_CYAN = AuraPalette.LIVE_CYAN;
    public static final int COLOR_SUCCESS = AuraPalette.GREEN;
    public static final int COLOR_WARNING = AuraPalette.ORANGE;
    public static final int COLOR_DANGER = AuraPalette.RED;

    public static final int COLOR_TEXT_PRIMARY = AuraPalette.LABEL;
    public static final int COLOR_TEXT_SECONDARY = AuraPalette.SECONDARY_LABEL;
    public static final int COLOR_TEXT_MUTED = AuraPalette.MUTED_LABEL;
    public static final int COLOR_BORDER_SUBTLE = AuraPalette.HAIRLINE;
    public static final int COLOR_DIVIDER = AuraPalette.DIVIDER;

    private MobileUiKit() {
    }

    /**
     * Returns true when running on Android TV / Leanback television devices.
     * Phones and tablets return false and use the dedicated mobile UI.
     */
    public static boolean isTvDevice(Context context) {
        if (context == null) return false;
        UiModeManager uiModeManager = (UiModeManager) context.getSystemService(Context.UI_MODE_SERVICE);
        if (uiModeManager != null && uiModeManager.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) {
            return true;
        }
        PackageManager pm = context.getPackageManager();
        if (pm != null && pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                && !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)) {
            return true;
        }
        return false;
    }

    public static boolean isLandscape(Context context) {
        return context.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    public static int dp(Context context, float value) {
        return (int) (TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                context.getResources().getDisplayMetrics()
        ) + 0.5f);
    }

    public static int screenWidthPx(Context context) {
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        return dm.widthPixels;
    }

    public static int screenHeightPx(Context context) {
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        return dm.heightPixels;
    }

    public static int screenWidthDp(Context context) {
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        return (int) (dm.widthPixels / dm.density);
    }

    public static int getStatusBarHeight(Context context) {
        int resId = context.getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (resId > 0) {
            return context.getResources().getDimensionPixelSize(resId);
        }
        return dp(context, 24);
    }

    public static int getNavBarHeight(Context context) {
        int resId = context.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        if (resId > 0) {
            return context.getResources().getDimensionPixelSize(resId);
        }
        return 0;
    }

    /**
     * Configures dark translucent/colored system bars suitable for mobile browsing screens.
     */
    public static void setupEdgeToEdgeBars(Activity activity, boolean immersiveFullscreen) {
        Window window = activity.getWindow();
        if (window == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
            window.setStatusBarColor(immersiveFullscreen ? Color.TRANSPARENT : COLOR_BG_CANVAS);
            window.setNavigationBarColor(immersiveFullscreen ? Color.TRANSPARENT : COLOR_BG_CANVAS);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(lp);
        }
        View decor = window.getDecorView();
        if (immersiveFullscreen) {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            decor.setSystemUiVisibility(flags);
        } else {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        }
    }

    /**
     * Keeps system bars visible but transparent so a full-screen blurred backdrop can bleed edge-to-edge.
     */
    public static void setupTranslucentBackdropBars(Activity activity) {
        Window window = activity.getWindow();
        if (window == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(lp);
        }
        View decor = window.getDecorView();
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        );
    }

    /**
     * Creates a smooth Gaussian-like blurred copy of a bitmap via downscaling and a 3-pass separable box blur.
     * Works identically on API 21–36 with zero native/RenderScript dependencies and does not mutate the source.
     */
    public static Bitmap createBlurredBitmap(Bitmap source, int maxDim, int radius) {
        if (source == null || source.isRecycled() || source.getWidth() <= 0 || source.getHeight() <= 0) {
            return null;
        }
        int srcW = source.getWidth();
        int srcH = source.getHeight();
        float scale = Math.min(1f, (float) maxDim / (float) Math.max(srcW, srcH));
        int w = Math.max(4, Math.round(srcW * scale));
        int h = Math.max(4, Math.round(srcH * scale));

        Bitmap small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(small);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        canvas.drawBitmap(source, null, new Rect(0, 0, w, h), paint);

        int r = Math.max(1, Math.min(radius, Math.min(w, h) - 1));
        int[] src = new int[w * h];
        int[] dst = new int[w * h];
        small.getPixels(src, 0, w, 0, 0, w, h);

        for (int pass = 0; pass < 3; pass++) {
            boxBlurHorizontal(src, dst, w, h, r);
            boxBlurVertical(dst, src, w, h, r);
        }

        small.setPixels(src, 0, w, 0, 0, w, h);
        return small;
    }

    private static void boxBlurHorizontal(int[] src, int[] dst, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int y = 0; y < h; y++) {
            int rowOffset = y * w;
            int rSum = 0, gSum = 0, bSum = 0;
            for (int i = -r; i <= r; i++) {
                int x = Math.max(0, Math.min(w - 1, i));
                int px = src[rowOffset + x];
                rSum += (px >> 16) & 0xFF;
                gSum += (px >> 8) & 0xFF;
                bSum += px & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                dst[rowOffset + x] = 0xFF000000
                        | ((rSum / div) << 16)
                        | ((gSum / div) << 8)
                        | (bSum / div);
                int removeIdx = Math.max(0, x - r);
                int addIdx = Math.min(w - 1, x + r + 1);
                int pxOut = src[rowOffset + removeIdx];
                int pxIn = src[rowOffset + addIdx];
                rSum += ((pxIn >> 16) & 0xFF) - ((pxOut >> 16) & 0xFF);
                gSum += ((pxIn >> 8) & 0xFF) - ((pxOut >> 8) & 0xFF);
                bSum += (pxIn & 0xFF) - (pxOut & 0xFF);
            }
        }
    }

    private static void boxBlurVertical(int[] src, int[] dst, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int x = 0; x < w; x++) {
            int rSum = 0, gSum = 0, bSum = 0;
            for (int i = -r; i <= r; i++) {
                int y = Math.max(0, Math.min(h - 1, i));
                int px = src[y * w + x];
                rSum += (px >> 16) & 0xFF;
                gSum += (px >> 8) & 0xFF;
                bSum += px & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = 0xFF000000
                        | ((rSum / div) << 16)
                        | ((gSum / div) << 8)
                        | (bSum / div);
                int removeIdx = Math.max(0, y - r);
                int addIdx = Math.min(h - 1, y + r + 1);
                int pxOut = src[removeIdx * w + x];
                int pxIn = src[addIdx * w + x];
                rSum += ((pxIn >> 16) & 0xFF) - ((pxOut >> 16) & 0xFF);
                gSum += ((pxIn >> 8) & 0xFF) - ((pxOut >> 8) & 0xFF);
                bSum += (pxIn & 0xFF) - (pxOut & 0xFF);
            }
        }
    }

    public static GradientDrawable roundedRect(int fillColor, float radiusPx, int strokeColor, int strokeWidthPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fillColor);
        gd.setCornerRadius(radiusPx);
        if (strokeWidthPx > 0) {
            gd.setStroke(strokeWidthPx, strokeColor);
        }
        return gd;
    }

    public static GradientDrawable topRoundedRect(int fillColor, float radiusPx, int strokeColor, int strokeWidthPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fillColor);
        gd.setCornerRadii(new float[]{radiusPx, radiusPx, radiusPx, radiusPx, 0, 0, 0, 0});
        if (strokeWidthPx > 0) {
            gd.setStroke(strokeWidthPx, strokeColor);
        }
        return gd;
    }

    public static GradientDrawable verticalGradient(int topColor, int bottomColor, float radiusPx) {
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{topColor, bottomColor}
        );
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    public static Drawable smoothSurface(int fillColor, float radiusPx, int strokeColor, float strokeWidthPx) {
        return new AuraShapes.SmoothFillDrawable(fillColor, radiusPx, true, strokeColor, strokeWidthPx, false, 0f);
    }

    public static Drawable glassSheetDrawable(Context ctx, float radiusDp, boolean bottomCorners) {
        float rimPx = Math.max(1f, ctx.getResources().getDisplayMetrics().density * 1.1f);
        return new AuraShapes.SmoothFillDrawable(
                AuraPalette.BG_SHEET, dp(ctx, radiusDp), bottomCorners, 0, 0f, true, rimPx);
    }

    public static Drawable glassCardDrawable(Context ctx, float radiusDp) {
        float rimPx = Math.max(1f, ctx.getResources().getDisplayMetrics().density * 0.9f);
        return new AuraShapes.SmoothFillDrawable(
                0x5C141A29, dp(ctx, radiusDp), true, AuraPalette.HAIRLINE, dp(ctx, 1f), true, rimPx);
    }

    public static Drawable rippleSmooth(int fillColor, float radiusPx, int strokeColor, float strokeWidthPx) {
        Drawable content = new AuraShapes.SmoothFillDrawable(
                fillColor, radiusPx, true, strokeColor, strokeWidthPx, false, 0f);
        return AuraShapes.rippleSmooth(content, radiusPx, true);
    }

    public static Drawable rippleRounded(int fillColor, float radiusPx, int strokeColor, int strokeWidthPx) {
        return rippleSmooth(fillColor, radiusPx, strokeColor, strokeWidthPx);
    }

    public static AuraShapes.LiquidGlassDrawable liquidGlass(Context ctx, View anchor, float radiusDp,
                                                             boolean bottomCorners, boolean overVideo) {
        if (!overVideo) {
            AuraAmbientBackdrop.ensureGenerated();
        }
        AuraShapes.LiquidGlassDrawable glass = new AuraShapes.LiquidGlassDrawable(
                ctx, dp(ctx, radiusDp), bottomCorners, overVideo);
        if (anchor != null) {
            glass.setAnchorView(anchor);
        }
        return glass;
    }

    public static Drawable overlayGlassDrawable(Context ctx, float radiusDp) {
        return overlayGlassDrawable(ctx, radiusDp, AuraPalette.HAIRLINE_STRONG);
    }

    public static Drawable overlayGlassDrawable(Context ctx, float radiusDp, int strokeColor) {
        float r = dp(ctx, radiusDp);
        float rimPx = Math.max(1f, ctx.getResources().getDisplayMetrics().density);
        Drawable content = new AuraShapes.SmoothFillDrawable(
                AuraPalette.BG_VIDEO_GLASS, r, true, strokeColor, dp(ctx, 1f), true, rimPx);
        return AuraShapes.rippleSmooth(content, r, true);
    }

    public static FrameLayout makeGlassSpinnerPill(Context ctx) {
        FrameLayout pill = new FrameLayout(ctx);
        int size = dp(ctx, 64);
        pill.setLayoutParams(new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        pill.setBackground(liquidGlass(ctx, pill, 18f, true, true));
        ProgressBar spinner = new ProgressBar(ctx);
        int spSize = dp(ctx, 32);
        pill.addView(spinner, new FrameLayout.LayoutParams(spSize, spSize, Gravity.CENTER));
        return pill;
    }

    public static Drawable makeProgressBarDrawable(Context ctx, int fillColor) {
        float radius = dp(ctx, 4);
        GradientDrawable track = new GradientDrawable();
        track.setShape(GradientDrawable.RECTANGLE);
        track.setColor(AuraPalette.FILL_STRONG);
        track.setCornerRadius(radius);

        GradientDrawable fill = new GradientDrawable();
        fill.setShape(GradientDrawable.RECTANGLE);
        fill.setColor(fillColor);
        fill.setCornerRadius(radius);

        LayerDrawable ld = new LayerDrawable(new Drawable[]{
                track,
                new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL)
        });
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.progress);
        return ld;
    }

    /**
     * Rounded poster container that clips child ImageView to cornerDp AND paints the
     * 8% inner white glass rim on top of the artwork so CENTER_CROP images never hide it.
     */
    public static class MobilePosterFrame extends FrameLayout {
        private final float mCornerPx;
        private final float mRimPx;
        private final Paint mRimPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

        public MobilePosterFrame(Context ctx, float cornerDp) {
            super(ctx);
            mCornerPx = dp(ctx, cornerDp);
            mRimPx = Math.max(1f, ctx.getResources().getDisplayMetrics().density * 0.9f);
            setBackground(smoothSurface(AuraPalette.BG_SURFACE, mCornerPx, 0, 0f));
            clipToRoundedRect(this, mCornerPx);
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w > 0 && h > 0) {
                canvas.drawBitmap(
                        AuraShapes.rim(w, h, mCornerPx, mCornerPx, mRimPx, AuraShapes.RIM_AT_REST),
                        0f, 0f, mRimPaint
                );
            }
        }
    }

    private static final class MaxHeightLinearLayout extends LinearLayout {
        private int mMaxHeightPx;

        MaxHeightLinearLayout(Context ctx, int maxHeightPx) {
            super(ctx);
            mMaxHeightPx = maxHeightPx;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (mMaxHeightPx > 0) {
                int mode = MeasureSpec.getMode(heightMeasureSpec);
                int size = MeasureSpec.getSize(heightMeasureSpec);
                if (mode == MeasureSpec.UNSPECIFIED || size > mMaxHeightPx) {
                    heightMeasureSpec = MeasureSpec.makeMeasureSpec(mMaxHeightPx, MeasureSpec.AT_MOST);
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    public static void clipToRoundedRect(View view, final float radiusPx) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            view.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline outline) {
                    outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radiusPx);
                }
            });
            view.setClipToOutline(true);
        }
    }

    public static TextView makePillButton(Context ctx, String text, boolean isPrimary) {
        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        btn.setTypeface(isPrimary ? AuraFonts.semiBold(ctx) : AuraFonts.medium(ctx));
        btn.setTextColor(isPrimary ? Color.WHITE : COLOR_TEXT_PRIMARY);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setClickable(true);
        btn.setPadding(dp(ctx, 15), dp(ctx, 8), dp(ctx, 15), dp(ctx, 8));
        int bg = isPrimary ? COLOR_ACCENT : AuraPalette.FILL;
        int stroke = isPrimary ? 0x33FFFFFF : AuraPalette.HAIRLINE;
        btn.setBackground(rippleSmooth(bg, dp(ctx, 18), stroke, dp(ctx, 1)));
        return btn;
    }

    public static TextView makeIconChip(Context ctx, String text, int textColor, int bgColor, int strokeColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(AuraFonts.semiBold(ctx));
        tv.setTextColor(textColor);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setClickable(true);
        tv.setPadding(dp(ctx, 12), dp(ctx, 7), dp(ctx, 12), dp(ctx, 7));
        tv.setBackground(rippleSmooth(bgColor, dp(ctx, 16), strokeColor, dp(ctx, 1)));
        return tv;
    }

    public static TextView makeTag(Context ctx, String text, int tintColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setTypeface(AuraFonts.semiBold(ctx));
        tv.setTextColor(tintColor);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(ctx, 8), dp(ctx, 3), dp(ctx, 8), dp(ctx, 3));
        int bg = Color.argb(38, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor));
        int border = Color.argb(90, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor));
        tv.setBackground(smoothSurface(bg, dp(ctx, 7), border, dp(ctx, 1)));
        return tv;
    }

    /**
     * Creates an adaptive mobile BottomSheet-style dialog:
     * - Portrait: full-width bottom sheet with top rounded corners and drag handle
     * - Landscape: centered comfortable-width sheet (max 500dp) so it doesn't stretch awkwardly
     */
    public static Dialog createBottomSheetDialog(Activity activity, View contentView, float maxHeightRatio) {
        final Dialog dialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);

        FrameLayout backdrop = new FrameLayout(activity);
        backdrop.setBackgroundColor(0x8A000000);
        backdrop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });

        boolean land = isLandscape(activity);
        int sheetWidth = land
                ? Math.min(dp(activity, 520), (int) (screenWidthPx(activity) * 0.85f))
                : ViewGroup.LayoutParams.MATCH_PARENT;
        int maxH = (int) (screenHeightPx(activity) * maxHeightRatio);

        final MaxHeightLinearLayout sheet = new MaxHeightLinearLayout(activity, maxH);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true); // prevent backdrop dismiss when tapping inside sheet
        sheet.setBackground(liquidGlass(activity, sheet, 26f, false, false));

        final int initNavBottom = getNavBarHeight(activity);
        sheet.setPadding(0, 0, 0, initNavBottom);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            backdrop.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int bottom = insets.getSystemWindowInsetBottom();
                    int left = insets.getSystemWindowInsetLeft();
                    int right = insets.getSystemWindowInsetRight();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        DisplayCutout cutout = insets.getDisplayCutout();
                        if (cutout != null) {
                            left = Math.max(left, cutout.getSafeInsetLeft());
                            right = Math.max(right, cutout.getSafeInsetRight());
                            bottom = Math.max(bottom, cutout.getSafeInsetBottom());
                        }
                    }
                    sheet.setPadding(left, 0, right, bottom);
                    sheet.invalidate();
                    return insets;
                }
            });
        }

        // Subtle iOS drag handle pill
        View handle = new View(activity);
        handle.setBackground(smoothSurface(0x4DFFFFFF, dp(activity, 2.5f), 0, 0f));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(activity, 38), dp(activity, 4.5f));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.topMargin = dp(activity, 10);
        hLp.bottomMargin = dp(activity, 6);
        sheet.addView(handle, hLp);

        sheet.addView(contentView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                sheetWidth,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
        );
        backdrop.addView(sheet, sheetLp);

        dialog.setContentView(backdrop);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
                window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
                window.setStatusBarColor(Color.TRANSPARENT);
                window.setNavigationBarColor(Color.TRANSPARENT);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                window.setAttributes(lp);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.setNavigationBarContrastEnforced(false);
            }
            View decor = window.getDecorView();
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            );
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            backdrop.requestApplyInsets();
        }

        sheet.setTranslationY(dp(activity, 44));
        sheet.setAlpha(0f);
        sheet.post(new Runnable() {
            @Override
            public void run() {
                sheet.animate().translationY(0f).alpha(1f)
                        .setDuration(240)
                        .setInterpolator(AuraPalette.drawer())
                        .withEndAction(new Runnable() {
                            @Override
                            public void run() {
                                sheet.invalidate();
                            }
                        })
                        .start();
            }
        });

        dialog.setCanceledOnTouchOutside(true);
        return dialog;
    }

    /**
     * Styles a mobile video player SeekBar with a slim 3dp rounded track and a crisp circular thumb
     * (replacing the chunky legacy Theme.Black SeekBar appearance while keeping a generous touch target).
     */
    public static void stylePlayerSeekBar(Context ctx, SeekBar seekBar) {
        final int trackH = Math.max(2, dp(ctx, 3));
        final float radius = trackH / 2f;

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(0x38FFFFFF);
        bg.setCornerRadius(radius);

        GradientDrawable secondary = new GradientDrawable();
        secondary.setShape(GradientDrawable.RECTANGLE);
        secondary.setColor(0x66FFFFFF);
        secondary.setCornerRadius(radius);
        ClipDrawable secondaryClip = new ClipDrawable(secondary, Gravity.START, ClipDrawable.HORIZONTAL);

        GradientDrawable progress = new GradientDrawable();
        progress.setShape(GradientDrawable.RECTANGLE);
        progress.setColor(Color.WHITE);
        progress.setCornerRadius(radius);
        ClipDrawable progressClip = new ClipDrawable(progress, Gravity.START, ClipDrawable.HORIZONTAL);

        LayerDrawable track = new LayerDrawable(new Drawable[]{bg, secondaryClip, progressClip}) {
            @Override
            protected void onBoundsChange(Rect bounds) {
                int cy = bounds.centerY();
                int top = cy - trackH / 2;
                super.onBoundsChange(new Rect(bounds.left, top, bounds.right, top + trackH));
            }

            @Override
            public int getIntrinsicHeight() {
                return trackH;
            }
        };
        track.setId(0, android.R.id.background);
        track.setId(1, android.R.id.secondaryProgress);
        track.setId(2, android.R.id.progress);

        final int thumbBox = dp(ctx, 16);
        final int normalInset = dp(ctx, 2);

        GradientDrawable normalDot = new GradientDrawable();
        normalDot.setShape(GradientDrawable.OVAL);
        normalDot.setColor(Color.WHITE);
        normalDot.setStroke(dp(ctx, 1), Color.parseColor("#33000000"));
        normalDot.setSize(thumbBox - normalInset * 2, thumbBox - normalInset * 2);
        InsetDrawable normalThumb = new InsetDrawable(normalDot, normalInset) {
            @Override
            public int getIntrinsicWidth() {
                return thumbBox;
            }

            @Override
            public int getIntrinsicHeight() {
                return thumbBox;
            }
        };

        GradientDrawable pressedThumb = new GradientDrawable();
        pressedThumb.setShape(GradientDrawable.OVAL);
        pressedThumb.setColor(Color.WHITE);
        pressedThumb.setStroke(dp(ctx, 2), Color.parseColor("#800A84FF"));
        pressedThumb.setSize(thumbBox, thumbBox);

        StateListDrawable thumb = new StateListDrawable();
        thumb.addState(new int[]{android.R.attr.state_pressed}, pressedThumb);
        thumb.addState(new int[0], normalThumb);

        seekBar.setProgressDrawable(track);
        seekBar.setThumb(thumb);
        seekBar.setThumbOffset(thumbBox / 2);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            seekBar.setSplitTrack(false);
        }
        seekBar.setBackground(null);
        int padH = thumbBox / 2;
        seekBar.setPadding(padH, 0, padH, 0);
    }

    /**
     * Creates a crisp vector iOS-style left chevron back button matching the unified thin-line icon set.
     */
    public static PlayerIconView makeIosBackButton(final Context ctx) {
        PlayerIconView btn = new PlayerIconView(ctx, PlayerIconView.ICON_BACK, 19f);
        btn.setIconColor(COLOR_TEXT_PRIMARY);
        btn.setContentDescription("返回");
        btn.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, 36), dp(ctx, 36)));
        return btn;
    }

    /**
     * Unified thin-line vector icon view for mobile video players.
     * All icons share the exact same 1.75dp rounded stroke language on a normalized 24x24 grid.
     */
    public static final class PlayerIconView extends View {
        public static final int ICON_BACK = 0;
        public static final int ICON_PLAY = 1;
        public static final int ICON_PAUSE = 2;
        public static final int ICON_FULLSCREEN_ENTER = 3;
        public static final int ICON_FULLSCREEN_EXIT = 4;
        public static final int ICON_LOCKED = 5;
        public static final int ICON_UNLOCKED = 6;
        public static final int ICON_SEARCH = 7;
        public static final int ICON_LIVE = 8;
        public static final int ICON_SOURCES = 9;
        public static final int ICON_TAB_HOME = 10;
        public static final int ICON_TAB_HOME_ACTIVE = 11;
        public static final int ICON_TAB_PROFILE = 12;
        public static final int ICON_TAB_PROFILE_ACTIVE = 13;
        public static final int ICON_HISTORY = 14;
        public static final int ICON_FAVORITE = 15;
        public static final int ICON_FAVORITE_FILLED = 16;
        public static final int ICON_DOWNLOAD = 17;
        public static final int ICON_DOWNLOAD_DONE = 18;
        public static final int ICON_TRASH = 19;
        public static final int ICON_CHEVRON_RIGHT = 20;
        public static final int ICON_REFRESH = 21;
        public static final int ICON_CAST = 22;
        public static final int ICON_SCAN = 23;
        public static final int ICON_VIDEO = 24;
        public static final int ICON_PHOTO = 25;
        public static final int ICON_AUDIO = 26;
        public static final int ICON_FOLDER = 27;
        public static final int ICON_APK = 28;
        public static final int ICON_CHEVRON_DOWN = 29;
        public static final int ICON_CHEVRON_UP = 30;

        private int mIconType;
        private final float mIconSizePx;
        private final Paint mPaint;
        private final Paint mFillPaint;
        private final Path mPath = new Path();
        private final Path mFillPath = new Path();
        private final RectF mTmpRect = new RectF();

        public PlayerIconView(Context ctx, int iconType) {
            this(ctx, iconType, 19f);
        }

        public PlayerIconView(Context ctx, int iconType, float iconSizeDp) {
            super(ctx);
            mIconType = iconType;
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            mIconSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, iconSizeDp, dm);
            mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            mPaint.setColor(Color.WHITE);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1.75f, dm));
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);

            mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            mFillPaint.setColor(Color.WHITE);
            mFillPaint.setStyle(Paint.Style.FILL);

            setClickable(true);
            setFocusable(true);
            setBackground(rippleRounded(Color.TRANSPARENT, dp(ctx, 18), 0, 0));
        }

        public void setIconType(int iconType) {
            if (mIconType != iconType) {
                mIconType = iconType;
                invalidate();
            }
        }

        public int getIconColor() {
            return mPaint.getColor();
        }

        public void setIconColor(int color) {
            if (mPaint.getColor() != color) {
                mPaint.setColor(color);
                mFillPaint.setColor(color);
                invalidate();
            }
        }

        public void setStrokeWidthDp(float widthDp) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            mPaint.setStrokeWidth(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, widthDp, dm));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float scale = mIconSizePx / 24f;
            float ox = (getWidth() - mIconSizePx) * 0.5f;
            float oy = (getHeight() - mIconSizePx) * 0.5f;

            mPath.reset();
            mFillPath.reset();
            int fillAlpha = 0;

            switch (mIconType) {
                case ICON_BACK:
                    mPath.moveTo(ox + 15.2f * scale, oy + 5.2f * scale);
                    mPath.lineTo(ox + 8.4f * scale, oy + 12.0f * scale);
                    mPath.lineTo(ox + 15.2f * scale, oy + 18.8f * scale);
                    break;

                case ICON_CHEVRON_RIGHT:
                    mPath.moveTo(ox + 8.8f * scale, oy + 5.2f * scale);
                    mPath.lineTo(ox + 15.6f * scale, oy + 12.0f * scale);
                    mPath.lineTo(ox + 8.8f * scale, oy + 18.8f * scale);
                    break;

                case ICON_PLAY:
                    mPath.moveTo(ox + 8.0f * scale, oy + 5.4f * scale);
                    mPath.lineTo(ox + 18.4f * scale, oy + 12.0f * scale);
                    mPath.lineTo(ox + 8.0f * scale, oy + 18.6f * scale);
                    mPath.close();
                    break;

                case ICON_PAUSE:
                    mPath.moveTo(ox + 8.5f * scale, oy + 5.5f * scale);
                    mPath.lineTo(ox + 8.5f * scale, oy + 18.5f * scale);
                    mPath.moveTo(ox + 15.5f * scale, oy + 5.5f * scale);
                    mPath.lineTo(ox + 15.5f * scale, oy + 18.5f * scale);
                    break;

                case ICON_FULLSCREEN_ENTER:
                    // Four outward-pointing corners
                    mPath.moveTo(ox + 4.5f * scale, oy + 9.2f * scale);
                    mPath.lineTo(ox + 4.5f * scale, oy + 4.5f * scale);
                    mPath.lineTo(ox + 9.2f * scale, oy + 4.5f * scale);

                    mPath.moveTo(ox + 14.8f * scale, oy + 4.5f * scale);
                    mPath.lineTo(ox + 19.5f * scale, oy + 4.5f * scale);
                    mPath.lineTo(ox + 19.5f * scale, oy + 9.2f * scale);

                    mPath.moveTo(ox + 19.5f * scale, oy + 14.8f * scale);
                    mPath.lineTo(ox + 19.5f * scale, oy + 19.5f * scale);
                    mPath.lineTo(ox + 14.8f * scale, oy + 19.5f * scale);

                    mPath.moveTo(ox + 9.2f * scale, oy + 19.5f * scale);
                    mPath.lineTo(ox + 4.5f * scale, oy + 19.5f * scale);
                    mPath.lineTo(ox + 4.5f * scale, oy + 14.8f * scale);
                    break;

                case ICON_FULLSCREEN_EXIT:
                    // Four inward-pointing corners
                    mPath.moveTo(ox + 4.5f * scale, oy + 9.5f * scale);
                    mPath.lineTo(ox + 9.5f * scale, oy + 9.5f * scale);
                    mPath.lineTo(ox + 9.5f * scale, oy + 4.5f * scale);

                    mPath.moveTo(ox + 14.5f * scale, oy + 4.5f * scale);
                    mPath.lineTo(ox + 14.5f * scale, oy + 9.5f * scale);
                    mPath.lineTo(ox + 19.5f * scale, oy + 9.5f * scale);

                    mPath.moveTo(ox + 19.5f * scale, oy + 14.5f * scale);
                    mPath.lineTo(ox + 14.5f * scale, oy + 14.5f * scale);
                    mPath.lineTo(ox + 14.5f * scale, oy + 19.5f * scale);

                    mPath.moveTo(ox + 9.5f * scale, oy + 19.5f * scale);
                    mPath.lineTo(ox + 9.5f * scale, oy + 14.5f * scale);
                    mPath.lineTo(ox + 4.5f * scale, oy + 14.5f * scale);
                    break;

                case ICON_LOCKED:
                    mPath.moveTo(ox + 8.2f * scale, oy + 10.5f * scale);
                    mPath.lineTo(ox + 8.2f * scale, oy + 8.2f * scale);
                    mTmpRect.set(ox + 8.2f * scale, oy + 4.4f * scale, ox + 15.8f * scale, oy + 12.0f * scale);
                    mPath.arcTo(mTmpRect, 180f, 180f, false);
                    mPath.lineTo(ox + 15.8f * scale, oy + 10.5f * scale);

                    mTmpRect.set(ox + 5.6f * scale, oy + 10.5f * scale, ox + 18.4f * scale, oy + 19.5f * scale);
                    mPath.addRoundRect(mTmpRect, 2.2f * scale, 2.2f * scale, Path.Direction.CW);

                    mPath.moveTo(ox + 12.0f * scale, oy + 14.2f * scale);
                    mPath.lineTo(ox + 12.0f * scale, oy + 16.0f * scale);
                    break;

                case ICON_UNLOCKED:
                    mPath.moveTo(ox + 8.2f * scale, oy + 10.5f * scale);
                    mPath.lineTo(ox + 8.2f * scale, oy + 7.6f * scale);
                    mTmpRect.set(ox + 8.2f * scale, oy + 3.8f * scale, ox + 15.8f * scale, oy + 11.4f * scale);
                    mPath.arcTo(mTmpRect, 180f, 145f, false);

                    mTmpRect.set(ox + 5.6f * scale, oy + 10.5f * scale, ox + 18.4f * scale, oy + 19.5f * scale);
                    mPath.addRoundRect(mTmpRect, 2.2f * scale, 2.2f * scale, Path.Direction.CW);

                    mPath.moveTo(ox + 12.0f * scale, oy + 14.2f * scale);
                    mPath.lineTo(ox + 12.0f * scale, oy + 16.0f * scale);
                    break;

                case ICON_SEARCH:
                    mPath.addCircle(ox + 10.8f * scale, oy + 10.8f * scale, 6.2f * scale, Path.Direction.CW);
                    mPath.moveTo(ox + 15.4f * scale, oy + 15.4f * scale);
                    mPath.lineTo(ox + 19.6f * scale, oy + 19.6f * scale);
                    break;

                case ICON_LIVE: {
                    float cx = ox + 12.0f * scale;
                    float cy = oy + 12.0f * scale;
                    mPath.addCircle(cx, cy, 1.0f * scale, Path.Direction.CW);

                    float r1 = 4.4f * scale;
                    mTmpRect.set(cx - r1, cy - r1, cx + r1, cy + r1);
                    mPath.addArc(mTmpRect, 140f, 80f);
                    mPath.addArc(mTmpRect, -40f, 80f);

                    float r2 = 7.9f * scale;
                    mTmpRect.set(cx - r2, cy - r2, cx + r2, cy + r2);
                    mPath.addArc(mTmpRect, 134f, 92f);
                    mPath.addArc(mTmpRect, -46f, 92f);
                    break;
                }

                case ICON_SOURCES:
                    // Three stacked source layers
                    mPath.moveTo(ox + 12.0f * scale, oy + 4.0f * scale);
                    mPath.lineTo(ox + 19.6f * scale, oy + 8.2f * scale);
                    mPath.lineTo(ox + 12.0f * scale, oy + 12.4f * scale);
                    mPath.lineTo(ox + 4.4f * scale, oy + 8.2f * scale);
                    mPath.close();

                    mPath.moveTo(ox + 4.4f * scale, oy + 12.1f * scale);
                    mPath.lineTo(ox + 12.0f * scale, oy + 16.3f * scale);
                    mPath.lineTo(ox + 19.6f * scale, oy + 12.1f * scale);

                    mPath.moveTo(ox + 4.4f * scale, oy + 16.0f * scale);
                    mPath.lineTo(ox + 12.0f * scale, oy + 20.2f * scale);
                    mPath.lineTo(ox + 19.6f * scale, oy + 16.0f * scale);
                    break;

                case ICON_TAB_HOME: {
                    // Hollow thin-line home icon (unselected)
                    mPath.moveTo(ox + 3.5f * scale, oy + 10.5f * scale);
                    mPath.lineTo(ox + 12.0f * scale, oy + 3.7f * scale);
                    mPath.lineTo(ox + 20.5f * scale, oy + 10.5f * scale);

                    mPath.moveTo(ox + 5.6f * scale, oy + 9.1f * scale);
                    mPath.lineTo(ox + 5.6f * scale, oy + 18.4f * scale);
                    mPath.quadTo(ox + 5.6f * scale, oy + 20.0f * scale, ox + 7.2f * scale, oy + 20.0f * scale);
                    mPath.lineTo(ox + 16.8f * scale, oy + 20.0f * scale);
                    mPath.quadTo(ox + 18.4f * scale, oy + 20.0f * scale, ox + 18.4f * scale, oy + 18.4f * scale);
                    mPath.lineTo(ox + 18.4f * scale, oy + 9.1f * scale);

                    mPath.moveTo(ox + 9.7f * scale, oy + 20.0f * scale);
                    mPath.lineTo(ox + 9.7f * scale, oy + 14.9f * scale);
                    mPath.quadTo(ox + 9.7f * scale, oy + 13.5f * scale, ox + 11.1f * scale, oy + 13.5f * scale);
                    mPath.lineTo(ox + 12.9f * scale, oy + 13.5f * scale);
                    mPath.quadTo(ox + 14.3f * scale, oy + 13.5f * scale, ox + 14.3f * scale, oy + 14.9f * scale);
                    mPath.lineTo(ox + 14.3f * scale, oy + 20.0f * scale);
                    break;
                }

                case ICON_TAB_HOME_ACTIVE: {
                    // Solid filled home icon with cleanly carved doorway arch (WeChat-style active state)
                    mFillPath.moveTo(ox + 11.25f * scale, oy + 3.85f * scale);
                    mFillPath.quadTo(ox + 12.0f * scale, oy + 3.25f * scale, ox + 12.75f * scale, oy + 3.85f * scale);
                    mFillPath.lineTo(ox + 20.75f * scale, oy + 10.15f * scale);
                    mFillPath.quadTo(ox + 21.35f * scale, oy + 10.65f * scale, ox + 20.95f * scale, oy + 11.25f * scale);
                    mFillPath.quadTo(ox + 20.65f * scale, oy + 11.7f * scale, ox + 19.95f * scale, oy + 11.45f * scale);
                    mFillPath.lineTo(ox + 19.1f * scale, oy + 10.85f * scale);
                    mFillPath.lineTo(ox + 19.1f * scale, oy + 18.5f * scale);
                    mFillPath.quadTo(ox + 19.1f * scale, oy + 20.4f * scale, ox + 17.2f * scale, oy + 20.4f * scale);
                    mFillPath.lineTo(ox + 14.55f * scale, oy + 20.4f * scale);
                    mFillPath.lineTo(ox + 14.55f * scale, oy + 15.0f * scale);
                    mFillPath.quadTo(ox + 14.55f * scale, oy + 13.35f * scale, ox + 12.9f * scale, oy + 13.35f * scale);
                    mFillPath.lineTo(ox + 11.1f * scale, oy + 13.35f * scale);
                    mFillPath.quadTo(ox + 9.45f * scale, oy + 13.35f * scale, ox + 9.45f * scale, oy + 15.0f * scale);
                    mFillPath.lineTo(ox + 9.45f * scale, oy + 20.4f * scale);
                    mFillPath.lineTo(ox + 6.8f * scale, oy + 20.4f * scale);
                    mFillPath.quadTo(ox + 4.9f * scale, oy + 20.4f * scale, ox + 4.9f * scale, oy + 18.5f * scale);
                    mFillPath.lineTo(ox + 4.9f * scale, oy + 10.85f * scale);
                    mFillPath.lineTo(ox + 4.05f * scale, oy + 11.45f * scale);
                    mFillPath.quadTo(ox + 3.35f * scale, oy + 11.7f * scale, ox + 3.05f * scale, oy + 11.25f * scale);
                    mFillPath.quadTo(ox + 2.65f * scale, oy + 10.65f * scale, ox + 3.25f * scale, oy + 10.15f * scale);
                    mFillPath.close();
                    fillAlpha = 255;
                    break;
                }

                case ICON_TAB_PROFILE: {
                    // Hollow thin-line profile icon (unselected)
                    float headCx = ox + 12.0f * scale;
                    float headCy = oy + 8.1f * scale;
                    float headR = 3.65f * scale;
                    mPath.addCircle(headCx, headCy, headR, Path.Direction.CW);

                    mPath.moveTo(ox + 4.7f * scale, oy + 19.6f * scale);
                    mPath.cubicTo(
                            ox + 4.9f * scale, oy + 15.7f * scale,
                            ox + 7.9f * scale, oy + 13.8f * scale,
                            ox + 12.0f * scale, oy + 13.8f * scale
                    );
                    mPath.cubicTo(
                            ox + 16.1f * scale, oy + 13.8f * scale,
                            ox + 19.1f * scale, oy + 15.7f * scale,
                            ox + 19.3f * scale, oy + 19.6f * scale
                    );
                    break;
                }

                case ICON_TAB_PROFILE_ACTIVE: {
                    // Solid filled profile icon (WeChat-style active state)
                    float headCx = ox + 12.0f * scale;
                    float headCy = oy + 8.0f * scale;
                    float headR = 4.15f * scale;
                    mFillPath.addCircle(headCx, headCy, headR, Path.Direction.CW);

                    mFillPath.moveTo(ox + 4.2f * scale, oy + 19.2f * scale);
                    mFillPath.cubicTo(
                            ox + 4.4f * scale, oy + 15.1f * scale,
                            ox + 7.6f * scale, oy + 13.3f * scale,
                            ox + 12.0f * scale, oy + 13.3f * scale
                    );
                    mFillPath.cubicTo(
                            ox + 16.4f * scale, oy + 13.3f * scale,
                            ox + 19.6f * scale, oy + 15.1f * scale,
                            ox + 19.8f * scale, oy + 19.2f * scale
                    );
                    mFillPath.quadTo(ox + 19.8f * scale, oy + 20.4f * scale, ox + 18.3f * scale, oy + 20.4f * scale);
                    mFillPath.lineTo(ox + 5.7f * scale, oy + 20.4f * scale);
                    mFillPath.quadTo(ox + 4.2f * scale, oy + 20.4f * scale, ox + 4.2f * scale, oy + 19.2f * scale);
                    mFillPath.close();
                    fillAlpha = 255;
                    break;
                }

                case ICON_HISTORY: {
                    float cx = ox + 12.4f * scale;
                    float cy = oy + 12.0f * scale;
                    float r = 7.4f * scale;
                    mTmpRect.set(cx - r, cy - r, cx + r, cy + r);
                    mPath.addArc(mTmpRect, 206f, 314f);

                    // Counter-clockwise rewind arrowhead at top-left
                    mPath.moveTo(ox + 5.2f * scale, oy + 5.4f * scale);
                    mPath.lineTo(ox + 5.5f * scale, oy + 8.9f * scale);
                    mPath.lineTo(ox + 9.0f * scale, oy + 8.5f * scale);

                    // Precision clock hands
                    mPath.moveTo(cx, oy + 7.8f * scale);
                    mPath.lineTo(cx, cy);
                    mPath.lineTo(ox + 15.6f * scale, oy + 13.9f * scale);
                    break;
                }

                case ICON_FAVORITE:
                case ICON_FAVORITE_FILLED: {
                    float cx = ox + 12.0f * scale;
                    float cy = oy + 12.3f * scale;
                    float outerR = 8.1f * scale;
                    float innerR = 3.65f * scale;
                    for (int i = 0; i < 10; i++) {
                        double angleRad = Math.toRadians(-90.0 + i * 36.0);
                        float rad = (i % 2 == 0) ? outerR : innerR;
                        float px = cx + (float) (rad * Math.cos(angleRad));
                        float py = cy + (float) (rad * Math.sin(angleRad));
                        if (i == 0) {
                            mPath.moveTo(px, py);
                        } else {
                            mPath.lineTo(px, py);
                        }
                    }
                    mPath.close();
                    if (mIconType == ICON_FAVORITE_FILLED) {
                        mFillPath.set(mPath);
                        fillAlpha = 235;
                    }
                    break;
                }

                case ICON_DOWNLOAD:
                    // Downward arrow
                    mPath.moveTo(ox + 12.0f * scale, oy + 4.2f * scale);
                    mPath.lineTo(ox + 12.0f * scale, oy + 14.8f * scale);
                    mPath.moveTo(ox + 7.8f * scale, oy + 10.9f * scale);
                    mPath.lineTo(ox + 12.0f * scale, oy + 15.1f * scale);
                    mPath.lineTo(ox + 16.2f * scale, oy + 10.9f * scale);

                    // Rounded receiver tray
                    mPath.moveTo(ox + 4.7f * scale, oy + 15.4f * scale);
                    mPath.lineTo(ox + 4.7f * scale, oy + 17.8f * scale);
                    mPath.quadTo(ox + 4.7f * scale, oy + 19.6f * scale, ox + 6.5f * scale, oy + 19.6f * scale);
                    mPath.lineTo(ox + 17.5f * scale, oy + 19.6f * scale);
                    mPath.quadTo(ox + 19.3f * scale, oy + 19.6f * scale, ox + 19.3f * scale, oy + 17.8f * scale);
                    mPath.lineTo(ox + 19.3f * scale, oy + 15.4f * scale);
                    break;

                case ICON_DOWNLOAD_DONE: {
                    float cx = ox + 12.0f * scale;
                    float cy = oy + 12.0f * scale;
                    float r = 7.9f * scale;
                    mPath.addCircle(cx, cy, r, Path.Direction.CW);
                    mFillPath.addCircle(cx, cy, r, Path.Direction.CW);
                    fillAlpha = 46;

                    mPath.moveTo(ox + 8.4f * scale, oy + 12.2f * scale);
                    mPath.lineTo(ox + 10.9f * scale, oy + 14.8f * scale);
                    mPath.lineTo(ox + 15.9f * scale, oy + 9.4f * scale);
                    break;
                }

                case ICON_TRASH: {
                    // Lid bar
                    mPath.moveTo(ox + 3.5f * scale, oy + 6.5f * scale);
                    mPath.lineTo(ox + 20.5f * scale, oy + 6.5f * scale);

                    // Top handle arch
                    mPath.moveTo(ox + 9.0f * scale, oy + 6.5f * scale);
                    mPath.lineTo(ox + 9.0f * scale, oy + 4.4f * scale);
                    mPath.quadTo(ox + 9.0f * scale, oy + 3.0f * scale, ox + 10.4f * scale, oy + 3.0f * scale);
                    mPath.lineTo(ox + 13.6f * scale, oy + 3.0f * scale);
                    mPath.quadTo(ox + 15.0f * scale, oy + 3.0f * scale, ox + 15.0f * scale, oy + 4.4f * scale);
                    mPath.lineTo(ox + 15.0f * scale, oy + 6.5f * scale);

                    // Bin body (wider & taller so inner ribs stay crisp at small sizes)
                    mPath.moveTo(ox + 5.5f * scale, oy + 6.5f * scale);
                    mPath.lineTo(ox + 6.4f * scale, oy + 19.2f * scale);
                    mPath.quadTo(ox + 6.5f * scale, oy + 21.0f * scale, ox + 8.3f * scale, oy + 21.0f * scale);
                    mPath.lineTo(ox + 15.7f * scale, oy + 21.0f * scale);
                    mPath.quadTo(ox + 17.5f * scale, oy + 21.0f * scale, ox + 17.6f * scale, oy + 19.2f * scale);
                    mPath.lineTo(ox + 18.5f * scale, oy + 6.5f * scale);

                    // Subtle body tint
                    mFillPath.moveTo(ox + 5.8f * scale, oy + 6.8f * scale);
                    mFillPath.lineTo(ox + 6.6f * scale, oy + 19.1f * scale);
                    mFillPath.quadTo(ox + 6.7f * scale, oy + 20.7f * scale, ox + 8.3f * scale, oy + 20.7f * scale);
                    mFillPath.lineTo(ox + 15.7f * scale, oy + 20.7f * scale);
                    mFillPath.quadTo(ox + 17.3f * scale, oy + 20.7f * scale, ox + 17.4f * scale, oy + 19.1f * scale);
                    mFillPath.lineTo(ox + 18.2f * scale, oy + 6.8f * scale);
                    mFillPath.close();
                    fillAlpha = 28;

                    // Two evenly spaced inner vertical ribs
                    mPath.moveTo(ox + 10.0f * scale, oy + 10.5f * scale);
                    mPath.lineTo(ox + 10.0f * scale, oy + 17.0f * scale);
                    mPath.moveTo(ox + 14.0f * scale, oy + 10.5f * scale);
                    mPath.lineTo(ox + 14.0f * scale, oy + 17.0f * scale);
                    break;
                }

                case ICON_REFRESH: {
                    float cx = ox + 12.0f * scale;
                    float cy = oy + 12.0f * scale;
                    float r = 7.3f * scale;
                    mTmpRect.set(cx - r, cy - r, cx + r, cy + r);
                    mPath.addArc(mTmpRect, 25f, 300f);

                    mPath.moveTo(ox + 18.9f * scale, oy + 5.4f * scale);
                    mPath.lineTo(ox + 18.5f * scale, oy + 8.9f * scale);
                    mPath.lineTo(ox + 15.0f * scale, oy + 8.5f * scale);
                    break;
                }

                case ICON_CAST: {
                    // Screen frame (top-left, top-right, right, bottom-right)
                    mPath.moveTo(ox + 3.5f * scale, oy + 9.2f * scale);
                    mPath.lineTo(ox + 3.5f * scale, oy + 7.0f * scale);
                    mPath.quadTo(ox + 3.5f * scale, oy + 5.2f * scale, ox + 5.3f * scale, oy + 5.2f * scale);
                    mPath.lineTo(ox + 18.7f * scale, oy + 5.2f * scale);
                    mPath.quadTo(ox + 20.5f * scale, oy + 5.2f * scale, ox + 20.5f * scale, oy + 7.0f * scale);
                    mPath.lineTo(ox + 20.5f * scale, oy + 17.0f * scale);
                    mPath.quadTo(ox + 20.5f * scale, oy + 18.8f * scale, ox + 18.7f * scale, oy + 18.8f * scale);
                    mPath.lineTo(ox + 13.8f * scale, oy + 18.8f * scale);

                    // Cast signal arcs from bottom-left corner
                    float ax = ox + 3.5f * scale;
                    float ay = oy + 18.8f * scale;
                    mTmpRect.set(ax - 3.6f * scale, ay - 3.6f * scale, ax + 3.6f * scale, ay + 3.6f * scale);
                    mPath.addArc(mTmpRect, 270f, 90f);
                    mTmpRect.set(ax - 7.0f * scale, ay - 7.0f * scale, ax + 7.0f * scale, ay + 7.0f * scale);
                    mPath.addArc(mTmpRect, 270f, 90f);
                    mPath.addCircle(ax + 0.6f * scale, ay - 0.6f * scale, 0.7f * scale, Path.Direction.CW);
                    break;
                }

                case ICON_SCAN: {
                    // Four corner brackets
                    mPath.moveTo(ox + 4.2f * scale, oy + 8.4f * scale);
                    mPath.lineTo(ox + 4.2f * scale, oy + 5.8f * scale);
                    mPath.quadTo(ox + 4.2f * scale, oy + 4.2f * scale, ox + 5.8f * scale, oy + 4.2f * scale);
                    mPath.lineTo(ox + 8.4f * scale, oy + 4.2f * scale);

                    mPath.moveTo(ox + 15.6f * scale, oy + 4.2f * scale);
                    mPath.lineTo(ox + 18.2f * scale, oy + 4.2f * scale);
                    mPath.quadTo(ox + 19.8f * scale, oy + 4.2f * scale, ox + 19.8f * scale, oy + 5.8f * scale);
                    mPath.lineTo(ox + 19.8f * scale, oy + 8.4f * scale);

                    mPath.moveTo(ox + 19.8f * scale, oy + 15.6f * scale);
                    mPath.lineTo(ox + 19.8f * scale, oy + 18.2f * scale);
                    mPath.quadTo(ox + 19.8f * scale, oy + 19.8f * scale, ox + 18.2f * scale, oy + 19.8f * scale);
                    mPath.lineTo(ox + 15.6f * scale, oy + 19.8f * scale);

                    mPath.moveTo(ox + 8.4f * scale, oy + 19.8f * scale);
                    mPath.lineTo(ox + 5.8f * scale, oy + 19.8f * scale);
                    mPath.quadTo(ox + 4.2f * scale, oy + 19.8f * scale, ox + 4.2f * scale, oy + 18.2f * scale);
                    mPath.lineTo(ox + 4.2f * scale, oy + 15.6f * scale);

                    // Center scan line
                    mPath.moveTo(ox + 6.2f * scale, oy + 12.0f * scale);
                    mPath.lineTo(ox + 17.8f * scale, oy + 12.0f * scale);
                    break;
                }

                case ICON_VIDEO: {
                    mTmpRect.set(ox + 3.5f * scale, oy + 6.0f * scale, ox + 15.6f * scale, oy + 18.0f * scale);
                    mPath.addRoundRect(mTmpRect, 2.5f * scale, 2.5f * scale, Path.Direction.CW);
                    mPath.moveTo(ox + 15.6f * scale, oy + 10.2f * scale);
                    mPath.lineTo(ox + 20.4f * scale, oy + 7.4f * scale);
                    mPath.lineTo(ox + 20.4f * scale, oy + 16.6f * scale);
                    mPath.lineTo(ox + 15.6f * scale, oy + 13.8f * scale);
                    break;
                }

                case ICON_PHOTO: {
                    mTmpRect.set(ox + 3.8f * scale, oy + 4.8f * scale, ox + 20.2f * scale, oy + 19.2f * scale);
                    mPath.addRoundRect(mTmpRect, 2.6f * scale, 2.6f * scale, Path.Direction.CW);
                    mPath.addCircle(ox + 9.0f * scale, oy + 9.4f * scale, 1.5f * scale, Path.Direction.CW);
                    mPath.moveTo(ox + 4.6f * scale, oy + 17.0f * scale);
                    mPath.lineTo(ox + 9.8f * scale, oy + 12.6f * scale);
                    mPath.lineTo(ox + 13.2f * scale, oy + 15.6f * scale);
                    mPath.lineTo(ox + 16.0f * scale, oy + 13.0f * scale);
                    mPath.lineTo(ox + 19.6f * scale, oy + 16.8f * scale);
                    break;
                }

                case ICON_AUDIO: {
                    mPath.moveTo(ox + 9.5f * scale, oy + 17.0f * scale);
                    mPath.lineTo(ox + 9.5f * scale, oy + 6.5f * scale);
                    mPath.lineTo(ox + 18.8f * scale, oy + 4.5f * scale);
                    mPath.lineTo(ox + 18.8f * scale, oy + 15.0f * scale);
                    mPath.addCircle(ox + 7.2f * scale, oy + 17.4f * scale, 2.4f * scale, Path.Direction.CW);
                    mPath.addCircle(ox + 16.5f * scale, oy + 15.4f * scale, 2.4f * scale, Path.Direction.CW);
                    break;
                }

                case ICON_FOLDER: {
                    mPath.moveTo(ox + 3.6f * scale, oy + 7.2f * scale);
                    mPath.quadTo(ox + 3.6f * scale, oy + 5.2f * scale, ox + 5.6f * scale, oy + 5.2f * scale);
                    mPath.lineTo(ox + 9.6f * scale, oy + 5.2f * scale);
                    mPath.lineTo(ox + 11.4f * scale, oy + 7.6f * scale);
                    mPath.lineTo(ox + 18.4f * scale, oy + 7.6f * scale);
                    mPath.quadTo(ox + 20.4f * scale, oy + 7.6f * scale, ox + 20.4f * scale, oy + 9.6f * scale);
                    mPath.lineTo(ox + 20.4f * scale, oy + 17.0f * scale);
                    mPath.quadTo(ox + 20.4f * scale, oy + 19.0f * scale, ox + 18.4f * scale, oy + 19.0f * scale);
                    mPath.lineTo(ox + 5.6f * scale, oy + 19.0f * scale);
                    mPath.quadTo(ox + 3.6f * scale, oy + 19.0f * scale, ox + 3.6f * scale, oy + 17.0f * scale);
                    mPath.close();
                    break;
                }

                case ICON_APK: {
                    // 3D package box outline
                    mPath.moveTo(ox + 12.0f * scale, oy + 3.6f * scale);
                    mPath.lineTo(ox + 19.8f * scale, oy + 7.8f * scale);
                    mPath.lineTo(ox + 19.8f * scale, oy + 16.2f * scale);
                    mPath.lineTo(ox + 12.0f * scale, oy + 20.4f * scale);
                    mPath.lineTo(ox + 4.2f * scale, oy + 16.2f * scale);
                    mPath.lineTo(ox + 4.2f * scale, oy + 7.8f * scale);
                    mPath.close();
                    mPath.moveTo(ox + 4.2f * scale, oy + 7.8f * scale);
                    mPath.lineTo(ox + 12.0f * scale, oy + 12.0f * scale);
                    mPath.lineTo(ox + 19.8f * scale, oy + 7.8f * scale);
                    mPath.moveTo(ox + 12.0f * scale, oy + 12.0f * scale);
                    mPath.lineTo(ox + 12.0f * scale, oy + 20.4f * scale);
                    break;
                }

                case ICON_CHEVRON_DOWN:
                    mPath.moveTo(ox + 5.8f * scale, oy + 9.2f * scale);
                    mPath.lineTo(ox + 12.0f * scale, oy + 15.2f * scale);
                    mPath.lineTo(ox + 18.2f * scale, oy + 9.2f * scale);
                    break;

                case ICON_CHEVRON_UP:
                    mPath.moveTo(ox + 5.8f * scale, oy + 14.8f * scale);
                    mPath.lineTo(ox + 12.0f * scale, oy + 8.8f * scale);
                    mPath.lineTo(ox + 18.2f * scale, oy + 14.8f * scale);
                    break;

                default:
                    break;
            }
            if (fillAlpha > 0 && !mFillPath.isEmpty()) {
                int baseColor = mPaint.getColor();
                mFillPaint.setColor(Color.argb(fillAlpha, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor)));
                canvas.drawPath(mFillPath, mFillPaint);
            }
            if (mIconType == ICON_TRASH) {
                float origStroke = mPaint.getStrokeWidth();
                float maxCrispStroke = 2.0f * scale;
                if (origStroke > maxCrispStroke) {
                    mPaint.setStrokeWidth(maxCrispStroke);
                    canvas.drawPath(mPath, mPaint);
                    mPaint.setStrokeWidth(origStroke);
                } else {
                    canvas.drawPath(mPath, mPaint);
                }
            } else {
                canvas.drawPath(mPath, mPaint);
            }
        }
    }
}
