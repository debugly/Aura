package com.debugly.aura.tv.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.SeekBar;
import android.widget.TextView;

public final class TvUiKit {

    public static final int COLOR_BG_PRIMARY = Color.parseColor("#111319");
    public static final int COLOR_BG_TOPBAR = Color.parseColor("#171A22");
    public static final int COLOR_BG_CARD = Color.parseColor("#1C202A");
    public static final int COLOR_BG_CARD_ELEVATED = Color.parseColor("#242936");
    public static final int COLOR_BG_INPUT = Color.parseColor("#0D0F14");

    public static final int COLOR_ACCENT = Color.parseColor("#0A84FF");
    public static final int COLOR_ACCENT_BRIGHT = Color.parseColor("#47B2FF");
    public static final int COLOR_LIVE_CYAN = Color.parseColor("#2AC3DE");
    public static final int COLOR_SUCCESS = Color.parseColor("#34C759");
    public static final int COLOR_WARNING = Color.parseColor("#FF9F0A");
    public static final int COLOR_DANGER = Color.parseColor("#FF453A");

    public static final int COLOR_TEXT_PRIMARY = Color.parseColor("#F5F7FA");
    public static final int COLOR_TEXT_SECONDARY = Color.parseColor("#A6B0C3");
    public static final int COLOR_TEXT_MUTED = Color.parseColor("#6C768A");
    public static final int COLOR_BORDER_SUBTLE = Color.parseColor("#283040");

    private TvUiKit() {
    }

    public static int dp(Context context, float value) {
        return (int) (TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                context.getResources().getDisplayMetrics()
        ) + 0.5f);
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

    public static GradientDrawable verticalGradient(int topColor, int bottomColor, float radiusPx) {
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{topColor, bottomColor}
        );
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    public static void bindTvFocusStyle(final View view,
                                        final int normalBg,
                                        final int focusedBg,
                                        final int normalStroke,
                                        final int focusedStroke,
                                        final float radiusDp,
                                        final float focusScale) {
        bindTvFocusStyle(view, normalBg, focusedBg, normalStroke, focusedStroke, radiusDp, focusScale, null);
    }

    public static void bindTvFocusStyle(final View view,
                                        final int normalBg,
                                        final int focusedBg,
                                        final int normalStroke,
                                        final int focusedStroke,
                                        final float radiusDp,
                                        final float focusScale,
                                        final Runnable onFocusGained) {
        final Context ctx = view.getContext();
        final float radiusPx = dp(ctx, radiusDp);
        final int strokeNormalPx = dp(ctx, 1f);
        final int strokeFocusPx = dp(ctx, 2f);

        view.setFocusable(true);
        view.setClickable(true);
        boolean focusedNow = view.hasFocus();
        view.setBackground(roundedRect(
                focusedNow ? focusedBg : normalBg,
                radiusPx,
                focusedNow ? focusedStroke : normalStroke,
                focusedNow ? strokeFocusPx : strokeNormalPx
        ));
        float initScale = focusedNow ? focusScale : 1.0f;
        view.animate().cancel();
        view.setScaleX(initScale);
        view.setScaleY(initScale);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            view.setTranslationZ(focusedNow ? dp(ctx, 6) : 0f);
        }

        view.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(roundedRect(
                        hasFocus ? focusedBg : normalBg,
                        radiusPx,
                        hasFocus ? focusedStroke : normalStroke,
                        hasFocus ? strokeFocusPx : strokeNormalPx
                ));
                float targetScale = hasFocus ? focusScale : 1.0f;
                v.animate().scaleX(targetScale).scaleY(targetScale).setDuration(130).start();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    v.setTranslationZ(hasFocus ? dp(ctx, 6) : 0f);
                }
                if (hasFocus && onFocusGained != null) {
                    onFocusGained.run();
                }
            }
        });
    }

    public static TextView makeActionButton(Context ctx, String text, boolean isPrimary) {
        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btn.setTextColor(COLOR_TEXT_PRIMARY);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        int padH = dp(ctx, 14);
        int padV = dp(ctx, 7);
        btn.setPadding(padH, padV, padH, padV);

        int normalBg = isPrimary ? COLOR_ACCENT : Color.parseColor("#232836");
        int focusedBg = isPrimary ? Color.parseColor("#2494FF") : Color.parseColor("#30384C");
        int normalStroke = isPrimary ? COLOR_ACCENT_BRIGHT : Color.parseColor("#363F54");
        int focusedStroke = Color.WHITE;

        bindTvFocusStyle(btn, normalBg, focusedBg, normalStroke, focusedStroke, 8f, 1.04f);
        return btn;
    }

    public static TextView makeBadge(Context ctx, String text, int tintColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tv.setTextColor(tintColor);
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(1);
        int padH = dp(ctx, 9);
        int padV = dp(ctx, 2.5f);
        tv.setPadding(padH, padV, padH, padV);
        int bg = Color.argb(38, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor));
        int border = Color.argb(95, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor));
        tv.setBackground(roundedRect(bg, dp(ctx, 5), border, dp(ctx, 1)));
        return tv;
    }

    public static void stylePlayerSeekBar(Context ctx, SeekBar seekBar, final int trackHeightPx) {
        final int trackH = Math.max(2, trackHeightPx);
        final float radius = trackH / 2f;

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(Color.parseColor("#4DFFFFFF"));
        bg.setCornerRadius(radius);

        GradientDrawable secondary = new GradientDrawable();
        secondary.setShape(GradientDrawable.RECTANGLE);
        secondary.setColor(Color.parseColor("#77FFFFFF"));
        secondary.setCornerRadius(radius);
        ClipDrawable secondaryClip = new ClipDrawable(secondary, Gravity.START, ClipDrawable.HORIZONTAL);

        GradientDrawable progress = new GradientDrawable();
        progress.setShape(GradientDrawable.RECTANGLE);
        progress.setColor(COLOR_ACCENT);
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            for (int i = 0; i < 3; i++) {
                track.setLayerHeight(i, trackH);
                track.setLayerGravity(i, Gravity.CENTER_VERTICAL);
            }
        }

        final int thumbBox = Math.max(trackH + dp(ctx, 8), dp(ctx, 16));
        final int normalInset = dp(ctx, 2);

        GradientDrawable normalDot = new GradientDrawable();
        normalDot.setShape(GradientDrawable.OVAL);
        normalDot.setColor(Color.WHITE);
        normalDot.setStroke(dp(ctx, 1), Color.parseColor("#44000000"));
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

        GradientDrawable activeThumb = new GradientDrawable();
        activeThumb.setShape(GradientDrawable.OVAL);
        activeThumb.setColor(Color.WHITE);
        activeThumb.setStroke(dp(ctx, 2.5f), COLOR_ACCENT_BRIGHT);
        activeThumb.setSize(thumbBox, thumbBox);

        StateListDrawable thumb = new StateListDrawable();
        thumb.addState(new int[]{android.R.attr.state_focused}, activeThumb);
        thumb.addState(new int[]{android.R.attr.state_pressed}, activeThumb);
        thumb.addState(new int[0], normalThumb);

        seekBar.setProgressDrawable(track);
        seekBar.setThumb(thumb);
        seekBar.setThumbOffset(thumbBox / 2);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            seekBar.setSplitTrack(false);
        }
        seekBar.setBackground(null);
        int padH = thumbBox / 2;
        int padV = dp(ctx, 4);
        seekBar.setPadding(padH, padV, padH, padV);
    }
}
