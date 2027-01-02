package com.debugly.aura.mobile;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.debugly.aura.mobile.MobileDownloadManager.DownloadAlbumGroup;
import com.debugly.aura.mobile.MobileDownloadManager.DownloadTask;
import com.debugly.aura.remote.PairedDeviceStore;
import com.debugly.aura.remote.PairedDeviceStore.PairedDevice;
import com.debugly.aura.remote.QrScanActivity;
import com.debugly.aura.remote.RemoteCastClient;
import com.debugly.aura.remote.RemoteCastClient.CastItem;
import com.debugly.aura.ui.AuraAmbientBackdrop;
import com.debugly.aura.ui.AuraFonts;
import com.debugly.aura.ui.AuraPalette;
import com.debugly.aura.remote.RemoteMediaShareServer;
import com.debugly.aura.remote.RemoteProtocol;
import com.debugly.aura.remote.RemoteShareKeepAliveService;
import com.debugly.aura.remote.TvApkInstaller;
import com.debugly.aura.tv.source.TVBoxSourceManager;

import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Mobile Remote Control hub:
 * - Top-right QR scanner to pair with one or more Android TV / macOS Aura receivers
 * - Manage paired devices (multiple devices supported; chooser appears on push when > 1)
 * - Push phone's completed offline downloaded episodes (grouped by album) directly to receiver
 * - Push gallery videos & photos, local music, and phone storage videos/photos/audio
 */
public final class MobileRemoteControlActivity extends Activity {

    private static final int REQ_SCAN_QR = 5101;
    private static final int REQ_PICK_GALLERY_VIDEO = 5102;
    private static final int REQ_PICK_GALLERY_PHOTO = 5103;
    private static final int REQ_PICK_LOCAL_AUDIO = 5104;
    private static final int REQ_PICK_STORAGE_MEDIA = 5105;
    private static final int REQ_PICK_APK = 5106;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private Runnable mApkPollRunnable;
    private Dialog mApkProgressDialog;

    private interface DeviceTargetCallback {
        void onDeviceChosen(PairedDevice device);
    }

    private LinearLayout mHeaderBar;
    private LinearLayout mKeepAliveBanner;
    private TextView mKeepAliveText;
    private TextView mBatteryOptChip;
    private TextView mPairedSectionTitle;
    private LinearLayout mPairedDevicesContainer;
    private TextView mDownloadsSectionTitle;
    private LinearLayout mDownloadsContainer;

    private final Set<String> mExpandedAlbums = new HashSet<>();
    private boolean mInitialExpandDone = false;

    private final RemoteShareKeepAliveService.StateListener mKeepAliveListener =
            new RemoteShareKeepAliveService.StateListener() {
                @Override
                public void onKeepAliveStateChanged(boolean running, String deviceName, String title) {
                    refreshKeepAliveBanner();
                }
            };

    private final MobileDownloadManager.DownloadListener mDownloadListener =
            new MobileDownloadManager.DownloadListener() {
                @Override
                public void onDownloadsChanged() {
                    refreshDownloadsSection();
                }
            };

    private int mInsetLeft = 0;
    private int mInsetTop = 0;
    private int mInsetRight = 0;
    private int mInsetBottom = 0;
    private LinearLayout mBodyContent;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        MobileUiKit.setupTranslucentBackdropBars(this);
        mInsetTop = MobileUiKit.getStatusBarHeight(this);
        mInsetBottom = MobileUiKit.getNavBarHeight(this);
        buildUI();
        refreshAll();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        MobileUiKit.setupTranslucentBackdropBars(this);
        applyInsets();
    }

    private void applyInsets() {
        boolean land = MobileUiKit.isLandscape(this);
        if (mHeaderBar != null) {
            mHeaderBar.setPadding(
                    mInsetLeft + MobileUiKit.dp(this, 10),
                    mInsetTop + MobileUiKit.dp(this, land ? 4 : 8),
                    mInsetRight + MobileUiKit.dp(this, 14),
                    MobileUiKit.dp(this, land ? 6 : 10)
            );
        }
        if (mBodyContent != null) {
            int padH = MobileUiKit.dp(this, land ? 18 : 14);
            mBodyContent.setPadding(
                    mInsetLeft + padH,
                    MobileUiKit.dp(this, 14),
                    mInsetRight + padH,
                    mInsetBottom + MobileUiKit.dp(this, 28)
            );
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        MobileDownloadManager.getInstance(this).addListener(mDownloadListener);
        RemoteShareKeepAliveService.addListener(mKeepAliveListener);
        refreshAll();
    }

    @Override
    protected void onStop() {
        MobileDownloadManager.getInstance(this).removeListener(mDownloadListener);
        RemoteShareKeepAliveService.removeListener(mKeepAliveListener);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        stopApkStatusPolling();
        if (mApkProgressDialog != null && mApkProgressDialog.isShowing()) {
            mApkProgressDialog.dismiss();
        }
        super.onDestroy();
    }

    private void buildUI() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        AuraAmbientBackdrop.attachTo(root);

        // 1. Top Navigation Bar (Back + Title + Top-Right Scan QR button)
        mHeaderBar = new LinearLayout(this);
        mHeaderBar.setOrientation(LinearLayout.HORIZONTAL);
        mHeaderBar.setGravity(Gravity.CENTER_VERTICAL);
        mHeaderBar.setBackgroundColor(AuraPalette.BG_BAR_GLASS);
        mHeaderBar.setPadding(
                mInsetLeft + MobileUiKit.dp(this, 10),
                mInsetTop + MobileUiKit.dp(this, 8),
                mInsetRight + MobileUiKit.dp(this, 14),
                MobileUiKit.dp(this, 10)
        );

        MobileUiKit.PlayerIconView backBtn = MobileUiKit.makeIosBackButton(this);
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        mHeaderBar.addView(backBtn, new LinearLayout.LayoutParams(
                MobileUiKit.dp(this, 36), MobileUiKit.dp(this, 36)));

        TextView titleTv = new TextView(this);
        titleTv.setText("远程控制");
        titleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(titleTv, 18.5f, 600, true, -0.01f);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = MobileUiKit.dp(this, 6);
        mHeaderBar.addView(titleTv, titleLp);

        LinearLayout scanBtn = new LinearLayout(this);
        scanBtn.setOrientation(LinearLayout.HORIZONTAL);
        scanBtn.setGravity(Gravity.CENTER_VERTICAL);
        scanBtn.setClickable(true);
        scanBtn.setContentDescription("扫码配对");
        scanBtn.setMinimumHeight(MobileUiKit.dp(this, 36));
        scanBtn.setPadding(MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 7),
                MobileUiKit.dp(this, 13), MobileUiKit.dp(this, 7));
        scanBtn.setBackground(MobileUiKit.rippleSmooth(
                AuraPalette.BLUE,
                MobileUiKit.dp(this, 18),
                0x33FFFFFF,
                MobileUiKit.dp(this, 1)
        ));

        MobileUiKit.PlayerIconView scanIcon = new MobileUiKit.PlayerIconView(
                this, MobileUiKit.PlayerIconView.ICON_SCAN, 16f);
        scanIcon.setIconColor(Color.WHITE);
        scanIcon.setClickable(false);
        scanIcon.setFocusable(false);
        scanIcon.setBackground(null);
        scanBtn.addView(scanIcon, new LinearLayout.LayoutParams(
                MobileUiKit.dp(this, 18), MobileUiKit.dp(this, 18)));

        TextView scanLabel = new TextView(this);
        scanLabel.setText("扫码");
        scanLabel.setTextColor(Color.WHITE);
        AuraFonts.apply(scanLabel, 13f, 600, false, 0f);
        LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slLp.leftMargin = MobileUiKit.dp(this, 5);
        scanBtn.addView(scanLabel, slLp);

        scanBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchQrScanner();
            }
        });
        mHeaderBar.addView(scanBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(mHeaderBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View div = new View(this);
        div.setBackgroundColor(MobileUiKit.COLOR_DIVIDER);
        root.addView(div, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(this, 1)));

        // 2. Scrollable Body
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);

        LinearLayout content = new LinearLayout(this);
        mBodyContent = content;
        content.setOrientation(LinearLayout.VERTICAL);
        int padH = MobileUiKit.dp(this, 14);
        content.setPadding(mInsetLeft + padH, MobileUiKit.dp(this, 14),
                mInsetRight + padH, mInsetBottom + MobileUiKit.dp(this, 28));

        // Active Background Keep-Alive Banner (visible while LAN sharing is active)
        mKeepAliveBanner = new LinearLayout(this);
        mKeepAliveBanner.setOrientation(LinearLayout.HORIZONTAL);
        mKeepAliveBanner.setGravity(Gravity.CENTER_VERTICAL);
        mKeepAliveBanner.setPadding(MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 10),
                MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 10));
        mKeepAliveBanner.setBackground(MobileUiKit.smoothSurface(
                AuraPalette.GREEN_SOFT,
                MobileUiKit.dp(this, 14),
                AuraPalette.GREEN_STROKE,
                MobileUiKit.dp(this, 1)
        ));
        mKeepAliveText = new TextView(this);
        mKeepAliveText.setTextColor(MobileUiKit.COLOR_SUCCESS);
        AuraFonts.apply(mKeepAliveText, 12.5f, 600, false, 0f);
        mKeepAliveText.setSingleLine(true);
        mKeepAliveText.setEllipsize(TextUtils.TruncateAt.END);
        mKeepAliveBanner.addView(mKeepAliveText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView stopShareBtn = MobileUiKit.makeIconChip(this, "停止共享",
                MobileUiKit.COLOR_DANGER, AuraPalette.RED_SOFT, AuraPalette.RED_STROKE);
        stopShareBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                RemoteShareKeepAliveService.stop(MobileRemoteControlActivity.this);
                Toast.makeText(MobileRemoteControlActivity.this, "已停止后台投屏共享", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams ssLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ssLp.leftMargin = MobileUiKit.dp(this, 8);
        mKeepAliveBanner.addView(stopShareBtn, ssLp);
        mKeepAliveBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams kaLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        kaLp.bottomMargin = MobileUiKit.dp(this, 12);
        content.addView(mKeepAliveBanner, kaLp);

        // Section A: Paired Devices Header (+ Battery Optimization Exemption Chip)
        LinearLayout pairedHeader = new LinearLayout(this);
        pairedHeader.setOrientation(LinearLayout.HORIZONTAL);
        pairedHeader.setGravity(Gravity.CENTER_VERTICAL);

        mPairedSectionTitle = makeSectionTitle("已配对设备");
        pairedHeader.addView(mPairedSectionTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mBatteryOptChip = MobileUiKit.makeIconChip(this, "允许后台保活",
                MobileUiKit.COLOR_WARNING, AuraPalette.ORANGE_SOFT, AuraPalette.ORANGE_STROKE);
        mBatteryOptChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestIgnoreBatteryOptimizations();
            }
        });
        mBatteryOptChip.setVisibility(View.GONE);
        pairedHeader.addView(mBatteryOptChip);
        content.addView(pairedHeader);

        mPairedDevicesContainer = new LinearLayout(this);
        mPairedDevicesContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams pdLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pdLp.topMargin = MobileUiKit.dp(this, 8);
        content.addView(mPairedDevicesContainer, pdLp);

        // Section B: Push Phone Gallery & Local Storage Media
        TextView mediaTitle = makeSectionTitle("推送手机相册与本地文件");
        LinearLayout.LayoutParams mtLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mtLp.topMargin = MobileUiKit.dp(this, 18);
        content.addView(mediaTitle, mtLp);

        content.addView(buildLocalMediaGrid(), makeTopMarginLp(8));

        // Section C: Offline Downloaded Episodes (Push to play)
        mDownloadsSectionTitle = makeSectionTitle("手机已下载剧集 · 点击推送播放");
        LinearLayout.LayoutParams dtLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dtLp.topMargin = MobileUiKit.dp(this, 20);
        content.addView(mDownloadsSectionTitle, dtLp);

        mDownloadsContainer = new LinearLayout(this);
        mDownloadsContainer.setOrientation(LinearLayout.VERTICAL);
        content.addView(mDownloadsContainer, makeTopMarginLp(8));

        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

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
                    mInsetLeft = left;
                    mInsetTop = top;
                    mInsetRight = right;
                    mInsetBottom = bottom;
                    applyInsets();
                    return insets;
                }
            });
        }

        setContentView(root);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            root.requestApplyInsets();
        }
    }

    private LinearLayout buildLocalMediaGrid() {
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.addView(makeMediaPickCard(MobileUiKit.PlayerIconView.ICON_VIDEO, "相册视频", "推送相册视频",
                MobileUiKit.COLOR_ACCENT_BRIGHT, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openMediaPicker(REQ_PICK_GALLERY_VIDEO, "video/*", null, "选择相册视频");
                    }
                }), makeGridCellLp(false));
        row1.addView(makeMediaPickCard(MobileUiKit.PlayerIconView.ICON_PHOTO, "相册照片", "多选照片投屏",
                MobileUiKit.COLOR_SUCCESS, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openMediaPicker(REQ_PICK_GALLERY_PHOTO, "image/*", null, "选择相册照片");
                    }
                }), makeGridCellLp(true));
        grid.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.addView(makeMediaPickCard(MobileUiKit.PlayerIconView.ICON_AUDIO, "本地音乐", "推送本地音频",
                MobileUiKit.COLOR_WARNING, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openMediaPicker(REQ_PICK_LOCAL_AUDIO, "audio/*", null, "选择本地音乐");
                    }
                }), makeGridCellLp(false));
        row2.addView(makeMediaPickCard(MobileUiKit.PlayerIconView.ICON_FOLDER, "手机存储", "视频/图片/音乐",
                MobileUiKit.COLOR_LIVE_CYAN, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openMediaPicker(REQ_PICK_STORAGE_MEDIA, "*/*",
                                new String[]{"video/*", "image/*", "audio/*"}, "选择存储中的媒体文件");
                    }
                }), makeGridCellLp(true));
        LinearLayout.LayoutParams r2Lp = makeTopMarginLp(9);
        grid.addView(row2, r2Lp);

        LinearLayout apkCard = makeMediaPickCard(MobileUiKit.PlayerIconView.ICON_APK, "电视安装 APK", "选择 .apk 安装到电视，支持更新 Aura 自身",
                MobileUiKit.COLOR_ACCENT, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openApkPicker();
                    }
                });
        grid.addView(apkCard, makeTopMarginLp(9));

        return grid;
    }

    private LinearLayout makeMediaPickCard(int iconType, String title, String subtitle,
                                           int tintColor, View.OnClickListener onClick) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setClickable(true);
        int pad = MobileUiKit.dp(this, 12);
        card.setPadding(pad, MobileUiKit.dp(this, 12), pad, MobileUiKit.dp(this, 12));
        card.setBackground(MobileUiKit.rippleSmooth(
                AuraPalette.FILL,
                MobileUiKit.dp(this, 16),
                AuraPalette.HAIRLINE,
                MobileUiKit.dp(this, 1)
        ));

        FrameLayout iconBadge = new FrameLayout(this);
        iconBadge.setBackground(MobileUiKit.smoothSurface(
                Color.argb(38, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor)),
                MobileUiKit.dp(this, 12),
                Color.argb(80, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor)),
                MobileUiKit.dp(this, 1)
        ));
        MobileUiKit.PlayerIconView iv = new MobileUiKit.PlayerIconView(this, iconType, 20f);
        iv.setIconColor(tintColor);
        iv.setClickable(false);
        iv.setFocusable(false);
        iv.setBackground(null);
        iconBadge.addView(iv, new FrameLayout.LayoutParams(
                MobileUiKit.dp(this, 24), MobileUiKit.dp(this, 24), Gravity.CENTER));
        card.addView(iconBadge, new LinearLayout.LayoutParams(
                MobileUiKit.dp(this, 40), MobileUiKit.dp(this, 40)));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tcLp.leftMargin = MobileUiKit.dp(this, 11);

        TextView tTv = new TextView(this);
        tTv.setText(title);
        tTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(tTv, 14f, 600, false, -0.005f);
        tTv.setSingleLine(true);
        textCol.addView(tTv);

        TextView sTv = new TextView(this);
        sTv.setText(subtitle);
        sTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        AuraFonts.apply(sTv, 11.5f, 400, false, 0f);
        sTv.setSingleLine(true);
        sTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = MobileUiKit.dp(this, 2);
        textCol.addView(sTv, sLp);

        card.addView(textCol, tcLp);
        card.setOnClickListener(onClick);
        return card;
    }

    private void refreshAll() {
        refreshKeepAliveBanner();
        refreshBatteryOptChip();
        refreshPairedDevicesSection();
        refreshDownloadsSection();
    }

    private void refreshKeepAliveBanner() {
        if (mKeepAliveBanner == null) return;
        if (RemoteShareKeepAliveService.isRunning()) {
            String dev = RemoteShareKeepAliveService.getActiveDeviceName();
            String msg = TextUtils.isEmpty(dev)
                    ? "● 后台投屏共享保活中 · 切后台不断连"
                    : ("● 后台保活中 · 正在向「" + dev + "」共享");
            mKeepAliveText.setText(msg);
            mKeepAliveBanner.setVisibility(View.VISIBLE);
        } else {
            mKeepAliveBanner.setVisibility(View.GONE);
        }
    }

    private void refreshBatteryOptChip() {
        if (mBatteryOptChip == null) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            mBatteryOptChip.setVisibility(View.GONE);
            return;
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean ignoring = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        mBatteryOptChip.setVisibility(ignoring ? View.GONE : View.VISIBLE);
    }

    private void requestIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
                Toast.makeText(this, "请在系统设置中为本应用关闭电池优化以防止后台断连", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void refreshPairedDevicesSection() {
        List<PairedDevice> devices = PairedDeviceStore.getInstance(this).getDevices();
        mPairedSectionTitle.setText(devices.isEmpty()
                ? "已配对设备" : ("已配对设备 (" + devices.size() + ")"));
        mPairedDevicesContainer.removeAllViews();

        if (devices.isEmpty()) {
            LinearLayout emptyCard = new LinearLayout(this);
            emptyCard.setOrientation(LinearLayout.VERTICAL);
            emptyCard.setGravity(Gravity.CENTER_HORIZONTAL);
            int pad = MobileUiKit.dp(this, 18);
            emptyCard.setPadding(pad, MobileUiKit.dp(this, 18), pad, MobileUiKit.dp(this, 18));
            emptyCard.setBackground(MobileUiKit.glassCardDrawable(this, 15f));

            TextView emptyTitle = new TextView(this);
            emptyTitle.setText("尚未配对任何播放设备");
            emptyTitle.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
            AuraFonts.apply(emptyTitle, 14.5f, 600, false, 0f);
            emptyCard.addView(emptyTitle);

            TextView emptySub = new TextView(this);
            emptySub.setText("在电视或 Mac 端打开「个人中心 → 远程控制」，使用右上角扫码配对（支持同时保存多个设备）");
            emptySub.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
            AuraFonts.apply(emptySub, 12f, 400, false, 0f);
            emptySub.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams esLp = makeTopMarginLp(6);
            emptyCard.addView(emptySub, esLp);

            TextView quickScanBtn = MobileUiKit.makePillButton(this, "立即扫码配对", true);
            quickScanBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    launchQrScanner();
                }
            });
            LinearLayout.LayoutParams qsLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            qsLp.topMargin = MobileUiKit.dp(this, 12);
            emptyCard.addView(quickScanBtn, qsLp);

            mPairedDevicesContainer.addView(emptyCard);
            return;
        }

        for (int i = 0; i < devices.size(); i++) {
            final PairedDevice dev = devices.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int pad = MobileUiKit.dp(this, 12);
            row.setPadding(pad, MobileUiKit.dp(this, 11), pad, MobileUiKit.dp(this, 11));
            row.setBackground(MobileUiKit.smoothSurface(
                    AuraPalette.FILL,
                    MobileUiKit.dp(this, 14),
                    i == 0 ? AuraPalette.LIVE_CYAN_STROKE : AuraPalette.HAIRLINE,
                    MobileUiKit.dp(this, 1)
            ));

            boolean isMac = RemoteProtocol.PLATFORM_MACOS.equals(dev.platform);
            TextView badge = MobileUiKit.makeTag(this, isMac ? "Mac" : "TV",
                    isMac ? MobileUiKit.COLOR_ACCENT_BRIGHT : MobileUiKit.COLOR_LIVE_CYAN);
            row.addView(badge);

            LinearLayout infoCol = new LinearLayout(this);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            icLp.leftMargin = MobileUiKit.dp(this, 10);

            TextView nameTv = new TextView(this);
            nameTv.setText(dev.name);
            nameTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
            AuraFonts.apply(nameTv, 14.5f, 600, false, 0f);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            infoCol.addView(nameTv);

            TextView addrTv = new TextView(this);
            addrTv.setText(dev.addressLabel() + " · " + dev.platformLabel());
            addrTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
            AuraFonts.apply(addrTv, 11.5f, 400, false, 0f);
            addrTv.setSingleLine(true);
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            aLp.topMargin = MobileUiKit.dp(this, 2);
            infoCol.addView(addrTv, aLp);
            row.addView(infoCol, icLp);

            TextView removeBtn = MobileUiKit.makeIconChip(this, "移除",
                    MobileUiKit.COLOR_DANGER, AuraPalette.RED_SOFT, AuraPalette.RED_STROKE);
            removeBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmRemoveDevice(dev);
                }
            });
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.leftMargin = MobileUiKit.dp(this, 8);
            row.addView(removeBtn, rLp);

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) rowLp.topMargin = MobileUiKit.dp(this, 8);
            mPairedDevicesContainer.addView(row, rowLp);
        }
    }

    private void refreshDownloadsSection() {
        List<DownloadTask> all = MobileDownloadManager.getInstance(this).getAllTasks();
        List<DownloadTask> ready = new ArrayList<>();
        for (DownloadTask t : all) {
            if (t != null && t.isLocalFileReady()) {
                ready.add(t);
            }
        }
        List<DownloadAlbumGroup> albums = MobileDownloadManager.groupTasksByAlbum(ready);
        if (!mInitialExpandDone && !albums.isEmpty()) {
            mInitialExpandDone = true;
            if (albums.size() <= 3) {
                for (DownloadAlbumGroup g : albums) {
                    mExpandedAlbums.add(g.albumKey);
                }
            } else {
                mExpandedAlbums.add(albums.get(0).albumKey);
            }
        }

        mDownloadsSectionTitle.setText(ready.isEmpty()
                ? "手机已下载剧集"
                : ("手机已下载剧集 (" + albums.size() + "部 · " + ready.size() + "集) · 点击推送播放"));
        mDownloadsContainer.removeAllViews();

        if (albums.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            int pad = MobileUiKit.dp(this, 22);
            empty.setPadding(pad, pad, pad, pad);
            empty.setBackground(MobileUiKit.smoothSurface(
                    AuraPalette.FILL,
                    MobileUiKit.dp(this, 14),
                    AuraPalette.HAIRLINE,
                    MobileUiKit.dp(this, 1)
            ));
            TextView t = new TextView(this);
            t.setText("手机上暂无已完成的离线下载剧集");
            t.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
            AuraFonts.apply(t, 13.5f, 500, false, 0f);
            empty.addView(t);

            TextView s = new TextView(this);
            s.setText("离线下载完成后会显示在这里，点击任意剧集即可通过局域网推送到配对的电视或 Mac 播放");
            s.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
            AuraFonts.apply(s, 11.5f, 400, false, 0f);
            s.setGravity(Gravity.CENTER);
            empty.addView(s, makeTopMarginLp(5));
            mDownloadsContainer.addView(empty);
            return;
        }

        for (int aIdx = 0; aIdx < albums.size(); aIdx++) {
            final DownloadAlbumGroup album = albums.get(aIdx);
            final boolean expanded = mExpandedAlbums.contains(album.albumKey);

            LinearLayout albumBlock = new LinearLayout(this);
            albumBlock.setOrientation(LinearLayout.VERTICAL);
            albumBlock.setBackground(MobileUiKit.glassCardDrawable(this, 15f));

            // Album header row
            LinearLayout header = new LinearLayout(this);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setClickable(true);
            int hPad = MobileUiKit.dp(this, 12);
            header.setPadding(hPad, MobileUiKit.dp(this, 11), hPad, MobileUiKit.dp(this, 11));
            header.setBackground(MobileUiKit.rippleSmooth(
                    Color.TRANSPARENT, MobileUiKit.dp(this, 15), 0, 0f));

            MobileUiKit.MobilePosterFrame posterFrame = new MobileUiKit.MobilePosterFrame(this, 8f);
            ImageView poster = new ImageView(this);
            poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
            posterFrame.addView(poster, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            String posterSource = album.posterPathOrUrl;
            if (!TextUtils.isEmpty(posterSource)) {
                TVBoxSourceManager.getInstance(this).loadImage(posterSource, poster);
            }
            header.addView(posterFrame, new LinearLayout.LayoutParams(
                    MobileUiKit.dp(this, 42), MobileUiKit.dp(this, 56)));

            LinearLayout metaCol = new LinearLayout(this);
            metaCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            mLp.leftMargin = MobileUiKit.dp(this, 11);

            TextView albumTitle = new TextView(this);
            albumTitle.setText(album.title);
            albumTitle.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
            AuraFonts.apply(albumTitle, 15f, 600, false, -0.005f);
            albumTitle.setSingleLine(true);
            albumTitle.setEllipsize(TextUtils.TruncateAt.END);
            metaCol.addView(albumTitle);

            TextView albumSub = new TextView(this);
            albumSub.setText("已离线 " + album.tasks.size() + " 集 · "
                    + MobileDownloadManager.formatFileSize(album.totalDownloadedBytes));
            albumSub.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
            AuraFonts.apply(albumSub, 12f, 400, false, 0f);
            albumSub.setSingleLine(true);
            metaCol.addView(albumSub, makeTopMarginLp(3));
            header.addView(metaCol, mLp);

            MobileUiKit.PlayerIconView chevron = new MobileUiKit.PlayerIconView(
                    this,
                    expanded ? MobileUiKit.PlayerIconView.ICON_CHEVRON_UP
                            : MobileUiKit.PlayerIconView.ICON_CHEVRON_DOWN,
                    16f);
            chevron.setIconColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
            chevron.setClickable(false);
            chevron.setFocusable(false);
            chevron.setBackground(null);
            header.addView(chevron, new LinearLayout.LayoutParams(
                    MobileUiKit.dp(this, 24), MobileUiKit.dp(this, 24)));

            header.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (mExpandedAlbums.contains(album.albumKey)) {
                        mExpandedAlbums.remove(album.albumKey);
                    } else {
                        mExpandedAlbums.add(album.albumKey);
                    }
                    refreshDownloadsSection();
                }
            });
            albumBlock.addView(header);

            if (expanded) {
                View dLine = new View(this);
                dLine.setBackgroundColor(MobileUiKit.COLOR_DIVIDER);
                albumBlock.addView(dLine, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(this, 1)));

                LinearLayout epList = new LinearLayout(this);
                epList.setOrientation(LinearLayout.VERTICAL);
                epList.setPadding(MobileUiKit.dp(this, 10), MobileUiKit.dp(this, 8),
                        MobileUiKit.dp(this, 10), MobileUiKit.dp(this, 10));

                for (int eIdx = 0; eIdx < album.tasks.size(); eIdx++) {
                    final int clickedIdx = eIdx;
                    final DownloadTask task = album.tasks.get(eIdx);
                    String epLabel = MobileProfilePanel.extractShortEpisodeLabel(task.episodeTitle, task.episodeIndex);

                    LinearLayout epRow = new LinearLayout(this);
                    epRow.setOrientation(LinearLayout.HORIZONTAL);
                    epRow.setGravity(Gravity.CENTER_VERTICAL);
                    epRow.setClickable(true);
                    epRow.setPadding(MobileUiKit.dp(this, 11), MobileUiKit.dp(this, 9),
                            MobileUiKit.dp(this, 11), MobileUiKit.dp(this, 9));
                    epRow.setBackground(MobileUiKit.rippleSmooth(
                            AuraPalette.FILL,
                            MobileUiKit.dp(this, 11),
                            AuraPalette.HAIRLINE,
                            MobileUiKit.dp(this, 0.8f)
                    ));

                    LinearLayout epInfo = new LinearLayout(this);
                    epInfo.setOrientation(LinearLayout.VERTICAL);
                    TextView epTitleTv = new TextView(this);
                    epTitleTv.setText(epLabel);
                    epTitleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
                    AuraFonts.apply(epTitleTv, 13.5f, 600, false, 0f);
                    epTitleTv.setSingleLine(true);
                    epInfo.addView(epTitleTv);

                    TextView epSizeTv = new TextView(this);
                    epSizeTv.setText((task.isHls ? "HLS 离线缓存" : "本地视频") + " · "
                            + MobileDownloadManager.formatFileSize(task.downloadedBytes));
                    epSizeTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
                    AuraFonts.apply(epSizeTv, 11f, 400, false, 0f);
                    epSizeTv.setSingleLine(true);
                    epInfo.addView(epSizeTv, makeTopMarginLp(2));
                    epRow.addView(epInfo, new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    TextView pushTag = MobileUiKit.makeIconChip(
                            this, "推送播放", Color.WHITE, AuraPalette.BLUE, 0x33FFFFFF);
                    epRow.addView(pushTag);

                    epRow.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            pushDownloadedAlbumEpisode(album, clickedIdx);
                        }
                    });

                    LinearLayout.LayoutParams epLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (eIdx > 0) epLp.topMargin = MobileUiKit.dp(this, 7);
                    epList.addView(epRow, epLp);
                }
                albumBlock.addView(epList);
            }

            LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (aIdx > 0) abLp.topMargin = MobileUiKit.dp(this, 10);
            mDownloadsContainer.addView(albumBlock, abLp);
        }
    }

    // ==================== QR Scanning & Pairing ====================

    private void launchQrScanner() {
        Intent intent = new Intent(this, QrScanActivity.class);
        startActivityForResult(intent, REQ_SCAN_QR);
    }

    private void handleScannedQr(String qrText) {
        final RemoteProtocol.PairInfo info = RemoteProtocol.parsePairUrl(qrText);
        if (info == null) {
            Toast.makeText(this, "未识别到有效的 Aura 远程控制配对二维码", Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "正在配对「" + info.name + "」(" + info.host + ":" + info.port + ")…",
                Toast.LENGTH_SHORT).show();
        RemoteCastClient.pair(this, info, new RemoteCastClient.PairCallback() {
            @Override
            public void onResult(PairedDevice device, String errorMessage) {
                if (isFinishing()) return;
                if (device != null) {
                    refreshPairedDevicesSection();
                    Toast.makeText(MobileRemoteControlActivity.this,
                            "已配对「" + device.name + "」", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(MobileRemoteControlActivity.this,
                            !TextUtils.isEmpty(errorMessage) ? errorMessage : "配对失败",
                            Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    private void confirmRemoveDevice(final PairedDevice dev) {
        showActionSheet(
                "移除配对设备",
                "确定要移除已配对设备「" + dev.name + "」(" + dev.addressLabel() + ") 吗？",
                "移除",
                true,
                new Runnable() {
                    @Override
                    public void run() {
                        PairedDeviceStore.getInstance(MobileRemoteControlActivity.this).remove(dev.deviceId);
                        refreshPairedDevicesSection();
                        Toast.makeText(MobileRemoteControlActivity.this, "已移除设备", Toast.LENGTH_SHORT).show();
                    }
                }
        );
    }

    // ==================== Target Device Resolution ====================

    private void resolveTargetDevice(final DeviceTargetCallback callback) {
        final List<PairedDevice> devices = PairedDeviceStore.getInstance(this).getDevices();
        if (devices.isEmpty()) {
            showActionSheet(
                    "尚未配对设备",
                    "请先扫描电视或 Mac 个人中心里的远程控制二维码完成配对。",
                    "去扫码",
                    false,
                    new Runnable() {
                        @Override
                        public void run() {
                            launchQrScanner();
                        }
                    }
            );
            return;
        }
        if (devices.size() == 1) {
            callback.onDeviceChosen(devices.get(0));
            return;
        }
        showDevicePickerSheet(devices, callback);
    }

    private void showActionSheet(String titleText, String descText, String confirmText,
                                 boolean danger, final Runnable onConfirm) {
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 18);
        sheet.setPadding(pad, MobileUiKit.dp(this, 18), pad, MobileUiKit.dp(this, 24));

        TextView titleTv = new TextView(this);
        titleTv.setText(titleText);
        titleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(titleTv, 17f, 700, true, -0.01f);
        sheet.addView(titleTv);

        TextView descTv = new TextView(this);
        descTv.setText(descText);
        descTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        AuraFonts.apply(descTv, 13.5f, 400, false, 0f);
        sheet.addView(descTv, makeTopMarginLp(8));

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = makeTopMarginLp(18);

        final Dialog[] dlgRef = new Dialog[1];

        TextView cancelBtn = MobileUiKit.makePillButton(this, "取消", false);
        cancelBtn.setGravity(Gravity.CENTER);
        cancelBtn.setPadding(0, MobileUiKit.dp(this, 11), 0, MobileUiKit.dp(this, 11));
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
            }
        });
        btnRow.addView(cancelBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView okBtn = MobileUiKit.makePillButton(this, confirmText, true);
        okBtn.setGravity(Gravity.CENTER);
        okBtn.setPadding(0, MobileUiKit.dp(this, 11), 0, MobileUiKit.dp(this, 11));
        if (danger) {
            okBtn.setBackground(MobileUiKit.rippleSmooth(
                    AuraPalette.RED, MobileUiKit.dp(this, 20),
                    AuraPalette.RED_STROKE, MobileUiKit.dp(this, 1)));
        }
        okBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                if (onConfirm != null) onConfirm.run();
            }
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        okLp.leftMargin = MobileUiKit.dp(this, 10);
        btnRow.addView(okBtn, okLp);

        sheet.addView(btnRow, brLp);
        dlgRef[0] = MobileUiKit.createBottomSheetDialog(this, sheet, 0.45f);
        dlgRef[0].show();
    }

    private void showDevicePickerSheet(List<PairedDevice> devices, final DeviceTargetCallback callback) {
        showDevicePickerSheet(devices, "选择目标播放设备", "推送 ›", callback);
    }

    private void showDevicePickerSheet(List<PairedDevice> devices, String headerTitle,
                                       String actionLabel, final DeviceTargetCallback callback) {
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 16);
        sheet.setPadding(pad, MobileUiKit.dp(this, 16), pad, MobileUiKit.dp(this, 22));

        TextView title = new TextView(this);
        title.setText(headerTitle);
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(title, 17f, 700, true, -0.01f);
        sheet.addView(title);

        TextView sub = new TextView(this);
        sub.setText("当前已配对 " + devices.size() + " 台设备，请选择推送目标");
        sub.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        AuraFonts.apply(sub, 12f, 400, false, 0f);
        sheet.addView(sub, makeTopMarginLp(3));

        final Dialog dialog = MobileUiKit.createBottomSheetDialog(this, sheet, 0.72f);

        ScrollView scroll = new ScrollView(this);
        LinearLayout listCol = new LinearLayout(this);
        listCol.setOrientation(LinearLayout.VERTICAL);

        for (int i = 0; i < devices.size(); i++) {
            final PairedDevice dev = devices.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClickable(true);
            row.setPadding(MobileUiKit.dp(this, 13), MobileUiKit.dp(this, 12),
                    MobileUiKit.dp(this, 13), MobileUiKit.dp(this, 12));
            row.setBackground(MobileUiKit.rippleSmooth(
                    AuraPalette.FILL,
                    MobileUiKit.dp(this, 13),
                    i == 0 ? AuraPalette.LIVE_CYAN_STROKE : AuraPalette.HAIRLINE,
                    MobileUiKit.dp(this, 1)
            ));

            boolean isMac = RemoteProtocol.PLATFORM_MACOS.equals(dev.platform);
            row.addView(MobileUiKit.makeTag(this, isMac ? "Mac" : "TV",
                    isMac ? MobileUiKit.COLOR_ACCENT_BRIGHT : MobileUiKit.COLOR_LIVE_CYAN));

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cLp.leftMargin = MobileUiKit.dp(this, 10);

            TextView nTv = new TextView(this);
            nTv.setText(dev.name);
            nTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
            AuraFonts.apply(nTv, 14.5f, 600, false, 0f);
            col.addView(nTv);

            TextView aTv = new TextView(this);
            aTv.setText(dev.addressLabel() + " · " + dev.platformLabel());
            aTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
            AuraFonts.apply(aTv, 11.5f, 400, false, 0f);
            col.addView(aTv, makeTopMarginLp(2));
            row.addView(col, cLp);

            TextView arrow = new TextView(this);
            arrow.setText(actionLabel);
            arrow.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
            AuraFonts.apply(arrow, 13f, 600, false, 0f);
            row.addView(arrow);

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    callback.onDeviceChosen(dev);
                }
            });

            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = MobileUiKit.dp(this, i == 0 ? 4 : 9);
            listCol.addView(row, rLp);
        }

        scroll.addView(listCol);
        sheet.addView(scroll, makeTopMarginLp(10));

        dialog.show();
    }

    // ==================== Push Downloaded Episodes ====================

    private void pushDownloadedAlbumEpisode(final DownloadAlbumGroup album, final int clickedIdx) {
        if (album == null || album.tasks.isEmpty()) return;
        resolveTargetDevice(new DeviceTargetCallback() {
            @Override
            public void onDeviceChosen(PairedDevice device) {
                RemoteMediaShareServer share = RemoteMediaShareServer.getInstance(MobileRemoteControlActivity.this);
                List<CastItem> items = new ArrayList<>();
                int startIndex = 0;
                for (int i = 0; i < album.tasks.size(); i++) {
                    DownloadTask t = album.tasks.get(i);
                    if (!t.isLocalFileReady()) continue;
                    String shareUrl = share.registerLocalFile(new File(t.localPath));
                    if (TextUtils.isEmpty(shareUrl)) continue;
                    if (i == clickedIdx) startIndex = items.size();
                    String epShort = MobileProfilePanel.extractShortEpisodeLabel(t.episodeTitle, t.episodeIndex);
                    String fullTitle = TextUtils.isEmpty(album.title)
                            ? epShort : (album.title + " · " + epShort);
                    items.add(new CastItem(shareUrl, fullTitle, RemoteProtocol.MEDIA_VIDEO, 0));
                }
                if (items.isEmpty()) {
                    Toast.makeText(MobileRemoteControlActivity.this, "本地缓存文件不可用", Toast.LENGTH_SHORT).show();
                    return;
                }
                sendCast(device, items, startIndex);
            }
        });
    }

    // ==================== Pick & Push Gallery / Local Storage Media ====================

    private void openMediaPicker(int requestCode, String primaryMime, String[] extraMimes, String chooserTitle) {
        if (PairedDeviceStore.getInstance(this).count() == 0) {
            resolveTargetDevice(new DeviceTargetCallback() {
                @Override
                public void onDeviceChosen(PairedDevice device) {
                }
            });
            return;
        }
        boolean useOpenDoc = (requestCode == REQ_PICK_STORAGE_MEDIA || requestCode == REQ_PICK_LOCAL_AUDIO);
        Intent intent = new Intent(useOpenDoc ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(primaryMime);
        if (extraMimes != null && extraMimes.length > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            intent.putExtra(Intent.EXTRA_MIME_TYPES, extraMimes);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2) {
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(Intent.createChooser(intent, chooserTitle), requestCode);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开系统文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;

        if (requestCode == REQ_SCAN_QR) {
            String qr = data.getStringExtra(QrScanActivity.EXTRA_QR_TEXT);
            if (!TextUtils.isEmpty(qr)) {
                handleScannedQr(qr);
            }
            return;
        }

        if (requestCode == REQ_PICK_GALLERY_VIDEO
                || requestCode == REQ_PICK_GALLERY_PHOTO
                || requestCode == REQ_PICK_LOCAL_AUDIO
                || requestCode == REQ_PICK_STORAGE_MEDIA) {
            final List<Uri> uris = extractSelectedUris(data);
            if (uris.isEmpty()) return;
            final String defaultType;
            if (requestCode == REQ_PICK_GALLERY_PHOTO) defaultType = RemoteProtocol.MEDIA_IMAGE;
            else if (requestCode == REQ_PICK_LOCAL_AUDIO) defaultType = RemoteProtocol.MEDIA_AUDIO;
            else if (requestCode == REQ_PICK_GALLERY_VIDEO) defaultType = RemoteProtocol.MEDIA_VIDEO;
            else defaultType = null;

            resolveTargetDevice(new DeviceTargetCallback() {
                @Override
                public void onDeviceChosen(PairedDevice device) {
                    pushSelectedUris(device, uris, defaultType);
                }
            });
            return;
        }

        if (requestCode == REQ_PICK_APK) {
            List<Uri> uris = extractSelectedUris(data);
            if (uris.isEmpty()) return;
            final Uri apkUri = uris.get(0);
            handleSelectedApkUri(apkUri);
        }
    }

    // ==================== Pick & Push APK to Android TV ====================

    private List<PairedDevice> getPairedTvDevices() {
        List<PairedDevice> all = PairedDeviceStore.getInstance(this).getDevices();
        List<PairedDevice> tvs = new ArrayList<>();
        for (PairedDevice d : all) {
            if (d != null && !RemoteProtocol.PLATFORM_MACOS.equals(d.platform)) {
                tvs.add(d);
            }
        }
        return tvs;
    }

    private void resolveTargetTvDevice(final DeviceTargetCallback callback) {
        List<PairedDevice> all = PairedDeviceStore.getInstance(this).getDevices();
        if (all.isEmpty()) {
            showActionSheet(
                    "尚未配对设备",
                    "请先扫描电视端「个人中心 → 远程控制」里的二维码完成配对。",
                    "去扫码",
                    false,
                    new Runnable() {
                        @Override
                        public void run() {
                            launchQrScanner();
                        }
                    }
            );
            return;
        }
        List<PairedDevice> tvs = getPairedTvDevices();
        if (tvs.isEmpty()) {
            showActionSheet(
                    "尚未配对电视设备",
                    "推送安装 APK 仅支持 Android TV 端，当前已配对设备中没有电视，请先扫描电视上的远程控制二维码。",
                    "去扫码",
                    false,
                    new Runnable() {
                        @Override
                        public void run() {
                            launchQrScanner();
                        }
                    }
            );
            return;
        }
        if (tvs.size() == 1) {
            callback.onDeviceChosen(tvs.get(0));
            return;
        }
        showDevicePickerSheet(tvs, "选择目标电视设备", "安装 ›", callback);
    }

    private void openApkPicker() {
        if (getPairedTvDevices().isEmpty()) {
            resolveTargetTvDevice(new DeviceTargetCallback() {
                @Override
                public void onDeviceChosen(PairedDevice device) {
                }
            });
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        // Use */* so OEM file pickers never grey out .apk files from Downloads / WeChat / browser.
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(Intent.createChooser(intent, "选择要安装到电视的 APK 文件"), REQ_PICK_APK);
        } catch (Exception e) {
            try {
                Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                fallback.addCategory(Intent.CATEGORY_OPENABLE);
                fallback.setType("*/*");
                fallback.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivityForResult(Intent.createChooser(fallback, "选择要安装到电视的 APK 文件"), REQ_PICK_APK);
            } catch (Exception ignored) {
                Toast.makeText(this, "无法打开系统文件选择器", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void handleSelectedApkUri(final Uri apkUri) {
        if (apkUri == null) return;
        ContentResolver cr = getContentResolver();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            try {
                cr.takePersistableUriPermission(apkUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
        }
        final String rawName = queryDisplayName(apkUri);
        String mime = cr.getType(apkUri);
        boolean isApkName = !TextUtils.isEmpty(rawName)
                && rawName.toLowerCase(Locale.US).endsWith(".apk");
        boolean isApkMime = "application/vnd.android.package-archive".equalsIgnoreCase(mime);
        if (!isApkName && !isApkMime) {
            Toast.makeText(this, "请选择 .apk 格式的安装包文件", Toast.LENGTH_LONG).show();
            return;
        }
        final String filename = !TextUtils.isEmpty(rawName) ? rawName : "package.apk";
        final long fileSize = queryFileSize(apkUri);

        resolveTargetTvDevice(new DeviceTargetCallback() {
            @Override
            public void onDeviceChosen(PairedDevice device) {
                pushApkToTv(device, apkUri, filename, fileSize);
            }
        });
    }

    private void pushApkToTv(final PairedDevice device, final Uri apkUri,
                             final String filename, final long fileSize) {
        RemoteMediaShareServer share = RemoteMediaShareServer.getInstance(this);
        String shareUrl = share.registerContentUri(
                apkUri, filename, "application/vnd.android.package-archive");
        if (TextUtils.isEmpty(shareUrl)) {
            Toast.makeText(this, "无法共享所选 APK 文件", Toast.LENGTH_SHORT).show();
            return;
        }
        MobileDownloadNotifier.requestPermissionIfNeeded(this);
        showApkInstallProgressSheet(device, shareUrl, filename, fileSize);
    }

    private void showApkInstallProgressSheet(final PairedDevice device,
                                             final String shareUrl,
                                             final String filename,
                                             final long fileSize) {
        stopApkStatusPolling();
        if (mApkProgressDialog != null && mApkProgressDialog.isShowing()) {
            mApkProgressDialog.dismiss();
        }

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 18);
        sheet.setPadding(pad, MobileUiKit.dp(this, 16), pad, MobileUiKit.dp(this, 24));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(this);
        titleTv.setText("推送安装 APK · " + device.name);
        titleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(titleTv, 16.5f, 700, true, -0.01f);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleRow.addView(titleTv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView selfTag = MobileUiKit.makeTag(this, "更新 Aura", MobileUiKit.COLOR_LIVE_CYAN);
        selfTag.setVisibility(View.GONE);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.leftMargin = MobileUiKit.dp(this, 8);
        titleRow.addView(selfTag, stLp);
        sheet.addView(titleRow);

        final TextView fileTv = new TextView(this);
        String sizePart = fileSize > 0L ? (" · " + TvApkInstaller.formatSize(fileSize)) : "";
        fileTv.setText(filename + sizePart);
        fileTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        fileTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        fileTv.setSingleLine(true);
        fileTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        sheet.addView(fileTv, makeTopMarginLp(6));

        final ProgressBar progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setIndeterminate(true);
        progressBar.setProgressDrawable(buildApkProgressDrawable());
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(this, 7));
        pbLp.topMargin = MobileUiKit.dp(this, 14);
        sheet.addView(progressBar, pbLp);

        final TextView statusTv = new TextView(this);
        statusTv.setText("正在连接电视并准备传输…");
        statusTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        sheet.addView(statusTv, makeTopMarginLp(10));

        final TextView warningTv = new TextView(this);
        warningTv.setTextColor(MobileUiKit.COLOR_WARNING);
        warningTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        warningTv.setVisibility(View.GONE);
        sheet.addView(warningTv, makeTopMarginLp(6));

        final TextView closeBtn = MobileUiKit.makePillButton(this, "关闭", false);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setPadding(0, MobileUiKit.dp(this, 11), 0, MobileUiKit.dp(this, 11));
        LinearLayout.LayoutParams cbLp = makeTopMarginLp(18);
        sheet.addView(closeBtn, cbLp);

        final Dialog dialog = MobileUiKit.createBottomSheetDialog(this, sheet, 0.55f);
        mApkProgressDialog = dialog;
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                stopApkStatusPolling();
            }
        });
        dialog.show();

        final boolean keepAliveWasRunning = RemoteShareKeepAliveService.isRunning();
        RemoteCastClient.installApk(this, device, shareUrl, filename, fileSize,
                new RemoteCastClient.InstallCallback() {
                    @Override
                    public void onResult(boolean ok, final String taskId, String message) {
                        if (isFinishing() || !dialog.isShowing()) return;
                        refreshKeepAliveBanner();
                        refreshPairedDevicesSection();
                        if (!ok) {
                            progressBar.setIndeterminate(false);
                            progressBar.setProgress(0);
                            statusTv.setText(!TextUtils.isEmpty(message) ? message : "推送安装包失败");
                            statusTv.setTextColor(MobileUiKit.COLOR_DANGER);
                            return;
                        }
                        statusTv.setText(!TextUtils.isEmpty(message) ? message : "已发送至电视，正在传输…");
                        if (!TextUtils.isEmpty(taskId)) {
                            scheduleApkStatusPoll(device, taskId, dialog, selfTag, fileTv,
                                    progressBar, statusTv, warningTv, closeBtn,
                                    !keepAliveWasRunning, 0, 400L);
                        }
                    }
                });
    }

    private void scheduleApkStatusPoll(final PairedDevice device,
                                       final String taskId,
                                       final Dialog dialog,
                                       final TextView selfTag,
                                       final TextView fileTv,
                                       final ProgressBar progressBar,
                                       final TextView statusTv,
                                       final TextView warningTv,
                                       final TextView closeBtn,
                                       final boolean stopKeepAliveOnFinish,
                                       final int consecutiveFailures,
                                       long delayMs) {
        stopApkStatusPolling();
        mApkPollRunnable = new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || !dialog.isShowing()) return;
                RemoteCastClient.queryInstallStatus(MobileRemoteControlActivity.this, device, taskId,
                        new RemoteCastClient.InstallStatusCallback() {
                            @Override
                            public void onResult(boolean ok, JSONObject s, String errorMessage) {
                                if (isFinishing() || !dialog.isShowing()) return;
                                if (!ok || s == null) {
                                    int nextFailures = consecutiveFailures + 1;
                                    if (nextFailures >= 4) {
                                        if (stopKeepAliveOnFinish) {
                                            RemoteShareKeepAliveService.stop(MobileRemoteControlActivity.this);
                                        }
                                        statusTv.setText("与电视的连接已断开，请在电视屏幕上查看安装状态");
                                        statusTv.setTextColor(MobileUiKit.COLOR_WARNING);
                                        stopApkStatusPolling();
                                        return;
                                    }
                                    scheduleApkStatusPoll(device, taskId, dialog, selfTag, fileTv,
                                            progressBar, statusTv, warningTv, closeBtn,
                                            stopKeepAliveOnFinish, nextFailures, 1200L);
                                    return;
                                }
                                String state = s.optString("state", "");
                                int progress = s.optInt("progress", 0);
                                long total = s.optLong("totalBytes", -1L);
                                String appName = s.optString("appName", "");
                                String verName = s.optString("versionName", "");
                                String curVerName = s.optString("currentVersionName", "");
                                boolean isSelf = s.optBoolean("isSelfUpdate", false);
                                String msg = s.optString("message", "");
                                String warn = s.optString("warning", "");

                                if (isSelf) {
                                    selfTag.setVisibility(View.VISIBLE);
                                }
                                if (!TextUtils.isEmpty(appName)) {
                                    StringBuilder info = new StringBuilder(appName);
                                    if (!TextUtils.isEmpty(curVerName) && !TextUtils.isEmpty(verName)) {
                                        info.append(" · v").append(curVerName).append(" → v").append(verName);
                                    } else if (!TextUtils.isEmpty(verName)) {
                                        info.append(" · v").append(verName);
                                    }
                                    if (total > 0L) {
                                        info.append(" · ").append(TvApkInstaller.formatSize(total));
                                    }
                                    fileTv.setText(info.toString());
                                }
                                if (!TextUtils.isEmpty(warn)) {
                                    warningTv.setText("⚠ " + warn);
                                    warningTv.setVisibility(View.VISIBLE);
                                }

                                if (TvApkInstaller.STATE_DOWNLOADING.equals(state)) {
                                    if (total > 0L) {
                                        progressBar.setIndeterminate(false);
                                        progressBar.setProgress(progress);
                                    } else {
                                        progressBar.setIndeterminate(true);
                                    }
                                    statusTv.setText(!TextUtils.isEmpty(msg) ? msg : ("传输中 " + progress + "%"));
                                    statusTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
                                    scheduleApkStatusPoll(device, taskId, dialog, selfTag, fileTv,
                                            progressBar, statusTv, warningTv, closeBtn,
                                            stopKeepAliveOnFinish, 0, 500L);
                                } else if (TvApkInstaller.STATE_VERIFYING.equals(state)) {
                                    progressBar.setIndeterminate(true);
                                    statusTv.setText(!TextUtils.isEmpty(msg) ? msg : "电视端正在校验安装包…");
                                    statusTv.setTextColor(MobileUiKit.COLOR_LIVE_CYAN);
                                    scheduleApkStatusPoll(device, taskId, dialog, selfTag, fileTv,
                                            progressBar, statusTv, warningTv, closeBtn,
                                            stopKeepAliveOnFinish, 0, 500L);
                                } else if (TvApkInstaller.STATE_NEED_PERMISSION.equals(state)) {
                                    if (stopKeepAliveOnFinish) {
                                        RemoteShareKeepAliveService.stop(MobileRemoteControlActivity.this);
                                    }
                                    progressBar.setIndeterminate(false);
                                    progressBar.setProgress(100);
                                    statusTv.setText("传输完成 · 请在电视上开启「允许安装未知应用」权限，开启后将自动弹出安装界面");
                                    statusTv.setTextColor(MobileUiKit.COLOR_WARNING);
                                    scheduleApkStatusPoll(device, taskId, dialog, selfTag, fileTv,
                                            progressBar, statusTv, warningTv, closeBtn,
                                            false, 0, 1200L);
                                } else if (TvApkInstaller.STATE_INSTALLING.equals(state)) {
                                    if (stopKeepAliveOnFinish) {
                                        RemoteShareKeepAliveService.stop(MobileRemoteControlActivity.this);
                                    }
                                    progressBar.setIndeterminate(false);
                                    progressBar.setProgress(100);
                                    String doneMsg = isSelf
                                            ? "传输完成 · 已在电视唤起 Aura 更新安装，确认更新时电视端 Aura 将短暂重启"
                                            : "传输完成 · 已在电视唤起系统安装器，请在电视上确认安装";
                                    statusTv.setText(doneMsg);
                                    statusTv.setTextColor(MobileUiKit.COLOR_SUCCESS);
                                    closeBtn.setText("完成");
                                    stopApkStatusPolling();
                                } else if (TvApkInstaller.STATE_FAILED.equals(state)
                                        || TvApkInstaller.STATE_CANCELLED.equals(state)) {
                                    if (stopKeepAliveOnFinish) {
                                        RemoteShareKeepAliveService.stop(MobileRemoteControlActivity.this);
                                    }
                                    progressBar.setIndeterminate(false);
                                    statusTv.setText(!TextUtils.isEmpty(msg) ? msg : "安装任务已结束");
                                    statusTv.setTextColor(TvApkInstaller.STATE_FAILED.equals(state)
                                            ? MobileUiKit.COLOR_DANGER : MobileUiKit.COLOR_TEXT_MUTED);
                                    stopApkStatusPolling();
                                } else {
                                    stopApkStatusPolling();
                                }
                            }
                        });
            }
        };
        mMainHandler.postDelayed(mApkPollRunnable, delayMs);
    }

    private void stopApkStatusPolling() {
        if (mApkPollRunnable != null) {
            mMainHandler.removeCallbacks(mApkPollRunnable);
            mApkPollRunnable = null;
        }
    }

    private Drawable buildApkProgressDrawable() {
        return MobileUiKit.makeProgressBarDrawable(this, AuraPalette.BLUE);
    }

    private long queryFileSize(Uri uri) {
        try (Cursor c = getContentResolver().query(
                uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx);
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

    private void pushSelectedUris(PairedDevice device, List<Uri> uris, String forcedType) {
        RemoteMediaShareServer share = RemoteMediaShareServer.getInstance(this);
        ContentResolver cr = getContentResolver();
        List<CastItem> items = new ArrayList<>();
        for (Uri uri : uris) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                try {
                    cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {
                }
            }
            String name = queryDisplayName(uri);
            String mime = cr.getType(uri);
            String mediaType = detectMediaType(forcedType, mime, name);
            String shareUrl = share.registerContentUri(uri, name, mime);
            if (TextUtils.isEmpty(shareUrl)) continue;
            int rotation = RemoteProtocol.MEDIA_IMAGE.equals(mediaType) ? queryImageRotation(uri) : 0;
            String title = !TextUtils.isEmpty(name) ? name : "本地媒体";
            items.add(new CastItem(shareUrl, title, mediaType, rotation));
        }
        if (items.isEmpty()) {
            Toast.makeText(this, "无法读取所选媒体文件", Toast.LENGTH_SHORT).show();
            return;
        }
        sendCast(device, items, 0);
    }

    private void sendCast(final PairedDevice device, List<CastItem> items, int startIndex) {
        MobileDownloadNotifier.requestPermissionIfNeeded(this);
        Toast.makeText(this, "正在推送至「" + device.name + "」…", Toast.LENGTH_SHORT).show();
        RemoteCastClient.cast(this, device, items, startIndex, new RemoteCastClient.CastCallback() {
            @Override
            public void onResult(boolean ok, String message) {
                if (isFinishing()) return;
                refreshKeepAliveBanner();
                refreshPairedDevicesSection();
                Toast.makeText(MobileRemoteControlActivity.this,
                        !TextUtils.isEmpty(message) ? message : (ok ? "推送成功" : "推送失败"),
                        ok ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
            }
        });
    }

    private static List<Uri> extractSelectedUris(Intent data) {
        List<Uri> out = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null && clip.getItemCount() > 0) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) out.add(u);
            }
        } else if (data.getData() != null) {
            out.add(data.getData());
        }
        return out;
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return last != null ? last : "";
    }

    private int queryImageRotation(Uri uri) {
        try (Cursor c = getContentResolver().query(
                uri, new String[]{MediaStore.Images.ImageColumns.ORIENTATION}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(MediaStore.Images.ImageColumns.ORIENTATION);
                if (idx >= 0 && !c.isNull(idx)) {
                    int deg = c.getInt(idx);
                    if (deg != 0) return deg;
                }
            }
        } catch (Exception ignored) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in != null) {
                    ExifInterface exif = new ExifInterface(in);
                    int o = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                    if (o == ExifInterface.ORIENTATION_ROTATE_90) return 90;
                    if (o == ExifInterface.ORIENTATION_ROTATE_180) return 180;
                    if (o == ExifInterface.ORIENTATION_ROTATE_270) return 270;
                }
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    private static String detectMediaType(String forcedType, String mime, String name) {
        if (!TextUtils.isEmpty(forcedType)) return forcedType;
        if (!TextUtils.isEmpty(mime)) {
            String lower = mime.toLowerCase(Locale.US);
            if (lower.startsWith("image/")) return RemoteProtocol.MEDIA_IMAGE;
            if (lower.startsWith("audio/")) return RemoteProtocol.MEDIA_AUDIO;
            if (lower.startsWith("video/")) return RemoteProtocol.MEDIA_VIDEO;
        }
        return RemoteProtocol.guessMediaType(name);
    }

    // ==================== Layout Helpers ====================

    private TextView makeSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(tv, 15.5f, 700, true, -0.01f);
        return tv;
    }

    private LinearLayout.LayoutParams makeTopMarginLp(int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = MobileUiKit.dp(this, dp);
        return lp;
    }

    private LinearLayout.LayoutParams makeGridCellLp(boolean secondCol) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (secondCol) {
            lp.leftMargin = MobileUiKit.dp(this, 9);
        }
        return lp;
    }
}
