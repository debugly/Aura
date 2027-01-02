package com.debugly.aura.mobile;

import android.app.Activity;
import android.app.Dialog;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Rational;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.debugly.aura.remote.PairedDeviceStore.PairedDevice;
import com.debugly.aura.remote.QrScanActivity;
import com.debugly.aura.remote.RemoteCastClient;
import com.debugly.aura.remote.RemoteCastClient.CastItem;
import com.debugly.aura.remote.RemoteCastHelper;
import com.debugly.aura.remote.RemoteProtocol;
import com.debugly.aura.tv.model.TVBoxModels.PlaylistItemMeta;
import com.debugly.aura.tv.source.TVBoxSourceManager;
import com.debugly.aura.ui.AuraAmbientBackdrop;
import com.debugly.aura.ui.AuraFonts;
import com.debugly.aura.ui.AuraPalette;
import com.debugly.fsplayer.player.FSHudView;
import com.debugly.fsplayer.player.FSPlayer;
import com.debugly.fsplayer.player.IMediaPlayer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Dedicated mobile IPTV Live Player Activity.
 * - Portrait mode: Top 16:9 live viewport + bottom interactive group tabs, channel search, and channel list
 * - Landscape mode: Immersive fullscreen live playback with brightness/volume gestures,
 *   slide-in channel sheet, screen lock, and mobile settings bottom sheet
 */
public class MobileLivePlayerActivity extends Activity implements SurfaceHolder.Callback {

    private static final String PREFS_PLAYER = "aura_tv_player_prefs_v1";
    private static final String KEY_LAST_LIVE_CHANNEL_URL = "last_live_channel_url";
    private static final int CONTROLS_AUTO_HIDE_MS = 4000;
    private static final int REQ_CAST_SCAN_QR = 5202;

    private static List<PlaylistItemMeta> sPendingLiveList;
    private static int sPendingStartIndex = -1;

    private static java.lang.ref.WeakReference<MobileLivePlayerActivity> sActiveInstance;

    /** Closes the currently open live player (used before a new IPTV launch replaces it). */
    public static void finishActiveInstance() {
        MobileLivePlayerActivity act = sActiveInstance != null ? sActiveInstance.get() : null;
        if (act != null && !act.isFinishing()) {
            act.finish();
        }
        sActiveInstance = null;
    }

    public static void launchWithLiveList(Context context, List<PlaylistItemMeta> channels, int startIndex) {
        sPendingLiveList = channels != null ? new ArrayList<>(channels) : new ArrayList<PlaylistItemMeta>();
        sPendingStartIndex = startIndex;
        Intent intent = new Intent(context, MobileLivePlayerActivity.class);
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        context.startActivity(intent);
    }

    // Core Player
    private FSPlayer mPlayer;
    private FrameLayout mVideoContainer;
    private SurfaceView mSurfaceView;
    private SurfaceHolder mSurfaceHolder;
    private FSHudView mHudView;
    private View mBufferingSpinner;
    private TextView mCenterToastTv;
    private TextView mErrorPill;
    private TextView mChannelTitleTv;
    private int mInsetLeft = 0;
    private int mInsetTop = 0;
    private int mCutoutTop = 0;
    private int mInsetRight = 0;
    private int mInsetBottom = 0;
    private boolean mIsPrepared = false;
    private boolean mControlsVisible = true;
    private boolean mIsLocked = false;
    private boolean mIsInPip = false;
    private boolean mIsActivityStarted = false;
    private boolean mAutoPausedOnStop = false;

    // Overlay Controls
    private FrameLayout mControlsOverlay;
    private LinearLayout mTopBar;
    private MobileUiKit.PlayerIconView mLockBtn;
    private LinearLayout mBottomBar;
    private TextView mPrevChBtn;
    private TextView mNextChBtn;
    private TextView mReloadBtn;
    private TextView mOverlayChannelsBtn;
    private MobileUiKit.PlayerIconView mFullscreenToggleBtn;

    // Portrait Channel Browser Panel
    private LinearLayout mBrowserPanel;
    private EditText mChannelSearchEdit;
    private LinearLayout mGroupChipContainer;
    private RecyclerView mChannelRecycler;
    private ChannelListAdapter mChannelAdapter;

    // Data
    private final List<PlaylistItemMeta> mAllChannels = new ArrayList<>();
    private final List<String> mGroupNames = new ArrayList<>();
    private final Map<String, List<Integer>> mGroupToIndices = new LinkedHashMap<>();
    private int mCurrentChannelIndex = 0;
    private int mActiveGroupIndex = 0;
    private String mFilterKeyword = "";
    private String mPlayingUrl = "";
    private int mPlayerSessionSeq = 0;

    // Settings
    private SharedPreferences mPrefs;
    private int mScalingMode = FSPlayer.FS_SCALING_MODE_ASPECT_FIT;
    private int mRotateZIndex = 0;
    private boolean mDeinterlace = false;
    private boolean mUseMediaCodec = true;
    private String mRendererBackend = "opengl"; // Safe mobile default
    private String mSurfaceRendererBackend = null;
    private boolean mShowHud = false;

    private GestureDetector mGestureDetector;
    private AudioManager mAudioManager;
    private static final int GESTURE_NONE = 0;
    private static final int GESTURE_BRIGHTNESS = 1;
    private static final int GESTURE_VOLUME = 2;
    private int mActiveGesture = GESTURE_NONE;
    private float mTouchDownX = 0f;
    private float mTouchDownY = 0f;
    private float mGestureStartBrightness = 0.5f;
    private int mGestureStartVolume = 0;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mReleaseExecutor = Executors.newSingleThreadExecutor();

    private final Runnable mHideControlsRunnable = new Runnable() {
        @Override
        public void run() {
            setControlsVisible(false);
        }
    };

    private final Runnable mHideToastRunnable = new Runnable() {
        @Override
        public void run() {
            if (mCenterToastTv != null) {
                mCenterToastTv.setVisibility(View.GONE);
            }
        }
    };

    private final Runnable mUnlockOrientationRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isFinishing() && !mIsLocked) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sActiveInstance = new java.lang.ref.WeakReference<>(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        mPrefs = getSharedPreferences(PREFS_PLAYER, Context.MODE_PRIVATE);
        mAudioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        loadPreferences();
        FSPlayer.loadLibrariesOnce(null);
        mInsetTop = MobileUiKit.getStatusBarHeight(this);
        mInsetBottom = MobileUiKit.getNavBarHeight(this);

        if (sPendingLiveList == null || sPendingLiveList.isEmpty()) {
            Toast.makeText(this, "暂无可播放直播频道", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        mAllChannels.addAll(sPendingLiveList);
        sPendingLiveList = null;
        organizeChannelGroups();

        int startIdx = sPendingStartIndex;
        if (startIdx < 0 || startIdx >= mAllChannels.size()) {
            startIdx = resolveLastPlayedChannelIndex();
        }
        mCurrentChannelIndex = startIdx;

        setupGestureDetector();
        setupUI();
        applyOrientationLayout();
        rebuildGroupChips();
        refreshVisibleChannelList();
        playChannelAt(mCurrentChannelIndex);
    }

    @Override
    protected void onStart() {
        super.onStart();
        mIsActivityStarted = true;
        if (mAutoPausedOnStop && mPlayer != null && mIsPrepared) {
            mAutoPausedOnStop = false;
            mPlayer.start();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        mIsActivityStarted = false;
        if (mPlayer != null && mIsPrepared) {
            mAutoPausedOnStop = true;
            mPlayer.pause();
        }
    }

    @Override
    protected void onDestroy() {
        mHandler.removeCallbacksAndMessages(null);
        releasePlayer();
        mReleaseExecutor.shutdown();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyOrientationLayout();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        mIsInPip = isInPictureInPictureMode;
        if (isInPictureInPictureMode) {
            setControlsVisible(false);
            mCenterToastTv.setVisibility(View.GONE);
            mBrowserPanel.setVisibility(View.GONE);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) mVideoContainer.getLayoutParams();
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.weight = 1f;
            lp.topMargin = 0;
            mVideoContainer.setLayoutParams(lp);
        } else {
            applyOrientationLayout();
            if (mIsActivityStarted && !isFinishing()) {
                setControlsVisible(true);
            }
        }
    }

    private void loadPreferences() {
        mScalingMode = mPrefs.getInt("picture_fill_mode", FSPlayer.FS_SCALING_MODE_ASPECT_FIT);
        mDeinterlace = mPrefs.getBoolean("deinterlace", false);
        mUseMediaCodec = mPrefs.getBoolean("enable_hw_decode", true);
        mRendererBackend = mPrefs.getString("mobile_video_renderer", "opengl");
        mShowHud = mPrefs.getBoolean("show_hud", false);
    }

    private void organizeChannelGroups() {
        mGroupNames.clear();
        mGroupToIndices.clear();

        List<Integer> allIndices = new ArrayList<>();
        for (int i = 0; i < mAllChannels.size(); i++) {
            allIndices.add(i);
            String g = !TextUtils.isEmpty(mAllChannels.get(i).group) ? mAllChannels.get(i).group.trim() : "未分组";
            List<Integer> bucket = mGroupToIndices.get(g);
            if (bucket == null) {
                bucket = new ArrayList<>();
                mGroupToIndices.put(g, bucket);
            }
            bucket.add(i);
        }

        if (mGroupToIndices.size() > 1) {
            mGroupNames.add("全部");
            Map<String, List<Integer>> ordered = new LinkedHashMap<>();
            ordered.put("全部", allIndices);
            ordered.putAll(mGroupToIndices);
            mGroupToIndices.clear();
            mGroupToIndices.putAll(ordered);
        }
        for (String key : mGroupToIndices.keySet()) {
            if (!mGroupNames.contains(key)) {
                mGroupNames.add(key);
            }
        }
    }

    private int resolveLastPlayedChannelIndex() {
        String lastUrl = mPrefs.getString(KEY_LAST_LIVE_CHANNEL_URL, "");
        if (!TextUtils.isEmpty(lastUrl)) {
            for (int i = 0; i < mAllChannels.size(); i++) {
                if (lastUrl.equals(mAllChannels.get(i).url)) {
                    return i;
                }
            }
        }
        return 0;
    }

    // ==================== UI Construction ====================

    private void setupUI() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        AuraAmbientBackdrop.attachTo(root);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int left = insets.getSystemWindowInsetLeft();
                    int top = insets.getSystemWindowInsetTop();
                    int cutoutTop = 0;
                    int right = insets.getSystemWindowInsetRight();
                    int bottom = insets.getSystemWindowInsetBottom();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        DisplayCutout cutout = insets.getDisplayCutout();
                        if (cutout != null) {
                            left = Math.max(left, cutout.getSafeInsetLeft());
                            cutoutTop = cutout.getSafeInsetTop();
                            top = Math.max(top, cutoutTop);
                            right = Math.max(right, cutout.getSafeInsetRight());
                            bottom = Math.max(bottom, cutout.getSafeInsetBottom());
                        }
                    }
                    if (left != mInsetLeft || top != mInsetTop || cutoutTop != mCutoutTop
                            || right != mInsetRight || bottom != mInsetBottom) {
                        mInsetLeft = left;
                        mInsetTop = top;
                        mCutoutTop = cutoutTop;
                        mInsetRight = right;
                        mInsetBottom = bottom;
                        if (mVideoContainer != null && mBrowserPanel != null) {
                            applyOrientationLayout();
                        }
                    }
                    return insets;
                }
            });
        }

        // 1. Video Viewport Container
        mVideoContainer = new FrameLayout(this);
        mVideoContainer.setBackgroundColor(Color.BLACK);

        mSurfaceView = new SurfaceView(this);
        mSurfaceView.getHolder().addCallback(this);
        mVideoContainer.addView(mSurfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        mHudView = new FSHudView(this);
        mHudView.setVisibility(mShowHud ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        hudLp.topMargin = MobileUiKit.dp(this, 44);
        hudLp.rightMargin = MobileUiKit.dp(this, 10);
        mVideoContainer.addView(mHudView, hudLp);

        mBufferingSpinner = MobileUiKit.makeGlassSpinnerPill(this);
        mVideoContainer.addView(mBufferingSpinner);

        mCenterToastTv = new TextView(this);
        mCenterToastTv.setTextColor(Color.WHITE);
        AuraFonts.apply(mCenterToastTv, 14.5f, 600, false, 0f);
        mCenterToastTv.setPadding(MobileUiKit.dp(this, 18), MobileUiKit.dp(this, 10),
                MobileUiKit.dp(this, 18), MobileUiKit.dp(this, 10));
        mCenterToastTv.setBackground(MobileUiKit.liquidGlass(this, mCenterToastTv, 16f, true, true));
        mCenterToastTv.setVisibility(View.GONE);
        mVideoContainer.addView(mCenterToastTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        View touchLayer = new View(this);
        touchLayer.setClickable(true);
        touchLayer.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                return handleViewportTouch(event);
            }
        });
        mVideoContainer.addView(touchLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Controls Overlay
        mControlsOverlay = new FrameLayout(this);

        // Top Bar
        mTopBar = new LinearLayout(this);
        mTopBar.setOrientation(LinearLayout.HORIZONTAL);
        mTopBar.setGravity(Gravity.CENTER_VERTICAL);
        mTopBar.setBackground(MobileUiKit.verticalGradient(0xC8000000, Color.TRANSPARENT, 0f));
        mTopBar.setPadding(MobileUiKit.dp(this, 8), MobileUiKit.dp(this, 8),
                MobileUiKit.dp(this, 10), MobileUiKit.dp(this, 14));

        MobileUiKit.PlayerIconView backBtn = new MobileUiKit.PlayerIconView(
                this, MobileUiKit.PlayerIconView.ICON_BACK, 19f);
        backBtn.setContentDescription("返回");
        backBtn.setBackground(MobileUiKit.overlayGlassDrawable(this, 18f));
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onBackPressed();
            }
        });
        mTopBar.addView(backBtn, new LinearLayout.LayoutParams(
                MobileUiKit.dp(this, 36), MobileUiKit.dp(this, 36)));

        mChannelTitleTv = new TextView(this);
        mChannelTitleTv.setTextColor(Color.WHITE);
        AuraFonts.apply(mChannelTitleTv, 14.5f, 600, false, 0f);
        mChannelTitleTv.setSingleLine(true);
        mChannelTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams ctLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ctLp.leftMargin = MobileUiKit.dp(this, 10);
        ctLp.rightMargin = MobileUiKit.dp(this, 8);
        mTopBar.addView(mChannelTitleTv, ctLp);

        LinearLayout castBtn = RemoteCastHelper.makeOverlayCastButton(this, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onCastCurrentLiveClicked();
            }
        });
        LinearLayout.LayoutParams castLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        castLp.rightMargin = MobileUiKit.dp(this, 6);
        mTopBar.addView(castBtn, castLp);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            TextView pipBtn = makeOverlayChip("画中画");
            pipBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    enterPipIfSupported();
                }
            });
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pLp.rightMargin = MobileUiKit.dp(this, 6);
            mTopBar.addView(pipBtn, pLp);
        }

        TextView settingsBtn = makeOverlayChip("设置");
        settingsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLiveSettingsSheet();
            }
        });
        mTopBar.addView(settingsBtn);

        mControlsOverlay.addView(mTopBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Right-edge Screen Lock Button (shown in landscape)
        mLockBtn = new MobileUiKit.PlayerIconView(this, MobileUiKit.PlayerIconView.ICON_UNLOCKED, 19f);
        mLockBtn.setContentDescription("锁定屏幕");
        updateLockButtonVisual();
        mLockBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setScreenLocked(!mIsLocked, true);
            }
        });
        FrameLayout.LayoutParams lockLp = new FrameLayout.LayoutParams(
                MobileUiKit.dp(this, 40), MobileUiKit.dp(this, 40), Gravity.END | Gravity.CENTER_VERTICAL);
        lockLp.rightMargin = MobileUiKit.dp(this, 14);
        mControlsOverlay.addView(mLockBtn, lockLp);

        // Bottom Bar
        mBottomBar = new LinearLayout(this);
        mBottomBar.setOrientation(LinearLayout.HORIZONTAL);
        mBottomBar.setGravity(Gravity.CENTER_VERTICAL);
        mBottomBar.setBackground(MobileUiKit.verticalGradient(Color.TRANSPARENT, 0xD8000000, 0f));
        mBottomBar.setPadding(MobileUiKit.dp(this, 10), MobileUiKit.dp(this, 14),
                MobileUiKit.dp(this, 10), MobileUiKit.dp(this, 8));

        mPrevChBtn = makeOverlayChip("上一台");
        mPrevChBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchChannelRelative(-1);
            }
        });
        mBottomBar.addView(mPrevChBtn);

        mNextChBtn = makeOverlayChip("下一台");
        mNextChBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchChannelRelative(1);
            }
        });
        LinearLayout.LayoutParams ncLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ncLp.leftMargin = MobileUiKit.dp(this, 8);
        mBottomBar.addView(mNextChBtn, ncLp);

        mReloadBtn = makeOverlayChip("↻ 重连");
        mReloadBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playChannelAt(mCurrentChannelIndex);
            }
        });
        LinearLayout.LayoutParams rlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlLp.leftMargin = MobileUiKit.dp(this, 8);
        mBottomBar.addView(mReloadBtn, rlLp);

        mBottomBar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        mOverlayChannelsBtn = makeOverlayChip("频道列表");
        mOverlayChannelsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showFullscreenChannelSheet();
            }
        });
        mBottomBar.addView(mOverlayChannelsBtn);

        mFullscreenToggleBtn = new MobileUiKit.PlayerIconView(
                this, MobileUiKit.PlayerIconView.ICON_FULLSCREEN_ENTER, 18f);
        mFullscreenToggleBtn.setContentDescription("切换全屏");
        mFullscreenToggleBtn.setBackground(MobileUiKit.overlayGlassDrawable(this, 18f));
        mFullscreenToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleOrientation();
            }
        });
        LinearLayout.LayoutParams fsLp = new LinearLayout.LayoutParams(
                MobileUiKit.dp(this, 36), MobileUiKit.dp(this, 36));
        fsLp.leftMargin = MobileUiKit.dp(this, 6);
        mBottomBar.addView(mFullscreenToggleBtn, fsLp);

        mControlsOverlay.addView(mBottomBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        mVideoContainer.addView(mControlsOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Inline error / retry pill (persists, unlike the auto-hiding controls)
        mErrorPill = new TextView(this);
        mErrorPill.setTextColor(Color.WHITE);
        AuraFonts.apply(mErrorPill, 13.5f, 600, false, 0f);
        mErrorPill.setGravity(Gravity.CENTER);
        mErrorPill.setPadding(MobileUiKit.dp(this, 20), MobileUiKit.dp(this, 12),
                MobileUiKit.dp(this, 20), MobileUiKit.dp(this, 12));
        mErrorPill.setBackground(MobileUiKit.liquidGlass(this, mErrorPill, 18f, true, true));
        mErrorPill.setVisibility(View.GONE);
        mErrorPill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playChannelAt(mCurrentChannelIndex);
            }
        });
        FrameLayout.LayoutParams epLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        epLp.leftMargin = MobileUiKit.dp(this, 24);
        epLp.rightMargin = MobileUiKit.dp(this, 24);
        mVideoContainer.addView(mErrorPill, epLp);

        root.addView(mVideoContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(this, 220)));

        // 2. Portrait Channel Browser Panel
        mBrowserPanel = new LinearLayout(this);
        mBrowserPanel.setOrientation(LinearLayout.VERTICAL);
        mBrowserPanel.setBackgroundColor(Color.TRANSPARENT);

        // Search Box
        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        searchWrap.setBackgroundColor(Color.TRANSPARENT);
        searchWrap.setPadding(MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 10),
                MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 8));

        LinearLayout searchBox = new LinearLayout(this);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackground(MobileUiKit.smoothSurface(
                AuraPalette.FILL_INPUT, MobileUiKit.dp(this, 18),
                AuraPalette.HAIRLINE, MobileUiKit.dp(this, 1)));

        mChannelSearchEdit = new EditText(this);
        mChannelSearchEdit.setHint("搜索频道（共 " + mAllChannels.size() + " 个）…");
        mChannelSearchEdit.setHintTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        mChannelSearchEdit.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(mChannelSearchEdit, 13.5f, 400, false, 0f);
        mChannelSearchEdit.setSingleLine(true);
        mChannelSearchEdit.setPadding(MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 9),
                MobileUiKit.dp(this, 6), MobileUiKit.dp(this, 9));
        mChannelSearchEdit.setBackground(null);
        final TextView searchClear = new TextView(this);
        searchClear.setText("✕");
        searchClear.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        AuraFonts.apply(searchClear, 13f, 600, false, 0f);
        searchClear.setGravity(Gravity.CENTER);
        searchClear.setPadding(MobileUiKit.dp(this, 10), 0, MobileUiKit.dp(this, 12), 0);
        searchClear.setVisibility(View.GONE);
        searchClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mChannelSearchEdit.setText("");
            }
        });
        mChannelSearchEdit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                mFilterKeyword = s != null ? s.toString().trim().toLowerCase() : "";
                searchClear.setVisibility(mFilterKeyword.isEmpty() ? View.GONE : View.VISIBLE);
                refreshVisibleChannelList();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        searchBox.addView(mChannelSearchEdit, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        searchBox.addView(searchClear, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, MobileUiKit.dp(this, 36)));
        searchWrap.addView(searchBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mBrowserPanel.addView(searchWrap);

        // Group Chips Bar
        HorizontalScrollView groupScroll = new HorizontalScrollView(this);
        groupScroll.setHorizontalScrollBarEnabled(false);
        groupScroll.setBackgroundColor(Color.TRANSPARENT);
        groupScroll.setPadding(MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 4),
                MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 10));
        groupScroll.setClipToPadding(false);
        mGroupChipContainer = new LinearLayout(this);
        mGroupChipContainer.setOrientation(LinearLayout.HORIZONTAL);
        groupScroll.addView(mGroupChipContainer);
        mBrowserPanel.addView(groupScroll);

        // Channel List RecyclerView
        mChannelRecycler = new RecyclerView(this);
        mChannelRecycler.setLayoutManager(new LinearLayoutManager(this));
        mChannelRecycler.setPadding(MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 8),
                MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 16));
        mChannelRecycler.setClipToPadding(false);
        mChannelAdapter = new ChannelListAdapter();
        mChannelRecycler.setAdapter(mChannelAdapter);
        mBrowserPanel.addView(mChannelRecycler, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(mBrowserPanel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private TextView makeOverlayChip(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        AuraFonts.apply(tv, 12f, 600, false, 0f);
        tv.setGravity(Gravity.CENTER);
        tv.setClickable(true);
        tv.setPadding(MobileUiKit.dp(this, 11), MobileUiKit.dp(this, 6),
                MobileUiKit.dp(this, 11), MobileUiKit.dp(this, 6));
        tv.setBackground(MobileUiKit.overlayGlassDrawable(this, 16f));
        return tv;
    }

    private void showPlaybackError(String msg) {
        if (mErrorPill == null) return;
        mErrorPill.setText(msg + "\n点击重试");
        mErrorPill.setVisibility(View.VISIBLE);
    }

    // ==================== Adaptive Portrait / Landscape ====================

    private void applyOrientationLayout() {
        if (mIsInPip) return;
        boolean land = MobileUiKit.isLandscape(this);
        if (land) {
            MobileUiKit.setupEdgeToEdgeBars(this, true);
        } else {
            MobileUiKit.setupTranslucentBackdropBars(this);
        }

        // Keep overlays clear of display cutouts / system bars (symmetric in landscape)
        int landSide = Math.max(Math.max(mInsetLeft, mInsetRight), MobileUiKit.dp(this, 20));
        mTopBar.setPadding(
                land ? landSide : (mInsetLeft + MobileUiKit.dp(this, 8)),
                (land ? mCutoutTop : 0) + MobileUiKit.dp(this, land ? 12 : 8),
                land ? landSide : (mInsetRight + MobileUiKit.dp(this, 10)),
                MobileUiKit.dp(this, 14));
        mBottomBar.setPadding(
                land ? landSide : (mInsetLeft + MobileUiKit.dp(this, 10)),
                MobileUiKit.dp(this, 14),
                land ? landSide : (mInsetRight + MobileUiKit.dp(this, 10)),
                (land ? mInsetBottom : 0) + MobileUiKit.dp(this, 8));
        FrameLayout.LayoutParams lockLp = (FrameLayout.LayoutParams) mLockBtn.getLayoutParams();
        lockLp.rightMargin = land ? landSide : (mInsetRight + MobileUiKit.dp(this, 14));
        mLockBtn.setLayoutParams(lockLp);
        FrameLayout.LayoutParams hudLp = (FrameLayout.LayoutParams) mHudView.getLayoutParams();
        hudLp.leftMargin = land ? landSide : mInsetLeft;
        hudLp.rightMargin = land ? landSide : (mInsetRight + MobileUiKit.dp(this, 10));
        hudLp.topMargin = (land ? mCutoutTop : 0) + MobileUiKit.dp(this, 48);
        mHudView.setLayoutParams(hudLp);
        mChannelRecycler.setPadding(mInsetLeft + MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 8),
                mInsetRight + MobileUiKit.dp(this, 12), mInsetBottom + MobileUiKit.dp(this, 16));

        LinearLayout.LayoutParams vcLp = (LinearLayout.LayoutParams) mVideoContainer.getLayoutParams();
        if (land) {
            vcLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            vcLp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            vcLp.weight = 1f;
            vcLp.topMargin = 0;
            mBrowserPanel.setVisibility(View.GONE);
            mLockBtn.setVisibility(View.VISIBLE);
            mOverlayChannelsBtn.setVisibility(View.VISIBLE);
            mFullscreenToggleBtn.setIconType(MobileUiKit.PlayerIconView.ICON_FULLSCREEN_EXIT);
            mFullscreenToggleBtn.setContentDescription("退出全屏");
        } else {
            int w = MobileUiKit.screenWidthPx(this);
            vcLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            vcLp.height = (int) (w * 9f / 16f);
            vcLp.weight = 0f;
            vcLp.topMargin = mInsetTop;
            mBrowserPanel.setVisibility(View.VISIBLE);
            mLockBtn.setVisibility(View.GONE);
            if (mIsLocked) {
                setScreenLocked(false, false);
            } else {
                updateLockButtonVisual();
                mTopBar.setVisibility(View.VISIBLE);
                mBottomBar.setVisibility(View.VISIBLE);
            }
            mOverlayChannelsBtn.setVisibility(View.GONE);
            mFullscreenToggleBtn.setIconType(MobileUiKit.PlayerIconView.ICON_FULLSCREEN_ENTER);
            mFullscreenToggleBtn.setContentDescription("全屏播放");
        }
        mVideoContainer.setLayoutParams(vcLp);
    }

    private void updateLockButtonVisual() {
        if (mLockBtn == null) return;
        mLockBtn.setIconType(mIsLocked
                ? MobileUiKit.PlayerIconView.ICON_LOCKED
                : MobileUiKit.PlayerIconView.ICON_UNLOCKED);
        mLockBtn.setIconColor(mIsLocked ? MobileUiKit.COLOR_ACCENT_BRIGHT : Color.WHITE);
        mLockBtn.setContentDescription(mIsLocked ? "解锁屏幕" : "锁定屏幕");
        mLockBtn.setBackground(MobileUiKit.overlayGlassDrawable(this, 20f,
                mIsLocked ? 0xAA5AC8FA : AuraPalette.HAIRLINE_STRONG));
    }

    private void setScreenLocked(boolean locked, boolean showToast) {
        mIsLocked = locked;
        mHandler.removeCallbacks(mUnlockOrientationRunnable);
        if (locked) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LOCKED);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
        updateLockButtonVisual();
        mTopBar.setVisibility(locked ? View.GONE : View.VISIBLE);
        mBottomBar.setVisibility(locked ? View.GONE : View.VISIBLE);
        if (showToast) {
            showCenterToast(locked ? "已锁定屏幕，点击锁图标解锁" : "已解锁屏幕");
        }
        scheduleControlsAutoHide();
    }

    private void toggleOrientation() {
        if (mIsLocked) {
            setControlsVisible(true);
            showCenterToast("屏幕已锁定，点击锁图标解锁");
            return;
        }
        mHandler.removeCallbacks(mUnlockOrientationRunnable);
        if (MobileUiKit.isLandscape(this)) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
        mHandler.postDelayed(mUnlockOrientationRunnable, 1200);
    }

    // ==================== Gestures ====================

    private void setupGestureDetector() {
        mGestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                setControlsVisible(!mControlsVisible);
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (!mIsLocked) {
                    toggleOrientation();
                }
                return true;
            }
        });
    }

    private boolean handleViewportTouch(MotionEvent event) {
        mGestureDetector.onTouchEvent(event);

        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            mTouchDownX = event.getX();
            mTouchDownY = event.getY();
            mActiveGesture = GESTURE_NONE;
            float curBright = getWindow().getAttributes().screenBrightness;
            mGestureStartBrightness = curBright < 0 ? 0.5f : curBright;
            if (mAudioManager != null) {
                mGestureStartVolume = mAudioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            }
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (mIsLocked) return true;
            float dx = event.getX() - mTouchDownX;
            float dy = event.getY() - mTouchDownY;
            int slop = MobileUiKit.dp(this, 16);

            if (mActiveGesture == GESTURE_NONE) {
                if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)) {
                    boolean leftHalf = mTouchDownX < mVideoContainer.getWidth() * 0.5f;
                    mActiveGesture = leftHalf ? GESTURE_BRIGHTNESS : GESTURE_VOLUME;
                }
            }

            if (mActiveGesture == GESTURE_BRIGHTNESS) {
                float delta = -dy / Math.max(1f, mVideoContainer.getHeight() * 0.75f);
                float next = Math.max(0.05f, Math.min(1.0f, mGestureStartBrightness + delta));
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = next;
                getWindow().setAttributes(lp);
                showCenterToast("亮度 " + (int) (next * 100) + "%", 1100);
            } else if (mActiveGesture == GESTURE_VOLUME && mAudioManager != null) {
                int maxVol = mAudioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                if (maxVol > 0) {
                    float delta = -dy / Math.max(1f, mVideoContainer.getHeight() * 0.75f);
                    int nextVol = Math.max(0, Math.min(maxVol, Math.round(mGestureStartVolume + delta * maxVol)));
                    mAudioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0);
                    showCenterToast("音量 " + (int) (nextVol * 100f / maxVol) + "%", 1100);
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            mActiveGesture = GESTURE_NONE;
        }
        return true;
    }

    private void setControlsVisible(boolean visible) {
        mControlsVisible = visible;
        mControlsOverlay.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) {
            mTopBar.setVisibility(mIsLocked ? View.GONE : View.VISIBLE);
            mBottomBar.setVisibility(mIsLocked ? View.GONE : View.VISIBLE);
            scheduleControlsAutoHide();
        } else {
            mHandler.removeCallbacks(mHideControlsRunnable);
        }
    }

    private void scheduleControlsAutoHide() {
        mHandler.removeCallbacks(mHideControlsRunnable);
        mHandler.postDelayed(mHideControlsRunnable, CONTROLS_AUTO_HIDE_MS);
    }

    private void showCenterToast(String msg) {
        showCenterToast(msg, 1600);
    }

    private void showCenterToast(String msg, long durationMs) {
        mCenterToastTv.setText(msg);
        mCenterToastTv.setVisibility(View.VISIBLE);
        mHandler.removeCallbacks(mHideToastRunnable);
        mHandler.postDelayed(mHideToastRunnable, durationMs);
    }

    // ==================== Groups & Channel List ====================

    private void rebuildGroupChips() {
        mGroupChipContainer.removeAllViews();
        for (int i = 0; i < mGroupNames.size(); i++) {
            final int idx = i;
            String gName = mGroupNames.get(i);
            boolean sel = (i == mActiveGroupIndex);
            TextView chip = new TextView(this);
            chip.setText(gName);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            chip.setTextColor(sel ? AuraPalette.ON_FOCUS : MobileUiKit.COLOR_TEXT_SECONDARY);
            chip.setTypeface(sel ? AuraFonts.semiBold(this) : AuraFonts.medium(this));
            chip.setSingleLine(true);
            chip.setClickable(true);
            chip.setPadding(MobileUiKit.dp(this, 13), MobileUiKit.dp(this, 6),
                    MobileUiKit.dp(this, 13), MobileUiKit.dp(this, 6));
            chip.setBackground(MobileUiKit.rippleSmooth(
                    sel ? AuraPalette.FOCUS : AuraPalette.FILL,
                    MobileUiKit.dp(this, 16),
                    sel ? 0x33FFFFFF : AuraPalette.HAIRLINE,
                    MobileUiKit.dp(this, 1)));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mActiveGroupIndex = idx;
                    rebuildGroupChips();
                    refreshVisibleChannelList();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.leftMargin = MobileUiKit.dp(this, 8);
            mGroupChipContainer.addView(chip, lp);
        }
    }

    private void refreshVisibleChannelList() {
        List<Integer> sourceIndices;
        if (mActiveGroupIndex >= 0 && mActiveGroupIndex < mGroupNames.size()) {
            sourceIndices = mGroupToIndices.get(mGroupNames.get(mActiveGroupIndex));
        } else {
            sourceIndices = null;
        }
        List<Integer> filtered = new ArrayList<>();
        if (sourceIndices != null) {
            for (Integer idx : sourceIndices) {
                PlaylistItemMeta ch = mAllChannels.get(idx);
                if (TextUtils.isEmpty(mFilterKeyword)
                        || (ch.title != null && ch.title.toLowerCase().contains(mFilterKeyword))) {
                    filtered.add(idx);
                }
            }
        }
        mChannelAdapter.setChannelIndices(filtered);
    }

    // ==================== Playback Core ====================

    private void switchChannelRelative(int step) {
        if (mAllChannels.isEmpty()) return;
        int nextIdx = (mCurrentChannelIndex + step + mAllChannels.size()) % mAllChannels.size();
        playChannelAt(nextIdx);
    }

    private void playChannelAt(int index) {
        if (mAllChannels.isEmpty()) return;
        final int targetIdx = Math.max(0, Math.min(index, mAllChannels.size() - 1));
        mCurrentChannelIndex = targetIdx;
        final PlaylistItemMeta channel = mAllChannels.get(targetIdx);

        mPrefs.edit().putString(KEY_LAST_LIVE_CHANNEL_URL, channel.url).apply();
        String chNum = String.format(Locale.US, "%03d", targetIdx + 1);
        String title = !TextUtils.isEmpty(channel.title) ? channel.title : ("频道 " + chNum);
        mHandler.removeCallbacks(mHideToastRunnable);
        if (mCenterToastTv != null) {
            mCenterToastTv.setVisibility(View.GONE);
        }
        if (mChannelTitleTv != null) {
            mChannelTitleTv.setText(chNum + "  " + title);
        }
        if (mErrorPill != null) {
            mErrorPill.setVisibility(View.GONE);
        }
        mBufferingSpinner.setVisibility(View.VISIBLE);

        if (mChannelAdapter != null) {
            mChannelAdapter.notifyDataSetChanged();
        }

        TVBoxSourceManager.getInstance(this).resolvePlayableUrl(channel.url, new TVBoxSourceManager.ResolveUrlCallback() {
            @Override
            public void onResolved(String playableUrl) {
                if (mCurrentChannelIndex != targetIdx || isFinishing()) return;
                channel.url = playableUrl;
                mPlayingUrl = playableUrl;
                prepareLiveFSPlayer(playableUrl);
            }
        });
    }

    private void prepareLiveFSPlayer(final String urlStr) {
        final int sessionSeq = ++mPlayerSessionSeq;
        final FSPlayer old = detachPlayerForRelease();
        if (TextUtils.isEmpty(urlStr)) {
            if (old != null && !mReleaseExecutor.isShutdown()) {
                mReleaseExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        stopAndReleaseQuietly(old);
                    }
                });
            }
            return;
        }
        mBufferingSpinner.setVisibility(View.VISIBLE);
        if (!mReleaseExecutor.isShutdown()) {
            mReleaseExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    stopAndReleaseQuietly(old);
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (sessionSeq != mPlayerSessionSeq || isFinishing() || isDestroyed()) {
                                return;
                            }
                            if (mSurfaceRendererBackend != null
                                    && !mSurfaceRendererBackend.equals(mRendererBackend)) {
                                recreateSurfaceView();
                            }
                            startLiveFSPlayerInternal(urlStr);
                        }
                    });
                }
            });
        }
    }

    private void recreateSurfaceView() {
        if (mVideoContainer == null) return;
        int insertIdx = 0;
        ViewGroup.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        if (mSurfaceView != null) {
            mSurfaceView.getHolder().removeCallback(this);
            int idx = mVideoContainer.indexOfChild(mSurfaceView);
            if (idx >= 0) insertIdx = idx;
            if (mSurfaceView.getLayoutParams() != null) {
                lp = mSurfaceView.getLayoutParams();
            }
            mVideoContainer.removeView(mSurfaceView);
        }
        mSurfaceHolder = null;
        mSurfaceRendererBackend = null;
        mSurfaceView = new SurfaceView(this);
        mSurfaceView.getHolder().addCallback(this);
        mVideoContainer.addView(mSurfaceView, insertIdx, lp);
    }

    private void startLiveFSPlayerInternal(String urlStr) {
        mPlayer = new FSPlayer();
        mSurfaceRendererBackend = mRendererBackend;
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "video-renderer", mRendererBackend);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "infbuf", 1);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "packet-buffering", 0);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "analyzeduration", "1000000");
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "fpsprobesize", "0");
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "rw_timeout", "5000000");
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "framedrop", 1);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "video-pictq-size", 6);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "max-fps", 119);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "deinterlace", mDeinterlace ? 1 : 0);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "seg_inherit_options", "ijkapplication");
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "http_persistent", 0);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "max_reload", 1);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "extension_picky", 0);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "reconnect", 1);

        if (mUseMediaCodec) {
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "mediacodec-all-videos", 1);
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "mediacodec-auto-rotate", 1);
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "mediacodec-handle-resolution-change", 1);
        }

        mPlayer.attachHudView(mHudView);
        mPlayer.setShouldShowHudView(mShowHud);

        if (mSurfaceHolder != null && mSurfaceHolder.getSurface() != null && mSurfaceHolder.getSurface().isValid()) {
            mPlayer.setDisplay(mSurfaceHolder);
        }

        mPlayer.setScalingMode(mScalingMode);
        mPlayer.setRotateDegrees(0f, 0f, mRotateZIndex * 90f);

        mPlayer.setOnPreparedListener(new IMediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(IMediaPlayer mp) {
                if (mp != mPlayer) return;
                mIsPrepared = true;
                mBufferingSpinner.setVisibility(View.GONE);
                mErrorPill.setVisibility(View.GONE);
                mPlayer.setScalingMode(mScalingMode);
                mPlayer.setRotateDegrees(0f, 0f, mRotateZIndex * 90f);
                mPlayer.setDeinterlace(mDeinterlace ? 1 : 0);
                if (mIsActivityStarted) {
                    mAutoPausedOnStop = false;
                    mp.start();
                    scheduleControlsAutoHide();
                } else {
                    mAutoPausedOnStop = true;
                }
            }
        });

        mPlayer.setOnInfoListener(new IMediaPlayer.OnInfoListener() {
            @Override
            public boolean onInfo(IMediaPlayer mp, int what, int extra) {
                if (mp != mPlayer) return false;
                if (what == IMediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    mBufferingSpinner.setVisibility(View.VISIBLE);
                } else if (what == IMediaPlayer.MEDIA_INFO_BUFFERING_END
                        || what == IMediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    mBufferingSpinner.setVisibility(View.GONE);
                }
                return false;
            }
        });

        mPlayer.setOnErrorListener(new IMediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(IMediaPlayer mp, int what, int extra) {
                if (mp != mPlayer) return true;
                mBufferingSpinner.setVisibility(View.GONE);
                showPlaybackError("信号连接失败 (" + what + ")");
                return true;
            }
        });

        try {
            mPlayer.setDataSource(urlStr);
            mPlayer.prepareAsync();
        } catch (Exception e) {
            mBufferingSpinner.setVisibility(View.GONE);
            releasePlayer();
            String msg = !TextUtils.isEmpty(e.getMessage()) ? e.getMessage() : e.getClass().getSimpleName();
            showPlaybackError("无法打开直播流：" + msg);
        }
    }

    private FSPlayer detachPlayerForRelease() {
        final FSPlayer old = mPlayer;
        mPlayer = null;
        mIsPrepared = false;
        if (old != null) {
            try {
                old.setOnPreparedListener(null);
                old.setOnInfoListener(null);
                old.setOnErrorListener(null);
                old.setShouldShowHudView(false);
                old.attachHudView(null);
                old.setDisplay(null);
            } catch (Exception ignored) {
            }
        }
        return old;
    }

    private void releasePlayer() {
        mPlayerSessionSeq++;
        final FSPlayer old = detachPlayerForRelease();
        if (old != null && !mReleaseExecutor.isShutdown()) {
            mReleaseExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    stopAndReleaseQuietly(old);
                }
            });
        }
    }

    private static void stopAndReleaseQuietly(FSPlayer player) {
        if (player == null) return;
        try {
            player.stop();
        } catch (Exception ignored) {
        }
        try {
            player.release();
        } catch (Exception ignored) {
        }
    }

    // ==================== Remote Cast ====================

    private void onCastCurrentLiveClicked() {
        scheduleControlsAutoHide();
        RemoteCastHelper.resolveTargetDevice(this, REQ_CAST_SCAN_QR, new RemoteCastHelper.DeviceCallback() {
            @Override
            public void onDeviceChosen(PairedDevice device) {
                pushCurrentLiveToDevice(device);
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CAST_SCAN_QR && resultCode == RESULT_OK && data != null) {
            String qr = data.getStringExtra(QrScanActivity.EXTRA_QR_TEXT);
            if (!TextUtils.isEmpty(qr)) {
                RemoteCastHelper.handleScanResultAndPair(this, qr, new RemoteCastHelper.DeviceCallback() {
                    @Override
                    public void onDeviceChosen(PairedDevice device) {
                        pushCurrentLiveToDevice(device);
                    }
                });
            }
        }
    }

    private void pushCurrentLiveToDevice(final PairedDevice device) {
        if (device == null) return;
        PlaylistItemMeta cur = (mCurrentChannelIndex >= 0 && mCurrentChannelIndex < mAllChannels.size())
                ? mAllChannels.get(mCurrentChannelIndex) : null;
        String currentUrl = !TextUtils.isEmpty(mPlayingUrl)
                ? mPlayingUrl : (cur != null ? cur.url : "");
        if (TextUtils.isEmpty(currentUrl)) {
            Toast.makeText(this, "当前无可推送的直播源", Toast.LENGTH_SHORT).show();
            return;
        }

        List<CastItem> items = new ArrayList<>();
        int startIndex = 0;
        List<Integer> groupIndices = (mActiveGroupIndex >= 0 && mActiveGroupIndex < mGroupNames.size())
                ? mGroupToIndices.get(mGroupNames.get(mActiveGroupIndex)) : null;

        if (groupIndices != null && !groupIndices.isEmpty()) {
            for (Integer idx : groupIndices) {
                if (idx == null || idx < 0 || idx >= mAllChannels.size()) continue;
                PlaylistItemMeta ch = mAllChannels.get(idx);
                if (ch == null) continue;
                String raw = (idx == mCurrentChannelIndex) ? currentUrl : ch.url;
                String castUrl = RemoteCastHelper.toCastableUrl(this, raw, ch.title);
                if (TextUtils.isEmpty(castUrl)) continue;
                if (idx == mCurrentChannelIndex) startIndex = items.size();
                items.add(new CastItem(castUrl, !TextUtils.isEmpty(ch.title) ? ch.title : castUrl,
                        RemoteProtocol.MEDIA_VIDEO, 0, true));
            }
        }
        if (items.isEmpty()) {
            String title = cur != null && !TextUtils.isEmpty(cur.title) ? cur.title : "直播频道";
            String castUrl = RemoteCastHelper.toCastableUrl(this, currentUrl, title);
            if (!TextUtils.isEmpty(castUrl)) {
                items.add(new CastItem(castUrl, title, RemoteProtocol.MEDIA_VIDEO, 0, true));
            }
        }
        if (items.isEmpty()) {
            Toast.makeText(this, "无法生成可推送的直播地址", Toast.LENGTH_SHORT).show();
            return;
        }

        Toast.makeText(this, "正在推送至「" + device.name + "」…", Toast.LENGTH_SHORT).show();
        RemoteCastClient.cast(this, device, items, startIndex, new RemoteCastClient.CastCallback() {
            @Override
            public void onResult(boolean ok, String message) {
                if (isFinishing()) return;
                if (ok) {
                    if (mPlayer != null && mIsPrepared && mPlayer.isPlaying()) {
                        mPlayer.pause();
                    }
                    showCenterToast("已投屏至 " + device.name);
                } else {
                    Toast.makeText(MobileLivePlayerActivity.this,
                            !TextUtils.isEmpty(message) ? message : "推送失败",
                            Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    private void enterPipIfSupported() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            try {
                PictureInPictureParams.Builder b = new PictureInPictureParams.Builder();
                if (mPlayer != null && mPlayer.getVideoWidth() > 0 && mPlayer.getVideoHeight() > 0) {
                    int vw = mPlayer.getVideoWidth();
                    int vh = mPlayer.getVideoHeight();
                    float ratio = (float) vw / (float) vh;
                    if (ratio < 0.42f) {
                        b.setAspectRatio(new Rational(42, 100));
                    } else if (ratio > 2.38f) {
                        b.setAspectRatio(new Rational(238, 100));
                    } else {
                        b.setAspectRatio(new Rational(vw, vh));
                    }
                }
                enterPictureInPictureMode(b.build());
            } catch (Exception ignored) {
            }
        }
    }

    // ==================== Fullscreen Channel & Settings Sheets ====================

    private void showFullscreenChannelSheet() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 14);
        content.setPadding(pad, MobileUiKit.dp(this, 4), pad, MobileUiKit.dp(this, 16));

        TextView title = new TextView(this);
        title.setText("选择直播频道（共 " + mAllChannels.size() + " 台）");
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(title, 16f, 700, true, -0.01f);
        content.addView(title);

        final Dialog[] dlgRef = new Dialog[1];

        // Group strip inside sheet
        HorizontalScrollView gScroll = new HorizontalScrollView(this);
        gScroll.setHorizontalScrollBarEnabled(false);
        final LinearLayout gRow = new LinearLayout(this);
        gRow.setOrientation(LinearLayout.HORIZONTAL);
        gScroll.addView(gRow);
        LinearLayout.LayoutParams gsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gsLp.topMargin = MobileUiKit.dp(this, 10);
        content.addView(gScroll, gsLp);

        final RecyclerView chRecycler = new RecyclerView(this);
        chRecycler.setLayoutManager(new LinearLayoutManager(this));
        final SheetChannelAdapter sheetAdapter = new SheetChannelAdapter(new SheetPick() {
            @Override
            public void onPick(int chIdx) {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                playChannelAt(chIdx);
            }
        });
        chRecycler.setAdapter(sheetAdapter);
        LinearLayout.LayoutParams csLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        csLp.topMargin = MobileUiKit.dp(this, 8);
        content.addView(chRecycler, csLp);

        final int[] sheetGroup = {mActiveGroupIndex};
        final Runnable[] renderSheet = new Runnable[1];
        renderSheet[0] = new Runnable() {
            @Override
            public void run() {
                gRow.removeAllViews();
                for (int i = 0; i < mGroupNames.size(); i++) {
                    final int idx = i;
                    boolean sel = (i == sheetGroup[0]);
                    TextView chip = MobileUiKit.makePillButton(MobileLivePlayerActivity.this, mGroupNames.get(i), false);
                    chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                    chip.setTextColor(sel ? AuraPalette.ON_FOCUS : MobileUiKit.COLOR_TEXT_PRIMARY);
                    chip.setTypeface(sel ? AuraFonts.semiBold(MobileLivePlayerActivity.this)
                            : AuraFonts.medium(MobileLivePlayerActivity.this));
                    chip.setBackground(MobileUiKit.rippleSmooth(
                            sel ? AuraPalette.FOCUS : AuraPalette.FILL,
                            MobileUiKit.dp(MobileLivePlayerActivity.this, 17),
                            sel ? 0x33FFFFFF : AuraPalette.HAIRLINE,
                            MobileUiKit.dp(MobileLivePlayerActivity.this, 1)));
                    chip.setPadding(MobileUiKit.dp(MobileLivePlayerActivity.this, 12),
                            MobileUiKit.dp(MobileLivePlayerActivity.this, 6),
                            MobileUiKit.dp(MobileLivePlayerActivity.this, 12),
                            MobileUiKit.dp(MobileLivePlayerActivity.this, 6));
                    chip.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            sheetGroup[0] = idx;
                            renderSheet[0].run();
                        }
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (i > 0) lp.leftMargin = MobileUiKit.dp(MobileLivePlayerActivity.this, 6);
                    gRow.addView(chip, lp);
                }

                List<Integer> indices = (sheetGroup[0] >= 0 && sheetGroup[0] < mGroupNames.size())
                        ? mGroupToIndices.get(mGroupNames.get(sheetGroup[0])) : null;
                sheetAdapter.setIndices(indices);
            }
        };
        renderSheet[0].run();

        dlgRef[0] = MobileUiKit.createBottomSheetDialog(this, content, 0.84f);
        dlgRef[0].show();
    }

    private interface SheetPick {
        void onPick(int chIdx);
    }

    /** Virtualized channel rows for the fullscreen sheet (handles 500+ channel playlists smoothly). */
    private final class SheetChannelAdapter extends RecyclerView.Adapter<SheetChannelAdapter.VH> {
        private final List<Integer> mRows = new ArrayList<>();
        private final SheetPick mOnPick;

        SheetChannelAdapter(SheetPick onPick) {
            mOnPick = onPick;
        }

        void setIndices(List<Integer> indices) {
            mRows.clear();
            if (indices != null) mRows.addAll(indices);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            TextView row = new TextView(ctx);
            row.setSingleLine(true);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setClickable(true);
            row.setPadding(MobileUiKit.dp(ctx, 12), MobileUiKit.dp(ctx, 10),
                    MobileUiKit.dp(ctx, 12), MobileUiKit.dp(ctx, 10));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = MobileUiKit.dp(ctx, 6);
            row.setLayoutParams(lp);
            return new VH(row);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            final int chIdx = mRows.get(position);
            PlaylistItemMeta ch = mAllChannels.get(chIdx);
            boolean active = (chIdx == mCurrentChannelIndex);
            String num = String.format(Locale.US, "%03d", chIdx + 1);
            TextView row = (TextView) holder.itemView;
            row.setText((active ? "▶  " : "") + num + "  " + ch.title);
            row.setTextColor(active ? MobileUiKit.COLOR_LIVE_CYAN : MobileUiKit.COLOR_TEXT_PRIMARY);
            AuraFonts.apply(row, 13.5f, active ? 600 : 400, false, 0f);
            row.setBackground(MobileUiKit.rippleSmooth(
                    active ? AuraPalette.LIVE_CYAN_SOFT : AuraPalette.FILL,
                    MobileUiKit.dp(MobileLivePlayerActivity.this, 12),
                    active ? AuraPalette.LIVE_CYAN_STROKE : AuraPalette.HAIRLINE,
                    MobileUiKit.dp(MobileLivePlayerActivity.this, 1)));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mOnPick.onPick(chIdx);
                }
            });
        }

        @Override
        public int getItemCount() {
            return mRows.size();
        }

        final class VH extends RecyclerView.ViewHolder {
            VH(View itemView) {
                super(itemView);
            }
        }
    }

    private void showLiveSettingsSheet() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 16);
        content.setPadding(pad, MobileUiKit.dp(this, 4), pad, MobileUiKit.dp(this, 22));

        TextView title = new TextView(this);
        title.setText("直播设置");
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(title, 16.5f, 700, true, -0.01f);
        content.addView(title);

        final Dialog[] dlgRef = new Dialog[1];
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        addSettingGroup(body, "画面铺满模式",
                new String[]{"适应", "填充", "拉伸"},
                mScalingMode,
                new OnPick() {
                    @Override
                    public void onPicked(int idx) {
                        mScalingMode = idx;
                        mPrefs.edit().putInt("picture_fill_mode", idx).apply();
                        if (mPlayer != null) mPlayer.setScalingMode(idx);
                    }
                });

        addSettingGroup(body, "画面旋转",
                new String[]{"0°", "90°", "180°", "270°"},
                mRotateZIndex,
                new OnPick() {
                    @Override
                    public void onPicked(int idx) {
                        mRotateZIndex = idx;
                        if (mPlayer != null) mPlayer.setRotateDegrees(0f, 0f, mRotateZIndex * 90f);
                    }
                });

        addSettingGroup(body, "反交错 (IPTV 去拉丝)",
                new String[]{"关闭", "开启"},
                mDeinterlace ? 1 : 0,
                new OnPick() {
                    @Override
                    public void onPicked(int idx) {
                        mDeinterlace = (idx == 1);
                        mPrefs.edit().putBoolean("deinterlace", mDeinterlace).apply();
                        if (mPlayer != null) mPlayer.setDeinterlace(mDeinterlace ? 1 : 0);
                    }
                });

        addSettingGroup(body, "解码方式（重连生效）",
                new String[]{"硬件解码", "软件解码"},
                mUseMediaCodec ? 0 : 1,
                new OnPick() {
                    @Override
                    public void onPicked(int idx) {
                        mUseMediaCodec = (idx == 0);
                        mPrefs.edit().putBoolean("enable_hw_decode", mUseMediaCodec).apply();
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        if (!TextUtils.isEmpty(mPlayingUrl)) {
                            prepareLiveFSPlayer(mPlayingUrl);
                        } else {
                            playChannelAt(mCurrentChannelIndex);
                        }
                    }
                });

        final String[] renderers = {"opengl", "auto", "vulkan"};
        int rIdx = "auto".equals(mRendererBackend) ? 1 : ("vulkan".equals(mRendererBackend) ? 2 : 0);
        addSettingGroup(body, "渲染后端（重连生效）",
                new String[]{"OpenGL ES", "自动", "Vulkan"},
                rIdx,
                new OnPick() {
                    @Override
                    public void onPicked(int idx) {
                        mRendererBackend = renderers[idx];
                        mPrefs.edit().putString("mobile_video_renderer", mRendererBackend).apply();
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        if (!TextUtils.isEmpty(mPlayingUrl)) {
                            prepareLiveFSPlayer(mPlayingUrl);
                        } else {
                            playChannelAt(mCurrentChannelIndex);
                        }
                    }
                });

        addSettingGroup(body, "调试信息 (HUD)",
                new String[]{"隐藏", "显示"},
                mShowHud ? 1 : 0,
                new OnPick() {
                    @Override
                    public void onPicked(int idx) {
                        mShowHud = (idx == 1);
                        mPrefs.edit().putBoolean("show_hud", mShowHud).apply();
                        mHudView.setVisibility(mShowHud ? View.VISIBLE : View.GONE);
                        if (mPlayer != null) mPlayer.setShouldShowHudView(mShowHud);
                    }
                });

        scroll.addView(body);
        content.addView(scroll);
        dlgRef[0] = MobileUiKit.createBottomSheetDialog(this, content, 0.82f);
        dlgRef[0].show();
    }

    private interface OnPick {
        void onPicked(int idx);
    }

    private void addSettingGroup(LinearLayout parent, String label, String[] options, int activeIdx, final OnPick cb) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        AuraFonts.apply(tv, 12.5f, 500, false, 0f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = MobileUiKit.dp(this, 14);
        parent.addView(tv, tLp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = MobileUiKit.dp(this, 8);

        final TextView[] btns = new TextView[options.length];
        for (int i = 0; i < options.length; i++) {
            final int idx = i;
            boolean sel = (i == activeIdx);
            TextView btn = MobileUiKit.makePillButton(this, options[i], false);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            btn.setTextColor(sel ? AuraPalette.ON_FOCUS : MobileUiKit.COLOR_TEXT_PRIMARY);
            btn.setTypeface(sel ? AuraFonts.semiBold(this) : AuraFonts.medium(this));
            btn.setBackground(MobileUiKit.rippleSmooth(
                    sel ? AuraPalette.FOCUS : AuraPalette.FILL,
                    MobileUiKit.dp(this, 18),
                    sel ? 0x33FFFFFF : AuraPalette.HAIRLINE,
                    MobileUiKit.dp(this, 1)));
            btn.setPadding(MobileUiKit.dp(this, 6), MobileUiKit.dp(this, 9),
                    MobileUiKit.dp(this, 6), MobileUiKit.dp(this, 9));
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    for (int j = 0; j < btns.length; j++) {
                        boolean isSel = (j == idx);
                        btns[j].setTextColor(isSel ? AuraPalette.ON_FOCUS : MobileUiKit.COLOR_TEXT_PRIMARY);
                        btns[j].setTypeface(isSel ? AuraFonts.semiBold(MobileLivePlayerActivity.this)
                                : AuraFonts.medium(MobileLivePlayerActivity.this));
                        btns[j].setBackground(MobileUiKit.rippleSmooth(
                                isSel ? AuraPalette.FOCUS : AuraPalette.FILL,
                                MobileUiKit.dp(MobileLivePlayerActivity.this, 18),
                                isSel ? 0x33FFFFFF : AuraPalette.HAIRLINE,
                                MobileUiKit.dp(MobileLivePlayerActivity.this, 1)
                        ));
                    }
                    cb.onPicked(idx);
                }
            });
            btns[i] = btn;
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) bLp.leftMargin = MobileUiKit.dp(this, 8);
            row.addView(btn, bLp);
        }
        parent.addView(row, rLp);
    }

    @Override
    public void onBackPressed() {
        if (mIsLocked) {
            setControlsVisible(true);
            showCenterToast("屏幕已锁定，点击锁图标解锁");
            return;
        }
        if (MobileUiKit.isLandscape(this)) {
            toggleOrientation();
            return;
        }
        super.onBackPressed();
    }

    // ==================== SurfaceHolder.Callback ====================

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        if (mSurfaceView == null || holder != mSurfaceView.getHolder()) return;
        mSurfaceHolder = holder;
        if (mPlayer != null) {
            mPlayer.setDisplay(holder);
        }
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        if (mSurfaceView == null || holder != mSurfaceView.getHolder()) return;
        mSurfaceHolder = holder;
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        if (mSurfaceView == null || holder != mSurfaceView.getHolder()) return;
        mSurfaceHolder = null;
        if (mPlayer != null) {
            mPlayer.setDisplay(null);
        }
    }

    // ==================== Portrait Channel List Adapter ====================

    private class ChannelListAdapter extends RecyclerView.Adapter<ChannelListAdapter.ChVH> {

        private final List<Integer> mIndices = new ArrayList<>();

        void setChannelIndices(List<Integer> list) {
            mIndices.clear();
            if (list != null) mIndices.addAll(list);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public ChVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClickable(true);
            row.setPadding(MobileUiKit.dp(ctx, 12), MobileUiKit.dp(ctx, 11),
                    MobileUiKit.dp(ctx, 12), MobileUiKit.dp(ctx, 11));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = MobileUiKit.dp(ctx, 6);
            row.setLayoutParams(lp);

            TextView numTv = new TextView(ctx);
            numTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            numTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            numTv.setMinWidth(MobileUiKit.dp(ctx, 34));
            row.addView(numTv);

            ImageView logo = new ImageView(ctx);
            logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 32), MobileUiKit.dp(ctx, 22));
            logoLp.rightMargin = MobileUiKit.dp(ctx, 10);
            row.addView(logo, logoLp);

            TextView nameTv = new TextView(ctx);
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView groupTv = new TextView(ctx);
            AuraFonts.apply(groupTv, 11f, 400, false, 0f);
            groupTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
            LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            gLp.leftMargin = MobileUiKit.dp(ctx, 8);
            row.addView(groupTv, gLp);

            return new ChVH(row, numTv, logo, nameTv, groupTv);
        }

        @Override
        public void onBindViewHolder(@NonNull ChVH holder, int position) {
            final int chIdx = mIndices.get(position);
            PlaylistItemMeta ch = mAllChannels.get(chIdx);
            boolean active = (chIdx == mCurrentChannelIndex);

            holder.numTv.setText(String.format(Locale.US, "%03d", chIdx + 1));
            holder.numTv.setTextColor(active ? MobileUiKit.COLOR_LIVE_CYAN : MobileUiKit.COLOR_TEXT_SECONDARY);

            holder.nameTv.setText(!TextUtils.isEmpty(ch.title) ? ch.title : ("频道 " + (chIdx + 1)));
            holder.nameTv.setTextColor(active ? Color.WHITE : MobileUiKit.COLOR_TEXT_PRIMARY);
            holder.nameTv.setTypeface(active ? AuraFonts.semiBold(MobileLivePlayerActivity.this)
                    : AuraFonts.regular(MobileLivePlayerActivity.this));

            holder.groupTv.setText(!TextUtils.isEmpty(ch.group) ? ch.group : "");

            if (!TextUtils.isEmpty(ch.logo)) {
                holder.logo.setVisibility(View.VISIBLE);
                TVBoxSourceManager.getInstance(MobileLivePlayerActivity.this).loadImage(ch.logo, holder.logo);
            } else {
                holder.logo.setVisibility(View.GONE);
            }

            holder.itemView.setBackground(MobileUiKit.rippleSmooth(
                    active ? AuraPalette.LIVE_CYAN_SOFT : AuraPalette.FILL,
                    MobileUiKit.dp(MobileLivePlayerActivity.this, 13),
                    active ? AuraPalette.LIVE_CYAN_STROKE : AuraPalette.HAIRLINE,
                    MobileUiKit.dp(MobileLivePlayerActivity.this, 1)
            ));

            holder.itemView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    playChannelAt(chIdx);
                }
            });
        }

        @Override
        public int getItemCount() {
            return mIndices.size();
        }

        class ChVH extends RecyclerView.ViewHolder {
            final TextView numTv;
            final ImageView logo;
            final TextView nameTv;
            final TextView groupTv;

            ChVH(View itemView, TextView numTv, ImageView logo, TextView nameTv, TextView groupTv) {
                super(itemView);
                this.numTv = numTv;
                this.logo = logo;
                this.nameTv = nameTv;
                this.groupTv = groupTv;
            }
        }
    }
}
