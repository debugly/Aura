package com.debugly.aura.tv.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.debugly.aura.mobile.MobileDownloadManager;
import com.debugly.aura.mobile.MobileDownloadManager.DownloadAlbumGroup;
import com.debugly.aura.mobile.MobileDownloadManager.DownloadTask;
import com.debugly.aura.mobile.MobileDownloadNotifier;
import com.debugly.aura.mobile.MobileProfilePanel;
import com.debugly.aura.mobile.MobileUiKit;
import com.debugly.aura.mobile.MobileUserStore;
import com.debugly.aura.mobile.MobileUserStore.FavoriteEntry;
import com.debugly.aura.mobile.MobileUserStore.WatchHistoryEntry;
import com.debugly.aura.remote.RemoteCastReceiver;
import com.debugly.aura.remote.RemoteCastReceiver.PairedPhone;
import com.debugly.aura.remote.RemoteProtocol;
import com.debugly.aura.tv.model.TVBoxModels.PlaySource;
import com.debugly.aura.tv.model.TVBoxModels.VodItem;
import com.debugly.aura.tv.player.TvVodEpisode;
import com.debugly.aura.tv.server.AuraConfigHttpServer;
import com.debugly.aura.tv.server.QrCodeGenerator;
import com.debugly.aura.tv.source.TVBoxSourceManager;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Android TV Personal Center (个人中心).
 * D-pad optimized unified scrolling screen for Watch History (播放记录),
 * Favorites (我的收藏), and Offline Downloads (下载管理).
 */
public final class TvLibraryActivity extends Activity {

    public static final String EXTRA_OPEN_SECTION = "extra_open_section";
    public static final int SECTION_HISTORY = 0;
    public static final int SECTION_FAVORITES = 1;
    public static final int SECTION_DOWNLOADS = 2;

    public static final String EXTRA_RESULT_ACTION = "extra_result_action";
    public static final String EXTRA_RESULT_URL = "extra_result_url";
    public static final String EXTRA_RESULT_APPEND = "extra_result_append";
    public static final String ACTION_LOAD_SOURCE = "load_source";
    public static final String ACTION_ACTIVE_CHANGED = "active_changed";

    private static final String STATE_SECTION = "state_section";
    private static WeakReference<TvLibraryActivity> sActiveInstance;

    private MobileUserStore mUserStore;
    private MobileDownloadManager mDownloadManager;

    private LinearLayout mRemoteControlBtn;
    private LinearLayout mSourceManageBtn;
    private TextView mSourceManageLabel;
    private SourceConfigDialog mActiveConfigDialog;
    private Dialog mActiveRemoteDialog;

    private LinearLayout mTopScrollHeader;
    private final LinearLayout[] mMetricCards = new LinearLayout[3];
    private final TextView[] mMetricCounts = new TextView[3];
    private final TextView[] mMetricLabels = new TextView[3];

    private TextView mSectionTitleTv;
    private TextView mSectionSubTv;
    private TextView mSectionClearBtn;

    private RecyclerView mRecyclerView;
    private GridLayoutManager mGridLayoutManager;
    private ConcatAdapter mConcatAdapter;
    private SingleViewAdapter mHeaderAdapter;
    private SingleViewAdapter mEmptyAdapter;
    private RecyclerView.Adapter<?> mActiveContentAdapter;
    private HistoryAdapter mHistoryAdapter;
    private FavoritesAdapter mFavoritesAdapter;
    private DownloadsAdapter mDownloadsAdapter;

    private ImageView mRemoteQrImage;
    private TextView mRemoteDeviceNameTv;
    private TextView mRemoteAddrTv;
    private TextView mRemotePairedStatusTv;
    private final Handler mUiHandler = new Handler(Looper.getMainLooper());
    private final RemoteCastReceiver.PairedPhoneListener mPairedPhoneListener =
            new RemoteCastReceiver.PairedPhoneListener() {
                @Override
                public void onPairedPhonesChanged(String latestPhoneName) {
                    refreshRemotePairedStatus();
                }
            };

    private LinearLayout mEmptyStateView;
    private MobileUiKit.PlayerIconView mEmptyIconView;
    private TextView mEmptyTitleTv;
    private TextView mEmptySubTv;

    private int mActiveSection = SECTION_HISTORY;
    private final List<WatchHistoryEntry> mHistoryItems = new ArrayList<>();
    private final List<FavoriteEntry> mFavoriteItems = new ArrayList<>();
    private final List<DownloadTask> mDownloadItems = new ArrayList<>();
    private final List<DownloadAlbumGroup> mDownloadAlbums = new ArrayList<>();
    private final List<DownloadListRow> mDownloadRows = new ArrayList<>();
    private final Set<String> mExpandedDownloadAlbums = new HashSet<>();

    private final MobileUserStore.StoreListener mStoreListener = new MobileUserStore.StoreListener() {
        @Override
        public void onUserStoreChanged() {
            refreshData();
        }
    };

    private final MobileDownloadManager.DownloadListener mDownloadListener =
            new MobileDownloadManager.DownloadListener() {
                @Override
                public void onDownloadsChanged() {
                    refreshData();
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

        mUserStore = MobileUserStore.getInstance(this);
        mDownloadManager = MobileDownloadManager.getInstance(this);
        AuraConfigHttpServer.getInstance(this).startIfNeeded();

        if (savedInstanceState != null) {
            mActiveSection = clampSection(savedInstanceState.getInt(STATE_SECTION, SECTION_HISTORY));
        } else {
            mActiveSection = clampSection(getIntent().getIntExtra(EXTRA_OPEN_SECTION, SECTION_HISTORY));
        }

        buildUI();
        refreshData();

        if (mMetricCards[mActiveSection] != null) {
            mMetricCards[mActiveSection].requestFocus();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.hasExtra(EXTRA_OPEN_SECTION)) {
            setActiveSection(clampSection(intent.getIntExtra(EXTRA_OPEN_SECTION, SECTION_HISTORY)));
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        sActiveInstance = new WeakReference<>(this);
        mUserStore.addListener(mStoreListener);
        mDownloadManager.addListener(mDownloadListener);
        refreshData();
        refreshRemoteQr();
        mUiHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing()) {
                    refreshRemoteQr();
                }
            }
        }, 300);
    }

    @Override
    protected void onStop() {
        mUiHandler.removeCallbacksAndMessages(null);
        if (sActiveInstance != null && sActiveInstance.get() == this) {
            sActiveInstance = null;
        }
        mUserStore.removeListener(mStoreListener);
        mDownloadManager.removeListener(mDownloadListener);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        RemoteCastReceiver.removePairedPhoneListener(mPairedPhoneListener);
        if (mActiveConfigDialog != null && mActiveConfigDialog.isShowing()) {
            mActiveConfigDialog.dismiss();
        }
        mActiveConfigDialog = null;
        if (mActiveRemoteDialog != null && mActiveRemoteDialog.isShowing()) {
            mActiveRemoteDialog.dismiss();
        }
        mActiveRemoteDialog = null;
        super.onDestroy();
    }

    static void onRemoteSourceLoaded() {
        TvLibraryActivity act = sActiveInstance != null ? sActiveInstance.get() : null;
        if (act == null || act.isFinishing()) return;
        if (act.mActiveConfigDialog != null && act.mActiveConfigDialog.isShowing()) {
            act.mActiveConfigDialog.dismiss();
        }
        if (act.mActiveRemoteDialog != null && act.mActiveRemoteDialog.isShowing()) {
            act.mActiveRemoteDialog.dismiss();
        }
        act.finish();
    }

    static void onRemoteActiveSourcesChanged() {
        TvLibraryActivity act = sActiveInstance != null ? sActiveInstance.get() : null;
        if (act == null || act.isFinishing()) return;
        if (act.mActiveConfigDialog != null && act.mActiveConfigDialog.isShowing()) {
            act.mActiveConfigDialog.refreshFromRemote();
        }
        act.updateSourceManageLabel();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_SECTION, mActiveSection);
    }

    private static int clampSection(int section) {
        if (section < SECTION_HISTORY || section > SECTION_DOWNLOADS) {
            return SECTION_HISTORY;
        }
        return section;
    }

    private void setActiveSection(int section) {
        int next = clampSection(section);
        if (next == mActiveSection) {
            return;
        }
        mActiveSection = next;
        updateMetricCardStyles();
        refreshSectionView();
    }

    private void buildUI() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(TvUiKit.COLOR_BG_PRIMARY);
        // Keep scrolling content below the pinned bar while allowing focus zoom inside the list.
        root.setClipChildren(true);

        // 1. Pinned Top Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(TvUiKit.COLOR_BG_TOPBAR);
        topBar.setClipChildren(false);
        topBar.setClipToPadding(false);
        topBar.setPadding(TvUiKit.dp(this, 24), TvUiKit.dp(this, 12),
                TvUiKit.dp(this, 24), TvUiKit.dp(this, 12));

        View brandDot = new View(this);
        brandDot.setBackground(TvUiKit.roundedRect(TvUiKit.COLOR_ACCENT, TvUiKit.dp(this, 5), 0, 0));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(TvUiKit.dp(this, 10), TvUiKit.dp(this, 22));
        topBar.addView(brandDot, dotLp);

        TextView titleTv = new TextView(this);
        titleTv.setText("个人中心");
        titleTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = TvUiKit.dp(this, 10);
        topBar.addView(titleTv, titleLp);

        // Top-right Remote Control button (远程控制, placed to the left of 源管理)
        mRemoteControlBtn = new LinearLayout(this);
        mRemoteControlBtn.setOrientation(LinearLayout.HORIZONTAL);
        mRemoteControlBtn.setGravity(Gravity.CENTER_VERTICAL);
        mRemoteControlBtn.setContentDescription("远程控制");
        mRemoteControlBtn.setPadding(TvUiKit.dp(this, 13), TvUiKit.dp(this, 7),
                TvUiKit.dp(this, 14), TvUiKit.dp(this, 7));
        TvUiKit.bindTvFocusStyle(
                mRemoteControlBtn,
                Color.parseColor("#232836"),
                Color.parseColor("#30384C"),
                Color.parseColor("#442AC3DE"),
                Color.WHITE,
                16f,
                1.04f
        );

        MobileUiKit.PlayerIconView remoteIcon = new MobileUiKit.PlayerIconView(
                this, MobileUiKit.PlayerIconView.ICON_CAST, 16f);
        remoteIcon.setIconColor(TvUiKit.COLOR_LIVE_CYAN);
        remoteIcon.setClickable(false);
        remoteIcon.setFocusable(false);
        remoteIcon.setBackground(null);
        mRemoteControlBtn.addView(remoteIcon, new LinearLayout.LayoutParams(
                TvUiKit.dp(this, 18), TvUiKit.dp(this, 18)));

        TextView remoteLabel = new TextView(this);
        remoteLabel.setText("远程控制");
        remoteLabel.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        remoteLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        remoteLabel.setTypeface(Typeface.DEFAULT_BOLD);
        remoteLabel.setSingleLine(true);
        LinearLayout.LayoutParams rlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlLp.leftMargin = TvUiKit.dp(this, 6);
        mRemoteControlBtn.addView(remoteLabel, rlLp);

        mRemoteControlBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openRemoteControlDialog();
            }
        });
        LinearLayout.LayoutParams remoteBtnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        remoteBtnLp.rightMargin = TvUiKit.dp(this, 12);
        topBar.addView(mRemoteControlBtn, remoteBtnLp);

        // Top-right Source Management button (源管理, matching mobile Personal Center)
        mSourceManageBtn = new LinearLayout(this);
        mSourceManageBtn.setOrientation(LinearLayout.HORIZONTAL);
        mSourceManageBtn.setGravity(Gravity.CENTER_VERTICAL);
        mSourceManageBtn.setContentDescription("源管理");
        mSourceManageBtn.setPadding(TvUiKit.dp(this, 13), TvUiKit.dp(this, 7),
                TvUiKit.dp(this, 14), TvUiKit.dp(this, 7));
        TvUiKit.bindTvFocusStyle(
                mSourceManageBtn,
                Color.parseColor("#232836"),
                Color.parseColor("#30384C"),
                Color.parseColor("#363F54"),
                Color.WHITE,
                16f,
                1.04f
        );

        MobileUiKit.PlayerIconView srcIcon = new MobileUiKit.PlayerIconView(
                this, MobileUiKit.PlayerIconView.ICON_SOURCES, 16f);
        srcIcon.setIconColor(TvUiKit.COLOR_ACCENT_BRIGHT);
        srcIcon.setClickable(false);
        srcIcon.setFocusable(false);
        srcIcon.setBackground(null);
        mSourceManageBtn.addView(srcIcon, new LinearLayout.LayoutParams(
                TvUiKit.dp(this, 18), TvUiKit.dp(this, 18)));

        mSourceManageLabel = new TextView(this);
        mSourceManageLabel.setText("源管理");
        mSourceManageLabel.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        mSourceManageLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mSourceManageLabel.setTypeface(Typeface.DEFAULT_BOLD);
        mSourceManageLabel.setSingleLine(true);
        LinearLayout.LayoutParams smLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        smLp.leftMargin = TvUiKit.dp(this, 6);
        mSourceManageBtn.addView(mSourceManageLabel, smLp);

        mSourceManageBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openConfigDialog();
            }
        });
        topBar.addView(mSourceManageBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View topDiv = new View(this);
        topDiv.setBackgroundColor(Color.parseColor("#222836"));
        root.addView(topDiv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(this, 1)));

        // 2. Scrollable Header (3 Metric Cards + Section Header Row)
        mTopScrollHeader = new LinearLayout(this);
        mTopScrollHeader.setOrientation(LinearLayout.VERTICAL);
        mTopScrollHeader.setClipChildren(false);
        mTopScrollHeader.setClipToPadding(false);

        LinearLayout metricsRow = new LinearLayout(this);
        metricsRow.setOrientation(LinearLayout.HORIZONTAL);
        metricsRow.setClipChildren(false);
        metricsRow.setClipToPadding(false);
        metricsRow.setPadding(TvUiKit.dp(this, 16), TvUiKit.dp(this, 14),
                TvUiKit.dp(this, 16), TvUiKit.dp(this, 10));

        int[] iconTypes = new int[]{
                MobileUiKit.PlayerIconView.ICON_HISTORY,
                MobileUiKit.PlayerIconView.ICON_FAVORITE_FILLED,
                MobileUiKit.PlayerIconView.ICON_DOWNLOAD
        };
        int[] iconColors = new int[]{
                TvUiKit.COLOR_ACCENT_BRIGHT,
                TvUiKit.COLOR_WARNING,
                TvUiKit.COLOR_SUCCESS
        };
        String[] labels = new String[]{"播放记录", "我的收藏", "下载管理"};

        for (int i = 0; i < 3; i++) {
            final int section = i;
            LinearLayout card = new LinearLayout(this);
            card.setId(View.generateViewId());
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER);
            card.setPadding(TvUiKit.dp(this, 16), TvUiKit.dp(this, 14),
                    TvUiKit.dp(this, 16), TvUiKit.dp(this, 14));

            MobileUiKit.PlayerIconView iconView = new MobileUiKit.PlayerIconView(this, iconTypes[i], 20f);
            iconView.setIconColor(iconColors[i]);
            iconView.setClickable(false);
            iconView.setFocusable(false);
            iconView.setBackground(null);
            card.addView(iconView, new LinearLayout.LayoutParams(TvUiKit.dp(this, 26), TvUiKit.dp(this, 26)));

            TextView labelTv = new TextView(this);
            labelTv.setText(labels[i]);
            labelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            labelTv.setSingleLine(true);
            LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lbLp.leftMargin = TvUiKit.dp(this, 10);
            card.addView(labelTv, lbLp);

            TextView countTv = new TextView(this);
            countTv.setText("0");
            countTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            countTv.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams cntLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cntLp.leftMargin = TvUiKit.dp(this, 10);
            card.addView(countTv, cntLp);

            card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    setActiveSection(section);
                }
            });

            mMetricCards[i] = card;
            mMetricLabels[i] = labelTv;
            mMetricCounts[i] = countTv;

            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                cardLp.leftMargin = TvUiKit.dp(this, 16);
            }
            metricsRow.addView(card, cardLp);
        }
        mTopScrollHeader.addView(metricsRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Section Header Row
        LinearLayout secRow = new LinearLayout(this);
        secRow.setOrientation(LinearLayout.HORIZONTAL);
        secRow.setGravity(Gravity.CENTER_VERTICAL);
        secRow.setClipChildren(false);
        secRow.setClipToPadding(false);
        secRow.setPadding(TvUiKit.dp(this, 6), TvUiKit.dp(this, 12),
                TvUiKit.dp(this, 6), TvUiKit.dp(this, 8));

        LinearLayout secTitleCol = new LinearLayout(this);
        secTitleCol.setOrientation(LinearLayout.VERTICAL);

        mSectionTitleTv = new TextView(this);
        mSectionTitleTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        mSectionTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        mSectionTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        secTitleCol.addView(mSectionTitleTv);

        mSectionSubTv = new TextView(this);
        mSectionSubTv.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        mSectionSubTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        LinearLayout.LayoutParams sSubLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sSubLp.topMargin = TvUiKit.dp(this, 2);
        secTitleCol.addView(mSectionSubTv, sSubLp);

        secRow.addView(secTitleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mSectionClearBtn = new TextView(this);
        mSectionClearBtn.setText("清空");
        mSectionClearBtn.setTextColor(TvUiKit.COLOR_DANGER);
        mSectionClearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mSectionClearBtn.setTypeface(Typeface.DEFAULT_BOLD);
        mSectionClearBtn.setGravity(Gravity.CENTER);
        mSectionClearBtn.setPadding(TvUiKit.dp(this, 14), TvUiKit.dp(this, 7),
                TvUiKit.dp(this, 14), TvUiKit.dp(this, 7));
        TvUiKit.bindTvFocusStyle(
                mSectionClearBtn,
                Color.parseColor("#1EFF453A"),
                Color.parseColor("#44FF453A"),
                Color.parseColor("#55FF453A"),
                Color.WHITE,
                14f,
                1.04f
        );
        mSectionClearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onSectionClearClicked();
            }
        });
        secRow.addView(mSectionClearBtn);

        mTopScrollHeader.addView(secRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Empty State View
        mEmptyStateView = new LinearLayout(this);
        mEmptyStateView.setOrientation(LinearLayout.VERTICAL);
        mEmptyStateView.setGravity(Gravity.CENTER);
        mEmptyStateView.setPadding(TvUiKit.dp(this, 32), TvUiKit.dp(this, 72),
                TvUiKit.dp(this, 32), TvUiKit.dp(this, 48));

        FrameLayout iconDisc = new FrameLayout(this);
        iconDisc.setBackground(TvUiKit.roundedRect(
                TvUiKit.COLOR_BG_CARD, TvUiKit.dp(this, 34),
                TvUiKit.COLOR_BORDER_SUBTLE, TvUiKit.dp(this, 1)));
        mEmptyIconView = new MobileUiKit.PlayerIconView(
                this, MobileUiKit.PlayerIconView.ICON_HISTORY, 28f);
        mEmptyIconView.setClickable(false);
        mEmptyIconView.setFocusable(false);
        mEmptyIconView.setBackground(null);
        iconDisc.addView(mEmptyIconView, new FrameLayout.LayoutParams(
                TvUiKit.dp(this, 68), TvUiKit.dp(this, 68), Gravity.CENTER));
        mEmptyStateView.addView(iconDisc, new LinearLayout.LayoutParams(
                TvUiKit.dp(this, 68), TvUiKit.dp(this, 68)));

        mEmptyTitleTv = new TextView(this);
        mEmptyTitleTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        mEmptyTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        mEmptyTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        mEmptyTitleTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etLp.topMargin = TvUiKit.dp(this, 14);
        mEmptyStateView.addView(mEmptyTitleTv, etLp);

        mEmptySubTv = new TextView(this);
        mEmptySubTv.setTextColor(TvUiKit.COLOR_TEXT_MUTED);
        mEmptySubTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mEmptySubTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams esLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        esLp.topMargin = TvUiKit.dp(this, 6);
        mEmptyStateView.addView(mEmptySubTv, esLp);

        // 4. Unified Scrollable RecyclerView (Header + 2-column TV Grid)
        mRecyclerView = new RecyclerView(this);
        mRecyclerView.setClipChildren(false);
        mRecyclerView.setClipToPadding(false);
        mRecyclerView.setItemAnimator(null);
        mRecyclerView.setPadding(TvUiKit.dp(this, 18), 0,
                TvUiKit.dp(this, 18), TvUiKit.dp(this, 24));
        mGridLayoutManager = new GridLayoutManager(this, 2);
        mGridLayoutManager.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                if (position == 0 || mActiveContentAdapter == mEmptyAdapter) {
                    return mGridLayoutManager.getSpanCount();
                }
                if (mActiveContentAdapter == mDownloadsAdapter) {
                    int idx = position - 1;
                    if (idx >= 0 && idx < mDownloadRows.size() && mDownloadRows.get(idx).isAlbum()) {
                        return mGridLayoutManager.getSpanCount();
                    }
                }
                return 1;
            }
        });
        mRecyclerView.setLayoutManager(mGridLayoutManager);

        mHeaderAdapter = new SingleViewAdapter(mTopScrollHeader);
        mEmptyAdapter = new SingleViewAdapter(mEmptyStateView);
        mHistoryAdapter = new HistoryAdapter();
        mFavoritesAdapter = new FavoritesAdapter();
        mDownloadsAdapter = new DownloadsAdapter();
        mActiveContentAdapter = mHistoryAdapter;
        ConcatAdapter.Config concatConfig = new ConcatAdapter.Config.Builder()
                .setStableIdMode(ConcatAdapter.Config.StableIdMode.ISOLATED_STABLE_IDS)
                .build();
        mConcatAdapter = new ConcatAdapter(concatConfig, mHeaderAdapter, mActiveContentAdapter);
        mRecyclerView.setAdapter(mConcatAdapter);

        root.addView(mRecyclerView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private void refreshData() {
        mHistoryItems.clear();
        mHistoryItems.addAll(mUserStore.getWatchHistory());
        mFavoriteItems.clear();
        mFavoriteItems.addAll(mUserStore.getFavorites());
        mDownloadItems.clear();
        mDownloadItems.addAll(mDownloadManager.getAllTasks());
        rebuildDownloadRows();

        mMetricCounts[SECTION_HISTORY].setText(String.valueOf(mHistoryItems.size()));
        mMetricCounts[SECTION_FAVORITES].setText(String.valueOf(mFavoriteItems.size()));
        mMetricCounts[SECTION_DOWNLOADS].setText(String.valueOf(mDownloadItems.size()));
        updateSourceManageLabel();

        updateMetricCardStyles();
        refreshSectionView();
    }

    private void rebuildDownloadRows() {
        mDownloadAlbums.clear();
        mDownloadAlbums.addAll(MobileDownloadManager.groupTasksByAlbum(mDownloadItems));
        Set<String> validKeys = new HashSet<>();
        for (DownloadAlbumGroup g : mDownloadAlbums) {
            validKeys.add(g.albumKey);
        }
        Iterator<String> it = mExpandedDownloadAlbums.iterator();
        while (it.hasNext()) {
            if (!validKeys.contains(it.next())) {
                it.remove();
            }
        }
        mDownloadRows.clear();
        for (DownloadAlbumGroup g : mDownloadAlbums) {
            mDownloadRows.add(DownloadListRow.forAlbum(g));
            if (mExpandedDownloadAlbums.contains(g.albumKey)) {
                for (DownloadTask t : g.tasks) {
                    mDownloadRows.add(DownloadListRow.forEpisode(t));
                }
            }
        }
    }

    private void updateSourceManageLabel() {
        if (mSourceManageLabel != null) {
            int activeSources = TVBoxSourceManager.getInstance(this).getActiveSubscriptionUrls().size();
            mSourceManageLabel.setText(activeSources > 0 ? ("源管理 (" + activeSources + ")") : "源管理");
        }
    }

    private void openConfigDialog() {
        mActiveConfigDialog = new SourceConfigDialog(this, new SourceConfigDialog.Listener() {
            @Override
            public void onLoadSource(String urlOrPath, boolean append) {
                Intent data = new Intent();
                data.putExtra(EXTRA_RESULT_ACTION, ACTION_LOAD_SOURCE);
                data.putExtra(EXTRA_RESULT_URL, urlOrPath);
                data.putExtra(EXTRA_RESULT_APPEND, append);
                setResult(RESULT_OK, data);
                finish();
            }

            @Override
            public void onActiveSourcesChanged() {
                updateSourceManageLabel();
                Intent data = new Intent();
                data.putExtra(EXTRA_RESULT_ACTION, ACTION_ACTIVE_CHANGED);
                setResult(RESULT_OK, data);
            }
        });
        mActiveConfigDialog.show();
    }

    private void updateMetricCardStyles() {
        int[] activeColors = new int[]{
                TvUiKit.COLOR_ACCENT_BRIGHT,
                TvUiKit.COLOR_WARNING,
                TvUiKit.COLOR_SUCCESS
        };
        int[] activeBgs = new int[]{
                Color.parseColor("#220A84FF"),
                Color.parseColor("#22FF9F0A"),
                Color.parseColor("#2234C759")
        };
        int[] activeFocusBgs = new int[]{
                Color.parseColor("#380A84FF"),
                Color.parseColor("#38FF9F0A"),
                Color.parseColor("#3834C759")
        };
        int[] activeStrokes = new int[]{
                Color.parseColor("#9947B2FF"),
                Color.parseColor("#99FF9F0A"),
                Color.parseColor("#9934C759")
        };

        for (int i = 0; i < 3; i++) {
            final int section = i;
            boolean sel = (i == mActiveSection);
            final LinearLayout card = mMetricCards[i];
            int normalBg = sel ? activeBgs[i] : TvUiKit.COLOR_BG_CARD;
            int focusedBg = sel ? activeFocusBgs[i] : TvUiKit.COLOR_BG_CARD_ELEVATED;
            int normalStroke = sel ? activeStrokes[i] : TvUiKit.COLOR_BORDER_SUBTLE;
            applyStatefulTvFocusStyle(card, normalBg, focusedBg, normalStroke, Color.WHITE, 12f, 1.03f,
                    new Runnable() {
                        @Override
                        public void run() {
                            if (mActiveSection != section) {
                                if (mRecyclerView != null && mRecyclerView.isComputingLayout()) {
                                    mRecyclerView.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (mMetricCards[section] != null && mMetricCards[section].hasFocus()) {
                                                setActiveSection(section);
                                            }
                                        }
                                    });
                                } else {
                                    setActiveSection(section);
                                }
                            }
                        }
                    });

            mMetricLabels[i].setTextColor(sel ? activeColors[i] : TvUiKit.COLOR_TEXT_SECONDARY);
            mMetricLabels[i].setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            mMetricCounts[i].setTextColor(sel ? Color.WHITE : TvUiKit.COLOR_TEXT_PRIMARY);
        }
        if (mRemoteControlBtn != null && mMetricCards[mActiveSection] != null) {
            mRemoteControlBtn.setNextFocusDownId(mMetricCards[mActiveSection].getId());
        }
        if (mSourceManageBtn != null && mMetricCards[mActiveSection] != null) {
            mSourceManageBtn.setNextFocusDownId(mMetricCards[mActiveSection].getId());
        }
    }

    private void setContentAdapter(RecyclerView.Adapter<?> nextAdapter) {
        if (mActiveContentAdapter == nextAdapter) {
            return;
        }
        if (mActiveContentAdapter != null) {
            mConcatAdapter.removeAdapter(mActiveContentAdapter);
        }
        mActiveContentAdapter = nextAdapter;
        if (nextAdapter != null) {
            mConcatAdapter.addAdapter(nextAdapter);
        }
    }

    private void refreshSectionView() {
        if (mActiveSection == SECTION_HISTORY) {
            mSectionTitleTv.setText("播放记录");
            mSectionSubTv.setText(mHistoryItems.isEmpty()
                    ? "播放任意剧集自动保存进度，随时一键续播"
                    : ("共 " + mHistoryItems.size() + " 条记录 · 点击卡片直接续播"));
            mSectionClearBtn.setVisibility(mHistoryItems.isEmpty() ? View.GONE : View.VISIBLE);
            mSectionClearBtn.setText("清空记录");

            if (mHistoryItems.isEmpty()) {
                mEmptyIconView.setIconType(MobileUiKit.PlayerIconView.ICON_HISTORY);
                mEmptyIconView.setIconColor(TvUiKit.COLOR_ACCENT_BRIGHT);
                mEmptyTitleTv.setText("还没有播放记录");
                mEmptySubTv.setText("在首页播放任意剧集后会自动保存进度，随时从这里继续观看");
                setContentAdapter(mEmptyAdapter);
            } else {
                setContentAdapter(mHistoryAdapter);
                mHistoryAdapter.notifyDataSetChanged();
            }
        } else if (mActiveSection == SECTION_FAVORITES) {
            mSectionTitleTv.setText("我的收藏");
            mSectionSubTv.setText(mFavoriteItems.isEmpty()
                    ? "收藏想看的剧集，方便后续快速打开"
                    : ("共收藏 " + mFavoriteItems.size() + " 部想看剧集 · 点击卡片打开详情"));
            mSectionClearBtn.setVisibility(mFavoriteItems.isEmpty() ? View.GONE : View.VISIBLE);
            mSectionClearBtn.setText("清空收藏");

            if (mFavoriteItems.isEmpty()) {
                mEmptyIconView.setIconType(MobileUiKit.PlayerIconView.ICON_FAVORITE);
                mEmptyIconView.setIconColor(TvUiKit.COLOR_WARNING);
                mEmptyTitleTv.setText("还没有收藏剧集");
                mEmptySubTv.setText("在剧集详情页或播放器顶栏点击「收藏想看」，将想看的剧集加入清单");
                setContentAdapter(mEmptyAdapter);
            } else {
                setContentAdapter(mFavoritesAdapter);
                mFavoritesAdapter.notifyDataSetChanged();
            }
        } else {
            int doneCount = mDownloadManager.getCompletedCount();
            int activeCount = mDownloadManager.getActiveDownloadCount();
            long totalBytes = mDownloadManager.getTotalDownloadedBytes();

            mSectionTitleTv.setText("下载管理");
            if (mDownloadItems.isEmpty()) {
                mSectionSubTv.setText("缓存剧集到本地存储，断网也能流畅观看");
            } else {
                StringBuilder sub = new StringBuilder();
                sub.append("共 ").append(mDownloadAlbums.size()).append(" 部 · 已离线 ").append(doneCount).append(" 集");
                if (activeCount > 0) {
                    sub.append(" · 下载中 ").append(activeCount).append(" 集");
                }
                sub.append(" · 占用 ").append(MobileDownloadManager.formatFileSize(totalBytes));
                mSectionSubTv.setText(sub.toString());
            }
            mSectionClearBtn.setVisibility(mDownloadItems.isEmpty() ? View.GONE : View.VISIBLE);
            mSectionClearBtn.setText("清空缓存");

            if (mDownloadItems.isEmpty()) {
                mEmptyIconView.setIconType(MobileUiKit.PlayerIconView.ICON_DOWNLOAD);
                mEmptyIconView.setIconColor(TvUiKit.COLOR_SUCCESS);
                mEmptyTitleTv.setText("暂无离线下载内容");
                mEmptySubTv.setText("在剧集详情页或播放器中点击「离线下载」，完成后优先走本地缓存播放");
                setContentAdapter(mEmptyAdapter);
            } else {
                setContentAdapter(mDownloadsAdapter);
                mDownloadsAdapter.notifyDataSetChanged();
            }
        }
    }

    private void openRemoteControlDialog() {
        if (mActiveRemoteDialog != null && mActiveRemoteDialog.isShowing()) {
            mActiveRemoteDialog.dismiss();
        }
        final Dialog dlg = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dlg.getWindow().setDimAmount(0.72f);
        }

        FrameLayout backdrop = new FrameLayout(this);
        backdrop.setBackgroundColor(Color.parseColor("#B3000000"));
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
        int pad = TvUiKit.dp(this, 26);
        box.setPadding(pad, TvUiKit.dp(this, 22), pad, TvUiKit.dp(this, 22));

        // Dialog Header
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setClipChildren(false);
        headerRow.setClipToPadding(false);

        TextView dlgTitle = new TextView(this);
        dlgTitle.setText("远程控制");
        dlgTitle.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        dlgTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        dlgTitle.setTypeface(Typeface.DEFAULT_BOLD);
        headerRow.addView(dlgTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = TvUiKit.makeBadge(this, "局域网服务已就绪", TvUiKit.COLOR_SUCCESS);
        headerRow.addView(badge);
        box.addView(headerRow);

        // Main horizontal body: QR code on left + info/steps/buttons on right
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setGravity(Gravity.CENTER_VERTICAL);
        body.setClipChildren(false);
        body.setClipToPadding(false);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLp.topMargin = TvUiKit.dp(this, 18);

        FrameLayout qrFrame = new FrameLayout(this);
        qrFrame.setBackground(TvUiKit.roundedRect(Color.WHITE, TvUiKit.dp(this, 12), 0, 0));
        int qrPad = TvUiKit.dp(this, 10);
        qrFrame.setPadding(qrPad, qrPad, qrPad, qrPad);
        mRemoteQrImage = new ImageView(this);
        mRemoteQrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrFrame.addView(mRemoteQrImage, new FrameLayout.LayoutParams(
                TvUiKit.dp(this, 200), TvUiKit.dp(this, 200)));
        body.addView(qrFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setClipChildren(false);
        right.setClipToPadding(false);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rightLp.leftMargin = TvUiKit.dp(this, 26);

        mRemoteDeviceNameTv = new TextView(this);
        mRemoteDeviceNameTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        mRemoteDeviceNameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        mRemoteDeviceNameTv.setTypeface(Typeface.DEFAULT_BOLD);
        mRemoteDeviceNameTv.setSingleLine(true);
        right.addView(mRemoteDeviceNameTv);

        mRemoteAddrTv = new TextView(this);
        mRemoteAddrTv.setTextColor(TvUiKit.COLOR_LIVE_CYAN);
        mRemoteAddrTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        mRemoteAddrTv.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams addrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addrLp.topMargin = TvUiKit.dp(this, 5);
        right.addView(mRemoteAddrTv, addrLp);

        TextView stepsTv = new TextView(this);
        stepsTv.setText("1. 确保手机与本电视连接在同一 Wi-Fi / 局域网\n"
                + "2. 打开手机端「影视库」→ 个人中心 → 远程控制\n"
                + "3. 点击右上角扫码扫描左侧二维码即可保存配对\n"
                + "4. 配对后可推送剧集、相册与本地媒体播放，或推送 APK 安装与更新 Aura");
        stepsTv.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        stepsTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        stepsTv.setLineSpacing(TvUiKit.dp(this, 4), 1.0f);
        LinearLayout.LayoutParams stepsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stepsLp.topMargin = TvUiKit.dp(this, 12);
        right.addView(stepsTv, stepsLp);

        mRemotePairedStatusTv = new TextView(this);
        mRemotePairedStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mRemotePairedStatusTv.setTypeface(Typeface.DEFAULT_BOLD);
        mRemotePairedStatusTv.setPadding(TvUiKit.dp(this, 12), TvUiKit.dp(this, 7),
                TvUiKit.dp(this, 12), TvUiKit.dp(this, 7));
        mRemotePairedStatusTv.setMaxLines(2);
        mRemotePairedStatusTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams pairedLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pairedLp.topMargin = TvUiKit.dp(this, 12);
        right.addView(mRemotePairedStatusTv, pairedLp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        btnRow.setClipChildren(false);
        btnRow.setClipToPadding(false);
        btnRow.setPadding(TvUiKit.dp(this, 4), TvUiKit.dp(this, 6),
                TvUiKit.dp(this, 4), TvUiKit.dp(this, 6));
        LinearLayout.LayoutParams btnRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnRowLp.topMargin = TvUiKit.dp(this, 14);

        final TextView refreshBtn = TvUiKit.makeActionButton(this, "刷新二维码", true);
        refreshBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AuraConfigHttpServer.getInstance(TvLibraryActivity.this).startIfNeeded();
                refreshRemoteQr();
                Toast.makeText(TvLibraryActivity.this, "已刷新远程控制二维码", Toast.LENGTH_SHORT).show();
            }
        });
        btnRow.addView(refreshBtn);

        TextView resetBtn = TvUiKit.makeActionButton(this, "重置配对码", false);
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resetLp.leftMargin = TvUiKit.dp(this, 12);
        resetBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTvConfirmDialog(
                        "重置配对码",
                        "重置后此前已配对的手机需要重新扫码才能继续推送播放，确定重置吗？",
                        "确认重置",
                        new Runnable() {
                            @Override
                            public void run() {
                                RemoteProtocol.resetPairToken(TvLibraryActivity.this);
                                RemoteCastReceiver.clearPairedPhones(TvLibraryActivity.this);
                                refreshRemoteQr();
                                Toast.makeText(TvLibraryActivity.this, "已生成新的配对二维码", Toast.LENGTH_SHORT).show();
                            }
                        }
                );
            }
        });
        btnRow.addView(resetBtn, resetLp);

        TextView closeBtn = TvUiKit.makeActionButton(this, "关闭", false);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        closeLp.leftMargin = TvUiKit.dp(this, 12);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg.dismiss();
            }
        });
        btnRow.addView(closeBtn, closeLp);

        right.addView(btnRow, btnRowLp);
        body.addView(right, rightLp);
        box.addView(body, bodyLp);

        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(
                TvUiKit.dp(this, 760), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        backdrop.addView(box, boxLp);

        dlg.setContentView(backdrop);
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                RemoteCastReceiver.removePairedPhoneListener(mPairedPhoneListener);
            }
        });
        RemoteCastReceiver.addPairedPhoneListener(mPairedPhoneListener);
        mActiveRemoteDialog = dlg;
        refreshRemoteQr();
        refreshRemotePairedStatus();
        dlg.show();
        refreshBtn.requestFocus();
    }

    private void refreshRemotePairedStatus() {
        if (mRemotePairedStatusTv == null) return;
        List<PairedPhone> phones = RemoteCastReceiver.getPairedPhones(this);
        if (phones.isEmpty()) {
            mRemotePairedStatusTv.setText("已配对设备：暂无（等待手机扫码配对）");
            mRemotePairedStatusTv.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
            mRemotePairedStatusTv.setBackground(TvUiKit.roundedRect(
                    Color.parseColor("#14FFFFFF"), TvUiKit.dp(this, 8),
                    Color.parseColor("#2AFFFFFF"), TvUiKit.dp(this, 1)));
        } else {
            StringBuilder sb = new StringBuilder();
            sb.append("✓ 已配对设备");
            if (phones.size() > 1) {
                sb.append(" (").append(phones.size()).append(")");
            }
            sb.append("：");
            for (int i = 0; i < phones.size(); i++) {
                if (i > 0) sb.append("、");
                sb.append(phones.get(i).phoneName);
            }
            mRemotePairedStatusTv.setText(sb.toString());
            mRemotePairedStatusTv.setTextColor(TvUiKit.COLOR_SUCCESS);
            mRemotePairedStatusTv.setBackground(TvUiKit.roundedRect(
                    Color.parseColor("#2034C759"), TvUiKit.dp(this, 8),
                    Color.parseColor("#6634C759"), TvUiKit.dp(this, 1)));
        }
    }

    private void refreshRemoteQr() {
        if (mRemoteQrImage == null) return;
        AuraConfigHttpServer server = AuraConfigHttpServer.getInstance(this);
        server.startIfNeeded();
        String ip = AuraConfigHttpServer.getLocalIpv4Address();
        int port = server.getPort();
        String deviceId = RemoteProtocol.getDeviceId(this);
        String token = RemoteProtocol.getPairToken(this);
        String name = RemoteProtocol.getDeviceName(this);
        String pairUrl = RemoteProtocol.buildPairUrl(
                ip, port, deviceId, token, name, RemoteProtocol.PLATFORM_ANDROID_TV);

        if (mRemoteDeviceNameTv != null) {
            mRemoteDeviceNameTv.setText(name);
        }
        if (mRemoteAddrTv != null) {
            mRemoteAddrTv.setText("服务地址：" + ip + ":" + port);
        }
        Bitmap bmp = QrCodeGenerator.generate(pairUrl, TvUiKit.dp(this, 240));
        if (bmp != null) {
            mRemoteQrImage.setImageBitmap(bmp);
        }
    }

    private void onSectionClearClicked() {
        if (mActiveSection == SECTION_HISTORY && !mHistoryItems.isEmpty()) {
            showTvConfirmDialog(
                    "清空全部播放记录",
                    "确定要清空已保存的 " + mHistoryItems.size() + " 条播放记录吗？此操作不可恢复。",
                    "确认清空",
                    new Runnable() {
                        @Override
                        public void run() {
                            mUserStore.clearWatchHistory();
                            Toast.makeText(TvLibraryActivity.this, "已清空播放记录", Toast.LENGTH_SHORT).show();
                        }
                    }
            );
        } else if (mActiveSection == SECTION_FAVORITES && !mFavoriteItems.isEmpty()) {
            showTvConfirmDialog(
                    "清空全部想看收藏",
                    "确定要移除收藏清单中的 " + mFavoriteItems.size() + " 部剧集吗？",
                    "确认清空",
                    new Runnable() {
                        @Override
                        public void run() {
                            mUserStore.clearFavorites();
                            Toast.makeText(TvLibraryActivity.this, "已清空收藏清单", Toast.LENGTH_SHORT).show();
                        }
                    }
            );
        } else if (mActiveSection == SECTION_DOWNLOADS && !mDownloadItems.isEmpty()) {
            long totalBytes = mDownloadManager.getTotalDownloadedBytes();
            showTvConfirmDialog(
                    "清空全部离线下载",
                    "确定要删除全部 " + mDownloadItems.size() + " 个下载任务及本地缓存文件吗？将释放 "
                            + MobileDownloadManager.formatFileSize(totalBytes) + " 空间。",
                    "确认删除",
                    new Runnable() {
                        @Override
                        public void run() {
                            mDownloadManager.clearAllDownloads();
                            Toast.makeText(TvLibraryActivity.this, "已清空全部离线缓存", Toast.LENGTH_SHORT).show();
                        }
                    }
            );
        }
    }

    private void showTvConfirmDialog(String title, String message, String confirmText, final Runnable onConfirm) {
        final Dialog dlg = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout backdrop = new FrameLayout(this);
        backdrop.setBackgroundColor(Color.parseColor("#BF07090D"));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(TvUiKit.roundedRect(
                Color.parseColor("#181C26"), TvUiKit.dp(this, 14),
                Color.parseColor("#354057"), TvUiKit.dp(this, 1.5f)));
        box.setPadding(TvUiKit.dp(this, 26), TvUiKit.dp(this, 22),
                TvUiKit.dp(this, 26), TvUiKit.dp(this, 22));

        TextView titleTv = new TextView(this);
        titleTv.setText(title);
        titleTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(titleTv);

        TextView msgTv = new TextView(this);
        msgTv.setText(message);
        msgTv.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        msgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        msgTv.setLineSpacing(TvUiKit.dp(this, 3), 1f);
        LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        msgLp.topMargin = TvUiKit.dp(this, 10);
        box.addView(msgTv, msgLp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = TvUiKit.dp(this, 20);

        TextView cancelBtn = TvUiKit.makeActionButton(this, "取消", false);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg.dismiss();
            }
        });
        btnRow.addView(cancelBtn);

        TextView okBtn = TvUiKit.makeActionButton(this, confirmText, false);
        okBtn.setTextColor(Color.WHITE);
        TvUiKit.bindTvFocusStyle(
                okBtn,
                Color.parseColor("#CCFF453A"),
                TvUiKit.COLOR_DANGER,
                Color.parseColor("#FFFF6961"),
                Color.WHITE,
                8f,
                1.04f
        );
        okBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg.dismiss();
                if (onConfirm != null) {
                    onConfirm.run();
                }
            }
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        okLp.leftMargin = TvUiKit.dp(this, 12);
        btnRow.addView(okBtn, okLp);

        box.addView(btnRow, brLp);
        backdrop.addView(box, new FrameLayout.LayoutParams(
                TvUiKit.dp(this, 440), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        dlg.setContentView(backdrop);

        Window win = dlg.getWindow();
        if (win != null) {
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        }
        dlg.show();
        cancelBtn.requestFocus();
    }

    // ==================== Shared TV Card Helpers ====================

    private void applyStatefulTvFocusStyle(
            final View view,
            final int normalBg,
            final int focusedBg,
            final int normalStroke,
            final int focusedStroke,
            final float radiusDp,
            final float focusScale
    ) {
        applyStatefulTvFocusStyle(view, normalBg, focusedBg, normalStroke, focusedStroke,
                radiusDp, focusScale, null);
    }

    private void applyStatefulTvFocusStyle(
            final View view,
            final int normalBg,
            final int focusedBg,
            final int normalStroke,
            final int focusedStroke,
            final float radiusDp,
            final float focusScale,
            final Runnable onFocusGained
    ) {
        final float radiusPx = TvUiKit.dp(this, radiusDp);
        final int strokeNormalPx = TvUiKit.dp(this, 1f);
        final int strokeFocusPx = TvUiKit.dp(this, 2f);
        view.setFocusable(true);
        view.setClickable(true);
        boolean focused = view.hasFocus();
        view.setBackground(TvUiKit.roundedRect(
                focused ? focusedBg : normalBg,
                radiusPx,
                focused ? focusedStroke : normalStroke,
                focused ? strokeFocusPx : strokeNormalPx
        ));
        view.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(TvUiKit.roundedRect(
                        hasFocus ? focusedBg : normalBg,
                        radiusPx,
                        hasFocus ? focusedStroke : normalStroke,
                        hasFocus ? strokeFocusPx : strokeNormalPx
                ));
                float targetScale = hasFocus ? focusScale : 1.0f;
                v.animate().scaleX(targetScale).scaleY(targetScale).setDuration(120).start();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    v.setTranslationZ(hasFocus ? TvUiKit.dp(TvLibraryActivity.this, 5) : 0f);
                }
                if (hasFocus && onFocusGained != null) {
                    onFocusGained.run();
                }
            }
        });
    }

    private void loadPosterIfChanged(String posterPathOrUrl, ImageView imageView) {
        if (imageView == null) return;
        String target = posterPathOrUrl != null ? posterPathOrUrl : "";
        Object existingTag = imageView.getTag();
        if (target.equals(existingTag) && imageView.getDrawable() != null) {
            return;
        }
        TVBoxSourceManager.getInstance(this).loadImage(target, imageView);
    }

    private FrameLayout buildPosterBox(Context ctx, ImageView[] imgOut, TextView[] monoOut, TextView[] badgeOut) {
        FrameLayout posterBox = new FrameLayout(ctx);
        posterBox.setBackground(TvUiKit.roundedRect(
                Color.parseColor("#222836"), TvUiKit.dp(ctx, 8),
                Color.parseColor("#323B4E"), TvUiKit.dp(ctx, 1)));

        TextView mono = new TextView(ctx);
        mono.setText("影");
        mono.setTextColor(Color.parseColor("#47526A"));
        mono.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        mono.setTypeface(Typeface.DEFAULT_BOLD);
        mono.setGravity(Gravity.CENTER);
        posterBox.addView(mono, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ImageView posterImg = new ImageView(ctx);
        posterImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        posterBox.addView(posterImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView badge = new TextView(ctx);
        badge.setTextColor(Color.WHITE);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setPadding(TvUiKit.dp(ctx, 6), TvUiKit.dp(ctx, 2), TvUiKit.dp(ctx, 6), TvUiKit.dp(ctx, 2));
        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        bLp.setMargins(TvUiKit.dp(ctx, 5), TvUiKit.dp(ctx, 5), 0, 0);
        posterBox.addView(badge, bLp);

        imgOut[0] = posterImg;
        monoOut[0] = mono;
        badgeOut[0] = badge;
        return posterBox;
    }

    private MobileUiKit.PlayerIconView buildCircularActionIcon(Context ctx, int iconType, float iconDp) {
        MobileUiKit.PlayerIconView btn = new MobileUiKit.PlayerIconView(ctx, iconType, iconDp);
        btn.setFocusable(true);
        btn.setClickable(true);
        return btn;
    }

    // ==================== 1. Watch History Adapter ====================

    private final class HistoryAdapter extends RecyclerView.Adapter<HistoryAdapter.HistVH> {

        HistoryAdapter() {
            setHasStableIds(true);
        }

        @Override
        public long getItemId(int position) {
            return mHistoryItems.get(position).dramaKey.hashCode();
        }

        @NonNull
        @Override
        public HistVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            LinearLayout wrapper = new LinearLayout(ctx);
            wrapper.setOrientation(LinearLayout.HORIZONTAL);
            wrapper.setGravity(Gravity.CENTER_VERTICAL);
            wrapper.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            RecyclerView.LayoutParams rootLp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            int m = TvUiKit.dp(ctx, 6);
            rootLp.setMargins(m, m, m, m);
            wrapper.setLayoutParams(rootLp);

            // Main focusable card (1-click resume)
            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(TvUiKit.dp(ctx, 11), TvUiKit.dp(ctx, 11),
                    TvUiKit.dp(ctx, 12), TvUiKit.dp(ctx, 11));
            TvUiKit.bindTvFocusStyle(
                    card,
                    TvUiKit.COLOR_BG_CARD,
                    TvUiKit.COLOR_BG_CARD_ELEVATED,
                    TvUiKit.COLOR_BORDER_SUBTLE,
                    Color.WHITE,
                    12f,
                    1.02f
            );

            ImageView[] imgOut = new ImageView[1];
            TextView[] monoOut = new TextView[1];
            TextView[] badgeOut = new TextView[1];
            FrameLayout posterBox = buildPosterBox(ctx, imgOut, monoOut, badgeOut);
            card.addView(posterBox, new LinearLayout.LayoutParams(TvUiKit.dp(ctx, 70), TvUiKit.dp(ctx, 96)));

            LinearLayout infoCol = new LinearLayout(ctx);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            infoLp.leftMargin = TvUiKit.dp(ctx, 13);

            TextView titleTv = new TextView(ctx);
            titleTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            infoCol.addView(titleTv);

            TextView epTv = new TextView(ctx);
            epTv.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
            epTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            epTv.setSingleLine(true);
            epTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams epLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            epLp.topMargin = TvUiKit.dp(ctx, 4);
            infoCol.addView(epTv, epLp);

            FrameLayout track = new FrameLayout(ctx);
            track.setBackground(TvUiKit.roundedRect(Color.parseColor("#2A3244"), TvUiKit.dp(ctx, 2), 0, 0));
            View fill = new View(ctx);
            fill.setBackground(TvUiKit.roundedRect(TvUiKit.COLOR_ACCENT, TvUiKit.dp(ctx, 2), 0, 0));
            track.addView(fill, new FrameLayout.LayoutParams(TvUiKit.dp(ctx, 4), ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(ctx, 4));
            trLp.topMargin = TvUiKit.dp(ctx, 10);
            infoCol.addView(track, trLp);

            TextView metaTv = new TextView(ctx);
            metaTv.setTextColor(TvUiKit.COLOR_ACCENT_BRIGHT);
            metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            metaTv.setSingleLine(true);
            metaTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams mtLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mtLp.topMargin = TvUiKit.dp(ctx, 7);
            infoCol.addView(metaTv, mtLp);

            card.addView(infoCol, infoLp);
            wrapper.addView(card, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            // Dedicated focusable trash button beside the card for effortless D-pad deletion
            MobileUiKit.PlayerIconView delBtn = buildCircularActionIcon(
                    ctx, MobileUiKit.PlayerIconView.ICON_TRASH, 15.5f);
            delBtn.setIconColor(TvUiKit.COLOR_TEXT_MUTED);
            delBtn.setContentDescription("删除播放记录");
            applyStatefulTvFocusStyle(
                    delBtn,
                    TvUiKit.COLOR_BG_CARD,
                    Color.parseColor("#38FF453A"),
                    TvUiKit.COLOR_BORDER_SUBTLE,
                    Color.WHITE,
                    18f,
                    1.08f
            );
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                    TvUiKit.dp(ctx, 36), TvUiKit.dp(ctx, 36));
            dLp.leftMargin = TvUiKit.dp(ctx, 8);
            wrapper.addView(delBtn, dLp);

            return new HistVH(wrapper, card, imgOut[0], monoOut[0], badgeOut[0],
                    titleTv, epTv, track, fill, metaTv, delBtn);
        }

        @Override
        public void onBindViewHolder(@NonNull final HistVH holder, int position) {
            final WatchHistoryEntry entry = mHistoryItems.get(position);
            String title = entry.getDisplayTitle();
            String shortEp = MobileProfilePanel.extractShortEpisodeLabel(entry.episodeTitle, entry.episodeIndex);
            holder.titleTv.setText(title);
            holder.monoTv.setText(title.isEmpty() ? "影" : title.substring(0, 1));
            holder.epTv.setText(shortEp + (!TextUtils.isEmpty(entry.sourceName) ? (" · " + entry.sourceName) : ""));

            int pct = Math.round(entry.getProgressFraction() * 100f);
            holder.badgeTv.setText(pct > 0 ? ("已看 " + pct + "%") : "续播");
            holder.badgeTv.setBackground(TvUiKit.roundedRect(
                    Color.parseColor("#CC0A84FF"), TvUiKit.dp(TvLibraryActivity.this, 5), 0, 0));

            String posStr = MobileUserStore.formatDuration(entry.positionMs);
            String durStr = entry.durationMs > 0 ? (" / " + MobileUserStore.formatDuration(entry.durationMs)) : "";
            String rel = MobileUserStore.formatRelativeTime(entry.updatedAt);
            holder.metaTv.setText("上次看到 " + posStr + durStr + (!TextUtils.isEmpty(rel) ? (" · " + rel) : ""));

            final float frac = Math.max(0.03f, pct / 100f);
            int w = holder.progressTrack.getWidth();
            if (w > 0) {
                ViewGroup.LayoutParams lp = holder.progressFill.getLayoutParams();
                lp.width = Math.max(TvUiKit.dp(TvLibraryActivity.this, 4), Math.round(w * frac));
                holder.progressFill.setLayoutParams(lp);
            } else {
                holder.progressTrack.post(new Runnable() {
                    @Override
                    public void run() {
                        int tw = holder.progressTrack.getWidth();
                        if (tw > 0) {
                            ViewGroup.LayoutParams lp = holder.progressFill.getLayoutParams();
                            lp.width = Math.max(TvUiKit.dp(TvLibraryActivity.this, 4), Math.round(tw * frac));
                            holder.progressFill.setLayoutParams(lp);
                        }
                    }
                });
            }

            loadPosterIfChanged(entry.getPosterUrl(), holder.posterImg);

            holder.card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    TvVodEpisode.playSaved(
                            TvLibraryActivity.this,
                            entry.vodItem,
                            entry.site,
                            entry.sourceName,
                            entry.sourceIndex,
                            entry.episodeIndex,
                            entry.episodeTitle,
                            entry.episodeUrl
                    );
                }
            });

            holder.deleteBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mUserStore.removeWatchHistory(entry.dramaKey);
                    Toast.makeText(TvLibraryActivity.this, "已移除播放记录", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @Override
        public int getItemCount() {
            return mHistoryItems.size();
        }

        final class HistVH extends RecyclerView.ViewHolder {
            final View card;
            final ImageView posterImg;
            final TextView monoTv;
            final TextView badgeTv;
            final TextView titleTv;
            final TextView epTv;
            final FrameLayout progressTrack;
            final View progressFill;
            final TextView metaTv;
            final MobileUiKit.PlayerIconView deleteBtn;

            HistVH(View root, View card, ImageView posterImg, TextView monoTv, TextView badgeTv,
                   TextView titleTv, TextView epTv, FrameLayout progressTrack, View progressFill,
                   TextView metaTv, MobileUiKit.PlayerIconView deleteBtn) {
                super(root);
                this.card = card;
                this.posterImg = posterImg;
                this.monoTv = monoTv;
                this.badgeTv = badgeTv;
                this.titleTv = titleTv;
                this.epTv = epTv;
                this.progressTrack = progressTrack;
                this.progressFill = progressFill;
                this.metaTv = metaTv;
                this.deleteBtn = deleteBtn;
            }
        }
    }

    // ==================== 2. Favorites Adapter ====================

    private final class FavoritesAdapter extends RecyclerView.Adapter<FavoritesAdapter.FavVH> {

        FavoritesAdapter() {
            setHasStableIds(true);
        }

        @Override
        public long getItemId(int position) {
            return mFavoriteItems.get(position).dramaKey.hashCode();
        }

        @NonNull
        @Override
        public FavVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            LinearLayout wrapper = new LinearLayout(ctx);
            wrapper.setOrientation(LinearLayout.HORIZONTAL);
            wrapper.setGravity(Gravity.CENTER_VERTICAL);
            wrapper.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            RecyclerView.LayoutParams rootLp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            int m = TvUiKit.dp(ctx, 6);
            rootLp.setMargins(m, m, m, m);
            wrapper.setLayoutParams(rootLp);

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(TvUiKit.dp(ctx, 11), TvUiKit.dp(ctx, 11),
                    TvUiKit.dp(ctx, 12), TvUiKit.dp(ctx, 11));
            TvUiKit.bindTvFocusStyle(
                    card,
                    TvUiKit.COLOR_BG_CARD,
                    TvUiKit.COLOR_BG_CARD_ELEVATED,
                    TvUiKit.COLOR_BORDER_SUBTLE,
                    Color.WHITE,
                    12f,
                    1.02f
            );

            ImageView[] imgOut = new ImageView[1];
            TextView[] monoOut = new TextView[1];
            TextView[] badgeOut = new TextView[1];
            FrameLayout posterBox = buildPosterBox(ctx, imgOut, monoOut, badgeOut);
            card.addView(posterBox, new LinearLayout.LayoutParams(TvUiKit.dp(ctx, 70), TvUiKit.dp(ctx, 96)));

            LinearLayout infoCol = new LinearLayout(ctx);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            infoLp.leftMargin = TvUiKit.dp(ctx, 13);

            TextView titleTv = new TextView(ctx);
            titleTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            infoCol.addView(titleTv);

            TextView metaTv = new TextView(ctx);
            metaTv.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
            metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            metaTv.setSingleLine(true);
            metaTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mLp.topMargin = TvUiKit.dp(ctx, 5);
            infoCol.addView(metaTv, mLp);

            TextView subTv = new TextView(ctx);
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.topMargin = TvUiKit.dp(ctx, 10);
            infoCol.addView(subTv, sLp);

            card.addView(infoCol, infoLp);
            wrapper.addView(card, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            MobileUiKit.PlayerIconView delBtn = buildCircularActionIcon(
                    ctx, MobileUiKit.PlayerIconView.ICON_TRASH, 15.5f);
            delBtn.setIconColor(TvUiKit.COLOR_TEXT_MUTED);
            delBtn.setContentDescription("取消收藏");
            applyStatefulTvFocusStyle(
                    delBtn,
                    TvUiKit.COLOR_BG_CARD,
                    Color.parseColor("#38FF453A"),
                    TvUiKit.COLOR_BORDER_SUBTLE,
                    Color.WHITE,
                    18f,
                    1.08f
            );
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                    TvUiKit.dp(ctx, 36), TvUiKit.dp(ctx, 36));
            dLp.leftMargin = TvUiKit.dp(ctx, 8);
            wrapper.addView(delBtn, dLp);

            return new FavVH(wrapper, card, imgOut[0], monoOut[0], badgeOut[0],
                    titleTv, metaTv, subTv, delBtn);
        }

        @Override
        public void onBindViewHolder(@NonNull FavVH holder, int position) {
            final FavoriteEntry entry = mFavoriteItems.get(position);
            String title = entry.getDisplayTitle();
            holder.titleTv.setText(title);
            holder.monoTv.setText(title.isEmpty() ? "影" : title.substring(0, 1));

            holder.badgeTv.setText("想看");
            holder.badgeTv.setBackground(TvUiKit.roundedRect(
                    Color.parseColor("#CCFF9F0A"), TvUiKit.dp(TvLibraryActivity.this, 5), 0, 0));

            List<String> meta = new ArrayList<>();
            if (!TextUtils.isEmpty(entry.getSiteName())) meta.add(entry.getSiteName());
            if (entry.vodItem != null && !TextUtils.isEmpty(entry.vodItem.vodRemarks)) {
                meta.add(entry.vodItem.vodRemarks);
            }
            if (entry.vodItem != null && !TextUtils.isEmpty(entry.vodItem.vodYear)) {
                meta.add(entry.vodItem.vodYear);
            }
            holder.metaTv.setText(meta.isEmpty() ? "收藏想看" : TextUtils.join(" · ", meta));

            WatchHistoryEntry hist = mUserStore.findWatchHistory(entry.dramaKey);
            int offlineCount = mDownloadManager.getCompletedCountForDrama(entry.dramaKey);
            if (hist != null) {
                String ep = MobileProfilePanel.extractShortEpisodeLabel(hist.episodeTitle, hist.episodeIndex);
                holder.subTv.setText("已看至 " + ep + " " + MobileUserStore.formatDuration(hist.positionMs)
                        + (offlineCount > 0 ? (" · 已离线 " + offlineCount + " 集") : ""));
                holder.subTv.setTextColor(TvUiKit.COLOR_ACCENT_BRIGHT);
            } else if (offlineCount > 0) {
                holder.subTv.setText("已离线 " + offlineCount + " 集 · 断网可看");
                holder.subTv.setTextColor(TvUiKit.COLOR_SUCCESS);
            } else {
                String rel = MobileUserStore.formatRelativeTime(entry.addedAt);
                holder.subTv.setText(!TextUtils.isEmpty(rel) ? ("收藏于 " + rel) : "点击打开剧集详情");
                holder.subTv.setTextColor(TvUiKit.COLOR_WARNING);
            }

            loadPosterIfChanged(entry.getPosterUrl(), holder.posterImg);

            holder.card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    VodItem targetVod = entry.vodItem != null ? entry.vodItem : new VodItem();
                    VodDetailDialog dlg = new VodDetailDialog(
                            TvLibraryActivity.this,
                            targetVod,
                            entry.site,
                            new VodDetailDialog.OnPlayEpisodeListener() {
                                @Override
                                public void onPlayEpisode(VodItem vodItem, PlaySource playSource, int episodeIndex) {
                                    TvVodEpisode.play(TvLibraryActivity.this, vodItem, entry.site, playSource, episodeIndex);
                                }
                            }
                    );
                    dlg.show();
                }
            });

            holder.deleteBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mUserStore.removeFavorite(entry.dramaKey);
                    Toast.makeText(TvLibraryActivity.this, "已取消收藏", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @Override
        public int getItemCount() {
            return mFavoriteItems.size();
        }

        final class FavVH extends RecyclerView.ViewHolder {
            final View card;
            final ImageView posterImg;
            final TextView monoTv;
            final TextView badgeTv;
            final TextView titleTv;
            final TextView metaTv;
            final TextView subTv;
            final MobileUiKit.PlayerIconView deleteBtn;

            FavVH(View root, View card, ImageView posterImg, TextView monoTv, TextView badgeTv,
                  TextView titleTv, TextView metaTv, TextView subTv, MobileUiKit.PlayerIconView deleteBtn) {
                super(root);
                this.card = card;
                this.posterImg = posterImg;
                this.monoTv = monoTv;
                this.badgeTv = badgeTv;
                this.titleTv = titleTv;
                this.metaTv = metaTv;
                this.subTv = subTv;
                this.deleteBtn = deleteBtn;
            }
        }
    }

    // ==================== 3. Downloads Adapter (Album-Grouped Expandable List) ====================

    private static final class DownloadListRow {
        static final int TYPE_ALBUM = 0;
        static final int TYPE_EPISODE = 1;

        final int type;
        final DownloadAlbumGroup album;
        final DownloadTask task;

        private DownloadListRow(int type, DownloadAlbumGroup album, DownloadTask task) {
            this.type = type;
            this.album = album;
            this.task = task;
        }

        static DownloadListRow forAlbum(DownloadAlbumGroup album) {
            return new DownloadListRow(TYPE_ALBUM, album, null);
        }

        static DownloadListRow forEpisode(DownloadTask task) {
            return new DownloadListRow(TYPE_EPISODE, null, task);
        }

        boolean isAlbum() {
            return type == TYPE_ALBUM;
        }
    }

    private final class DownloadsAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        DownloadsAdapter() {
            setHasStableIds(true);
        }

        @Override
        public int getItemViewType(int position) {
            return mDownloadRows.get(position).type;
        }

        @Override
        public long getItemId(int position) {
            DownloadListRow row = mDownloadRows.get(position);
            if (row.isAlbum()) {
                return 0x100000000L | (row.album.albumKey.hashCode() & 0xFFFFFFFFL);
            }
            return 0x200000000L | (row.task.taskId.hashCode() & 0xFFFFFFFFL);
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            if (viewType == DownloadListRow.TYPE_ALBUM) {
                return createAlbumViewHolder(parent);
            }
            return createEpisodeViewHolder(parent);
        }

        private AlbumVH createAlbumViewHolder(@NonNull ViewGroup parent) {
            Context ctx = parent.getContext();
            LinearLayout wrapper = new LinearLayout(ctx);
            wrapper.setOrientation(LinearLayout.HORIZONTAL);
            wrapper.setGravity(Gravity.CENTER_VERTICAL);
            wrapper.setClipChildren(false);
            wrapper.setClipToPadding(false);
            wrapper.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            RecyclerView.LayoutParams rootLp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            int m = TvUiKit.dp(ctx, 6);
            rootLp.setMargins(m, m, m, TvUiKit.dp(ctx, 4));
            wrapper.setLayoutParams(rootLp);

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setClipChildren(false);
            card.setClipToPadding(false);
            card.setPadding(TvUiKit.dp(ctx, 12), TvUiKit.dp(ctx, 10),
                    TvUiKit.dp(ctx, 14), TvUiKit.dp(ctx, 10));
            TvUiKit.bindTvFocusStyle(
                    card,
                    TvUiKit.COLOR_BG_CARD,
                    TvUiKit.COLOR_BG_CARD_ELEVATED,
                    TvUiKit.COLOR_BORDER_SUBTLE,
                    Color.WHITE,
                    12f,
                    1.015f
            );

            ImageView[] imgOut = new ImageView[1];
            TextView[] monoOut = new TextView[1];
            TextView[] badgeOut = new TextView[1];
            FrameLayout posterBox = buildPosterBox(ctx, imgOut, monoOut, badgeOut);
            card.addView(posterBox, new LinearLayout.LayoutParams(TvUiKit.dp(ctx, 54), TvUiKit.dp(ctx, 74)));

            LinearLayout infoCol = new LinearLayout(ctx);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            infoLp.leftMargin = TvUiKit.dp(ctx, 14);
            infoLp.rightMargin = TvUiKit.dp(ctx, 12);

            TextView titleTv = new TextView(ctx);
            titleTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            infoCol.addView(titleTv);

            TextView summaryTv = new TextView(ctx);
            summaryTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            summaryTv.setSingleLine(true);
            summaryTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sumLp.topMargin = TvUiKit.dp(ctx, 4);
            infoCol.addView(summaryTv, sumLp);

            FrameLayout progressTrack = new FrameLayout(ctx);
            progressTrack.setBackground(TvUiKit.roundedRect(Color.parseColor("#2A3244"), TvUiKit.dp(ctx, 2), 0, 0));
            View progressFill = new View(ctx);
            progressTrack.addView(progressFill, new FrameLayout.LayoutParams(
                    TvUiKit.dp(ctx, 4), ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(ctx, 4));
            ptLp.topMargin = TvUiKit.dp(ctx, 8);
            infoCol.addView(progressTrack, ptLp);

            card.addView(infoCol, infoLp);

            TextView expandChip = new TextView(ctx);
            expandChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            expandChip.setTypeface(Typeface.DEFAULT_BOLD);
            expandChip.setGravity(Gravity.CENTER);
            expandChip.setPadding(TvUiKit.dp(ctx, 12), TvUiKit.dp(ctx, 5),
                    TvUiKit.dp(ctx, 12), TvUiKit.dp(ctx, 5));
            card.addView(expandChip, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            wrapper.addView(card, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            MobileUiKit.PlayerIconView deleteBtn = buildCircularActionIcon(
                    ctx, MobileUiKit.PlayerIconView.ICON_TRASH, 17f);
            deleteBtn.setIconColor(Color.parseColor("#FF6B63"));
            deleteBtn.setContentDescription("删除整部专辑缓存");
            applyStatefulTvFocusStyle(
                    deleteBtn,
                    Color.parseColor("#1AFF453A"),
                    Color.parseColor("#4DFF453A"),
                    Color.parseColor("#40FF453A"),
                    Color.WHITE,
                    18f,
                    1.10f
            );
            LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(
                    TvUiKit.dp(ctx, 36), TvUiKit.dp(ctx, 36));
            delLp.leftMargin = TvUiKit.dp(ctx, 8);
            wrapper.addView(deleteBtn, delLp);

            return new AlbumVH(wrapper, card, imgOut[0], monoOut[0], badgeOut[0],
                    titleTv, summaryTv, progressTrack, progressFill, expandChip, deleteBtn);
        }

        private EpisodeVH createEpisodeViewHolder(@NonNull ViewGroup parent) {
            Context ctx = parent.getContext();
            LinearLayout wrapper = new LinearLayout(ctx);
            wrapper.setOrientation(LinearLayout.HORIZONTAL);
            wrapper.setGravity(Gravity.CENTER_VERTICAL);
            wrapper.setClipChildren(false);
            wrapper.setClipToPadding(false);
            wrapper.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            RecyclerView.LayoutParams rootLp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rootLp.setMargins(TvUiKit.dp(ctx, 18), TvUiKit.dp(ctx, 3),
                    TvUiKit.dp(ctx, 6), TvUiKit.dp(ctx, 4));
            wrapper.setLayoutParams(rootLp);

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setClipChildren(false);
            card.setClipToPadding(false);
            card.setPadding(TvUiKit.dp(ctx, 10), TvUiKit.dp(ctx, 9),
                    TvUiKit.dp(ctx, 12), TvUiKit.dp(ctx, 9));
            TvUiKit.bindTvFocusStyle(
                    card,
                    Color.parseColor("#161B26"),
                    TvUiKit.COLOR_BG_CARD_ELEVATED,
                    Color.parseColor("#252E40"),
                    Color.WHITE,
                    10f,
                    1.02f
            );

            View accentBar = new View(ctx);
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    TvUiKit.dp(ctx, 3), TvUiKit.dp(ctx, 34));
            card.addView(accentBar, barLp);

            MobileUiKit.PlayerIconView statusIcon = new MobileUiKit.PlayerIconView(
                    ctx, MobileUiKit.PlayerIconView.ICON_PLAY, 15f);
            statusIcon.setClickable(false);
            statusIcon.setFocusable(false);
            LinearLayout.LayoutParams siLp = new LinearLayout.LayoutParams(
                    TvUiKit.dp(ctx, 32), TvUiKit.dp(ctx, 32));
            siLp.leftMargin = TvUiKit.dp(ctx, 10);
            card.addView(statusIcon, siLp);

            LinearLayout infoCol = new LinearLayout(ctx);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            infoLp.leftMargin = TvUiKit.dp(ctx, 10);

            TextView epTv = new TextView(ctx);
            epTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
            epTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            epTv.setTypeface(Typeface.DEFAULT_BOLD);
            epTv.setSingleLine(true);
            epTv.setEllipsize(TextUtils.TruncateAt.END);
            infoCol.addView(epTv);

            FrameLayout progressTrack = new FrameLayout(ctx);
            progressTrack.setBackground(TvUiKit.roundedRect(Color.parseColor("#2A3244"), TvUiKit.dp(ctx, 2), 0, 0));
            View progressFill = new View(ctx);
            progressTrack.addView(progressFill, new FrameLayout.LayoutParams(
                    TvUiKit.dp(ctx, 4), ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(ctx, 3.5f));
            ptLp.topMargin = TvUiKit.dp(ctx, 5);
            infoCol.addView(progressTrack, ptLp);

            TextView detailTv = new TextView(ctx);
            detailTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            detailTv.setSingleLine(true);
            detailTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams dtLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dtLp.topMargin = TvUiKit.dp(ctx, 4);
            infoCol.addView(detailTv, dtLp);

            card.addView(infoCol, infoLp);
            wrapper.addView(card, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            MobileUiKit.PlayerIconView deleteBtn = buildCircularActionIcon(
                    ctx, MobileUiKit.PlayerIconView.ICON_TRASH, 15.5f);
            deleteBtn.setIconColor(Color.parseColor("#FF6B63"));
            deleteBtn.setContentDescription("删除单集缓存");
            applyStatefulTvFocusStyle(
                    deleteBtn,
                    Color.parseColor("#1AFF453A"),
                    Color.parseColor("#4DFF453A"),
                    Color.parseColor("#40FF453A"),
                    Color.WHITE,
                    16f,
                    1.10f
            );
            LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(
                    TvUiKit.dp(ctx, 32), TvUiKit.dp(ctx, 32));
            delLp.leftMargin = TvUiKit.dp(ctx, 6);
            wrapper.addView(deleteBtn, delLp);

            return new EpisodeVH(wrapper, card, accentBar, statusIcon, epTv,
                    progressTrack, progressFill, detailTv, deleteBtn);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            DownloadListRow row = mDownloadRows.get(position);
            if (row.isAlbum()) {
                bindAlbum((AlbumVH) holder, row.album);
            } else {
                bindEpisode((EpisodeVH) holder, row.task);
            }
        }

        private void bindAlbum(@NonNull final AlbumVH holder, final DownloadAlbumGroup group) {
            final boolean expanded = mExpandedDownloadAlbums.contains(group.albumKey);
            String title = !TextUtils.isEmpty(group.title) ? group.title : "离线专辑";
            holder.titleTv.setText(title);
            holder.monoTv.setText(title.isEmpty() ? "影" : title.substring(0, 1));
            loadPosterIfChanged(group.posterPathOrUrl, holder.posterImg);

            int total = group.tasks.size();
            boolean allDone = total > 0 && group.completedCount == total;
            if (allDone) {
                holder.badgeTv.setText("共" + total + "集");
                holder.badgeTv.setBackground(TvUiKit.roundedRect(
                        Color.parseColor("#CC34C759"), TvUiKit.dp(TvLibraryActivity.this, 5), 0, 0));
                holder.progressTrack.setVisibility(View.GONE);
                holder.summaryTv.setText("全部已离线 · "
                        + MobileDownloadManager.formatFileSize(group.totalDownloadedBytes));
                holder.summaryTv.setTextColor(TvUiKit.COLOR_SUCCESS);
            } else {
                String badgeText = group.activeCount > 0 ? "下载中"
                        : (group.pausedCount > 0 ? "已暂停" : (group.failedCount > 0 ? "有失败" : ("共" + total + "集")));
                int badgeBg = group.activeCount > 0 ? Color.parseColor("#CC0A84FF")
                        : (group.pausedCount > 0 ? Color.parseColor("#CCFF9F0A")
                        : (group.failedCount > 0 ? Color.parseColor("#CCFF453A") : Color.parseColor("#CC34C759")));
                holder.badgeTv.setText(badgeText);
                holder.badgeTv.setBackground(TvUiKit.roundedRect(badgeBg, TvUiKit.dp(TvLibraryActivity.this, 5), 0, 0));

                StringBuilder sb = new StringBuilder();
                if (group.completedCount > 0) sb.append("已离线 ").append(group.completedCount);
                if (group.activeCount > 0) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append("下载中 ").append(group.activeCount);
                }
                if (group.pausedCount > 0) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append("暂停 ").append(group.pausedCount);
                }
                if (group.failedCount > 0) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append("失败 ").append(group.failedCount);
                }
                if (sb.length() > 0) sb.append(" · ");
                sb.append(MobileDownloadManager.formatFileSize(group.totalDownloadedBytes));
                holder.summaryTv.setText(sb.toString());
                holder.summaryTv.setTextColor(group.activeCount > 0 ? TvUiKit.COLOR_ACCENT_BRIGHT
                        : (group.pausedCount > 0 ? TvUiKit.COLOR_WARNING : TvUiKit.COLOR_DANGER));

                holder.progressTrack.setVisibility(View.VISIBLE);
                final float fraction = Math.max(0.02f, group.aggregateProgress / 100f);
                int fillColor = group.activeCount > 0 ? TvUiKit.COLOR_ACCENT
                        : (group.pausedCount > 0 ? TvUiKit.COLOR_WARNING : TvUiKit.COLOR_DANGER);
                holder.progressFill.setBackground(TvUiKit.roundedRect(
                        fillColor, TvUiKit.dp(TvLibraryActivity.this, 2), 0, 0));
                updateProgressFillWidth(holder.progressTrack, holder.progressFill, fraction);
            }

            holder.expandChip.setText(expanded ? "收起 ▴" : "展开 ▾");
            holder.expandChip.setTextColor(expanded ? TvUiKit.COLOR_ACCENT_BRIGHT : TvUiKit.COLOR_TEXT_SECONDARY);
            holder.expandChip.setBackground(TvUiKit.roundedRect(
                    expanded ? Color.parseColor("#260A84FF") : Color.parseColor("#232836"),
                    TvUiKit.dp(TvLibraryActivity.this, 14),
                    expanded ? Color.parseColor("#6647B2FF") : Color.parseColor("#363F54"),
                    TvUiKit.dp(TvLibraryActivity.this, 1)));

            holder.card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (mExpandedDownloadAlbums.contains(group.albumKey)) {
                        mExpandedDownloadAlbums.remove(group.albumKey);
                    } else {
                        mExpandedDownloadAlbums.add(group.albumKey);
                    }
                    rebuildDownloadRows();
                    mDownloadsAdapter.notifyDataSetChanged();
                }
            });

            holder.deleteBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showTvConfirmDialog(
                            "删除专辑离线缓存",
                            "确定要删除「" + title + "」的全部 " + total + " 个剧集缓存吗？将释放 "
                                    + MobileDownloadManager.formatFileSize(group.totalDownloadedBytes) + " 空间。",
                            "确认删除",
                            new Runnable() {
                                @Override
                                public void run() {
                                    mDownloadManager.deleteAlbum(group.albumKey);
                                    Toast.makeText(TvLibraryActivity.this, "已删除「" + title + "」缓存", Toast.LENGTH_SHORT).show();
                                }
                            }
                    );
                }
            });
        }

        private void bindEpisode(@NonNull final EpisodeVH holder, final DownloadTask task) {
            String shortEp = MobileProfilePanel.extractShortEpisodeLabel(task.episodeTitle, task.episodeIndex);
            holder.epTv.setText(shortEp + (!TextUtils.isEmpty(task.sourceName) ? (" · " + task.sourceName) : ""));

            final boolean isDone = task.isLocalFileReady();
            final boolean isDownloading = task.status == MobileDownloadManager.STATUS_DOWNLOADING;
            final boolean isQueued = task.status == MobileDownloadManager.STATUS_QUEUED;
            final boolean isPaused = task.status == MobileDownloadManager.STATUS_PAUSED;
            final boolean isFailed = task.status == MobileDownloadManager.STATUS_FAILED;

            if (isDone) {
                holder.accentBar.setBackground(TvUiKit.roundedRect(
                        TvUiKit.COLOR_SUCCESS, TvUiKit.dp(TvLibraryActivity.this, 2), 0, 0));
                holder.progressTrack.setVisibility(View.GONE);
                holder.detailTv.setText("本地已缓存 · " + MobileDownloadManager.formatFileSize(task.downloadedBytes));
                holder.detailTv.setTextColor(TvUiKit.COLOR_SUCCESS);
                holder.statusIcon.setIconType(MobileUiKit.PlayerIconView.ICON_PLAY);
                holder.statusIcon.setIconColor(TvUiKit.COLOR_SUCCESS);
                holder.statusIcon.setBackground(TvUiKit.roundedRect(
                        Color.parseColor("#2434C759"), TvUiKit.dp(TvLibraryActivity.this, 16),
                        Color.parseColor("#6634C759"), TvUiKit.dp(TvLibraryActivity.this, 1)));
            } else {
                holder.progressTrack.setVisibility(View.VISIBLE);
                final float fraction = Math.max(0.02f, task.progress / 100f);
                final int fillColor = isFailed
                        ? TvUiKit.COLOR_DANGER
                        : (isPaused ? TvUiKit.COLOR_WARNING : TvUiKit.COLOR_ACCENT);
                holder.accentBar.setBackground(TvUiKit.roundedRect(
                        fillColor, TvUiKit.dp(TvLibraryActivity.this, 2), 0, 0));
                holder.progressFill.setBackground(TvUiKit.roundedRect(
                        fillColor, TvUiKit.dp(TvLibraryActivity.this, 2), 0, 0));
                updateProgressFillWidth(holder.progressTrack, holder.progressFill, fraction);

                if (isDownloading || isQueued) {
                    String progressDesc;
                    if (task.retryAttempt > 0 && !TextUtils.isEmpty(task.errorMessage)) {
                        progressDesc = task.errorMessage;
                    } else if (isQueued) {
                        progressDesc = "排队等待下载…";
                    } else if (task.totalSegments > 0) {
                        progressDesc = task.progress + "% · " + task.completedSegments + "/" + task.totalSegments
                                + " 分片 · " + MobileDownloadManager.formatFileSize(task.downloadedBytes);
                    } else if (task.totalBytes > 0) {
                        progressDesc = task.progress + "% · " + MobileDownloadManager.formatFileSize(task.downloadedBytes)
                                + " / " + MobileDownloadManager.formatFileSize(task.totalBytes);
                    } else {
                        progressDesc = task.progress + "% · 已下载 " + MobileDownloadManager.formatFileSize(task.downloadedBytes);
                    }
                    holder.detailTv.setText(progressDesc);
                    holder.detailTv.setTextColor(task.retryAttempt > 0
                            ? TvUiKit.COLOR_WARNING
                            : TvUiKit.COLOR_ACCENT_BRIGHT);
                    holder.statusIcon.setIconType(MobileUiKit.PlayerIconView.ICON_PAUSE);
                    holder.statusIcon.setIconColor(TvUiKit.COLOR_ACCENT_BRIGHT);
                    holder.statusIcon.setBackground(TvUiKit.roundedRect(
                            Color.parseColor("#240A84FF"), TvUiKit.dp(TvLibraryActivity.this, 16),
                            Color.parseColor("#6647B2FF"), TvUiKit.dp(TvLibraryActivity.this, 1)));
                } else if (isPaused) {
                    holder.detailTv.setText("已暂停 · " + task.progress + "% · "
                            + MobileDownloadManager.formatFileSize(task.downloadedBytes));
                    holder.detailTv.setTextColor(TvUiKit.COLOR_WARNING);
                    holder.statusIcon.setIconType(MobileUiKit.PlayerIconView.ICON_PLAY);
                    holder.statusIcon.setIconColor(TvUiKit.COLOR_WARNING);
                    holder.statusIcon.setBackground(TvUiKit.roundedRect(
                            Color.parseColor("#24FF9F0A"), TvUiKit.dp(TvLibraryActivity.this, 16),
                            Color.parseColor("#66FF9F0A"), TvUiKit.dp(TvLibraryActivity.this, 1)));
                } else {
                    holder.detailTv.setText(!TextUtils.isEmpty(task.errorMessage) ? task.errorMessage : "下载失败");
                    holder.detailTv.setTextColor(TvUiKit.COLOR_DANGER);
                    holder.statusIcon.setIconType(MobileUiKit.PlayerIconView.ICON_REFRESH);
                    holder.statusIcon.setIconColor(TvUiKit.COLOR_DANGER);
                    holder.statusIcon.setBackground(TvUiKit.roundedRect(
                            Color.parseColor("#24FF453A"), TvUiKit.dp(TvLibraryActivity.this, 16),
                            Color.parseColor("#66FF453A"), TvUiKit.dp(TvLibraryActivity.this, 1)));
                }
            }

            holder.card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (isDone) {
                        TvVodEpisode.playSaved(
                                TvLibraryActivity.this,
                                task.vodItem,
                                task.site,
                                task.sourceName,
                                task.sourceIndex,
                                task.episodeIndex,
                                task.episodeTitle,
                                task.rawUrl
                        );
                    } else if (isDownloading || isQueued) {
                        mDownloadManager.pauseTask(task.taskId);
                    } else {
                        MobileDownloadNotifier.requestPermissionIfNeeded(TvLibraryActivity.this);
                        mDownloadManager.resumeTask(task.taskId);
                    }
                }
            });

            holder.deleteBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mDownloadManager.deleteTask(task.taskId);
                    Toast.makeText(TvLibraryActivity.this, "已删除下载缓存", Toast.LENGTH_SHORT).show();
                }
            });
        }

        private void updateProgressFillWidth(final FrameLayout track, final View fill, final float fraction) {
            int trackW = track.getWidth();
            if (trackW > 0) {
                ViewGroup.LayoutParams lp = fill.getLayoutParams();
                lp.width = Math.max(TvUiKit.dp(TvLibraryActivity.this, 4), Math.round(trackW * fraction));
                fill.setLayoutParams(lp);
            } else {
                track.post(new Runnable() {
                    @Override
                    public void run() {
                        int w = track.getWidth();
                        if (w > 0) {
                            ViewGroup.LayoutParams lp = fill.getLayoutParams();
                            lp.width = Math.max(TvUiKit.dp(TvLibraryActivity.this, 4), Math.round(w * fraction));
                            fill.setLayoutParams(lp);
                        }
                    }
                });
            }
        }

        @Override
        public int getItemCount() {
            return mDownloadRows.size();
        }

        final class AlbumVH extends RecyclerView.ViewHolder {
            final View card;
            final ImageView posterImg;
            final TextView monoTv;
            final TextView badgeTv;
            final TextView titleTv;
            final TextView summaryTv;
            final FrameLayout progressTrack;
            final View progressFill;
            final TextView expandChip;
            final MobileUiKit.PlayerIconView deleteBtn;

            AlbumVH(View root, View card, ImageView posterImg, TextView monoTv, TextView badgeTv,
                    TextView titleTv, TextView summaryTv, FrameLayout progressTrack, View progressFill,
                    TextView expandChip, MobileUiKit.PlayerIconView deleteBtn) {
                super(root);
                this.card = card;
                this.posterImg = posterImg;
                this.monoTv = monoTv;
                this.badgeTv = badgeTv;
                this.titleTv = titleTv;
                this.summaryTv = summaryTv;
                this.progressTrack = progressTrack;
                this.progressFill = progressFill;
                this.expandChip = expandChip;
                this.deleteBtn = deleteBtn;
            }
        }

        final class EpisodeVH extends RecyclerView.ViewHolder {
            final View card;
            final View accentBar;
            final MobileUiKit.PlayerIconView statusIcon;
            final TextView epTv;
            final FrameLayout progressTrack;
            final View progressFill;
            final TextView detailTv;
            final MobileUiKit.PlayerIconView deleteBtn;

            EpisodeVH(View root, View card, View accentBar, MobileUiKit.PlayerIconView statusIcon,
                      TextView epTv, FrameLayout progressTrack, View progressFill,
                      TextView detailTv, MobileUiKit.PlayerIconView deleteBtn) {
                super(root);
                this.card = card;
                this.accentBar = accentBar;
                this.statusIcon = statusIcon;
                this.epTv = epTv;
                this.progressTrack = progressTrack;
                this.progressFill = progressFill;
                this.detailTv = detailTv;
                this.deleteBtn = deleteBtn;
            }
        }
    }

    // ==================== Single-View Adapter for ConcatAdapter ====================

    private static final class SingleViewAdapter extends RecyclerView.Adapter<SingleViewAdapter.SingleVH> {
        private final View mView;

        SingleViewAdapter(View view) {
            mView = view;
            setHasStableIds(true);
        }

        @Override
        public long getItemId(int position) {
            return 1L;
        }

        @NonNull
        @Override
        public SingleVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            FrameLayout container = new FrameLayout(parent.getContext());
            container.setClipChildren(false);
            container.setClipToPadding(false);
            container.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new SingleVH(container);
        }

        @Override
        public void onBindViewHolder(@NonNull SingleVH holder, int position) {
            if (mView.getParent() != holder.container) {
                if (mView.getParent() instanceof ViewGroup) {
                    ((ViewGroup) mView.getParent()).removeView(mView);
                }
                holder.container.removeAllViews();
                holder.container.addView(mView, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }

        @Override
        public int getItemCount() {
            return 1;
        }

        static final class SingleVH extends RecyclerView.ViewHolder {
            final FrameLayout container;

            SingleVH(FrameLayout container) {
                super(container);
                this.container = container;
            }
        }
    }
}
