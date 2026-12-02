package com.debugly.aura.mobile;

import android.app.Activity;
import android.app.Dialog;
import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Shared mobile design system & adaptive helpers for Aura's dedicated phone/tablet UI.
 * Touch-first (ripple feedback, bottom sheets, safe-area insets, dynamic portrait/landscape metrics).
 */
public final class MobileUiKit {

    // Deep cinematic dark palette tailored for OLED mobile screens
    public static final int COLOR_BG_CANVAS = Color.parseColor("#0B0D12");
    public static final int COLOR_BG_SURFACE = Color.parseColor("#131722");
    public static final int COLOR_BG_ELEVATED = Color.parseColor("#1B2130");
    public static final int COLOR_BG_SHEET = Color.parseColor("#151A26");
    public static final int COLOR_BG_INPUT = Color.parseColor("#0E1118");
    public static final int COLOR_BG_CHIP = Color.parseColor("#1C2233");

    public static final int COLOR_ACCENT = Color.parseColor("#0A84FF");
    public static final int COLOR_ACCENT_SOFT = Color.parseColor("#240A84FF");
    public static final int COLOR_ACCENT_BRIGHT = Color.parseColor("#5AC8FA");
    public static final int COLOR_LIVE_CYAN = Color.parseColor("#22D3EE");
    public static final int COLOR_SUCCESS = Color.parseColor("#30D158");
    public static final int COLOR_WARNING = Color.parseColor("#FF9F0A");
    public static final int COLOR_DANGER = Color.parseColor("#FF453A");

    public static final int COLOR_TEXT_PRIMARY = Color.parseColor("#F8FAFC");
    public static final int COLOR_TEXT_SECONDARY = Color.parseColor("#94A3B8");
    public static final int COLOR_TEXT_MUTED = Color.parseColor("#64748B");
    public static final int COLOR_BORDER_SUBTLE = Color.parseColor("#242C3F");
    public static final int COLOR_DIVIDER = Color.parseColor("#1D2434");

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

    public static Drawable rippleRounded(int fillColor, float radiusPx, int strokeColor, int strokeWidthPx) {
        GradientDrawable content = roundedRect(fillColor, radiusPx, strokeColor, strokeWidthPx);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            GradientDrawable mask = roundedRect(Color.WHITE, radiusPx, 0, 0);
            return new RippleDrawable(ColorStateList.valueOf(Color.parseColor("#33FFFFFF")), content, mask);
        }
        return content;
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
        btn.setTypeface(isPrimary ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        btn.setTextColor(isPrimary ? Color.WHITE : COLOR_TEXT_PRIMARY);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setClickable(true);
        btn.setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8));
        int bg = isPrimary ? COLOR_ACCENT : COLOR_BG_ELEVATED;
        int stroke = isPrimary ? COLOR_ACCENT_BRIGHT : COLOR_BORDER_SUBTLE;
        btn.setBackground(rippleRounded(bg, dp(ctx, 18), stroke, dp(ctx, 1)));
        return btn;
    }

    public static TextView makeIconChip(Context ctx, String text, int textColor, int bgColor, int strokeColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(textColor);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setClickable(true);
        tv.setPadding(dp(ctx, 11), dp(ctx, 7), dp(ctx, 11), dp(ctx, 7));
        tv.setBackground(rippleRounded(bgColor, dp(ctx, 16), strokeColor, dp(ctx, 1)));
        return tv;
    }

    public static TextView makeTag(Context ctx, String text, int tintColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setTextColor(tintColor);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(ctx, 8), dp(ctx, 3), dp(ctx, 8), dp(ctx, 3));
        int bg = Color.argb(36, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor));
        int border = Color.argb(90, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor));
        tv.setBackground(roundedRect(bg, dp(ctx, 6), border, dp(ctx, 1)));
        return tv;
    }

    /**
     * Creates an adaptive mobile BottomSheet-style dialog:
     * - Portrait: full-width bottom sheet with top rounded corners and drag handle
     * - Landscape: centered comfortable-width sheet (max 500dp) so it doesn't stretch awkwardly
     */
    public static Dialog createBottomSheetDialog(Activity activity, View contentView, float maxHeightRatio) {
        final Dialog dialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                window.setStatusBarColor(Color.parseColor("#88000000"));
                window.setNavigationBarColor(COLOR_BG_SHEET);
            }
        }

        FrameLayout backdrop = new FrameLayout(activity);
        backdrop.setBackgroundColor(Color.parseColor("#99000000"));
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

        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true); // prevent backdrop dismiss when tapping inside sheet
        sheet.setBackground(topRoundedRect(
                COLOR_BG_SHEET,
                dp(activity, 20),
                COLOR_BORDER_SUBTLE,
                dp(activity, 1)
        ));

        // Subtle drag handle pill
        View handle = new View(activity);
        handle.setBackground(roundedRect(Color.parseColor("#3B455B"), dp(activity, 2), 0, 0));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(activity, 40), dp(activity, 4));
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

        // Enforce max height after layout
        sheet.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (v.getHeight() > maxH && maxH > 0) {
                    ViewGroup.LayoutParams lp = v.getLayoutParams();
                    lp.height = maxH;
                    v.setLayoutParams(lp);
                }
            }
        });

        dialog.setContentView(backdrop);
        dialog.setCanceledOnTouchOutside(true);
        return dialog;
    }
}
