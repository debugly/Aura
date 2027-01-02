package com.debugly.aura.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Build;
import android.util.TypedValue;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Map;

/**
 * Inter variable font loader (OFL License) with graceful fallback to system Roboto on API 21–25.
 * Ported from pengchujin/aerial-tv lite/Ui.kt (MIT License).
 */
public final class AuraFonts {

    private static final Map<String, Typeface> CACHE = new HashMap<>();

    private AuraFonts() {
    }

    public static Typeface get(Context ctx, int weight, float opticalSize) {
        String key = weight + "/" + (int) opticalSize;
        synchronized (CACHE) {
            Typeface cached = CACHE.get(key);
            if (cached != null) {
                return cached;
            }
            Typeface face = null;
            if (ctx != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    face = new Typeface.Builder(ctx.getAssets(), "inter.ttf")
                            .setFontVariationSettings("'wght' " + weight + ", 'opsz' " + opticalSize)
                            .build();
                } catch (Throwable ignored) {
                    face = null;
                }
            }
            if (face == null) {
                face = weight >= 600 ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT;
            }
            CACHE.put(key, face);
            return face;
        }
    }

    public static Typeface regular(Context ctx) {
        return get(ctx, 400, 14f);
    }

    public static Typeface medium(Context ctx) {
        return get(ctx, 500, 14f);
    }

    public static Typeface semiBold(Context ctx) {
        return get(ctx, 600, 14f);
    }

    public static Typeface bold(Context ctx) {
        return get(ctx, 700, 14f);
    }

    public static Typeface displaySemiBold(Context ctx) {
        return get(ctx, 600, 32f);
    }

    public static Typeface displayBold(Context ctx) {
        return get(ctx, 700, 32f);
    }

    public static void apply(TextView tv, float sizeSp, int weight, boolean display, float letterSpacingEm) {
        if (tv == null) return;
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        tv.setTypeface(get(tv.getContext(), weight, display ? 32f : 14f));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && letterSpacingEm != 0f) {
            tv.setLetterSpacing(letterSpacingEm);
        }
    }
}
