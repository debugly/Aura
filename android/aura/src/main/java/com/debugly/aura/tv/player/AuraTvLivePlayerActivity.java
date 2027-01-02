package com.debugly.aura.tv.player;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.util.Rational;
import android.util.TypedValue;
import android.view.GestureDetector;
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
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.debugly.aura.tv.model.TVBoxModels.PlaylistItemMeta;
import com.debugly.aura.tv.source.TVBoxSourceManager;
import com.debugly.aura.tv.ui.TvSounds;
import com.debugly.aura.tv.ui.TvUiKit;
import com.debugly.aura.ui.AuraFonts;
import com.debugly.aura.ui.AuraPalette;
import com.debugly.fsplayer.player.FSHudView;
import com.debugly.fsplayer.player.FSPlayer;
import com.debugly.fsplayer.player.IMediaPlayer;
import com.debugly.fsplayer.player.misc.FSTrackInfo;
import com.debugly.fsplayer.player.misc.ITrackInfo;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Dedicated Android TV IPTV Live Player Activity with authentic IPTV UX:
 * - Channel Switching: UP/DOWN D-Pad keys, Number keys (0-9 direct channel tune), vertical touch swipe
 * - Channel Selector Drawer (Dual-column Group + Channel list): OK/Enter key, single screen tap
 * - Settings Drawer: MENU key, HELP key, Long-Press OK key, double screen tap, long-press screen
 */
public class AuraTvLivePlayerActivity extends Activity implements SurfaceHolder.Callback {

    private static final String PREFS_PLAYER = "aura_tv_player_prefs_v1";
    private static final String KEY_LAST_LIVE_CHANNEL_URL = "last_live_channel_url";
    private static final int DRAWER_AUTO_HIDE_MS = 12000;
    private static final int NUMBER_TUNE_COMMIT_MS = 1800;

    // Static in-memory playlist transfer so 130+ IPTV channels don't hit Intent binder limits
    private static List<PlaylistItemMeta> sPendingLivePlaylist;
    private static int sPendingStartIndex = -1;

    public static void launchWithLiveList(Context context,
                                          List<PlaylistItemMeta> channels,
                                          int startIndex) {
        sPendingLivePlaylist = channels != null ? new ArrayList<>(channels) : new ArrayList<PlaylistItemMeta>();
        sPendingStartIndex = startIndex;
        Intent intent = new Intent(context, AuraTvLivePlayerActivity.class);
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        context.startActivity(intent);
    }

    private static java.lang.ref.WeakReference<AuraTvLivePlayerActivity> sActiveInstance;

    /** Closes the currently open live player (used before a remote cast replaces it). */
    public static void finishActiveInstance() {
        AuraTvLivePlayerActivity act = sActiveInstance != null ? sActiveInstance.get() : null;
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
    private FrameLayout mBufferingSpinner;
    private TextView mCenterToastBadge;
    private boolean mIsPrepared = false;
    private boolean mIsActivityStarted = false;
    private boolean mAutoPausedOnStop = false;
    private boolean mIsRecording = false;
    private Object mBackInvokedCallback;
    private String mPendingPlayUrl;
    private int mPlaySessionSeq = 0;
    private final ExecutorService mReleaseExecutor = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "aura-tv-live-release");
            t.setDaemon(true);
            return t;
        }
    });

    // Top-Right Digital Channel Number Input Overlay ("001" + target channel preview)
    private LinearLayout mNumberTuneOverlay;
    private TextView mNumberDigitsLabel;
    private TextView mNumberPreviewNameLabel;
    private final StringBuilder mNumberInputBuffer = new StringBuilder();

    // Left Dual-Column Channel Selector Drawer (OK / Single Tap)
    private LinearLayout mChannelSelectorOverlay;
    private RecyclerView mGroupListView;
    private RecyclerView mChannelListView;
    private GroupAdapter mGroupAdapter;
    private ChannelAdapter mChannelAdapter;
    private TextView mSelectorGroupTitleLabel;
    private TextView mSelectorCountLabel;
    private boolean mSuppressGroupFocusSwitch = false;

    // Right Live Settings Drawer (Menu / Help / Long-Press OK / Double Tap / Long-Press Screen)
    private LinearLayout mSettingsDrawerOverlay;
    private final TextView[] mSettingsTabBtns = new TextView[3]; // 0: 画面与解码, 1: 音频与音轨, 2: 录制与工具
    private ScrollView mSettingsScroll;
    private LinearLayout mSettingsContentContainer;
    private int mActiveSettingsTab = 0;
    private boolean mSuppressSettingsTabFocusSwitch = false;

    // Channel Data & Group Organization
    private final List<PlaylistItemMeta> mAllChannels = new ArrayList<>();
    private final List<String> mGroupNames = new ArrayList<>();
    private final Map<String, List<Integer>> mGroupToChannelIndices = new LinkedHashMap<>();
    private int mCurrentChannelIndex = 0;
    private int mActiveGroupIndex = 0;
    private String mPlayingUrl = "";
    private boolean mOkLongPressConsumed = false;

    // Player Settings State (shared with VOD player preferences)
    private SharedPreferences mPrefs;
    private int mAspectRatioMode = 0; // 0: 原始, 1: 4:3, 2: 16:9, 3: 1:1
    private int mScalingMode = FSPlayer.FS_SCALING_MODE_ASPECT_FIT; // 0: 适应, 1: 填充, 2: 拉伸
    private boolean mIs4kDisplay = false;
    private boolean mRetroTvMode = false;
    private int mRotateZIndex = 0;
    private boolean mFlipHorizontal = false;
    private boolean mFlipVertical = false;
    private boolean mDeinterlace = false;
    private boolean mUseMediaCodec = true;
    private String mRendererBackend = "auto";
    private String mSurfaceRendererBackend = null;
    private boolean mAllowHdrDirect = true;
    private float mBrightness = 1.0f;
    private float mContrast = 1.0f;
    private float mSaturation = 1.0f;
    private int mAudioChannel = FSPlayer.AUDIO_CHANNEL_STEREO;
    private float mAudioDelay = 0.0f;
    private float mVolumePercent = 100f;
    private boolean mShowHud = false;
    private int mRecordMethod = 0;
    private String mRecordFormat = "ts";
    private int mSnapshotType = FSPlayer.FS_SNAPSHOT_TYPE_SCREEN;
    private String mSnapshotFormat = "png";
    private int mLogLevel = FSPlayer.IJK_LOG_DEFAULT;
    private boolean mInvertUpDownChannel = false; // Traditional IPTV option: Up=Prev/Next

    // Gesture Detector for touch screen / air mouse interactions
    private GestureDetector mGestureDetector;

    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private final Runnable mAutoHideChannelSelectorRunnable = new Runnable() {
        @Override
        public void run() {
            hideChannelSelector();
        }
    };

    private final Runnable mHideCenterToastRunnable = new Runnable() {
        @Override
        public void run() {
            if (mCenterToastBadge != null) {
                mCenterToastBadge.setVisibility(View.GONE);
            }
        }
    };

    private final Runnable mCommitNumberTuneRunnable = new Runnable() {
        @Override
        public void run() {
            commitNumberChannelTune();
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
        mIs4kDisplay = TvRetroFrameHelper.is4kDisplay(this);
        loadPersistedPreferences();

        FSPlayer.loadLibrariesOnce(null);
        TvSounds.init(this);

        setupGestureDetector();
        setupUI();
        registerPredictiveBackHandler();
        initChannelsAndStart();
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
        mShowHud = mPrefs.getBoolean("show_hud", false);
        mRecordMethod = mPrefs.getInt("record_method", 0);
        mRecordFormat = mPrefs.getString("record_format", "ts");
        mSnapshotType = mPrefs.getInt("snapshot_type", FSPlayer.FS_SNAPSHOT_TYPE_SCREEN);
        mSnapshotFormat = mPrefs.getString("snapshot_format", "png");
        mLogLevel = mPrefs.getInt("log_level", FSPlayer.IJK_LOG_DEFAULT);
        mInvertUpDownChannel = mPrefs.getBoolean("iptv_invert_up_down", false);
    }

    /**
     * Touch & Air-Mouse Gestures:
     * - Single tap screen: Toggle Channel Selector
     * - Double tap screen: Open Settings Drawer
     * - Long press screen: Open Settings Drawer
     * - Vertical fling / swipe on screen: Switch channel up/down
     */
    private void setupGestureDetector() {
        mGestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (isSettingsVisible()) {
                    hideSettingsDrawer();
                    return true;
                }
                if (isChannelSelectorVisible()) {
                    hideChannelSelector();
                } else {
                    showChannelSelector();
                }
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (isChannelSelectorVisible()) {
                    hideChannelSelector();
                }
                if (isSettingsVisible()) {
                    hideSettingsDrawer();
                } else {
                    showSettingsDrawer();
                }
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                if (isChannelSelectorVisible()) {
                    hideChannelSelector();
                }
                if (!isSettingsVisible()) {
                    showSettingsDrawer();
                }
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (e1 == null || e2 == null || isChannelSelectorVisible() || isSettingsVisible()) {
                    return false;
                }
                float dy = e2.getY() - e1.getY();
                float dx = e2.getX() - e1.getX();
                if (Math.abs(dy) > Math.abs(dx) && Math.abs(dy) > TvUiKit.dp(AuraTvLivePlayerActivity.this, 56)) {
                    if (dy < 0) {
                        // Swipe Up -> Next channel
                        switchChannelRelative(1);
                    } else {
                        // Swipe Down -> Previous channel
                        switchChannelRelative(-1);
                    }
                    return true;
                }
                return false;
            }
        });
    }

    private void setupUI() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // 1. Video Viewport & SurfaceView
        mVideoViewport = new FrameLayout(this);
        mVideoViewport.setBackgroundColor(Color.BLACK);
        mVideoViewport.setClickable(true);
        mVideoViewport.setFocusable(false);
        mVideoViewport.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                return mGestureDetector.onTouchEvent(event);
            }
        });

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

        // HUD Overlay (top-left when enabled)
        mHudView = new FSHudView(this);
        mHudView.setFocusable(false);
        mHudView.setFocusableInTouchMode(false);
        mHudView.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        mHudView.setVisibility(mShowHud ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START
        );
        hudLp.topMargin = TvUiKit.dp(this, 24);
        hudLp.leftMargin = TvUiKit.dp(this, 24);
        mVideoViewport.addView(mHudView, hudLp);

        // Center Buffering Spinner (Liquid Glass pill)
        mBufferingSpinner = TvUiKit.makeGlassSpinnerPill(this);
        mVideoViewport.addView(mBufferingSpinner);

        // Center Toast Badge
        mCenterToastBadge = new TextView(this);
        mCenterToastBadge.setTextColor(Color.WHITE);
        mCenterToastBadge.setPadding(
                TvUiKit.dp(this, 22), TvUiKit.dp(this, 11),
                TvUiKit.dp(this, 22), TvUiKit.dp(this, 11)
        );
        mCenterToastBadge.setBackground(TvUiKit.glassPanel(this, mCenterToastBadge, 16f, true, true));
        AuraFonts.apply(mCenterToastBadge, 15.5f, 600, false, 0f);
        mCenterToastBadge.setVisibility(View.GONE);
        mVideoViewport.addView(mCenterToastBadge, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
        ));

        root.addView(mVideoViewport, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        // 2. Top-Right Number Key Channel Tuning Overlay
        buildNumberTuneOverlay(root);

        // 3. Left Dual-Column Channel Selector Drawer (Group + Channel list)
        buildChannelSelectorDrawer(root);

        // 5. Right IPTV Settings Drawer
        buildSettingsDrawer(root);

        setContentView(root);
    }

    private void buildNumberTuneOverlay(FrameLayout root) {
        mNumberTuneOverlay = new LinearLayout(this);
        mNumberTuneOverlay.setOrientation(LinearLayout.VERTICAL);
        mNumberTuneOverlay.setGravity(Gravity.END);
        mNumberTuneOverlay.setBackground(TvUiKit.glassPanel(this, mNumberTuneOverlay, 18f, true, true));
        int padH = TvUiKit.dp(this, 20);
        int padV = TvUiKit.dp(this, 12);
        mNumberTuneOverlay.setPadding(padH, padV, padH, padV);
        mNumberTuneOverlay.setVisibility(View.GONE);

        mNumberDigitsLabel = new TextView(this);
        mNumberDigitsLabel.setTextColor(TvUiKit.COLOR_LIVE_CYAN);
        AuraFonts.apply(mNumberDigitsLabel, 34f, 700, true, -0.02f);
        mNumberTuneOverlay.addView(mNumberDigitsLabel);

        mNumberPreviewNameLabel = new TextView(this);
        mNumberPreviewNameLabel.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(mNumberPreviewNameLabel, 13f, 500, false, 0f);
        mNumberTuneOverlay.addView(mNumberPreviewNameLabel);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END
        );
        lp.topMargin = TvUiKit.dp(this, 24);
        lp.rightMargin = TvUiKit.dp(this, 28);
        root.addView(mNumberTuneOverlay, lp);
    }

    private void buildChannelSelectorDrawer(FrameLayout root) {
        mChannelSelectorOverlay = new LinearLayout(this);
        mChannelSelectorOverlay.setOrientation(LinearLayout.HORIZONTAL);
        mChannelSelectorOverlay.setBackground(TvUiKit.glassPanel(this, mChannelSelectorOverlay, 24f, true, true));
        mChannelSelectorOverlay.setVisibility(View.GONE);
        mChannelSelectorOverlay.setClickable(true);
        mChannelSelectorOverlay.setFocusable(false);
        mChannelSelectorOverlay.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        mChannelSelectorOverlay.setClipChildren(false);
        mChannelSelectorOverlay.setClipToPadding(false);

        // Left Column: Channel Categories / Groups (112dp)
        LinearLayout groupCol = new LinearLayout(this);
        groupCol.setOrientation(LinearLayout.VERTICAL);
        groupCol.setBackgroundColor(Color.TRANSPARENT);
        groupCol.setClipChildren(true);
        groupCol.setClipToPadding(true);
        int groupColPadH = TvUiKit.dp(this, 5);
        groupCol.setPadding(groupColPadH, TvUiKit.dp(this, 18), groupColPadH, TvUiKit.dp(this, 14));

        TextView groupHeader = new TextView(this);
        groupHeader.setText("频道分类");
        groupHeader.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        AuraFonts.apply(groupHeader, 12.5f, 600, false, 0.01f);
        groupHeader.setPadding(TvUiKit.dp(this, 10), 0, 0, TvUiKit.dp(this, 6));
        groupCol.addView(groupHeader);

        mGroupListView = new RecyclerView(this);
        mGroupListView.setClipChildren(true);
        mGroupListView.setClipToPadding(false);
        mGroupListView.setItemAnimator(null);
        int groupListPad = TvUiKit.dp(this, 5);
        mGroupListView.setPadding(groupListPad, groupListPad, groupListPad, groupListPad);
        mGroupListView.setLayoutManager(new LinearLayoutManager(this));
        mGroupAdapter = new GroupAdapter();
        mGroupListView.setAdapter(mGroupAdapter);
        groupCol.addView(mGroupListView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mChannelSelectorOverlay.addView(groupCol, new LinearLayout.LayoutParams(
                TvUiKit.dp(this, 112), ViewGroup.LayoutParams.MATCH_PARENT));

        // Subtle Hairline Vertical Divider
        View vDiv = new View(this);
        vDiv.setBackgroundColor(AuraPalette.HAIRLINE);
        LinearLayout.LayoutParams vDivLp = new LinearLayout.LayoutParams(
                TvUiKit.dp(this, 1), ViewGroup.LayoutParams.MATCH_PARENT);
        vDivLp.topMargin = TvUiKit.dp(this, 18);
        vDivLp.bottomMargin = TvUiKit.dp(this, 18);
        mChannelSelectorOverlay.addView(vDiv, vDivLp);

        // Right Column: Channels in Selected Group (212dp, ~1/3 narrower than 308dp)
        LinearLayout channelCol = new LinearLayout(this);
        channelCol.setOrientation(LinearLayout.VERTICAL);
        channelCol.setClipChildren(true);
        channelCol.setClipToPadding(true);
        int chColPadH = TvUiKit.dp(this, 6);
        channelCol.setPadding(chColPadH, TvUiKit.dp(this, 18), chColPadH, TvUiKit.dp(this, 14));

        LinearLayout chHeaderRow = new LinearLayout(this);
        chHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        chHeaderRow.setGravity(Gravity.CENTER_VERTICAL);
        chHeaderRow.setPadding(TvUiKit.dp(this, 10), 0, TvUiKit.dp(this, 10), TvUiKit.dp(this, 6));

        mSelectorGroupTitleLabel = new TextView(this);
        mSelectorGroupTitleLabel.setText("全部频道");
        mSelectorGroupTitleLabel.setTextColor(Color.WHITE);
        AuraFonts.apply(mSelectorGroupTitleLabel, 16f, 600, true, -0.01f);
        chHeaderRow.addView(mSelectorGroupTitleLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mSelectorCountLabel = new TextView(this);
        mSelectorCountLabel.setText("0 台");
        mSelectorCountLabel.setTextColor(TvUiKit.COLOR_LIVE_CYAN);
        AuraFonts.apply(mSelectorCountLabel, 12f, 600, false, 0f);
        chHeaderRow.addView(mSelectorCountLabel);

        channelCol.addView(chHeaderRow);

        mChannelListView = new RecyclerView(this);
        mChannelListView.setClipChildren(true);
        mChannelListView.setClipToPadding(false);
        mChannelListView.setItemAnimator(null);
        int chListPadH = TvUiKit.dp(this, 6);
        int chListPadV = TvUiKit.dp(this, 6);
        mChannelListView.setPadding(chListPadH, chListPadV, chListPadH, chListPadV);
        mChannelListView.setLayoutManager(new LinearLayoutManager(this));
        mChannelAdapter = new ChannelAdapter();
        mChannelListView.setAdapter(mChannelAdapter);
        channelCol.addView(mChannelListView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mChannelSelectorOverlay.addView(channelCol, new LinearLayout.LayoutParams(
                TvUiKit.dp(this, 212), ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout.LayoutParams drawerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.START
        );
        drawerLp.leftMargin = TvUiKit.dp(this, 18);
        drawerLp.topMargin = TvUiKit.dp(this, 18);
        drawerLp.bottomMargin = TvUiKit.dp(this, 18);
        root.addView(mChannelSelectorOverlay, drawerLp);
    }

    private void buildSettingsDrawer(FrameLayout root) {
        mSettingsDrawerOverlay = new LinearLayout(this);
        mSettingsDrawerOverlay.setOrientation(LinearLayout.VERTICAL);
        mSettingsDrawerOverlay.setBackground(TvUiKit.glassPanel(this, mSettingsDrawerOverlay, 24f, true, true));
        mSettingsDrawerOverlay.setVisibility(View.GONE);
        mSettingsDrawerOverlay.setClickable(true);
        mSettingsDrawerOverlay.setFocusable(false);
        mSettingsDrawerOverlay.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        mSettingsDrawerOverlay.setClipChildren(false);
        mSettingsDrawerOverlay.setClipToPadding(false);

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        int hPad = TvUiKit.dp(this, 18);
        header.setPadding(hPad, TvUiKit.dp(this, 18), hPad, TvUiKit.dp(this, 12));

        TextView title = new TextView(this);
        title.setText("直播设置");
        title.setTextColor(Color.WHITE);
        AuraFonts.apply(title, 19f, 600, true, -0.01f);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = TvUiKit.makeActionButton(this, "关闭", false);
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        closeBtn.setPadding(TvUiKit.dp(this, 13), TvUiKit.dp(this, 5), TvUiKit.dp(this, 13), TvUiKit.dp(this, 5));
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideSettingsDrawer();
            }
        });
        header.addView(closeBtn);
        mSettingsDrawerOverlay.addView(header);

        // Segmented 3 Tabs: 画面与解码 / 音频与音轨 / 换台与工具
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setClipChildren(false);
        tabBar.setClipToPadding(false);
        int tbPad = TvUiKit.dp(this, 4);
        tabBar.setPadding(tbPad, tbPad, tbPad, tbPad);
        tabBar.setBackground(TvUiKit.smoothRect(AuraPalette.FILL, TvUiKit.dp(this, 13), 0, 0f));
        String[] tabNames = new String[]{"画面与解码", "音频与音轨", "换台与工具"};
        for (int i = 0; i < 3; i++) {
            final int tabIdx = i;
            TextView tabBtn = TvUiKit.makeActionButton(this, tabNames[i], i == 0);
            tabBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tabBtn.setPadding(0, TvUiKit.dp(this, 7), 0, TvUiKit.dp(this, 7));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = TvUiKit.dp(this, 4);
            tabBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (mActiveSettingsTab != tabIdx) {
                        switchSettingsTab(tabIdx);
                    }
                }
            });
            mSettingsTabBtns[i] = tabBtn;
            tabBar.addView(tabBtn, lp);
        }
        LinearLayout.LayoutParams tabBarLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabBarLp.leftMargin = TvUiKit.dp(this, 14);
        tabBarLp.rightMargin = TvUiKit.dp(this, 14);
        tabBarLp.bottomMargin = TvUiKit.dp(this, 12);
        mSettingsDrawerOverlay.addView(tabBar, tabBarLp);

        View div = new View(this);
        div.setBackgroundColor(AuraPalette.DIVIDER);
        mSettingsDrawerOverlay.addView(div, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(this, 1)));

        mSettingsScroll = new ScrollView(this);
        mSettingsScroll.setClipChildren(true);
        mSettingsScroll.setClipToPadding(false);
        mSettingsContentContainer = new LinearLayout(this);
        mSettingsContentContainer.setOrientation(LinearLayout.VERTICAL);
        int cPad = TvUiKit.dp(this, 14);
        mSettingsContentContainer.setPadding(cPad, cPad, cPad, cPad);
        mSettingsScroll.addView(mSettingsContentContainer);
        mSettingsDrawerOverlay.addView(mSettingsScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams settingsLp = new FrameLayout.LayoutParams(
                TvUiKit.dp(this, 396),
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END
        );
        settingsLp.rightMargin = TvUiKit.dp(this, 18);
        settingsLp.topMargin = TvUiKit.dp(this, 18);
        settingsLp.bottomMargin = TvUiKit.dp(this, 18);
        root.addView(mSettingsDrawerOverlay, settingsLp);
    }

    // ==================== Channel Grouping & Initialization ====================

    private void initChannelsAndStart() {
        mAllChannels.clear();
        int startIdx = -1;

        if (sPendingLivePlaylist != null && !sPendingLivePlaylist.isEmpty()) {
            mAllChannels.addAll(sPendingLivePlaylist);
            startIdx = sPendingStartIndex;
            sPendingLivePlaylist = null;
        } else {
            Intent intent = getIntent();
            String url = intent != null ? intent.getStringExtra("videoPath") : null;
            String title = intent != null ? intent.getStringExtra("videoTitle") : null;
            String group = intent != null ? intent.getStringExtra("videoGroup") : null;
            if (!TextUtils.isEmpty(url)) {
                mAllChannels.add(new PlaylistItemMeta(
                        url,
                        !TextUtils.isEmpty(title) ? title : url,
                        "",
                        !TextUtils.isEmpty(group) ? group : "直播频道",
                        true
                ));
            }
        }

        if (mAllChannels.isEmpty()) {
            Toast.makeText(this, "暂无直播频道列表", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        rebuildChannelGroups();

        // Restore last watched channel if startIdx was not explicitly specified (>0)
        if (startIdx < 0 || startIdx >= mAllChannels.size()) {
            startIdx = 0;
            String lastUrl = mPrefs.getString(KEY_LAST_LIVE_CHANNEL_URL, "");
            if (!TextUtils.isEmpty(lastUrl)) {
                for (int i = 0; i < mAllChannels.size(); i++) {
                    if (lastUrl.equals(mAllChannels.get(i).url)) {
                        startIdx = i;
                        break;
                    }
                }
            }
        }

        playChannelAt(startIdx);
    }

    private void rebuildChannelGroups() {
        mGroupNames.clear();
        mGroupToChannelIndices.clear();

        String allGroup = "全部频道";
        mGroupNames.add(allGroup);
        List<Integer> allIndices = new ArrayList<>();
        for (int i = 0; i < mAllChannels.size(); i++) {
            allIndices.add(i);
            PlaylistItemMeta item = mAllChannels.get(i);
            String grp = !TextUtils.isEmpty(item.group) ? item.group.trim() : "默认分组";
            List<Integer> grpList = mGroupToChannelIndices.get(grp);
            if (grpList == null) {
                grpList = new ArrayList<>();
                mGroupToChannelIndices.put(grp, grpList);
                mGroupNames.add(grp);
            }
            grpList.add(i);
        }
        mGroupToChannelIndices.put(allGroup, allIndices);

        mActiveGroupIndex = 0;
        mGroupAdapter.notifyDataSetChanged();
        updateChannelSelectorGroup(0);
    }

    private void updateChannelSelectorGroup(int groupIndex) {
        if (groupIndex < 0 || groupIndex >= mGroupNames.size()) return;
        int prevGroup = mActiveGroupIndex;
        mActiveGroupIndex = groupIndex;
        String grpName = mGroupNames.get(groupIndex);
        List<Integer> indices = mGroupToChannelIndices.get(grpName);
        int count = indices != null ? indices.size() : 0;
        mSelectorGroupTitleLabel.setText(grpName);
        mSelectorCountLabel.setText(count + " 台");

        // Update active highlight on group items in-place so the focused ViewHolder is never detached.
        refreshGroupItemActiveState(prevGroup);
        refreshGroupItemActiveState(groupIndex);

        mChannelAdapter.notifyDataSetChanged();
        if (mChannelListView != null && !mChannelListView.hasFocus()) {
            int targetPos = getTargetChannelPositionInActiveGroup();
            mChannelListView.scrollToPosition(targetPos);
        }
    }

    private void refreshGroupItemActiveState(int groupIndex) {
        if (mGroupListView == null || groupIndex < 0 || groupIndex >= mGroupNames.size()) return;
        RecyclerView.ViewHolder vh = mGroupListView.findViewHolderForAdapterPosition(groupIndex);
        if (vh instanceof GroupAdapter.GroupVH) {
            ((GroupAdapter.GroupVH) vh).setActive(groupIndex == mActiveGroupIndex);
        } else if (mGroupAdapter != null && !mGroupListView.isComputingLayout()) {
            mGroupAdapter.notifyItemChanged(groupIndex);
        }
    }

    private int getTargetChannelPositionInActiveGroup() {
        if (mActiveGroupIndex >= 0 && mActiveGroupIndex < mGroupNames.size()) {
            List<Integer> indices = mGroupToChannelIndices.get(mGroupNames.get(mActiveGroupIndex));
            if (indices != null) {
                int posInGroup = indices.indexOf(mCurrentChannelIndex);
                if (posInGroup >= 0) {
                    return posInGroup;
                }
            }
        }
        return 0;
    }

    private void focusChannelListTarget() {
        if (mChannelListView == null || mChannelAdapter == null || mChannelAdapter.getItemCount() == 0) {
            return;
        }
        final int targetPos = Math.min(getTargetChannelPositionInActiveGroup(), mChannelAdapter.getItemCount() - 1);
        RecyclerView.ViewHolder vh = mChannelListView.findViewHolderForAdapterPosition(targetPos);
        if (vh != null && vh.itemView != null) {
            vh.itemView.requestFocus();
        } else {
            mChannelListView.scrollToPosition(targetPos);
            mChannelListView.post(new Runnable() {
                @Override
                public void run() {
                    RecyclerView.ViewHolder targetVh = mChannelListView.findViewHolderForAdapterPosition(targetPos);
                    if (targetVh != null && targetVh.itemView != null) {
                        targetVh.itemView.requestFocus();
                    } else if (mChannelListView.getChildCount() > 0) {
                        mChannelListView.getChildAt(0).requestFocus();
                    }
                }
            });
        }
    }

    private void focusActiveGroupItem() {
        if (mGroupListView == null || mGroupAdapter == null || mGroupAdapter.getItemCount() == 0) {
            return;
        }
        final int targetPos = Math.max(0, Math.min(mActiveGroupIndex, mGroupNames.size() - 1));
        RecyclerView.ViewHolder gVh = mGroupListView.findViewHolderForAdapterPosition(targetPos);
        if (gVh != null && gVh.itemView != null) {
            gVh.itemView.requestFocus();
        } else {
            mGroupListView.scrollToPosition(targetPos);
            mGroupListView.post(new Runnable() {
                @Override
                public void run() {
                    RecyclerView.ViewHolder targetVh = mGroupListView.findViewHolderForAdapterPosition(targetPos);
                    if (targetVh != null && targetVh.itemView != null) {
                        targetVh.itemView.requestFocus();
                    } else if (mGroupListView.getChildCount() > 0) {
                        mGroupListView.getChildAt(0).requestFocus();
                    }
                }
            });
        }
    }

    // ==================== Channel Playback & Switching ====================

    private void playChannelAt(int index) {
        if (mAllChannels.isEmpty()) return;
        final int targetIdx = ((index % mAllChannels.size()) + mAllChannels.size()) % mAllChannels.size();
        Log.i("AuraLive", "playChannelAt " + targetIdx, new Throwable());
        mCurrentChannelIndex = targetIdx;
        final PlaylistItemMeta channel = mAllChannels.get(targetIdx);

        mPrefs.edit().putString(KEY_LAST_LIVE_CHANNEL_URL, channel.url).apply();
        mGroupAdapter.notifyDataSetChanged();
        mChannelAdapter.notifyDataSetChanged();
        mBufferingSpinner.setVisibility(View.VISIBLE);

        TVBoxSourceManager.getInstance(this).resolvePlayableUrl(channel.url, new TVBoxSourceManager.ResolveUrlCallback() {
            @Override
            public void onResolved(String playableUrl) {
                if (mCurrentChannelIndex != targetIdx) return;
                channel.url = playableUrl;
                mPlayingUrl = playableUrl;
                prepareLiveFSPlayer(playableUrl);
            }
        });
    }

    private void switchChannelRelative(int step) {
        if (mAllChannels.isEmpty()) return;
        int nextIdx = (mCurrentChannelIndex + step + mAllChannels.size()) % mAllChannels.size();
        playChannelAt(nextIdx);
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

    private void prepareLiveFSPlayer(final String urlStr) {
        mAutoPausedOnStop = false;
        final int sessionSeq = ++mPlaySessionSeq;
        if (TextUtils.isEmpty(urlStr)) {
            mPendingPlayUrl = null;
            releasePlayer();
            mBufferingSpinner.setVisibility(View.GONE);
            return;
        }
        if (mSurfaceHolder == null || mSurfaceHolder.getSurface() == null || !mSurfaceHolder.getSurface().isValid()) {
            mPendingPlayUrl = urlStr;
            releasePlayer();
            return;
        }
        mPendingPlayUrl = null;

        releasePlayer();
        // Serialize behind any previously queued stop/release so single-instance
        // hardware decoders (e.g. Amlogic) are freed before the next prepareAsync.
        mReleaseExecutor.execute(new Runnable() {
            @Override
            public void run() {
                mHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || mPlaySessionSeq != sessionSeq) return;
                        startLiveFSPlayerInternal(urlStr);
                    }
                });
            }
        });
    }

    private void startLiveFSPlayerInternal(final String urlStr) {
        if (mSurfaceHolder == null || mSurfaceHolder.getSurface() == null || !mSurfaceHolder.getSurface().isValid()) {
            mPendingPlayUrl = urlStr;
            return;
        }
        if (mSurfaceRendererBackend != null && !mSurfaceRendererBackend.equals(mRendererBackend)) {
            recreateSurfaceView();
            mPendingPlayUrl = urlStr;
            return;
        }

        mPlayer = new FSPlayer();
        mSurfaceRendererBackend = mRendererBackend;
        FSPlayer.native_setLogLevel(mLogLevel);
        mPlayer.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "video-renderer", mRendererBackend);

        // Low-latency live stream options (matching macOS Aura live branch)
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
        applyRotationAndFlip();

        mPlayer.setOnPreparedListener(new IMediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(IMediaPlayer mp) {
                mIsPrepared = true;
                mBufferingSpinner.setVisibility(View.GONE);
                applyPreparedPlayerSettings();
                if (mIsActivityStarted) {
                    mp.start();
                } else {
                    mAutoPausedOnStop = true;
                    mp.pause();
                }
                if (isSettingsVisible()) {
                    buildActiveSettingsTabContent();
                }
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

        mPlayer.setOnInfoListener(new IMediaPlayer.OnInfoListener() {
            @Override
            public boolean onInfo(IMediaPlayer mp, int what, int extra) {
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
                mBufferingSpinner.setVisibility(View.GONE);
                showCenterToast("信号连接失败 (" + what + ")，请按上下键换台或重试");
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
            showCenterToast("无法打开频道流：" + msg);
        }
    }

    private void applyPreparedPlayerSettings() {
        if (mPlayer == null) return;
        mPlayer.setScalingMode(mScalingMode);
        applyRotationAndFlip();
        mPlayer.setDeinterlace(mDeinterlace ? 1 : 0);
        mPlayer.setAllowHDRDirectDisplay(mAllowHdrDirect);
        mPlayer.setColorPreference(mBrightness, mSaturation, mContrast);
        mPlayer.setAudioChannel(mAudioChannel);
        if (mIsPrepared) {
            mPlayer.setAudioExtraDelay(mAudioDelay);
        }
        float vol = clamp(mVolumePercent / 100f, 0f, 1f);
        mPlayer.setVolume(vol, vol);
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

    private void applyVideoViewportLayout() {
        if (mSurfaceView == null || mVideoViewport == null) return;
        int parentW = mVideoViewport.getWidth();
        int parentH = mVideoViewport.getHeight();
        if (parentW <= 0 || parentH <= 0) return;

        TvRetroFrameHelper.applySurfaceLayout(
                mSurfaceView,
                mRetroTvFrameView,
                parentW,
                parentH,
                mAspectRatioMode,
                isRetroTvActive()
        );
    }

    // ==================== Number Key Direct Channel Tuning ====================

    private void onDigitKeyPressed(int digit) {
        if (mNumberInputBuffer.length() >= 4) {
            mNumberInputBuffer.setLength(0);
        }
        mNumberInputBuffer.append(digit);
        String numStr = mNumberInputBuffer.toString();
        mNumberDigitsLabel.setText(numStr);

        try {
            int chNum = Integer.parseInt(numStr);
            if (chNum >= 1 && chNum <= mAllChannels.size()) {
                PlaylistItemMeta target = mAllChannels.get(chNum - 1);
                mNumberPreviewNameLabel.setText(target.title);
                mNumberPreviewNameLabel.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
            } else {
                mNumberPreviewNameLabel.setText("无此频道 (共 " + mAllChannels.size() + " 台)");
                mNumberPreviewNameLabel.setTextColor(TvUiKit.COLOR_WARNING);
            }
        } catch (NumberFormatException ignored) {
        }

        mNumberTuneOverlay.setVisibility(View.VISIBLE);
        mHandler.removeCallbacks(mCommitNumberTuneRunnable);
        mHandler.postDelayed(mCommitNumberTuneRunnable, NUMBER_TUNE_COMMIT_MS);
    }

    private void commitNumberChannelTune() {
        mHandler.removeCallbacks(mCommitNumberTuneRunnable);
        mNumberTuneOverlay.setVisibility(View.GONE);
        if (mNumberInputBuffer.length() == 0) return;
        String numStr = mNumberInputBuffer.toString();
        mNumberInputBuffer.setLength(0);
        try {
            int chNum = Integer.parseInt(numStr);
            if (chNum >= 1 && chNum <= mAllChannels.size()) {
                playChannelAt(chNum - 1);
            } else {
                showCenterToast("频道号 " + chNum + " 不存在 (1 - " + mAllChannels.size() + ")");
            }
        } catch (NumberFormatException ignored) {
        }
    }

    // ==================== Channel Selector Drawer Visibility & Navigation ====================

    private boolean isChannelSelectorVisible() {
        return mChannelSelectorOverlay != null && mChannelSelectorOverlay.getVisibility() == View.VISIBLE;
    }

    private void showChannelSelector() {
        hideSettingsDrawer();
        // Suppress incidental focus-to-first-child callbacks on the left group list while opening.
        mSuppressGroupFocusSwitch = true;

        // Sync active group to current channel's group if possible
        if (mCurrentChannelIndex >= 0 && mCurrentChannelIndex < mAllChannels.size()) {
            String rawGroup = mAllChannels.get(mCurrentChannelIndex).group;
            String curGroup = !TextUtils.isEmpty(rawGroup) ? rawGroup.trim() : "默认分组";
            int grpIdx = mGroupNames.indexOf(curGroup);
            if (grpIdx < 0) grpIdx = 0;
            updateChannelSelectorGroup(grpIdx);
        }

        mChannelSelectorOverlay.animate().cancel();
        mChannelSelectorOverlay.setTranslationX(0f);
        mChannelSelectorOverlay.setAlpha(0f);
        mChannelSelectorOverlay.setVisibility(View.VISIBLE);
        if (mSurfaceView != null && mChannelSelectorOverlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) mChannelSelectorOverlay.getParent()).requestTransparentRegion(mSurfaceView);
        }
        mChannelSelectorOverlay.animate()
                .alpha(1f)
                .setDuration(180)
                .setInterpolator(AuraPalette.easeOut())
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (mSurfaceView != null && mChannelSelectorOverlay.getParent() instanceof ViewGroup) {
                            ((ViewGroup) mChannelSelectorOverlay.getParent()).requestTransparentRegion(mSurfaceView);
                        }
                        mChannelSelectorOverlay.invalidate();
                    }
                })
                .start();
        TvSounds.playMove(this);
        scheduleChannelSelectorAutoHide();

        // Ensure the active group is scrolled into view on the left column
        if (mGroupListView != null && mActiveGroupIndex >= 0 && mActiveGroupIndex < mGroupNames.size()) {
            mGroupListView.scrollToPosition(mActiveGroupIndex);
        }

        // Scroll to and focus the currently playing channel in the right list
        final int targetPos = getTargetChannelPositionInActiveGroup();
        mChannelListView.scrollToPosition(targetPos);
        mChannelListView.post(new Runnable() {
            @Override
            public void run() {
                focusChannelListTarget();
                mSuppressGroupFocusSwitch = false;
            }
        });
    }

    private void hideChannelSelector() {
        mHandler.removeCallbacks(mAutoHideChannelSelectorRunnable);
        if (mChannelSelectorOverlay != null) {
            mChannelSelectorOverlay.animate().cancel();
            mChannelSelectorOverlay.setVisibility(View.GONE);
            mChannelSelectorOverlay.setAlpha(1f);
            mChannelSelectorOverlay.setTranslationX(0f);
        }
    }

    private void scheduleChannelSelectorAutoHide() {
        mHandler.removeCallbacks(mAutoHideChannelSelectorRunnable);
        mHandler.postDelayed(mAutoHideChannelSelectorRunnable, DRAWER_AUTO_HIDE_MS);
    }

    // ==================== Settings Drawer Visibility & Tabs ====================

    private boolean isSettingsVisible() {
        return mSettingsDrawerOverlay != null && mSettingsDrawerOverlay.getVisibility() == View.VISIBLE;
    }

    private void showSettingsDrawer() {
        hideChannelSelector();
        mSuppressSettingsTabFocusSwitch = true;
        mSettingsDrawerOverlay.animate().cancel();
        mSettingsDrawerOverlay.setTranslationX(0f);
        mSettingsDrawerOverlay.setAlpha(0f);
        mSettingsDrawerOverlay.setVisibility(View.VISIBLE);
        if (mSurfaceView != null && mSettingsDrawerOverlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) mSettingsDrawerOverlay.getParent()).requestTransparentRegion(mSurfaceView);
        }
        mSettingsDrawerOverlay.animate()
                .alpha(1f)
                .setDuration(180)
                .setInterpolator(AuraPalette.easeOut())
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (mSurfaceView != null && mSettingsDrawerOverlay.getParent() instanceof ViewGroup) {
                            ((ViewGroup) mSettingsDrawerOverlay.getParent()).requestTransparentRegion(mSurfaceView);
                        }
                        mSettingsDrawerOverlay.invalidate();
                    }
                })
                .start();
        TvSounds.playMove(this);
        switchSettingsTab(mActiveSettingsTab);
        mSettingsTabBtns[mActiveSettingsTab].requestFocus();
        mSuppressSettingsTabFocusSwitch = false;
    }

    private void hideSettingsDrawer() {
        if (mSettingsDrawerOverlay != null) {
            mSettingsDrawerOverlay.animate().cancel();
            mSettingsDrawerOverlay.setVisibility(View.GONE);
            mSettingsDrawerOverlay.setAlpha(1f);
            mSettingsDrawerOverlay.setTranslationX(0f);
        }
    }

    private void switchSettingsTab(int tabIdx) {
        boolean tabChanged = (mActiveSettingsTab != tabIdx);
        mActiveSettingsTab = tabIdx;
        String[] tabNames = new String[]{"画面与解码", "音频与音轨", "换台与工具"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            boolean active = (i == mActiveSettingsTab);
            TextView btn = mSettingsTabBtns[i];
            btn.setText(tabNames[i]);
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
                                TvSounds.playMove(AuraTvLivePlayerActivity.this);
                                switchSettingsTab(idx);
                            }
                        }
                    }
            );
        }
        if (tabChanged && mSettingsScroll != null) {
            mSettingsScroll.scrollTo(0, 0);
        }
        buildActiveSettingsTabContent();
    }

    private void buildActiveSettingsTabContent() {
        final String focusKey = captureSettingsFocusKey(mSettingsContentContainer);
        final int scrollY = mSettingsScroll.getScrollY();
        rebuildSettingsViews();
        restoreSettingsFocus(mSettingsContentContainer, mSettingsScroll, focusKey, scrollY);
    }

    private void rebuildSettingsViews() {
        mSettingsContentContainer.removeAllViews();
        if (mActiveSettingsTab == 0) {
            populateVideoAndDecoderTab();
        } else if (mActiveSettingsTab == 1) {
            populateAudioSettingsTab();
        } else {
            populateToolsAndHabitsTab();
        }
    }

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

    private void populateVideoAndDecoderTab() {
        // 1. 画面比例与缩放
        LinearLayout picCard = createSettingsCard("画面与比例", null, null);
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
                        buildActiveSettingsTabContent();
                    }
                }
        );
        addOptionButtonsRow(
                picCard,
                "画面铺满模式",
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
                        buildActiveSettingsTabContent();
                    }
                }
        );
        if (mIs4kDisplay) {
            addToggleRow(picCard, "复古电视模式（4K 专属）", mRetroTvMode, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mRetroTvMode = !mRetroTvMode;
                    mPrefs.edit().putBoolean(TvRetroFrameHelper.PREF_KEY_RETRO_TV_MODE, mRetroTvMode).apply();
                    applyVideoViewportLayout();
                    showCenterToast(mRetroTvMode ? "复古电视模式：开启" : "复古电视模式：关闭");
                    buildActiveSettingsTabContent();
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
                        buildActiveSettingsTabContent();
                    }
                }
        );
        addToggleRow(picCard, "水平镜像翻转", mFlipHorizontal, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mFlipHorizontal = !mFlipHorizontal;
                applyRotationAndFlip();
                buildActiveSettingsTabContent();
            }
        });
        addToggleRow(picCard, "垂直翻转", mFlipVertical, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mFlipVertical = !mFlipVertical;
                applyRotationAndFlip();
                buildActiveSettingsTabContent();
            }
        });
        addToggleRow(picCard, "隔行扫描反交错 (Deinterlace)", mDeinterlace, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mDeinterlace = !mDeinterlace;
                mPrefs.edit().putBoolean("deinterlace", mDeinterlace).apply();
                if (mPlayer != null) {
                    mPlayer.setDeinterlace(mDeinterlace ? 1 : 0);
                }
                buildActiveSettingsTabContent();
            }
        });
        mSettingsContentContainer.addView(picCard);

        // 2. 解码与渲染引擎
        LinearLayout decCard = createSettingsCard("解码与渲染", null, null);
        addToggleRow(decCard, "MediaCodec 硬件解码", mUseMediaCodec, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mUseMediaCodec = !mUseMediaCodec;
                mPrefs.edit().putBoolean("enable_hw_decode", mUseMediaCodec).apply();
                showCenterToast((mUseMediaCodec ? "已切换硬解" : "已切换软解") + "，正在重载当前频道…");
                buildActiveSettingsTabContent();
                playChannelAt(mCurrentChannelIndex);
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
                        showCenterToast("已切换渲染引擎：" + mRendererBackend);
                        buildActiveSettingsTabContent();
                        playChannelAt(mCurrentChannelIndex);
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
                buildActiveSettingsTabContent();
            }
        });
        mSettingsContentContainer.addView(decCard);

        // 3. 色彩微调
        LinearLayout colorCard = createSettingsCard("画面色彩", "重置", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mBrightness = 1.0f;
                mContrast = 1.0f;
                mSaturation = 1.0f;
                saveAndApplyColors();
            }
        });
        addStepperRow(colorCard, "亮度", String.format(Locale.US, "%.2f", mBrightness),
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
        addStepperRow(colorCard, "对比度", String.format(Locale.US, "%.2f", mContrast),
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
        addStepperRow(colorCard, "饱和度", String.format(Locale.US, "%.2f", mSaturation),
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
        mSettingsContentContainer.addView(colorCard);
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
        buildActiveSettingsTabContent();
    }

    private void populateAudioSettingsTab() {
        // 1. 音轨切换
        LinearLayout trackCard = createSettingsCard("直播多音轨选择", null, null);
        addTrackSelectorRows(trackCard, ITrackInfo.MEDIA_TRACK_TYPE_AUDIO, "音轨");
        mSettingsContentContainer.addView(trackCard);

        // 2. 声道与独立音量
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
                        buildActiveSettingsTabContent();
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
                        buildActiveSettingsTabContent();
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
                        buildActiveSettingsTabContent();
                    }
                });
        addStepperRow(chCard, "音画同步延迟", String.format(Locale.US, "%+.2f s", mAudioDelay),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mAudioDelay = clamp(mAudioDelay - 0.10f, -5.0f, 5.0f);
                        if (mPlayer != null && mIsPrepared) {
                            mPlayer.setAudioExtraDelay(mAudioDelay);
                        }
                        buildActiveSettingsTabContent();
                    }
                },
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mAudioDelay = clamp(mAudioDelay + 0.10f, -5.0f, 5.0f);
                        if (mPlayer != null && mIsPrepared) {
                            mPlayer.setAudioExtraDelay(mAudioDelay);
                        }
                        buildActiveSettingsTabContent();
                    }
                });
        mSettingsContentContainer.addView(chCard);

        // 3. 视轨选择
        LinearLayout vTrackCard = createSettingsCard("视频流轨道", null, null);
        addTrackSelectorRows(vTrackCard, ITrackInfo.MEDIA_TRACK_TYPE_VIDEO, "视轨");
        mSettingsContentContainer.addView(vTrackCard);
    }

    private void populateToolsAndHabitsTab() {
        // 1. IPTV 换台习惯与实时调试
        LinearLayout habitCard = createSettingsCard("换台操作与实时状态", null, null);
        addOptionButtonsRow(
                habitCard,
                "上下方向键换台方向",
                new String[]{"上键=上一台", "上键=下一台"},
                mInvertUpDownChannel ? 1 : 0,
                new OnOptionSelected() {
                    @Override
                    public void onSelect(int index) {
                        mInvertUpDownChannel = (index == 1);
                        mPrefs.edit().putBoolean("iptv_invert_up_down", mInvertUpDownChannel).apply();
                        buildActiveSettingsTabContent();
                    }
                }
        );
        addToggleRow(habitCard, "实时码率与帧率统计 HUD", mShowHud, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mShowHud = !mShowHud;
                mPrefs.edit().putBoolean("show_hud", mShowHud).apply();
                if (mPlayer != null) {
                    mPlayer.setShouldShowHudView(mShowHud);
                }
                if (mHudView != null) {
                    mHudView.setVisibility(mShowHud ? View.VISIBLE : View.GONE);
                }
                buildActiveSettingsTabContent();
            }
        });
        addActionRow(habitCard, "当前频道信号刷新", "重新连接", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCenterToast("正在重新连接当前频道…");
                playChannelAt(mCurrentChannelIndex);
            }
        });
        mSettingsContentContainer.addView(habitCard);

        // 2. 直播录制与截图
        LinearLayout recCard = createSettingsCard("直播录制与截图", null, null);
        addActionRow(recCard, "直播录制 (" + mRecordFormat.toUpperCase(Locale.US) + ")",
                mIsRecording ? "⏹ 停止录制" : "● 开始录制",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        toggleRecording();
                        buildActiveSettingsTabContent();
                    }
                });
        addOptionButtonsRow(
                recCard,
                "录制模式",
                new String[]{"快速流拷贝", "精确重编码"},
                mRecordMethod,
                new OnOptionSelected() {
                    @Override
                    public void onSelect(int index) {
                        mRecordMethod = index;
                        mPrefs.edit().putInt("record_method", index).apply();
                        buildActiveSettingsTabContent();
                    }
                }
        );
        addActionRow(recCard, "直播画面截图", "立即截图", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                captureSnapshot();
            }
        });
        mSettingsContentContainer.addView(recCard);
    }

    // ==================== Settings UI Card Helpers ====================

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
            if (i > 0) lp.leftMargin = TvUiKit.dp(this, 5);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (callback != null) callback.onSelect(idx);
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
        if (mPlayer == null || !mIsPrepared) {
            TextView empty = new TextView(this);
            empty.setText("直播流准备就绪后可切换轨道");
            empty.setTextColor(TvUiKit.COLOR_TEXT_MUTED);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            body.addView(empty);
            return;
        }

        FSTrackInfo[] tracks = mPlayer.getTrackInfo();
        final int selectedStream = mPlayer.getSelectedTrack(trackType);
        int foundCount = 0;

        if (tracks != null) {
            for (int i = 0; i < tracks.length; i++) {
                FSTrackInfo info = tracks[i];
                if (info == null || info.getTrackType() != trackType) continue;
                foundCount++;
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
                            buildActiveSettingsTabContent();
                        }
                    }
                });
                body.addView(trackBtn, lp);
            }
        }

        if (foundCount == 0) {
            TextView empty = new TextView(this);
            empty.setText("当前频道仅含默认" + typeLabel);
            empty.setTextColor(TvUiKit.COLOR_TEXT_MUTED);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            body.addView(empty);
        }
    }

    // ==================== Snapshot & Recording ====================

    private void captureSnapshot() {
        if (mPlayer == null) return;
        final int snapType = mSnapshotType;
        final boolean asJpg = "jpg".equalsIgnoreCase(mSnapshotFormat);
        showCenterToast("正在截取直播画面…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = mPlayer.getSnapshot(snapType);
                if (bmp == null) {
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showCenterToast("截图失败（当前硬解零拷贝帧不可读）");
                        }
                    });
                    return;
                }
                try {
                    File dir = new File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "AuraSnapshots");
                    if (!dir.exists()) dir.mkdirs();
                    String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                    final File outFile = new File(dir, "Live_" + ts + (asJpg ? ".jpg" : ".png"));
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        bmp.compress(asJpg ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG, 95, fos);
                    }
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showCenterToast("截图已保存：" + outFile.getName());
                        }
                    });
                } catch (final Exception e) {
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showCenterToast("保存截图失败：" + e.getMessage());
                        }
                    });
                }
            }
        }, "Aura-LiveSnapshot").start();
    }

    private void toggleRecording() {
        if (mPlayer == null) return;
        if (!mIsRecording) {
            File dir = new File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "AuraRecords");
            if (!dir.exists()) dir.mkdirs();
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File outFile = new File(dir, "LiveRecord_" + ts + "." + mRecordFormat);
            int rc = (mRecordMethod == 0)
                    ? mPlayer.startFastRecord(outFile.getAbsolutePath())
                    : mPlayer.startExactRecord(outFile.getAbsolutePath());
            if (rc >= 0) {
                mIsRecording = true;
                showCenterToast("● 开始录制直播：" + outFile.getName());
            } else {
                showCenterToast("启动录制失败 (" + rc + ")");
            }
        } else {
            if (mRecordMethod == 0) mPlayer.stopFastRecord();
            else mPlayer.stopExactRecord();
            mIsRecording = false;
            showCenterToast("⏹ 直播录制已保存");
        }
    }

    private void showCenterToast(String text) {
        mCenterToastBadge.setText(text);
        mCenterToastBadge.setVisibility(View.VISIBLE);
        mHandler.removeCallbacks(mHideCenterToastRunnable);
        mHandler.postDelayed(mHideCenterToastRunnable, 2200);
    }

    // ==================== Key Events (IPTV Standard Interaction) ====================

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (isChannelSelectorVisible()) {
            scheduleChannelSelectorAutoHide();
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (isChannelSelectorVisible() && event.getAction() == KeyEvent.ACTION_DOWN) {
            scheduleChannelSelectorAutoHide();
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        Log.i("AuraLive", "onKeyDown " + keyCode + " repeat=" + event.getRepeatCount());
        // 1. Settings Drawer Triggers: MENU key, HELP key, INFO/SETTINGS key
        if (keyCode == KeyEvent.KEYCODE_MENU
                || keyCode == KeyEvent.KEYCODE_HELP
                || keyCode == KeyEvent.KEYCODE_SETTINGS
                || keyCode == KeyEvent.KEYCODE_INFO) {
            if (isSettingsVisible()) {
                hideSettingsDrawer();
            } else {
                showSettingsDrawer();
            }
            return true;
        }

        // 2. Number Keys (0-9 and Numpad 0-9) for Direct Channel Tuning
        int digit = getDigitFromKeyCode(keyCode);
        if (digit >= 0 && !isSettingsVisible()) {
            if (isChannelSelectorVisible()) {
                hideChannelSelector();
            }
            onDigitKeyPressed(digit);
            return true;
        }

        // 3. Hardware Channel Up / Down buttons (KEYCODE_CHANNEL_UP / KEYCODE_CHANNEL_DOWN / PAGE_UP / PAGE_DOWN)
        if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_PAGE_UP) {
            switchChannelRelative(mInvertUpDownChannel ? 1 : -1);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN || keyCode == KeyEvent.KEYCODE_PAGE_DOWN) {
            switchChannelRelative(mInvertUpDownChannel ? -1 : 1);
            return true;
        }

        // 4. BACK Key Handling (API 33+ is dispatched once via OnBackInvokedCallback)
        if (keyCode == KeyEvent.KEYCODE_BACK && mBackInvokedCallback == null) {
            handleBackAction();
            return true;
        }

        // 5. When no drawer is open: Full-screen IPTV key bindings
        if (!isChannelSelectorVisible() && !isSettingsVisible()) {
            // OK / ENTER: Short press -> Channel Selector (or commit number tune immediately); Long press -> Settings
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                if (mNumberInputBuffer.length() > 0) {
                    commitNumberChannelTune();
                    return true;
                }
                if (event.getRepeatCount() == 0) {
                    mOkLongPressConsumed = false;
                    event.startTracking();
                } else if (!mOkLongPressConsumed && event.getRepeatCount() >= 3) {
                    // Fallback for TV remotes whose ROM doesn't dispatch onKeyLongPress
                    mOkLongPressConsumed = true;
                    showSettingsDrawer();
                }
                return true;
            }

            // UP / DOWN D-Pad keys: Switch Live Channel directly!
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                switchChannelRelative(mInvertUpDownChannel ? 1 : -1);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                switchChannelRelative(mInvertUpDownChannel ? -1 : 1);
                return true;
            }

            // LEFT / RIGHT D-Pad keys in full-screen: Open channel list or settings drawer
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                showChannelSelector();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                showSettingsDrawer();
                return true;
            }
        }

        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyLongPress(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (!isChannelSelectorVisible() && !isSettingsVisible()) {
                mOkLongPressConsumed = true;
                showSettingsDrawer();
                return true;
            }
        }
        return super.onKeyLongPress(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (!isChannelSelectorVisible() && !isSettingsVisible()) {
                if (!mOkLongPressConsumed) {
                    showChannelSelector();
                }
                mOkLongPressConsumed = false;
                return true;
            }
        }
        return super.onKeyUp(keyCode, event);
    }

    private static int getDigitFromKeyCode(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            return keyCode - KeyEvent.KEYCODE_0;
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            return keyCode - KeyEvent.KEYCODE_NUMPAD_0;
        }
        return -1;
    }

    // ==================== Lifecycle & SurfaceHolder ====================

    private void releasePlayer() {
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
                old.setOnInfoListener(null);
                old.setOnErrorListener(null);
                old.setShouldShowHudView(false);
                old.attachHudView(null);
            } catch (Exception ignored) {
            }
            mReleaseExecutor.execute(new Runnable() {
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
                        old.setDisplay(null);
                    } catch (Exception ignored) {
                    }
                    try {
                        old.release();
                    } catch (Exception ignored) {
                    }
                }
            });
        }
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
        mHandler.removeCallbacks(mAutoHideChannelSelectorRunnable);
        mHandler.removeCallbacks(mCommitNumberTuneRunnable);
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
        if (mNumberInputBuffer.length() > 0) {
            mNumberInputBuffer.setLength(0);
            mHandler.removeCallbacks(mCommitNumberTuneRunnable);
            mNumberTuneOverlay.setVisibility(View.GONE);
            return;
        }
        if (isSettingsVisible()) {
            hideSettingsDrawer();
            return;
        }
        if (isChannelSelectorVisible()) {
            hideChannelSelector();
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
        mPlaySessionSeq++;
        mPendingPlayUrl = null;
        unregisterPredictiveBackHandler();
        releasePlayer();
        mReleaseExecutor.shutdown();
        super.onDestroy();
    }

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        if (mSurfaceView == null || holder != mSurfaceView.getHolder()) return;
        mSurfaceHolder = holder;
        if (mPlayer != null) {
            mPlayer.setDisplay(holder);
        } else if (!TextUtils.isEmpty(mPendingPlayUrl)) {
            String pending = mPendingPlayUrl;
            mPendingPlayUrl = null;
            prepareLiveFSPlayer(pending);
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

    // ==================== Left Column: Group RecyclerView Adapter ====================

    private class GroupAdapter extends RecyclerView.Adapter<GroupAdapter.GroupVH> {

        GroupAdapter() {
            setHasStableIds(true);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @NonNull
        @Override
        public GroupVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            TextView tv = new TextView(ctx);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            tv.setFocusable(true);
            tv.setClickable(true);
            int padH = TvUiKit.dp(ctx, 10);
            int padV = TvUiKit.dp(ctx, 10);
            tv.setPadding(padH, padV, padH, padV);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = TvUiKit.dp(ctx, 5);
            tv.setLayoutParams(lp);
            final GroupVH holder = new GroupVH(tv);

            // Single persistent focus listener: never replaced during active-state updates
            tv.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override
                public void onFocusChange(View v, boolean hasFocus) {
                    holder.applyStyle(hasFocus);
                    if (hasFocus && !mSuppressGroupFocusSwitch) {
                        final int pos = holder.getAdapterPosition();
                        if (pos != RecyclerView.NO_POSITION && mActiveGroupIndex != pos) {
                            if (mGroupListView != null && mGroupListView.isComputingLayout()) {
                                mGroupListView.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (holder.titleTv.hasFocus()) {
                                            updateChannelSelectorGroup(pos);
                                        }
                                    }
                                });
                            } else {
                                updateChannelSelectorGroup(pos);
                            }
                        }
                    }
                }
            });

            tv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    int pos = holder.getAdapterPosition();
                    if (pos != RecyclerView.NO_POSITION) {
                        updateChannelSelectorGroup(pos);
                        focusChannelListTarget();
                    }
                }
            });

            tv.setOnKeyListener(new View.OnKeyListener() {
                @Override
                public boolean onKey(View v, int keyCode, KeyEvent event) {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    int pos = holder.getAdapterPosition();
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        focusChannelListTarget();
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP && pos == 0) {
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && pos == getItemCount() - 1) {
                        return true;
                    }
                    return false;
                }
            });

            return holder;
        }

        @Override
        public void onBindViewHolder(@NonNull final GroupVH holder, int position) {
            String grpName = mGroupNames.get(position);
            holder.titleTv.setText(grpName);
            holder.setActive(position == mActiveGroupIndex);
        }

        @Override
        public int getItemCount() {
            return mGroupNames.size();
        }

        class GroupVH extends RecyclerView.ViewHolder {
            final TextView titleTv;
            boolean isActive;

            GroupVH(TextView itemView) {
                super(itemView);
                this.titleTv = itemView;
            }

            void setActive(boolean active) {
                this.isActive = active;
                applyStyle(titleTv.hasFocus());
            }

            void applyStyle(boolean hasFocus) {
                Context ctx = titleTv.getContext();
                int normalBg = isActive ? AuraPalette.FILL_STRONG : 0x16FFFFFF;
                int normalStroke = isActive ? AuraPalette.HAIRLINE_STRONG : Color.TRANSPARENT;
                titleTv.setTextColor(hasFocus
                        ? AuraPalette.ON_FOCUS
                        : (isActive ? AuraPalette.LABEL : AuraPalette.SECONDARY_LABEL));
                titleTv.setTypeface((isActive || hasFocus) ? AuraFonts.semiBold(ctx) : AuraFonts.medium(ctx));
                titleTv.setBackground(TvUiKit.smoothRect(
                        hasFocus ? AuraPalette.FOCUS : normalBg,
                        TvUiKit.dp(ctx, 11f),
                        hasFocus ? 0x33FFFFFF : normalStroke,
                        TvUiKit.dp(ctx, 1f)
                ));
                float targetScale = hasFocus ? 1.03f : 1.0f;
                titleTv.animate().scaleX(targetScale).scaleY(targetScale)
                        .setDuration(130)
                        .setInterpolator(AuraPalette.easeOut())
                        .start();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    titleTv.setTranslationZ(hasFocus ? TvUiKit.dp(ctx, 6) : 0f);
                }
            }
        }
    }

    // ==================== Right Column: Channel RecyclerView Adapter ====================

    private class ChannelAdapter extends RecyclerView.Adapter<ChannelAdapter.ChannelVH> {

        ChannelAdapter() {
            setHasStableIds(true);
        }

        @Override
        public long getItemId(int position) {
            List<Integer> indices = getActiveIndices();
            if (position >= 0 && position < indices.size()) {
                return indices.get(position);
            }
            return position;
        }

        private List<Integer> getActiveIndices() {
            if (mActiveGroupIndex >= 0 && mActiveGroupIndex < mGroupNames.size()) {
                String grp = mGroupNames.get(mActiveGroupIndex);
                List<Integer> list = mGroupToChannelIndices.get(grp);
                if (list != null) return list;
            }
            return new ArrayList<>();
        }

        @NonNull
        @Override
        public ChannelVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int padH = TvUiKit.dp(ctx, 10);
            int padV = TvUiKit.dp(ctx, 9);
            row.setPadding(padH, padV, padH, padV);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = TvUiKit.dp(ctx, 5);
            row.setLayoutParams(lp);

            TextView numTv = new TextView(ctx);
            numTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            numTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            numTv.setMinWidth(TvUiKit.dp(ctx, 32));
            row.addView(numTv);

            TextView nameTv = new TextView(ctx);
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            nameLp.leftMargin = TvUiKit.dp(ctx, 5);
            row.addView(nameTv, nameLp);

            TextView liveDot = new TextView(ctx);
            liveDot.setText("● 播放中");
            liveDot.setTextColor(TvUiKit.COLOR_LIVE_CYAN);
            liveDot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            liveDot.setTypeface(AuraFonts.semiBold(ctx));
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dotLp.leftMargin = TvUiKit.dp(ctx, 4);
            row.addView(liveDot, dotLp);

            return new ChannelVH(row, numTv, nameTv, liveDot);
        }

        @Override
        public void onBindViewHolder(@NonNull final ChannelVH holder, int position) {
            List<Integer> indices = getActiveIndices();
            if (position < 0 || position >= indices.size()) return;
            final int globalChannelIdx = indices.get(position);
            final PlaylistItemMeta channel = mAllChannels.get(globalChannelIdx);
            boolean isPlaying = (globalChannelIdx == mCurrentChannelIndex);

            holder.numTv.setText(String.format(Locale.US, "%03d", globalChannelIdx + 1));
            holder.nameTv.setText(!TextUtils.isEmpty(channel.title) ? channel.title : ("频道 " + (globalChannelIdx + 1)));
            holder.playingBadge.setVisibility(isPlaying ? View.VISIBLE : View.GONE);
            holder.bindPlaying(isPlaying);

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
                    playChannelAt(globalChannelIdx);
                    hideChannelSelector();
                }
            });

            holder.itemView.setOnKeyListener(new View.OnKeyListener() {
                @Override
                public boolean onKey(View v, int keyCode, KeyEvent event) {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    int pos = holder.getAdapterPosition();
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        focusActiveGroupItem();
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP && pos == 0) {
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && pos == getItemCount() - 1) {
                        return true;
                    }
                    return false;
                }
            });
        }

        @Override
        public int getItemCount() {
            return getActiveIndices().size();
        }

        class ChannelVH extends RecyclerView.ViewHolder {
            final TextView numTv;
            final TextView nameTv;
            final TextView playingBadge;
            boolean isPlaying;

            ChannelVH(View itemView, TextView numTv, TextView nameTv, TextView playingBadge) {
                super(itemView);
                this.numTv = numTv;
                this.nameTv = nameTv;
                this.playingBadge = playingBadge;
            }

            void bindPlaying(boolean playing) {
                this.isPlaying = playing;
                applyStyle(itemView.hasFocus());
            }

            void applyStyle(boolean hasFocus) {
                Context ctx = itemView.getContext();
                int normalBg = isPlaying ? AuraPalette.LIVE_CYAN_SOFT : 0x14FFFFFF;
                int normalStroke = isPlaying ? AuraPalette.LIVE_CYAN_STROKE : Color.TRANSPARENT;
                itemView.setBackground(TvUiKit.smoothRect(
                        hasFocus ? AuraPalette.FOCUS : normalBg,
                        TvUiKit.dp(ctx, 11f),
                        hasFocus ? 0x33FFFFFF : normalStroke,
                        TvUiKit.dp(ctx, 1f)
                ));
                numTv.setTextColor(hasFocus
                        ? AuraPalette.ON_FOCUS_SECONDARY
                        : (isPlaying ? TvUiKit.COLOR_LIVE_CYAN : TvUiKit.COLOR_TEXT_MUTED));
                nameTv.setTextColor(hasFocus
                        ? AuraPalette.ON_FOCUS
                        : (isPlaying ? AuraPalette.LABEL : 0xEBFFFFFF));
                nameTv.setTypeface((isPlaying || hasFocus) ? AuraFonts.semiBold(ctx) : AuraFonts.medium(ctx));
                playingBadge.setTextColor(hasFocus ? AuraPalette.BLUE : TvUiKit.COLOR_LIVE_CYAN);
                float targetScale = hasFocus ? 1.025f : 1.0f;
                itemView.animate().scaleX(targetScale).scaleY(targetScale)
                        .setDuration(130)
                        .setInterpolator(AuraPalette.easeOut())
                        .start();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    itemView.setTranslationZ(hasFocus ? TvUiKit.dp(ctx, 6) : 0f);
                }
            }
        }
    }
}
