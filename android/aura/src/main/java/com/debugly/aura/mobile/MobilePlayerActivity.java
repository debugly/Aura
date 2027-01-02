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
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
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
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.debugly.aura.mobile.MobileDownloadManager.DownloadTask;
import com.debugly.aura.remote.PairedDeviceStore.PairedDevice;
import com.debugly.aura.remote.QrScanActivity;
import com.debugly.aura.remote.RemoteCastClient;
import com.debugly.aura.remote.RemoteCastClient.CastItem;
import com.debugly.aura.remote.RemoteCastHelper;
import com.debugly.aura.remote.RemoteProtocol;
import com.debugly.aura.tv.model.TVBoxModels.PlayEpisode;
import com.debugly.aura.tv.model.TVBoxModels.PlaySource;
import com.debugly.aura.tv.model.TVBoxModels.PlaylistItemMeta;
import com.debugly.aura.tv.model.TVBoxModels.Site;
import com.debugly.aura.tv.model.TVBoxModels.VodItem;
import com.debugly.aura.tv.source.TVBoxSourceManager;
import com.debugly.aura.ui.AuraFonts;
import com.debugly.aura.ui.AuraPalette;
import com.debugly.fsplayer.player.FSHudView;
import com.debugly.fsplayer.player.FSPlayer;
import com.debugly.fsplayer.player.IMediaPlayer;
import com.debugly.fsplayer.player.misc.FSTrackInfo;
import com.debugly.fsplayer.player.misc.ITrackInfo;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Dedicated mobile VOD Player Activity.
 * - Portrait mode: Top 16:9 player + bottom companion panel (title, quick controls, full episode grid)
 * - Landscape mode: Immersive fullscreen player with lock screen, edge-to-edge HUD, bottom-sheet settings & episodes
 * - Native mobile gestures:
 *   - Single tap: toggle controls
 *   - Double tap: play/pause
 *   - Long press: temporary 2.0x speed boost
 *   - Horizontal drag: seek preview
 *   - Left vertical drag: brightness
 *   - Right vertical drag: volume
 */
public class MobilePlayerActivity extends Activity implements SurfaceHolder.Callback {

    private static final String PREFS_PLAYER = "aura_tv_player_prefs_v1";
    private static final int CONTROLS_AUTO_HIDE_MS = 4000;
    private static final int REQ_CAST_SCAN_QR = 5201;
    private static final long SEEK_IN_FLIGHT_TIMEOUT_MS = 12_000L;
    private static final long SEEK_COMPLETE_GRACE_MS = 1_800L;

    private static VodItem sPendingVodItem;
    private static Site sPendingSite;
    private static List<PlaylistItemMeta> sPendingPlaylist;
    private static int sPendingStartIndex = 0;
    private static String sPendingSourceName = null;
    private static int sPendingSourceIndex = -1;
    private static String sPendingEpisodeTitle = null;
    private static String sPendingEpisodeUrl = null;
    private static long sPendingSeekMs = 0L;

    private static void clearPendingLaunchParams() {
        sPendingVodItem = null;
        sPendingSite = null;
        sPendingPlaylist = null;
        sPendingStartIndex = 0;
        sPendingSourceName = null;
        sPendingSourceIndex = -1;
        sPendingEpisodeTitle = null;
        sPendingEpisodeUrl = null;
        sPendingSeekMs = 0L;
    }

    public static void launchWithVod(Context context, VodItem vodItem, Site site) {
        clearPendingLaunchParams();
        sPendingVodItem = vodItem;
        sPendingSite = site;
        Intent intent = new Intent(context, MobilePlayerActivity.class);
        context.startActivity(intent);
    }

    public static void launchWithPlaylist(Context context, List<PlaylistItemMeta> playlist, int startIndex) {
        clearPendingLaunchParams();
        sPendingPlaylist = playlist != null ? new ArrayList<>(playlist) : new ArrayList<PlaylistItemMeta>();
        sPendingStartIndex = startIndex;
        Intent intent = new Intent(context, MobilePlayerActivity.class);
        context.startActivity(intent);
    }

    public static void launchFromWatchHistory(Context context, MobileUserStore.WatchHistoryEntry entry) {
        if (entry == null) return;
        clearPendingLaunchParams();
        if (entry.vodItem != null) {
            sPendingVodItem = MobileUserStore.cloneVodItem(entry.vodItem);
            sPendingSite = MobileUserStore.cloneSite(entry.site);
        }
        sPendingSourceName = entry.sourceName;
        sPendingSourceIndex = entry.sourceIndex;
        sPendingStartIndex = entry.episodeIndex;
        sPendingEpisodeTitle = entry.episodeTitle;
        sPendingEpisodeUrl = entry.episodeUrl;
        // If nearly finished, restart from beginning cleanly
        sPendingSeekMs = entry.isNearlyFinished() ? 0L : Math.max(0L, entry.positionMs);
        if ((sPendingVodItem == null || ((sPendingVodItem.playSources == null || sPendingVodItem.playSources.isEmpty())
                && (sPendingSite == null || TextUtils.isEmpty(sPendingVodItem.vodId))))
                && !TextUtils.isEmpty(entry.episodeUrl)) {
            List<PlaylistItemMeta> single = new ArrayList<>();
            single.add(new PlaylistItemMeta(
                    entry.episodeUrl,
                    !TextUtils.isEmpty(entry.episodeTitle) ? entry.episodeTitle : entry.getDisplayTitle(),
                    entry.getPosterUrl(),
                    entry.sourceName,
                    false
            ));
            sPendingPlaylist = single;
            sPendingStartIndex = 0;
        }
        Intent intent = new Intent(context, MobilePlayerActivity.class);
        context.startActivity(intent);
    }

    public static void launchFromDownload(Context context, DownloadTask task) {
        if (task == null) return;
        clearPendingLaunchParams();
        MobileDownloadManager dm = MobileDownloadManager.getInstance(context);
        List<DownloadTask> sameDramaDone = dm.getCompletedTasksForDrama(task.dramaKey);

        VodItem vod = task.vodItem != null ? MobileUserStore.cloneVodItem(task.vodItem) : new VodItem();
        if (TextUtils.isEmpty(vod.vodName)) {
            vod.vodName = task.getDramaTitle();
        }
        String localPoster = task.getBestPosterPathOrUrl();
        if (!TextUtils.isEmpty(localPoster)) {
            vod.vodPic = localPoster;
        }
        if (vod.playSources == null || vod.playSources.isEmpty()) {
            PlaySource offlineSrc = new PlaySource();
            offlineSrc.sourceName = !TextUtils.isEmpty(task.sourceName) ? task.sourceName : "离线缓存";
            if (!sameDramaDone.isEmpty()) {
                for (DownloadTask done : sameDramaDone) {
                    offlineSrc.episodes.add(new PlayEpisode(
                            MobileProfilePanel.extractShortEpisodeLabel(done.episodeTitle, done.episodeIndex),
                            !TextUtils.isEmpty(done.rawUrl) ? done.rawUrl : done.localPath
                    ));
                }
            } else {
                offlineSrc.episodes.add(new PlayEpisode(
                        MobileProfilePanel.extractShortEpisodeLabel(task.episodeTitle, task.episodeIndex),
                        !TextUtils.isEmpty(task.rawUrl) ? task.rawUrl : task.localPath
                ));
            }
            vod.playSources = new ArrayList<>();
            vod.playSources.add(offlineSrc);
        }

        sPendingVodItem = vod;
        sPendingSite = MobileUserStore.cloneSite(task.site);
        sPendingSourceName = task.sourceName;
        sPendingSourceIndex = task.sourceIndex;
        sPendingStartIndex = task.episodeIndex;
        sPendingEpisodeTitle = task.episodeTitle;
        sPendingEpisodeUrl = !TextUtils.isEmpty(task.rawUrl) ? task.rawUrl : task.localPath;

        // Resume saved position if user previously watched this exact episode
        MobileUserStore.WatchHistoryEntry hist = MobileUserStore.getInstance(context).findWatchHistory(task.dramaKey);
        if (hist != null && !hist.isNearlyFinished()
                && (hist.episodeIndex == task.episodeIndex
                || (!TextUtils.isEmpty(task.episodeTitle) && task.episodeTitle.equals(hist.episodeTitle)))) {
            sPendingSeekMs = Math.max(0L, hist.positionMs);
        }

        Intent intent = new Intent(context, MobilePlayerActivity.class);
        context.startActivity(intent);
    }

    // Core Player
    private FSPlayer mPlayer;
    private FrameLayout mVideoContainer;
    private SurfaceView mSurfaceView;
    private SurfaceHolder mSurfaceHolder;
    private FSHudView mHudView;
    private View mBufferingSpinner;
    private TextView mErrorPill;
    private TextView mGestureBadge;
    private TextView mLongPressBadge;
    private boolean mIsPrepared = false;
    private boolean mIsSeekingByBar = false;
    private boolean mSeekInFlight = false;
    private long mInFlightSeekTargetMs = -1L;
    private long mInFlightSeekOriginMs = -1L;
    private long mInFlightSeekStartedMs = 0L;
    private long mSeekCompletedAtMs = 0L;
    private long mSeekRenderedAtMs = 0L;
    private boolean mIsLocked = false;
    private boolean mControlsVisible = true;
    private boolean mIsInPip = false;
    private boolean mIsActivityStarted = false;
    private boolean mIsPlayingState = false;
    private boolean mAutoPausedOnStop = false;
    private long mLastPlayStateChangeMs = 0L;

    // Overlay Controls
    private FrameLayout mControlsOverlay;
    private LinearLayout mTopControlBar;
    private TextView mOverlayTitleTv;
    private TextView mOverlaySpeedBtn;
    private TextView mOverlaySettingsBtn;
    private LinearLayout mOverlayCastBtn;
    private TextView mOverlayPipBtn;
    private MobileUiKit.PlayerIconView mLockBtn;
    private LinearLayout mBottomControlBar;
    private MobileUiKit.PlayerIconView mPlayPauseBtn;
    private TextView mCurrentTimeTv;
    private TextView mTotalTimeTv;
    private SeekBar mSeekBar;
    private TextView mOverlayEpisodesBtn;
    private MobileUiKit.PlayerIconView mFullscreenToggleBtn;

    // Portrait Companion Panel (hidden in landscape)
    private FrameLayout mOuterFrame;
    private ImageView mBackdropImg;
    private View mBackdropScrim;
    private LinearLayout mCompanionPanel;
    private LinearLayout mCompanionHeaderView;
    private TextView mCompanionTitleTv;
    private TextView mCompanionVodMetaTv;
    private LinearLayout mDramaActionRow;
    private LinearLayout mFavActionBtn;
    private MobileUiKit.PlayerIconView mFavActionIcon;
    private TextView mFavActionLabel;
    private LinearLayout mDownloadActionBtn;
    private MobileUiKit.PlayerIconView mDownloadActionIcon;
    private TextView mDownloadActionLabel;
    private Runnable mRefreshDownloadSheetCallback;
    private boolean mIsPlayingLocalOffline = false;
    private final MobileDownloadManager.DownloadListener mDownloadListener = new MobileDownloadManager.DownloadListener() {
        @Override
        public void onDownloadsChanged() {
            updateDownloadButtonVisual();
            if (mCompanionAdapter != null) {
                mCompanionAdapter.notifyDataSetChanged();
            }
            if (mRefreshDownloadSheetCallback != null) {
                mRefreshDownloadSheetCallback.run();
            }
        }
    };
    private TextView mCompanionDirectorTv;
    private TextView mCompanionCastTv;
    private TextView mCompanionSynopsisTv;
    private TextView mCompanionSynopsisToggleTv;
    private TextView mCompanionMetaTv;
    private HorizontalScrollView mSourceTabScroll;
    private LinearLayout mSourceTabContainer;
    private TextView mEpisodeSectionTitleTv;
    private TextView mEpisodeCountTv;
    private TextView mSortToggleBtn;
    private TextView mEmptyEpisodeTv;
    private RecyclerView mCompanionEpisodeGrid;
    private GridLayoutManager mCompanionGridManager;
    private CompanionEpisodeAdapter mCompanionAdapter;
    private String mLoadedBackdropUrl = "";
    private int mInsetLeft = 0;
    private int mInsetTop = 0;
    private int mCutoutTop = 0;
    private int mInsetRight = 0;
    private int mInsetBottom = 0;
    private final ExecutorService mBlurExecutor = Executors.newSingleThreadExecutor();
    private volatile int mBlurSeq = 0;

    // VOD Detail & Playlist
    private VodItem mVodItem;
    private Site mSite;
    private int mSelectedSourceIndex = 0;
    private boolean mReverseEpisodes = false;
    private boolean mSynopsisExpanded = false;
    private final List<PlaylistItemMeta> mPlaylist = new ArrayList<>();
    private int mCurrentIndex = 0;
    private int mPlayRequestSeq = 0;
    private int mPlayerSessionSeq = 0;
    private String mCurrentUrl = "";

    // Watch History Resume & Persistence State
    private String mResumeSourceName = null;
    private int mResumeSourceIndex = -1;
    private int mResumeEpisodeIndex = -1;
    private String mResumeEpisodeTitle = null;
    private String mResumeEpisodeUrl = null;
    private long mPendingResumeSeekMs = 0L;
    private long mLastKnownPositionMs = 0L;
    private long mLastKnownDurationMs = 0L;
    private long mLastHistorySaveMs = 0L;
    private static final long HISTORY_SAVE_INTERVAL_MS = 5000L;

    // Settings State
    private SharedPreferences mPrefs;
    private int mScalingMode = FSPlayer.FS_SCALING_MODE_ASPECT_FIT;
    private int mRotateZIndex = 0;
    private boolean mFlipH = false;
    private boolean mFlipV = false;
    private boolean mUseMediaCodec = true;
    private String mRendererBackend = "opengl"; // Safe mobile default (avoids Vulkan preTransform rotation bug)
    private String mSurfaceRendererBackend = null;
    private float mPlaybackSpeed = 1.0f;
    private float mPreLongPressSpeed = 1.0f;
    private boolean mIsLongPressSpeeding = false;
    private boolean mLoopPlay = false;
    private boolean mShowHud = false;

    // Touch Gesture State
    private GestureDetector mGestureDetector;
    private AudioManager mAudioManager;
    private static final int GESTURE_NONE = 0;
    private static final int GESTURE_SEEK = 1;
    private static final int GESTURE_BRIGHTNESS = 2;
    private static final int GESTURE_VOLUME = 3;
    private int mActiveGesture = GESTURE_NONE;
    private float mTouchDownX = 0f;
    private float mTouchDownY = 0f;
    private long mGestureStartPos = 0;
    private long mGestureTargetPos = 0;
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

    private final Runnable mHideGestureBadgeRunnable = new Runnable() {
        @Override
        public void run() {
            if (mGestureBadge != null) {
                mGestureBadge.setVisibility(View.GONE);
            }
        }
    };

    private final Runnable mProgressPollRunnable = new Runnable() {
        @Override
        public void run() {
            updatePlaybackProgress();
            mHandler.postDelayed(this, 500);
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
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        mPrefs = getSharedPreferences(PREFS_PLAYER, Context.MODE_PRIVATE);
        mAudioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        loadPreferences();

        FSPlayer.loadLibrariesOnce(null);

        mVodItem = sPendingVodItem;
        mSite = sPendingSite;
        mResumeSourceName = sPendingSourceName;
        mResumeSourceIndex = sPendingSourceIndex;
        mResumeEpisodeIndex = sPendingStartIndex;
        mResumeEpisodeTitle = sPendingEpisodeTitle;
        mResumeEpisodeUrl = sPendingEpisodeUrl;
        mPendingResumeSeekMs = sPendingSeekMs;

        if (mVodItem == null || (sPendingPlaylist != null && !sPendingPlaylist.isEmpty())) {
            if (sPendingPlaylist != null && !sPendingPlaylist.isEmpty()) {
                mPlaylist.addAll(sPendingPlaylist);
                mCurrentIndex = Math.max(0, Math.min(sPendingStartIndex, mPlaylist.size() - 1));
            }
            if (mVodItem == null && mPlaylist.isEmpty()) {
                Toast.makeText(this, "无可播放内容", Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
        }
        clearPendingLaunchParams();

        setupGestureDetector();
        mInsetTop = MobileUiKit.getStatusBarHeight(this);
        setupUI();
        applyOrientationLayout();
        MobileDownloadManager.getInstance(this).addListener(mDownloadListener);

        if (mVodItem != null) {
            populateVodInfo();
            if (mVodItem.playSources != null && !mVodItem.playSources.isEmpty()) {
                applyInitialVodSourceAndPlay();
            } else if (!TextUtils.isEmpty(mVodItem.vodId) && mSite != null) {
                loadFullVodDetail();
            } else if (!mPlaylist.isEmpty()) {
                refreshEpisodeHeaderAndGrid();
                playItemAt(mCurrentIndex);
            } else {
                mBufferingSpinner.setVisibility(View.GONE);
                refreshEpisodeHeaderAndGrid();
            }
        } else {
            hideVodDetailOnlyFields();
            refreshEpisodeHeaderAndGrid();
            playItemAt(mCurrentIndex);
        }
        mHandler.post(mProgressPollRunnable);
    }

    @Override
    protected void onStart() {
        super.onStart();
        mIsActivityStarted = true;
        if (mAutoPausedOnStop && mPlayer != null && mIsPrepared) {
            mAutoPausedOnStop = false;
            mIsPlayingState = true;
            mLastPlayStateChangeMs = SystemClock.elapsedRealtime();
            mPlayer.start();
            updatePlayPauseIcon(true);
            scheduleControlsAutoHide();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        mIsActivityStarted = false;
        saveCurrentWatchHistory(true);
        if (mPlayer != null && mIsPrepared && (mIsPlayingState || mPlayer.isPlaying())) {
            mAutoPausedOnStop = true;
            mIsPlayingState = false;
            mLastPlayStateChangeMs = SystemClock.elapsedRealtime();
            mPlayer.pause();
            updatePlayPauseIcon(false);
        }
    }

    @Override
    protected void onDestroy() {
        saveCurrentWatchHistory(true);
        mRefreshDownloadSheetCallback = null;
        MobileDownloadManager.getInstance(this).removeListener(mDownloadListener);
        mHandler.removeCallbacksAndMessages(null);
        releasePlayer();
        mReleaseExecutor.shutdown();
        mBlurExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (mCompanionGridManager != null) {
            int epSpan = MobileUiKit.screenWidthDp(this) >= 520 ? 5 : 3;
            if (mCompanionGridManager.getSpanCount() != epSpan) {
                mCompanionGridManager.setSpanCount(epSpan);
            }
        }
        applyOrientationLayout();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        mIsInPip = isInPictureInPictureMode;
        if (isInPictureInPictureMode) {
            setControlsVisible(false);
            mGestureBadge.setVisibility(View.GONE);
            mLongPressBadge.setVisibility(View.GONE);
            mCompanionPanel.setVisibility(View.GONE);
            if (mBackdropImg != null) mBackdropImg.setVisibility(View.GONE);
            if (mBackdropScrim != null) mBackdropScrim.setVisibility(View.GONE);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) mVideoContainer.getLayoutParams();
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.weight = 1f;
            lp.topMargin = 0;
            mVideoContainer.setLayoutParams(lp);
        } else {
            applyOrientationLayout();
            if (mIsActivityStarted && !isFinishing()) {
                updatePlayPauseIcon(mIsPlayingState);
                setControlsVisible(true);
            }
        }
    }

    private void loadPreferences() {
        mScalingMode = mPrefs.getInt("picture_fill_mode", FSPlayer.FS_SCALING_MODE_ASPECT_FIT);
        mUseMediaCodec = mPrefs.getBoolean("enable_hw_decode", true);
        // On mobile default to opengl unless user explicitly saved a mobile renderer choice
        mRendererBackend = mPrefs.getString("mobile_video_renderer", "opengl");
        mLoopPlay = mPrefs.getBoolean("loop_play", false);
        mShowHud = mPrefs.getBoolean("show_hud", false);
    }

    // ==================== UI Construction ====================

    private void setupUI() {
        mOuterFrame = new FrameLayout(this);
        mOuterFrame.setBackgroundColor(MobileUiKit.COLOR_BG_CANVAS);

        // Full-screen Gaussian-blurred poster backdrop computed off the UI thread
        mBackdropImg = new ImageView(this) {
            @Override
            public void setImageBitmap(final Bitmap bm) {
                final int seq = ++mBlurSeq;
                if (bm == null || bm.isRecycled()) {
                    super.setImageBitmap(null);
                    return;
                }
                final Bitmap copy;
                try {
                    copy = bm.copy(Bitmap.Config.ARGB_8888, false);
                } catch (Throwable t) {
                    super.setImageBitmap(bm);
                    return;
                }
                if (mBlurExecutor.isShutdown()) {
                    super.setImageBitmap(bm);
                    return;
                }
                mBlurExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        final Bitmap blurred = MobileUiKit.createBlurredBitmap(copy, 108, 9);
                        if (copy != null && !copy.isRecycled()) {
                            copy.recycle();
                        }
                        mHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (seq == mBlurSeq && !isFinishing() && !isDestroyed() && blurred != null) {
                                    applyBackdropBitmap(blurred);
                                } else if (blurred != null && !blurred.isRecycled()) {
                                    blurred.recycle();
                                }
                            }
                        });
                    }
                });
            }

            private void applyBackdropBitmap(Bitmap blurred) {
                super.setImageBitmap(blurred);
            }
        };
        mBackdropImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mOuterFrame.addView(mBackdropImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mBackdropScrim = new View(this);
        GradientDrawable scrimBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x78000000, 0xA6000000, 0xDB000000}
        );
        mBackdropScrim.setBackground(scrimBg);
        mOuterFrame.addView(mBackdropScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.TRANSPARENT);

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

        // Buffering Spinner (Liquid Glass pill)
        mBufferingSpinner = MobileUiKit.makeGlassSpinnerPill(this);
        mVideoContainer.addView(mBufferingSpinner);

        // Center Gesture Feedback Badge (Brightness / Volume / Seek)
        mGestureBadge = new TextView(this);
        mGestureBadge.setTextColor(Color.WHITE);
        AuraFonts.apply(mGestureBadge, 15f, 600, false, 0f);
        mGestureBadge.setGravity(Gravity.CENTER);
        mGestureBadge.setPadding(MobileUiKit.dp(this, 18), MobileUiKit.dp(this, 10),
                MobileUiKit.dp(this, 18), MobileUiKit.dp(this, 10));
        mGestureBadge.setBackground(MobileUiKit.liquidGlass(this, mGestureBadge, 16f, true, true));
        mGestureBadge.setVisibility(View.GONE);
        mVideoContainer.addView(mGestureBadge, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Top Long-Press 2.0x Speed Badge
        mLongPressBadge = new TextView(this);
        mLongPressBadge.setText("▶▶  2.0× 倍速播放中");
        mLongPressBadge.setTextColor(Color.WHITE);
        AuraFonts.apply(mLongPressBadge, 12.5f, 600, false, 0f);
        mLongPressBadge.setPadding(MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 6),
                MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 6));
        mLongPressBadge.setBackground(MobileUiKit.smoothSurface(
                0xD90A84FF, MobileUiKit.dp(this, 18), 0x44FFFFFF, MobileUiKit.dp(this, 1)));
        mLongPressBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams lpBadgeLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lpBadgeLp.topMargin = MobileUiKit.dp(this, 18);
        mVideoContainer.addView(mLongPressBadge, lpBadgeLp);

        // Touch Gesture Layer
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

        // Top Control Bar
        mTopControlBar = new LinearLayout(this);
        mTopControlBar.setOrientation(LinearLayout.HORIZONTAL);
        mTopControlBar.setGravity(Gravity.CENTER_VERTICAL);
        mTopControlBar.setBackground(MobileUiKit.verticalGradient(
                0xC8000000, Color.TRANSPARENT, 0f));
        mTopControlBar.setPadding(MobileUiKit.dp(this, 8), MobileUiKit.dp(this, 8),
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
        mTopControlBar.addView(backBtn, new LinearLayout.LayoutParams(
                MobileUiKit.dp(this, 36), MobileUiKit.dp(this, 36)));

        mOverlayTitleTv = new TextView(this);
        mOverlayTitleTv.setTextColor(Color.WHITE);
        AuraFonts.apply(mOverlayTitleTv, 14.5f, 600, false, 0f);
        mOverlayTitleTv.setSingleLine(true);
        mOverlayTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        mOverlayTitleTv.setVisibility(View.GONE);
        LinearLayout.LayoutParams otLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        otLp.leftMargin = MobileUiKit.dp(this, 10);
        otLp.rightMargin = MobileUiKit.dp(this, 8);
        mTopControlBar.addView(mOverlayTitleTv, otLp);

        mOverlaySettingsBtn = makeOverlayChip("设置");
        mOverlaySettingsBtn.setVisibility(View.GONE);
        mOverlaySettingsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettingsSheet();
            }
        });
        mTopControlBar.addView(mOverlaySettingsBtn);

        mOverlayCastBtn = RemoteCastHelper.makeOverlayCastButton(this, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onCastCurrentSourceClicked();
            }
        });
        LinearLayout.LayoutParams castLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        castLp.rightMargin = MobileUiKit.dp(this, 6);
        mTopControlBar.addView(mOverlayCastBtn, castLp);

        mOverlayPipBtn = makeOverlayChip("画中画");
        mOverlayPipBtn.setVisibility(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? View.VISIBLE : View.GONE);
        mOverlayPipBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterPipIfSupported();
            }
        });
        mTopControlBar.addView(mOverlayPipBtn);

        mControlsOverlay.addView(mTopControlBar, new FrameLayout.LayoutParams(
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

        // Bottom Control Bar (Single compact row: Play/Pause | Current Time | SeekBar | Total Time | Fullscreen)
        mBottomControlBar = new LinearLayout(this);
        mBottomControlBar.setOrientation(LinearLayout.HORIZONTAL);
        mBottomControlBar.setGravity(Gravity.CENTER_VERTICAL);
        mBottomControlBar.setBackground(MobileUiKit.verticalGradient(
                Color.TRANSPARENT, 0xD8000000, 0f));
        mBottomControlBar.setPadding(MobileUiKit.dp(this, 6), MobileUiKit.dp(this, 14),
                MobileUiKit.dp(this, 6), MobileUiKit.dp(this, 6));

        mPlayPauseBtn = new MobileUiKit.PlayerIconView(this, MobileUiKit.PlayerIconView.ICON_PAUSE, 18f);
        mPlayPauseBtn.setContentDescription("播放或暂停");
        mPlayPauseBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlayPause();
            }
        });
        mBottomControlBar.addView(mPlayPauseBtn, new LinearLayout.LayoutParams(
                MobileUiKit.dp(this, 36), MobileUiKit.dp(this, 36)));

        mCurrentTimeTv = new TextView(this);
        mCurrentTimeTv.setText("00:00");
        mCurrentTimeTv.setTextColor(Color.WHITE);
        mCurrentTimeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mCurrentTimeTv.setSingleLine(true);
        LinearLayout.LayoutParams ctLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ctLp.leftMargin = MobileUiKit.dp(this, 2);
        mBottomControlBar.addView(mCurrentTimeTv, ctLp);

        mSeekBar = new SeekBar(this);
        mSeekBar.setMax(1000);
        MobileUiKit.stylePlayerSeekBar(this, mSeekBar);
        mSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && mPlayer != null) {
                    long dur = mPlayer.getDuration();
                    if (dur > 0) {
                        long pos = (dur * progress) / 1000;
                        mCurrentTimeTv.setText(formatTime(pos));
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                mIsSeekingByBar = true;
                mHandler.removeCallbacks(mHideControlsRunnable);
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                mIsSeekingByBar = false;
                if (mPlayer != null) {
                    long dur = mPlayer.getDuration();
                    if (dur > 0) {
                        long target = (dur * seekBar.getProgress()) / 1000L;
                        performSeekTo(target, true);
                    }
                }
                scheduleControlsAutoHide();
            }
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(0, MobileUiKit.dp(this, 30), 1f);
        sbLp.leftMargin = MobileUiKit.dp(this, 4);
        sbLp.rightMargin = MobileUiKit.dp(this, 4);
        mBottomControlBar.addView(mSeekBar, sbLp);

        mTotalTimeTv = new TextView(this);
        mTotalTimeTv.setText("00:00");
        mTotalTimeTv.setTextColor(Color.WHITE);
        mTotalTimeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mTotalTimeTv.setSingleLine(true);
        LinearLayout.LayoutParams ttLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ttLp.rightMargin = MobileUiKit.dp(this, 2);
        mBottomControlBar.addView(mTotalTimeTv, ttLp);

        mOverlaySpeedBtn = makeOverlayChip("倍速");
        mOverlaySpeedBtn.setVisibility(View.GONE);
        mOverlaySpeedBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSpeedSheet();
            }
        });
        LinearLayout.LayoutParams osLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        osLp.leftMargin = MobileUiKit.dp(this, 8);
        mBottomControlBar.addView(mOverlaySpeedBtn, osLp);

        mOverlayEpisodesBtn = makeOverlayChip("选集");
        mOverlayEpisodesBtn.setVisibility(View.GONE);
        mOverlayEpisodesBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showEpisodesSheet();
            }
        });
        LinearLayout.LayoutParams epLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        epLp.leftMargin = MobileUiKit.dp(this, 6);
        mBottomControlBar.addView(mOverlayEpisodesBtn, epLp);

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
        mBottomControlBar.addView(mFullscreenToggleBtn, fsLp);

        mControlsOverlay.addView(mBottomControlBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        mVideoContainer.addView(mControlsOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Inline Liquid Glass error / retry pill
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
                mErrorPill.setVisibility(View.GONE);
                playItemAt(mCurrentIndex);
            }
        });
        FrameLayout.LayoutParams errLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        errLp.leftMargin = MobileUiKit.dp(this, 24);
        errLp.rightMargin = MobileUiKit.dp(this, 24);
        mVideoContainer.addView(mErrorPill, errLp);

        root.addView(mVideoContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(this, 220)));

        // 2. Portrait Companion Panel (Unified scrollable VOD Info + Quick Controls + Play Sources + Episode Grid)
        mCompanionPanel = new LinearLayout(this);
        mCompanionPanel.setOrientation(LinearLayout.VERTICAL);
        mCompanionPanel.setBackgroundColor(Color.TRANSPARENT);

        mCompanionHeaderView = buildCompanionHeaderView();

        int epSpan = MobileUiKit.screenWidthDp(this) >= 520 ? 5 : 3;
        mCompanionGridManager = new GridLayoutManager(this, epSpan);
        mCompanionGridManager.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                return position == 0 ? mCompanionGridManager.getSpanCount() : 1;
            }
        });

        mCompanionEpisodeGrid = new RecyclerView(this);
        mCompanionEpisodeGrid.setClipToPadding(false);
        int sidePad = MobileUiKit.dp(this, 10);
        mCompanionEpisodeGrid.setPadding(sidePad, 0, sidePad, mInsetBottom + MobileUiKit.dp(this, 18));
        mCompanionEpisodeGrid.setLayoutManager(mCompanionGridManager);
        mCompanionAdapter = new CompanionEpisodeAdapter();
        mCompanionEpisodeGrid.setAdapter(mCompanionAdapter);
        mCompanionPanel.addView(mCompanionEpisodeGrid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(mCompanionPanel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mOuterFrame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            mOuterFrame.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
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
                        applyOverlayInsets();
                    }
                    return insets;
                }
            });
        }

        setContentView(mOuterFrame);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            mOuterFrame.requestApplyInsets();
        }
    }

    private LinearLayout buildCompanionHeaderView() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setLayoutParams(new RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int hPad = MobileUiKit.dp(this, 4);
        header.setPadding(hPad, MobileUiKit.dp(this, 14), hPad, MobileUiKit.dp(this, 6));

        // Title
        mCompanionTitleTv = new TextView(this);
        mCompanionTitleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        mCompanionTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        mCompanionTitleTv.setTypeface(AuraFonts.semiBold(MobilePlayerActivity.this));
        mCompanionTitleTv.setMaxLines(2);
        mCompanionTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(mCompanionTitleTv);

        // Type / Remarks / Year / Area
        mCompanionVodMetaTv = new TextView(this);
        mCompanionVodMetaTv.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
        mCompanionVodMetaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mCompanionVodMetaTv.setTypeface(AuraFonts.semiBold(MobilePlayerActivity.this));
        LinearLayout.LayoutParams vmLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vmLp.topMargin = MobileUiKit.dp(this, 6);
        header.addView(mCompanionVodMetaTv, vmLp);

        // Drama Interactive Actions Row (Favorite / Watchlist; Download added next)
        mDramaActionRow = new LinearLayout(this);
        mDramaActionRow.setOrientation(LinearLayout.HORIZONTAL);
        mDramaActionRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams darLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        darLp.topMargin = MobileUiKit.dp(this, 10);

        mFavActionBtn = new LinearLayout(this);
        mFavActionBtn.setOrientation(LinearLayout.HORIZONTAL);
        mFavActionBtn.setGravity(Gravity.CENTER);
        mFavActionBtn.setClickable(true);
        mFavActionBtn.setPadding(MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 9),
                MobileUiKit.dp(this, 16), MobileUiKit.dp(this, 9));

        mFavActionIcon = new MobileUiKit.PlayerIconView(
                this, MobileUiKit.PlayerIconView.ICON_FAVORITE, 16.5f);
        mFavActionIcon.setClickable(false);
        mFavActionIcon.setFocusable(false);
        mFavActionIcon.setBackground(null);
        mFavActionBtn.addView(mFavActionIcon, new LinearLayout.LayoutParams(
                MobileUiKit.dp(this, 20), MobileUiKit.dp(this, 20)));

        mFavActionLabel = new TextView(this);
        mFavActionLabel.setText("收藏想看");
        mFavActionLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mFavActionLabel.setTypeface(AuraFonts.semiBold(MobilePlayerActivity.this));
        mFavActionLabel.setSingleLine(true);
        LinearLayout.LayoutParams flLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flLp.leftMargin = MobileUiKit.dp(this, 6);
        mFavActionBtn.addView(mFavActionLabel, flLp);
        mFavActionBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleCurrentDramaFavorite();
            }
        });
        mDramaActionRow.addView(mFavActionBtn, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mDownloadActionBtn = new LinearLayout(this);
        mDownloadActionBtn.setOrientation(LinearLayout.HORIZONTAL);
        mDownloadActionBtn.setGravity(Gravity.CENTER);
        mDownloadActionBtn.setClickable(true);
        mDownloadActionBtn.setPadding(MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 9),
                MobileUiKit.dp(this, 16), MobileUiKit.dp(this, 9));

        mDownloadActionIcon = new MobileUiKit.PlayerIconView(
                this, MobileUiKit.PlayerIconView.ICON_DOWNLOAD, 16.5f);
        mDownloadActionIcon.setClickable(false);
        mDownloadActionIcon.setFocusable(false);
        mDownloadActionIcon.setBackground(null);
        mDownloadActionBtn.addView(mDownloadActionIcon, new LinearLayout.LayoutParams(
                MobileUiKit.dp(this, 20), MobileUiKit.dp(this, 20)));

        mDownloadActionLabel = new TextView(this);
        mDownloadActionLabel.setText("离线下载");
        mDownloadActionLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mDownloadActionLabel.setTypeface(AuraFonts.semiBold(MobilePlayerActivity.this));
        mDownloadActionLabel.setSingleLine(true);
        LinearLayout.LayoutParams dlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlLp.leftMargin = MobileUiKit.dp(this, 6);
        mDownloadActionBtn.addView(mDownloadActionLabel, dlLp);
        mDownloadActionBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDownloadEpisodesSheet();
            }
        });
        LinearLayout.LayoutParams dlBtnLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dlBtnLp.leftMargin = MobileUiKit.dp(this, 10);
        mDramaActionRow.addView(mDownloadActionBtn, dlBtnLp);

        header.addView(mDramaActionRow, darLp);

        // Director
        mCompanionDirectorTv = new TextView(this);
        mCompanionDirectorTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        mCompanionDirectorTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mCompanionDirectorTv.setSingleLine(true);
        mCompanionDirectorTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams dirLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dirLp.topMargin = MobileUiKit.dp(this, 6);
        header.addView(mCompanionDirectorTv, dirLp);

        // Cast / Actors
        mCompanionCastTv = new TextView(this);
        mCompanionCastTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        mCompanionCastTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mCompanionCastTv.setMaxLines(2);
        mCompanionCastTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams castLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        castLp.topMargin = MobileUiKit.dp(this, 3);
        header.addView(mCompanionCastTv, castLp);

        // Expandable Synopsis
        mCompanionSynopsisTv = new TextView(this);
        mCompanionSynopsisTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        mCompanionSynopsisTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mCompanionSynopsisTv.setLineSpacing(MobileUiKit.dp(this, 2), 1.0f);
        mCompanionSynopsisTv.setMaxLines(mSynopsisExpanded ? 20 : 3);
        mCompanionSynopsisTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams synLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        synLp.topMargin = MobileUiKit.dp(this, 8);
        header.addView(mCompanionSynopsisTv, synLp);

        mCompanionSynopsisToggleTv = new TextView(this);
        mCompanionSynopsisToggleTv.setText(mSynopsisExpanded ? "收起简介 ▴" : "展开简介 ▾");
        mCompanionSynopsisToggleTv.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
        mCompanionSynopsisToggleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mCompanionSynopsisToggleTv.setPadding(0, MobileUiKit.dp(this, 4), MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 2));
        mCompanionSynopsisToggleTv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mSynopsisExpanded = !mSynopsisExpanded;
                mCompanionSynopsisTv.setMaxLines(mSynopsisExpanded ? 20 : 3);
                mCompanionSynopsisToggleTv.setText(mSynopsisExpanded ? "收起简介 ▴" : "展开简介 ▾");
            }
        });
        header.addView(mCompanionSynopsisToggleTv);

        // Playback technical meta (line / renderer / decode)
        mCompanionMetaTv = new TextView(this);
        mCompanionMetaTv.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        mCompanionMetaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        LinearLayout.LayoutParams cmLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cmLp.topMargin = MobileUiKit.dp(this, 6);
        header.addView(mCompanionMetaTv, cmLp);

        // Quick Mobile Controls Row in Portrait
        LinearLayout quickChipsRow = new LinearLayout(this);
        quickChipsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams qcrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qcrLp.topMargin = MobileUiKit.dp(this, 12);

        TextView qSpeed = makeGlassPillButton("倍速");
        qSpeed.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSpeedSheet();
            }
        });
        quickChipsRow.addView(qSpeed, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView qTrack = makeGlassPillButton("音轨/字幕");
        qTrack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTracksSheet();
            }
        });
        LinearLayout.LayoutParams qtLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        qtLp.leftMargin = MobileUiKit.dp(this, 8);
        quickChipsRow.addView(qTrack, qtLp);

        TextView qSet = makeGlassPillButton("画面/解码");
        qSet.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettingsSheet();
            }
        });
        LinearLayout.LayoutParams qsLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        qsLp.leftMargin = MobileUiKit.dp(this, 8);
        quickChipsRow.addView(qSet, qsLp);

        header.addView(quickChipsRow, qcrLp);

        // Divider
        View compDiv = new View(this);
        compDiv.setBackgroundColor(AuraPalette.DIVIDER);
        LinearLayout.LayoutParams cdLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(this, 1));
        cdLp.topMargin = MobileUiKit.dp(this, 14);
        cdLp.bottomMargin = MobileUiKit.dp(this, 12);
        header.addView(compDiv, cdLp);

        // Episodes Section Header + Sort Toggle
        LinearLayout epHeaderRow = new LinearLayout(this);
        epHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        epHeaderRow.setGravity(Gravity.CENTER_VERTICAL);

        mEpisodeSectionTitleTv = new TextView(this);
        mEpisodeSectionTitleTv.setText("选集与线路");
        mEpisodeSectionTitleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        mEpisodeSectionTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        mEpisodeSectionTitleTv.setTypeface(AuraFonts.semiBold(MobilePlayerActivity.this));
        epHeaderRow.addView(mEpisodeSectionTitleTv);

        mEpisodeCountTv = new TextView(this);
        mEpisodeCountTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        mEpisodeCountTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        LinearLayout.LayoutParams ecLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ecLp.leftMargin = MobileUiKit.dp(this, 8);
        epHeaderRow.addView(mEpisodeCountTv, ecLp);

        epHeaderRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        mSortToggleBtn = MobileUiKit.makeIconChip(
                this,
                mReverseEpisodes ? "倒序 ⇅" : "正序 ⇅",
                MobileUiKit.COLOR_TEXT_PRIMARY,
                AuraPalette.FILL,
                0x2EFFFFFF
        );
        mSortToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mSortToggleBtn.setPadding(MobileUiKit.dp(this, 10), MobileUiKit.dp(this, 5),
                MobileUiKit.dp(this, 10), MobileUiKit.dp(this, 5));
        mSortToggleBtn.setVisibility(View.GONE);
        mSortToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mReverseEpisodes = !mReverseEpisodes;
                mSortToggleBtn.setText(mReverseEpisodes ? "倒序 ⇅" : "正序 ⇅");
                if (mCompanionAdapter != null) {
                    mCompanionAdapter.notifyDataSetChanged();
                }
            }
        });
        epHeaderRow.addView(mSortToggleBtn);
        header.addView(epHeaderRow);

        // Play Source Tabs Row (hidden when <= 1 source or no VodItem)
        mSourceTabScroll = new HorizontalScrollView(this);
        mSourceTabScroll.setHorizontalScrollBarEnabled(false);
        mSourceTabScroll.setVisibility(View.GONE);
        mSourceTabContainer = new LinearLayout(this);
        mSourceTabContainer.setOrientation(LinearLayout.HORIZONTAL);
        mSourceTabContainer.setGravity(Gravity.CENTER_VERTICAL);
        mSourceTabScroll.addView(mSourceTabContainer);
        LinearLayout.LayoutParams ssLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ssLp.topMargin = MobileUiKit.dp(this, 10);
        header.addView(mSourceTabScroll, ssLp);

        mEmptyEpisodeTv = new TextView(this);
        mEmptyEpisodeTv.setText("暂无可播放剧集");
        mEmptyEpisodeTv.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        mEmptyEpisodeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mEmptyEpisodeTv.setGravity(Gravity.CENTER);
        mEmptyEpisodeTv.setPadding(0, MobileUiKit.dp(this, 20), 0, MobileUiKit.dp(this, 12));
        mEmptyEpisodeTv.setVisibility(View.GONE);
        header.addView(mEmptyEpisodeTv);

        return header;
    }

    private TextView makeGlassPillButton(String text) {
        TextView tv = MobileUiKit.makePillButton(this, text, false);
        tv.setBackground(MobileUiKit.rippleSmooth(
                AuraPalette.FILL,
                MobileUiKit.dp(this, 20),
                AuraPalette.HAIRLINE_STRONG,
                MobileUiKit.dp(this, 1)
        ));
        return tv;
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

    private void applyOverlayInsets() {
        boolean land = MobileUiKit.isLandscape(this);
        int landSide = Math.max(Math.max(mInsetLeft, mInsetRight), MobileUiKit.dp(this, 20));
        if (mTopControlBar != null) {
            mTopControlBar.setPadding(
                    land ? landSide : (mInsetLeft + MobileUiKit.dp(this, 8)),
                    (land ? mCutoutTop : 0) + MobileUiKit.dp(this, land ? 12 : 8),
                    land ? landSide : (mInsetRight + MobileUiKit.dp(this, 10)),
                    MobileUiKit.dp(this, 14)
            );
        }
        if (mBottomControlBar != null) {
            mBottomControlBar.setPadding(
                    land ? landSide : (mInsetLeft + MobileUiKit.dp(this, 6)),
                    MobileUiKit.dp(this, 14),
                    land ? landSide : (mInsetRight + MobileUiKit.dp(this, 6)),
                    (land ? mInsetBottom : 0) + MobileUiKit.dp(this, 6)
            );
        }
        if (mLockBtn != null) {
            FrameLayout.LayoutParams lockLp = (FrameLayout.LayoutParams) mLockBtn.getLayoutParams();
            lockLp.rightMargin = land ? landSide : (mInsetRight + MobileUiKit.dp(this, 14));
            mLockBtn.setLayoutParams(lockLp);
        }
        if (mHudView != null) {
            FrameLayout.LayoutParams hudLp = (FrameLayout.LayoutParams) mHudView.getLayoutParams();
            hudLp.topMargin = (land ? mCutoutTop : 0) + MobileUiKit.dp(this, 48);
            hudLp.rightMargin = land ? landSide : (mInsetRight + MobileUiKit.dp(this, 10));
            mHudView.setLayoutParams(hudLp);
        }
        if (mCompanionEpisodeGrid != null) {
            int hPad = MobileUiKit.dp(this, 10);
            mCompanionEpisodeGrid.setPadding(
                    mInsetLeft + hPad, 0, mInsetRight + hPad,
                    mInsetBottom + MobileUiKit.dp(this, 18)
            );
        }
        if (!mIsInPip && !land && mVideoContainer != null) {
            LinearLayout.LayoutParams vcLp = (LinearLayout.LayoutParams) mVideoContainer.getLayoutParams();
            vcLp.topMargin = mInsetTop;
            mVideoContainer.setLayoutParams(vcLp);
        }
    }

    // ==================== Portrait / Landscape Adaptive Layout ====================

    private void applyOrientationLayout() {
        if (mIsInPip) return;
        boolean land = MobileUiKit.isLandscape(this);
        if (land) {
            MobileUiKit.setupEdgeToEdgeBars(this, true);
        } else {
            MobileUiKit.setupTranslucentBackdropBars(this);
        }

        LinearLayout.LayoutParams vcLp = (LinearLayout.LayoutParams) mVideoContainer.getLayoutParams();
        if (land) {
            vcLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            vcLp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            vcLp.weight = 1f;
            vcLp.topMargin = 0;
            mCompanionPanel.setVisibility(View.GONE);
            if (mBackdropImg != null) mBackdropImg.setVisibility(View.GONE);
            if (mBackdropScrim != null) mBackdropScrim.setVisibility(View.GONE);
            mLockBtn.setVisibility(View.VISIBLE);
            mOverlayTitleTv.setVisibility(View.VISIBLE);
            mOverlaySpeedBtn.setVisibility(View.VISIBLE);
            mOverlaySettingsBtn.setVisibility(View.VISIBLE);
            mOverlayEpisodesBtn.setVisibility(mPlaylist.size() > 1 ? View.VISIBLE : View.GONE);
            if (mOverlayCastBtn != null) mOverlayCastBtn.setVisibility(View.GONE);
            if (mOverlayPipBtn != null) mOverlayPipBtn.setVisibility(View.GONE);
            mFullscreenToggleBtn.setIconType(MobileUiKit.PlayerIconView.ICON_FULLSCREEN_EXIT);
            mFullscreenToggleBtn.setContentDescription("退出全屏");
        } else {
            int w = MobileUiKit.screenWidthPx(this);
            vcLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            vcLp.height = (int) (w * 9f / 16f);
            vcLp.weight = 0f;
            vcLp.topMargin = mInsetTop;
            mCompanionPanel.setVisibility(View.VISIBLE);
            if (mBackdropImg != null) mBackdropImg.setVisibility(View.VISIBLE);
            if (mBackdropScrim != null) mBackdropScrim.setVisibility(View.VISIBLE);
            mLockBtn.setVisibility(View.GONE);
            mOverlayTitleTv.setVisibility(View.INVISIBLE);
            mOverlaySpeedBtn.setVisibility(View.GONE);
            mOverlaySettingsBtn.setVisibility(View.GONE);
            if (mOverlayCastBtn != null) mOverlayCastBtn.setVisibility(View.VISIBLE);
            if (mOverlayPipBtn != null) {
                mOverlayPipBtn.setVisibility(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? View.VISIBLE : View.GONE);
            }
            if (mIsLocked) {
                setScreenLocked(false, false);
            } else {
                updateLockButtonVisual();
                mTopControlBar.setVisibility(View.VISIBLE);
                mBottomControlBar.setVisibility(View.VISIBLE);
            }
            mOverlayEpisodesBtn.setVisibility(View.GONE);
            mFullscreenToggleBtn.setIconType(MobileUiKit.PlayerIconView.ICON_FULLSCREEN_ENTER);
            mFullscreenToggleBtn.setContentDescription("全屏播放");
        }
        mVideoContainer.setLayoutParams(vcLp);
        applyOverlayInsets();
        if (mOuterFrame != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            mOuterFrame.requestApplyInsets();
        }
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
        mTopControlBar.setVisibility(locked ? View.GONE : View.VISIBLE);
        mBottomControlBar.setVisibility(locked ? View.GONE : View.VISIBLE);
        if (showToast) {
            showGestureToast(locked ? "已锁定屏幕，点击锁图标解锁" : "已解锁屏幕");
        }
        scheduleControlsAutoHide();
    }

    private void toggleOrientation() {
        if (mIsLocked) {
            setControlsVisible(true);
            showGestureToast("屏幕已锁定，点击锁图标解锁");
            return;
        }
        mHandler.removeCallbacks(mUnlockOrientationRunnable);
        if (MobileUiKit.isLandscape(this)) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
        // After rotating, unlock orientation so physical sensor rotation keeps working naturally
        mHandler.postDelayed(mUnlockOrientationRunnable, 1200);
    }

    // ==================== Touch Gestures ====================

    private void setupGestureDetector() {
        mGestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (mIsLocked) {
                    setControlsVisible(!mControlsVisible);
                } else {
                    setControlsVisible(!mControlsVisible);
                }
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (!mIsLocked) {
                    togglePlayPause();
                }
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                if (mIsLocked || mPlayer == null || !mIsPrepared) return;
                mIsLongPressSpeeding = true;
                mPreLongPressSpeed = mPlaybackSpeed;
                mPlayer.setSpeed(2.0f);
                mLongPressBadge.setVisibility(View.VISIBLE);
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
            if (mPlayer != null) {
                mGestureStartPos = (mSeekInFlight && mInFlightSeekTargetMs >= 0L)
                        ? mInFlightSeekTargetMs
                        : mPlayer.getCurrentPosition();
            }
            float curBright = getWindow().getAttributes().screenBrightness;
            mGestureStartBrightness = curBright < 0 ? 0.5f : curBright;
            if (mAudioManager != null) {
                mGestureStartVolume = mAudioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            }
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (mIsLocked || mIsLongPressSpeeding) return true;
            float dx = event.getX() - mTouchDownX;
            float dy = event.getY() - mTouchDownY;
            int slop = MobileUiKit.dp(this, 16);

            if (mActiveGesture == GESTURE_NONE) {
                if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) {
                    mActiveGesture = GESTURE_SEEK;
                } else if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)) {
                    boolean leftHalf = mTouchDownX < mVideoContainer.getWidth() * 0.5f;
                    mActiveGesture = leftHalf ? GESTURE_BRIGHTNESS : GESTURE_VOLUME;
                }
            }

            if (mActiveGesture == GESTURE_SEEK && mPlayer != null && mIsPrepared) {
                long dur = mPlayer.getDuration();
                if (dur > 0) {
                    float ratio = dx / Math.max(1f, mVideoContainer.getWidth());
                    long deltaMs = (long) (ratio * Math.min(dur, 180_000L));
                    mGestureTargetPos = Math.max(0, Math.min(dur, mGestureStartPos + deltaMs));
                    long diffSec = (mGestureTargetPos - mGestureStartPos) / 1000L;
                    String sign = diffSec >= 0 ? "+" : "";
                    mCurrentTimeTv.setText(formatTime(mGestureTargetPos));
                    mSeekBar.setProgress((int) Math.max(0, Math.min(1000, mGestureTargetPos * 1000L / dur)));
                    showGestureToast(formatTime(mGestureTargetPos) + " / " + formatTime(dur)
                            + "  (" + sign + diffSec + "s)");
                }
            } else if (mActiveGesture == GESTURE_BRIGHTNESS) {
                float delta = -dy / Math.max(1f, mVideoContainer.getHeight() * 0.75f);
                float next = Math.max(0.05f, Math.min(1.0f, mGestureStartBrightness + delta));
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = next;
                getWindow().setAttributes(lp);
                showGestureToast("亮度 " + (int) (next * 100) + "%");
            } else if (mActiveGesture == GESTURE_VOLUME && mAudioManager != null) {
                int maxVol = mAudioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                if (maxVol > 0) {
                    float delta = -dy / Math.max(1f, mVideoContainer.getHeight() * 0.75f);
                    int nextVol = Math.max(0, Math.min(maxVol, Math.round(mGestureStartVolume + delta * maxVol)));
                    mAudioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0);
                    showGestureToast("音量 " + (int) (nextVol * 100f / maxVol) + "%");
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (mIsLongPressSpeeding) {
                mIsLongPressSpeeding = false;
                mLongPressBadge.setVisibility(View.GONE);
                if (mPlayer != null) {
                    mPlayer.setSpeed(mPreLongPressSpeed);
                }
            }
            if (action == MotionEvent.ACTION_UP && mActiveGesture == GESTURE_SEEK && mPlayer != null && mIsPrepared) {
                performSeekTo(mGestureTargetPos, true);
            }
            mActiveGesture = GESTURE_NONE;
        }
        return true;
    }

    private void showGestureToast(String msg) {
        mGestureBadge.setText(msg);
        mGestureBadge.setVisibility(View.VISIBLE);
        mHandler.removeCallbacks(mHideGestureBadgeRunnable);
        mHandler.postDelayed(mHideGestureBadgeRunnable, 1100);
    }

    private void setControlsVisible(boolean visible) {
        mControlsVisible = visible;
        mControlsOverlay.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) {
            mTopControlBar.setVisibility(mIsLocked ? View.GONE : View.VISIBLE);
            mBottomControlBar.setVisibility(mIsLocked ? View.GONE : View.VISIBLE);
            scheduleControlsAutoHide();
        } else {
            mHandler.removeCallbacks(mHideControlsRunnable);
        }
    }

    private void scheduleControlsAutoHide() {
        mHandler.removeCallbacks(mHideControlsRunnable);
        if (mIsLocked || (mPlayer != null && mIsPlayingState)) {
            mHandler.postDelayed(mHideControlsRunnable, CONTROLS_AUTO_HIDE_MS);
        }
    }

    // ==================== VOD Detail Loading & Source Tabs ====================

    private void hideVodDetailOnlyFields() {
        mCompanionVodMetaTv.setVisibility(View.GONE);
        mCompanionDirectorTv.setVisibility(View.GONE);
        mCompanionCastTv.setVisibility(View.GONE);
        mCompanionSynopsisTv.setVisibility(View.GONE);
        mCompanionSynopsisToggleTv.setVisibility(View.GONE);
        mSourceTabScroll.setVisibility(View.GONE);
    }

    private void populateVodInfo() {
        if (mVodItem == null) return;
        String name = !TextUtils.isEmpty(mVodItem.vodName) ? mVodItem.vodName : "未知影片";
        mCompanionTitleTv.setText(name);

        List<String> metaParts = new ArrayList<>();
        if (!TextUtils.isEmpty(mVodItem.typeName)) metaParts.add(mVodItem.typeName);
        if (!TextUtils.isEmpty(mVodItem.vodRemarks)) metaParts.add(mVodItem.vodRemarks);
        if (!TextUtils.isEmpty(mVodItem.vodYear)) metaParts.add(mVodItem.vodYear);
        if (!TextUtils.isEmpty(mVodItem.vodArea)) metaParts.add(mVodItem.vodArea);
        mCompanionVodMetaTv.setVisibility(View.VISIBLE);
        mCompanionVodMetaTv.setText(metaParts.isEmpty() ? "影视详情" : TextUtils.join(" · ", metaParts));

        mCompanionDirectorTv.setVisibility(View.VISIBLE);
        mCompanionDirectorTv.setText("导演：" + (!TextUtils.isEmpty(mVodItem.vodDirector) ? mVodItem.vodDirector : "未知"));

        mCompanionCastTv.setVisibility(View.VISIBLE);
        mCompanionCastTv.setText("主演：" + (!TextUtils.isEmpty(mVodItem.vodActor) ? mVodItem.vodActor : "未知"));

        String syn = !TextUtils.isEmpty(mVodItem.vodContent) ? mVodItem.vodContent : "暂无剧情简介";
        mCompanionSynopsisTv.setVisibility(View.VISIBLE);
        mCompanionSynopsisTv.setText(syn);
        mCompanionSynopsisToggleTv.setVisibility(syn.length() > 60 ? View.VISIBLE : View.GONE);

        if (mBackdropImg != null && !TextUtils.isEmpty(mVodItem.vodPic) && !mVodItem.vodPic.equals(mLoadedBackdropUrl)) {
            mLoadedBackdropUrl = mVodItem.vodPic;
            TVBoxSourceManager.getInstance(this).loadImage(mVodItem.vodPic, mBackdropImg);
        }
        updateFavoriteButtonVisual();
        updateDownloadButtonVisual();
    }

    private String getCurrentDramaKey() {
        String fallbackTitle = null;
        String fallbackUrl = mCurrentUrl;
        if (!mPlaylist.isEmpty() && mCurrentIndex >= 0 && mCurrentIndex < mPlaylist.size()) {
            PlaylistItemMeta cur = mPlaylist.get(mCurrentIndex);
            fallbackTitle = cur.title;
            if (TextUtils.isEmpty(fallbackUrl)) {
                fallbackUrl = cur.url;
            }
        }
        return MobileUserStore.buildDramaKey(mVodItem, mSite, fallbackTitle, fallbackUrl);
    }

    private void toggleCurrentDramaFavorite() {
        String fallbackTitle = null;
        String fallbackUrl = mCurrentUrl;
        if (!mPlaylist.isEmpty() && mCurrentIndex >= 0 && mCurrentIndex < mPlaylist.size()) {
            PlaylistItemMeta cur = mPlaylist.get(mCurrentIndex);
            fallbackTitle = cur.title;
            if (TextUtils.isEmpty(fallbackUrl)) {
                fallbackUrl = cur.url;
            }
        }
        boolean added = MobileUserStore.getInstance(this)
                .toggleFavorite(mVodItem, mSite, fallbackTitle, fallbackUrl);
        updateFavoriteButtonVisual();
        String msg = added ? "已加入想看收藏" : "已取消收藏";
        if (MobileUiKit.isLandscape(this)) {
            showGestureToast(msg);
        } else {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        }
    }

    private void updateFavoriteButtonVisual() {
        boolean isFav = MobileUserStore.getInstance(this).isFavorite(getCurrentDramaKey());
        if (mFavActionBtn != null && mFavActionIcon != null && mFavActionLabel != null) {
            mFavActionIcon.setIconType(isFav
                    ? MobileUiKit.PlayerIconView.ICON_FAVORITE_FILLED
                    : MobileUiKit.PlayerIconView.ICON_FAVORITE);
            mFavActionIcon.setIconColor(isFav ? MobileUiKit.COLOR_WARNING : MobileUiKit.COLOR_TEXT_PRIMARY);
            mFavActionLabel.setText(isFav ? "已收藏 · 想看" : "收藏想看");
            mFavActionLabel.setTextColor(isFav ? MobileUiKit.COLOR_WARNING : MobileUiKit.COLOR_TEXT_PRIMARY);
            mFavActionBtn.setBackground(MobileUiKit.rippleRounded(
                    isFav ? AuraPalette.ORANGE_SOFT : AuraPalette.FILL,
                    MobileUiKit.dp(this, 18),
                    isFav ? 0x99FF9F0A : AuraPalette.HAIRLINE_STRONG,
                    MobileUiKit.dp(this, 1)
            ));
        }
    }

    private String getActiveSourceName() {
        if (mVodItem != null && mVodItem.playSources != null
                && mSelectedSourceIndex >= 0 && mSelectedSourceIndex < mVodItem.playSources.size()) {
            return mVodItem.playSources.get(mSelectedSourceIndex).sourceName;
        }
        if (!mPlaylist.isEmpty() && mCurrentIndex >= 0 && mCurrentIndex < mPlaylist.size()) {
            return mPlaylist.get(mCurrentIndex).group != null ? mPlaylist.get(mCurrentIndex).group : "";
        }
        return "";
    }

    private void updateDownloadButtonVisual() {
        MobileDownloadManager dm = MobileDownloadManager.getInstance(this);
        String dramaKey = getCurrentDramaKey();
        int doneCount = dm.getCompletedCountForDrama(dramaKey);

        DownloadTask curTask = null;
        if (!mPlaylist.isEmpty() && mCurrentIndex >= 0 && mCurrentIndex < mPlaylist.size()) {
            PlaylistItemMeta cur = mPlaylist.get(mCurrentIndex);
            curTask = dm.findTask(dramaKey, getActiveSourceName(), mCurrentIndex, cur.title, cur.url);
        }

        boolean curDone = curTask != null && curTask.isLocalFileReady();
        boolean curActive = curTask != null
                && (curTask.status == MobileDownloadManager.STATUS_DOWNLOADING
                || curTask.status == MobileDownloadManager.STATUS_QUEUED);

        if (mDownloadActionBtn != null && mDownloadActionIcon != null && mDownloadActionLabel != null) {
            if (curDone) {
                mDownloadActionIcon.setIconType(MobileUiKit.PlayerIconView.ICON_DOWNLOAD_DONE);
                mDownloadActionIcon.setIconColor(MobileUiKit.COLOR_SUCCESS);
                mDownloadActionLabel.setText(doneCount > 1 ? ("已离线 (" + doneCount + ")") : "本集已离线");
                mDownloadActionLabel.setTextColor(MobileUiKit.COLOR_SUCCESS);
                mDownloadActionBtn.setBackground(MobileUiKit.rippleRounded(
                        AuraPalette.GREEN_SOFT,
                        MobileUiKit.dp(this, 18),
                        0x9930D158,
                        MobileUiKit.dp(this, 1)
                ));
            } else if (curActive) {
                mDownloadActionIcon.setIconType(MobileUiKit.PlayerIconView.ICON_DOWNLOAD);
                mDownloadActionIcon.setIconColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
                String pct = curTask.status == MobileDownloadManager.STATUS_DOWNLOADING
                        ? ("下载中 " + curTask.progress + "%")
                        : "排队下载中";
                mDownloadActionLabel.setText(pct);
                mDownloadActionLabel.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
                mDownloadActionBtn.setBackground(MobileUiKit.rippleRounded(
                        AuraPalette.BLUE_SOFT,
                        MobileUiKit.dp(this, 18),
                        0x995AC8FA,
                        MobileUiKit.dp(this, 1)
                ));
            } else {
                mDownloadActionIcon.setIconType(MobileUiKit.PlayerIconView.ICON_DOWNLOAD);
                mDownloadActionIcon.setIconColor(doneCount > 0 ? MobileUiKit.COLOR_SUCCESS : MobileUiKit.COLOR_TEXT_PRIMARY);
                mDownloadActionLabel.setText(doneCount > 0 ? ("离线下载 (" + doneCount + ")") : "离线下载");
                mDownloadActionLabel.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
                mDownloadActionBtn.setBackground(MobileUiKit.rippleRounded(
                        AuraPalette.FILL,
                        MobileUiKit.dp(this, 18),
                        AuraPalette.HAIRLINE_STRONG,
                        MobileUiKit.dp(this, 1)
                ));
            }
        }
    }

    private void showDownloadEpisodesSheet() {
        if (mPlaylist.isEmpty()) {
            Toast.makeText(this, "暂无可下载的剧集", Toast.LENGTH_SHORT).show();
            return;
        }
        final MobileDownloadManager dm = MobileDownloadManager.getInstance(this);
        final String dramaKey = getCurrentDramaKey();
        final String sourceName = getActiveSourceName();

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 16);
        content.setPadding(pad, MobileUiKit.dp(this, 4), pad, MobileUiKit.dp(this, 20));

        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("离线下载剧集");
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTypeface(AuraFonts.semiBold(MobilePlayerActivity.this));
        titleCol.addView(title);

        TextView sub = new TextView(this);
        sub.setText("下载完成后播放直接走本地文件，断网可看");
        sub.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        titleCol.addView(sub);

        headerRow.addView(titleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView downloadAllBtn = MobileUiKit.makeIconChip(
                this,
                "缓存本集",
                Color.WHITE,
                MobileUiKit.COLOR_ACCENT,
                MobileUiKit.COLOR_ACCENT_BRIGHT
        );
        downloadAllBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        downloadAllBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mCurrentIndex >= 0 && mCurrentIndex < mPlaylist.size()) {
                    PlaylistItemMeta cur = mPlaylist.get(mCurrentIndex);
                    DownloadTask existing = dm.findTask(dramaKey, sourceName, mCurrentIndex, cur.title, cur.url);
                    if (existing != null && existing.isLocalFileReady()) {
                        Toast.makeText(MobilePlayerActivity.this, "当前集已下载完成", Toast.LENGTH_SHORT).show();
                    } else {
                        MobileDownloadNotifier.requestPermissionIfNeeded(MobilePlayerActivity.this);
                        dm.enqueueDownload(mVodItem, mSite, sourceName, mSelectedSourceIndex,
                                mCurrentIndex, cur.title, cur.url);
                        Toast.makeText(MobilePlayerActivity.this, "已加入离线下载队列", Toast.LENGTH_SHORT).show();
                    }
                }
            }
        });
        headerRow.addView(downloadAllBtn);
        content.addView(headerRow);

        final RecyclerView dlRecycler = new RecyclerView(this);
        dlRecycler.setLayoutManager(new LinearLayoutManager(this));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = MobileUiKit.dp(this, 10);
        content.addView(dlRecycler, sLp);

        final Dialog[] dlgRef = new Dialog[1];
        final RecyclerView.Adapter<RecyclerView.ViewHolder> dlAdapter = new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @NonNull
            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                Context ctx = parent.getContext();
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setClickable(true);
                row.setPadding(MobileUiKit.dp(ctx, 12), MobileUiKit.dp(ctx, 10),
                        MobileUiKit.dp(ctx, 12), MobileUiKit.dp(ctx, 10));
                RecyclerView.LayoutParams rLp = new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.topMargin = MobileUiKit.dp(ctx, 8);
                row.setLayoutParams(rLp);

                LinearLayout textCol = new LinearLayout(ctx);
                textCol.setOrientation(LinearLayout.VERTICAL);
                TextView epTv = new TextView(ctx);
                epTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
                epTv.setSingleLine(true);
                epTv.setEllipsize(TextUtils.TruncateAt.END);
                textCol.addView(epTv);

                TextView stTv = new TextView(ctx);
                AuraFonts.apply(stTv, 11f, 400, false, 0f);
                textCol.addView(stTv);
                row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                MobileUiKit.PlayerIconView icon = new MobileUiKit.PlayerIconView(
                        ctx, MobileUiKit.PlayerIconView.ICON_DOWNLOAD, 17f);
                icon.setClickable(false);
                icon.setFocusable(false);
                icon.setBackground(null);
                row.addView(icon, new LinearLayout.LayoutParams(MobileUiKit.dp(ctx, 28), MobileUiKit.dp(ctx, 28)));
                row.setTag(new Object[]{epTv, stTv, icon});
                return new RecyclerView.ViewHolder(row) {};
            }

            @Override
            public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
                final int idx = position;
                final PlaylistItemMeta item = mPlaylist.get(idx);
                final DownloadTask task = dm.findTask(dramaKey, sourceName, idx, item.title, item.url);
                final String shortEp = MobileProfilePanel.extractShortEpisodeLabel(item.title, idx);
                Object[] views = (Object[]) holder.itemView.getTag();
                TextView epTv = (TextView) views[0];
                TextView stTv = (TextView) views[1];
                MobileUiKit.PlayerIconView icon = (MobileUiKit.PlayerIconView) views[2];

                final boolean isDone = task != null && task.isLocalFileReady();
                final boolean isActive = task != null
                        && (task.status == MobileDownloadManager.STATUS_DOWNLOADING
                        || task.status == MobileDownloadManager.STATUS_QUEUED);
                final boolean isPaused = task != null && task.status == MobileDownloadManager.STATUS_PAUSED;
                final boolean isFailed = task != null && task.status == MobileDownloadManager.STATUS_FAILED;

                int bgColor = isDone
                        ? AuraPalette.GREEN_SOFT
                        : (isActive ? AuraPalette.BLUE_SOFT : AuraPalette.FILL);
                int strokeColor = isDone
                        ? AuraPalette.GREEN_STROKE
                        : (isActive ? 0x555AC8FA : AuraPalette.HAIRLINE);
                holder.itemView.setBackground(MobileUiKit.rippleSmooth(
                        bgColor, MobileUiKit.dp(MobilePlayerActivity.this, 12), strokeColor,
                        MobileUiKit.dp(MobilePlayerActivity.this, 1)));

                epTv.setText((idx == mCurrentIndex ? "▶  " : "") + shortEp);
                AuraFonts.apply(epTv, 13.5f, idx == mCurrentIndex ? 600 : 400, false, 0f);

                if (isDone) {
                    stTv.setText("已离线缓存 · " + MobileDownloadManager.formatFileSize(task.downloadedBytes) + " · 点击本地播放");
                    stTv.setTextColor(MobileUiKit.COLOR_SUCCESS);
                } else if (isActive) {
                    if (task.retryAttempt > 0 && !TextUtils.isEmpty(task.errorMessage)) {
                        stTv.setText(task.errorMessage + " · 点击暂停");
                        stTv.setTextColor(MobileUiKit.COLOR_WARNING);
                    } else {
                        String detail = task.status == MobileDownloadManager.STATUS_QUEUED
                                ? "排队等待下载…"
                                : ("正在下载 " + task.progress + "%"
                                + (task.totalSegments > 0
                                ? (" (" + task.completedSegments + "/" + task.totalSegments + " 分片)")
                                : (" · " + MobileDownloadManager.formatFileSize(task.downloadedBytes))));
                        stTv.setText(detail + " · 点击暂停");
                        stTv.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
                    }
                } else if (isPaused) {
                    stTv.setText("已暂停 (" + task.progress + "%) · 点击继续下载");
                    stTv.setTextColor(MobileUiKit.COLOR_WARNING);
                } else if (isFailed) {
                    String err = !TextUtils.isEmpty(task.errorMessage) ? task.errorMessage : "下载失败";
                    stTv.setText(err + " · 点击重试");
                    stTv.setTextColor(MobileUiKit.COLOR_DANGER);
                } else {
                    stTv.setText("点击缓存到本地");
                    stTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
                }

                int iconType = isDone
                        ? MobileUiKit.PlayerIconView.ICON_DOWNLOAD_DONE
                        : (isActive
                        ? MobileUiKit.PlayerIconView.ICON_PAUSE
                        : (isFailed
                        ? MobileUiKit.PlayerIconView.ICON_REFRESH
                        : MobileUiKit.PlayerIconView.ICON_DOWNLOAD));
                int iconColor = isDone
                        ? MobileUiKit.COLOR_SUCCESS
                        : (isActive
                        ? MobileUiKit.COLOR_ACCENT_BRIGHT
                        : (isFailed ? MobileUiKit.COLOR_DANGER : MobileUiKit.COLOR_TEXT_SECONDARY));
                icon.setIconType(iconType);
                icon.setIconColor(iconColor);

                holder.itemView.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (isDone) {
                            if (dlgRef[0] != null) dlgRef[0].dismiss();
                            mPendingResumeSeekMs = 0L;
                            playItemAt(idx);
                        } else if (isActive) {
                            dm.pauseTask(task.taskId);
                        } else if (isPaused || isFailed) {
                            MobileDownloadNotifier.requestPermissionIfNeeded(MobilePlayerActivity.this);
                            dm.resumeTask(task.taskId);
                        } else {
                            MobileDownloadNotifier.requestPermissionIfNeeded(MobilePlayerActivity.this);
                            dm.enqueueDownload(mVodItem, mSite, sourceName, mSelectedSourceIndex,
                                    idx, item.title, item.url);
                            Toast.makeText(MobilePlayerActivity.this,
                                    "已加入下载：" + shortEp, Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }

            @Override
            public int getItemCount() {
                return mPlaylist.size();
            }
        };
        dlRecycler.setAdapter(dlAdapter);

        final Runnable rebuildRows = new Runnable() {
            @Override
            public void run() {
                dlAdapter.notifyDataSetChanged();
            }
        };

        mRefreshDownloadSheetCallback = rebuildRows;

        dlgRef[0] = MobileUiKit.createBottomSheetDialog(this, content, 0.78f);
        dlgRef[0].setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(android.content.DialogInterface dialog) {
                if (mRefreshDownloadSheetCallback == rebuildRows) {
                    mRefreshDownloadSheetCallback = null;
                }
            }
        });
        dlgRef[0].show();
    }

    private void loadFullVodDetail() {
        mBufferingSpinner.setVisibility(View.VISIBLE);
        mEmptyEpisodeTv.setVisibility(View.GONE);
        TVBoxSourceManager.getInstance(this).fetchDetailForVodId(
                mVodItem.vodId,
                mSite,
                new TVBoxSourceManager.VodDetailCallback() {
                    @Override
                    public void onResult(VodItem detail, Exception error) {
                        if (isFinishing()) return;
                        if (detail != null) {
                            mVodItem = detail;
                            populateVodInfo();
                            MobileUserStore.getInstance(MobilePlayerActivity.this)
                                    .refreshFavoriteMetadataIfPresent(mVodItem, mSite);
                        }
                        if (mVodItem.playSources != null && !mVodItem.playSources.isEmpty()) {
                            applyInitialVodSourceAndPlay();
                        } else if (!mPlaylist.isEmpty()) {
                            refreshEpisodeHeaderAndGrid();
                            playItemAt(mCurrentIndex);
                        } else {
                            // Offline fallback: load locally downloaded episodes if network fetch failed
                            List<DownloadTask> offlineTasks = MobileDownloadManager.getInstance(MobilePlayerActivity.this)
                                    .getCompletedTasksForDrama(getCurrentDramaKey());
                            if (!offlineTasks.isEmpty()) {
                                PlaySource offlineSrc = new PlaySource();
                                offlineSrc.sourceName = "离线缓存";
                                for (DownloadTask dt : offlineTasks) {
                                    offlineSrc.episodes.add(new PlayEpisode(
                                            MobileProfilePanel.extractShortEpisodeLabel(dt.episodeTitle, dt.episodeIndex),
                                            !TextUtils.isEmpty(dt.rawUrl) ? dt.rawUrl : dt.localPath
                                    ));
                                }
                                mVodItem.playSources = new ArrayList<>();
                                mVodItem.playSources.add(offlineSrc);
                                applyInitialVodSourceAndPlay();
                            } else {
                                mBufferingSpinner.setVisibility(View.GONE);
                                refreshEpisodeHeaderAndGrid();
                                Toast.makeText(MobilePlayerActivity.this, "暂无可播放剧集", Toast.LENGTH_SHORT).show();
                            }
                        }
                    }
                }
        );
    }

    private void applyInitialVodSourceAndPlay() {
        if (mVodItem == null || mVodItem.playSources == null || mVodItem.playSources.isEmpty()) {
            applySelectedPlaySource(0, true);
            return;
        }
        int targetSourceIdx = 0;
        if (!TextUtils.isEmpty(mResumeSourceName)) {
            for (int i = 0; i < mVodItem.playSources.size(); i++) {
                if (mResumeSourceName.equals(mVodItem.playSources.get(i).sourceName)) {
                    targetSourceIdx = i;
                    break;
                }
            }
        } else if (mResumeSourceIndex >= 0 && mResumeSourceIndex < mVodItem.playSources.size()) {
            targetSourceIdx = mResumeSourceIndex;
        }
        applySelectedPlaySource(targetSourceIdx, false);

        int targetEpIdx = 0;
        if (!mPlaylist.isEmpty()) {
            boolean matched = false;
            if (!TextUtils.isEmpty(mResumeEpisodeTitle)) {
                for (int i = 0; i < mPlaylist.size(); i++) {
                    if (mResumeEpisodeTitle.equals(mPlaylist.get(i).title)) {
                        targetEpIdx = i;
                        matched = true;
                        break;
                    }
                }
            }
            if (!matched && !TextUtils.isEmpty(mResumeEpisodeUrl)) {
                for (int i = 0; i < mPlaylist.size(); i++) {
                    if (mResumeEpisodeUrl.equals(mPlaylist.get(i).url)) {
                        targetEpIdx = i;
                        matched = true;
                        break;
                    }
                }
            }
            if (!matched && mResumeEpisodeIndex >= 0 && mResumeEpisodeIndex < mPlaylist.size()) {
                targetEpIdx = mResumeEpisodeIndex;
            }
        }
        mResumeSourceName = null;
        mResumeSourceIndex = -1;
        mResumeEpisodeIndex = -1;
        mResumeEpisodeTitle = null;
        mResumeEpisodeUrl = null;
        if (!mPlaylist.isEmpty()) {
            playItemAt(targetEpIdx);
        }
    }

    private void applySelectedPlaySource(int sourceIndex, boolean autoPlay) {
        if (mVodItem == null || mVodItem.playSources == null || mVodItem.playSources.isEmpty()) {
            mPlaylist.clear();
            refreshSourceTabs();
            refreshEpisodeHeaderAndGrid();
            return;
        }
        mSelectedSourceIndex = Math.max(0, Math.min(sourceIndex, mVodItem.playSources.size() - 1));
        PlaySource src = mVodItem.playSources.get(mSelectedSourceIndex);

        int preservedIndex = mCurrentIndex;
        mPlaylist.clear();
        if (src.episodes != null) {
            String vodName = !TextUtils.isEmpty(mVodItem.vodName) ? mVodItem.vodName : "";
            for (int i = 0; i < src.episodes.size(); i++) {
                PlayEpisode ep = src.episodes.get(i);
                String epTitle = (TextUtils.isEmpty(vodName) || vodName.equals(ep.title))
                        ? ep.title
                        : (vodName + " - " + ep.title);
                mPlaylist.add(new PlaylistItemMeta(
                        ep.url,
                        epTitle,
                        mVodItem.vodPic,
                        src.sourceName,
                        false
                ));
            }
        }
        mCurrentIndex = mPlaylist.isEmpty() ? 0 : Math.max(0, Math.min(preservedIndex, mPlaylist.size() - 1));
        refreshSourceTabs();
        refreshEpisodeHeaderAndGrid();

        if (mOverlayEpisodesBtn != null) {
            mOverlayEpisodesBtn.setVisibility(
                    MobileUiKit.isLandscape(this) && mPlaylist.size() > 1 ? View.VISIBLE : View.GONE);
        }

        if (autoPlay && !mPlaylist.isEmpty()) {
            playItemAt(mCurrentIndex);
        } else if (mPlaylist.isEmpty()) {
            mBufferingSpinner.setVisibility(View.GONE);
        }
    }

    private void refreshSourceTabs() {
        mSourceTabContainer.removeAllViews();
        if (mVodItem == null || mVodItem.playSources == null || mVodItem.playSources.isEmpty()) {
            mSourceTabScroll.setVisibility(View.GONE);
            return;
        }
        mSourceTabScroll.setVisibility(View.VISIBLE);
        List<PlaySource> sources = mVodItem.playSources;
        for (int i = 0; i < sources.size(); i++) {
            final int idx = i;
            PlaySource src = sources.get(i);
            boolean selected = (i == mSelectedSourceIndex);
            TextView tab = new TextView(this);
            tab.setText(src.sourceName + " (" + src.episodes.size() + ")");
            tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tab.setTextColor(selected ? Color.WHITE : MobileUiKit.COLOR_TEXT_SECONDARY);
            tab.setTypeface(selected ? AuraFonts.semiBold(MobilePlayerActivity.this) : AuraFonts.regular(MobilePlayerActivity.this));
            tab.setSingleLine(true);
            tab.setClickable(true);
            tab.setPadding(MobileUiKit.dp(this, 13), MobileUiKit.dp(this, 6),
                    MobileUiKit.dp(this, 13), MobileUiKit.dp(this, 6));
            tab.setBackground(MobileUiKit.rippleRounded(
                    selected ? MobileUiKit.COLOR_ACCENT : AuraPalette.FILL,
                    MobileUiKit.dp(this, 16),
                    selected ? MobileUiKit.COLOR_ACCENT_BRIGHT : AuraPalette.HAIRLINE_STRONG,
                    MobileUiKit.dp(this, 1)
            ));
            tab.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (idx != mSelectedSourceIndex) {
                        mPendingResumeSeekMs = 0L;
                        applySelectedPlaySource(idx, true);
                    }
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.leftMargin = MobileUiKit.dp(this, 8);
            mSourceTabContainer.addView(tab, lp);
        }
    }

    private void refreshEpisodeHeaderAndGrid() {
        if (mEpisodeCountTv != null) {
            mEpisodeCountTv.setText(mPlaylist.isEmpty() ? "" : ("共 " + mPlaylist.size() + " 集"));
        }
        if (mSortToggleBtn != null) {
            mSortToggleBtn.setVisibility(mPlaylist.size() > 1 ? View.VISIBLE : View.GONE);
        }
        if (mEmptyEpisodeTv != null) {
            mEmptyEpisodeTv.setVisibility(mPlaylist.isEmpty() ? View.VISIBLE : View.GONE);
        }
        if (mCompanionAdapter != null) {
            mCompanionAdapter.notifyDataSetChanged();
        }
    }

    // ==================== Playback Core ====================

    private void playItemAt(int index) {
        if (mPlaylist.isEmpty()) return;
        final int targetIdx = Math.max(0, Math.min(index, mPlaylist.size() - 1));
        if (mIsPrepared && targetIdx != mCurrentIndex) {
            mPendingResumeSeekMs = 0L;
        }
        final int requestSeq = ++mPlayRequestSeq;
        mCurrentIndex = targetIdx;
        mLastKnownPositionMs = mPendingResumeSeekMs;
        mLastKnownDurationMs = 0L;
        final PlaylistItemMeta item = mPlaylist.get(targetIdx);

        if (mVodItem == null) {
            String title = !TextUtils.isEmpty(item.title) ? item.title : ("第 " + (targetIdx + 1) + " 集");
            mCompanionTitleTv.setText(title);
        }
        if (mOverlayTitleTv != null) {
            String epTitle = !TextUtils.isEmpty(item.title) ? item.title : ("第 " + (targetIdx + 1) + " 集");
            mOverlayTitleTv.setText(epTitle);
        }
        if (mErrorPill != null) {
            mErrorPill.setVisibility(View.GONE);
        }
        if (mBackdropImg != null && !TextUtils.isEmpty(item.logo) && !item.logo.equals(mLoadedBackdropUrl)) {
            mLoadedBackdropUrl = item.logo;
            TVBoxSourceManager.getInstance(this).loadImage(item.logo, mBackdropImg);
        }
        String lineInfo = !TextUtils.isEmpty(item.group) ? ("线路：" + item.group) : "点播";
        mCompanionMetaTv.setText(lineInfo + " · 渲染：" + rendererDisplayName(mRendererBackend)
                + " · " + (mUseMediaCodec ? "硬解" : "软解"));
        if (mCompanionAdapter != null) {
            mCompanionAdapter.notifyDataSetChanged();
        }

        saveCurrentWatchHistory(true);
        updateFavoriteButtonVisual();
        updateDownloadButtonVisual();

        mBufferingSpinner.setVisibility(View.VISIBLE);
        mIsPrepared = false;

        // Offline-first: if this episode is already downloaded locally, play directly from local storage
        String localPath = MobileDownloadManager.getInstance(this).getCompletedLocalPath(
                getCurrentDramaKey(),
                getActiveSourceName(),
                targetIdx,
                item.title,
                item.url
        );
        if (TextUtils.isEmpty(localPath) && item.url != null
                && (item.url.startsWith("/") || item.url.startsWith("file://"))) {
            File directLocal = new File(item.url.startsWith("file://")
                    ? android.net.Uri.parse(item.url).getPath() : item.url);
            if (directLocal.exists()) {
                localPath = directLocal.getAbsolutePath();
            }
        }
        if (!TextUtils.isEmpty(localPath)) {
            mIsPlayingLocalOffline = true;
            mCurrentUrl = localPath;
            updateCompanionMetaText();
            showGestureToast("离线播放 · 本地缓存");
            prepareFSPlayer(localPath);
            return;
        }

        mIsPlayingLocalOffline = false;
        updateCompanionMetaText();

        TVBoxSourceManager.getInstance(this).resolvePlayableUrl(item.url, new TVBoxSourceManager.ResolveUrlCallback() {
            @Override
            public void onResolved(String playableUrl) {
                if (mPlayRequestSeq != requestSeq || mCurrentIndex != targetIdx || isFinishing()) return;
                item.url = playableUrl;
                mCurrentUrl = playableUrl;
                prepareFSPlayer(playableUrl);
            }
        });
    }

    private void updateCompanionMetaText() {
        if (mCompanionMetaTv == null) return;
        String lineInfo = "点播";
        if (mCurrentIndex >= 0 && mCurrentIndex < mPlaylist.size()) {
            PlaylistItemMeta item = mPlaylist.get(mCurrentIndex);
            if (item != null && !TextUtils.isEmpty(item.group)) {
                lineInfo = "线路：" + item.group;
            }
        }
        String prefix = mIsPlayingLocalOffline ? "本地离线 · " : "";
        mCompanionMetaTv.setText(prefix + lineInfo + " · 渲染：" + rendererDisplayName(mRendererBackend)
                + " · " + (mUseMediaCodec ? "硬解" : "软解"));
        mCompanionMetaTv.setTextColor(mIsPlayingLocalOffline
                ? MobileUiKit.COLOR_SUCCESS
                : MobileUiKit.COLOR_TEXT_MUTED);
    }

    private void prepareFSPlayer(final String urlStr) {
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
                            startFSPlayerInternal(urlStr);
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

    private void startFSPlayerInternal(String urlStr) {
        mPlayer = new FSPlayer();
        mSurfaceRendererBackend = mRendererBackend;
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "video-renderer", mRendererBackend);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "infbuf", 0);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "packet-buffering", 1);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "analyzeduration", "1000000");
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "probesize", "10000000");
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "framedrop", 1);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "video-pictq-size", 6);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "max-fps", 119);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "loop", mLoopPlay ? 0 : 1);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "seek_flag_keyframe", 1);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "seg_inherit_options", "ijkapplication");
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "extension_picky", 0);

        boolean isLocalFile = !TextUtils.isEmpty(urlStr)
                && (urlStr.startsWith("/") || urlStr.startsWith("file://"));
        if (isLocalFile) {
            if (urlStr.toLowerCase(Locale.US).endsWith(".m3u8")) {
                mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "protocol_whitelist",
                        "async,cache,crypto,file,http,https,ijkhttphook,ijkinject,ijklivehook,ijklongurl,ijksegment,ijktcphook,pipe,rtp,tcp,tls,udp,ijkurlhook,data");
                mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "allowed_extensions", "ALL");
            }
        } else {
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "http_persistent", 0);
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "max_reload", 1);
            mPlayer.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "reconnect", 1);
        }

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
                mPlayer.setScalingMode(mScalingMode);
                applyRotationAndFlip();
                mPlayer.setSpeed(mPlaybackSpeed);
                long dur = mPlayer.getDuration();
                if (dur > 0) {
                    mLastKnownDurationMs = dur;
                }
                if (mPendingResumeSeekMs > 2000L) {
                    long seekTarget = mPendingResumeSeekMs;
                    if (dur > 0 && seekTarget >= dur - 5000L) {
                        seekTarget = 0L;
                    }
                    mPendingResumeSeekMs = 0L;
                    if (seekTarget > 0L) {
                        performSeekTo(seekTarget, false);
                        showGestureToast("已续播至 " + formatTime(seekTarget));
                    }
                } else {
                    mPendingResumeSeekMs = 0L;
                }
                saveCurrentWatchHistory(true);
                if (mIsActivityStarted) {
                    mIsPlayingState = true;
                    mAutoPausedOnStop = false;
                    mLastPlayStateChangeMs = SystemClock.elapsedRealtime();
                    mp.start();
                    updatePlayPauseIcon(true);
                    scheduleControlsAutoHide();
                } else {
                    mIsPlayingState = false;
                    mAutoPausedOnStop = true;
                    updatePlayPauseIcon(false);
                }
            }
        });

        mPlayer.setOnSeekCompleteListener(new IMediaPlayer.OnSeekCompleteListener() {
            @Override
            public void onSeekComplete(IMediaPlayer mp) {
                if (mp != mPlayer) return;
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
                    }
                } else if (what == IMediaPlayer.MEDIA_INFO_NOT_SEEKABLE) {
                    if (mSeekInFlight) {
                        clearInFlightSeek();
                        mBufferingSpinner.setVisibility(View.GONE);
                        showGestureToast("当前视频不支持拖动进度");
                    }
                }
                return false;
            }
        });

        mPlayer.setOnCompletionListener(new IMediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(IMediaPlayer mp) {
                if (mp != mPlayer) return;
                if (mLoopPlay) return;
                if (mCurrentIndex + 1 < mPlaylist.size()) {
                    playItemAt(mCurrentIndex + 1);
                } else {
                    mIsPlayingState = false;
                    mAutoPausedOnStop = false;
                    mLastPlayStateChangeMs = SystemClock.elapsedRealtime();
                    updatePlayPauseIcon(false);
                    setControlsVisible(true);
                }
            }
        });

        mPlayer.setOnErrorListener(new IMediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(IMediaPlayer mp, int what, int extra) {
                if (mp != mPlayer) return true;
                mBufferingSpinner.setVisibility(View.GONE);
                mIsPlayingState = false;
                mAutoPausedOnStop = false;
                updatePlayPauseIcon(false);
                if (mErrorPill != null) {
                    mErrorPill.setText("播放失败 (" + what + ")\n点击重试");
                    mErrorPill.setVisibility(View.VISIBLE);
                }
                setControlsVisible(true);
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
            if (mErrorPill != null) {
                mErrorPill.setText("无法打开视频：" + msg + "\n点击重试");
                mErrorPill.setVisibility(View.VISIBLE);
            }
        }
    }

    private FSPlayer detachPlayerForRelease() {
        final FSPlayer old = mPlayer;
        mPlayer = null;
        mIsPrepared = false;
        mIsPlayingState = false;
        mAutoPausedOnStop = false;
        mIsSeekingByBar = false;
        clearInFlightSeek();
        if (old != null) {
            try {
                old.setOnPreparedListener(null);
                old.setOnSeekCompleteListener(null);
                old.setOnInfoListener(null);
                old.setOnCompletionListener(null);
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

    private void togglePlayPause() {
        if (mPlayer == null || !mIsPrepared) return;
        mAutoPausedOnStop = false;
        mLastPlayStateChangeMs = SystemClock.elapsedRealtime();
        if (mIsPlayingState) {
            mIsPlayingState = false;
            mPlayer.pause();
            saveCurrentWatchHistory(true);
            showGestureToast("已暂停");
            mHandler.removeCallbacks(mHideControlsRunnable);
        } else {
            mIsPlayingState = true;
            mPlayer.start();
            showGestureToast("继续播放");
            scheduleControlsAutoHide();
        }
        updatePlayPauseIcon(mIsPlayingState);
    }

    private void updatePlayPauseIcon(boolean playing) {
        if (mPlayPauseBtn != null) {
            mPlayPauseBtn.setIconType(playing
                    ? MobileUiKit.PlayerIconView.ICON_PAUSE
                    : MobileUiKit.PlayerIconView.ICON_PLAY);
        }
    }

    private void performSeekTo(long targetMs, boolean saveHistory) {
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

        mLastKnownPositionMs = clamped;
        mLastKnownDurationMs = dur;
        mCurrentTimeTv.setText(formatTime(clamped));
        mTotalTimeTv.setText(formatTime(dur));
        mSeekBar.setProgress((int) Math.max(0, Math.min(1000, clamped * 1000L / dur)));
        mBufferingSpinner.setVisibility(View.VISIBLE);
        mPlayer.seekTo(clamped);
        if (saveHistory) {
            saveCurrentWatchHistory(true);
        }
    }

    private void clearInFlightSeek() {
        mSeekInFlight = false;
        mInFlightSeekTargetMs = -1L;
        mInFlightSeekOriginMs = -1L;
        mInFlightSeekStartedMs = 0L;
        mSeekCompletedAtMs = 0L;
        mSeekRenderedAtMs = 0L;
    }

    private void updatePlaybackProgress() {
        if (mPlayer == null || !mIsPrepared) return;
        if (SystemClock.elapsedRealtime() - mLastPlayStateChangeMs > 600L) {
            boolean actualPlaying = mPlayer.isPlaying();
            if (actualPlaying != mIsPlayingState) {
                mIsPlayingState = actualPlaying;
                updatePlayPauseIcon(actualPlaying);
            }
        }
        if (mIsSeekingByBar || mActiveGesture == GESTURE_SEEK) return;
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
                mCurrentTimeTv.setText(formatTime(mInFlightSeekTargetMs));
                mTotalTimeTv.setText(formatTime(dur));
                int targetProgress = (int) ((mInFlightSeekTargetMs * 1000L) / dur);
                mSeekBar.setProgress(Math.max(0, Math.min(1000, targetProgress)));
                return;
            }
            clearInFlightSeek();
            mBufferingSpinner.setVisibility(View.GONE);
        }
        if (dur > 0) {
            mLastKnownPositionMs = pos;
            mLastKnownDurationMs = dur;
            mCurrentTimeTv.setText(formatTime(pos));
            mTotalTimeTv.setText(formatTime(dur));
            int progress = (int) ((pos * 1000L) / dur);
            mSeekBar.setProgress(Math.max(0, Math.min(1000, progress)));
            saveCurrentWatchHistory(false);
        }
    }

    private void saveCurrentWatchHistory(boolean force) {
        if (mPlaylist.isEmpty() || mCurrentIndex < 0 || mCurrentIndex >= mPlaylist.size()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!force && (now - mLastHistorySaveMs) < HISTORY_SAVE_INTERVAL_MS) {
            return;
        }
        mLastHistorySaveMs = now;

        PlaylistItemMeta item = mPlaylist.get(mCurrentIndex);
        long pos = mLastKnownPositionMs;
        long dur = mLastKnownDurationMs;
        if (mSeekInFlight && mInFlightSeekTargetMs >= 0L) {
            pos = mInFlightSeekTargetMs;
        } else if (mPlayer != null && mIsPrepared && mPendingResumeSeekMs <= 0L) {
            try {
                long curPos = mPlayer.getCurrentPosition();
                long curDur = mPlayer.getDuration();
                if (curDur > 0) {
                    dur = curDur;
                    pos = curPos;
                    mLastKnownDurationMs = curDur;
                    mLastKnownPositionMs = curPos;
                } else if (curPos > 0) {
                    pos = curPos;
                    mLastKnownPositionMs = curPos;
                }
            } catch (Exception ignored) {
            }
        } else if (mPendingResumeSeekMs > 0L) {
            pos = mPendingResumeSeekMs;
        }

        String sourceName = !TextUtils.isEmpty(item.group) ? item.group : "";
        if (TextUtils.isEmpty(sourceName) && mVodItem != null && mVodItem.playSources != null
                && mSelectedSourceIndex >= 0 && mSelectedSourceIndex < mVodItem.playSources.size()) {
            sourceName = mVodItem.playSources.get(mSelectedSourceIndex).sourceName;
        }
        String epUrl = !TextUtils.isEmpty(item.url) ? item.url : mCurrentUrl;
        MobileUserStore.getInstance(this).recordWatchProgress(
                mVodItem,
                mSite,
                sourceName,
                mSelectedSourceIndex,
                mCurrentIndex,
                item.title,
                epUrl,
                pos,
                dur
        );
    }

    private void applyRotationAndFlip() {
        if (mPlayer == null) return;
        float rx = mFlipV ? 180f : 0f;
        float ry = mFlipH ? 180f : 0f;
        float rz = mRotateZIndex * 90f;
        mPlayer.setRotateDegrees(rx, ry, rz);
    }

    // ==================== Remote Cast (Local & Online) ====================

    private void onCastCurrentSourceClicked() {
        scheduleControlsAutoHide();
        RemoteCastHelper.resolveTargetDevice(this, REQ_CAST_SCAN_QR, new RemoteCastHelper.DeviceCallback() {
            @Override
            public void onDeviceChosen(PairedDevice device) {
                pushCurrentPlaybackToDevice(device);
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
                        pushCurrentPlaybackToDevice(device);
                    }
                });
            }
        }
    }

    private void pushCurrentPlaybackToDevice(final PairedDevice device) {
        if (device == null) return;
        PlaylistItemMeta currentItem = (mCurrentIndex >= 0 && mCurrentIndex < mPlaylist.size())
                ? mPlaylist.get(mCurrentIndex) : null;

        if (!TextUtils.isEmpty(mCurrentUrl)) {
            buildAndSendCastPlaylist(device, mCurrentUrl);
            return;
        }
        if (currentItem == null || TextUtils.isEmpty(currentItem.url)) {
            Toast.makeText(this, "当前无可推送的播放源", Toast.LENGTH_SHORT).show();
            return;
        }
        if (RemoteCastHelper.isLocalSource(currentItem.url)) {
            buildAndSendCastPlaylist(device, currentItem.url);
            return;
        }
        Toast.makeText(this, "正在解析播放地址…", Toast.LENGTH_SHORT).show();
        TVBoxSourceManager.getInstance(this).resolvePlayableUrl(
                currentItem.url,
                new TVBoxSourceManager.ResolveUrlCallback() {
                    @Override
                    public void onResolved(String playableUrl) {
                        if (isFinishing()) return;
                        if (TextUtils.isEmpty(playableUrl)) {
                            Toast.makeText(MobilePlayerActivity.this, "解析播放地址失败", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        buildAndSendCastPlaylist(device, playableUrl);
                    }
                }
        );
    }

    private void buildAndSendCastPlaylist(final PairedDevice device, String resolvedCurrentUrl) {
        MobileDownloadManager dm = MobileDownloadManager.getInstance(this);
        String dramaKey = getCurrentDramaKey();
        String sourceName = getActiveSourceName();
        String dramaTitle = (mVodItem != null && !TextUtils.isEmpty(mVodItem.vodName)) ? mVodItem.vodName : "";

        List<CastItem> items = new ArrayList<>();
        int startIndex = 0;

        if (mPlaylist.isEmpty()) {
            String castUrl = RemoteCastHelper.toCastableUrl(this, resolvedCurrentUrl, dramaTitle);
            if (!TextUtils.isEmpty(castUrl)) {
                String title = !TextUtils.isEmpty(dramaTitle) ? dramaTitle : "当前视频";
                items.add(new CastItem(castUrl, title, RemoteProtocol.guessMediaType(castUrl), 0, false));
            }
        } else {
            for (int i = 0; i < mPlaylist.size(); i++) {
                PlaylistItemMeta ep = mPlaylist.get(i);
                if (ep == null) continue;
                String raw;
                if (i == mCurrentIndex) {
                    raw = resolvedCurrentUrl;
                } else {
                    String localPath = dm.getCompletedLocalPath(dramaKey, sourceName, i, ep.title, ep.url);
                    raw = !TextUtils.isEmpty(localPath) ? localPath : ep.url;
                }
                if (TextUtils.isEmpty(raw)) continue;

                String epLabel = MobileProfilePanel.extractShortEpisodeLabel(ep.title, i);
                String fullTitle;
                if (!TextUtils.isEmpty(dramaTitle) && !TextUtils.isEmpty(epLabel)
                        && !epLabel.contains(dramaTitle)) {
                    fullTitle = dramaTitle + " · " + epLabel;
                } else {
                    fullTitle = !TextUtils.isEmpty(ep.title) ? ep.title : dramaTitle;
                }

                String castUrl = RemoteCastHelper.toCastableUrl(this, raw, fullTitle);
                if (TextUtils.isEmpty(castUrl)) continue;
                if (i == mCurrentIndex) {
                    startIndex = items.size();
                }
                items.add(new CastItem(castUrl, fullTitle, RemoteProtocol.guessMediaType(castUrl), 0, false));
            }
        }

        if (items.isEmpty()) {
            Toast.makeText(this, "无法生成可推送的媒体地址", Toast.LENGTH_SHORT).show();
            return;
        }

        String sourceHint = RemoteCastHelper.isLocalSource(resolvedCurrentUrl) ? "本地离线源" : "在线源";
        if (RemoteCastHelper.isLocalSource(resolvedCurrentUrl)) {
            MobileDownloadNotifier.requestPermissionIfNeeded(this);
        }
        Toast.makeText(this, "正在推送" + sourceHint + "至「" + device.name + "」…", Toast.LENGTH_SHORT).show();

        RemoteCastClient.cast(this, device, items, startIndex, new RemoteCastClient.CastCallback() {
            @Override
            public void onResult(boolean ok, String message) {
                if (isFinishing()) return;
                if (ok) {
                    if (mPlayer != null && mIsPrepared && mIsPlayingState) {
                        mIsPlayingState = false;
                        mLastPlayStateChangeMs = SystemClock.elapsedRealtime();
                        mPlayer.pause();
                        updatePlayPauseIcon(false);
                        saveCurrentWatchHistory(true);
                    }
                    showGestureToast("已投屏至 " + device.name);
                } else {
                    Toast.makeText(MobilePlayerActivity.this,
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

    // ==================== Bottom Sheets (Speed / Episodes / Tracks / Settings) ====================

    private void showSpeedSheet() {
        final float[] speeds = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f};
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 16);
        content.setPadding(pad, MobileUiKit.dp(this, 4), pad, MobileUiKit.dp(this, 22));

        TextView title = new TextView(this);
        title.setText("播放倍速");
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTypeface(AuraFonts.semiBold(MobilePlayerActivity.this));
        content.addView(title);

        final Dialog[] dlgRef = new Dialog[1];
        ScrollView speedScroll = new ScrollView(this);
        LinearLayout speedList = new LinearLayout(this);
        speedList.setOrientation(LinearLayout.VERTICAL);
        for (final float spd : speeds) {
            boolean active = Math.abs(mPlaybackSpeed - spd) < 0.01f;
            TextView row = makeSheetOptionRow((active ? "✓  " : "") + spd + "×", active);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mPlaybackSpeed = spd;
                    if (mPlayer != null) mPlayer.setSpeed(spd);
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                }
            });
            speedList.addView(row);
        }
        speedScroll.addView(speedList);
        content.addView(speedScroll);
        dlgRef[0] = MobileUiKit.createBottomSheetDialog(this, content, 0.78f);
        dlgRef[0].show();
    }

    private void showEpisodesSheet() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 16);
        content.setPadding(pad, MobileUiKit.dp(this, 4), pad, MobileUiKit.dp(this, 20));

        TextView title = new TextView(this);
        title.setText("选集（共 " + mPlaylist.size() + " 集）");
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(title, 16.5f, 700, true, -0.01f);
        content.addView(title);

        final Dialog[] dlgRef = new Dialog[1];
        RecyclerView epRecycler = new RecyclerView(this);
        epRecycler.setLayoutManager(new LinearLayoutManager(this));
        epRecycler.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @NonNull
            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                TextView row = makeSheetOptionRow("", false);
                RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.topMargin = MobileUiKit.dp(parent.getContext(), 8);
                row.setLayoutParams(lp);
                return new RecyclerView.ViewHolder(row) {};
            }

            @Override
            public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
                final int idx = position;
                PlaylistItemMeta item = mPlaylist.get(idx);
                boolean active = (idx == mCurrentIndex);
                TextView row = (TextView) holder.itemView;
                row.setText((active ? "▶  " : "") + item.title);
                row.setTextColor(active ? AuraPalette.ON_FOCUS : MobileUiKit.COLOR_TEXT_PRIMARY);
                row.setTypeface(active ? AuraFonts.semiBold(MobilePlayerActivity.this)
                        : AuraFonts.regular(MobilePlayerActivity.this));
                row.setBackground(MobileUiKit.rippleSmooth(
                        active ? AuraPalette.FOCUS : AuraPalette.FILL,
                        MobileUiKit.dp(MobilePlayerActivity.this, 12),
                        active ? 0x33FFFFFF : AuraPalette.HAIRLINE,
                        MobileUiKit.dp(MobilePlayerActivity.this, 1)));
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        mPendingResumeSeekMs = 0L;
                        playItemAt(idx);
                    }
                });
            }

            @Override
            public int getItemCount() {
                return mPlaylist.size();
            }
        });
        if (mCurrentIndex > 0 && mCurrentIndex < mPlaylist.size()) {
            epRecycler.scrollToPosition(Math.max(0, mCurrentIndex - 2));
        }
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = MobileUiKit.dp(this, 8);
        content.addView(epRecycler, sLp);

        dlgRef[0] = MobileUiKit.createBottomSheetDialog(this, content, 0.78f);
        dlgRef[0].show();
    }

    private void showTracksSheet() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 16);
        content.setPadding(pad, MobileUiKit.dp(this, 4), pad, MobileUiKit.dp(this, 22));

        TextView title = new TextView(this);
        title.setText("音轨与字幕");
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTypeface(AuraFonts.semiBold(MobilePlayerActivity.this));
        content.addView(title);

        final Dialog[] dlgRef = new Dialog[1];
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        if (mPlayer == null || !mIsPrepared) {
            TextView empty = new TextView(this);
            empty.setText("视频缓冲完成后可切换音轨与字幕");
            empty.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
            empty.setPadding(0, MobileUiKit.dp(this, 16), 0, MobileUiKit.dp(this, 16));
            body.addView(empty);
        } else {
            addTrackSection(body, "音轨", ITrackInfo.MEDIA_TRACK_TYPE_AUDIO, dlgRef);
            addTrackSection(body, "字幕", ITrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT, dlgRef);
        }

        scroll.addView(body);
        content.addView(scroll);
        dlgRef[0] = MobileUiKit.createBottomSheetDialog(this, content, 0.75f);
        dlgRef[0].show();
    }

    private void addTrackSection(LinearLayout parent, String sectionTitle, final int trackType, final Dialog[] dlgRef) {
        TextView hdr = new TextView(this);
        hdr.setText(sectionTitle);
        hdr.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
        hdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        hdr.setTypeface(AuraFonts.semiBold(MobilePlayerActivity.this));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.topMargin = MobileUiKit.dp(this, 12);
        parent.addView(hdr, hLp);

        FSTrackInfo[] tracks = mPlayer.getTrackInfo();
        final int selected = mPlayer.getSelectedTrack(trackType);
        int count = 0;

        if (trackType == ITrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT) {
            TextView offRow = makeSheetOptionRow((selected < 0 ? "✓  " : "") + "关闭字幕", selected < 0);
            offRow.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (selected >= 0) mPlayer.deselectTrack(selected);
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                }
            });
            parent.addView(offRow);
        }

        if (tracks != null) {
            for (int i = 0; i < tracks.length; i++) {
                if (tracks[i].getTrackType() == trackType) {
                    final int idx = i;
                    count++;
                    boolean isSel = (i == selected);
                    String lang = !TextUtils.isEmpty(tracks[i].getLanguage()) ? tracks[i].getLanguage() : ("轨道 " + count);
                    TextView row = makeSheetOptionRow((isSel ? "✓  " : "") + lang, isSel);
                    row.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            mPlayer.selectTrack(idx);
                            if (dlgRef[0] != null) dlgRef[0].dismiss();
                        }
                    });
                    parent.addView(row);
                }
            }
        }
        if (count == 0) {
            TextView none = new TextView(this);
            none.setText("当前流无可选" + sectionTitle);
            none.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
            none.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            none.setPadding(0, MobileUiKit.dp(this, 6), 0, MobileUiKit.dp(this, 4));
            parent.addView(none);
        }
    }

    private void showSettingsSheet() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 16);
        content.setPadding(pad, MobileUiKit.dp(this, 4), pad, MobileUiKit.dp(this, 22));

        TextView title = new TextView(this);
        title.setText("播放设置");
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTypeface(AuraFonts.semiBold(MobilePlayerActivity.this));
        content.addView(title);

        final Dialog[] dlgRef = new Dialog[1];
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        // Scaling mode
        addSettingChipGroup(body, "画面铺满模式",
                new String[]{"适应", "填充", "拉伸"},
                mScalingMode,
                new OnChipSelected() {
                    @Override
                    public void onSelected(int idx) {
                        mScalingMode = idx;
                        mPrefs.edit().putInt("picture_fill_mode", idx).apply();
                        if (mPlayer != null) mPlayer.setScalingMode(idx);
                    }
                });

        // Rotation
        addSettingChipGroup(body, "画面旋转",
                new String[]{"0°", "90°", "180°", "270°"},
                mRotateZIndex,
                new OnChipSelected() {
                    @Override
                    public void onSelected(int idx) {
                        mRotateZIndex = idx;
                        applyRotationAndFlip();
                    }
                });

        // Decoder
        addSettingChipGroup(body, "解码方式（重载生效）",
                new String[]{"硬件解码", "软件解码"},
                mUseMediaCodec ? 0 : 1,
                new OnChipSelected() {
                    @Override
                    public void onSelected(int idx) {
                        mUseMediaCodec = (idx == 0);
                        mPrefs.edit().putBoolean("enable_hw_decode", mUseMediaCodec).apply();
                        updateCompanionMetaText();
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        if (!TextUtils.isEmpty(mCurrentUrl)) {
                            prepareFSPlayer(mCurrentUrl);
                        } else {
                            playItemAt(mCurrentIndex);
                        }
                    }
                });

        // Renderer
        final String[] renderers = {"opengl", "auto", "vulkan"};
        int rIdx = "auto".equals(mRendererBackend) ? 1 : ("vulkan".equals(mRendererBackend) ? 2 : 0);
        addSettingChipGroup(body, "渲染后端（重载生效）",
                new String[]{"OpenGL ES", "自动", "Vulkan"},
                rIdx,
                new OnChipSelected() {
                    @Override
                    public void onSelected(int idx) {
                        mRendererBackend = renderers[idx];
                        mPrefs.edit().putString("mobile_video_renderer", mRendererBackend).apply();
                        updateCompanionMetaText();
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        if (!TextUtils.isEmpty(mCurrentUrl)) {
                            prepareFSPlayer(mCurrentUrl);
                        } else {
                            playItemAt(mCurrentIndex);
                        }
                    }
                });

        // Loop & HUD toggles
        addSettingChipGroup(body, "单集循环",
                new String[]{"关闭", "开启"},
                mLoopPlay ? 1 : 0,
                new OnChipSelected() {
                    @Override
                    public void onSelected(int idx) {
                        mLoopPlay = (idx == 1);
                        mPrefs.edit().putBoolean("loop_play", mLoopPlay).apply();
                        if (mPlayer != null) mPlayer.setLooping(mLoopPlay);
                    }
                });

        addSettingChipGroup(body, "调试信息 (HUD)",
                new String[]{"隐藏", "显示"},
                mShowHud ? 1 : 0,
                new OnChipSelected() {
                    @Override
                    public void onSelected(int idx) {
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

    private interface OnChipSelected {
        void onSelected(int index);
    }

    private void addSettingChipGroup(LinearLayout parent, String label, String[] options,
                                     final int activeIdx, final OnChipSelected cb) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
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
                        btns[j].setTypeface(isSel ? AuraFonts.semiBold(MobilePlayerActivity.this)
                                : AuraFonts.medium(MobilePlayerActivity.this));
                        btns[j].setBackground(MobileUiKit.rippleSmooth(
                                isSel ? AuraPalette.FOCUS : AuraPalette.FILL,
                                MobileUiKit.dp(MobilePlayerActivity.this, 18),
                                isSel ? 0x33FFFFFF : AuraPalette.HAIRLINE,
                                MobileUiKit.dp(MobilePlayerActivity.this, 1)
                        ));
                    }
                    cb.onSelected(idx);
                }
            });
            btns[i] = btn;
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) bLp.leftMargin = MobileUiKit.dp(this, 8);
            row.addView(btn, bLp);
        }
        parent.addView(row, rLp);
    }

    private TextView makeSheetOptionRow(String label, boolean active) {
        TextView row = new TextView(this);
        row.setText(label);
        row.setTextColor(active ? AuraPalette.ON_FOCUS : MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(row, 14f, active ? 600 : 400, false, 0f);
        row.setSingleLine(true);
        row.setEllipsize(TextUtils.TruncateAt.END);
        row.setPadding(MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 12),
                MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 12));
        row.setBackground(MobileUiKit.rippleSmooth(
                active ? AuraPalette.FOCUS : AuraPalette.FILL,
                MobileUiKit.dp(this, 12),
                active ? 0x33FFFFFF : AuraPalette.HAIRLINE,
                MobileUiKit.dp(this, 1)
        ));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = MobileUiKit.dp(this, 8);
        row.setLayoutParams(lp);
        return row;
    }

    @Override
    public void onBackPressed() {
        if (mIsLocked) {
            setControlsVisible(true);
            showGestureToast("屏幕已锁定，点击锁图标解锁");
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

    private static String rendererDisplayName(String backend) {
        if ("vulkan".equals(backend)) return "Vulkan";
        if ("auto".equals(backend)) return "自动";
        return "OpenGL ES";
    }

    private static String formatTime(long ms) {
        if (ms < 0) ms = 0;
        long totalSec = ms / 1000L;
        long hrs = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (hrs > 0) {
            return String.format(Locale.US, "%02d:%02d:%02d", hrs, mins, secs);
        }
        return String.format(Locale.US, "%02d:%02d", mins, secs);
    }

    // ==================== Portrait Companion Episode Grid ====================

    private class CompanionEpisodeAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        private static final int VIEW_TYPE_HEADER = 0;
        private static final int VIEW_TYPE_EPISODE = 1;

        @Override
        public int getItemViewType(int position) {
            return position == 0 ? VIEW_TYPE_HEADER : VIEW_TYPE_EPISODE;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            if (viewType == VIEW_TYPE_HEADER) {
                if (mCompanionHeaderView.getParent() instanceof ViewGroup) {
                    ((ViewGroup) mCompanionHeaderView.getParent()).removeView(mCompanionHeaderView);
                }
                return new HeaderVH(mCompanionHeaderView);
            }
            Context ctx = parent.getContext();
            TextView tv = new TextView(ctx);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setClickable(true);
            tv.setPadding(MobileUiKit.dp(ctx, 8), MobileUiKit.dp(ctx, 11),
                    MobileUiKit.dp(ctx, 8), MobileUiKit.dp(ctx, 11));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            int m = MobileUiKit.dp(ctx, 4);
            lp.setMargins(m, m, m, m);
            tv.setLayoutParams(lp);
            return new EpisodeVH(tv);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            if (position == 0 || !(holder instanceof EpisodeVH)) {
                return;
            }
            int listPos = position - 1;
            final int idx = mReverseEpisodes ? (mPlaylist.size() - 1 - listPos) : listPos;
            PlaylistItemMeta item = mPlaylist.get(idx);
            boolean active = (idx == mCurrentIndex);
            String shortLabel = item.title;
            int dash = shortLabel.lastIndexOf(" - ");
            if (dash >= 0 && dash + 3 < shortLabel.length()) {
                shortLabel = shortLabel.substring(dash + 3);
            }
            EpisodeVH epHolder = (EpisodeVH) holder;
            String localPath = MobileDownloadManager.getInstance(MobilePlayerActivity.this)
                    .getCompletedLocalPath(getCurrentDramaKey(), getActiveSourceName(), idx, item.title, item.url);
            boolean isCached = !TextUtils.isEmpty(localPath);
            epHolder.tv.setText(isCached ? ("↓ " + shortLabel) : shortLabel);
            epHolder.tv.setTextColor(active
                    ? Color.WHITE
                    : (isCached ? MobileUiKit.COLOR_SUCCESS : MobileUiKit.COLOR_TEXT_PRIMARY));
            epHolder.tv.setTypeface((active || isCached) ? AuraFonts.semiBold(MobilePlayerActivity.this) : AuraFonts.regular(MobilePlayerActivity.this));
            epHolder.tv.setBackground(MobileUiKit.rippleRounded(
                    active
                            ? MobileUiKit.COLOR_ACCENT
                            : (isCached ? AuraPalette.GREEN_SOFT : AuraPalette.FILL),
                    MobileUiKit.dp(MobilePlayerActivity.this, 9),
                    active
                            ? MobileUiKit.COLOR_ACCENT_BRIGHT
                            : (isCached ? 0x7730D158 : AuraPalette.HAIRLINE_STRONG),
                    MobileUiKit.dp(MobilePlayerActivity.this, 1)
            ));
            epHolder.tv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mPendingResumeSeekMs = 0L;
                    playItemAt(idx);
                }
            });
        }

        @Override
        public int getItemCount() {
            return 1 + mPlaylist.size();
        }

        class HeaderVH extends RecyclerView.ViewHolder {
            HeaderVH(View itemView) {
                super(itemView);
            }
        }

        class EpisodeVH extends RecyclerView.ViewHolder {
            final TextView tv;

            EpisodeVH(TextView itemView) {
                super(itemView);
                this.tv = itemView;
            }
        }
    }
}
