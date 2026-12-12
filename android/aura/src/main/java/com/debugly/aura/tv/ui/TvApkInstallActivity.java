package com.debugly.aura.tv.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.debugly.aura.remote.TvApkInstaller;
import com.debugly.aura.remote.TvApkInstaller.InstallSnapshot;

/**
 * TV-friendly overlay Activity shown while receiving, verifying, and installing
 * a remotely pushed APK (including self-updates of Aura itself).
 */
public final class TvApkInstallActivity extends Activity implements TvApkInstaller.Listener {

    private TextView mStateBadge;
    private TextView mSelfUpdateBadge;
    private ImageView mAppIconView;
    private TextView mAppIconPlaceholder;
    private TextView mAppNameTv;
    private TextView mPkgMetaTv;
    private TextView mSourceTv;
    private TextView mWarningTv;
    private ProgressBar mProgressBar;
    private TextView mStatusTv;
    private TextView mSpeedTv;
    private LinearLayout mButtonRow;

    private String mLoadedIconPath = "";
    private String mLastButtonState = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN
        );
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        buildUI();
        render(TvApkInstaller.getInstance(this).getSnapshot());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        render(TvApkInstaller.getInstance(this).getSnapshot());
    }

    @Override
    protected void onStart() {
        super.onStart();
        TvApkInstaller.getInstance(this).addListener(this);
        render(TvApkInstaller.getInstance(this).getSnapshot());
    }

    @Override
    protected void onResume() {
        super.onResume();
        TvApkInstaller installer = TvApkInstaller.getInstance(this);
        InstallSnapshot snap = installer.getSnapshot();
        render(snap);
        if (TvApkInstaller.STATE_NEED_PERMISSION.equals(snap.state)
                && TvApkInstaller.canRequestPackageInstalls(this)) {
            String err = installer.triggerInstallForCurrentApk(this);
            if (!TextUtils.isEmpty(err)) {
                Toast.makeText(this, err, Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onStop() {
        TvApkInstaller.getInstance(this).removeListener(this);
        super.onStop();
    }

    @Override
    public void onInstallStateChanged(InstallSnapshot snapshot) {
        if (isFinishing()) return;
        render(snapshot);
    }

    private void buildUI() {
        FrameLayout backdrop = new FrameLayout(this);
        backdrop.setBackgroundColor(Color.parseColor("#CC090B10"));
        backdrop.setClipChildren(false);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setBackground(TvUiKit.roundedRect(
                Color.parseColor("#181C26"),
                TvUiKit.dp(this, 16),
                Color.parseColor("#354057"),
                TvUiKit.dp(this, 1.5f)
        ));
        int padH = TvUiKit.dp(this, 28);
        int padV = TvUiKit.dp(this, 24);
        box.setPadding(padH, padV, padH, padV);

        // Header Row
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(this);
        titleTv.setText("远程安装 APK");
        titleTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        headerRow.addView(titleTv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mSelfUpdateBadge = TvUiKit.makeBadge(this, "更新 Aura 自身", TvUiKit.COLOR_LIVE_CYAN);
        mSelfUpdateBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams suLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        suLp.rightMargin = TvUiKit.dp(this, 8);
        headerRow.addView(mSelfUpdateBadge, suLp);

        mStateBadge = TvUiKit.makeBadge(this, "准备中", TvUiKit.COLOR_ACCENT_BRIGHT);
        headerRow.addView(mStateBadge);
        box.addView(headerRow);

        // App Info Card
        LinearLayout infoCard = new LinearLayout(this);
        infoCard.setOrientation(LinearLayout.HORIZONTAL);
        infoCard.setGravity(Gravity.CENTER_VERTICAL);
        infoCard.setBackground(TvUiKit.roundedRect(
                Color.parseColor("#121620"),
                TvUiKit.dp(this, 12),
                Color.parseColor("#2A3346"),
                TvUiKit.dp(this, 1)
        ));
        int cardPad = TvUiKit.dp(this, 16);
        infoCard.setPadding(cardPad, cardPad, cardPad, cardPad);
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        icLp.topMargin = TvUiKit.dp(this, 18);

        FrameLayout iconContainer = new FrameLayout(this);
        iconContainer.setBackground(TvUiKit.roundedRect(
                Color.parseColor("#1E2534"),
                TvUiKit.dp(this, 12),
                Color.parseColor("#323D54"),
                TvUiKit.dp(this, 1)
        ));
        int iconSize = TvUiKit.dp(this, 56);
        mAppIconPlaceholder = new TextView(this);
        mAppIconPlaceholder.setText("APK");
        mAppIconPlaceholder.setTextColor(TvUiKit.COLOR_ACCENT_BRIGHT);
        mAppIconPlaceholder.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        mAppIconPlaceholder.setTypeface(Typeface.DEFAULT_BOLD);
        mAppIconPlaceholder.setGravity(Gravity.CENTER);
        iconContainer.addView(mAppIconPlaceholder, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mAppIconView = new ImageView(this);
        mAppIconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int iconInset = TvUiKit.dp(this, 6);
        mAppIconView.setPadding(iconInset, iconInset, iconInset, iconInset);
        mAppIconView.setVisibility(View.GONE);
        iconContainer.addView(mAppIconView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        infoCard.addView(iconContainer, new LinearLayout.LayoutParams(iconSize, iconSize));

        LinearLayout metaCol = new LinearLayout(this);
        metaCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mcLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mcLp.leftMargin = TvUiKit.dp(this, 16);

        mAppNameTv = new TextView(this);
        mAppNameTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        mAppNameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        mAppNameTv.setTypeface(Typeface.DEFAULT_BOLD);
        mAppNameTv.setSingleLine(true);
        mAppNameTv.setEllipsize(TextUtils.TruncateAt.END);
        metaCol.addView(mAppNameTv);

        mPkgMetaTv = new TextView(this);
        mPkgMetaTv.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        mPkgMetaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mPkgMetaTv.setSingleLine(true);
        mPkgMetaTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams pmLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pmLp.topMargin = TvUiKit.dp(this, 4);
        metaCol.addView(mPkgMetaTv, pmLp);

        mSourceTv = new TextView(this);
        mSourceTv.setTextColor(TvUiKit.COLOR_TEXT_MUTED);
        mSourceTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mSourceTv.setSingleLine(true);
        LinearLayout.LayoutParams srcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srcLp.topMargin = TvUiKit.dp(this, 4);
        metaCol.addView(mSourceTv, srcLp);

        infoCard.addView(metaCol, mcLp);
        box.addView(infoCard, icLp);

        // Optional Warning Banner (e.g. signature mismatch / downgrade)
        mWarningTv = new TextView(this);
        mWarningTv.setTextColor(TvUiKit.COLOR_WARNING);
        mWarningTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mWarningTv.setPadding(TvUiKit.dp(this, 12), TvUiKit.dp(this, 9),
                TvUiKit.dp(this, 12), TvUiKit.dp(this, 9));
        mWarningTv.setBackground(TvUiKit.roundedRect(
                Color.parseColor("#24FF9F0A"),
                TvUiKit.dp(this, 8),
                Color.parseColor("#66FF9F0A"),
                TvUiKit.dp(this, 1)
        ));
        mWarningTv.setVisibility(View.GONE);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wLp.topMargin = TvUiKit.dp(this, 12);
        box.addView(mWarningTv, wLp);

        // Progress Bar
        mProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        mProgressBar.setMax(100);
        mProgressBar.setProgressDrawable(buildProgressDrawable());
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(this, 8));
        pbLp.topMargin = TvUiKit.dp(this, 18);
        box.addView(mProgressBar, pbLp);

        // Status + Speed Row
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srLp.topMargin = TvUiKit.dp(this, 10);

        mStatusTv = new TextView(this);
        mStatusTv.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        mStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        statusRow.addView(mStatusTv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mSpeedTv = new TextView(this);
        mSpeedTv.setTextColor(TvUiKit.COLOR_LIVE_CYAN);
        mSpeedTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mSpeedTv.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.leftMargin = TvUiKit.dp(this, 12);
        statusRow.addView(mSpeedTv, spLp);
        box.addView(statusRow, srLp);

        // Buttons Row
        mButtonRow = new LinearLayout(this);
        mButtonRow.setOrientation(LinearLayout.HORIZONTAL);
        mButtonRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        mButtonRow.setClipChildren(false);
        mButtonRow.setClipToPadding(false);
        mButtonRow.setPadding(TvUiKit.dp(this, 4), TvUiKit.dp(this, 6),
                TvUiKit.dp(this, 4), TvUiKit.dp(this, 6));
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = TvUiKit.dp(this, 18);
        box.addView(mButtonRow, brLp);

        int maxW = Math.min(TvUiKit.dp(this, 660),
                getResources().getDisplayMetrics().widthPixels - TvUiKit.dp(this, 48));
        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(
                maxW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        backdrop.addView(box, boxLp);

        setContentView(backdrop);
    }

    private Drawable buildProgressDrawable() {
        float r = TvUiKit.dp(this, 4);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#252D3D"));
        bg.setCornerRadius(r);

        GradientDrawable fill = new GradientDrawable();
        fill.setColor(TvUiKit.COLOR_ACCENT);
        fill.setCornerRadius(r);
        ClipDrawable clip = new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL);
        LayerDrawable layer = new LayerDrawable(new Drawable[]{bg, clip});
        layer.setId(0, android.R.id.background);
        layer.setId(1, android.R.id.progress);
        return layer;
    }

    private void render(InstallSnapshot snap) {
        if (snap == null) return;

        // Badges
        mSelfUpdateBadge.setVisibility(snap.isSelfUpdate ? View.VISIBLE : View.GONE);
        String badgeText;
        int badgeColor;
        if (TvApkInstaller.STATE_DOWNLOADING.equals(snap.state)) {
            badgeText = "接收中";
            badgeColor = TvUiKit.COLOR_ACCENT_BRIGHT;
        } else if (TvApkInstaller.STATE_VERIFYING.equals(snap.state)) {
            badgeText = "校验中";
            badgeColor = TvUiKit.COLOR_LIVE_CYAN;
        } else if (TvApkInstaller.STATE_NEED_PERMISSION.equals(snap.state)) {
            badgeText = "需要授权";
            badgeColor = TvUiKit.COLOR_WARNING;
        } else if (TvApkInstaller.STATE_INSTALLING.equals(snap.state)) {
            badgeText = "等待安装";
            badgeColor = TvUiKit.COLOR_SUCCESS;
        } else if (TvApkInstaller.STATE_FAILED.equals(snap.state)) {
            badgeText = "失败";
            badgeColor = TvUiKit.COLOR_DANGER;
        } else if (TvApkInstaller.STATE_CANCELLED.equals(snap.state)) {
            badgeText = "已取消";
            badgeColor = TvUiKit.COLOR_TEXT_MUTED;
        } else {
            badgeText = "就绪";
            badgeColor = TvUiKit.COLOR_TEXT_SECONDARY;
        }
        updateBadge(mStateBadge, badgeText, badgeColor);

        // App icon
        if (!TextUtils.isEmpty(snap.apkFilePath) && !snap.apkFilePath.equals(mLoadedIconPath)) {
            Drawable icon = TvApkInstaller.loadApkIcon(this, snap.apkFilePath);
            mLoadedIconPath = snap.apkFilePath;
            if (icon != null) {
                mAppIconView.setImageDrawable(icon);
                mAppIconView.setVisibility(View.VISIBLE);
                mAppIconPlaceholder.setVisibility(View.GONE);
            } else {
                mAppIconView.setVisibility(View.GONE);
                mAppIconPlaceholder.setVisibility(View.VISIBLE);
            }
        } else if (TextUtils.isEmpty(snap.apkFilePath)) {
            mLoadedIconPath = "";
            mAppIconView.setVisibility(View.GONE);
            mAppIconPlaceholder.setVisibility(View.VISIBLE);
        }

        // App title & metadata
        String displayTitle = !TextUtils.isEmpty(snap.appName) ? snap.appName
                : (!TextUtils.isEmpty(snap.filename) ? snap.filename : "安装包");
        mAppNameTv.setText(displayTitle);

        if (!TextUtils.isEmpty(snap.packageName)) {
            StringBuilder meta = new StringBuilder();
            meta.append(snap.packageName);
            if (snap.isInstalled && !TextUtils.isEmpty(snap.currentVersionName)) {
                meta.append(" · 当前 v").append(snap.currentVersionName)
                        .append(" → v").append(!TextUtils.isEmpty(snap.versionName) ? snap.versionName : "?");
            } else if (!TextUtils.isEmpty(snap.versionName)) {
                meta.append(" · v").append(snap.versionName);
            }
            if (snap.versionCode > 0L) {
                meta.append(" (").append(snap.versionCode).append(")");
            }
            mPkgMetaTv.setText(meta.toString());
        } else {
            String sizeStr = snap.totalBytes > 0L ? (" · " + TvApkInstaller.formatSize(snap.totalBytes)) : "";
            mPkgMetaTv.setText((!TextUtils.isEmpty(snap.filename) ? snap.filename : "APK 安装包") + sizeStr);
        }

        String src = !TextUtils.isEmpty(snap.sourceLabel) ? snap.sourceLabel : "远程设备";
        String selfNote = snap.isSelfUpdate ? " · 更新完成时 Aura 将短暂重启" : "";
        mSourceTv.setText("来源：" + src + selfNote);

        // Warning
        if (!TextUtils.isEmpty(snap.warning)) {
            mWarningTv.setText("⚠ " + snap.warning);
            mWarningTv.setVisibility(View.VISIBLE);
        } else {
            mWarningTv.setVisibility(View.GONE);
        }

        // Progress & Status
        if (TvApkInstaller.STATE_DOWNLOADING.equals(snap.state)) {
            mProgressBar.setVisibility(View.VISIBLE);
            if (snap.totalBytes > 0L) {
                mProgressBar.setIndeterminate(false);
                mProgressBar.setProgress(snap.progress);
            } else {
                mProgressBar.setIndeterminate(true);
            }
            mSpeedTv.setText(snap.speedBytesPerSec > 0L
                    ? (TvApkInstaller.formatSize(snap.speedBytesPerSec) + "/s") : "");
        } else if (TvApkInstaller.STATE_VERIFYING.equals(snap.state)) {
            mProgressBar.setVisibility(View.VISIBLE);
            mProgressBar.setIndeterminate(true);
            mSpeedTv.setText("");
        } else if (TvApkInstaller.STATE_INSTALLING.equals(snap.state)
                || TvApkInstaller.STATE_NEED_PERMISSION.equals(snap.state)) {
            mProgressBar.setVisibility(View.VISIBLE);
            mProgressBar.setIndeterminate(false);
            mProgressBar.setProgress(100);
            mSpeedTv.setText(snap.totalBytes > 0L ? TvApkInstaller.formatSize(snap.totalBytes) : "");
        } else {
            mProgressBar.setVisibility(View.GONE);
            mSpeedTv.setText("");
        }

        mStatusTv.setText(!TextUtils.isEmpty(snap.message) ? snap.message : "");
        mStatusTv.setTextColor(TvApkInstaller.STATE_FAILED.equals(snap.state)
                ? TvUiKit.COLOR_DANGER
                : (TvApkInstaller.STATE_INSTALLING.equals(snap.state)
                ? TvUiKit.COLOR_SUCCESS : TvUiKit.COLOR_TEXT_SECONDARY));

        rebuildButtonsIfNeeded(snap.state);
    }

    private void rebuildButtonsIfNeeded(String state) {
        if (state == null) state = TvApkInstaller.STATE_IDLE;
        if (state.equals(mLastButtonState)) return;
        mLastButtonState = state;
        mButtonRow.removeAllViews();

        View focusTarget = null;

        if (TvApkInstaller.STATE_DOWNLOADING.equals(state)
                || TvApkInstaller.STATE_VERIFYING.equals(state)) {
            TextView cancelBtn = TvUiKit.makeActionButton(this, "取消安装", false);
            cancelBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    TvApkInstaller.getInstance(TvApkInstallActivity.this).cancelActive();
                    finish();
                }
            });
            mButtonRow.addView(cancelBtn);
            focusTarget = cancelBtn;
        } else if (TvApkInstaller.STATE_NEED_PERMISSION.equals(state)) {
            TextView grantBtn = TvUiKit.makeActionButton(this, "前往开启安装未知应用权限", true);
            grantBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    boolean opened = TvApkInstaller.openUnknownSourcesSettings(TvApkInstallActivity.this);
                    if (!opened) {
                        Toast.makeText(TvApkInstallActivity.this,
                                "无法打开系统设置，请在电视系统安全设置中允许本应用安装未知来源应用",
                                Toast.LENGTH_LONG).show();
                    }
                }
            });
            mButtonRow.addView(grantBtn);
            focusTarget = grantBtn;

            TextView closeBtn = TvUiKit.makeActionButton(this, "关闭", false);
            closeBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    finish();
                }
            });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.leftMargin = TvUiKit.dp(this, 12);
            mButtonRow.addView(closeBtn, cLp);
        } else if (TvApkInstaller.STATE_INSTALLING.equals(state)) {
            TextView retryBtn = TvUiKit.makeActionButton(this, "重新唤起安装界面", true);
            retryBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    String err = TvApkInstaller.getInstance(TvApkInstallActivity.this)
                            .triggerInstallForCurrentApk(TvApkInstallActivity.this);
                    if (!TextUtils.isEmpty(err)) {
                        Toast.makeText(TvApkInstallActivity.this, err, Toast.LENGTH_LONG).show();
                    }
                }
            });
            mButtonRow.addView(retryBtn);
            focusTarget = retryBtn;

            TextView closeBtn = TvUiKit.makeActionButton(this, "关闭", false);
            closeBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    finish();
                }
            });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.leftMargin = TvUiKit.dp(this, 12);
            mButtonRow.addView(closeBtn, cLp);
        } else {
            TextView closeBtn = TvUiKit.makeActionButton(this, "关闭", true);
            closeBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    finish();
                }
            });
            mButtonRow.addView(closeBtn);
            focusTarget = closeBtn;
        }

        if (focusTarget != null) {
            final View target = focusTarget;
            target.post(new Runnable() {
                @Override
                public void run() {
                    target.requestFocus();
                }
            });
        }
    }

    private void updateBadge(TextView badge, String text, int tintColor) {
        badge.setText(text);
        badge.setTextColor(tintColor);
        int bg = Color.argb(38, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor));
        int border = Color.argb(95, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor));
        badge.setBackground(TvUiKit.roundedRect(bg, TvUiKit.dp(this, 5), border, TvUiKit.dp(this, 1)));
    }
}
