package com.debugly.aura.tv.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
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
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import com.debugly.aura.mobile.MobileUiKit;
import com.debugly.aura.ui.AuraAmbientBackdrop;
import com.debugly.aura.ui.AuraFonts;
import com.debugly.aura.ui.AuraPalette;
import com.debugly.aura.ui.AuraShapes;

import java.util.WeakHashMap;

/**
 * Android TV design system powered by the ported Aerial Lite visual engine
 * (Apple 60% continuous squircle corners, Liquid Glass, tvOS white-plate focus, Inter font).
 */
public final class TvUiKit {

    public static final int COLOR_BG_PRIMARY = AuraPalette.BG_CANVAS;
    public static final int COLOR_BG_TOPBAR = AuraPalette.BG_BAR_GLASS;
    public static final int COLOR_BG_CARD = AuraPalette.BG_SURFACE;
    public static final int COLOR_BG_CARD_ELEVATED = AuraPalette.BG_ELEVATED;
    public static final int COLOR_BG_INPUT = AuraPalette.FILL_INPUT;

    public static final int COLOR_ACCENT = AuraPalette.BLUE;
    public static final int COLOR_ACCENT_BRIGHT = AuraPalette.CYAN;
    public static final int COLOR_LIVE_CYAN = AuraPalette.LIVE_CYAN;
    public static final int COLOR_SUCCESS = AuraPalette.GREEN;
    public static final int COLOR_WARNING = AuraPalette.ORANGE;
    public static final int COLOR_DANGER = AuraPalette.RED;

    public static final int COLOR_TEXT_PRIMARY = AuraPalette.LABEL;
    public static final int COLOR_TEXT_SECONDARY = AuraPalette.SECONDARY_LABEL;
    public static final int COLOR_TEXT_MUTED = AuraPalette.MUTED_LABEL;
    public static final int COLOR_BORDER_SUBTLE = AuraPalette.HAIRLINE;

    private static final WeakHashMap<View, Integer> SAVED_CHILD_COLORS = new WeakHashMap<>();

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

    public static Drawable smoothRect(int fillColor, float radiusPx, int strokeColor, float strokeWidthPx) {
        return new AuraShapes.SmoothFillDrawable(fillColor, radiusPx, true, strokeColor, strokeWidthPx, false, 0f);
    }

    public static Drawable smoothRect(int fillColor, float radiusPx, int strokeColor, float strokeWidthPx, boolean withGlassEdge, float rimPx) {
        return new AuraShapes.SmoothFillDrawable(fillColor, radiusPx, true, strokeColor, strokeWidthPx, withGlassEdge, rimPx);
    }

    public static AuraShapes.LiquidGlassDrawable glassPanel(Context ctx, float cornerDp, boolean overVideo, boolean bottomCorners) {
        return new AuraShapes.LiquidGlassDrawable(ctx, dp(ctx, cornerDp), bottomCorners, overVideo);
    }

    public static AuraShapes.LiquidGlassDrawable glassPanel(Context ctx, View anchor, float cornerDp, boolean overVideo, boolean bottomCorners) {
        if (!overVideo) {
            AuraAmbientBackdrop.ensureGenerated();
        }
        AuraShapes.LiquidGlassDrawable glass = new AuraShapes.LiquidGlassDrawable(ctx, dp(ctx, cornerDp), bottomCorners, overVideo);
        glass.setAnchorView(anchor);
        return glass;
    }

    public static FrameLayout makeGlassSpinnerPill(Context ctx) {
        FrameLayout pill = new FrameLayout(ctx);
        int size = dp(ctx, 72);
        pill.setLayoutParams(new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        pill.setBackground(glassPanel(ctx, pill, 20f, true, true));
        ProgressBar spinner = new ProgressBar(ctx);
        int spSize = dp(ctx, 36);
        pill.addView(spinner, new FrameLayout.LayoutParams(spSize, spSize, Gravity.CENTER));
        return pill;
    }

    /**
     * Rounded continuous-corner poster frame that clips child ImageViews and paints the
     * 8% resting inner white rim above the artwork.
     */
    public static class PosterClipFrame extends FrameLayout {
        private final float mCornerPx;
        private final float mRimPx;
        private final Paint mRimPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

        public PosterClipFrame(Context ctx, float cornerDp) {
            super(ctx);
            mCornerPx = dp(ctx, cornerDp);
            mRimPx = Math.max(1f, dp(ctx, 1f));
            setBackground(smoothRect(AuraPalette.BG_ELEVATED, mCornerPx, 0, 0f));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View v, Outline outline) {
                        outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), mCornerPx);
                    }
                });
                setClipToOutline(true);
            }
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
        final float strokeNormalPx = dp(ctx, 1f);
        final float strokeFocusPx = dp(ctx, 2f);

        view.setFocusable(true);
        view.setClickable(true);
        boolean focusedNow = view.hasFocus();
        view.setBackground(smoothRect(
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
            view.setTranslationZ(focusedNow ? dp(ctx, 7) : 0f);
        }

        view.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(smoothRect(
                        hasFocus ? focusedBg : normalBg,
                        radiusPx,
                        hasFocus ? focusedStroke : normalStroke,
                        hasFocus ? strokeFocusPx : strokeNormalPx
                ));
                float targetScale = hasFocus ? focusScale : 1.0f;
                v.animate().scaleX(targetScale).scaleY(targetScale)
                        .setDuration(140)
                        .setInterpolator(AuraPalette.easeOut())
                        .start();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    v.setTranslationZ(hasFocus ? dp(ctx, 7) : 0f);
                }
                if (hasFocus && onFocusGained != null) {
                    onFocusGained.run();
                }
            }
        });
    }

    /**
     * tvOS signature high-contrast focus treatment:
     * resting surface uses translucent/tinted Apple dark fill; focused surface flips to
     * near-white (#F5F5F7) plate with dark ink (#1D1D1F) text and icon tint.
     */
    public static void bindTvWhitePlateFocus(final View view,
                                             final int normalBg,
                                             final int normalStroke,
                                             final float radiusDp,
                                             final float focusScale,
                                             final Runnable onFocusGained) {
        int inferredText = (view instanceof TextView)
                ? ((TextView) view).getCurrentTextColor()
                : AuraPalette.LABEL;
        bindTvWhitePlateFocus(view, normalBg, normalStroke, inferredText, radiusDp, focusScale, onFocusGained);
    }

    public static void bindTvWhitePlateFocus(final View view,
                                             final int normalBg,
                                             final int normalStroke,
                                             final int normalTextColor,
                                             final float radiusDp,
                                             final float focusScale,
                                             final Runnable onFocusGained) {
        bindTvWhitePlateFocus(view, normalBg, normalStroke, normalTextColor, AuraPalette.ON_FOCUS,
                radiusDp, focusScale, onFocusGained);
    }

    public static void bindTvWhitePlateFocus(final View view,
                                             final int normalBg,
                                             final int normalStroke,
                                             final int normalTextColor,
                                             final int focusedTextColor,
                                             final float radiusDp,
                                             final float focusScale,
                                             final Runnable onFocusGained) {
        final Context ctx = view.getContext();
        final float radiusPx = dp(ctx, radiusDp);
        final float strokeNormalPx = dp(ctx, 1f);
        final float strokeFocusPx = dp(ctx, 1f);

        view.setFocusable(true);
        view.setClickable(true);

        boolean focusedNow = view.hasFocus();
        if (view instanceof TextView) {
            SAVED_CHILD_COLORS.put(view, normalTextColor);
        } else if (view instanceof MobileUiKit.PlayerIconView) {
            SAVED_CHILD_COLORS.put(view, normalTextColor);
        } else if (view instanceof ViewGroup && !focusedNow) {
            snapshotGroupColors((ViewGroup) view);
        }

        applyWhitePlateState(view, focusedNow, normalBg, normalStroke, normalTextColor, focusedTextColor,
                radiusPx, strokeNormalPx, strokeFocusPx, focusScale, false);

        view.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                applyWhitePlateState(v, hasFocus, normalBg, normalStroke, normalTextColor, focusedTextColor,
                        radiusPx, strokeNormalPx, strokeFocusPx, focusScale, true);
                if (hasFocus && onFocusGained != null) {
                    onFocusGained.run();
                }
            }
        });
    }

    private static void snapshotGroupColors(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof TextView) {
                SAVED_CHILD_COLORS.put(child, ((TextView) child).getCurrentTextColor());
            } else if (child instanceof MobileUiKit.PlayerIconView) {
                SAVED_CHILD_COLORS.put(child, ((MobileUiKit.PlayerIconView) child).getIconColor());
            } else if (child instanceof ViewGroup) {
                snapshotGroupColors((ViewGroup) child);
            }
        }
    }

    private static void applyWhitePlateState(View v, boolean hasFocus,
                                             int normalBg, int normalStroke, int normalTextColor,
                                             int focusedTextColor,
                                             float radiusPx, float strokeNormalPx, float strokeFocusPx,
                                             float focusScale, boolean animate) {
        Context ctx = v.getContext();
        int bg = hasFocus ? AuraPalette.FOCUS : normalBg;
        int stroke = hasFocus ? 0x33FFFFFF : normalStroke;
        float sw = hasFocus ? strokeFocusPx : strokeNormalPx;
        v.setBackground(smoothRect(bg, radiusPx, stroke, sw));

        if (v instanceof TextView) {
            ((TextView) v).setTextColor(hasFocus ? focusedTextColor : normalTextColor);
        } else if (v instanceof MobileUiKit.PlayerIconView) {
            Integer saved = SAVED_CHILD_COLORS.get(v);
            int rest = saved != null ? saved : normalTextColor;
            ((MobileUiKit.PlayerIconView) v).setIconColor(hasFocus ? focusedTextColor : rest);
        } else if (v instanceof ViewGroup) {
            tintGroupChildren((ViewGroup) v, hasFocus, focusedTextColor);
        }

        float targetScale = hasFocus ? focusScale : 1.0f;
        if (animate) {
            v.animate().scaleX(targetScale).scaleY(targetScale)
                    .setDuration(140)
                    .setInterpolator(AuraPalette.easeOut())
                    .start();
        } else {
            v.animate().cancel();
            v.setScaleX(targetScale);
            v.setScaleY(targetScale);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            v.setTranslationZ(hasFocus ? dp(ctx, 8) : 0f);
        }
    }

    private static void tintGroupChildren(ViewGroup group, boolean focused, int focusedTextColor) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof TextView) {
                Integer saved = SAVED_CHILD_COLORS.get(child);
                int rest = saved != null ? saved : AuraPalette.LABEL;
                ((TextView) child).setTextColor(focused ? focusedTextColor : rest);
            } else if (child instanceof MobileUiKit.PlayerIconView) {
                Integer saved = SAVED_CHILD_COLORS.get(child);
                int rest = saved != null ? saved : AuraPalette.LABEL;
                ((MobileUiKit.PlayerIconView) child).setIconColor(focused ? focusedTextColor : rest);
            } else if (child instanceof ViewGroup) {
                tintGroupChildren((ViewGroup) child, focused, focusedTextColor);
            }
        }
    }

    public static TextView makeActionButton(Context ctx, String text, boolean isPrimary) {
        int normalBg = isPrimary ? AuraPalette.BLUE : AuraPalette.FILL;
        int normalStroke = isPrimary ? 0x33FFFFFF : AuraPalette.HAIRLINE;
        return makeTintedActionButton(ctx, text, normalBg, normalStroke, AuraPalette.LABEL);
    }

    public static TextView makeTintedActionButton(Context ctx, String text,
                                                  int normalBg, int normalStroke, int normalTextColor) {
        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btn.setTypeface(AuraFonts.semiBold(ctx));
        btn.setTextColor(normalTextColor);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        int padH = dp(ctx, 14);
        int padV = dp(ctx, 8);
        btn.setPadding(padH, padV, padH, padV);
        bindTvWhitePlateFocus(btn, normalBg, normalStroke, normalTextColor, 10f, 1.04f, null);
        return btn;
    }

    public static TextView makeDangerActionButton(Context ctx, String text) {
        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btn.setTypeface(AuraFonts.semiBold(ctx));
        btn.setTextColor(AuraPalette.RED);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        int padH = dp(ctx, 14);
        int padV = dp(ctx, 8);
        btn.setPadding(padH, padV, padH, padV);
        bindTvWhitePlateFocus(btn, AuraPalette.RED_SOFT, AuraPalette.RED_STROKE,
                AuraPalette.RED, AuraPalette.DANGER_ON_FOCUS, 10f, 1.04f, null);
        return btn;
    }

    public static TextView makeBadge(Context ctx, String text, int tintColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tv.setTypeface(AuraFonts.semiBold(ctx));
        tv.setTextColor(tintColor);
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(1);
        int padH = dp(ctx, 9);
        int padV = dp(ctx, 2.5f);
        tv.setPadding(padH, padV, padH, padV);
        int bg = Color.argb(38, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor));
        int border = Color.argb(95, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor));
        tv.setBackground(smoothRect(bg, dp(ctx, 6), border, dp(ctx, 1)));
        return tv;
    }

    /**
     * Aerial-style TV poster card:
     * - Rounded continuous-corner poster frame with subtle resting 8% white inner rim
     * - On focus: smooth lift scale + baked soft drop shadow + floating white gradient outer ring
     *   drawn outside the poster bounds (never clipped).
     */
    public static class TvPosterCardLayout extends LinearLayout {
        private final PosterFrame mPosterFrame;
        private boolean mIsPosterFocused = false;
        private final float mCornerPx;
        private final float mGapPx;
        private final float mRingWidthPx;
        private final float mDpPx;
        private final float mBlurPx;
        private final Paint mHaloPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private Runnable mOnFocusGained;

        public TvPosterCardLayout(Context ctx, float cornerDp) {
            super(ctx);
            setOrientation(VERTICAL);
            setClipChildren(false);
            setClipToPadding(false);
            setFocusable(true);
            setClickable(true);
            mDpPx = dp(ctx, 1f);
            mCornerPx = dp(ctx, cornerDp);
            mGapPx = dp(ctx, 4f);
            mRingWidthPx = dp(ctx, 2.5f);
            mBlurPx = dp(ctx, 10f);

            mPosterFrame = new PosterFrame(ctx, mCornerPx);
            setOnFocusChangeListener(new OnFocusChangeListener() {
                @Override
                public void onFocusChange(View v, boolean hasFocus) {
                    setPosterFocused(hasFocus);
                    if (hasFocus && mOnFocusGained != null) {
                        mOnFocusGained.run();
                    }
                }
            });
        }

        public FrameLayout getPosterFrame() {
            return mPosterFrame;
        }

        public void setOnPosterFocusGained(Runnable runnable) {
            mOnFocusGained = runnable;
        }

        public void setPosterFocused(boolean focused) {
            if (mIsPosterFocused == focused) return;
            mIsPosterFocused = focused;
            float targetScale = focused ? 1.07f : 1.0f;
            animate().scaleX(targetScale).scaleY(targetScale)
                    .setDuration(focused ? 160 : 120)
                    .setInterpolator(AuraPalette.easeOut())
                    .start();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                setTranslationZ(focused ? dp(getContext(), 10) : 0f);
            }
            invalidate();
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            if (mIsPosterFocused && mPosterFrame.getWidth() > 0 && mPosterFrame.getHeight() > 0) {
                int pw = mPosterFrame.getWidth();
                int ph = mPosterFrame.getHeight();
                float px = mPosterFrame.getLeft();
                float py = mPosterFrame.getTop();

                AuraShapes.Halo shadow = AuraShapes.softShadow(pw, ph, mCornerPx, mBlurPx);
                canvas.drawBitmap(shadow.image, px - shadow.ext, py - shadow.ext + dp(getContext(), 7), mHaloPaint);

                AuraShapes.Halo ring = AuraShapes.focusRing(
                        pw, ph, mCornerPx, mGapPx, mRingWidthPx, mDpPx, AuraPalette.FOCUS);
                canvas.drawBitmap(ring.image, px - ring.ext, py - ring.ext, mHaloPaint);
            }
            super.dispatchDraw(canvas);
        }

        private static final class PosterFrame extends FrameLayout {
            private final float mCornerPx;
            private final float mRimPx;
            private final Paint mRimPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

            PosterFrame(Context ctx, float cornerPx) {
                super(ctx);
                mCornerPx = cornerPx;
                mRimPx = Math.max(1f, dp(ctx, 1f));
                setBackground(smoothRect(AuraPalette.BG_SURFACE, cornerPx, 0, 0f));
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    setOutlineProvider(new ViewOutlineProvider() {
                        @Override
                        public void getOutline(View v, Outline outline) {
                            outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), mCornerPx);
                        }
                    });
                    setClipToOutline(true);
                }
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
    }

    public static void stylePlayerSeekBar(Context ctx, SeekBar seekBar, final int trackHeightPx) {
        final int trackH = Math.max(2, trackHeightPx);
        final float radius = trackH / 2f;

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(0x3DFFFFFF);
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
        normalDot.setColor(AuraPalette.FOCUS);
        normalDot.setStroke(dp(ctx, 1), 0x44000000);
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
        activeThumb.setStroke(dp(ctx, 2.5f), AuraPalette.CYAN);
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
