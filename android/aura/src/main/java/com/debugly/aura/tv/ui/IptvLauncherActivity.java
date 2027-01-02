package com.debugly.aura.tv.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.debugly.aura.mobile.MobileLivePlayerActivity;
import com.debugly.aura.mobile.MobileUiKit;
import com.debugly.aura.tv.model.TVBoxModels.LiveSource;
import com.debugly.aura.tv.model.TVBoxModels.PlaylistItemMeta;
import com.debugly.aura.tv.model.TVBoxModels.RepoItem;
import com.debugly.aura.tv.model.TVBoxModels.TVBoxConfig;
import com.debugly.aura.tv.player.AuraTvLivePlayerActivity;
import com.debugly.aura.tv.source.M3UParser;
import com.debugly.aura.tv.source.TVBoxSourceManager;
import com.debugly.aura.ui.AuraFonts;

import java.util.ArrayList;
import java.util.List;

/**
 * Independent launcher entry point ("IPTV") for both Android TV and mobile.
 * Resolves the cached/active live source directly into the live player without
 * flashing the VOD Source Hub. Pressing Back from the live player returns to the launcher.
 */
public class IptvLauncherActivity extends Activity {

    private static final int SPINNER_DELAY_MS = 250;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private LinearLayout mLoadingContainer;
    private TextView mStatusLabel;
    private boolean mDestroyed = false;
    private boolean mNavigated = false;

    private final Runnable mShowSpinnerRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mDestroyed && !mNavigated && mLoadingContainer != null) {
                mLoadingContainer.setVisibility(View.VISIBLE);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN
        );

        setupLoadingUi();
        mHandler.postDelayed(mShowSpinnerRunnable, SPINNER_DELAY_MS);
        startLiveResolution();
    }

    private void setupLoadingUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#060B18"));

        mLoadingContainer = new LinearLayout(this);
        mLoadingContainer.setOrientation(LinearLayout.VERTICAL);
        mLoadingContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        mLoadingContainer.setVisibility(View.GONE);

        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminate(true);
        mLoadingContainer.addView(spinner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        mStatusLabel = new TextView(this);
        mStatusLabel.setText("正在打开 IPTV…");
        mStatusLabel.setTextColor(0xD9FFFFFF);
        AuraFonts.apply(mStatusLabel, 15f, 500, false, 0f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        tLp.topMargin = MobileUiKit.dp(this, 14);
        mLoadingContainer.addView(mStatusLabel, tLp);

        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
        );
        root.addView(mLoadingContainer, cLp);
        setContentView(root);
    }

    private void updateStatus(String text) {
        if (!mDestroyed && mStatusLabel != null && !TextUtils.isEmpty(text)) {
            mStatusLabel.setText(text);
        }
    }

    private void startLiveResolution() {
        TVBoxSourceManager mgr = TVBoxSourceManager.getInstance(this);

        // 1. In-memory config already has live sources
        TVBoxConfig current = mgr.getCurrentConfig();
        if (current != null && current.lives != null && !current.lives.isEmpty()) {
            LiveSource picked = pickPreferredLive(current.lives, mgr.getLastLiveSourceUrl());
            if (picked != null && !TextUtils.isEmpty(picked.url)) {
                openLiveSource(picked.url, picked.name, false);
                return;
            }
        }

        // 2. Check active subscriptions
        List<String> activeUrls = mgr.getActiveSubscriptionUrls();
        if (activeUrls.isEmpty()) {
            fallbackToSourceHub("尚未配置直播源，请先添加影视源");
            return;
        }

        // 3. Fast path: use cached last live source URL directly without reloading full JSON configs
        String cachedUrl = mgr.getLastLiveSourceUrl();
        String cachedName = mgr.getLastLiveSourceName();
        if (!TextUtils.isEmpty(cachedUrl)) {
            openLiveSource(cachedUrl, cachedName, true);
            return;
        }

        // 4. Full path: load active subscriptions and pick live source
        loadFromActiveSubscriptions(activeUrls);
    }

    private LiveSource pickPreferredLive(List<LiveSource> lives, String preferredUrl) {
        if (lives == null || lives.isEmpty()) {
            return null;
        }
        if (!TextUtils.isEmpty(preferredUrl)) {
            for (LiveSource live : lives) {
                if (live != null && preferredUrl.equals(live.url)) {
                    return live;
                }
            }
        }
        return lives.get(0);
    }

    private void loadFromActiveSubscriptions(final List<String> activeUrls) {
        if (mDestroyed || mNavigated) {
            return;
        }
        if (activeUrls == null || activeUrls.isEmpty()) {
            fallbackToSourceHub("尚未配置直播源，请先添加影视源");
            return;
        }
        updateStatus("正在加载直播源配置…");
        final TVBoxSourceManager mgr = TVBoxSourceManager.getInstance(this);
        mgr.loadConfigsFromUrlStrings(activeUrls, new TVBoxSourceManager.ConfigCallback() {
            @Override
            public void onResult(TVBoxConfig config, Exception error) {
                if (mDestroyed || mNavigated) {
                    return;
                }
                if (config == null) {
                    fallbackToSourceHub("直播源配置加载失败，请检查网络或影视源");
                    return;
                }
                handleLoadedConfig(config, false);
            }
        });
    }

    private void handleLoadedConfig(TVBoxConfig config, boolean expandedMultiRepo) {
        TVBoxSourceManager mgr = TVBoxSourceManager.getInstance(this);
        if (config.lives != null && !config.lives.isEmpty()) {
            LiveSource picked = pickPreferredLive(config.lives, mgr.getLastLiveSourceUrl());
            if (picked != null && !TextUtils.isEmpty(picked.url)) {
                openLiveSource(picked.url, picked.name, false);
                return;
            }
        }
        if (!expandedMultiRepo && config.isMultiRepo() && config.repos != null && !config.repos.isEmpty()) {
            RepoItem firstRepo = config.repos.get(0);
            if (firstRepo != null && !TextUtils.isEmpty(firstRepo.url)) {
                updateStatus("正在解析多仓直播源…");
                mgr.loadConfigFromUrlString(firstRepo.url, false, new TVBoxSourceManager.ConfigCallback() {
                    @Override
                    public void onResult(TVBoxConfig subConfig, Exception error) {
                        if (mDestroyed || mNavigated) {
                            return;
                        }
                        if (subConfig == null) {
                            fallbackToSourceHub("多仓直播源加载失败");
                            return;
                        }
                        handleLoadedConfig(subConfig, true);
                    }
                });
                return;
            }
        }
        fallbackToSourceHub("当前影视源中未找到直播源");
    }

    private void openLiveSource(final String liveUrl, final String liveName, final boolean allowFallbackToActiveConfigs) {
        if (mDestroyed || mNavigated) {
            return;
        }
        if (TextUtils.isEmpty(liveUrl)) {
            if (allowFallbackToActiveConfigs) {
                loadFromActiveSubscriptions(TVBoxSourceManager.getInstance(this).getActiveSubscriptionUrls());
            } else {
                fallbackToSourceHub("未找到有效直播源");
            }
            return;
        }

        final String displayName = !TextUtils.isEmpty(liveName) ? liveName : "直播";
        if (M3UParser.isM3UUrl(liveUrl)) {
            updateStatus("正在解析直播频道…");
            M3UParser.parseM3UUrl(this, liveUrl, true, new M3UParser.Callback() {
                @Override
                public void onResult(List<PlaylistItemMeta> items, Exception error) {
                    if (mDestroyed || mNavigated) {
                        return;
                    }
                    if (items != null && !items.isEmpty()) {
                        TVBoxSourceManager.getInstance(IptvLauncherActivity.this)
                                .saveLastLiveSource(liveUrl, liveName);
                        launchPlayerAndFinish(items, -1);
                    } else if (allowFallbackToActiveConfigs) {
                        loadFromActiveSubscriptions(
                                TVBoxSourceManager.getInstance(IptvLauncherActivity.this).getActiveSubscriptionUrls()
                        );
                    } else {
                        List<PlaylistItemMeta> fallback = new ArrayList<>();
                        fallback.add(new PlaylistItemMeta(liveUrl, displayName, "", "直播", true));
                        launchPlayerAndFinish(fallback, 0);
                    }
                }
            });
        } else {
            TVBoxSourceManager.getInstance(this).saveLastLiveSource(liveUrl, liveName);
            List<PlaylistItemMeta> single = new ArrayList<>();
            single.add(new PlaylistItemMeta(liveUrl, displayName, "", "直播", true));
            launchPlayerAndFinish(single, 0);
        }
    }

    private void launchPlayerAndFinish(List<PlaylistItemMeta> items, int startIndex) {
        if (mDestroyed || mNavigated) {
            return;
        }
        mNavigated = true;
        mHandler.removeCallbacks(mShowSpinnerRunnable);
        if (MobileUiKit.isTvDevice(this)) {
            AuraTvLivePlayerActivity.finishActiveInstance();
            AuraTvLivePlayerActivity.launchWithLiveList(this, items, startIndex);
        } else {
            MobileLivePlayerActivity.finishActiveInstance();
            MobileLivePlayerActivity.launchWithLiveList(this, items, startIndex);
        }
        overridePendingTransition(0, 0);
        finish();
    }

    private void fallbackToSourceHub(String message) {
        if (mDestroyed || mNavigated) {
            return;
        }
        mNavigated = true;
        mHandler.removeCallbacks(mShowSpinnerRunnable);
        if (!TextUtils.isEmpty(message)) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }
        Intent intent = new Intent(this, SourceHubTvActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(intent);
        overridePendingTransition(0, 0);
        finish();
    }

    @Override
    protected void onDestroy() {
        mDestroyed = true;
        mHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
