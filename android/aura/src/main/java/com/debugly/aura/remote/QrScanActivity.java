package com.debugly.aura.remote;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.debugly.aura.mobile.MobileUiKit;
import com.debugly.aura.ui.AuraFonts;
import com.debugly.aura.ui.AuraPalette;
import com.debugly.aura.ui.AuraShapes;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.GlobalHistogramBinarizer;
import com.google.zxing.common.HybridBinarizer;

import java.io.InputStream;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight native QR code scanner using the Android Camera API + ZXing core.
 * Also supports picking a QR screenshot from the gallery.
 */
@SuppressWarnings("deprecation")
public final class QrScanActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {

    public static final String EXTRA_QR_TEXT = "extra_qr_text";

    private static final int REQ_CAMERA = 4001;
    private static final int REQ_PICK_IMAGE = 4002;

    private SurfaceView mSurfaceView;
    private SurfaceHolder mHolder;
    private boolean mSurfaceReady = false;
    private Camera mCamera;
    private int mCameraId = -1;
    private boolean mTorchOn = false;
    private TextView mTorchBtn;
    private TextView mStatusTv;

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ExecutorService mDecodePool = Executors.newSingleThreadExecutor();
    private final AtomicBoolean mDecoding = new AtomicBoolean(false);
    private final AtomicBoolean mFinishedScan = new AtomicBoolean(false);
    private MultiFormatReader mReader;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        MobileUiKit.setupTranslucentBackdropBars(this);

        mReader = new MultiFormatReader();
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        mReader.setHints(hints);

        buildUI();

        if (hasCameraPermission()) {
            // Camera opens once surface is created or in onResume
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    private boolean hasCameraPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void buildUI() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        mSurfaceView = new SurfaceView(this);
        mHolder = mSurfaceView.getHolder();
        mHolder.addCallback(this);
        root.addView(mSurfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ViewfinderOverlay overlay = new ViewfinderOverlay(this);
        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top navigation bar
        final LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackground(MobileUiKit.verticalGradient(0xCC000000, Color.TRANSPARENT, 0f));
        final int initStatusH = MobileUiKit.getStatusBarHeight(this);
        topBar.setPadding(MobileUiKit.dp(this, 12), initStatusH + MobileUiKit.dp(this, 10),
                MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 18));

        MobileUiKit.PlayerIconView backBtn = MobileUiKit.makeIosBackButton(this);
        backBtn.setBackground(MobileUiKit.overlayGlassDrawable(this, 18f));
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        topBar.addView(backBtn, new LinearLayout.LayoutParams(
                MobileUiKit.dp(this, 36), MobileUiKit.dp(this, 36)));

        TextView titleTv = new TextView(this);
        titleTv.setText("扫描配对二维码");
        titleTv.setTextColor(Color.WHITE);
        AuraFonts.apply(titleTv, 17.5f, 700, true, -0.01f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = MobileUiKit.dp(this, 10);
        topBar.addView(titleTv, tLp);

        TextView albumBtn = new TextView(this);
        albumBtn.setText("相册");
        albumBtn.setTextColor(Color.WHITE);
        AuraFonts.apply(albumBtn, 13.5f, 600, false, 0f);
        albumBtn.setPadding(MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 7),
                MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 7));
        albumBtn.setBackground(MobileUiKit.overlayGlassDrawable(this, 18f));
        albumBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
                pick.setType("image/*");
                pick.addCategory(Intent.CATEGORY_OPENABLE);
                try {
                    startActivityForResult(Intent.createChooser(pick, "选择二维码图片"), REQ_PICK_IMAGE);
                } catch (Exception e) {
                    Toast.makeText(QrScanActivity.this, "无法打开相册", Toast.LENGTH_SHORT).show();
                }
            }
        });
        topBar.addView(albumBtn);
        root.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom controls & hint
        final LinearLayout bottomCol = new LinearLayout(this);
        bottomCol.setOrientation(LinearLayout.VERTICAL);
        bottomCol.setGravity(Gravity.CENTER_HORIZONTAL);
        final int initNavH = MobileUiKit.getNavBarHeight(this);
        bottomCol.setPadding(MobileUiKit.dp(this, 24), MobileUiKit.dp(this, 12),
                MobileUiKit.dp(this, 24), initNavH + MobileUiKit.dp(this, 36));

        mStatusTv = new TextView(this);
        mStatusTv.setText("将电视或 Mac 个人中心的远程控制二维码放入框内");
        mStatusTv.setTextColor(AuraPalette.LABEL);
        AuraFonts.apply(mStatusTv, 13f, 500, false, 0f);
        mStatusTv.setGravity(Gravity.CENTER);
        mStatusTv.setPadding(MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 8),
                MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 8));
        mStatusTv.setBackground(MobileUiKit.liquidGlass(this, mStatusTv, 16f, true, true));
        bottomCol.addView(mStatusTv);

        mTorchBtn = new TextView(this);
        mTorchBtn.setText("打开手电筒");
        mTorchBtn.setTextColor(Color.WHITE);
        AuraFonts.apply(mTorchBtn, 13f, 600, false, 0f);
        mTorchBtn.setPadding(MobileUiKit.dp(this, 20), MobileUiKit.dp(this, 10),
                MobileUiKit.dp(this, 20), MobileUiKit.dp(this, 10));
        mTorchBtn.setBackground(MobileUiKit.overlayGlassDrawable(this, 20f));
        mTorchBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleTorch();
            }
        });
        LinearLayout.LayoutParams torchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        torchLp.topMargin = MobileUiKit.dp(this, 16);
        bottomCol.addView(mTorchBtn, torchLp);

        root.addView(bottomCol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int left = insets.getSystemWindowInsetLeft();
                    int top = insets.getSystemWindowInsetTop();
                    int right = insets.getSystemWindowInsetRight();
                    int bottom = insets.getSystemWindowInsetBottom();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        DisplayCutout cutout = insets.getDisplayCutout();
                        if (cutout != null) {
                            left = Math.max(left, cutout.getSafeInsetLeft());
                            top = Math.max(top, cutout.getSafeInsetTop());
                            right = Math.max(right, cutout.getSafeInsetRight());
                            bottom = Math.max(bottom, cutout.getSafeInsetBottom());
                        }
                    }
                    topBar.setPadding(left + MobileUiKit.dp(QrScanActivity.this, 12),
                            top + MobileUiKit.dp(QrScanActivity.this, 10),
                            right + MobileUiKit.dp(QrScanActivity.this, 14),
                            MobileUiKit.dp(QrScanActivity.this, 18));
                    bottomCol.setPadding(left + MobileUiKit.dp(QrScanActivity.this, 24),
                            MobileUiKit.dp(QrScanActivity.this, 12),
                            right + MobileUiKit.dp(QrScanActivity.this, 24),
                            bottom + MobileUiKit.dp(QrScanActivity.this, 36));
                    return insets;
                }
            });
        }

        setContentView(root);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            root.requestApplyInsets();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mSurfaceReady && hasCameraPermission()) {
            openCamera();
        }
    }

    @Override
    protected void onPause() {
        closeCamera();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        closeCamera();
        mDecodePool.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (mSurfaceReady) {
                    openCamera();
                }
            } else {
                mStatusTv.setText("未获得相机权限，可点击右上角「相册」识别二维码图片");
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_IMAGE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            decodeFromUri(data.getData());
        }
    }

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        mSurfaceReady = true;
        if (hasCameraPermission()) {
            openCamera();
        }
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        if (mCamera != null) {
            try {
                mCamera.setPreviewDisplay(holder);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        mSurfaceReady = false;
        closeCamera();
    }

    private void openCamera() {
        if (mCamera != null || !mSurfaceReady) return;
        try {
            mCameraId = findBackCameraId();
            if (mCameraId < 0) {
                mStatusTv.setText("未检测到可用摄像头，请点击右上角「相册」识别二维码");
                return;
            }
            mCamera = Camera.open(mCameraId);
            Camera.Parameters params = mCamera.getParameters();
            Camera.Size best = choosePreviewSize(params.getSupportedPreviewSizes());
            if (best != null) {
                params.setPreviewSize(best.width, best.height);
            }
            List<String> focusModes = params.getSupportedFocusModes();
            if (focusModes != null) {
                if (focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                    params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                } else if (focusModes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                    params.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
                }
            }
            mCamera.setParameters(params);
            mCamera.setDisplayOrientation(computeDisplayOrientation(mCameraId));
            mCamera.setPreviewDisplay(mHolder);
            mCamera.setPreviewCallback(this);
            mCamera.startPreview();
        } catch (Exception e) {
            closeCamera();
            mStatusTv.setText("打开摄像头失败，可点击右上角「相册」识别二维码");
        }
    }

    private void closeCamera() {
        mTorchOn = false;
        if (mCamera != null) {
            try {
                mCamera.setPreviewCallback(null);
                mCamera.stopPreview();
                mCamera.release();
            } catch (Exception ignored) {
            }
            mCamera = null;
        }
    }

    private void toggleTorch() {
        if (mCamera == null) return;
        try {
            Camera.Parameters p = mCamera.getParameters();
            List<String> modes = p.getSupportedFlashModes();
            if (modes == null || !modes.contains(Camera.Parameters.FLASH_MODE_TORCH)) {
                Toast.makeText(this, "当前设备不支持手电筒", Toast.LENGTH_SHORT).show();
                return;
            }
            mTorchOn = !mTorchOn;
            p.setFlashMode(mTorchOn ? Camera.Parameters.FLASH_MODE_TORCH : Camera.Parameters.FLASH_MODE_OFF);
            mCamera.setParameters(p);
            mTorchBtn.setText(mTorchOn ? "关闭手电筒" : "打开手电筒");
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onPreviewFrame(final byte[] data, Camera camera) {
        if (data == null || mFinishedScan.get() || !mDecoding.compareAndSet(false, true)) {
            return;
        }
        final int w;
        final int h;
        try {
            Camera.Size s = camera.getParameters().getPreviewSize();
            w = s.width;
            h = s.height;
        } catch (Exception e) {
            mDecoding.set(false);
            return;
        }
        mDecodePool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String decoded = tryDecodeYuv(data, w, h);
                    if (!TextUtils.isEmpty(decoded) && mFinishedScan.compareAndSet(false, true)) {
                        final String resultText = decoded;
                        mMain.post(new Runnable() {
                            @Override
                            public void run() {
                                deliverResult(resultText);
                            }
                        });
                    }
                } finally {
                    mDecoding.set(false);
                }
            }
        });
    }

    private String tryDecodeYuv(byte[] yuv, int width, int height) {
        if (width <= 0 || height <= 0 || yuv.length < width * height) return null;
        // 1. Center square crop (fastest and covers normal framing)
        int side = Math.min(width, height) * 3 / 4;
        int left = (width - side) / 2;
        int top = (height - side) / 2;
        String res = decodeSource(new PlanarYUVLuminanceSource(yuv, width, height, left, top, side, side, false));
        if (res != null) return res;
        // 2. Full frame fallback (handles close/wide QR codes)
        return decodeSource(new PlanarYUVLuminanceSource(yuv, width, height, 0, 0, width, height, false));
    }

    private String decodeSource(com.google.zxing.LuminanceSource source) {
        try {
            Result r = mReader.decodeWithState(new BinaryBitmap(new HybridBinarizer(source)));
            if (r != null && !TextUtils.isEmpty(r.getText())) return r.getText();
        } catch (Exception ignored) {
        } finally {
            mReader.reset();
        }
        try {
            Result r = mReader.decodeWithState(new BinaryBitmap(new GlobalHistogramBinarizer(source)));
            if (r != null && !TextUtils.isEmpty(r.getText())) return r.getText();
        } catch (Exception ignored) {
        } finally {
            mReader.reset();
        }
        return null;
    }

    private void decodeFromUri(final Uri uri) {
        mDecodePool.execute(new Runnable() {
            @Override
            public void run() {
                String text = null;
                try {
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        BitmapFactory.decodeStream(in, null, bounds);
                    }
                    int sample = 1;
                    while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1200) {
                        sample *= 2;
                    }
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = sample;
                    Bitmap bmp;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        bmp = BitmapFactory.decodeStream(in, null, opts);
                    }
                    if (bmp != null) {
                        int w = bmp.getWidth();
                        int h = bmp.getHeight();
                        int[] pixels = new int[w * h];
                        bmp.getPixels(pixels, 0, w, 0, 0, w, h);
                        bmp.recycle();
                        text = decodeSource(new RGBLuminanceSource(w, h, pixels));
                    }
                } catch (Exception ignored) {
                }
                final String found = text;
                mMain.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!TextUtils.isEmpty(found)) {
                            mFinishedScan.set(true);
                            deliverResult(found);
                        } else {
                            Toast.makeText(QrScanActivity.this, "未在所选图片中识别到二维码", Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        });
    }

    private void deliverResult(String text) {
        Intent out = new Intent();
        out.putExtra(EXTRA_QR_TEXT, text);
        setResult(RESULT_OK, out);
        finish();
    }

    private static int findBackCameraId() {
        int count = Camera.getNumberOfCameras();
        int fallback = -1;
        for (int i = 0; i < count; i++) {
            Camera.CameraInfo info = new Camera.CameraInfo();
            Camera.getCameraInfo(i, info);
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return i;
            if (fallback < 0) fallback = i;
        }
        return fallback;
    }

    private static Camera.Size choosePreviewSize(List<Camera.Size> sizes) {
        if (sizes == null || sizes.isEmpty()) return null;
        Camera.Size best = sizes.get(0);
        int bestDiff = Integer.MAX_VALUE;
        for (Camera.Size s : sizes) {
            int diff = Math.abs(s.width - 1280) + Math.abs(s.height - 720);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = s;
            }
        }
        return best;
    }

    private int computeDisplayOrientation(int cameraId) {
        Camera.CameraInfo info = new Camera.CameraInfo();
        Camera.getCameraInfo(cameraId, info);
        int rotation = getWindowManager().getDefaultDisplay().getRotation();
        int degrees = 0;
        if (rotation == Surface.ROTATION_90) degrees = 90;
        else if (rotation == Surface.ROTATION_180) degrees = 180;
        else if (rotation == Surface.ROTATION_270) degrees = 270;
        if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            return (360 - ((info.orientation + degrees) % 360)) % 360;
        }
        return (info.orientation - degrees + 360) % 360;
    }

    /** Translucent scan mask with smooth squircle center cutout and gradient cyan scan bar. */
    private static final class ViewfinderOverlay extends View {
        private final Paint mMaskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFramePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mCornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mLaserPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mBox = new RectF();
        private final android.graphics.Path mMaskPath = new android.graphics.Path();
        private float mLaserFrac = 0f;
        private float mCornerRadius;
        private int mLastW = -1;

        ViewfinderOverlay(Activity ctx) {
            super(ctx);
            mCornerRadius = MobileUiKit.dp(ctx, 22);
            mMaskPaint.setColor(0x94000000);
            mMaskPaint.setStyle(Paint.Style.FILL);
            mFramePaint.setColor(0x4DFFFFFF);
            mFramePaint.setStyle(Paint.Style.STROKE);
            mFramePaint.setStrokeWidth(MobileUiKit.dp(ctx, 1));

            mCornerPaint.setColor(AuraPalette.FOCUS);
            mCornerPaint.setStyle(Paint.Style.STROKE);
            mCornerPaint.setStrokeWidth(MobileUiKit.dp(ctx, 3.5f));
            mCornerPaint.setStrokeCap(Paint.Cap.ROUND);

            mLaserPaint.setStrokeWidth(MobileUiKit.dp(ctx, 2.5f));
            mLaserPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            float side = Math.min(w, h) * 0.64f;
            float left = (w - side) / 2f;
            float top = (h - side) / 2f - side * 0.08f;
            mBox.set(left, top, left + side, top + side);

            // Dim outside smooth squircle cutout using even-odd path
            mMaskPath.reset();
            mMaskPath.setFillType(android.graphics.Path.FillType.EVEN_ODD);
            mMaskPath.addRect(0f, 0f, w, h, android.graphics.Path.Direction.CW);
            android.graphics.Path hole = AuraShapes.smoothRect(mBox, mCornerRadius, mCornerRadius);
            mMaskPath.addPath(hole);
            canvas.drawPath(mMaskPath, mMaskPaint);
            canvas.drawPath(hole, mFramePaint);

            // 4 sleek rounded corner highlights
            float r = mCornerRadius;
            float arm = side * 0.11f;
            canvas.drawArc(new RectF(mBox.left, mBox.top, mBox.left + r * 2, mBox.top + r * 2), 180f, 90f, false, mCornerPaint);
            canvas.drawLine(mBox.left + r, mBox.top, mBox.left + arm + r * 0.4f, mBox.top, mCornerPaint);
            canvas.drawLine(mBox.left, mBox.top + r, mBox.left, mBox.top + arm + r * 0.4f, mCornerPaint);

            canvas.drawArc(new RectF(mBox.right - r * 2, mBox.top, mBox.right, mBox.top + r * 2), 270f, 90f, false, mCornerPaint);
            canvas.drawLine(mBox.right - arm - r * 0.4f, mBox.top, mBox.right - r, mBox.top, mCornerPaint);
            canvas.drawLine(mBox.right, mBox.top + r, mBox.right, mBox.top + arm + r * 0.4f, mCornerPaint);

            canvas.drawArc(new RectF(mBox.left, mBox.bottom - r * 2, mBox.left + r * 2, mBox.bottom), 90f, 90f, false, mCornerPaint);
            canvas.drawLine(mBox.left + r, mBox.bottom, mBox.left + arm + r * 0.4f, mBox.bottom, mCornerPaint);
            canvas.drawLine(mBox.left, mBox.bottom - arm - r * 0.4f, mBox.left, mBox.bottom - r, mCornerPaint);

            canvas.drawArc(new RectF(mBox.right - r * 2, mBox.bottom - r * 2, mBox.right, mBox.bottom), 0f, 90f, false, mCornerPaint);
            canvas.drawLine(mBox.right - arm - r * 0.4f, mBox.bottom, mBox.right - r, mBox.bottom, mCornerPaint);
            canvas.drawLine(mBox.right, mBox.bottom - arm - r * 0.4f, mBox.right, mBox.bottom - r, mCornerPaint);

            // Moving cyan gradient scan bar
            float x0 = mBox.left + side * 0.1f;
            float x1 = mBox.right - side * 0.1f;
            if (mLastW != w) {
                mLastW = w;
                mLaserPaint.setShader(new LinearGradient(
                        x0, 0f, x1, 0f,
                        new int[]{0x0032D7EE, AuraPalette.LIVE_CYAN, 0x0032D7EE},
                        new float[]{0f, 0.5f, 1f},
                        Shader.TileMode.CLAMP
                ));
            }
            float ly = mBox.top + side * (0.10f + 0.80f * mLaserFrac);
            canvas.drawLine(x0, ly, x1, ly, mLaserPaint);

            mLaserFrac += 0.015f;
            if (mLaserFrac > 1f) mLaserFrac = 0f;
            postInvalidateDelayed(32);
        }
    }
}
