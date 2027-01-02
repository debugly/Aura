package com.debugly.aura.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Apple continuous corners (Figma 60% smoothing) and Liquid Glass bitmap-baked drawing engine.
 * Direct Java 8 port of pengchujin/aerial-tv lite/Shapes.kt (MIT License).
 *
 * Complex paths and blurs are rasterized once per size into an LRU cache on CPU so low-end TV
 * GPUs only ever draw pre-baked bitmaps.
 */
public final class AuraShapes {

    public static final float SMOOTHING = 0.6f;
    public static final float RIM_AT_REST = 0.08f;

    public static final ColorMatrixColorFilter PANEL_TINT = new ColorMatrixColorFilter(new float[]{
            0.48f, 0f, 0f, 0f, 14f,
            0f, 0.48f, 0f, 0f, 14f,
            0f, 0f, 0.48f, 0f, 14f,
            0f, 0f, 0f, 1f, 0f
    });

    private static final int MAX_CACHE_ENTRIES = 64;
    private static final LinkedHashMap<String, Object> CACHE = new LinkedHashMap<String, Object>(24, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Object> eldest) {
            return size() > MAX_CACHE_ENTRIES;
        }
    };

    private AuraShapes() {
    }

    public static synchronized void trimCache() {
        CACHE.clear();
    }

    private static synchronized Object getCached(String key) {
        return CACHE.get(key);
    }

    private static synchronized void putCached(String key, Object value) {
        CACHE.put(key, value);
    }

    private static Bitmap newArgb(int w, int h) {
        return Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), Bitmap.Config.ARGB_8888);
    }

    /** Builds a closed Apple continuous-corner rectangle path. */
    public static Path smoothRect(RectF rect, float radius, float bottomRadius) {
        Path path = new Path();
        float budget = Math.min(rect.width(), rect.height()) / 2f;
        if (budget <= 0f) {
            return path;
        }
        Corner top = new Corner(radius, SMOOTHING, budget);
        Corner bot = new Corner(bottomRadius, SMOOTHING, budget);
        path.moveTo(rect.left + top.p, rect.top);
        top.addTo(path, rect.right, rect.top, 1f, 0f, 0f, 1f);
        bot.addTo(path, rect.right, rect.bottom, 0f, 1f, -1f, 0f);
        bot.addTo(path, rect.left, rect.bottom, -1f, 0f, 0f, -1f);
        top.addTo(path, rect.left, rect.top, 0f, -1f, 1f, 0f);
        path.close();
        return path;
    }

    private static final class Corner {
        final float p;
        private final float r;
        private final float a;
        private final float b;
        private final float c;
        private final float d;
        private final float arc;

        Corner(float radius, float smoothing, float budget) {
            float s = smoothing;
            if (radius > 0f && (1f + s) * radius > budget) {
                s = Math.max(0f, Math.min(s, budget / radius - 1f));
            }
            this.r = Math.max(0f, Math.min(radius, budget));
            this.p = Math.min((1f + s) * r, budget);
            this.arc = (float) (Math.PI / 2.0 * (1f - s));
            float arcLen = (float) (Math.sin(arc / 2f) * r * Math.sqrt(2.0));
            float alpha = (float) (Math.PI / 2.0 - arc) / 2f;
            float p3p4 = (float) (r * Math.tan(alpha / 2f));
            float beta = (float) (Math.PI / 4.0 * s);
            this.c = (float) (p3p4 * Math.cos(beta));
            this.d = (float) (c * Math.tan(beta));
            this.b = (p - arcLen - c - d) / 3f;
            this.a = 2f * b;
        }

        void addTo(Path path, float vx, float vy, float ux, float uy, float wx, float wy) {
            if (r <= 0f) {
                path.lineTo(vx, vy);
                return;
            }
            path.lineTo(vx + ux * (-p), vy + uy * (-p));
            cubic(path, vx, vy, ux, uy, wx, wy,
                    -p + a, 0f,
                    -p + a + b, 0f,
                    -p + a + b + c, d);
            float f0 = (float) (-Math.PI / 4.0 - arc / 2f);
            float f1 = (float) (-Math.PI / 4.0 + arc / 2f);
            float k = (float) (4.0 / 3.0 * Math.tan(arc / 4f) * r);
            float e0x = (float) (-r + r * Math.cos(f0));
            float e0y = (float) (r + r * Math.sin(f0));
            float e1x = (float) (-r + r * Math.cos(f1));
            float e1y = (float) (r + r * Math.sin(f1));
            cubic(path, vx, vy, ux, uy, wx, wy,
                    (float) (e0x - k * Math.sin(f0)), (float) (e0y + k * Math.cos(f0)),
                    (float) (e1x + k * Math.sin(f1)), (float) (e1y - k * Math.cos(f1)),
                    e1x, e1y);
            cubic(path, vx, vy, ux, uy, wx, wy,
                    0f, p - a - b,
                    0f, p - a,
                    0f, p);
        }

        private static void cubic(Path path, float vx, float vy, float ux, float uy, float wx, float wy,
                                  float i1, float j1, float i2, float j2, float i3, float j3) {
            path.cubicTo(
                    vx + ux * i1 + wx * j1, vy + uy * i1 + wy * j1,
                    vx + ux * i2 + wx * j2, vy + uy * i2 + wy * j2,
                    vx + ux * i3 + wx * j3, vy + uy * i3 + wy * j3
            );
        }
    }

    /** White inside a w×h continuous-corner outline, transparent outside. */
    public static Bitmap mask(int w, int h, float radius, float bottomRadius) {
        int cw = Math.max(1, w);
        int ch = Math.max(1, h);
        int rKey = Math.round(radius * 2f);
        int brKey = Math.round(bottomRadius * 2f);
        String key = "mask:" + cw + "x" + ch + ":" + rKey + ":" + brKey;
        Object hit = getCached(key);
        if (hit instanceof Bitmap && !((Bitmap) hit).isRecycled()) {
            return (Bitmap) hit;
        }
        Bitmap bmp = newArgb(cw, ch);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        c.drawPath(smoothRect(new RectF(0f, 0f, cw, ch), Math.max(0f, radius), Math.max(0f, bottomRadius)), p);
        putCached(key, bmp);
        return bmp;
    }

    /** White band of width inside a w×h continuous-corner outline. */
    public static Bitmap rim(int w, int h, float radius, float bottomRadius, float width, float alpha) {
        int cw = Math.max(1, w);
        int ch = Math.max(1, h);
        int rKey = Math.round(radius * 2f);
        int brKey = Math.round(bottomRadius * 2f);
        int wKey = Math.round(width * 2f);
        int aKey = Math.round(alpha * 255f);
        String key = "rim:" + cw + "x" + ch + ":" + rKey + ":" + brKey + ":" + wKey + ":" + aKey;
        Object hit = getCached(key);
        if (hit instanceof Bitmap && !((Bitmap) hit).isRecycled()) {
            return (Bitmap) hit;
        }
        Bitmap bmp = newArgb(cw, ch);
        Canvas c = new Canvas(bmp);
        Paint outer = new Paint(Paint.ANTI_ALIAS_FLAG);
        outer.setColor(Color.argb(Math.max(0, Math.min(255, aKey)), 255, 255, 255));
        c.drawPath(smoothRect(new RectF(0f, 0f, cw, ch), Math.max(0f, radius), Math.max(0f, bottomRadius)), outer);

        float inset = Math.max(0.5f, width);
        if (cw > inset * 2 && ch > inset * 2) {
            Paint clear = new Paint(Paint.ANTI_ALIAS_FLAG);
            clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
            c.drawPath(smoothRect(
                    new RectF(inset, inset, cw - inset, ch - inset),
                    Math.max(0f, radius - inset),
                    Math.max(0f, bottomRadius - inset)
            ), clear);
        }
        putCached(key, bmp);
        return bmp;
    }

    public static Bitmap band(int w, int h, float radius, float bottomRadius, float width) {
        return rim(w, h, radius, bottomRadius, width, 1f);
    }

    /** Liquid Glass lit edge: top 10% white sheen + diagonal specular stroke. */
    public static Bitmap glassEdge(int w, int h, float radius, float rimPx, boolean bottomCorners) {
        int cw = Math.max(1, w);
        int ch = Math.max(1, h);
        int rKey = Math.round(radius * 2f);
        int rimKey = Math.round(rimPx * 2f);
        String key = "edge:" + cw + "x" + ch + ":" + rKey + ":" + rimKey + ":" + (bottomCorners ? 1 : 0);
        Object hit = getCached(key);
        if (hit instanceof Bitmap && !((Bitmap) hit).isRecycled()) {
            return (Bitmap) hit;
        }
        Bitmap bmp = newArgb(cw, ch);
        Canvas c = new Canvas(bmp);
        float bottom = bottomCorners ? ch : (ch + Math.max(0f, radius));

        Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
        sheen.setShader(new LinearGradient(
                0f, 0f, 0f, bottom,
                new int[]{0x1AFFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.5f},
                Shader.TileMode.CLAMP
        ));
        c.drawPath(smoothRect(new RectF(0f, 0f, cw, bottom), Math.max(0f, radius), Math.max(0f, radius)), sheen);

        float rw = Math.max(0.75f, rimPx);
        float half = rw / 2f;
        Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(rw);
        stroke.setShader(new LinearGradient(
                0f, 0f, cw, bottom,
                new int[]{0x8CFFFFFF, 0x1AFFFFFF, 0x0FFFFFFF, 0x4DFFFFFF},
                new float[]{0f, 0.35f, 0.7f, 1f},
                Shader.TileMode.CLAMP
        ));
        c.drawPath(smoothRect(
                new RectF(half, half, cw - half, bottom - half),
                Math.max(0f, radius - half),
                Math.max(0f, radius - half)
        ), stroke);
        putCached(key, bmp);
        return bmp;
    }

    /** Soft halo bitmap with padding ext on every side (for shadows & floating focus rings). */
    public static final class Halo {
        public final Bitmap image;
        public final float ext;

        public Halo(Bitmap image, float ext) {
            this.image = image;
            this.ext = ext;
        }
    }

    public static Halo softShadow(int w, int h, float corner, float blur) {
        int cw = Math.max(1, w);
        int ch = Math.max(1, h);
        String key = "shadow:" + cw + "x" + ch + ":" + Math.round(corner * 2f) + ":" + Math.round(blur * 2f);
        Object hit = getCached(key);
        if (hit instanceof Halo && !((Halo) hit).image.isRecycled()) {
            return (Halo) hit;
        }
        float ext = (float) Math.ceil(Math.max(2f, blur) * 1.5f);
        Bitmap bmp = newArgb(cw + (int) (2 * ext), ch + (int) (2 * ext));
        Canvas c = new Canvas(bmp);
        c.translate(ext, ext);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0x99000000);
        p.setMaskFilter(new BlurMaskFilter(Math.max(1f, blur), BlurMaskFilter.Blur.NORMAL));
        c.drawPath(smoothRect(new RectF(0f, 0f, cw, ch), corner, corner), p);
        Halo halo = new Halo(bmp, ext);
        putCached(key, halo);
        return halo;
    }

    /** Aerial high-contrast floating focus ring drawn outside a focused poster/tile. */
    public static Halo focusRing(int w, int h, float corner, float gap, float width, float dpPx, int color) {
        int cw = Math.max(1, w);
        int ch = Math.max(1, h);
        String key = "ring:" + cw + "x" + ch + ":" + Math.round(corner * 2f) + ":"
                + Math.round(gap * 2f) + ":" + Math.round(width * 2f) + ":" + Integer.toHexString(color);
        Object hit = getCached(key);
        if (hit instanceof Halo && !((Halo) hit).image.isRecycled()) {
            return (Halo) hit;
        }
        float out = gap + width / 2f;
        float outerHalo = gap + width + dpPx;
        float ext = (float) Math.ceil(outerHalo + dpPx + 1.5f);
        Bitmap bmp = newArgb(cw + (int) (2 * ext), ch + (int) (2 * ext));
        Canvas c = new Canvas(bmp);
        c.translate(ext, ext);

        Paint darkHalo = new Paint(Paint.ANTI_ALIAS_FLAG);
        darkHalo.setStyle(Paint.Style.STROKE);
        darkHalo.setStrokeWidth(2f * dpPx);
        darkHalo.setColor(0x4D000000);
        c.drawPath(smoothRect(new RectF(-outerHalo, -outerHalo, cw + outerHalo, ch + outerHalo),
                corner + outerHalo, corner + outerHalo), darkHalo);

        int rgb = color & 0xFFFFFF;
        Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(width);
        ringPaint.setShader(new LinearGradient(
                -out, -out, cw + out, ch + out,
                new int[]{color, (0xC7 << 24) | rgb, (0xF0 << 24) | rgb},
                new float[]{0f, 0.45f, 1f},
                Shader.TileMode.CLAMP
        ));
        c.drawPath(smoothRect(new RectF(-out, -out, cw + out, ch + out),
                corner + out, corner + out), ringPaint);

        float inner = Math.max(0f, out - width / 2f - 0.75f * dpPx);
        Paint innerGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
        innerGlow.setStyle(Paint.Style.STROKE);
        innerGlow.setStrokeWidth(dpPx);
        innerGlow.setColor(0x59FFFFFF);
        c.drawPath(smoothRect(new RectF(-inner, -inner, cw + inner, ch + inner),
                corner + inner, corner + inner), innerGlow);

        Halo halo = new Halo(bmp, ext);
        putCached(key, halo);
        return halo;
    }

    /** Bakes a screen-aligned Liquid Glass panel bitmap from the frosted ambient backdrop. */
    public static Bitmap glassPanelBitmap(Bitmap frost, int screenW, int screenH, RectF at,
                                          float radius, float rimPx, boolean bottomCorners) {
        int w = Math.max(1, Math.round(at.width()));
        int h = Math.max(1, Math.round(at.height()));
        Bitmap out = newArgb(w, h);
        Canvas c = new Canvas(out);

        Matrix m = new Matrix();
        m.setScale(Math.max(1f, screenW) / (float) Math.max(1, frost.getWidth()),
                Math.max(1f, screenH) / (float) Math.max(1, frost.getHeight()));
        m.postTranslate(-at.left, -at.top);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        BitmapShader shader = new BitmapShader(frost, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        shader.setLocalMatrix(m);
        p.setShader(shader);
        p.setColorFilter(PANEL_TINT);
        c.drawRect(0f, 0f, w, h, p);

        Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        maskPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        c.drawBitmap(mask(w, h, radius, bottomCorners ? radius : 0f), 0f, 0f, maskPaint);

        c.drawBitmap(glassEdge(w, h, radius, rimPx, bottomCorners), 0f, 0f, null);
        return out;
    }

    /** Wraps content with a smooth-corner RippleDrawable on API 21+. */
    public static Drawable rippleSmooth(Drawable content, float radiusPx, boolean bottomCorners) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            SmoothFillDrawable maskDrawable = new SmoothFillDrawable(
                    Color.WHITE, radiusPx, bottomCorners, 0, 0f, false, 0f);
            return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, maskDrawable);
        }
        return content;
    }

    /** Lightweight Drawable drawing cached Apple continuous-corner fill, border, and optional glass rim. */
    public static class SmoothFillDrawable extends Drawable {
        private final int mFillColor;
        private final float mRadiusPx;
        private final boolean mBottomCorners;
        private final int mStrokeColor;
        private final float mStrokeWidthPx;
        private final boolean mWithGlassEdge;
        private final float mRimPx;
        private final Paint mFillPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint mStrokePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint mEdgePaint = new Paint(Paint.FILTER_BITMAP_FLAG);

        public SmoothFillDrawable(int fillColor, float radiusPx, boolean bottomCorners,
                                  int strokeColor, float strokeWidthPx,
                                  boolean withGlassEdge, float rimPx) {
            mFillColor = fillColor;
            mRadiusPx = Math.max(0f, radiusPx);
            mBottomCorners = bottomCorners;
            mStrokeColor = strokeColor;
            mStrokeWidthPx = Math.max(0f, strokeWidthPx);
            mWithGlassEdge = withGlassEdge;
            mRimPx = Math.max(0.75f, rimPx);
            if (fillColor != 0) {
                mFillPaint.setColorFilter(new PorterDuffColorFilter(fillColor, PorterDuff.Mode.SRC_IN));
            }
            if (strokeColor != 0 && strokeWidthPx > 0f) {
                mStrokePaint.setColorFilter(new PorterDuffColorFilter(strokeColor, PorterDuff.Mode.SRC_IN));
            }
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;

            float br = mBottomCorners ? mRadiusPx : 0f;
            float left = b.left;
            float top = b.top;

            if (Color.alpha(mFillColor) > 0) {
                canvas.drawBitmap(mask(w, h, mRadiusPx, br), left, top, mFillPaint);
            }
            if (mWithGlassEdge) {
                canvas.drawBitmap(glassEdge(w, h, mRadiusPx, mRimPx, mBottomCorners), left, top, mEdgePaint);
            }
            if (Color.alpha(mStrokeColor) > 0 && mStrokeWidthPx > 0f) {
                canvas.drawBitmap(band(w, h, mRadiusPx, br, mStrokeWidthPx), left, top, mStrokePaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            mFillPaint.setAlpha(alpha);
            mStrokePaint.setAlpha(alpha);
            mEdgePaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            mEdgePaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * Liquid Glass panel Drawable:
     * - overVideo=false: samples screen-aligned frosted AuraAmbientBackdrop with PANEL_TINT + lit rim.
     * - overVideo=true: draws translucent smoke glass + top sheen + lit rim over video surfaces.
     */
    public static class LiquidGlassDrawable extends Drawable {
        private final float mRadiusPx;
        private final float mRimPx;
        private final boolean mBottomCorners;
        private final boolean mOverVideo;
        private final int mScreenW;
        private final int mScreenH;
        private WeakReference<View> mAnchorRef;
        private Bitmap mBaked;
        private int mBakedW = -1;
        private int mBakedH = -1;
        private int mBakedX = Integer.MIN_VALUE;
        private int mBakedY = Integer.MIN_VALUE;
        private int mBakedSW = -1;
        private int mBakedSH = -1;
        private int mBakedVersion = -1;
        private final Paint mBitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Paint mFallbackFillPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint mEdgePaint = new Paint(Paint.FILTER_BITMAP_FLAG);

        public LiquidGlassDrawable(Context ctx, float radiusPx, boolean bottomCorners, boolean overVideo) {
            mRadiusPx = Math.max(0f, radiusPx);
            float density = ctx.getResources().getDisplayMetrics().density;
            mRimPx = Math.max(1f, density * 1.1f);
            mBottomCorners = bottomCorners;
            mOverVideo = overVideo;
            mScreenW = ctx.getResources().getDisplayMetrics().widthPixels;
            mScreenH = ctx.getResources().getDisplayMetrics().heightPixels;
            int fallbackColor = overVideo ? AuraPalette.BG_VIDEO_GLASS : AuraPalette.BG_GLASS;
            mFallbackFillPaint.setColorFilter(new PorterDuffColorFilter(fallbackColor, PorterDuff.Mode.SRC_IN));
        }

        public void setAnchorView(@Nullable View anchor) {
            mAnchorRef = anchor != null ? new WeakReference<>(anchor) : null;
            mBakedVersion = -1;
            invalidateSelf();
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;

            float br = mBottomCorners ? mRadiusPx : 0f;
            if (mOverVideo) {
                canvas.drawBitmap(mask(w, h, mRadiusPx, br), b.left, b.top, mFallbackFillPaint);
                canvas.drawBitmap(glassEdge(w, h, mRadiusPx, mRimPx, mBottomCorners), b.left, b.top, mEdgePaint);
                return;
            }

            Bitmap frost = AuraAmbientBackdrop.getFrosted();
            int version = AuraAmbientBackdrop.getVersion();
            if (frost == null || frost.isRecycled()) {
                canvas.drawBitmap(mask(w, h, mRadiusPx, br), b.left, b.top, mFallbackFillPaint);
                canvas.drawBitmap(glassEdge(w, h, mRadiusPx, mRimPx, mBottomCorners), b.left, b.top, mEdgePaint);
                return;
            }

            int x = 0;
            int y = 0;
            int drawW = mScreenW;
            int drawH = mScreenH;
            View anchor = mAnchorRef != null ? mAnchorRef.get() : null;
            if (anchor != null) {
                int[] loc = new int[2];
                anchor.getLocationInWindow(loc);
                x = loc[0];
                y = loc[1];
                View root = anchor.getRootView();
                if (root != null && root.getWidth() > 0 && root.getHeight() > 0) {
                    drawW = root.getWidth();
                    drawH = root.getHeight();
                }
            }

            if (mBaked == null || mBaked.isRecycled()
                    || mBakedW != w || mBakedH != h
                    || mBakedX != x || mBakedY != y
                    || mBakedSW != drawW || mBakedSH != drawH
                    || mBakedVersion != version) {
                RectF at = new RectF(x, y, x + w, y + h);
                mBaked = glassPanelBitmap(frost, drawW, drawH, at, mRadiusPx, mRimPx, mBottomCorners);
                mBakedW = w;
                mBakedH = h;
                mBakedX = x;
                mBakedY = y;
                mBakedSW = drawW;
                mBakedSH = drawH;
                mBakedVersion = version;
            }
            canvas.drawBitmap(mBaked, b.left, b.top, mBitmapPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            mBitmapPaint.setAlpha(alpha);
            mFallbackFillPaint.setAlpha(alpha);
            mEdgePaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            mBitmapPaint.setColorFilter(colorFilter);
            mEdgePaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
