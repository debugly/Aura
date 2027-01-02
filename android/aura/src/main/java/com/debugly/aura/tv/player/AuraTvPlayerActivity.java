package com.debugly.aura.tv.player;

import android.app.Activity;
import android.app.Dialog;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.CornerPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.debugly.aura.mobile.MobileDownloadManager;
import com.debugly.aura.mobile.MobileDownloadManager.DownloadTask;
import com.debugly.aura.mobile.MobileProfilePanel;
import com.debugly.aura.mobile.MobileUserStore;
import com.debugly.aura.mobile.MobileUserStore.WatchHistoryEntry;
import com.debugly.aura.tv.model.TVBoxModels.PlayEpisode;
import com.debugly.aura.tv.model.TVBoxModels.PlaySource;
import com.debugly.aura.tv.model.TVBoxModels.PlaylistItemMeta;
import com.debugly.aura.tv.source.TVBoxSourceManager;
import com.debugly.aura.tv.ui.TvDownloadEpisodesDialog;
import com.debugly.aura.tv.ui.TvSounds;
import com.debugly.aura.tv.ui.TvUiKit;
import com.debugly.aura.ui.AuraFonts;
import com.debugly.aura.ui.AuraPalette;
import com.debugly.fsplayer.player.FSHudView;
import com.debugly.fsplayer.player.FSPlayer;
import com.debugly.fsplayer.player.FSSubtitlePreference;
import com.debugly.fsplayer.player.FSTimedText;
import com.debugly.fsplayer.player.IMediaPlayer;
import com.debugly.fsplayer.player.misc.FSTrackInfo;
import com.debugly.fsplayer.player.misc.ITrackInfo;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Full-featured Android TV Player (1:1 port of macOS Aura MRRootViewController +
 * MRPlaylistViewController + MRPlayerSettingsViewController).
 */
public class AuraTvPlayerActivity extends Activity implements SurfaceHolder.Callback {

    private static final String TAG = "AuraTvPlayer";
    private static final String PREFS_PLAYER = "aura_tv_player_prefs_v1";
    private static final String PREFS_HISTORY = "aura_tv_playback_history_v1";
    private static final int OSD_AUTO_HIDE_MS = 5500;
    private static final long DPAD_TAP_COMMIT_DELAY_MS = 650L;
    private static final long SEEK_IN_FLIGHT_TIMEOUT_MS = 12_000L;
    private static final long SEEK_COMPLETE_GRACE_MS = 1_800L;

    // Static in-memory playlist transfer so 130+ IPTV channels don't hit Intent binder size limits
    private static List<PlaylistItemMeta> sPendingPlaylist;
    private static int sPendingStartIndex;
    private static boolean sPendingDefaultLive;

    public static void launchWithPlaylist(Context context,
                                          List<PlaylistItemMeta> playlist,
                                          int startIndex,
                                          boolean defaultIsLive) {
        if (defaultIsLive) {
            AuraTvLivePlayerActivity.launchWithLiveList(context, playlist, startIndex);
            return;
        }
        sPendingPlaylist = playlist != null ? new ArrayList<>(playlist) : new ArrayList<PlaylistItemMeta>();
        sPendingStartIndex = startIndex;
        sPendingDefaultLive = false;
        Intent intent = new Intent(context, AuraTvPlayerActivity.class);
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        context.startActivity(intent);
    }

    private static java.lang.ref.WeakReference<AuraTvPlayerActivity> sActiveInstance;

    /** Closes the currently open VOD player (used before a remote cast replaces it). */
    public static void finishActiveInstance() {
        AuraTvPlayerActivity act = sActiveInstance != null ? sActiveInstance.get() : null;
        if (act != null && !act.isFinishing()) {
            act.finish();
        }
        sActiveInstance = null;
    }

    // Core Player & Surface
    private FSPlayer mPlayer;
    private FrameLayout mVideoViewport;
    private ImageView mRetroTvFrameView;
    private SurfaceView mSurfaceView;
    private SurfaceHolder mSurfaceHolder;
    private FSHudView mHudView;
    private TextView mSubtitleOverlay;
    private FrameLayout mBufferingSpinner;
    private TextView mCenterOsdBadge;
    private CenterPlayPauseView mCenterPlayPauseIcon;

    // Top bar
    private LinearLayout mTopBar;
    private TextView mTitleLabel;
    private TextView mRecordBtn;
    private TextView mRetroTvBtn;
    private TextView mFavBtn;
    private TextView mDownloadBtn;
    private TextView mPlaylistToggleBtn;
    private TextView mSettingsToggleBtn;

    // Bottom transport bar (spans full width across sidebar like macOS Aura)
    private LinearLayout mBottomBar;
    private TextView mCurrentTimeLabel;
    private SeekBar mSeekBar;
    private TextView mTotalTimeLabel;
    private TextView mRetryBtn;
    private TextView mSpeedQuickBtn;

    // Right Docked Sidebar (Playlist OR 4-Tab Settings)
    private FrameLayout mSidebarContainer;
    private LinearLayout mPlaylistPanel;
    private TextView mPlaylistCountLabel;
    private TextView mPlaylistSortBtn;
    private RecyclerView mPlaylistRecycler;
    private PlaylistAdapter mPlaylistAdapter;

    private LinearLayout mSettingsPanel;
    private final TextView[] mSettingsTabBtns = new TextView[4];
    private ScrollView mSettingsScroll;
    private LinearLayout mSettingsPageContainer;
    private int mActiveSettingsTab = 0; // 0: 视频, 1: 音频, 2: 字幕, 3: 更多
    private boolean mSuppressSettingsTabFocusSwitch = false;

    // Playlist State
    private final List<PlaylistItemMeta> mRawPlaylist = new ArrayList<>();
    private final List<PlaylistItemMeta> mDisplayPlaylist = new ArrayList<>();
    private int mCurrentIndex = 0;
    private int mPlaybackRequest = 0;
    private TvVodEpisode mPlayingEpisode;
    private boolean mPlayingFromLocalCache = false;
    private long mLastPeriodicHistorySaveMs = 0L;
    private String mPlayingUrl = "";
    private boolean mAlphabeticalSort = false;
    private boolean mIsTouchSeeking = false;
    private boolean mIsDpadSeeking = false;
    private boolean mDpadSeekHadRepeat = false;
    private long mPendingSeekTargetMs = -1L;
    private boolean mSeekInFlight = false;
    private long mInFlightSeekTargetMs = -1L;
    private long mInFlightSeekOriginMs = -1L;
    private long mInFlightSeekStartedMs = 0L;
    private long mSeekCompletedAtMs = 0L;
    private long mSeekRenderedAtMs = 0L;
    private boolean mIsRecording = false;
    private boolean mIsPrepared = false;
    private boolean mIsActivityStarted = false;
    private boolean mAutoPausedOnStop = false;
    private Object mBackInvokedCallback;

    private final MobileUserStore.StoreListener mUserStoreListener = new MobileUserStore.StoreListener() {
        @Override
        public void onUserStoreChanged() {
            updateVodActionButtons();
        }
    };

    private final MobileDownloadManager.DownloadListener mDownloadListener =
            new MobileDownloadManager.DownloadListener() {
                @Override
                public void onDownloadsChanged() {
                    updateVodActionButtons();
                    if (mPlaylistAdapter != null) {
                        mPlaylistAdapter.notifyDataSetChanged();
                    }
                }
            };

    // Player Settings State (persisted in SharedPreferences, mirrors macOS MRCocoaBindingUserDefault)
    private SharedPreferences mPrefs;
    private SharedPreferences mHistoryPrefs;
    private int mAspectRatioMode = 0; // 0: 原始, 1: 4:3, 2: 16:9, 3: 1:1
    private int mScalingMode = FSPlayer.FS_SCALING_MODE_ASPECT_FIT; // 0: 适应, 1: 填充, 2: 拉伸
    private boolean mIs4kDisplay = false;
    private boolean mRetroTvMode = false;
    private int mRotateZIndex = 0; // 0: 0°, 1: 90°, 2: 180°, 3: 270°
    private boolean mFlipHorizontal = false;
    private boolean mFlipVertical = false;
    private boolean mDeinterlace = false;
    private float mPlaybackSpeed = 1.0f;
    private boolean mUseMediaCodec = true;
    private String mRendererBackend = "auto"; // "auto", "opengl", "vulkan"
    private String mSurfaceRendererBackend = null;
    private boolean mAllowHdrDirect = true;
    private float mBrightness = 1.0f;
    private float mContrast = 1.0f;
    private float mSaturation = 1.0f;

    // Audio settings
    private int mAudioChannel = FSPlayer.AUDIO_CHANNEL_STEREO;
    private float mAudioDelay = 0.0f;
    private float mVolumePercent = 100f;

    // Subtitle settings
    private float mSubtitleDelay = 0.0f;
    private float mSubtitleScale = 1.0f;
    private int mSubtitleBottomMarginPt = 15;
    private boolean mSubtitleForceOverride = false;
    private int mSubtitlePrimaryColorAss = 0x00FFFFFF; // white in ASS (0xAABBGGRR)
    private float mSubtitleOutline = 1.5f;

    // More settings
    private boolean mLoopPlay = false;
    private boolean mPlayFromHistory = true;
    private boolean mAccurateSeek = false;
    private boolean mShowHud = false;
    private int mRecordMethod = 0; // 0: 快速录制, 1: 精确录制
    private String mRecordFormat = "mp4";
    private int mSnapshotType = FSPlayer.FS_SNAPSHOT_TYPE_SCREEN;
    private String mSnapshotFormat = "png";
    private int mLogLevel = FSPlayer.IJK_LOG_DEFAULT;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mProgressPoller = new Runnable() {
        @Override
        public void run() {
            updateProgressUI();
            mHandler.postDelayed(this, 500);
        }
    };
    private final Runnable mAutoHideOsdRunnable = new Runnable() {
        @Override
        public void run() {
            if (mPlayer != null && mPlayer.isPlaying()
                    && !mIsTouchSeeking && !mIsDpadSeeking
                    && mSidebarContainer.getVisibility() != View.VISIBLE) {
                setOsdVisible(false);
            }
        }
    };
    private final Runnable mCommitDpadSeekRunnable = new Runnable() {
        @Override
        public void run() {
            commitPendingDpadSeek();
        }
    };
    private final Runnable mHideCenterBadgeRunnable = new Runnable() {
        @Override
        public void run() {
            if (mCenterOsdBadge != null) {
                mCenterOsdBadge.setVisibility(View.GONE);
            }
        }
    };
    private final Runnable mHideCenterPlayPauseRunnable = new Runnable() {
        @Override
        public void run() {
            if (mCenterPlayPauseIcon != null) {
                mCenterPlayPauseIcon.animate()
                        .alpha(0f)
                        .setDuration(180)
                        .withEndAction(new Runnable() {
                            @Override
                            public void run() {
                                if (mCenterPlayPauseIcon != null) {
                                    mCenterPlayPauseIcon.setVisibility(View.GONE);
                                }
                            }
                        })
                        .start();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sActiveInstance = new java.lang.ref.WeakReference<>(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(
                WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        );

        mPrefs = getSharedPreferences(PREFS_PLAYER, Context.MODE_PRIVATE);
        mHistoryPrefs = getSharedPreferences(PREFS_HISTORY, Context.MODE_PRIVATE);
        mIs4kDisplay = TvRetroFrameHelper.is4kDisplay(this);
        loadPersistedPreferences();

        FSPlayer.loadLibrariesOnce(null);
        FSPlayer.native_setLogLevel(mLogLevel);
        TvSounds.init(this);

        setupUI();
        registerPredictiveBackHandler();
        initPlaylistFromIntentOrMemory();
    }

    private void loadPersistedPreferences() {
        mAspectRatioMode = mPrefs.getInt("picture_wh_ratio", 0);
        mScalingMode = mPrefs.getInt("picture_fill_mode", FSPlayer.FS_SCALING_MODE_ASPECT_FIT);
        mRetroTvMode = mIs4kDisplay && mPrefs.getBoolean(TvRetroFrameHelper.PREF_KEY_RETRO_TV_MODE, false);
        mUseMediaCodec = mPrefs.getBoolean("enable_hw_decode", true);
        mRendererBackend = mPrefs.getString("video_renderer", "auto");
        mAllowHdrDirect = mPrefs.getBoolean("allow_hdr_direct", true);
        mDeinterlace = mPrefs.getBoolean("deinterlace", false);
        mBrightness = mPrefs.getFloat("color_brightness", 1.0f);
        mContrast = mPrefs.getFloat("color_contrast", 1.0f);
        mSaturation = mPrefs.getFloat("color_saturation", 1.0f);
        mSubtitleScale = mPrefs.getFloat("subtitle_scale", 1.0f);
        mSubtitleBottomMarginPt = mPrefs.getInt("subtitle_bottom_margin", 15);
        mSubtitleForceOverride = mPrefs.getBoolean("subtitle_force_override", false);
        mSubtitlePrimaryColorAss = mPrefs.getInt("subtitle_primary_color_ass", 0x00FFFFFF);
        mSubtitleOutline = mPrefs.getFloat("subtitle_outline", 1.5f);
        mLoopPlay = mPrefs.getBoolean("loop_play", false);
        mPlayFromHistory = mPrefs.getBoolean("play_from_history", true);
        mAccurateSeek = mPrefs.getBoolean("accurate_seek", false);
        mShowHud = mPrefs.getBoolean("show_hud", false);
        mRecordMethod = mPrefs.getInt("record_method", 0);
        mRecordFormat = mPrefs.getString("record_format", "mp4");
        mSnapshotType = mPrefs.getInt("snapshot_type", FSPlayer.FS_SNAPSHOT_TYPE_SCREEN);
        mSnapshotFormat = mPrefs.getString("snapshot_format", "png");
        mLogLevel = mPrefs.getInt("log_level", FSPlayer.IJK_LOG_DEFAULT);
        mAlphabeticalSort = mPrefs.getBoolean("playlist_sort_az", false);
    }

    private void resetAllPreferences() {
        mPrefs.edit().clear().apply();
        mAspectRatioMode = 0;
        mScalingMode = FSPlayer.FS_SCALING_MODE_ASPECT_FIT;
        mRetroTvMode = false;
        updateRetroTvButtonUi();
        mRotateZIndex = 0;
        mFlipHorizontal = false;
        mFlipVertical = false;
        mDeinterlace = false;
        mPlaybackSpeed = 1.0f;
        mUseMediaCodec = true;
        mRendererBackend = "auto";
        mAllowHdrDirect = true;
        mBrightness = 1.0f;
        mContrast = 1.0f;
        mSaturation = 1.0f;
        mAudioChannel = FSPlayer.AUDIO_CHANNEL_STEREO;
        mAudioDelay = 0.0f;
        mVolumePercent = 100f;
        mSubtitleDelay = 0.0f;
        mSubtitleScale = 1.0f;
        mSubtitleBottomMarginPt = 15;
        mSubtitleForceOverride = false;
        mSubtitlePrimaryColorAss = 0x00FFFFFF;
        mSubtitleOutline = 1.5f;
        mLoopPlay = false;
        mPlayFromHistory = true;
        mAccurateSeek = false;
        mShowHud = false;
        mRecordMethod = 0;
        mRecordFormat = "mp4";
        mSnapshotType = FSPlayer.FS_SNAPSHOT_TYPE_SCREEN;
        mSnapshotFormat = "png";
        mLogLevel = FSPlayer.IJK_LOG_DEFAULT;

        applyAllLivePlayerSettings();
        buildActiveSettingsPage();
        showCenterBadge("已恢复全部默认播放设置");
    }

    // ==================== UI Layout Construction ====================

    private void setupUI() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        // 1. Full-width Video Viewport (remains full width behind docked sidebar like macOS Aura!)
        mVideoViewport = new FrameLayout(this);
        mVideoViewport.setBackgroundColor(Color.BLACK);
        mRetroTvFrameView = TvRetroFrameHelper.createFrameView(this);
        mVideoViewport.addView(mRetroTvFrameView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));
        mSurfaceView = new SurfaceView(this);
        mSurfaceView.getHolder().addCallback(this);
        mVideoViewport.addView(mSurfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
        ));
        mVideoViewport.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if ((right - left) != (oldRight - oldLeft)
                        || (bottom - top) != (oldBottom - oldTop)) {
                    applyVideoViewportLayout();
                }
            }
        });
        root.addView(mVideoViewport, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 2. Subtitle TimedText Overlay
        mSubtitleOverlay = new TextView(this);
        mSubtitleOverlay.setTextColor(Color.WHITE);
        mSubtitleOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        mSubtitleOverlay.setShadowLayer(4f, 0f, 2f, Color.BLACK);
        mSubtitleOverlay.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams subLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        subLp.bottomMargin = TvUiKit.dp(this, 86);
        subLp.leftMargin = TvUiKit.dp(this, 60);
        subLp.rightMargin = TvUiKit.dp(this, 60);
        root.addView(mSubtitleOverlay, subLp);

        // 3. HUD Statistics Card (top-left/right below top bar)
        mHudView = new FSHudView(this);
        mHudView.setFocusable(false);
        mHudView.setFocusableInTouchMode(false);
        mHudView.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        mHudView.setVisibility(mShowHud ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
                TvUiKit.dp(this, 310), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        hudLp.topMargin = TvUiKit.dp(this, 68);
        hudLp.leftMargin = TvUiKit.dp(this, 20);
        root.addView(mHudView, hudLp);

        // 4. Buffering Spinner (Liquid Glass pill) & Center Feedback Badge
        mBufferingSpinner = TvUiKit.makeGlassSpinnerPill(this);
        mBufferingSpinner.setVisibility(View.GONE);
        root.addView(mBufferingSpinner);

        mCenterOsdBadge = new TextView(this);
        mCenterOsdBadge.setTextColor(Color.WHITE);
        mCenterOsdBadge.setGravity(Gravity.CENTER);
        int cPadH = TvUiKit.dp(this, 20);
        int cPadV = TvUiKit.dp(this, 10);
        mCenterOsdBadge.setPadding(cPadH, cPadV, cPadH, cPadV);
        mCenterOsdBadge.setBackground(TvUiKit.glassPanel(this, mCenterOsdBadge, 16f, true, true));
        AuraFonts.apply(mCenterOsdBadge, 15.5f, 600, false, 0f);
        mCenterOsdBadge.setVisibility(View.GONE);
        root.addView(mCenterOsdBadge, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        mCenterPlayPauseIcon = new CenterPlayPauseView(this);
        mCenterPlayPauseIcon.setVisibility(View.GONE);
        int centerIconSize = TvUiKit.dp(this, 76);
        root.addView(mCenterPlayPauseIcon, new FrameLayout.LayoutParams(
                centerIconSize, centerIconSize, Gravity.CENTER));

        // 5. Top Title & Quick Actions Bar
        mTopBar = new LinearLayout(this);
        mTopBar.setOrientation(LinearLayout.HORIZONTAL);
        mTopBar.setGravity(Gravity.CENTER_VERTICAL);
        mTopBar.setClipChildren(false);
        mTopBar.setClipToPadding(false);
        mTopBar.setBackground(TvUiKit.verticalGradient(
                0xD9000000,
                0x00000000,
                0f
        ));
        int tPadH = TvUiKit.dp(this, 26);
        int tPadV = TvUiKit.dp(this, 16);
        mTopBar.setPadding(tPadH, tPadV, tPadH, TvUiKit.dp(this, 20));

        mTitleLabel = new TextView(this);
        mTitleLabel.setText("Aura Player");
        mTitleLabel.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(mTitleLabel, 17.5f, 600, true, -0.01f);
        mTitleLabel.setSingleLine(true);
        mTitleLabel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.rightMargin = TvUiKit.dp(this, 12);
        mTopBar.addView(mTitleLabel, titleLp);

        mFavBtn = TvUiKit.makeActionButton(this, "☆ 收藏", false);
        mFavBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams favLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        favLp.rightMargin = TvUiKit.dp(this, 8);
        mFavBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleCurrentVodFavorite();
            }
        });
        mTopBar.addView(mFavBtn, favLp);

        mDownloadBtn = TvUiKit.makeActionButton(this, "↓ 离线", false);
        mDownloadBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams dlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlLp.rightMargin = TvUiKit.dp(this, 8);
        mDownloadBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openVodDownloadDialog();
            }
        });
        mTopBar.addView(mDownloadBtn, dlLp);

        TextView snapBtn = TvUiKit.makeActionButton(this, "截图", false);
        snapBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                captureSnapshot();
            }
        });
        mTopBar.addView(snapBtn);

        mRecordBtn = TvUiKit.makeActionButton(this, "● 录制", false);
        LinearLayout.LayoutParams recLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        recLp.leftMargin = TvUiKit.dp(this, 8);
        mRecordBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleRecording();
            }
        });
        mTopBar.addView(mRecordBtn, recLp);

        if (mIs4kDisplay) {
            mRetroTvBtn = TvUiKit.makeActionButton(this, "复古电视", false);
            LinearLayout.LayoutParams retroLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            retroLp.leftMargin = TvUiKit.dp(this, 8);
            mRetroTvBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleRetroTvMode();
                }
            });
            updateRetroTvButtonUi();
            mTopBar.addView(mRetroTvBtn, retroLp);
        }

        if (isPictureInPictureSupported()) {
            TextView pipBtn = TvUiKit.makeActionButton(this, "画中画", false);
            LinearLayout.LayoutParams pipLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pipLp.leftMargin = TvUiKit.dp(this, 8);
            pipBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    enterPipMode();
                }
            });
            mTopBar.addView(pipBtn, pipLp);
        }

        root.addView(mTopBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // 6. Right Floating Liquid Glass Sidebar (sits between top bar and bottom transport bar)
        mSidebarContainer = new FrameLayout(this);
        mSidebarContainer.setBackground(TvUiKit.glassPanel(this, mSidebarContainer, 22f, true, true));
        mSidebarContainer.setClipChildren(false);
        mSidebarContainer.setClipToPadding(false);
        mSidebarContainer.setVisibility(View.GONE);

        buildPlaylistSidebarPanel();
        buildSettingsSidebarPanel();

        mSidebarContainer.addView(mPlaylistPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mSidebarContainer.addView(mSettingsPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout.LayoutParams sideLp = new FrameLayout.LayoutParams(
                TvUiKit.dp(this, 368), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        sideLp.rightMargin = TvUiKit.dp(this, 16);
        sideLp.topMargin = TvUiKit.dp(this, 60);
        sideLp.bottomMargin = TvUiKit.dp(this, 96);
        root.addView(mSidebarContainer, sideLp);

        // 7. Full-Width Bottom Transport Bar (spans across the entire bottom, including sidebar!)
        mBottomBar = new LinearLayout(this);
        mBottomBar.setOrientation(LinearLayout.VERTICAL);
        mBottomBar.setClipChildren(false);
        mBottomBar.setClipToPadding(false);
        mBottomBar.setBackground(TvUiKit.verticalGradient(
                0x00000000,
                0xE6000000,
                0f
        ));
        int bPadH = TvUiKit.dp(this, 24);
        mBottomBar.setPadding(bPadH, TvUiKit.dp(this, 12), bPadH, TvUiKit.dp(this, 16));

        // Seek row
        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        seekRow.setClipChildren(false);
        seekRow.setClipToPadding(false);

        mCurrentTimeLabel = new TextView(this);
        mCurrentTimeLabel.setText("00:00");
        mCurrentTimeLabel.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        mCurrentTimeLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        seekRow.addView(mCurrentTimeLabel);

        mSeekBar = new SeekBar(this);
        mSeekBar.setMax(1000);
        mSeekBar.setFocusable(true);
        TvUiKit.stylePlayerSeekBar(this, mSeekBar, 10);
        mSeekBar.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        stepDpadSeek(keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1, event.getRepeatCount());
                        return true;
                    }
                    if (event.getAction() == KeyEvent.ACTION_UP) {
                        onDpadSeekKeyUp();
                        return true;
                    }
                    return true;
                }
                if (event.getAction() == KeyEvent.ACTION_DOWN
                        && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
                    if (mIsDpadSeeking) {
                        commitPendingDpadSeek();
                    } else {
                        togglePlayPause();
                    }
                    return true;
                }
                return false;
            }
        });
        mSeekBar.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                if (!hasFocus && mIsDpadSeeking) {
                    commitPendingDpadSeek();
                }
            }
        });
        mSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && mPlayer != null) {
                    long dur = mPlayer.getDuration();
                    if (dur > 0) {
                        long pos = dur * progress / 1000L;
                        mCurrentTimeLabel.setText(formatTime(pos));
                        showCenterBadge(formatTime(pos) + " / " + formatTime(dur));
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                if (mIsDpadSeeking) {
                    mHandler.removeCallbacks(mCommitDpadSeekRunnable);
                    mIsDpadSeeking = false;
                    mDpadSeekHadRepeat = false;
                    mPendingSeekTargetMs = -1L;
                }
                mIsTouchSeeking = true;
                mHandler.removeCallbacks(mAutoHideOsdRunnable);
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                mIsTouchSeeking = false;
                if (mPlayer != null) {
                    long dur = mPlayer.getDuration();
                    if (dur > 0) {
                        long target = dur * seekBar.getProgress() / 1000L;
                        performSeekTo(target);
                    }
                }
                scheduleOsdAutoHide();
            }
        });
        LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        seekLp.leftMargin = TvUiKit.dp(this, 10);
        seekLp.rightMargin = TvUiKit.dp(this, 10);
        seekRow.addView(mSeekBar, seekLp);

        mTotalTimeLabel = new TextView(this);
        mTotalTimeLabel.setText("00:00");
        mTotalTimeLabel.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        mTotalTimeLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        seekRow.addView(mTotalTimeLabel);

        mBottomBar.addView(seekRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Transport Buttons Row
        LinearLayout ctrlRow = new LinearLayout(this);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        ctrlRow.setGravity(Gravity.CENTER_VERTICAL);
        ctrlRow.setClipChildren(false);
        ctrlRow.setClipToPadding(false);
        LinearLayout.LayoutParams ctrlRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ctrlRowLp.topMargin = TvUiKit.dp(this, 6);

        int ctrlGap = TvUiKit.dp(this, 6);
        mRetryBtn = makeTransportButton("↻ 重播", false);
        mRetryBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                retryCurrent();
            }
        });
        ctrlRow.addView(mRetryBtn);

        ctrlRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        mSpeedQuickBtn = makeTransportButton("倍速 1.0x", false);
        LinearLayout.LayoutParams speedLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        speedLp.leftMargin = ctrlGap;
        mSpeedQuickBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cyclePlaybackSpeed();
            }
        });
        ctrlRow.addView(mSpeedQuickBtn, speedLp);

        mPlaylistToggleBtn = makeTransportButton("选集 / 列表", false);
        LinearLayout.LayoutParams plLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plLp.leftMargin = ctrlGap;
        mPlaylistToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSidebar(true);
            }
        });
        ctrlRow.addView(mPlaylistToggleBtn, plLp);

        mSettingsToggleBtn = makeTransportButton("设置", false);
        LinearLayout.LayoutParams setLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        setLp.leftMargin = ctrlGap;
        mSettingsToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSidebar(false);
            }
        });
        ctrlRow.addView(mSettingsToggleBtn, setLp);

        mBottomBar.addView(ctrlRow, ctrlRowLp);
        root.addView(mBottomBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        // Tap video viewport to toggle OSD
        mVideoViewport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mSidebarContainer.getVisibility() == View.VISIBLE) {
                    closeSidebar();
                } else {
                    setOsdVisible(mBottomBar.getVisibility() != View.VISIBLE);
                }
            }
        });

        setContentView(root);
    }

    private TextView makeTransportButton(String text, boolean isPrimary) {
        TextView btn = TvUiKit.makeActionButton(this, text, isPrimary);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        int padH = TvUiKit.dp(this, 10);
        int padV = TvUiKit.dp(this, 6);
        btn.setPadding(padH, padV, padH, padV);
        return btn;
    }

    // ==================== Docked Playlist Sidebar (1:1 port of MRPlaylistViewController) ====================

    private void buildPlaylistSidebarPanel() {
        mPlaylistPanel = new LinearLayout(this);
        mPlaylistPanel.setOrientation(LinearLayout.VERTICAL);
        int padH = TvUiKit.dp(this, 8);
        mPlaylistPanel.setPadding(padH, TvUiKit.dp(this, 12), padH, TvUiKit.dp(this, 12));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);
        header.setPadding(TvUiKit.dp(this, 6), TvUiKit.dp(this, 4), TvUiKit.dp(this, 6), TvUiKit.dp(this, 4));

        TextView title = new TextView(this);
        title.setText("播放列表");
        title.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTypeface(AuraFonts.semiBold(this));
        header.addView(title);

        mPlaylistCountLabel = new TextView(this);
        mPlaylistCountLabel.setTextColor(TvUiKit.COLOR_ACCENT_BRIGHT);
        mPlaylistCountLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mPlaylistCountLabel.setTypeface(AuraFonts.medium(this));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.leftMargin = TvUiKit.dp(this, 8);
        header.addView(mPlaylistCountLabel, cLp);

        header.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        mPlaylistSortBtn = TvUiKit.makeActionButton(this, mAlphabeticalSort ? "排序: A-Z" : "排序: 默认", mAlphabeticalSort);
        mPlaylistSortBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mAlphabeticalSort = !mAlphabeticalSort;
                mPrefs.edit().putBoolean("playlist_sort_az", mAlphabeticalSort).apply();
                mPlaylistSortBtn.setText(mAlphabeticalSort ? "排序: A-Z" : "排序: 默认");
                rebuildDisplayPlaylist();
            }
        });
        header.addView(mPlaylistSortBtn);

        mPlaylistPanel.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View div = new View(this);
        div.setBackgroundColor(AuraPalette.DIVIDER);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(this, 1));
        divLp.topMargin = TvUiKit.dp(this, 8);
        divLp.bottomMargin = TvUiKit.dp(this, 6);
        mPlaylistPanel.addView(div, divLp);

        mPlaylistRecycler = new RecyclerView(this);
        mPlaylistRecycler.setClipChildren(true);
        mPlaylistRecycler.setClipToPadding(false);
        int listPad = TvUiKit.dp(this, 6);
        mPlaylistRecycler.setPadding(listPad, listPad, listPad, listPad);
        mPlaylistRecycler.setLayoutManager(new LinearLayoutManager(this));
        mPlaylistAdapter = new PlaylistAdapter();
        mPlaylistRecycler.setAdapter(mPlaylistAdapter);
        mPlaylistPanel.addView(mPlaylistRecycler, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    // ==================== Docked 4-Tab Settings Sidebar (1:1 port of MRPlayerSettingsViewController) ====================

    private void buildSettingsSidebarPanel() {
        mSettingsPanel = new LinearLayout(this);
        mSettingsPanel.setOrientation(LinearLayout.VERTICAL);

        // Top Segmented 4-Tab Bar: 视频 | 音频 | 字幕 | 更多
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setClipChildren(false);
        tabBar.setClipToPadding(false);
        int tbPad = TvUiKit.dp(this, 4);
        tabBar.setPadding(tbPad, tbPad, tbPad, tbPad);
        tabBar.setBackground(TvUiKit.smoothRect(AuraPalette.FILL, TvUiKit.dp(this, 13), 0, 0f));

        String[] tabTitles = new String[]{"视频", "音频", "字幕", "更多"};
        for (int i = 0; i < 4; i++) {
            final int tabIdx = i;
            TextView tabBtn = TvUiKit.makeActionButton(this, tabTitles[i], i == mActiveSettingsTab);
            tabBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tabBtn.setPadding(0, TvUiKit.dp(this, 7), 0, TvUiKit.dp(this, 7));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                lp.leftMargin = TvUiKit.dp(this, 4);
            }
            tabBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (mActiveSettingsTab != tabIdx) {
                        switchSettingsTab(tabIdx);
                    }
                }
            });
            tabBar.addView(tabBtn, lp);
            mSettingsTabBtns[i] = tabBtn;
        }
        LinearLayout.LayoutParams tabBarLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabBarLp.leftMargin = TvUiKit.dp(this, 12);
        tabBarLp.rightMargin = TvUiKit.dp(this, 12);
        tabBarLp.topMargin = TvUiKit.dp(this, 12);
        tabBarLp.bottomMargin = TvUiKit.dp(this, 10);
        mSettingsPanel.addView(tabBar, tabBarLp);

        View div = new View(this);
        div.setBackgroundColor(AuraPalette.DIVIDER);
        mSettingsPanel.addView(div, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(this, 1)));

        final int scrollFocusMarginPx = TvUiKit.dp(this, 10);
        mSettingsScroll = new ScrollView(this) {
            @Override
            protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect rect) {
                if (rect != null) {
                    android.graphics.Rect expanded = new android.graphics.Rect(rect);
                    expanded.top = Math.max(0, expanded.top - scrollFocusMarginPx);
                    expanded.bottom = expanded.bottom + scrollFocusMarginPx;
                    return super.computeScrollDeltaToGetChildRectOnScreen(expanded);
                }
                return super.computeScrollDeltaToGetChildRectOnScreen(rect);
            }
        };
        mSettingsScroll.setClipChildren(true);
        mSettingsScroll.setClipToPadding(false);
        mSettingsPageContainer = new LinearLayout(this);
        mSettingsPageContainer.setOrientation(LinearLayout.VERTICAL);
        mSettingsPageContainer.setClipChildren(false);
        mSettingsPageContainer.setClipToPadding(false);
        int cPad = TvUiKit.dp(this, 14);
        mSettingsPageContainer.setPadding(cPad, cPad, cPad, cPad);
        mSettingsScroll.addView(mSettingsPageContainer);

        mSettingsPanel.addView(mSettingsScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void switchSettingsTab(int tabIdx) {
        boolean tabChanged = (mActiveSettingsTab != tabIdx);
        mActiveSettingsTab = tabIdx;
        String[] tabTitles = new String[]{"视频", "音频", "字幕", "更多"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            boolean active = (i == mActiveSettingsTab);
            TextView btn = mSettingsTabBtns[i];
            btn.setText(tabTitles[i]);
            btn.setTypeface(active ? AuraFonts.semiBold(this) : AuraFonts.medium(this));
            TvUiKit.bindTvWhitePlateFocus(
                    btn,
                    active ? AuraPalette.FILL_STRONG : Color.TRANSPARENT,
                    active ? AuraPalette.HAIRLINE_STRONG : Color.TRANSPARENT,
                    active ? AuraPalette.LABEL : AuraPalette.SECONDARY_LABEL,
                    10f,
                    1.03f,
                    new Runnable() {
                        @Override
                        public void run() {
                            if (!mSuppressSettingsTabFocusSwitch && mActiveSettingsTab != idx) {
                                switchSettingsTab(idx);
                            }
                        }
                    }
            );
        }
        if (tabChanged && mSettingsScroll != null) {
            mSettingsScroll.scrollTo(0, 0);
        }
        buildActiveSettingsPage();
    }

    private void buildActiveSettingsPage() {
        final String focusKey = captureSettingsFocusKey(mSettingsPageContainer);
        final int scrollY = mSettingsScroll.getScrollY();
        rebuildSettingsViews();
        restoreSettingsFocus(mSettingsPageContainer, mSettingsScroll, focusKey, scrollY);
    }

    private void rebuildSettingsViews() {
        mSettingsPageContainer.removeAllViews();
        switch (mActiveSettingsTab) {
            case 0:
                populateVideoSettingsTab();
                break;
            case 1:
                populateAudioSettingsTab();
                break;
            case 2:
                populateSubtitleSettingsTab();
                break;
            case 3:
                populateMoreSettingsTab();
                break;
        }
    }

    // ---------- Tab 1: 视频 (Video Settings) ----------

    private void populateVideoSettingsTab() {
        // 1. 视频轨道选择
        LinearLayout trackCard = createSettingsCard("轨道设置", null, null);
        addTrackSelectorRows(trackCard, ITrackInfo.MEDIA_TRACK_TYPE_VIDEO, "视轨");
        mSettingsPageContainer.addView(trackCard);

        // 2. 画面调节 (比例 / 适应模式 / 旋转 / 水平翻转 / 垂直翻转 / 反交错)
        LinearLayout picCard = createSettingsCard("画面调节", null, null);
        addOptionButtonsRow(
                picCard,
                "画面比例",
                new String[]{"原始", "4:3", "16:9", "1:1"},
                mAspectRatioMode,
                new OnOptionSelected() {
                    @Override
                    public void onSelect(int index) {
                        mAspectRatioMode = index;
                        mPrefs.edit().putInt("picture_wh_ratio", index).apply();
                        applyVideoViewportLayout();
                        buildActiveSettingsPage();
                    }
                }
        );
        addOptionButtonsRow(
                picCard,
                "适应模式",
                new String[]{"适应", "填充", "拉伸"},
                mScalingMode,
                new OnOptionSelected() {
                    @Override
                    public void onSelect(int index) {
                        mScalingMode = index;
                        mPrefs.edit().putInt("picture_fill_mode", index).apply();
                        if (mPlayer != null) {
                            mPlayer.setScalingMode(mScalingMode);
                        }
                        buildActiveSettingsPage();
                    }
                }
        );
        if (mIs4kDisplay) {
            addToggleRow(picCard, "复古电视模式（4K 专属）", mRetroTvMode, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleRetroTvMode();
                    buildActiveSettingsPage();
                }
            });
        }
        addOptionButtonsRow(
                picCard,
                "画面旋转",
                new String[]{"0°", "90°", "180°", "270°"},
                mRotateZIndex,
                new OnOptionSelected() {
                    @Override
                    public void onSelect(int index) {
                        mRotateZIndex = index;
                        applyRotationAndFlip();
                        buildActiveSettingsPage();
                    }
                }
        );
        addToggleRow(picCard, "水平翻转", mFlipHorizontal, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mFlipHorizontal = !mFlipHorizontal;
                applyRotationAndFlip();
                buildActiveSettingsPage();
            }
        });
        addToggleRow(picCard, "垂直翻转", mFlipVertical, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mFlipVertical = !mFlipVertical;
                applyRotationAndFlip();
                buildActiveSettingsPage();
            }
        });
        addToggleRow(picCard, "反交错 (Deinterlace)", mDeinterlace, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mDeinterlace = !mDeinterlace;
                mPrefs.edit().putBoolean("deinterlace", mDeinterlace).apply();
                if (mPlayer != null) {
                    mPlayer.setDeinterlace(mDeinterlace ? 1 : 0);
                }
                buildActiveSettingsPage();
            }
        });
        mSettingsPageContainer.addView(picCard);

        // 3. 倍速调节
        final float[] speeds = new float[]{0.5f, 0.8f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f};
        String[] speedLabels = new String[]{"0.5x", "0.8x", "1.0x", "1.25x", "1.5x", "2.0x", "3.0x"};
        int activeSpeedIdx = 2;
        for (int i = 0; i < speeds.length; i++) {
            if (Math.abs(mPlaybackSpeed - speeds[i]) < 0.03f) {
                activeSpeedIdx = i;
                break;
            }
        }
        LinearLayout speedCard = createSettingsCard("倍速调节", "重置 1x", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setPlaybackSpeed(1.0f);
                buildActiveSettingsPage();
            }
        });
        addOptionButtonsRow(speedCard, "播放倍速", speedLabels, activeSpeedIdx, new OnOptionSelected() {
            @Override
            public void onSelect(int index) {
                setPlaybackSpeed(speeds[index]);
                buildActiveSettingsPage();
            }
        });
        mSettingsPageContainer.addView(speedCard);

        // 4. 解码与渲染
        LinearLayout decCard = createSettingsCard("解码与渲染", null, null);
        addToggleRow(decCard, "MediaCodec 硬件解码", mUseMediaCodec, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mUseMediaCodec = !mUseMediaCodec;
                mPrefs.edit().putBoolean("enable_hw_decode", mUseMediaCodec).apply();
                showCenterBadge((mUseMediaCodec ? "已开启硬解" : "已切换软解") + "（重播生效）");
                buildActiveSettingsPage();
            }
        });
        final String[] renderers = new String[]{"auto", "opengl", "vulkan"};
        int rIdx = "opengl".equals(mRendererBackend) ? 1 : ("vulkan".equals(mRendererBackend) ? 2 : 0);
        addOptionButtonsRow(
                decCard,
                "渲染引擎",
                new String[]{"自动", "OpenGL ES", "Vulkan"},
                rIdx,
                new OnOptionSelected() {
                    @Override
                    public void onSelect(int index) {
                        mRendererBackend = renderers[index];
                        mPrefs.edit().putString("video_renderer", mRendererBackend).apply();
                        showCenterBadge("渲染引擎：" + mRendererBackend + "（重播生效）");
                        buildActiveSettingsPage();
                    }
                }
        );
        addToggleRow(decCard, "HDR 直显 / 色调映射", mAllowHdrDirect, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mAllowHdrDirect = !mAllowHdrDirect;
                mPrefs.edit().putBoolean("allow_hdr_direct", mAllowHdrDirect).apply();
                if (mPlayer != null) {
                    mPlayer.setAllowHDRDirectDisplay(mAllowHdrDirect);
                }
                buildActiveSettingsPage();
            }
        });
        mSettingsPageContainer.addView(decCard);

        // 5. 色彩调节 (亮度 / 对比度 / 饱和度)
        LinearLayout colorCard = createSettingsCard("色彩调节", "全部重置", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mBrightness = 1.0f;
                mContrast = 1.0f;
                mSaturation = 1.0f;
                mPrefs.edit()
                        .putFloat("color_brightness", 1.0f)
                        .putFloat("color_contrast", 1.0f)
                        .putFloat("color_saturation", 1.0f)
                        .apply();
                if (mPlayer != null) {
                    mPlayer.setColorPreference(mBrightness, mSaturation, mContrast);
                }
                buildActiveSettingsPage();
            }
        });
        addStepperRow(colorCard, "画面亮度", String.format(Locale.US, "%.2f", mBrightness),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mBrightness = clamp(mBrightness - 0.05f, 0.5f, 1.5f);
                        saveAndApplyColors();
                    }
                },
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mBrightness = clamp(mBrightness + 0.05f, 0.5f, 1.5f);
                        saveAndApplyColors();
                    }
                });
        addStepperRow(colorCard, "画面对比度", String.format(Locale.US, "%.2f", mContrast),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mContrast = clamp(mContrast - 0.05f, 0.5f, 1.5f);
                        saveAndApplyColors();
                    }
                },
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mContrast = clamp(mContrast + 0.05f, 0.5f, 1.5f);
                        saveAndApplyColors();
                    }
                });
        addStepperRow(colorCard, "画面饱和度", String.format(Locale.US, "%.2f", mSaturation),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mSaturation = clamp(mSaturation - 0.05f, 0.5f, 1.5f);
                        saveAndApplyColors();
                    }
                },
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mSaturation = clamp(mSaturation + 0.05f, 0.5f, 1.5f);
                        saveAndApplyColors();
                    }
                });
        mSettingsPageContainer.addView(colorCard);
    }

    private void saveAndApplyColors() {
        mPrefs.edit()
                .putFloat("color_brightness", mBrightness)
                .putFloat("color_contrast", mContrast)
                .putFloat("color_saturation", mSaturation)
                .apply();
        if (mPlayer != null) {
            mPlayer.setColorPreference(mBrightness, mSaturation, mContrast);
        }
        buildActiveSettingsPage();
    }

    // ---------- Tab 2: 音频 (Audio Settings) ----------

    private void populateAudioSettingsTab() {
        // 1. 音轨选择
        LinearLayout trackCard = createSettingsCard("轨道设置", null, null);
        addTrackSelectorRows(trackCard, ITrackInfo.MEDIA_TRACK_TYPE_AUDIO, "音轨");
        mSettingsPageContainer.addView(trackCard);

        // 2. 声道与音量
        LinearLayout chCard = createSettingsCard("声道与音量", null, null);
        int chIdx = (mAudioChannel == FSPlayer.AUDIO_CHANNEL_LEFT) ? 1
                : ((mAudioChannel == FSPlayer.AUDIO_CHANNEL_RIGHT) ? 2 : 0);
        addOptionButtonsRow(
                chCard,
                "声道输出",
                new String[]{"立体声", "左声道", "右声道"},
                chIdx,
                new OnOptionSelected() {
                    @Override
                    public void onSelect(int index) {
                        mAudioChannel = (index == 1) ? FSPlayer.AUDIO_CHANNEL_LEFT
                                : ((index == 2) ? FSPlayer.AUDIO_CHANNEL_RIGHT : FSPlayer.AUDIO_CHANNEL_STEREO);
                        if (mPlayer != null) {
                            mPlayer.setAudioChannel(mAudioChannel);
                        }
                        buildActiveSettingsPage();
                    }
                }
        );
        addStepperRow(chCard, "独立音量", String.format(Locale.US, "%.0f%%", mVolumePercent),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mVolumePercent = clamp(mVolumePercent - 10f, 0f, 100f);
                        if (mPlayer != null) {
                            float vol = mVolumePercent / 100f;
                            mPlayer.setVolume(vol, vol);
                        }
                        buildActiveSettingsPage();
                    }
                },
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mVolumePercent = clamp(mVolumePercent + 10f, 0f, 100f);
                        if (mPlayer != null) {
                            float vol = mVolumePercent / 100f;
                            mPlayer.setVolume(vol, vol);
                        }
                        buildActiveSettingsPage();
                    }
                });
        mSettingsPageContainer.addView(chCard);

        // 3. 音频同步 (声音延迟)
        LinearLayout syncCard = createSettingsCard("音频同步", "重置 0s", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mAudioDelay = 0.0f;
                if (mPlayer != null) {
                    mPlayer.setAudioExtraDelay(0.0f);
                }
                buildActiveSettingsPage();
            }
        });
        addStepperRow(syncCard, "声音延迟", String.format(Locale.US, "%+.2f s", mAudioDelay),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mAudioDelay = clamp(mAudioDelay - 0.10f, -5.0f, 5.0f);
                        if (mPlayer != null) {
                            mPlayer.setAudioExtraDelay(mAudioDelay);
                        }
                        buildActiveSettingsPage();
                    }
                },
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mAudioDelay = clamp(mAudioDelay + 0.10f, -5.0f, 5.0f);
                        if (mPlayer != null) {
                            mPlayer.setAudioExtraDelay(mAudioDelay);
                        }
                        buildActiveSettingsPage();
                    }
                });
        mSettingsPageContainer.addView(syncCard);
    }

    // ---------- Tab 3: 字幕 (Subtitle Settings) ----------

    private void populateSubtitleSettingsTab() {
        // 1. 字幕轨道与外挂加载
        LinearLayout trackCard = createSettingsCard("轨道设置", "加载外挂字幕…", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showExternalSubtitlePicker();
            }
        });
        addTrackSelectorRows(trackCard, ITrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT, "字幕");
        mSettingsPageContainer.addView(trackCard);

        // 2. 字幕偏好 (延迟 / 垂直位置 / 缩放)
        LinearLayout prefCard = createSettingsCard("字幕偏好", "重置", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mSubtitleDelay = 0.0f;
                mSubtitleBottomMarginPt = 15;
                mSubtitleScale = 1.0f;
                mPrefs.edit()
                        .putInt("subtitle_bottom_margin", 15)
                        .putFloat("subtitle_scale", 1.0f)
                        .apply();
                applySubtitlePreference();
                buildActiveSettingsPage();
            }
        });
        addStepperRow(prefCard, "字幕延迟", String.format(Locale.US, "%+.2f s", mSubtitleDelay),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mSubtitleDelay = clamp(mSubtitleDelay - 0.10f, -5.0f, 5.0f);
                        if (mPlayer != null && mIsPrepared) {
                            mPlayer.setSubtitleExtraDelay(mSubtitleDelay);
                        }
                        buildActiveSettingsPage();
                    }
                },
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mSubtitleDelay = clamp(mSubtitleDelay + 0.10f, -5.0f, 5.0f);
                        if (mPlayer != null && mIsPrepared) {
                            mPlayer.setSubtitleExtraDelay(mSubtitleDelay);
                        }
                        buildActiveSettingsPage();
                    }
                });
        addStepperRow(prefCard, "垂直位置", mSubtitleBottomMarginPt + " pt",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mSubtitleBottomMarginPt = Math.max(5, mSubtitleBottomMarginPt - 5);
                        mPrefs.edit().putInt("subtitle_bottom_margin", mSubtitleBottomMarginPt).apply();
                        applySubtitlePreference();
                        buildActiveSettingsPage();
                    }
                },
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mSubtitleBottomMarginPt = Math.min(80, mSubtitleBottomMarginPt + 5);
                        mPrefs.edit().putInt("subtitle_bottom_margin", mSubtitleBottomMarginPt).apply();
                        applySubtitlePreference();
                        buildActiveSettingsPage();
                    }
                });
        addStepperRow(prefCard, "字幕缩放", String.format(Locale.US, "%.2f x", mSubtitleScale),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mSubtitleScale = clamp(mSubtitleScale - 0.10f, 0.5f, 2.5f);
                        mPrefs.edit().putFloat("subtitle_scale", mSubtitleScale).apply();
                        applySubtitlePreference();
                        buildActiveSettingsPage();
                    }
                },
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mSubtitleScale = clamp(mSubtitleScale + 0.10f, 0.5f, 2.5f);
                        mPrefs.edit().putFloat("subtitle_scale", mSubtitleScale).apply();
                        applySubtitlePreference();
                        buildActiveSettingsPage();
                    }
                });
        mSettingsPageContainer.addView(prefCard);

        // 3. 字幕样式覆盖
        LinearLayout styleCard = createSettingsCard("字幕样式覆盖", null, null);
        addToggleRow(styleCard, "强制覆盖字幕样式", mSubtitleForceOverride, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mSubtitleForceOverride = !mSubtitleForceOverride;
                mPrefs.edit().putBoolean("subtitle_force_override", mSubtitleForceOverride).apply();
                applySubtitlePreference();
                buildActiveSettingsPage();
            }
        });
        final int[] assColors = new int[]{0x00FFFFFF, 0x0000FFFF, 0x00FFFF00, 0x0059C734};
        int cIdx = 0;
        for (int i = 0; i < assColors.length; i++) {
            if (mSubtitlePrimaryColorAss == assColors[i]) {
                cIdx = i;
                break;
            }
        }
        addOptionButtonsRow(
                styleCard,
                "主颜色",
                new String[]{"白色", "黄色", "青色", "绿色"},
                cIdx,
                new OnOptionSelected() {
                    @Override
                    public void onSelect(int index) {
                        mSubtitlePrimaryColorAss = assColors[index];
                        mPrefs.edit().putInt("subtitle_primary_color_ass", mSubtitlePrimaryColorAss).apply();
                        applySubtitlePreference();
                        buildActiveSettingsPage();
                    }
                }
        );
        addStepperRow(styleCard, "边框粗细", String.format(Locale.US, "%.1f", mSubtitleOutline),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mSubtitleOutline = clamp(mSubtitleOutline - 0.5f, 0f, 4.0f);
                        mPrefs.edit().putFloat("subtitle_outline", mSubtitleOutline).apply();
                        applySubtitlePreference();
                        buildActiveSettingsPage();
                    }
                },
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mSubtitleOutline = clamp(mSubtitleOutline + 0.5f, 0f, 4.0f);
                        mPrefs.edit().putFloat("subtitle_outline", mSubtitleOutline).apply();
                        applySubtitlePreference();
                        buildActiveSettingsPage();
                    }
                });
        mSettingsPageContainer.addView(styleCard);
    }

    private void applySubtitlePreference() {
        if (mPlayer == null) return;
        FSSubtitlePreference pref = new FSSubtitlePreference();
        pref.Scale = mSubtitleScale;
        pref.BottomMargin = clamp(mSubtitleBottomMarginPt / 300.0f, 0.01f, 0.30f);
        pref.ForceOverride = mSubtitleForceOverride ? 1 : 0;
        pref.PrimaryColour = mSubtitlePrimaryColorAss;
        pref.Outline = mSubtitleOutline;
        if (mPlayer != null && mIsPrepared) {
            mPlayer.setSubtitlePreference(pref);
            mPlayer.setSubtitleExtraDelay(mSubtitleDelay);
        }

        mSubtitleOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f * mSubtitleScale);
    }

    // ---------- Tab 4: 更多 (More Settings) ----------

    private void populateMoreSettingsTab() {
        // 1. 播放器体验
        LinearLayout expCard = createSettingsCard("播放器体验", "清除续播历史", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mHistoryPrefs.edit().clear().apply();
                showCenterBadge("已清除全部续播历史记录");
            }
        });
        addToggleRow(expCard, "单集循环播放", mLoopPlay, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mLoopPlay = !mLoopPlay;
                mPrefs.edit().putBoolean("loop_play", mLoopPlay).apply();
                if (mPlayer != null) {
                    mPlayer.setLooping(mLoopPlay);
                }
                buildActiveSettingsPage();
            }
        });
        addToggleRow(expCard, "续播历史记录", mPlayFromHistory, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mPlayFromHistory = !mPlayFromHistory;
                mPrefs.edit().putBoolean("play_from_history", mPlayFromHistory).apply();
                buildActiveSettingsPage();
            }
        });
        addToggleRow(expCard, "精准 Seek", mAccurateSeek, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mAccurateSeek = !mAccurateSeek;
                mPrefs.edit().putBoolean("accurate_seek", mAccurateSeek).apply();
                if (mPlayer != null) {
                    mPlayer.enableAccurateSeek(mAccurateSeek);
                }
                buildActiveSettingsPage();
            }
        });
        addToggleRow(expCard, "实时统计 HUD 面板", mShowHud, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleHud();
                buildActiveSettingsPage();
            }
        });
        addActionRow(expCard, "逐帧步进 (Step Frame)", "下一帧 ▶|", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mPlayer != null) {
                    mPlayer.stepToNextFrame();
                    showCenterBadge("已步进 1 帧");
                }
            }
        });
        mSettingsPageContainer.addView(expCard);

        // 2. 录制设置
        LinearLayout recCard = createSettingsCard("录制设置", mIsRecording ? "停止录制" : "开始录制", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleRecording();
                buildActiveSettingsPage();
            }
        });
        addOptionButtonsRow(
                recCard,
                "录制模式",
                new String[]{"快速 (流拷贝)", "精确 (重编码)"},
                mRecordMethod,
                new OnOptionSelected() {
                    @Override
                    public void onSelect(int index) {
                        mRecordMethod = index;
                        mPrefs.edit().putInt("record_method", index).apply();
                        buildActiveSettingsPage();
                    }
                }
        );
        final String[] recFormats = new String[]{"mp4", "mkv", "ts", "mov"};
        int rfIdx = 0;
        for (int i = 0; i < recFormats.length; i++) {
            if (recFormats[i].equalsIgnoreCase(mRecordFormat)) {
                rfIdx = i;
                break;
            }
        }
        addOptionButtonsRow(
                recCard,
                "保存格式",
                new String[]{"MP4", "MKV", "TS", "MOV"},
                rfIdx,
                new OnOptionSelected() {
                    @Override
                    public void onSelect(int index) {
                        mRecordFormat = recFormats[index];
                        mPrefs.edit().putString("record_format", mRecordFormat).apply();
                        buildActiveSettingsPage();
                    }
                }
        );
        mSettingsPageContainer.addView(recCard);

        // 3. 截图设置
        LinearLayout snapCard = createSettingsCard("截图设置", "立即截图", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                captureSnapshot();
            }
        });
        addOptionButtonsRow(
                snapCard,
                "截图方式",
                new String[]{"原始", "屏幕", "原始+字幕", "含特效"},
                mSnapshotType,
                new OnOptionSelected() {
                    @Override
                    public void onSelect(int index) {
                        mSnapshotType = index;
                        mPrefs.edit().putInt("snapshot_type", index).apply();
                        buildActiveSettingsPage();
                    }
                }
        );
        addOptionButtonsRow(
                snapCard,
                "图片格式",
                new String[]{"PNG", "JPG"},
                "jpg".equalsIgnoreCase(mSnapshotFormat) ? 1 : 0,
                new OnOptionSelected() {
                    @Override
                    public void onSelect(int index) {
                        mSnapshotFormat = (index == 1) ? "jpg" : "png";
                        mPrefs.edit().putString("snapshot_format", mSnapshotFormat).apply();
                        buildActiveSettingsPage();
                    }
                }
        );
        mSettingsPageContainer.addView(snapCard);

        // 4. 调试与重置
        LinearLayout dbgCard = createSettingsCard("调试与重置", null, null);
        final int[] logLevels = new int[]{
                FSPlayer.IJK_LOG_DEFAULT,
                FSPlayer.IJK_LOG_INFO,
                FSPlayer.IJK_LOG_WARN,
                FSPlayer.IJK_LOG_ERROR,
                FSPlayer.IJK_LOG_SILENT
        };
        int lIdx = 0;
        for (int i = 0; i < logLevels.length; i++) {
            if (mLogLevel == logLevels[i]) {
                lIdx = i;
                break;
            }
        }
        addOptionButtonsRow(
                dbgCard,
                "日志级别",
                new String[]{"默认", "Info", "Warn", "Error", "静默"},
                lIdx,
                new OnOptionSelected() {
                    @Override
                    public void onSelect(int index) {
                        mLogLevel = logLevels[index];
                        mPrefs.edit().putInt("log_level", mLogLevel).apply();
                        FSPlayer.native_setLogLevel(mLogLevel);
                        buildActiveSettingsPage();
                    }
                }
        );
        addActionRow(dbgCard, "恢复默认偏好", "全部重置", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                resetAllPreferences();
            }
        });
        mSettingsPageContainer.addView(dbgCard);
    }

    // ==================== Settings Card Builder Helpers ====================

    private String captureSettingsFocusKey(ViewGroup container) {
        View f = getCurrentFocus();
        if (f == null || !(f.getTag() instanceof String)) return null;
        for (View p = f; p != null; p = (p.getParent() instanceof View) ? (View) p.getParent() : null) {
            if (p == container) return (String) f.getTag();
        }
        return null;
    }

    /** 设置页整页重建后，把焦点放回刚操作的那个按钮（分段选项则落在新选中的分段上），并恢复滚动位置。 */
    private void restoreSettingsFocus(ViewGroup container, final ScrollView scroll, String key, final int scrollY) {
        if (key == null) return;
        View target = container.findViewWithTag(key);
        if (target != null) {
            target.requestFocus();
        }
        scroll.post(new Runnable() {
            @Override
            public void run() {
                scroll.scrollTo(0, scrollY);
            }
        });
    }

    private interface OnOptionSelected {
        void onSelect(int index);
    }

    private LinearLayout createSettingsCard(String sectionTitle, String actionTitle, View.OnClickListener actionClick) {
        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.setClipChildren(false);
        wrapper.setClipToPadding(false);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wLp.bottomMargin = TvUiKit.dp(this, 12);
        wrapper.setLayoutParams(wLp);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);

        TextView titleTv = new TextView(this);
        titleTv.setText(sectionTitle);
        titleTv.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        titleTv.setTypeface(AuraFonts.semiBold(this));
        header.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (!TextUtils.isEmpty(actionTitle) && actionClick != null) {
            TextView actBtn = TvUiKit.makeActionButton(this, actionTitle, false);
            actBtn.setTag(sectionTitle + "#hdr");
            actBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            actBtn.setPadding(TvUiKit.dp(this, 9), TvUiKit.dp(this, 3), TvUiKit.dp(this, 9), TvUiKit.dp(this, 3));
            actBtn.setOnClickListener(actionClick);
            header.addView(actBtn);
        }
        wrapper.addView(header);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setBackground(TvUiKit.smoothRect(
                AuraPalette.FILL,
                TvUiKit.dp(this, 14),
                AuraPalette.HAIRLINE,
                TvUiKit.dp(this, 1)
        ));
        int pad = TvUiKit.dp(this, 12);
        card.setPadding(pad, TvUiKit.dp(this, 10), pad, TvUiKit.dp(this, 10));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = TvUiKit.dp(this, 5);
        wrapper.addView(card, cLp);

        // Return wrapper, and we append rows to card (child index 1)
        return wrapper;
    }

    private LinearLayout getCardBody(LinearLayout cardWrapper) {
        return (LinearLayout) cardWrapper.getChildAt(1);
    }

    private void addOptionButtonsRow(LinearLayout cardWrapper,
                                     String label,
                                     String[] options,
                                     int selectedIdx,
                                     final OnOptionSelected callback) {
        LinearLayout body = getCardBody(cardWrapper);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        colLp.topMargin = TvUiKit.dp(this, 4);
        colLp.bottomMargin = TvUiKit.dp(this, 4);

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        col.addView(lbl);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setClipChildren(false);
        btnRow.setClipToPadding(false);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = TvUiKit.dp(this, 5);

        for (int i = 0; i < options.length; i++) {
            final int idx = i;
            boolean isSel = (i == selectedIdx);
            TextView btn = TvUiKit.makeActionButton(this, options[i], isSel);
            btn.setTag(label + "#opt" + i);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            btn.setPadding(TvUiKit.dp(this, 6), TvUiKit.dp(this, 5), TvUiKit.dp(this, 6), TvUiKit.dp(this, 5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                lp.leftMargin = TvUiKit.dp(this, 5);
            }
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (callback != null) {
                        callback.onSelect(idx);
                    }
                }
            });
            btnRow.addView(btn, lp);
        }
        col.addView(btnRow, rowLp);
        body.addView(col, colLp);
    }

    private void addToggleRow(LinearLayout cardWrapper, String label, boolean checked, View.OnClickListener onClick) {
        LinearLayout body = getCardBody(cardWrapper);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = TvUiKit.dp(this, 4);
        rLp.bottomMargin = TvUiKit.dp(this, 4);

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        row.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView toggleBtn = TvUiKit.makeActionButton(this, checked ? "已开启" : "已关闭", checked);
        toggleBtn.setTag(label + "#toggle");
        toggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        toggleBtn.setPadding(TvUiKit.dp(this, 12), TvUiKit.dp(this, 4), TvUiKit.dp(this, 12), TvUiKit.dp(this, 4));
        toggleBtn.setOnClickListener(onClick);
        row.addView(toggleBtn);

        body.addView(row, rLp);
    }

    private void addStepperRow(LinearLayout cardWrapper,
                               String label,
                               String valueText,
                               View.OnClickListener onMinus,
                               View.OnClickListener onPlus) {
        LinearLayout body = getCardBody(cardWrapper);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = TvUiKit.dp(this, 4);
        rLp.bottomMargin = TvUiKit.dp(this, 4);

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        row.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView minusBtn = TvUiKit.makeActionButton(this, "−", false);
        minusBtn.setTag(label + "#minus");
        minusBtn.setPadding(TvUiKit.dp(this, 12), TvUiKit.dp(this, 3), TvUiKit.dp(this, 12), TvUiKit.dp(this, 3));
        minusBtn.setOnClickListener(onMinus);
        row.addView(minusBtn);

        TextView valTv = new TextView(this);
        valTv.setText(valueText);
        valTv.setTextColor(TvUiKit.COLOR_ACCENT_BRIGHT);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        valTv.setGravity(Gravity.CENTER);
        valTv.setMinWidth(TvUiKit.dp(this, 68));
        row.addView(valTv);

        TextView plusBtn = TvUiKit.makeActionButton(this, "+", false);
        plusBtn.setTag(label + "#plus");
        plusBtn.setPadding(TvUiKit.dp(this, 12), TvUiKit.dp(this, 3), TvUiKit.dp(this, 12), TvUiKit.dp(this, 3));
        plusBtn.setOnClickListener(onPlus);
        row.addView(plusBtn);

        body.addView(row, rLp);
    }

    private void addActionRow(LinearLayout cardWrapper, String label, String btnText, View.OnClickListener onClick) {
        LinearLayout body = getCardBody(cardWrapper);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = TvUiKit.dp(this, 4);
        rLp.bottomMargin = TvUiKit.dp(this, 4);

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        row.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btn = TvUiKit.makeActionButton(this, btnText, false);
        btn.setTag(label + "#action");
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        btn.setPadding(TvUiKit.dp(this, 12), TvUiKit.dp(this, 4), TvUiKit.dp(this, 12), TvUiKit.dp(this, 4));
        btn.setOnClickListener(onClick);
        row.addView(btn);

        body.addView(row, rLp);
    }

    private void addTrackSelectorRows(LinearLayout cardWrapper, final int trackType, String typeLabel) {
        LinearLayout body = getCardBody(cardWrapper);
        if (mPlayer == null) {
            TextView empty = new TextView(this);
            empty.setText("播放器尚未就绪");
            empty.setTextColor(TvUiKit.COLOR_TEXT_MUTED);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            body.addView(empty);
            return;
        }

        FSTrackInfo[] tracks = mPlayer.getTrackInfo();
        final int selectedStream = mPlayer.getSelectedTrack(trackType);

        // Option to disable this track type
        TextView offBtn = TvUiKit.makeActionButton(
                this,
                (selectedStream < 0 ? "✓ " : "") + "关闭" + typeLabel,
                selectedStream < 0
        );
        offBtn.setTag(typeLabel + "#off");
        offBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        offBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        offBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mPlayer != null && selectedStream >= 0) {
                    mPlayer.deselectTrack(selectedStream);
                    buildActiveSettingsPage();
                }
            }
        });
        body.addView(offBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (tracks == null) return;
        for (int i = 0; i < tracks.length; i++) {
            FSTrackInfo info = tracks[i];
            if (info == null || info.getTrackType() != trackType) continue;
            final int streamIdx = i;
            boolean isSelected = (streamIdx == selectedStream);
            String title = (isSelected ? "✓ " : "") + typeLabel + " #" + streamIdx + " (" + info.getInfoInline() + ")";
            TextView trackBtn = TvUiKit.makeActionButton(this, title, isSelected);
            trackBtn.setTag(typeLabel + "#track" + streamIdx);
            trackBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            trackBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = TvUiKit.dp(this, 5);
            trackBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (mPlayer != null) {
                        mPlayer.selectTrack(streamIdx);
                        buildActiveSettingsPage();
                    }
                }
            });
            body.addView(trackBtn, lp);
        }
    }

    // ==================== Playlist Initialization & Management ====================

    private void initPlaylistFromIntentOrMemory() {
        mRawPlaylist.clear();
        int startIdx = 0;
        if (sPendingPlaylist != null && !sPendingPlaylist.isEmpty()) {
            mRawPlaylist.addAll(sPendingPlaylist);
            startIdx = sPendingStartIndex;
            sPendingPlaylist = null;
        } else {
            Intent intent = getIntent();
            String url = intent != null ? intent.getStringExtra("videoPath") : null;
            String title = intent != null ? intent.getStringExtra("videoTitle") : null;
            boolean isLive = intent != null && intent.getBooleanExtra("isLive", false);
            if (!TextUtils.isEmpty(url)) {
                mRawPlaylist.add(new PlaylistItemMeta(url, !TextUtils.isEmpty(title) ? title : url, "", "", isLive));
            }
        }

        if (mRawPlaylist.isEmpty()) {
            Toast.makeText(this, "无可播放地址", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        if (startIdx < 0 || startIdx >= mRawPlaylist.size()) {
            startIdx = 0;
        }
        mCurrentIndex = startIdx;
        rebuildDisplayPlaylist();
        playItemAtRawIndex(mCurrentIndex);
    }

    private void rebuildDisplayPlaylist() {
        mDisplayPlaylist.clear();
        mDisplayPlaylist.addAll(mRawPlaylist);
        if (mAlphabeticalSort) {
            Collections.sort(mDisplayPlaylist, new Comparator<PlaylistItemMeta>() {
                @Override
                public int compare(PlaylistItemMeta a, PlaylistItemMeta b) {
                    String ta = a.title != null ? a.title : "";
                    String tb = b.title != null ? b.title : "";
                    return ta.compareToIgnoreCase(tb);
                }
            });
        }
        mPlaylistCountLabel.setText("共 " + mDisplayPlaylist.size() + " 项");
        mPlaylistAdapter.notifyDataSetChanged();
    }

    // ==================== Core FSPlayer Playback (1:1 port of perpareFSPlayer:hwaccel:isLive:) ====================

    private void playItemAtRawIndex(final int rawIndex) {
        if (rawIndex < 0 || rawIndex >= mRawPlaylist.size()) {
            return;
        }
        saveCurrentPlaybackHistory();
        resetSeekState();
        mCurrentIndex = rawIndex;
        final PlaylistItemMeta item = mRawPlaylist.get(rawIndex);
        final TvVodEpisode episode = item instanceof TvVodEpisode ? (TvVodEpisode) item : null;
        final String localPath = episode != null ? episode.localPath(this) : null;
        final boolean useLocal = !TextUtils.isEmpty(localPath);

        mPlayingEpisode = episode;
        mPlayingFromLocalCache = useLocal;
        mLastPeriodicHistorySaveMs = 0L;

        updateTopBarTitle(item);
        updateVodActionButtons();
        mPlaylistAdapter.notifyDataSetChanged();
        mCurrentTimeLabel.setText("00:00");
        mTotalTimeLabel.setText("00:00");
        mSeekBar.setProgress(0);
        mSeekBar.setEnabled(false);
        mBufferingSpinner.setVisibility(View.VISIBLE);

        final int request = ++mPlaybackRequest;
        TVBoxSourceManager.ResolveUrlCallback start = new TVBoxSourceManager.ResolveUrlCallback() {
            @Override
            public void onResolved(String playableUrl) {
                if (request != mPlaybackRequest || isFinishing() || isDestroyed()) {
                    return;
                }
                mPlayingEpisode = episode;
                mPlayingUrl = playableUrl;
                if (useLocal) {
                    showCenterBadge("离线播放 · 本地缓存");
                }
                prepareFSPlayer(playableUrl, item.isLive);
            }
        };
        if (useLocal) {
            start.onResolved(localPath);
        } else {
            TVBoxSourceManager.getInstance(this).resolvePlayableUrl(item.url, start);
        }
    }

    private void updateVodActionButtons() {
        if (mFavBtn == null || mDownloadBtn == null) return;
        if (mPlayingEpisode == null) {
            mFavBtn.setVisibility(View.GONE);
            mDownloadBtn.setVisibility(View.GONE);
            return;
        }
        mFavBtn.setVisibility(View.VISIBLE);
        mDownloadBtn.setVisibility(View.VISIBLE);

        String dramaKey = mPlayingEpisode.key();
        boolean isFav = MobileUserStore.getInstance(this).isFavorite(dramaKey);
        mFavBtn.setText(isFav ? "★ 已收藏" : "☆ 收藏");
        int favRestColor = isFav ? TvUiKit.COLOR_WARNING : TvUiKit.COLOR_TEXT_PRIMARY;
        mFavBtn.setTextColor(favRestColor);
        TvUiKit.bindTvWhitePlateFocus(
                mFavBtn,
                isFav ? AuraPalette.ORANGE_SOFT : AuraPalette.FILL,
                isFav ? AuraPalette.ORANGE_STROKE : AuraPalette.HAIRLINE,
                favRestColor,
                10f,
                1.04f,
                null
        );

        MobileDownloadManager dm = MobileDownloadManager.getInstance(this);
        DownloadTask task = dm.findTask(dramaKey, mPlayingEpisode.group,
                mPlayingEpisode.episodeIndex, mPlayingEpisode.episodeTitle, mPlayingEpisode.rawUrl);
        int doneCount = dm.getCompletedCountForDrama(dramaKey);
        boolean curDone = task != null && task.isLocalFileReady();
        boolean curActive = task != null && (task.status == MobileDownloadManager.STATUS_DOWNLOADING
                || task.status == MobileDownloadManager.STATUS_QUEUED);

        if (curDone) {
            mDownloadBtn.setText(doneCount > 1 ? ("✓ 已离线(" + doneCount + ")") : "✓ 本集已离线");
            mDownloadBtn.setTextColor(TvUiKit.COLOR_SUCCESS);
            TvUiKit.bindTvWhitePlateFocus(
                    mDownloadBtn,
                    AuraPalette.GREEN_SOFT,
                    AuraPalette.GREEN_STROKE,
                    TvUiKit.COLOR_SUCCESS,
                    10f,
                    1.04f,
                    null
            );
        } else if (curActive) {
            mDownloadBtn.setText(task.status == MobileDownloadManager.STATUS_DOWNLOADING
                    ? ("↓ " + task.progress + "%") : "↓ 排队中");
            mDownloadBtn.setTextColor(TvUiKit.COLOR_ACCENT_BRIGHT);
            TvUiKit.bindTvWhitePlateFocus(
                    mDownloadBtn,
                    AuraPalette.BLUE_SOFT,
                    0x665AC8FA,
                    TvUiKit.COLOR_ACCENT_BRIGHT,
                    10f,
                    1.04f,
                    null
            );
        } else {
            mDownloadBtn.setText(doneCount > 0 ? ("↓ 离线(" + doneCount + ")") : "↓ 离线下载");
            int dlRestColor = doneCount > 0 ? TvUiKit.COLOR_SUCCESS : TvUiKit.COLOR_TEXT_PRIMARY;
            mDownloadBtn.setTextColor(dlRestColor);
            TvUiKit.bindTvWhitePlateFocus(
                    mDownloadBtn,
                    AuraPalette.FILL,
                    AuraPalette.HAIRLINE,
                    dlRestColor,
                    10f,
                    1.04f,
                    null
            );
        }
    }

    private void toggleCurrentVodFavorite() {
        if (mPlayingEpisode == null) return;
        boolean saved = MobileUserStore.getInstance(this).toggleFavorite(
                mPlayingEpisode.vod,
                mPlayingEpisode.site,
                mPlayingEpisode.episodeTitle,
                mPlayingEpisode.rawUrl
        );
        updateVodActionButtons();
        showCenterBadge(saved ? "★ 已加入想看收藏" : "已取消收藏");
        scheduleOsdAutoHide();
    }

    private void openVodDownloadDialog() {
        if (mPlayingEpisode == null) return;
        PlaySource source = null;
        if (mPlayingEpisode.vod != null && mPlayingEpisode.vod.playSources != null
                && mPlayingEpisode.sourceIndex >= 0
                && mPlayingEpisode.sourceIndex < mPlayingEpisode.vod.playSources.size()) {
            source = mPlayingEpisode.vod.playSources.get(mPlayingEpisode.sourceIndex);
        }
        if (source == null || source.episodes == null || source.episodes.isEmpty()) {
            source = new PlaySource();
            source.sourceName = !TextUtils.isEmpty(mPlayingEpisode.group) ? mPlayingEpisode.group : "默认线路";
            for (PlaylistItemMeta meta : mRawPlaylist) {
                PlayEpisode pe = new PlayEpisode();
                if (meta instanceof TvVodEpisode) {
                    TvVodEpisode tvEp = (TvVodEpisode) meta;
                    pe.title = tvEp.episodeTitle;
                    pe.url = tvEp.rawUrl;
                } else {
                    pe.title = meta.title;
                    pe.url = meta.url;
                }
                source.episodes.add(pe);
            }
        }
        TvDownloadEpisodesDialog dlg = new TvDownloadEpisodesDialog(
                this,
                mPlayingEpisode.vod,
                mPlayingEpisode.site,
                source,
                mPlayingEpisode.sourceIndex,
                mPlayingEpisode.episodeIndex,
                new TvDownloadEpisodesDialog.OnPlayLocalEpisodeListener() {
                    @Override
                    public void onPlayEpisodeIndex(int episodeIndex) {
                        for (int i = 0; i < mRawPlaylist.size(); i++) {
                            PlaylistItemMeta m = mRawPlaylist.get(i);
                            if (m instanceof TvVodEpisode && ((TvVodEpisode) m).episodeIndex == episodeIndex) {
                                playItemAtRawIndex(i);
                                return;
                            }
                        }
                        if (episodeIndex >= 0 && episodeIndex < mRawPlaylist.size()) {
                            playItemAtRawIndex(episodeIndex);
                        }
                    }
                }
        );
        dlg.show();
    }

    private void updateTopBarTitle(PlaylistItemMeta item) {
        String prefix = "(" + (mCurrentIndex + 1) + "/" + mRawPlaylist.size() + ") ";
        String title = !TextUtils.isEmpty(item.title) ? item.title : item.url;
        mTitleLabel.setText(prefix + title);
    }

    private void recreateSurfaceView() {
        if (mVideoViewport == null) return;
        int insertIdx = 0;
        ViewGroup.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
        );
        if (mSurfaceView != null) {
            mSurfaceView.getHolder().removeCallback(this);
            int idx = mVideoViewport.indexOfChild(mSurfaceView);
            if (idx >= 0) insertIdx = idx;
            if (mSurfaceView.getLayoutParams() != null) {
                lp = mSurfaceView.getLayoutParams();
            }
            mVideoViewport.removeView(mSurfaceView);
        }
        mSurfaceHolder = null;
        mSurfaceRendererBackend = null;
        mSurfaceView = new SurfaceView(this);
        mSurfaceView.getHolder().addCallback(this);
        mVideoViewport.addView(mSurfaceView, insertIdx, lp);
    }

    private void prepareFSPlayer(final String urlStr, final boolean isLive) {
        mAutoPausedOnStop = false;
        releasePlayer();
        if (TextUtils.isEmpty(urlStr)) {
            mBufferingSpinner.setVisibility(View.GONE);
            return;
        }
        if (mSurfaceRendererBackend != null && !mSurfaceRendererBackend.equals(mRendererBackend)) {
            recreateSurfaceView();
        }

        mPlayer = new FSPlayer();
        mSurfaceRendererBackend = mRendererBackend;
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "video-renderer", mRendererBackend);

        // Exact match with macOS MRRootViewController perpareFSPlayer:hwaccel:isLive:
        if (isLive) {
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "infbuf", 1);
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "packet-buffering", 0);
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "analyzeduration", "1000000");
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "fpsprobesize", "0");
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "rw_timeout", "5000000");
        } else {
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "infbuf", 0);
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "packet-buffering", 1);
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "analyzeduration", "1000000");
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "probesize", "10000000");
        }

        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "framedrop", 1);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "video-pictq-size", 6);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "max-fps", 119);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "loop", mLoopPlay ? 0 : 1);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "deinterlace", mDeinterlace ? 1 : 0);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "seek_flag_keyframe", 1);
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
        applyRotationAndFlip();
        mPlayer.setLooping(mLoopPlay);

        mPlayer.setOnPreparedListener(new IMediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(IMediaPlayer mp) {
                if (mp != mPlayer) return;
                mIsPrepared = true;
                mBufferingSpinner.setVisibility(View.GONE);
                applyAllLivePlayerSettings();
                if (mIsActivityStarted) {
                    mp.start();
                } else {
                    mAutoPausedOnStop = true;
                    mp.pause();
                }

                long dur = mp.getDuration();
                if (dur > 0) {
                    mTotalTimeLabel.setText(formatTime(dur));
                    mSeekBar.setEnabled(true);
                    if (mBottomBar.getVisibility() == View.VISIBLE
                            && mSidebarContainer.getVisibility() != View.VISIBLE) {
                        mSeekBar.requestFocus();
                    }
                }
                long savedPos = mHistoryPrefs.getLong(
                        mPlayingEpisode != null ? mPlayingEpisode.rawUrl : urlStr,
                        mHistoryPrefs.getLong(urlStr, 0L));
                if (mPlayingEpisode != null) {
                    WatchHistoryEntry previous = MobileUserStore.getInstance(AuraTvPlayerActivity.this)
                            .findWatchHistory(mPlayingEpisode.key());
                    if (previous != null && (mPlayingEpisode.rawUrl.equals(previous.episodeUrl)
                            || (TextUtils.equals(mPlayingEpisode.group, previous.sourceName)
                            && mPlayingEpisode.episodeIndex == previous.episodeIndex))) {
                        savedPos = Math.max(savedPos, previous.positionMs);
                    }
                    mPlayingEpisode.save(AuraTvPlayerActivity.this, mPlayFromHistory ? savedPos : 0L, dur);
                }

                if (!isLive && mPlayFromHistory) {
                    if (savedPos > 5000 && dur > 0 && savedPos < dur - 8000) {
                        performSeekTo(savedPos, "已从上次位置续播 " + formatTime(savedPos));
                    }
                }
                if (mSidebarContainer.getVisibility() == View.VISIBLE && mSettingsPanel.getVisibility() == View.VISIBLE) {
                    buildActiveSettingsPage();
                }
                scheduleOsdAutoHide();
            }
        });

        mPlayer.setOnVideoSizeChangedListener(new IMediaPlayer.OnVideoSizeChangedListener() {
            @Override
            public void onVideoSizeChanged(IMediaPlayer mp, int width, int height, int sarNum, int sarDen) {
                if (width > 0 && height > 0) {
                    applyVideoViewportLayout();
                }
            }
        });

        mPlayer.setOnSeekCompleteListener(new IMediaPlayer.OnSeekCompleteListener() {
            @Override
            public void onSeekComplete(IMediaPlayer mp) {
                if (mp != mPlayer) return;
                Log.d(TAG, "onSeekComplete: pos=" + mp.getCurrentPosition()
                        + "ms target=" + mInFlightSeekTargetMs + "ms");
                if (mSeekInFlight) {
                    mSeekCompletedAtMs = SystemClock.elapsedRealtime();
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
                        || what == IMediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START
                        || what == IMediaPlayer.MEDIA_INFO_VIDEO_SEEK_RENDERING_START
                        || what == IMediaPlayer.MEDIA_INFO_AFTER_SEEK_FIRST_FRAME
                        || what == IMediaPlayer.MEDIA_INFO_MEDIA_ACCURATE_SEEK_COMPLETE) {
                    mBufferingSpinner.setVisibility(View.GONE);
                    if (mSeekInFlight && (what == IMediaPlayer.MEDIA_INFO_VIDEO_SEEK_RENDERING_START
                            || what == IMediaPlayer.MEDIA_INFO_AFTER_SEEK_FIRST_FRAME
                            || what == IMediaPlayer.MEDIA_INFO_MEDIA_ACCURATE_SEEK_COMPLETE)) {
                        long now = SystemClock.elapsedRealtime();
                        if (mSeekCompletedAtMs == 0L) {
                            mSeekCompletedAtMs = now;
                        }
                        mSeekRenderedAtMs = now;
                        Log.d(TAG, "onInfo seek what=" + what + " pos=" + mp.getCurrentPosition()
                                + "ms target=" + mInFlightSeekTargetMs + "ms");
                    }
                } else if (what == IMediaPlayer.MEDIA_INFO_NOT_SEEKABLE) {
                    if (mSeekInFlight) {
                        clearInFlightSeek();
                        mBufferingSpinner.setVisibility(View.GONE);
                        showCenterBadge("当前视频不支持拖动进度");
                    }
                }
                return false;
            }
        });

        mPlayer.setOnTimedTextListener(new IMediaPlayer.OnTimedTextListener() {
            @Override
            public void onTimedText(IMediaPlayer mp, FSTimedText text) {
                if (text == null || TextUtils.isEmpty(text.getText())) {
                    mSubtitleOverlay.setText("");
                } else {
                    mSubtitleOverlay.setText(text.getText());
                }
            }
        });

        mPlayer.setOnCompletionListener(new IMediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(IMediaPlayer mp) {
                mBufferingSpinner.setVisibility(View.GONE);
                if (!mLoopPlay && mCurrentIndex + 1 < mRawPlaylist.size()) {
                    playNext();
                }
            }
        });

        mPlayer.setOnErrorListener(new IMediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(IMediaPlayer mp, int what, int extra) {
                mBufferingSpinner.setVisibility(View.GONE);
                showCenterBadge("播放出错 (" + what + ", " + extra + ")");
                return true;
            }
        });

        try {
            // B站 bilivideo CDN 校验 Referer，不带会 403
            if (urlStr.contains(".bilivideo.com")) {
                Map<String, String> headers = new HashMap<>();
                headers.put("Referer", "https://www.bilibili.com/");
                mPlayer.setDataSource(urlStr, headers);
            } else {
                mPlayer.setDataSource(urlStr);
            }
            mPlayer.prepareAsync();
        } catch (Exception e) {
            mBufferingSpinner.setVisibility(View.GONE);
            releasePlayer();
            String msg = !TextUtils.isEmpty(e.getMessage()) ? e.getMessage() : e.getClass().getSimpleName();
            showCenterBadge("无法打开播放源：" + msg);
        }
    }

    private void applyAllLivePlayerSettings() {
        if (mPlayer == null) return;
        mPlayer.setScalingMode(mScalingMode);
        applyRotationAndFlip();
        mPlayer.setDeinterlace(mDeinterlace ? 1 : 0);
        mPlayer.setSpeed(mPlaybackSpeed);
        mPlayer.setAllowHDRDirectDisplay(mAllowHdrDirect);
        mPlayer.setColorPreference(mBrightness, mSaturation, mContrast);
        mPlayer.setAudioChannel(mAudioChannel);
        mPlayer.setAudioExtraDelay(mAudioDelay);
        float vol = clamp(mVolumePercent / 100f, 0f, 1f);
        mPlayer.setVolume(vol, vol);
        mPlayer.enableAccurateSeek(mAccurateSeek);
        mPlayer.setLooping(mLoopPlay);
        applySubtitlePreference();
    }

    private void applyRotationAndFlip() {
        if (mPlayer == null) return;
        float rx = mFlipVertical ? 180.0f : 0.0f;
        float ry = mFlipHorizontal ? 180.0f : 0.0f;
        float rz = mRotateZIndex * 90.0f;
        mPlayer.setRotateDegrees(rx, ry, rz);
    }

    private boolean isRetroTvActive() {
        if (!mIs4kDisplay || !mRetroTvMode) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode()) {
            return false;
        }
        return true;
    }

    private void toggleRetroTvMode() {
        if (!mIs4kDisplay) return;
        mRetroTvMode = !mRetroTvMode;
        mPrefs.edit().putBoolean(TvRetroFrameHelper.PREF_KEY_RETRO_TV_MODE, mRetroTvMode).apply();
        updateRetroTvButtonUi();
        applyVideoViewportLayout();
        showCenterBadge(mRetroTvMode ? "复古电视模式：开启" : "复古电视模式：关闭");
        scheduleOsdAutoHide();
    }

    private void updateRetroTvButtonUi() {
        if (mRetroTvBtn == null) return;
        mRetroTvBtn.setText(mRetroTvMode ? "复古电视 ✓" : "复古电视");
        mRetroTvBtn.setTextColor(AuraPalette.LABEL);
        TvUiKit.bindTvWhitePlateFocus(
                mRetroTvBtn,
                mRetroTvMode ? AuraPalette.BLUE : AuraPalette.FILL,
                mRetroTvMode ? 0x33FFFFFF : AuraPalette.HAIRLINE,
                AuraPalette.LABEL,
                10f,
                1.04f,
                null
        );
    }

    private void applyVideoViewportLayout() {
        if (mSurfaceView == null || mVideoViewport == null) return;
        int parentW = mVideoViewport.getWidth();
        int parentH = mVideoViewport.getHeight();
        if (parentW <= 0 || parentH <= 0) return;

        boolean retroActive = isRetroTvActive();
        TvRetroFrameHelper.applySurfaceLayout(
                mSurfaceView,
                mRetroTvFrameView,
                parentW,
                parentH,
                mAspectRatioMode,
                retroActive
        );
        TvRetroFrameHelper.applySubtitleLayout(mSubtitleOverlay, parentW, parentH, retroActive);
    }

    // ==================== Transport Controls & Actions ====================

    private void togglePlayPause() {
        if (mPlayer == null) return;
        if (mPlayer.isPlaying()) {
            mPlayer.pause();
            showCenterPlayPauseIcon(false);
        } else {
            mPlayer.start();
            showCenterPlayPauseIcon(true);
        }
        scheduleOsdAutoHide();
    }

    private void stepDpadSeek(int direction, int repeatCount) {
        if (mPlayer == null) return;
        long dur = mPlayer.getDuration();
        if (dur <= 0) {
            showCenterBadge("当前直播流不支持快进/快退");
            return;
        }
        if (mBottomBar.getVisibility() != View.VISIBLE) {
            setOsdVisible(true);
        }
        mHandler.removeCallbacks(mAutoHideOsdRunnable);
        mHandler.removeCallbacks(mCommitDpadSeekRunnable);

        long baseMs;
        if (mIsDpadSeeking && mPendingSeekTargetMs >= 0L) {
            baseMs = mPendingSeekTargetMs;
        } else if (mSeekInFlight && mInFlightSeekTargetMs >= 0L) {
            baseMs = mInFlightSeekTargetMs;
        } else {
            baseMs = Math.max(0L, mPlayer.getCurrentPosition());
        }

        long stepMs;
        if (repeatCount >= 15) {
            stepMs = 30_000L;
        } else if (repeatCount >= 5) {
            stepMs = 20_000L;
        } else {
            stepMs = 10_000L;
        }
        if (dur < 100_000L) {
            stepMs = Math.min(stepMs, Math.max(3_000L, dur / 20L));
        }

        if (repeatCount > 0) {
            mDpadSeekHadRepeat = true;
        }
        mIsDpadSeeking = true;
        mPendingSeekTargetMs = Math.max(0L, Math.min(dur, baseMs + direction * stepMs));

        mCurrentTimeLabel.setText(formatTime(mPendingSeekTargetMs));
        mTotalTimeLabel.setText(formatTime(dur));
        mSeekBar.setEnabled(true);
        mSeekBar.setProgress((int) Math.max(0, Math.min(1000, mPendingSeekTargetMs * 1000L / dur)));
        showCenterBadge((direction > 0 ? "⏩ " : "⏪ ")
                + formatTime(mPendingSeekTargetMs) + " / " + formatTime(dur));
    }

    private void onDpadSeekKeyUp() {
        if (!mIsDpadSeeking) return;
        mHandler.removeCallbacks(mCommitDpadSeekRunnable);
        if (mDpadSeekHadRepeat) {
            commitPendingDpadSeek();
        } else {
            mHandler.postDelayed(mCommitDpadSeekRunnable, DPAD_TAP_COMMIT_DELAY_MS);
        }
    }

    private void commitPendingDpadSeek() {
        mHandler.removeCallbacks(mCommitDpadSeekRunnable);
        if (!mIsDpadSeeking) return;
        long target = mPendingSeekTargetMs;
        mIsDpadSeeking = false;
        mDpadSeekHadRepeat = false;
        mPendingSeekTargetMs = -1L;
        if (target >= 0L) {
            performSeekTo(target);
        }
        scheduleOsdAutoHide();
    }

    private void performSeekTo(long targetMs) {
        performSeekTo(targetMs, null);
    }

    private void performSeekTo(long targetMs, String customBadge) {
        if (mPlayer == null) return;
        long dur = mPlayer.getDuration();
        if (dur <= 0) return;
        long clamped = Math.max(0L, Math.min(dur, targetMs));
        long origin = Math.max(0L, mPlayer.getCurrentPosition());

        mSeekInFlight = true;
        mInFlightSeekOriginMs = origin;
        mInFlightSeekTargetMs = clamped;
        mInFlightSeekStartedMs = SystemClock.elapsedRealtime();
        mSeekCompletedAtMs = 0L;
        mSeekRenderedAtMs = 0L;

        mCurrentTimeLabel.setText(formatTime(clamped));
        mTotalTimeLabel.setText(formatTime(dur));
        mSeekBar.setEnabled(true);
        mSeekBar.setProgress((int) Math.max(0, Math.min(1000, clamped * 1000L / dur)));
        mBufferingSpinner.setVisibility(View.VISIBLE);
        showCenterBadge(!TextUtils.isEmpty(customBadge)
                ? customBadge
                : ("跳转至 " + formatTime(clamped) + " / " + formatTime(dur)));
        Log.d(TAG, "performSeekTo: origin=" + origin + "ms target=" + clamped + "ms dur=" + dur + "ms");
        mPlayer.seekTo(clamped);
    }

    private void clearInFlightSeek() {
        mSeekInFlight = false;
        mInFlightSeekTargetMs = -1L;
        mInFlightSeekOriginMs = -1L;
        mInFlightSeekStartedMs = 0L;
        mSeekCompletedAtMs = 0L;
        mSeekRenderedAtMs = 0L;
    }

    private void resetSeekState() {
        mHandler.removeCallbacks(mCommitDpadSeekRunnable);
        mIsTouchSeeking = false;
        mIsDpadSeeking = false;
        mDpadSeekHadRepeat = false;
        mPendingSeekTargetMs = -1L;
        clearInFlightSeek();
    }

    private void playPrevious() {
        if (mRawPlaylist.isEmpty()) return;
        int prev = (mCurrentIndex - 1 + mRawPlaylist.size()) % mRawPlaylist.size();
        playItemAtRawIndex(prev);
        showCenterBadge("上一集：" + mRawPlaylist.get(prev).title);
    }

    private void playNext() {
        if (mRawPlaylist.isEmpty()) return;
        int next = (mCurrentIndex + 1) % mRawPlaylist.size();
        playItemAtRawIndex(next);
        showCenterBadge("下一集：" + mRawPlaylist.get(next).title);
    }

    private void retryCurrent() {
        if (!TextUtils.isEmpty(mPlayingUrl)) {
            showCenterBadge("正在重播…");
            playItemAtRawIndex(mCurrentIndex);
        }
    }

    private void setPlaybackSpeed(float speed) {
        mPlaybackSpeed = speed;
        if (mPlayer != null) {
            mPlayer.setSpeed(speed);
        }
        mSpeedQuickBtn.setText(String.format(Locale.US, "倍速 %.2gx", speed));
        showCenterBadge(String.format(Locale.US, "播放倍速：%.2gx", speed));
    }

    private void cyclePlaybackSpeed() {
        float[] speeds = new float[]{1.0f, 1.25f, 1.5f, 2.0f, 3.0f, 0.5f, 0.8f};
        int nextIdx = 0;
        for (int i = 0; i < speeds.length; i++) {
            if (Math.abs(mPlaybackSpeed - speeds[i]) < 0.03f) {
                nextIdx = (i + 1) % speeds.length;
                break;
            }
        }
        setPlaybackSpeed(speeds[nextIdx]);
    }

    private void toggleHud() {
        mShowHud = !mShowHud;
        mPrefs.edit().putBoolean("show_hud", mShowHud).apply();
        if (mPlayer != null) {
            mPlayer.setShouldShowHudView(mShowHud);
        }
        if (mHudView != null) {
            mHudView.setVisibility(mShowHud ? View.VISIBLE : View.GONE);
        }
        showCenterBadge(mShowHud ? "已开启统计 HUD" : "已关闭统计 HUD");
    }

    // ==================== Snapshot & Recording (1:1 port of macOS Aura) ====================

    private void captureSnapshot() {
        if (mPlayer == null) return;
        final int snapType = mSnapshotType;
        final boolean asJpg = "jpg".equalsIgnoreCase(mSnapshotFormat);
        showCenterBadge("正在截图…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = mPlayer.getSnapshot(snapType);
                if (bmp == null) {
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showCenterBadge("截图失败（当前渲染帧不可读或处于零拷贝模式）");
                        }
                    });
                    return;
                }
                try {
                    File dir = new File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "AuraSnapshots");
                    if (!dir.exists()) dir.mkdirs();
                    String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                    final File outFile = new File(dir, "Aura_" + ts + (asJpg ? ".jpg" : ".png"));
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        bmp.compress(asJpg ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG, 95, fos);
                    }
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showCenterBadge("截图已保存：" + outFile.getName());
                        }
                    });
                } catch (final Exception e) {
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showCenterBadge("保存截图失败：" + e.getMessage());
                        }
                    });
                }
            }
        }, "Aura-Snapshot").start();
    }

    private void toggleRecording() {
        if (mPlayer == null) return;
        if (!mIsRecording) {
            File dir = new File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "AuraRecords");
            if (!dir.exists()) dir.mkdirs();
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File outFile = new File(dir, "Record_" + ts + "." + mRecordFormat);
            int rc = (mRecordMethod == 0)
                    ? mPlayer.startFastRecord(outFile.getAbsolutePath())
                    : mPlayer.startExactRecord(outFile.getAbsolutePath());
            if (rc >= 0) {
                mIsRecording = true;
                mRecordBtn.setText("⏹ 停止录制");
                mRecordBtn.setTextColor(TvUiKit.COLOR_DANGER);
                TvUiKit.bindTvWhitePlateFocus(
                        mRecordBtn, AuraPalette.RED_SOFT, AuraPalette.RED_STROKE,
                        TvUiKit.COLOR_DANGER, AuraPalette.DANGER_ON_FOCUS, 10f, 1.04f, null);
                showCenterBadge("开始录制：" + outFile.getName());
            } else {
                showCenterBadge("启动录制失败 (" + rc + ")");
            }
        } else {
            if (mRecordMethod == 0) {
                mPlayer.stopFastRecord();
            } else {
                mPlayer.stopExactRecord();
            }
            mIsRecording = false;
            mRecordBtn.setText("● 录制");
            mRecordBtn.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
            TvUiKit.bindTvWhitePlateFocus(
                    mRecordBtn, AuraPalette.FILL, AuraPalette.HAIRLINE,
                    TvUiKit.COLOR_TEXT_PRIMARY, AuraPalette.ON_FOCUS, 10f, 1.04f, null);
            showCenterBadge("录制已完成并保存");
        }
    }

    private void showExternalSubtitlePicker() {
        final List<File> subs = new ArrayList<>();
        scanSubtitleFiles(Environment.getExternalStorageDirectory(), subs, 0);
        scanSubtitleFiles(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), subs, 0);
        scanSubtitleFiles(getExternalFilesDir(null), subs, 0);

        if (subs.isEmpty()) {
            showCenterBadge("未在本地存储找到 .srt / .ass 字幕文件");
            return;
        }

        final Dialog dlg = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER);
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);
        wrap.setBackgroundColor(0x99000000);
        int padH = TvUiKit.dp(this, 220);
        wrap.setPadding(padH, TvUiKit.dp(this, 56), padH, TvUiKit.dp(this, 56));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setBackground(TvUiKit.glassPanel(this, card, 24f, true, true));
        int inner = TvUiKit.dp(this, 22);
        card.setPadding(inner, TvUiKit.dp(this, 20), inner, inner);

        TextView title = new TextView(this);
        title.setText("选择外挂字幕 (.srt / .ass)");
        title.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(title, 17f, 600, true, -0.01f);
        card.addView(title);

        ScrollView scroll = new ScrollView(this);
        scroll.setClipChildren(true);
        scroll.setClipToPadding(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        int subListPad = TvUiKit.dp(this, 8);
        list.setPadding(subListPad, subListPad, subListPad, subListPad);
        View firstBtn = null;
        for (final File f : subs) {
            TextView btn = TvUiKit.makeActionButton(this, f.getName(), false);
            btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = TvUiKit.dp(this, 6);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    TvSounds.playSelect(AuraTvPlayerActivity.this);
                    dlg.dismiss();
                    if (mPlayer != null) {
                        boolean ok = mPlayer.loadThenActiveSubtitle(f.getAbsolutePath());
                        showCenterBadge(ok ? ("已挂载字幕：" + f.getName()) : "字幕加载失败");
                        buildActiveSettingsPage();
                    }
                }
            });
            if (firstBtn == null) firstBtn = btn;
            list.addView(btn, lp);
        }
        scroll.addView(list);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scrollLp.topMargin = TvUiKit.dp(this, 10);
        card.addView(scroll, scrollLp);

        TextView cancelBtn = TvUiKit.makeActionButton(this, "取消", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = TvUiKit.dp(this, 12);
        cLp.gravity = Gravity.END;
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TvSounds.playBack(AuraTvPlayerActivity.this);
                dlg.dismiss();
            }
        });
        card.addView(cancelBtn, cLp);

        wrap.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dlg.setContentView(wrap);
        dlg.show();
        if (firstBtn != null) {
            firstBtn.requestFocus();
        } else {
            cancelBtn.requestFocus();
        }
    }

    private void scanSubtitleFiles(File dir, List<File> out, int depth) {
        if (dir == null || depth > 2 || !dir.exists() || !dir.canRead() || out.size() >= 30) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isFile()) {
                String lower = f.getName().toLowerCase(Locale.US);
                if ((lower.endsWith(".srt") || lower.endsWith(".ass") || lower.endsWith(".ssa") || lower.endsWith(".vtt"))
                        && !out.contains(f)) {
                    out.add(f);
                }
            } else if (f.isDirectory() && !f.getName().startsWith(".")) {
                scanSubtitleFiles(f, out, depth + 1);
            }
        }
    }

    // ==================== Sidebar & OSD Visibility ====================

    private void toggleSidebar(boolean showPlaylist) {
        boolean currentlyVisible = (mSidebarContainer.getVisibility() == View.VISIBLE);
        boolean currentlyPlaylist = (mPlaylistPanel.getVisibility() == View.VISIBLE);

        if (currentlyVisible && (currentlyPlaylist == showPlaylist)) {
            closeSidebar();
            return;
        }

        boolean wasHidden = (mSidebarContainer.getVisibility() != View.VISIBLE);
        mSidebarContainer.animate().cancel();
        if (wasHidden) {
            mSidebarContainer.setTranslationX(0f);
            mSidebarContainer.setAlpha(0f);
            mSidebarContainer.setVisibility(View.VISIBLE);
            if (mSurfaceView != null && mSidebarContainer.getParent() instanceof ViewGroup) {
                ((ViewGroup) mSidebarContainer.getParent()).requestTransparentRegion(mSurfaceView);
            }
            mSidebarContainer.animate()
                    .alpha(1f)
                    .setDuration(180)
                    .setInterpolator(AuraPalette.easeOut())
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            if (mSurfaceView != null && mSidebarContainer.getParent() instanceof ViewGroup) {
                                ((ViewGroup) mSidebarContainer.getParent()).requestTransparentRegion(mSurfaceView);
                            }
                            mSidebarContainer.invalidate();
                        }
                    })
                    .start();
            TvSounds.playMove(this);
        }
        setOsdVisible(true);
        mHandler.removeCallbacks(mAutoHideOsdRunnable);

        if (showPlaylist) {
            mPlaylistPanel.setVisibility(View.VISIBLE);
            mSettingsPanel.setVisibility(View.GONE);
            scrollToPlayingItem();
        } else {
            mPlaylistPanel.setVisibility(View.GONE);
            mSettingsPanel.setVisibility(View.VISIBLE);
            mSuppressSettingsTabFocusSwitch = true;
            switchSettingsTab(mActiveSettingsTab);
            mSettingsTabBtns[mActiveSettingsTab].requestFocus();
            mSuppressSettingsTabFocusSwitch = false;
        }
    }

    private void closeSidebar() {
        mSidebarContainer.animate().cancel();
        mSidebarContainer.setVisibility(View.GONE);
        mSidebarContainer.setAlpha(1f);
        mSidebarContainer.setTranslationX(0f);
        scheduleOsdAutoHide();
    }

    private void scrollToPlayingItem() {
        if (mCurrentIndex >= 0 && mCurrentIndex < mRawPlaylist.size()) {
            PlaylistItemMeta current = mRawPlaylist.get(mCurrentIndex);
            final int displayIdx = mDisplayPlaylist.indexOf(current);
            if (displayIdx >= 0) {
                mPlaylistRecycler.scrollToPosition(displayIdx);
                mPlaylistRecycler.post(new Runnable() {
                    @Override
                    public void run() {
                        RecyclerView.ViewHolder vh = mPlaylistRecycler.findViewHolderForAdapterPosition(displayIdx);
                        if (vh != null && vh.itemView != null) {
                            vh.itemView.requestFocus();
                        }
                    }
                });
            }
        }
    }

    private void setOsdVisible(boolean visible) {
        mTopBar.animate().cancel();
        mBottomBar.animate().cancel();
        if (visible) {
            boolean wasHidden = (mTopBar.getVisibility() != View.VISIBLE);
            mTopBar.setVisibility(View.VISIBLE);
            mBottomBar.setVisibility(View.VISIBLE);
            if (wasHidden) {
                mTopBar.setAlpha(0f);
                mBottomBar.setAlpha(0f);
                mTopBar.animate().alpha(1f).setDuration(180).setInterpolator(AuraPalette.easeOut()).start();
                mBottomBar.animate().alpha(1f).setDuration(180).setInterpolator(AuraPalette.easeOut()).start();
            } else {
                mTopBar.setAlpha(1f);
                mBottomBar.setAlpha(1f);
            }
            if (mSeekBar != null && mSeekBar.isEnabled()) {
                mSeekBar.requestFocus();
            } else if (mRetryBtn != null) {
                mRetryBtn.requestFocus();
            }
            scheduleOsdAutoHide();
        } else {
            mTopBar.setVisibility(View.GONE);
            mBottomBar.setVisibility(View.GONE);
            mTopBar.setAlpha(1f);
            mBottomBar.setAlpha(1f);
            mHandler.removeCallbacks(mAutoHideOsdRunnable);
        }
    }

    private void scheduleOsdAutoHide() {
        mHandler.removeCallbacks(mAutoHideOsdRunnable);
        mHandler.postDelayed(mAutoHideOsdRunnable, OSD_AUTO_HIDE_MS);
    }

    private void showCenterBadge(String text) {
        if (mCenterPlayPauseIcon != null) {
            mHandler.removeCallbacks(mHideCenterPlayPauseRunnable);
            mCenterPlayPauseIcon.animate().cancel();
            mCenterPlayPauseIcon.setVisibility(View.GONE);
        }
        mCenterOsdBadge.setText(text);
        mCenterOsdBadge.setVisibility(View.VISIBLE);
        mHandler.removeCallbacks(mHideCenterBadgeRunnable);
        mHandler.postDelayed(mHideCenterBadgeRunnable, 2000);
    }

    private void showCenterPlayPauseIcon(boolean playing) {
        if (mCenterOsdBadge != null) {
            mHandler.removeCallbacks(mHideCenterBadgeRunnable);
            mCenterOsdBadge.setVisibility(View.GONE);
        }
        if (mCenterPlayPauseIcon == null) return;
        mHandler.removeCallbacks(mHideCenterPlayPauseRunnable);
        mCenterPlayPauseIcon.animate().cancel();
        mCenterPlayPauseIcon.setPlaying(playing);
        mCenterPlayPauseIcon.setAlpha(0f);
        mCenterPlayPauseIcon.setVisibility(View.VISIBLE);
        mCenterPlayPauseIcon.animate().alpha(1f).setDuration(120).start();
        mHandler.postDelayed(mHideCenterPlayPauseRunnable, 2000);
    }

    private void updateProgressUI() {
        if (mPlayer == null || mIsTouchSeeking || mIsDpadSeeking) return;
        long pos = mPlayer.getCurrentPosition();
        long dur = mPlayer.getDuration();
        if (mSeekInFlight && dur > 0) {
            long now = SystemClock.elapsedRealtime();
            long elapsed = now - mInFlightSeekStartedMs;
            long delta = Math.abs(mInFlightSeekTargetMs - mInFlightSeekOriginMs);
            long distToTarget = Math.abs(pos - mInFlightSeekTargetMs);
            long distToOrigin = Math.abs(pos - mInFlightSeekOriginMs);
            long nearThreshold = Math.min(8_000L, Math.max(2_500L, delta / 2L));
            boolean clockMovedNearTarget = mSeekCompletedAtMs > 0L
                    && distToTarget <= nearThreshold
                    && (delta < 4_000L || distToTarget < distToOrigin)
                    && (mSeekRenderedAtMs > 0L || pos != mInFlightSeekTargetMs || (now - mSeekCompletedAtMs) >= 600L);
            boolean renderedAndSettled = mSeekRenderedAtMs > 0L
                    && (now - mSeekRenderedAtMs) >= 600L;
            boolean completedGraceDone = mSeekCompletedAtMs > 0L
                    && (now - mSeekCompletedAtMs) >= SEEK_COMPLETE_GRACE_MS;
            boolean timedOut = elapsed >= SEEK_IN_FLIGHT_TIMEOUT_MS;
            if (!clockMovedNearTarget && !renderedAndSettled && !completedGraceDone && !timedOut) {
                mCurrentTimeLabel.setText(formatTime(mInFlightSeekTargetMs));
                mTotalTimeLabel.setText(formatTime(dur));
                int targetProgress = (int) (mInFlightSeekTargetMs * 1000L / dur);
                mSeekBar.setProgress(Math.max(0, Math.min(1000, targetProgress)));
                mSeekBar.setEnabled(true);
                return;
            }
            Log.d(TAG, "inFlightSeek cleared: pos=" + pos + "ms target=" + mInFlightSeekTargetMs
                    + "ms near=" + clockMovedNearTarget + " rendered=" + renderedAndSettled
                    + " grace=" + completedGraceDone + " timeout=" + timedOut);
            clearInFlightSeek();
            mBufferingSpinner.setVisibility(View.GONE);
        }
        mCurrentTimeLabel.setText(formatTime(pos));
        if (dur > 0) {
            mTotalTimeLabel.setText(formatTime(dur));
            int progress = (int) (pos * 1000L / dur);
            mSeekBar.setProgress(Math.max(0, Math.min(1000, progress)));
            mSeekBar.setEnabled(true);
            if (mIsPrepared && mPlayingEpisode != null && mPlayer.isPlaying() && pos > 3000) {
                long nowMs = SystemClock.elapsedRealtime();
                if (nowMs - mLastPeriodicHistorySaveMs >= 10000L) {
                    mLastPeriodicHistorySaveMs = nowMs;
                    mPlayingEpisode.save(this, pos, dur);
                }
            }
        } else {
            mTotalTimeLabel.setText("00:00");
            mSeekBar.setProgress(0);
            mSeekBar.setEnabled(false);
        }
    }

    private static String formatTime(long ms) {
        if (ms <= 0) return "00:00";
        long totalSec = ms / 1000;
        long h = totalSec / 3600;
        long m = (totalSec % 3600) / 60;
        long s = totalSec % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    // ==================== TV Remote D-Pad Key Handling ====================

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_DOWN && mBottomBar.getVisibility() == View.VISIBLE) {
            scheduleOsdAutoHide();
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        boolean osdVisible = (mBottomBar.getVisibility() == View.VISIBLE);
        boolean sidebarVisible = (mSidebarContainer.getVisibility() == View.VISIBLE);

        if (keyCode == KeyEvent.KEYCODE_MENU) {
            toggleSidebar(false);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || keyCode == KeyEvent.KEYCODE_SPACE) {
            togglePlayPause();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE) {
            if (mPlayer != null && mPlayer.isPlaying()) {
                mPlayer.pause();
                showCenterPlayPauseIcon(false);
                scheduleOsdAutoHide();
            }
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY) {
            if (mPlayer != null && !mPlayer.isPlaying()) {
                mPlayer.start();
                showCenterPlayPauseIcon(true);
                scheduleOsdAutoHide();
            }
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
            playNext();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            playPrevious();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_REWIND) {
            stepDpadSeek(-1, event.getRepeatCount());
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
            stepDpadSeek(1, event.getRepeatCount());
            return true;
        }

        if (keyCode == KeyEvent.KEYCODE_BACK && mBackInvokedCallback == null) {
            handleBackAction();
            return true;
        }

        // When OSD & Sidebar are hidden, map D-Pad directly to TV player shortcuts!
        if (!osdVisible && !sidebarVisible) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                setOsdVisible(true);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                stepDpadSeek(-1, event.getRepeatCount());
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                stepDpadSeek(1, event.getRepeatCount());
                return true;
            }
        } else {
            if (mIsDpadSeeking && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                stepDpadSeek(keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1, event.getRepeatCount());
                return true;
            }
            scheduleOsdAutoHide();
        }

        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (mIsDpadSeeking && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                || keyCode == KeyEvent.KEYCODE_MEDIA_REWIND
                || keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)) {
            onDpadSeekKeyUp();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    // ==================== Picture-in-Picture & Lifecycle ====================

    private boolean isPictureInPictureSupported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    private void enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isPictureInPictureSupported()) {
            Api26PipHelper.enterPip(this, mPlayer);
        }
    }

    private static final class Api26PipHelper {
        @android.annotation.TargetApi(Build.VERSION_CODES.O)
        static void enterPip(Activity activity, FSPlayer player) {
            try {
                PictureInPictureParams.Builder b = new PictureInPictureParams.Builder();
                if (player != null && player.getVideoWidth() > 0 && player.getVideoHeight() > 0) {
                    b.setAspectRatio(new Rational(player.getVideoWidth(), player.getVideoHeight()));
                }
                activity.enterPictureInPictureMode(b.build());
            } catch (Exception ignored) {
            }
        }
    }

    private void saveCurrentPlaybackHistory() {
        if (mPlayer == null || TextUtils.isEmpty(mPlayingUrl)) return;
        try {
            long pos = (mSeekInFlight && mInFlightSeekTargetMs >= 0L)
                    ? mInFlightSeekTargetMs
                    : mPlayer.getCurrentPosition();
            long dur = mPlayer.getDuration();
            if (mIsPrepared && mPlayingEpisode != null && pos > 0) {
                mPlayingEpisode.save(this, pos, dur);
            }
            if (dur > 0 && pos > 3000) {
                mHistoryPrefs.edit().putLong(
                        mPlayingEpisode != null ? mPlayingEpisode.rawUrl : mPlayingUrl, pos).apply();
            }
        } catch (Exception ignored) {
        }
    }

    private void releasePlayer() {
        resetSeekState();
        final FSPlayer old = mPlayer;
        final boolean wasRecording = mIsRecording;
        final int recordMethod = mRecordMethod;
        mPlayer = null;
        mIsPrepared = false;
        mIsRecording = false;
        if (old != null) {
            try {
                old.setOnPreparedListener(null);
                old.setOnVideoSizeChangedListener(null);
                old.setOnSeekCompleteListener(null);
                old.setOnInfoListener(null);
                old.setOnCompletionListener(null);
                old.setOnErrorListener(null);
                old.setOnTimedTextListener(null);
                old.setShouldShowHudView(false);
                old.attachHudView(null);
                old.setDisplay(null);
            } catch (Exception ignored) {
            }
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (wasRecording) {
                            if (recordMethod == 0) old.stopFastRecord();
                            else old.stopExactRecord();
                        }
                        old.stop();
                    } catch (Exception ignored) {
                    }
                    try {
                        old.release();
                    } catch (Exception ignored) {
                    }
                }
            }, "aura-tv-vod-release").start();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        mIsActivityStarted = true;
        if (mAutoPausedOnStop && mPlayer != null && mIsPrepared) {
            mAutoPausedOnStop = false;
            mPlayer.start();
            scheduleOsdAutoHide();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        MobileUserStore.getInstance(this).addListener(mUserStoreListener);
        MobileDownloadManager.getInstance(this).addListener(mDownloadListener);
        updateVodActionButtons();
        mHandler.post(mProgressPoller);
    }

    @Override
    protected void onPause() {
        super.onPause();
        MobileUserStore.getInstance(this).removeListener(mUserStoreListener);
        MobileDownloadManager.getInstance(this).removeListener(mDownloadListener);
        saveCurrentPlaybackHistory();
    }

    @Override
    protected void onStop() {
        super.onStop();
        mIsActivityStarted = false;
        mHandler.removeCallbacks(mProgressPoller);
        mHandler.removeCallbacks(mAutoHideOsdRunnable);
        mHandler.removeCallbacks(mHideCenterBadgeRunnable);
        mHandler.removeCallbacks(mHideCenterPlayPauseRunnable);
        mHandler.removeCallbacks(mCommitDpadSeekRunnable);
        mIsTouchSeeking = false;
        mIsDpadSeeking = false;
        mDpadSeekHadRepeat = false;
        mPendingSeekTargetMs = -1L;
        if (isFinishing()) {
            releasePlayer();
        } else if (mPlayer != null) {
            if (mIsPrepared) {
                if (mPlayer.isPlaying()) {
                    mAutoPausedOnStop = true;
                    mPlayer.pause();
                }
            } else {
                mAutoPausedOnStop = true;
            }
        }
    }

    private void handleBackAction() {
        if (mSidebarContainer != null && mSidebarContainer.getVisibility() == View.VISIBLE) {
            closeSidebar();
            return;
        }
        if (mBottomBar != null && mBottomBar.getVisibility() == View.VISIBLE) {
            setOsdVisible(false);
            return;
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        handleBackAction();
    }

    private void registerPredictiveBackHandler() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            mBackInvokedCallback = Api33BackHelper.register(this, new Runnable() {
                @Override
                public void run() {
                    handleBackAction();
                }
            });
        }
    }

    private void unregisterPredictiveBackHandler() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && mBackInvokedCallback != null) {
            Api33BackHelper.unregister(this, mBackInvokedCallback);
            mBackInvokedCallback = null;
        }
    }

    private static final class Api33BackHelper {
        @android.annotation.TargetApi(Build.VERSION_CODES.TIRAMISU)
        static Object register(Activity activity, final Runnable onBack) {
            android.window.OnBackInvokedCallback cb = new android.window.OnBackInvokedCallback() {
                @Override
                public void onBackInvoked() {
                    onBack.run();
                }
            };
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb);
            return cb;
        }

        @android.annotation.TargetApi(Build.VERSION_CODES.TIRAMISU)
        static void unregister(Activity activity, Object callback) {
            if (callback instanceof android.window.OnBackInvokedCallback) {
                activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                        (android.window.OnBackInvokedCallback) callback);
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (sActiveInstance != null && sActiveInstance.get() == this) {
            sActiveInstance = null;
        }
        unregisterPredictiveBackHandler();
        releasePlayer();
        super.onDestroy();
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
        applyVideoViewportLayout();
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        if (mSurfaceView == null || holder != mSurfaceView.getHolder()) return;
        mSurfaceHolder = null;
        if (mPlayer != null) {
            mPlayer.setDisplay(null);
        }
    }

    private static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }

    // ==================== Playlist RecyclerView Adapter ====================

    private class PlaylistAdapter extends RecyclerView.Adapter<PlaylistAdapter.VH> {

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int padH = TvUiKit.dp(ctx, 10);
            int padV = TvUiKit.dp(ctx, 8);
            row.setPadding(padH, padV, padH, padV);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = TvUiKit.dp(ctx, 5);
            row.setLayoutParams(lp);

            TextView groupBadge = TvUiKit.makeBadge(ctx, "频道", TvUiKit.COLOR_ACCENT_BRIGHT);
            row.addView(groupBadge);

            TextView titleTv = new TextView(ctx);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tLp.leftMargin = TvUiKit.dp(ctx, 8);
            tLp.rightMargin = TvUiKit.dp(ctx, 6);
            row.addView(titleTv, tLp);

            TextView delBtn = new TextView(ctx);
            delBtn.setText("✕");
            delBtn.setTextColor(TvUiKit.COLOR_TEXT_MUTED);
            delBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            delBtn.setPadding(TvUiKit.dp(ctx, 6), TvUiKit.dp(ctx, 2), TvUiKit.dp(ctx, 6), TvUiKit.dp(ctx, 2));
            row.addView(delBtn);

            return new VH(row, groupBadge, titleTv, delBtn);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            final PlaylistItemMeta item = mDisplayPlaylist.get(position);
            final int rawIdx = mRawPlaylist.indexOf(item);
            boolean isPlaying = (rawIdx == mCurrentIndex);

            if (!TextUtils.isEmpty(item.group)) {
                holder.groupBadge.setText(item.group);
                holder.groupBadge.setVisibility(View.VISIBLE);
            } else {
                holder.groupBadge.setVisibility(View.GONE);
            }

            boolean isOffline = (item instanceof TvVodEpisode)
                    && !TextUtils.isEmpty(((TvVodEpisode) item).localPath(AuraTvPlayerActivity.this));
            String displayName = !TextUtils.isEmpty(item.title) ? item.title : item.url;
            String label = (isPlaying ? "▶ " : ((rawIdx + 1) + ". "))
                    + (isOffline ? "↓ " : "")
                    + displayName;
            holder.titleTv.setText(label);
            holder.bindItem(isPlaying, isOffline);
            holder.itemView.setFocusable(true);
            holder.itemView.setClickable(true);
            holder.itemView.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override
                public void onFocusChange(View v, boolean hasFocus) {
                    holder.applyStyle(hasFocus);
                }
            });

            holder.itemView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (rawIdx >= 0) {
                        playItemAtRawIndex(rawIdx);
                    }
                }
            });

            holder.delBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (mRawPlaylist.size() <= 1 || rawIdx < 0) return;
                    mRawPlaylist.remove(rawIdx);
                    if (mCurrentIndex >= mRawPlaylist.size()) {
                        mCurrentIndex = Math.max(0, mRawPlaylist.size() - 1);
                    }
                    rebuildDisplayPlaylist();
                }
            });
        }

        @Override
        public int getItemCount() {
            return mDisplayPlaylist.size();
        }

        class VH extends RecyclerView.ViewHolder {
            final TextView groupBadge;
            final TextView titleTv;
            final TextView delBtn;
            boolean isPlaying;
            boolean isOffline;

            VH(View itemView, TextView groupBadge, TextView titleTv, TextView delBtn) {
                super(itemView);
                this.groupBadge = groupBadge;
                this.titleTv = titleTv;
                this.delBtn = delBtn;
            }

            void bindItem(boolean playing, boolean offline) {
                this.isPlaying = playing;
                this.isOffline = offline;
                applyStyle(itemView.hasFocus());
            }

            void applyStyle(boolean hasFocus) {
                Context ctx = itemView.getContext();
                int normalBg = isPlaying ? AuraPalette.BLUE_SOFT : 0x14FFFFFF;
                int normalStroke = isPlaying ? 0x665AC8FA : Color.TRANSPARENT;
                itemView.setBackground(TvUiKit.smoothRect(
                        hasFocus ? AuraPalette.FOCUS : normalBg,
                        TvUiKit.dp(ctx, 11f),
                        hasFocus ? 0x33FFFFFF : normalStroke,
                        TvUiKit.dp(ctx, 1f)
                ));
                titleTv.setTextColor(hasFocus
                        ? AuraPalette.ON_FOCUS
                        : (isPlaying ? TvUiKit.COLOR_ACCENT_BRIGHT
                                : (isOffline ? TvUiKit.COLOR_SUCCESS : TvUiKit.COLOR_TEXT_PRIMARY)));
                titleTv.setTypeface((isPlaying || hasFocus) ? AuraFonts.semiBold(ctx) : AuraFonts.medium(ctx));
                delBtn.setTextColor(hasFocus ? AuraPalette.ON_FOCUS_SECONDARY : TvUiKit.COLOR_TEXT_MUTED);
                float targetScale = hasFocus ? 1.02f : 1.0f;
                itemView.animate().scaleX(targetScale).scaleY(targetScale)
                        .setDuration(130)
                        .setInterpolator(AuraPalette.easeOut())
                        .start();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    itemView.setTranslationZ(hasFocus ? TvUiKit.dp(ctx, 5) : 0f);
                }
            }
        }
    }

    private static final class CenterPlayPauseView extends View {
        private final Paint mIconPaint;
        private final Path mPlayPath = new Path();
        private final RectF mBarRect = new RectF();
        private boolean mPlaying;

        CenterPlayPauseView(Context context) {
            super(context);
            setFocusable(false);
            setClickable(false);

            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(AuraPalette.BG_VIDEO_GLASS);
            bg.setStroke(TvUiKit.dp(context, 1.5f), AuraPalette.HAIRLINE_STRONG);
            setBackground(bg);

            mIconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            mIconPaint.setColor(Color.WHITE);
            mIconPaint.setStyle(Paint.Style.FILL);
        }

        void setPlaying(boolean playing) {
            mPlaying = playing;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float cx = w * 0.5f;
            float cy = h * 0.5f;

            if (mPlaying) {
                float triH = h * 0.38f;
                float triW = triH * 0.86f;
                float left = cx - triW * 0.40f;
                float right = left + triW;
                mPlayPath.reset();
                mPlayPath.moveTo(left, cy - triH * 0.5f);
                mPlayPath.lineTo(right, cy);
                mPlayPath.lineTo(left, cy + triH * 0.5f);
                mPlayPath.close();
                mIconPaint.setPathEffect(new CornerPathEffect(TvUiKit.dp(getContext(), 2.5f)));
                canvas.drawPath(mPlayPath, mIconPaint);
                mIconPaint.setPathEffect(null);
            } else {
                float barH = h * 0.36f;
                float barW = w * 0.105f;
                float gap = w * 0.11f;
                float radius = barW * 0.35f;
                float top = cy - barH * 0.5f;
                float bottom = cy + barH * 0.5f;

                mBarRect.set(cx - gap * 0.5f - barW, top, cx - gap * 0.5f, bottom);
                canvas.drawRoundRect(mBarRect, radius, radius, mIconPaint);

                mBarRect.set(cx + gap * 0.5f, top, cx + gap * 0.5f + barW, bottom);
                canvas.drawRoundRect(mBarRect, radius, radius, mIconPaint);
            }
        }
    }
}
