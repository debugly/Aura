package com.debugly.aura.ui;

import android.os.Build;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/**
 * Apple tvOS 26 / iOS 26 dark system palette and motion curves,
 * ported from pengchujin/aerial-tv (MIT License).
 */
public final class AuraPalette {

    // Surfaces & OLED dark canvas
    public static final int BG_BLACK = 0xFF000000;
    public static final int BG_CANVAS = 0xFF0A0A0D;
    public static final int BG_SURFACE = 0xFF1C1C1E;
    public static final int BG_ELEVATED = 0xFF2C2C2E;
    public static final int BG_GLASS = 0xE6202022;
    public static final int BG_VIDEO_GLASS = 0xD61B1B1F;
    public static final int BG_BAR_GLASS = 0xE0141417;
    public static final int BG_SHEET = 0xF21C1C1F;

    // Neutral translucent fills & hairlines
    public static final int FILL = 0x2E787880;
    public static final int FILL_STRONG = 0x52787880;
    public static final int FILL_INPUT = 0x3D767680;
    public static final int HAIRLINE = 0x1AFFFFFF;
    public static final int HAIRLINE_STRONG = 0x2EFFFFFF;
    public static final int DIVIDER = 0x16FFFFFF;

    // tvOS high-contrast focus plate (near-white surface with dark ink)
    public static final int FOCUS = 0xFFF5F5F7;
    public static final int ON_FOCUS = 0xFF1D1D1F;
    public static final int ON_FOCUS_SECONDARY = 0x991D1D1F;

    // Labels
    public static final int LABEL = 0xFFFFFFFF;
    public static final int SECONDARY_LABEL = 0x99EBEBF5;
    public static final int MUTED_LABEL = 0x66EBEBF5;
    public static final int TERTIARY_LABEL = 0x4DEBEBF5;

    // System accents
    public static final int BLUE = 0xFF0A84FF;
    public static final int CYAN = 0xFF5AC8FA;
    public static final int LIVE_CYAN = 0xFF32D7EE;
    public static final int GREEN = 0xFF30D158;
    public static final int ORANGE = 0xFFFF9F0A;
    public static final int RED = 0xFFFF453A;
    public static final int DANGER_ON_FOCUS = 0xFFD70015;

    // Subtle tinted accents for chips/badges
    public static final int BLUE_SOFT = 0x280A84FF;
    public static final int LIVE_CYAN_SOFT = 0x2632D7EE;
    public static final int LIVE_CYAN_STROKE = 0x6632D7EE;
    public static final int RED_SOFT = 0x26FF453A;
    public static final int RED_STROKE = 0x55FF453A;
    public static final int GREEN_SOFT = 0x2630D158;
    public static final int GREEN_STROKE = 0x5530D158;
    public static final int ORANGE_SOFT = 0x26FF9F0A;
    public static final int ORANGE_STROKE = 0x55FF9F0A;

    private static Interpolator sEaseOut;
    private static Interpolator sDrawer;

    private AuraPalette() {
    }

    /** Strong ease-out curve for entrances and focus transitions (0.23, 1, 0.32, 1). */
    public static Interpolator easeOut() {
        if (sEaseOut == null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                sEaseOut = new PathInterpolator(0.23f, 1f, 0.32f, 1f);
            } else {
                sEaseOut = new DecelerateInterpolator(2f);
            }
        }
        return sEaseOut;
    }

    /** iOS sheet slide curve (0.32, 0.72, 0, 1). */
    public static Interpolator drawer() {
        if (sDrawer == null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                sDrawer = new PathInterpolator(0.32f, 0.72f, 0f, 1f);
            } else {
                sDrawer = new DecelerateInterpolator(2.4f);
            }
        }
        return sDrawer;
    }
}
