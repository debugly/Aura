package com.debugly.aura.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Procedural dark twilight-aurora ambient backdrop and pre-blurred frosted bitmap for Liquid Glass,
 * inspired by pengchujin/aerial-tv lite/Gradients.kt (hills_night + aurora, MIT License).
 * Generated once off the main thread so browsing screens stay silky smooth on low-end TVs.
 */
public final class AuraAmbientBackdrop {

    private static volatile Bitmap sBackdrop;
    private static volatile Bitmap sFrosted;
    private static volatile int sVersion = 0;
    private static volatile boolean sGenerating = false;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<WeakReference<View>> LISTENERS = new ArrayList<>();

    private AuraAmbientBackdrop() {
    }

    public static Bitmap getBackdrop() {
        return sBackdrop;
    }

    public static Bitmap getFrosted() {
        return sFrosted;
    }

    public static int getVersion() {
        return sVersion;
    }

    public static void ensureGenerated() {
        if (sBackdrop != null || sGenerating) {
            return;
        }
        synchronized (AuraAmbientBackdrop.class) {
            if (sBackdrop != null || sGenerating) {
                return;
            }
            sGenerating = true;
        }
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final Bitmap bg = renderTwilightBackdrop(480, 270);
                    final Bitmap frost = blurCopy(bg, 160, 90, 9);
                    sBackdrop = bg;
                    sFrosted = frost;
                    sVersion++;
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            notifyListeners();
                        }
                    });
                } finally {
                    sGenerating = false;
                }
            }
        }, "aura-ambient-backdrop");
        worker.setDaemon(true);
        worker.start();
    }

    public static void attachTo(View target) {
        if (target == null) return;
        target.setBackground(new BackdropDrawable());
        synchronized (LISTENERS) {
            LISTENERS.add(new WeakReference<>(target));
        }
        ensureGenerated();
    }

    private static void notifyListeners() {
        synchronized (LISTENERS) {
            Iterator<WeakReference<View>> it = LISTENERS.iterator();
            while (it.hasNext()) {
                View v = it.next().get();
                if (v == null) {
                    it.remove();
                } else {
                    v.invalidate();
                }
            }
        }
    }

    private static Bitmap renderTwilightBackdrop(int w, int h) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);

        // Deep twilight sky lifted at top & bottom so transparent nav and tab bars stay luminous
        Paint sky = new Paint(Paint.ANTI_ALIAS_FLAG);
        sky.setShader(new LinearGradient(
                0f, 0f, 0f, h,
                new int[]{0xFF0B1730, 0xFF0E1B36, 0xFF122140, 0xFF0B1428},
                new float[]{0f, 0.32f, 0.68f, 1f},
                Shader.TileMode.CLAMP
        ));
        c.drawRect(0f, 0f, w, h, sky);

        // Soft aurora light fields reaching behind status bar & top navigation
        glowAt(c, w, h, w * 0.16f, h * 0.08f, w * 0.62f, 0xFF1B9AB8, 0.24f);
        glowAt(c, w, h, w * 0.84f, h * 0.10f, w * 0.58f, 0xFF5244B5, 0.24f);
        glowAt(c, w, h, w * 0.45f, h * 0.48f, w * 0.60f, 0xFF154B96, 0.14f);

        // Distant layered hills (inspired by aerial-tv hills_night, kept rich navy instead of black)
        int[][] layers = new int[][]{
                {0xFF16274B, 0xFF111F3D},
                {0xFF12203E, 0xFF0E1932},
                {0xFF0F1B35, 0xFF0B1429},
                {0xFF0C162C, 0xFF0A1326}
        };
        for (int i = 0; i < layers.length; i++) {
            float base = h * (0.50f + i * 0.125f);
            float amp = h * (0.075f - i * 0.008f);
            Path ridge = buildRidge(w, h, base, amp, 11 + i * 17);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new LinearGradient(0f, base - amp, 0f, h, layers[i], null, Shader.TileMode.CLAMP));
            c.drawPath(ridge, p);
        }

        // Bottom aurora wash so transparent tab bar glows softly instead of fading to black
        glowAt(c, w, h, w * 0.50f, h * 0.96f, w * 0.68f, 0xFF1668B8, 0.24f);
        glowAt(c, w, h, w * 0.18f, h * 0.94f, w * 0.46f, 0xFF1A8AA8, 0.14f);

        // Light darkening vignette so white text & posters pop without crushing top/bottom edges
        Paint vignette = new Paint();
        vignette.setColor(0x18000000);
        c.drawRect(0f, 0f, w, h, vignette);

        // Tiny ordered dither to suppress 8-bit gradient banding on TV panels
        dither(out);
        return out;
    }

    private static void glowAt(Canvas c, float w, float h, float cx, float cy, float r, int colorRgb, float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
        int inner = (a << 24) | (colorRgb & 0xFFFFFF);
        int outer = colorRgb & 0xFFFFFF;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(cx, cy, r, inner, outer, Shader.TileMode.CLAMP));
        c.drawRect(0f, 0f, w, h, p);
    }

    private static Path buildRidge(int w, int h, float base, float amp, int seed) {
        long s = seed;
        float[] ph = new float[3];
        float[] f = new float[3];
        for (int i = 0; i < 3; i++) {
            s = (s * 16807L) % 2147483647L;
            ph[i] = (s / 2147483647f) * 6f;
        }
        s = (s * 16807L) % 2147483647L;
        f[0] = 1.3f + (s / 2147483647f);
        s = (s * 16807L) % 2147483647L;
        f[1] = 3.0f + (s / 2147483647f) * 2f;
        s = (s * 16807L) % 2147483647L;
        f[2] = 7.0f + (s / 2147483647f) * 3f;

        Path path = new Path();
        int steps = 120;
        path.moveTo(0f, h);
        for (int i = 0; i <= steps; i++) {
            float t = i / (float) steps;
            float y = base + amp * (float) (
                    Math.sin(t * f[0] + ph[0]) * 0.60
                            + Math.sin(t * f[1] + ph[1]) * 0.28
                            + Math.sin(t * f[2] + ph[2]) * 0.12
            );
            path.lineTo(t * w, y);
        }
        path.lineTo(w, h);
        path.close();
        return path;
    }

    private static void dither(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        int state = 1234567;
        for (int i = 0; i < px.length; i++) {
            state = state * 1664525 + 1013904223;
            int n = ((state >>> 24) & 3) - 1;
            if (n == 0) continue;
            int c = px[i];
            int r = clampByte(((c >> 16) & 0xFF) + n);
            int g = clampByte(((c >> 8) & 0xFF) + n);
            int b = clampByte((c & 0xFF) + n);
            px[i] = (c & 0xFF000000) | (r << 16) | (g << 8) | b;
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h);
    }

    private static int clampByte(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    private static Bitmap blurCopy(Bitmap source, int w, int h, int radius) {
        Bitmap small = Bitmap.createScaledBitmap(source, w, h, true);
        Bitmap out = small.copy(Bitmap.Config.ARGB_8888, true);
        if (small != source) small.recycle();
        int r = Math.max(1, Math.min(radius, Math.min(w, h) - 1));
        int[] src = new int[w * h];
        int[] dst = new int[w * h];
        out.getPixels(src, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 3; pass++) {
            boxH(src, dst, w, h, r);
            boxV(dst, src, w, h, r);
        }
        out.setPixels(src, 0, w, 0, 0, w, h);
        return out;
    }

    private static void boxH(int[] src, int[] dst, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int y = 0; y < h; y++) {
            int off = y * w;
            int rs = 0, gs = 0, bs = 0;
            for (int i = -r; i <= r; i++) {
                int p = src[off + Math.max(0, Math.min(w - 1, i))];
                rs += (p >> 16) & 0xFF;
                gs += (p >> 8) & 0xFF;
                bs += p & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                dst[off + x] = 0xFF000000 | ((rs / div) << 16) | ((gs / div) << 8) | (bs / div);
                int outPx = src[off + Math.max(0, x - r)];
                int inPx = src[off + Math.min(w - 1, x + r + 1)];
                rs += ((inPx >> 16) & 0xFF) - ((outPx >> 16) & 0xFF);
                gs += ((inPx >> 8) & 0xFF) - ((outPx >> 8) & 0xFF);
                bs += (inPx & 0xFF) - (outPx & 0xFF);
            }
        }
    }

    private static void boxV(int[] src, int[] dst, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int x = 0; x < w; x++) {
            int rs = 0, gs = 0, bs = 0;
            for (int i = -r; i <= r; i++) {
                int p = src[Math.max(0, Math.min(h - 1, i)) * w + x];
                rs += (p >> 16) & 0xFF;
                gs += (p >> 8) & 0xFF;
                bs += p & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = 0xFF000000 | ((rs / div) << 16) | ((gs / div) << 8) | (bs / div);
                int outPx = src[Math.max(0, y - r) * w + x];
                int inPx = src[Math.min(h - 1, y + r + 1) * w + x];
                rs += ((inPx >> 16) & 0xFF) - ((outPx >> 16) & 0xFF);
                gs += ((inPx >> 8) & 0xFF) - ((outPx >> 8) & 0xFF);
                bs += (inPx & 0xFF) - (outPx & 0xFF);
            }
        }
    }

    private static final class BackdropDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            Bitmap bmp = sBackdrop;
            if (bmp != null && !bmp.isRecycled()) {
                canvas.drawBitmap(bmp, null, b, mPaint);
            } else {
                canvas.drawColor(AuraPalette.BG_CANVAS);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            mPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            mPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }
}
