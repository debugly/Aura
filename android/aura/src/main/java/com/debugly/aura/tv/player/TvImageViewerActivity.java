package com.debugly.aura.tv.player;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.debugly.aura.tv.ui.TvSounds;
import com.debugly.aura.tv.ui.TvUiKit;
import com.debugly.aura.ui.AuraFonts;
import com.debugly.aura.ui.AuraPalette;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen photo viewer used when a paired phone casts pictures to the TV.
 * D-pad LEFT/RIGHT pages through the pushed photos, OK toggles a slideshow, BACK exits.
 */
public final class TvImageViewerActivity extends Activity {

    public static final String EXTRA_URLS = "extra_urls";
    public static final String EXTRA_TITLES = "extra_titles";
    public static final String EXTRA_ROTATIONS = "extra_rotations";
    public static final String EXTRA_START_INDEX = "extra_start_index";
    public static final String EXTRA_SOURCE_NAME = "extra_source_name";

    private static final long OVERLAY_HIDE_MS = 3500L;
    private static final long SLIDESHOW_INTERVAL_MS = 5000L;
    private static final int MAX_DOWNLOAD_BYTES = 80 * 1024 * 1024;

    private static WeakReference<TvImageViewerActivity> sActiveInstance;

    public static void finishActiveInstance() {
        TvImageViewerActivity act = sActiveInstance != null ? sActiveInstance.get() : null;
        if (act != null && !act.isFinishing()) {
            act.finish();
        }
        sActiveInstance = null;
    }

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mLoader = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> mCache = new LruCache<String, Bitmap>(64 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    private final ArrayList<String> mUrls = new ArrayList<>();
    private final ArrayList<String> mTitles = new ArrayList<>();
    private final ArrayList<Integer> mRotations = new ArrayList<>();
    private String mSourceName = "";
    private int mIndex = 0;
    private int mLoadSeq = 0;
    private boolean mSlideshow = false;

    private ImageView mImageView;
    private FrameLayout mSpinner;
    private LinearLayout mTopOverlay;
    private TextView mTitleTv;
    private TextView mCounterTv;
    private TextView mHintTv;
    private TextView mErrorTv;

    private final Runnable mHideOverlay = new Runnable() {
        @Override
        public void run() {
            mTopOverlay.animate().alpha(0f).setDuration(250).setInterpolator(AuraPalette.easeOut()).start();
            mHintTv.animate().alpha(0f).setDuration(250).setInterpolator(AuraPalette.easeOut()).start();
        }
    };

    private final Runnable mSlideshowTick = new Runnable() {
        @Override
        public void run() {
            if (!mSlideshow || mUrls.isEmpty()) return;
            show((mIndex + 1) % mUrls.size(), false);
            mHandler.postDelayed(this, SLIDESHOW_INTERVAL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sActiveInstance = new WeakReference<>(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(
                WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        TvSounds.init(this);
        buildUI();
        applyIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyIntent(intent);
    }

    @Override
    protected void onDestroy() {
        if (sActiveInstance != null && sActiveInstance.get() == this) {
            sActiveInstance = null;
        }
        mHandler.removeCallbacksAndMessages(null);
        mLoader.shutdownNow();
        mCache.evictAll();
        super.onDestroy();
    }

    private void applyIntent(Intent intent) {
        mUrls.clear();
        mTitles.clear();
        mRotations.clear();
        if (intent != null) {
            ArrayList<String> urls = intent.getStringArrayListExtra(EXTRA_URLS);
            ArrayList<String> titles = intent.getStringArrayListExtra(EXTRA_TITLES);
            ArrayList<Integer> rotations = intent.getIntegerArrayListExtra(EXTRA_ROTATIONS);
            if (urls != null) mUrls.addAll(urls);
            for (int i = 0; i < mUrls.size(); i++) {
                mTitles.add(titles != null && i < titles.size() ? titles.get(i) : "");
                mRotations.add(rotations != null && i < rotations.size() && rotations.get(i) != null
                        ? rotations.get(i) : 0);
            }
            mSourceName = intent.getStringExtra(EXTRA_SOURCE_NAME);
            mIndex = intent.getIntExtra(EXTRA_START_INDEX, 0);
        }
        if (mUrls.isEmpty()) {
            finish();
            return;
        }
        mCache.evictAll();
        setSlideshow(false);
        show(Math.max(0, Math.min(mUrls.size() - 1, mIndex)), true);
    }

    private void buildUI() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        mImageView = new ImageView(this);
        mImageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(mImageView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mSpinner = TvUiKit.makeGlassSpinnerPill(this);
        root.addView(mSpinner);

        mErrorTv = new TextView(this);
        mErrorTv.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        mErrorTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        mErrorTv.setTypeface(AuraFonts.regular(this));
        mErrorTv.setGravity(Gravity.CENTER);
        mErrorTv.setVisibility(View.GONE);
        root.addView(mErrorTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        mTopOverlay = new LinearLayout(this);
        mTopOverlay.setOrientation(LinearLayout.HORIZONTAL);
        mTopOverlay.setGravity(Gravity.CENTER_VERTICAL);
        mTopOverlay.setBackground(TvUiKit.verticalGradient(0xCC000000, Color.TRANSPARENT, 0f));
        int padH = TvUiKit.dp(this, 28);
        mTopOverlay.setPadding(padH, TvUiKit.dp(this, 18), padH, TvUiKit.dp(this, 36));

        mTitleTv = new TextView(this);
        mTitleTv.setTextColor(AuraPalette.LABEL);
        AuraFonts.apply(mTitleTv, 17f, 600, true, -0.01f);
        mTitleTv.setSingleLine(true);
        mTitleTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        mTopOverlay.addView(mTitleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mCounterTv = TvUiKit.makeBadge(this, "", TvUiKit.COLOR_ACCENT_BRIGHT);
        mCounterTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.leftMargin = TvUiKit.dp(this, 12);
        mTopOverlay.addView(mCounterTv, cLp);
        root.addView(mTopOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        mHintTv = new TextView(this);
        mHintTv.setText("◀ ▶ 切换图片    OK 幻灯片播放    返回 退出");
        mHintTv.setTextColor(AuraPalette.LABEL);
        mHintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mHintTv.setTypeface(AuraFonts.medium(this));
        mHintTv.setBackground(TvUiKit.glassPanel(this, mHintTv, 18f, true, true));
        mHintTv.setPadding(TvUiKit.dp(this, 18), TvUiKit.dp(this, 8), TvUiKit.dp(this, 18), TvUiKit.dp(this, 8));
        FrameLayout.LayoutParams hLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hLp.bottomMargin = TvUiKit.dp(this, 26);
        root.addView(mHintTv, hLp);

        root.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_UP && !mUrls.isEmpty()) {
                    boolean left = event.getX() < v.getWidth() / 2f;
                    step(left ? -1 : 1);
                }
                return true;
            }
        });
        setContentView(root);
    }

    private void step(int delta) {
        if (mUrls.isEmpty()) return;
        int n = mUrls.size();
        show(((mIndex + delta) % n + n) % n, true);
        if (mSlideshow) {
            mHandler.removeCallbacks(mSlideshowTick);
            mHandler.postDelayed(mSlideshowTick, SLIDESHOW_INTERVAL_MS);
        }
    }

    private void setSlideshow(boolean on) {
        mSlideshow = on && mUrls.size() > 1;
        mHandler.removeCallbacks(mSlideshowTick);
        if (mSlideshow) {
            mHandler.postDelayed(mSlideshowTick, SLIDESHOW_INTERVAL_MS);
        }
    }

    private void show(final int index, boolean revealOverlay) {
        mIndex = index;
        final String url = mUrls.get(index);
        String title = mTitles.get(index);
        if (TextUtils.isEmpty(title)) {
            title = Uri_lastSegment(url);
        }
        mTitleTv.setText(TextUtils.isEmpty(mSourceName) ? title : (title + "  ·  来自 " + mSourceName));
        mCounterTv.setText(String.format(Locale.US, "%d / %d%s", index + 1, mUrls.size(),
                mSlideshow ? "  ▶" : ""));
        if (revealOverlay) {
            revealOverlay();
        }
        mErrorTv.setVisibility(View.GONE);

        Bitmap cached = mCache.get(url);
        final int seq = ++mLoadSeq;
        if (cached != null) {
            mSpinner.setVisibility(View.GONE);
            mImageView.setImageBitmap(cached);
            preloadNeighbors();
            return;
        }
        mSpinner.setVisibility(View.VISIBLE);
        final int rotation = mRotations.get(index);
        mLoader.execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = loadBitmap(url, rotation);
                mHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || seq != mLoadSeq) return;
                        mSpinner.setVisibility(View.GONE);
                        if (bmp != null) {
                            mCache.put(url, bmp);
                            mImageView.setImageBitmap(bmp);
                            preloadNeighbors();
                        } else {
                            mImageView.setImageDrawable(null);
                            mErrorTv.setText("图片加载失败\n请确认手机与电视在同一局域网，且图片格式受支持");
                            mErrorTv.setVisibility(View.VISIBLE);
                        }
                    }
                });
            }
        });
    }

    private void preloadNeighbors() {
        if (mUrls.size() < 2) return;
        final int next = (mIndex + 1) % mUrls.size();
        final String url = mUrls.get(next);
        if (mCache.get(url) != null) return;
        final int rotation = mRotations.get(next);
        try {
            mLoader.execute(new Runnable() {
                @Override
                public void run() {
                    Bitmap bmp = loadBitmap(url, rotation);
                    if (bmp != null) mCache.put(url, bmp);
                }
            });
        } catch (Exception ignored) {
        }
    }

    private void revealOverlay() {
        mTopOverlay.animate().cancel();
        mHintTv.animate().cancel();
        mTopOverlay.setAlpha(1f);
        mHintTv.setAlpha(1f);
        mHandler.removeCallbacks(mHideOverlay);
        mHandler.postDelayed(mHideOverlay, OVERLAY_HIDE_MS);
    }

    private Bitmap loadBitmap(String url, int rotation) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(20000);
            if (conn.getResponseCode() / 100 != 2) return null;
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream(512 * 1024);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > MAX_DOWNLOAD_BYTES) return null;
            }
            in.close();
            byte[] data = bos.toByteArray();

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int screenMax = Math.max(getResources().getDisplayMetrics().widthPixels,
                    getResources().getDisplayMetrics().heightPixels);
            int target = Math.max(1280, Math.min(2560, screenMax));
            int sample = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (bmp == null) return null;
            int rot = ((rotation % 360) + 360) % 360;
            if (rot != 0) {
                Matrix m = new Matrix();
                m.postRotate(rot);
                Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                if (rotated != bmp) bmp.recycle();
                bmp = rotated;
            }
            return bmp;
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String Uri_lastSegment(String url) {
        try {
            String seg = android.net.Uri.parse(url).getLastPathSegment();
            return seg != null ? seg : url;
        } catch (Exception e) {
            return url;
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_PAGE_UP:
                TvSounds.playMove(this);
                step(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_PAGE_DOWN:
                TvSounds.playMove(this);
                step(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_SPACE:
                TvSounds.playSelect(this);
                setSlideshow(!mSlideshow);
                mCounterTv.setText(String.format(Locale.US, "%d / %d%s", mIndex + 1, mUrls.size(),
                        mSlideshow ? "  ▶" : ""));
                revealOverlay();
                return true;
            case KeyEvent.KEYCODE_BACK:
                TvSounds.playBack(this);
                return super.onKeyDown(keyCode, event);
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_MENU:
                revealOverlay();
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }
}
