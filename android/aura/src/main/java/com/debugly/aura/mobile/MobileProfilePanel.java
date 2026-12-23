package com.debugly.aura.mobile;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.debugly.aura.mobile.MobileDownloadManager.DownloadAlbumGroup;
import com.debugly.aura.mobile.MobileDownloadManager.DownloadTask;
import com.debugly.aura.mobile.MobileUserStore.FavoriteEntry;
import com.debugly.aura.mobile.MobileUserStore.WatchHistoryEntry;
import com.debugly.aura.remote.PairedDeviceStore;
import com.debugly.aura.tv.source.TVBoxSourceManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Personal Center view displayed in the mobile "我的" tab.
 * Presents Watch History (播放记录), Favorites (收藏), and Download Management (下载管理)
 * in Aura's OLED dark design language.
 */
public final class MobileProfilePanel extends LinearLayout {

    public static final int SECTION_HISTORY = 0;
    public static final int SECTION_FAVORITES = 1;
    public static final int SECTION_DOWNLOADS = 2;

    public interface ActionListener {
        void onResumeWatchHistory(WatchHistoryEntry entry);
        void onOpenFavorite(FavoriteEntry entry);
        void onOpenDownload(DownloadTask task);
        void onOpenConfigScreen();
        void onOpenRemoteControl();
    }

    private final Activity mActivity;
    private final ActionListener mListener;

    private LinearLayout mHeaderContainer;
    private TextView mRemoteControlLabel;
    private TextView mSourceManageLabel;
    private LinearLayout mTopScrollHeader;
    private LinearLayout mMetricsRow;
    private final LinearLayout[] mMetricCards = new LinearLayout[3];
    private final MobileUiKit.PlayerIconView[] mMetricIcons = new MobileUiKit.PlayerIconView[3];
    private final TextView[] mMetricCounts = new TextView[3];
    private final TextView[] mMetricLabels = new TextView[3];

    private LinearLayout mSectionHeaderRow;
    private TextView mSectionTitleTv;
    private TextView mSectionSubTv;
    private LinearLayout mSectionActionBtn;
    private TextView mSectionActionLabel;

    private RecyclerView mRecyclerView;
    private GridLayoutManager mGridLayoutManager;
    private ConcatAdapter mConcatAdapter;
    private SingleViewAdapter mHeaderAdapter;
    private SingleViewAdapter mEmptyAdapter;
    private RecyclerView.Adapter<?> mActiveContentAdapter;
    private HistoryAdapter mHistoryAdapter;
    private FavoritesAdapter mFavoritesAdapter;
    private DownloadsAdapter mDownloadsAdapter;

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

    private int mInsetLeft = 0;
    private int mInsetTop = 0;
    private int mInsetRight = 0;

    public MobileProfilePanel(Activity activity, ActionListener listener) {
        super(activity);
        mActivity = activity;
        mListener = listener;
        setOrientation(VERTICAL);
        setBackgroundColor(MobileUiKit.COLOR_BG_CANVAS);
        buildUI();
        refreshData();
    }

    public void setActiveSection(int section) {
        if (section < SECTION_HISTORY || section > SECTION_DOWNLOADS) {
            return;
        }
        mActiveSection = section;
        updateMetricCardStyles();
        refreshSectionView();
    }

    public int getActiveSection() {
        return mActiveSection;
    }

    public void applyInsetsAndOrientation(int left, int top, int right) {
        mInsetLeft = left;
        mInsetTop = top;
        mInsetRight = right;
        boolean land = MobileUiKit.isLandscape(mActivity);

        if (mHeaderContainer != null) {
            int padH = MobileUiKit.dp(mActivity, land ? 16 : 14);
            int padTop = MobileUiKit.dp(mActivity, land ? 6 : 10);
            int padBottom = MobileUiKit.dp(mActivity, land ? 8 : 10);
            mHeaderContainer.setPadding(left + padH, top + padTop, right + padH, padBottom);
        }
        if (mMetricsRow != null) {
            int innerPadH = MobileUiKit.dp(mActivity, 4);
            mMetricsRow.setPadding(innerPadH, MobileUiKit.dp(mActivity, land ? 8 : 12),
                    innerPadH, MobileUiKit.dp(mActivity, 4));
        }
        if (mSectionHeaderRow != null) {
            int innerPadH = MobileUiKit.dp(mActivity, 4);
            mSectionHeaderRow.setPadding(innerPadH, MobileUiKit.dp(mActivity, 10),
                    innerPadH, MobileUiKit.dp(mActivity, 6));
        }
        if (mRecyclerView != null) {
            int padH = MobileUiKit.dp(mActivity, land ? 12 : 10);
            mRecyclerView.setPadding(left + padH, 0,
                    right + padH, MobileUiKit.dp(mActivity, 18));
        }
        if (mGridLayoutManager != null) {
            int span = (land || MobileUiKit.screenWidthDp(mActivity) >= 640) ? 2 : 1;
            if (mGridLayoutManager.getSpanCount() != span) {
                mGridLayoutManager.setSpanCount(span);
            }
        }
    }

    public void refreshData() {
        MobileUserStore store = MobileUserStore.getInstance(mActivity);
        MobileDownloadManager dm = MobileDownloadManager.getInstance(mActivity);
        mHistoryItems.clear();
        mHistoryItems.addAll(store.getWatchHistory());
        mFavoriteItems.clear();
        mFavoriteItems.addAll(store.getFavorites());
        mDownloadItems.clear();
        mDownloadItems.addAll(dm.getAllTasks());
        rebuildDownloadRows();

        mMetricCounts[SECTION_HISTORY].setText(String.valueOf(mHistoryItems.size()));
        mMetricCounts[SECTION_FAVORITES].setText(String.valueOf(mFavoriteItems.size()));
        mMetricCounts[SECTION_DOWNLOADS].setText(String.valueOf(mDownloadItems.size()));
        if (mRemoteControlLabel != null) {
            int paired = PairedDeviceStore.getInstance(mActivity).count();
            mRemoteControlLabel.setText(paired > 0 ? ("远程控制 (" + paired + ")") : "远程控制");
        }
        if (mSourceManageLabel != null) {
            int activeSources = TVBoxSourceManager.getInstance(mActivity).getActiveSubscriptionUrls().size();
            mSourceManageLabel.setText(activeSources > 0 ? ("源管理 (" + activeSources + ")") : "源管理");
        }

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

    private void buildUI() {
        Context ctx = mActivity;
        boolean land = MobileUiKit.isLandscape(ctx);

        // 1. Top Header Bar
        mHeaderContainer = new LinearLayout(ctx);
        mHeaderContainer.setOrientation(HORIZONTAL);
        mHeaderContainer.setGravity(Gravity.CENTER_VERTICAL);
        mHeaderContainer.setBackgroundColor(MobileUiKit.COLOR_BG_SURFACE);
        mHeaderContainer.setPadding(
                MobileUiKit.dp(ctx, 14),
                MobileUiKit.getStatusBarHeight(ctx) + MobileUiKit.dp(ctx, 10),
                MobileUiKit.dp(ctx, 14),
                MobileUiKit.dp(ctx, 10)
        );

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(VERTICAL);

        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(ctx);
        titleTv.setText("个人中心");
        titleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleRow.addView(titleTv);
        titleCol.addView(titleRow);

        mHeaderContainer.addView(titleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Remote Control entry button
        LinearLayout remoteBtn = new LinearLayout(ctx);
        remoteBtn.setOrientation(HORIZONTAL);
        remoteBtn.setGravity(Gravity.CENTER_VERTICAL);
        remoteBtn.setClickable(true);
        remoteBtn.setContentDescription("远程控制");
        remoteBtn.setPadding(MobileUiKit.dp(ctx, 10), MobileUiKit.dp(ctx, 7),
                MobileUiKit.dp(ctx, 11), MobileUiKit.dp(ctx, 7));
        remoteBtn.setBackground(MobileUiKit.rippleRounded(
                MobileUiKit.COLOR_BG_ELEVATED,
                MobileUiKit.dp(ctx, 18),
                Color.parseColor("#4422D3EE"),
                MobileUiKit.dp(ctx, 1)
        ));

        MobileUiKit.PlayerIconView castIcon = new MobileUiKit.PlayerIconView(
                ctx, MobileUiKit.PlayerIconView.ICON_CAST, 16f);
        castIcon.setIconColor(MobileUiKit.COLOR_LIVE_CYAN);
        castIcon.setClickable(false);
        castIcon.setFocusable(false);
        castIcon.setBackground(null);
        remoteBtn.addView(castIcon, new LinearLayout.LayoutParams(
                MobileUiKit.dp(ctx, 18), MobileUiKit.dp(ctx, 18)));

        mRemoteControlLabel = new TextView(ctx);
        mRemoteControlLabel.setText("远程控制");
        mRemoteControlLabel.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        mRemoteControlLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mRemoteControlLabel.setTypeface(Typeface.DEFAULT_BOLD);
        mRemoteControlLabel.setSingleLine(true);
        LinearLayout.LayoutParams rcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rcLp.leftMargin = MobileUiKit.dp(ctx, 5);
        remoteBtn.addView(mRemoteControlLabel, rcLp);

        remoteBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mListener != null) {
                    mListener.onOpenRemoteControl();
                }
            }
        });
        LinearLayout.LayoutParams remoteBtnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, MobileUiKit.dp(ctx, 36));
        remoteBtnLp.rightMargin = MobileUiKit.dp(ctx, 8);
        mHeaderContainer.addView(remoteBtn, remoteBtnLp);

        LinearLayout sourceManageBtn = new LinearLayout(ctx);
        sourceManageBtn.setOrientation(HORIZONTAL);
        sourceManageBtn.setGravity(Gravity.CENTER_VERTICAL);
        sourceManageBtn.setClickable(true);
        sourceManageBtn.setContentDescription("源管理");
        sourceManageBtn.setPadding(MobileUiKit.dp(ctx, 11), MobileUiKit.dp(ctx, 7),
                MobileUiKit.dp(ctx, 12), MobileUiKit.dp(ctx, 7));
        sourceManageBtn.setBackground(MobileUiKit.rippleRounded(
                MobileUiKit.COLOR_BG_ELEVATED,
                MobileUiKit.dp(ctx, 18),
                MobileUiKit.COLOR_BORDER_SUBTLE,
                MobileUiKit.dp(ctx, 1)
        ));

        MobileUiKit.PlayerIconView srcIcon = new MobileUiKit.PlayerIconView(
                ctx, MobileUiKit.PlayerIconView.ICON_SOURCES, 16f);
        srcIcon.setIconColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
        srcIcon.setClickable(false);
        srcIcon.setFocusable(false);
        srcIcon.setBackground(null);
        sourceManageBtn.addView(srcIcon, new LinearLayout.LayoutParams(
                MobileUiKit.dp(ctx, 18), MobileUiKit.dp(ctx, 18)));

        mSourceManageLabel = new TextView(ctx);
        mSourceManageLabel.setText("源管理");
        mSourceManageLabel.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        mSourceManageLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mSourceManageLabel.setTypeface(Typeface.DEFAULT_BOLD);
        mSourceManageLabel.setSingleLine(true);
        LinearLayout.LayoutParams smLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        smLp.leftMargin = MobileUiKit.dp(ctx, 5);
        sourceManageBtn.addView(mSourceManageLabel, smLp);

        sourceManageBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mListener != null) {
                    mListener.onOpenConfigScreen();
                }
            }
        });
        mHeaderContainer.addView(sourceManageBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, MobileUiKit.dp(ctx, 36)));
        addView(mHeaderContainer, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Hairline divider
        View headerDiv = new View(ctx);
        headerDiv.setBackgroundColor(MobileUiKit.COLOR_DIVIDER);
        addView(headerDiv, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(ctx, 1)));

        // 2. Unified scrollable header (Metric-Tab Cards + Active Section Header)
        mTopScrollHeader = new LinearLayout(ctx);
        mTopScrollHeader.setOrientation(VERTICAL);

        // Three Interactive Metric-Tab Cards (播放记录 / 收藏 / 下载管理)
        mMetricsRow = new LinearLayout(ctx);
        mMetricsRow.setOrientation(HORIZONTAL);
        int innerPadH = MobileUiKit.dp(ctx, 4);
        mMetricsRow.setPadding(innerPadH, MobileUiKit.dp(ctx, 12),
                innerPadH, MobileUiKit.dp(ctx, 4));

        int[] iconTypes = new int[]{
                MobileUiKit.PlayerIconView.ICON_HISTORY,
                MobileUiKit.PlayerIconView.ICON_FAVORITE_FILLED,
                MobileUiKit.PlayerIconView.ICON_DOWNLOAD
        };
        int[] accentColors = new int[]{
                MobileUiKit.COLOR_ACCENT_BRIGHT,
                MobileUiKit.COLOR_WARNING,
                MobileUiKit.COLOR_SUCCESS
        };
        String[] labels = new String[]{"播放记录", "我的收藏", "下载管理"};

        for (int i = 0; i < 3; i++) {
            final int section = i;
            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setClickable(true);
            card.setPadding(MobileUiKit.dp(ctx, 8), MobileUiKit.dp(ctx, 12),
                    MobileUiKit.dp(ctx, 8), MobileUiKit.dp(ctx, 11));

            LinearLayout topIconCount = new LinearLayout(ctx);
            topIconCount.setOrientation(HORIZONTAL);
            topIconCount.setGravity(Gravity.CENTER);

            MobileUiKit.PlayerIconView iconView = new MobileUiKit.PlayerIconView(ctx, iconTypes[i], 18f);
            iconView.setIconColor(accentColors[i]);
            iconView.setClickable(false);
            iconView.setFocusable(false);
            iconView.setBackground(null);
            topIconCount.addView(iconView, new LinearLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 22), MobileUiKit.dp(ctx, 22)));

            TextView countTv = new TextView(ctx);
            countTv.setText("0");
            countTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
            countTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
            countTv.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.leftMargin = MobileUiKit.dp(ctx, 5);
            topIconCount.addView(countTv, cLp);

            card.addView(topIconCount, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView labelTv = new TextView(ctx);
            labelTv.setText(labels[i]);
            labelTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
            labelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            labelTv.setSingleLine(true);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lLp.topMargin = MobileUiKit.dp(ctx, 4);
            card.addView(labelTv, lLp);

            card.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    setActiveSection(section);
                }
            });

            mMetricCards[i] = card;
            mMetricIcons[i] = iconView;
            mMetricCounts[i] = countTv;
            mMetricLabels[i] = labelTv;

            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                cardLp.leftMargin = MobileUiKit.dp(ctx, 9);
            }
            mMetricsRow.addView(card, cardLp);
        }
        mTopScrollHeader.addView(mMetricsRow, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Active Section Header Row
        mSectionHeaderRow = new LinearLayout(ctx);
        mSectionHeaderRow.setOrientation(HORIZONTAL);
        mSectionHeaderRow.setGravity(Gravity.CENTER_VERTICAL);
        mSectionHeaderRow.setPadding(innerPadH, MobileUiKit.dp(ctx, 10),
                innerPadH, MobileUiKit.dp(ctx, 6));

        LinearLayout secTitleCol = new LinearLayout(ctx);
        secTitleCol.setOrientation(VERTICAL);

        mSectionTitleTv = new TextView(ctx);
        mSectionTitleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        mSectionTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        mSectionTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        secTitleCol.addView(mSectionTitleTv);

        mSectionSubTv = new TextView(ctx);
        mSectionSubTv.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        mSectionSubTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = MobileUiKit.dp(ctx, 2);
        secTitleCol.addView(mSectionSubTv, subLp);

        mSectionHeaderRow.addView(secTitleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mSectionActionBtn = new LinearLayout(ctx);
        mSectionActionBtn.setOrientation(HORIZONTAL);
        mSectionActionBtn.setGravity(Gravity.CENTER_VERTICAL);
        mSectionActionBtn.setClickable(true);
        mSectionActionBtn.setPadding(MobileUiKit.dp(ctx, 10), MobileUiKit.dp(ctx, 6),
                MobileUiKit.dp(ctx, 11), MobileUiKit.dp(ctx, 6));
        mSectionActionBtn.setBackground(MobileUiKit.rippleRounded(
                Color.parseColor("#1AFF453A"),
                MobileUiKit.dp(ctx, 14),
                Color.parseColor("#44FF453A"),
                MobileUiKit.dp(ctx, 1)
        ));

        MobileUiKit.PlayerIconView clearIcon = new MobileUiKit.PlayerIconView(
                ctx, MobileUiKit.PlayerIconView.ICON_TRASH, 14f);
        clearIcon.setIconColor(MobileUiKit.COLOR_DANGER);
        clearIcon.setClickable(false);
        clearIcon.setFocusable(false);
        clearIcon.setBackground(null);
        mSectionActionBtn.addView(clearIcon, new LinearLayout.LayoutParams(
                MobileUiKit.dp(ctx, 16), MobileUiKit.dp(ctx, 16)));

        mSectionActionLabel = new TextView(ctx);
        mSectionActionLabel.setText("清空");
        mSectionActionLabel.setTextColor(MobileUiKit.COLOR_DANGER);
        mSectionActionLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mSectionActionLabel.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams salLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        salLp.leftMargin = MobileUiKit.dp(ctx, 4);
        mSectionActionBtn.addView(mSectionActionLabel, salLp);
        mSectionActionBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                onSectionActionClicked();
            }
        });
        mSectionHeaderRow.addView(mSectionActionBtn);
        mTopScrollHeader.addView(mSectionHeaderRow, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 4. Empty State View (rendered inside RecyclerView below the header when section is empty)
        mEmptyStateView = new LinearLayout(ctx);
        mEmptyStateView.setOrientation(VERTICAL);
        mEmptyStateView.setGravity(Gravity.CENTER);
        int ePadH = MobileUiKit.dp(ctx, 28);
        mEmptyStateView.setPadding(ePadH, MobileUiKit.dp(ctx, 64), ePadH, MobileUiKit.dp(ctx, 48));

        FrameLayout iconDisc = new FrameLayout(ctx);
        iconDisc.setBackground(MobileUiKit.roundedRect(
                MobileUiKit.COLOR_BG_SURFACE,
                MobileUiKit.dp(ctx, 32),
                MobileUiKit.COLOR_BORDER_SUBTLE,
                MobileUiKit.dp(ctx, 1)
        ));
        mEmptyIconView = new MobileUiKit.PlayerIconView(
                ctx, MobileUiKit.PlayerIconView.ICON_HISTORY, 26f);
        mEmptyIconView.setIconColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        mEmptyIconView.setClickable(false);
        mEmptyIconView.setFocusable(false);
        mEmptyIconView.setBackground(null);
        iconDisc.addView(mEmptyIconView, new FrameLayout.LayoutParams(
                MobileUiKit.dp(ctx, 64), MobileUiKit.dp(ctx, 64), Gravity.CENTER));
        mEmptyStateView.addView(iconDisc, new LinearLayout.LayoutParams(
                MobileUiKit.dp(ctx, 64), MobileUiKit.dp(ctx, 64)));

        mEmptyTitleTv = new TextView(ctx);
        mEmptyTitleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        mEmptyTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        mEmptyTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        mEmptyTitleTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etLp.topMargin = MobileUiKit.dp(ctx, 14);
        mEmptyStateView.addView(mEmptyTitleTv, etLp);

        mEmptySubTv = new TextView(ctx);
        mEmptySubTv.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        mEmptySubTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mEmptySubTv.setGravity(Gravity.CENTER);
        mEmptySubTv.setLineSpacing(MobileUiKit.dp(ctx, 3), 1.0f);
        mEmptySubTv.setMaxWidth(MobileUiKit.dp(ctx, 300));
        LinearLayout.LayoutParams esLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        esLp.topMargin = MobileUiKit.dp(ctx, 6);
        mEmptyStateView.addView(mEmptySubTv, esLp);

        // 5. Unified Scrollable RecyclerView (Header + Active Section Items / Empty State)
        mRecyclerView = new RecyclerView(ctx);
        mRecyclerView.setClipToPadding(false);
        int padH = MobileUiKit.dp(ctx, 10);
        mRecyclerView.setPadding(padH, 0, padH, MobileUiKit.dp(ctx, 18));
        int span = (land || MobileUiKit.screenWidthDp(ctx) >= 640) ? 2 : 1;
        mGridLayoutManager = new GridLayoutManager(ctx, span);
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
        mConcatAdapter = new ConcatAdapter(mHeaderAdapter, mActiveContentAdapter);
        mRecyclerView.setAdapter(mConcatAdapter);

        addView(mRecyclerView, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void updateMetricCardStyles() {
        int[] activeColors = new int[]{
                MobileUiKit.COLOR_ACCENT_BRIGHT,
                MobileUiKit.COLOR_WARNING,
                MobileUiKit.COLOR_SUCCESS
        };
        int[] activeBgs = new int[]{
                Color.parseColor("#1C0A84FF"),
                Color.parseColor("#1CFF9F0A"),
                Color.parseColor("#1C30D158")
        };
        int[] activeStrokes = new int[]{
                Color.parseColor("#885AC8FA"),
                Color.parseColor("#88FF9F0A"),
                Color.parseColor("#8830D158")
        };

        for (int i = 0; i < 3; i++) {
            boolean sel = (i == mActiveSection);
            mMetricCards[i].setBackground(MobileUiKit.rippleRounded(
                    sel ? activeBgs[i] : MobileUiKit.COLOR_BG_SURFACE,
                    MobileUiKit.dp(mActivity, 14),
                    sel ? activeStrokes[i] : MobileUiKit.COLOR_BORDER_SUBTLE,
                    MobileUiKit.dp(mActivity, sel ? 1.2f : 1f)
            ));
            mMetricLabels[i].setTextColor(sel ? activeColors[i] : MobileUiKit.COLOR_TEXT_SECONDARY);
            mMetricLabels[i].setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            mMetricCounts[i].setTextColor(sel ? Color.WHITE : MobileUiKit.COLOR_TEXT_PRIMARY);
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
                    ? "自动记录每部剧集的观看进度"
                    : ("共 " + mHistoryItems.size() + " 条记录 · 点击卡片即可续播"));
            mSectionActionBtn.setVisibility(mHistoryItems.isEmpty() ? GONE : VISIBLE);
            mSectionActionLabel.setText("清空记录");

            if (mHistoryItems.isEmpty()) {
                mEmptyIconView.setIconType(MobileUiKit.PlayerIconView.ICON_HISTORY);
                mEmptyIconView.setIconColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
                mEmptyTitleTv.setText("还没有播放记录");
                mEmptySubTv.setText("在首页观看任意剧集时会自动保存进度，随时从这里继续播放");
                setContentAdapter(mEmptyAdapter);
            } else {
                setContentAdapter(mHistoryAdapter);
                mHistoryAdapter.notifyDataSetChanged();
            }
        } else if (mActiveSection == SECTION_FAVORITES) {
            mSectionTitleTv.setText("我的收藏");
            mSectionSubTv.setText(mFavoriteItems.isEmpty()
                    ? "收藏想看的剧集，方便后续随时观看"
                    : ("共收藏 " + mFavoriteItems.size() + " 部想看剧集 · 点击即可播放"));
            mSectionActionBtn.setVisibility(mFavoriteItems.isEmpty() ? GONE : VISIBLE);
            mSectionActionLabel.setText("清空收藏");

            if (mFavoriteItems.isEmpty()) {
                mEmptyIconView.setIconType(MobileUiKit.PlayerIconView.ICON_FAVORITE);
                mEmptyIconView.setIconColor(MobileUiKit.COLOR_WARNING);
                mEmptyTitleTv.setText("还没有收藏剧集");
                mEmptySubTv.setText("在播放器页面点击「收藏想看」，把感兴趣的剧集保存到本地清单");
                setContentAdapter(mEmptyAdapter);
            } else {
                setContentAdapter(mFavoritesAdapter);
                mFavoritesAdapter.notifyDataSetChanged();
            }
        } else {
            MobileDownloadManager dm = MobileDownloadManager.getInstance(mActivity);
            int doneCount = dm.getCompletedCount();
            int activeCount = dm.getActiveDownloadCount();
            long totalBytes = dm.getTotalDownloadedBytes();

            mSectionTitleTv.setText("下载管理");
            if (mDownloadItems.isEmpty()) {
                mSectionSubTv.setText("本地缓存剧集，断网也可离线观看");
            } else {
                StringBuilder sub = new StringBuilder();
                sub.append("共 ").append(mDownloadAlbums.size()).append(" 部 · 已离线 ").append(doneCount).append(" 集");
                if (activeCount > 0) {
                    sub.append(" · 下载中 ").append(activeCount).append(" 集");
                }
                sub.append(" · 占用 ").append(MobileDownloadManager.formatFileSize(totalBytes));
                mSectionSubTv.setText(sub.toString());
            }
            mSectionActionBtn.setVisibility(mDownloadItems.isEmpty() ? GONE : VISIBLE);
            mSectionActionLabel.setText("清空缓存");

            if (mDownloadItems.isEmpty()) {
                mEmptyIconView.setIconType(MobileUiKit.PlayerIconView.ICON_DOWNLOAD);
                mEmptyIconView.setIconColor(MobileUiKit.COLOR_SUCCESS);
                mEmptyTitleTv.setText("暂无离线下载内容");
                mEmptySubTv.setText("在播放器页面点击「离线下载」缓存剧集，完成后播放优先走本地，断网可看");
                setContentAdapter(mEmptyAdapter);
            } else {
                setContentAdapter(mDownloadsAdapter);
                mDownloadsAdapter.notifyDataSetChanged();
            }
        }
    }

    private void onSectionActionClicked() {
        if (mActiveSection == SECTION_HISTORY && !mHistoryItems.isEmpty()) {
            showConfirmClearSheet(
                    "清空全部播放记录",
                    "确定要清空本地保存的 " + mHistoryItems.size() + " 条播放记录吗？此操作不可恢复。",
                    "确认清空",
                    new Runnable() {
                        @Override
                        public void run() {
                            MobileUserStore.getInstance(mActivity).clearWatchHistory();
                            Toast.makeText(mActivity, "已清空播放记录", Toast.LENGTH_SHORT).show();
                        }
                    }
            );
        } else if (mActiveSection == SECTION_FAVORITES && !mFavoriteItems.isEmpty()) {
            showConfirmClearSheet(
                    "清空全部想看收藏",
                    "确定要移除收藏清单中的 " + mFavoriteItems.size() + " 部剧集吗？",
                    "确认清空",
                    new Runnable() {
                        @Override
                        public void run() {
                            MobileUserStore.getInstance(mActivity).clearFavorites();
                            Toast.makeText(mActivity, "已清空收藏清单", Toast.LENGTH_SHORT).show();
                        }
                    }
            );
        } else if (mActiveSection == SECTION_DOWNLOADS && !mDownloadItems.isEmpty()) {
            long totalBytes = MobileDownloadManager.getInstance(mActivity).getTotalDownloadedBytes();
            showConfirmClearSheet(
                    "清空全部离线缓存",
                    "确定要删除全部 " + mDownloadItems.size() + " 个下载任务及本地视频文件吗？将释放约 "
                            + MobileDownloadManager.formatFileSize(totalBytes) + " 存储空间。",
                    "确认删除",
                    new Runnable() {
                        @Override
                        public void run() {
                            MobileDownloadManager.getInstance(mActivity).clearAllDownloads();
                            Toast.makeText(mActivity, "已清空离线缓存", Toast.LENGTH_SHORT).show();
                        }
                    }
            );
        }
    }

    private void showConfirmClearSheet(String titleText, String descText, String confirmText, final Runnable onConfirm) {
        LinearLayout content = new LinearLayout(mActivity);
        content.setOrientation(VERTICAL);
        int pad = MobileUiKit.dp(mActivity, 18);
        content.setPadding(pad, MobileUiKit.dp(mActivity, 6), pad, MobileUiKit.dp(mActivity, 22));

        TextView title = new TextView(mActivity);
        title.setText(titleText);
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(title);

        TextView desc = new TextView(mActivity);
        desc.setText(descText);
        desc.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        desc.setLineSpacing(MobileUiKit.dp(mActivity, 3), 1.0f);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = MobileUiKit.dp(mActivity, 8);
        content.addView(desc, dLp);

        LinearLayout btnRow = new LinearLayout(mActivity);
        btnRow.setOrientation(HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = MobileUiKit.dp(mActivity, 18);

        final Dialog[] dlgRef = new Dialog[1];

        TextView cancelBtn = MobileUiKit.makePillButton(mActivity, "取消", false);
        cancelBtn.setPadding(0, MobileUiKit.dp(mActivity, 11), 0, MobileUiKit.dp(mActivity, 11));
        cancelBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
            }
        });
        btnRow.addView(cancelBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView confirmBtn = MobileUiKit.makePillButton(mActivity, confirmText, true);
        confirmBtn.setPadding(0, MobileUiKit.dp(mActivity, 11), 0, MobileUiKit.dp(mActivity, 11));
        confirmBtn.setBackground(MobileUiKit.rippleRounded(
                MobileUiKit.COLOR_DANGER,
                MobileUiKit.dp(mActivity, 18),
                Color.parseColor("#88FF6961"),
                MobileUiKit.dp(mActivity, 1)
        ));
        confirmBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                if (onConfirm != null) onConfirm.run();
            }
        });
        LinearLayout.LayoutParams cfLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cfLp.leftMargin = MobileUiKit.dp(mActivity, 10);
        btnRow.addView(confirmBtn, cfLp);

        content.addView(btnRow, brLp);

        dlgRef[0] = MobileUiKit.createBottomSheetDialog(mActivity, content, 0.45f);
        dlgRef[0].show();
    }

    // ==================== Watch History Card Adapter ====================

    private final class HistoryAdapter extends RecyclerView.Adapter<HistoryAdapter.HistoryVH> {

        @NonNull
        @Override
        public HistoryVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setClickable(true);
            int pad = MobileUiKit.dp(ctx, 10);
            card.setPadding(pad, pad, pad, pad);
            card.setBackground(MobileUiKit.rippleRounded(
                    MobileUiKit.COLOR_BG_SURFACE,
                    MobileUiKit.dp(ctx, 14),
                    MobileUiKit.COLOR_BORDER_SUBTLE,
                    MobileUiKit.dp(ctx, 1)
            ));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            int m = MobileUiKit.dp(ctx, 4);
            lp.setMargins(m, m, m, MobileUiKit.dp(ctx, 6));
            card.setLayoutParams(lp);

            // Left 2:3 Poster Thumbnail with Play Overlay
            FrameLayout posterBox = new FrameLayout(ctx);
            posterBox.setBackground(MobileUiKit.roundedRect(
                    MobileUiKit.COLOR_BG_ELEVATED,
                    MobileUiKit.dp(ctx, 9),
                    MobileUiKit.COLOR_BORDER_SUBTLE,
                    MobileUiKit.dp(ctx, 0.8f)
            ));
            MobileUiKit.clipToRoundedRect(posterBox, MobileUiKit.dp(ctx, 9));

            TextView monogram = new TextView(ctx);
            monogram.setTextColor(Color.parseColor("#3E4A66"));
            monogram.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
            monogram.setTypeface(Typeface.DEFAULT_BOLD);
            monogram.setGravity(Gravity.CENTER);
            posterBox.addView(monogram, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            ImageView posterImg = new ImageView(ctx);
            posterImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            posterBox.addView(posterImg, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // Subtle dark scrim + center play ring
            View playDisc = new View(ctx);
            playDisc.setBackground(MobileUiKit.roundedRect(
                    Color.parseColor("#880B0D12"),
                    MobileUiKit.dp(ctx, 15),
                    Color.parseColor("#66FFFFFF"),
                    MobileUiKit.dp(ctx, 1)
            ));
            posterBox.addView(playDisc, new FrameLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 30), MobileUiKit.dp(ctx, 30), Gravity.CENTER));

            MobileUiKit.PlayerIconView playIcon = new MobileUiKit.PlayerIconView(
                    ctx, MobileUiKit.PlayerIconView.ICON_PLAY, 13f);
            playIcon.setIconColor(Color.WHITE);
            playIcon.setClickable(false);
            playIcon.setFocusable(false);
            playIcon.setBackground(null);
            posterBox.addView(playIcon, new FrameLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 28), MobileUiKit.dp(ctx, 28), Gravity.CENTER));

            card.addView(posterBox, new LinearLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 64), MobileUiKit.dp(ctx, 92)));

            // Center Info Column
            LinearLayout infoCol = new LinearLayout(ctx);
            infoCol.setOrientation(VERTICAL);
            LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            infoLp.leftMargin = MobileUiKit.dp(ctx, 12);
            infoLp.rightMargin = MobileUiKit.dp(ctx, 4);

            LinearLayout topRow = new LinearLayout(ctx);
            topRow.setOrientation(HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView titleTv = new TextView(ctx);
            titleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            topRow.addView(titleTv, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            MobileUiKit.PlayerIconView deleteBtn = new MobileUiKit.PlayerIconView(
                    ctx, MobileUiKit.PlayerIconView.ICON_TRASH, 15f);
            deleteBtn.setIconColor(MobileUiKit.COLOR_TEXT_MUTED);
            deleteBtn.setContentDescription("删除记录");
            topRow.addView(deleteBtn, new LinearLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 30), MobileUiKit.dp(ctx, 30)));
            infoCol.addView(topRow);

            TextView episodeTv = new TextView(ctx);
            episodeTv.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
            episodeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            episodeTv.setTypeface(Typeface.DEFAULT_BOLD);
            episodeTv.setSingleLine(true);
            episodeTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams epLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            epLp.topMargin = MobileUiKit.dp(ctx, 2);
            infoCol.addView(episodeTv, epLp);

            // Slim progress bar
            FrameLayout progressTrack = new FrameLayout(ctx);
            progressTrack.setBackground(MobileUiKit.roundedRect(
                    Color.parseColor("#232B3E"), MobileUiKit.dp(ctx, 2), 0, 0));
            View progressFill = new View(ctx);
            progressFill.setBackground(MobileUiKit.roundedRect(
                    MobileUiKit.COLOR_ACCENT, MobileUiKit.dp(ctx, 2), 0, 0));
            progressTrack.addView(progressFill, new FrameLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(ctx, 3.5f));
            ptLp.topMargin = MobileUiKit.dp(ctx, 8);
            infoCol.addView(progressTrack, ptLp);

            // Bottom meta + Resume pill
            LinearLayout bottomRow = new LinearLayout(ctx);
            bottomRow.setOrientation(HORIZONTAL);
            bottomRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            brLp.topMargin = MobileUiKit.dp(ctx, 8);

            TextView metaTv = new TextView(ctx);
            metaTv.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
            metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            metaTv.setSingleLine(true);
            metaTv.setEllipsize(TextUtils.TruncateAt.END);
            bottomRow.addView(metaTv, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView resumePill = MobileUiKit.makeTag(ctx, "继续播放", MobileUiKit.COLOR_ACCENT_BRIGHT);
            resumePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            resumePill.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams rpLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rpLp.leftMargin = MobileUiKit.dp(ctx, 8);
            bottomRow.addView(resumePill, rpLp);

            infoCol.addView(bottomRow, brLp);
            card.addView(infoCol, infoLp);

            return new HistoryVH(card, posterImg, monogram, titleTv, episodeTv,
                    progressTrack, progressFill, metaTv, resumePill, deleteBtn);
        }

        @Override
        public void onBindViewHolder(@NonNull final HistoryVH holder, int position) {
            final WatchHistoryEntry entry = mHistoryItems.get(position);
            String title = entry.getDisplayTitle();
            holder.titleTv.setText(title);
            holder.monogramTv.setText(title.isEmpty() ? "影" : title.substring(0, 1));

            // Episode & position text
            String shortEp = extractShortEpisodeLabel(entry.episodeTitle, entry.episodeIndex);
            String posSummary;
            if (entry.isNearlyFinished()) {
                posSummary = shortEp + " · 已看完";
                holder.resumePill.setText("重新观看");
            } else if (entry.positionMs > 1000L && entry.durationMs > 0L) {
                posSummary = "看到 " + shortEp + " · "
                        + MobileUserStore.formatDuration(entry.positionMs)
                        + " / " + MobileUserStore.formatDuration(entry.durationMs);
                holder.resumePill.setText("继续播放");
            } else if (entry.positionMs > 1000L) {
                posSummary = "看到 " + shortEp + " · " + MobileUserStore.formatDuration(entry.positionMs);
                holder.resumePill.setText("继续播放");
            } else {
                posSummary = "上次观看 " + shortEp;
                holder.resumePill.setText("继续播放");
            }
            holder.episodeTv.setText(posSummary);

            // Progress bar fraction
            final float fraction = entry.durationMs > 0L
                    ? Math.max(0.03f, entry.getProgressFraction())
                    : 0f;
            holder.progressTrack.setVisibility(entry.durationMs > 0L ? VISIBLE : GONE);
            if (entry.durationMs > 0L) {
                int trackW = holder.progressTrack.getWidth();
                if (trackW > 0) {
                    ViewGroup.LayoutParams lp = holder.progressFill.getLayoutParams();
                    lp.width = Math.max(MobileUiKit.dp(mActivity, 4), Math.round(trackW * fraction));
                    holder.progressFill.setLayoutParams(lp);
                } else {
                    holder.progressTrack.post(new Runnable() {
                        @Override
                        public void run() {
                            int w = holder.progressTrack.getWidth();
                            if (w > 0) {
                                ViewGroup.LayoutParams lp = holder.progressFill.getLayoutParams();
                                lp.width = Math.max(MobileUiKit.dp(mActivity, 4), Math.round(w * fraction));
                                holder.progressFill.setLayoutParams(lp);
                            }
                        }
                    });
                }
            }

            List<String> metaParts = new ArrayList<>();
            String relTime = MobileUserStore.formatRelativeTime(entry.updatedAt);
            if (!TextUtils.isEmpty(relTime)) metaParts.add(relTime);
            if (!TextUtils.isEmpty(entry.sourceName)) metaParts.add(entry.sourceName);
            String siteName = entry.getSiteName();
            if (!TextUtils.isEmpty(siteName)) metaParts.add(siteName);
            holder.metaTv.setText(TextUtils.join(" · ", metaParts));

            loadPosterIfChanged(entry.getPosterUrl(), holder.posterImg);

            holder.itemView.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (mListener != null) {
                        mListener.onResumeWatchHistory(entry);
                    }
                }
            });

            holder.deleteBtn.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    MobileUserStore.getInstance(mActivity).removeWatchHistory(entry.dramaKey);
                }
            });
        }

        @Override
        public int getItemCount() {
            return mHistoryItems.size();
        }

        class HistoryVH extends RecyclerView.ViewHolder {
            final ImageView posterImg;
            final TextView monogramTv;
            final TextView titleTv;
            final TextView episodeTv;
            final FrameLayout progressTrack;
            final View progressFill;
            final TextView metaTv;
            final TextView resumePill;
            final MobileUiKit.PlayerIconView deleteBtn;

            HistoryVH(View itemView,
                      ImageView posterImg,
                      TextView monogramTv,
                      TextView titleTv,
                      TextView episodeTv,
                      FrameLayout progressTrack,
                      View progressFill,
                      TextView metaTv,
                      TextView resumePill,
                      MobileUiKit.PlayerIconView deleteBtn) {
                super(itemView);
                this.posterImg = posterImg;
                this.monogramTv = monogramTv;
                this.titleTv = titleTv;
                this.episodeTv = episodeTv;
                this.progressTrack = progressTrack;
                this.progressFill = progressFill;
                this.metaTv = metaTv;
                this.resumePill = resumePill;
                this.deleteBtn = deleteBtn;
            }
        }
    }

    // ==================== Favorites Card Adapter ====================

    private final class FavoritesAdapter extends RecyclerView.Adapter<FavoritesAdapter.FavVH> {

        @NonNull
        @Override
        public FavVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setClickable(true);
            int pad = MobileUiKit.dp(ctx, 10);
            card.setPadding(pad, pad, pad, pad);
            card.setBackground(MobileUiKit.rippleRounded(
                    MobileUiKit.COLOR_BG_SURFACE,
                    MobileUiKit.dp(ctx, 14),
                    MobileUiKit.COLOR_BORDER_SUBTLE,
                    MobileUiKit.dp(ctx, 1)
            ));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            int m = MobileUiKit.dp(ctx, 4);
            lp.setMargins(m, m, m, MobileUiKit.dp(ctx, 6));
            card.setLayoutParams(lp);

            // Left 2:3 Poster with "想看" pill badge
            FrameLayout posterBox = new FrameLayout(ctx);
            posterBox.setBackground(MobileUiKit.roundedRect(
                    MobileUiKit.COLOR_BG_ELEVATED,
                    MobileUiKit.dp(ctx, 9),
                    MobileUiKit.COLOR_BORDER_SUBTLE,
                    MobileUiKit.dp(ctx, 0.8f)
            ));
            MobileUiKit.clipToRoundedRect(posterBox, MobileUiKit.dp(ctx, 9));

            TextView monogram = new TextView(ctx);
            monogram.setTextColor(Color.parseColor("#3E4A66"));
            monogram.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
            monogram.setTypeface(Typeface.DEFAULT_BOLD);
            monogram.setGravity(Gravity.CENTER);
            posterBox.addView(monogram, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            ImageView posterImg = new ImageView(ctx);
            posterImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            posterBox.addView(posterImg, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            TextView wantTag = new TextView(ctx);
            wantTag.setText("想看");
            wantTag.setTextColor(Color.WHITE);
            wantTag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
            wantTag.setTypeface(Typeface.DEFAULT_BOLD);
            wantTag.setPadding(MobileUiKit.dp(ctx, 6), MobileUiKit.dp(ctx, 2),
                    MobileUiKit.dp(ctx, 6), MobileUiKit.dp(ctx, 2));
            wantTag.setBackground(MobileUiKit.roundedRect(
                    Color.parseColor("#CCFF9F0A"),
                    MobileUiKit.dp(ctx, 5), 0, 0));
            FrameLayout.LayoutParams wtLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.START);
            wtLp.leftMargin = MobileUiKit.dp(ctx, 4);
            wtLp.topMargin = MobileUiKit.dp(ctx, 4);
            posterBox.addView(wantTag, wtLp);

            card.addView(posterBox, new LinearLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 64), MobileUiKit.dp(ctx, 92)));

            // Info Column
            LinearLayout infoCol = new LinearLayout(ctx);
            infoCol.setOrientation(VERTICAL);
            LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            infoLp.leftMargin = MobileUiKit.dp(ctx, 12);
            infoLp.rightMargin = MobileUiKit.dp(ctx, 4);

            LinearLayout topRow = new LinearLayout(ctx);
            topRow.setOrientation(HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView titleTv = new TextView(ctx);
            titleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            topRow.addView(titleTv, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            MobileUiKit.PlayerIconView unfavBtn = new MobileUiKit.PlayerIconView(
                    ctx, MobileUiKit.PlayerIconView.ICON_FAVORITE_FILLED, 16f);
            unfavBtn.setIconColor(MobileUiKit.COLOR_WARNING);
            unfavBtn.setContentDescription("取消收藏");
            topRow.addView(unfavBtn, new LinearLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 30), MobileUiKit.dp(ctx, 30)));
            infoCol.addView(topRow);

            TextView metaSummaryTv = new TextView(ctx);
            metaSummaryTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
            metaSummaryTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            metaSummaryTv.setSingleLine(true);
            metaSummaryTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams msLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            msLp.topMargin = MobileUiKit.dp(ctx, 3);
            infoCol.addView(metaSummaryTv, msLp);

            TextView statusTv = new TextView(ctx);
            statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            statusTv.setTypeface(Typeface.DEFAULT_BOLD);
            statusTv.setSingleLine(true);
            statusTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stLp.topMargin = MobileUiKit.dp(ctx, 5);
            infoCol.addView(statusTv, stLp);

            LinearLayout bottomRow = new LinearLayout(ctx);
            bottomRow.setOrientation(HORIZONTAL);
            bottomRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            brLp.topMargin = MobileUiKit.dp(ctx, 7);

            TextView footerMetaTv = new TextView(ctx);
            footerMetaTv.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
            footerMetaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            footerMetaTv.setSingleLine(true);
            footerMetaTv.setEllipsize(TextUtils.TruncateAt.END);
            bottomRow.addView(footerMetaTv, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView watchPill = MobileUiKit.makeTag(ctx, "立即观看", MobileUiKit.COLOR_WARNING);
            watchPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            watchPill.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams wpLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wpLp.leftMargin = MobileUiKit.dp(ctx, 8);
            bottomRow.addView(watchPill, wpLp);

            infoCol.addView(bottomRow, brLp);
            card.addView(infoCol, infoLp);

            return new FavVH(card, posterImg, monogram, titleTv, metaSummaryTv,
                    statusTv, footerMetaTv, watchPill, unfavBtn);
        }

        @Override
        public void onBindViewHolder(@NonNull FavVH holder, int position) {
            final FavoriteEntry entry = mFavoriteItems.get(position);
            String title = entry.getDisplayTitle();
            holder.titleTv.setText(title);
            holder.monogramTv.setText(title.isEmpty() ? "影" : title.substring(0, 1));

            String meta = entry.getMetaSummary();
            holder.metaSummaryTv.setText(!TextUtils.isEmpty(meta) ? meta : "影视剧集");

            WatchHistoryEntry hist = MobileUserStore.getInstance(mActivity).findWatchHistory(entry.dramaKey);
            if (hist != null) {
                String epLabel = extractShortEpisodeLabel(hist.episodeTitle, hist.episodeIndex);
                holder.statusTv.setText("已看到 " + epLabel
                        + (hist.positionMs > 1000L ? (" · " + MobileUserStore.formatDuration(hist.positionMs)) : ""));
                holder.statusTv.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
                holder.watchPill.setText("继续观看");
            } else {
                holder.statusTv.setText("待观看 · 已加入想看清单");
                holder.statusTv.setTextColor(MobileUiKit.COLOR_WARNING);
                holder.watchPill.setText("立即观看");
            }

            List<String> footerParts = new ArrayList<>();
            String relTime = MobileUserStore.formatRelativeTime(entry.addedAt);
            if (!TextUtils.isEmpty(relTime)) footerParts.add("收藏于 " + relTime);
            String siteName = entry.getSiteName();
            if (!TextUtils.isEmpty(siteName)) footerParts.add(siteName);
            holder.footerMetaTv.setText(TextUtils.join(" · ", footerParts));

            loadPosterIfChanged(entry.getPosterUrl(), holder.posterImg);

            holder.itemView.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (mListener != null) {
                        mListener.onOpenFavorite(entry);
                    }
                }
            });

            holder.unfavBtn.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    MobileUserStore.getInstance(mActivity).removeFavorite(entry.dramaKey);
                    Toast.makeText(mActivity, "已取消收藏", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @Override
        public int getItemCount() {
            return mFavoriteItems.size();
        }

        class FavVH extends RecyclerView.ViewHolder {
            final ImageView posterImg;
            final TextView monogramTv;
            final TextView titleTv;
            final TextView metaSummaryTv;
            final TextView statusTv;
            final TextView footerMetaTv;
            final TextView watchPill;
            final MobileUiKit.PlayerIconView unfavBtn;

            FavVH(View itemView,
                  ImageView posterImg,
                  TextView monogramTv,
                  TextView titleTv,
                  TextView metaSummaryTv,
                  TextView statusTv,
                  TextView footerMetaTv,
                  TextView watchPill,
                  MobileUiKit.PlayerIconView unfavBtn) {
                super(itemView);
                this.posterImg = posterImg;
                this.monogramTv = monogramTv;
                this.titleTv = titleTv;
                this.metaSummaryTv = metaSummaryTv;
                this.statusTv = statusTv;
                this.footerMetaTv = footerMetaTv;
                this.watchPill = watchPill;
                this.unfavBtn = unfavBtn;
            }
        }
    }

    // ==================== Downloads Management Card Adapter (Album-Grouped Expandable) ====================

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

        @Override
        public int getItemViewType(int position) {
            return mDownloadRows.get(position).type;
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

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setClickable(true);
            int pad = MobileUiKit.dp(ctx, 10);
            card.setPadding(pad, pad, pad, pad);
            card.setBackground(MobileUiKit.rippleRounded(
                    MobileUiKit.COLOR_BG_SURFACE,
                    MobileUiKit.dp(ctx, 14),
                    MobileUiKit.COLOR_BORDER_SUBTLE,
                    MobileUiKit.dp(ctx, 1)
            ));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            int m = MobileUiKit.dp(ctx, 4);
            lp.setMargins(m, m, m, MobileUiKit.dp(ctx, 5));
            card.setLayoutParams(lp);

            // Left 2:3 Poster Thumbnail with Status Corner Tag
            FrameLayout posterBox = new FrameLayout(ctx);
            posterBox.setBackground(MobileUiKit.roundedRect(
                    MobileUiKit.COLOR_BG_ELEVATED,
                    MobileUiKit.dp(ctx, 9),
                    MobileUiKit.COLOR_BORDER_SUBTLE,
                    MobileUiKit.dp(ctx, 0.8f)
            ));
            MobileUiKit.clipToRoundedRect(posterBox, MobileUiKit.dp(ctx, 9));

            TextView monogram = new TextView(ctx);
            monogram.setTextColor(Color.parseColor("#3E4A66"));
            monogram.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
            monogram.setTypeface(Typeface.DEFAULT_BOLD);
            monogram.setGravity(Gravity.CENTER);
            posterBox.addView(monogram, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            ImageView posterImg = new ImageView(ctx);
            posterImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            posterBox.addView(posterImg, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            TextView statusCorner = new TextView(ctx);
            statusCorner.setTextColor(Color.WHITE);
            statusCorner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
            statusCorner.setTypeface(Typeface.DEFAULT_BOLD);
            statusCorner.setPadding(MobileUiKit.dp(ctx, 5), MobileUiKit.dp(ctx, 1.5f),
                    MobileUiKit.dp(ctx, 5), MobileUiKit.dp(ctx, 1.5f));
            FrameLayout.LayoutParams scLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.START);
            scLp.leftMargin = MobileUiKit.dp(ctx, 4);
            scLp.topMargin = MobileUiKit.dp(ctx, 4);
            posterBox.addView(statusCorner, scLp);

            card.addView(posterBox, new LinearLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 54), MobileUiKit.dp(ctx, 76)));

            // Info Column
            LinearLayout infoCol = new LinearLayout(ctx);
            infoCol.setOrientation(VERTICAL);
            LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            infoLp.leftMargin = MobileUiKit.dp(ctx, 12);
            infoLp.rightMargin = MobileUiKit.dp(ctx, 6);

            TextView titleTv = new TextView(ctx);
            titleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            infoCol.addView(titleTv);

            TextView summaryTv = new TextView(ctx);
            summaryTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            summaryTv.setSingleLine(true);
            summaryTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sumLp.topMargin = MobileUiKit.dp(ctx, 4);
            infoCol.addView(summaryTv, sumLp);

            FrameLayout progressTrack = new FrameLayout(ctx);
            progressTrack.setBackground(MobileUiKit.roundedRect(
                    Color.parseColor("#232B3E"), MobileUiKit.dp(ctx, 2), 0, 0));
            View progressFill = new View(ctx);
            progressFill.setBackground(MobileUiKit.roundedRect(
                    MobileUiKit.COLOR_ACCENT, MobileUiKit.dp(ctx, 2), 0, 0));
            progressTrack.addView(progressFill, new FrameLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(ctx, 3.5f));
            ptLp.topMargin = MobileUiKit.dp(ctx, 8);
            infoCol.addView(progressTrack, ptLp);

            card.addView(infoCol, infoLp);

            MobileUiKit.PlayerIconView chevronIcon = new MobileUiKit.PlayerIconView(
                    ctx, MobileUiKit.PlayerIconView.ICON_CHEVRON_RIGHT, 15f);
            chevronIcon.setIconColor(MobileUiKit.COLOR_TEXT_SECONDARY);
            chevronIcon.setClickable(false);
            chevronIcon.setFocusable(false);
            chevronIcon.setBackground(null);
            card.addView(chevronIcon, new LinearLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 26), MobileUiKit.dp(ctx, 26)));

            MobileUiKit.PlayerIconView deleteBtn = new MobileUiKit.PlayerIconView(
                    ctx, MobileUiKit.PlayerIconView.ICON_TRASH, 16.5f);
            deleteBtn.setIconColor(Color.parseColor("#FF6B63"));
            deleteBtn.setBackground(MobileUiKit.rippleRounded(
                    Color.parseColor("#1AFF453A"), MobileUiKit.dp(ctx, 17),
                    Color.parseColor("#40FF453A"), MobileUiKit.dp(ctx, 1)));
            deleteBtn.setContentDescription("删除整部专辑缓存");
            LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 34), MobileUiKit.dp(ctx, 34));
            delLp.leftMargin = MobileUiKit.dp(ctx, 6);
            card.addView(deleteBtn, delLp);

            return new AlbumVH(card, posterImg, monogram, statusCorner, titleTv,
                    summaryTv, progressTrack, progressFill, chevronIcon, deleteBtn);
        }

        private EpisodeVH createEpisodeViewHolder(@NonNull ViewGroup parent) {
            Context ctx = parent.getContext();

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setClickable(true);
            card.setPadding(MobileUiKit.dp(ctx, 10), MobileUiKit.dp(ctx, 9),
                    MobileUiKit.dp(ctx, 10), MobileUiKit.dp(ctx, 9));
            card.setBackground(MobileUiKit.rippleRounded(
                    Color.parseColor("#141923"),
                    MobileUiKit.dp(ctx, 11),
                    Color.parseColor("#242D3F"),
                    MobileUiKit.dp(ctx, 0.8f)
            ));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(MobileUiKit.dp(ctx, 18), MobileUiKit.dp(ctx, 2),
                    MobileUiKit.dp(ctx, 4), MobileUiKit.dp(ctx, 5));
            card.setLayoutParams(lp);

            View accentBar = new View(ctx);
            card.addView(accentBar, new LinearLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 3), MobileUiKit.dp(ctx, 32)));

            LinearLayout infoCol = new LinearLayout(ctx);
            infoCol.setOrientation(VERTICAL);
            LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            infoLp.leftMargin = MobileUiKit.dp(ctx, 10);
            infoLp.rightMargin = MobileUiKit.dp(ctx, 6);

            TextView epTv = new TextView(ctx);
            epTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
            epTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            epTv.setTypeface(Typeface.DEFAULT_BOLD);
            epTv.setSingleLine(true);
            epTv.setEllipsize(TextUtils.TruncateAt.END);
            infoCol.addView(epTv);

            FrameLayout progressTrack = new FrameLayout(ctx);
            progressTrack.setBackground(MobileUiKit.roundedRect(
                    Color.parseColor("#232B3E"), MobileUiKit.dp(ctx, 2), 0, 0));
            View progressFill = new View(ctx);
            progressFill.setBackground(MobileUiKit.roundedRect(
                    MobileUiKit.COLOR_ACCENT, MobileUiKit.dp(ctx, 2), 0, 0));
            progressTrack.addView(progressFill, new FrameLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(ctx, 3f));
            ptLp.topMargin = MobileUiKit.dp(ctx, 5);
            infoCol.addView(progressTrack, ptLp);

            TextView detailTv = new TextView(ctx);
            detailTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            detailTv.setSingleLine(true);
            detailTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams dtLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dtLp.topMargin = MobileUiKit.dp(ctx, 3);
            infoCol.addView(detailTv, dtLp);

            card.addView(infoCol, infoLp);

            MobileUiKit.PlayerIconView statusIconBtn = new MobileUiKit.PlayerIconView(
                    ctx, MobileUiKit.PlayerIconView.ICON_PLAY, 15f);
            LinearLayout.LayoutParams siLp = new LinearLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 32), MobileUiKit.dp(ctx, 32));
            siLp.leftMargin = MobileUiKit.dp(ctx, 4);
            card.addView(statusIconBtn, siLp);

            MobileUiKit.PlayerIconView deleteBtn = new MobileUiKit.PlayerIconView(
                    ctx, MobileUiKit.PlayerIconView.ICON_TRASH, 15.5f);
            deleteBtn.setIconColor(Color.parseColor("#FF6B63"));
            deleteBtn.setBackground(MobileUiKit.rippleRounded(
                    Color.parseColor("#1AFF453A"), MobileUiKit.dp(ctx, 16),
                    Color.parseColor("#40FF453A"), MobileUiKit.dp(ctx, 1)));
            deleteBtn.setContentDescription("删除下载");
            LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(
                    MobileUiKit.dp(ctx, 32), MobileUiKit.dp(ctx, 32));
            delLp.leftMargin = MobileUiKit.dp(ctx, 6);
            card.addView(deleteBtn, delLp);

            return new EpisodeVH(card, accentBar, epTv, progressTrack, progressFill,
                    detailTv, statusIconBtn, deleteBtn);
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
            final String title = !TextUtils.isEmpty(group.title) ? group.title : "离线专辑";
            final int total = group.tasks.size();
            holder.titleTv.setText(title);
            holder.monogramTv.setText(title.isEmpty() ? "影" : title.substring(0, 1));
            loadPosterIfChanged(group.posterPathOrUrl, holder.posterImg);

            boolean allDone = total > 0 && group.completedCount == total;
            if (allDone) {
                holder.statusCorner.setText("共" + total + "集");
                holder.statusCorner.setBackground(MobileUiKit.roundedRect(
                        Color.parseColor("#CC30D158"), MobileUiKit.dp(mActivity, 5), 0, 0));
                holder.progressTrack.setVisibility(GONE);
                holder.summaryTv.setText("全部已离线 · "
                        + MobileDownloadManager.formatFileSize(group.totalDownloadedBytes));
                holder.summaryTv.setTextColor(MobileUiKit.COLOR_SUCCESS);
            } else {
                String badgeText = group.activeCount > 0 ? "下载中"
                        : (group.pausedCount > 0 ? "暂停" : (group.failedCount > 0 ? "失败" : ("共" + total + "集")));
                int badgeBg = group.activeCount > 0 ? Color.parseColor("#CC0A84FF")
                        : (group.pausedCount > 0 ? Color.parseColor("#CCFF9F0A")
                        : (group.failedCount > 0 ? Color.parseColor("#CCFF453A") : Color.parseColor("#CC30D158")));
                holder.statusCorner.setText(badgeText);
                holder.statusCorner.setBackground(MobileUiKit.roundedRect(badgeBg, MobileUiKit.dp(mActivity, 5), 0, 0));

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
                holder.summaryTv.setTextColor(group.activeCount > 0 ? MobileUiKit.COLOR_ACCENT_BRIGHT
                        : (group.pausedCount > 0 ? MobileUiKit.COLOR_WARNING : MobileUiKit.COLOR_DANGER));

                holder.progressTrack.setVisibility(VISIBLE);
                final float fraction = Math.max(0.02f, group.aggregateProgress / 100f);
                int fillColor = group.activeCount > 0 ? MobileUiKit.COLOR_ACCENT
                        : (group.pausedCount > 0 ? MobileUiKit.COLOR_WARNING : MobileUiKit.COLOR_DANGER);
                holder.progressFill.setBackground(MobileUiKit.roundedRect(
                        fillColor, MobileUiKit.dp(mActivity, 2), 0, 0));
                updateProgressFillWidth(holder.progressTrack, holder.progressFill, fraction);
            }

            holder.chevronIcon.setRotation(expanded ? 90f : 0f);
            holder.chevronIcon.setIconColor(expanded ? MobileUiKit.COLOR_ACCENT_BRIGHT : MobileUiKit.COLOR_TEXT_SECONDARY);

            holder.itemView.setOnClickListener(new OnClickListener() {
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

            holder.deleteBtn.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    showConfirmClearSheet(
                            "删除专辑离线缓存",
                            "确定要删除「" + title + "」的全部 " + total + " 个剧集缓存吗？将释放约 "
                                    + MobileDownloadManager.formatFileSize(group.totalDownloadedBytes) + " 存储空间。",
                            "确认删除",
                            new Runnable() {
                                @Override
                                public void run() {
                                    MobileDownloadManager.getInstance(mActivity).deleteAlbum(group.albumKey);
                                    Toast.makeText(mActivity, "已删除「" + title + "」缓存", Toast.LENGTH_SHORT).show();
                                }
                            }
                    );
                }
            });
        }

        private void bindEpisode(@NonNull final EpisodeVH holder, final DownloadTask task) {
            final MobileDownloadManager dm = MobileDownloadManager.getInstance(mActivity);

            String shortEp = extractShortEpisodeLabel(task.episodeTitle, task.episodeIndex);
            holder.epTv.setText(shortEp + (!TextUtils.isEmpty(task.sourceName) ? (" · " + task.sourceName) : ""));

            final boolean isDone = task.isLocalFileReady();
            final boolean isDownloading = task.status == MobileDownloadManager.STATUS_DOWNLOADING;
            final boolean isQueued = task.status == MobileDownloadManager.STATUS_QUEUED;
            final boolean isPaused = task.status == MobileDownloadManager.STATUS_PAUSED;
            final boolean isFailed = task.status == MobileDownloadManager.STATUS_FAILED;

            if (isDone) {
                holder.accentBar.setBackground(MobileUiKit.roundedRect(
                        MobileUiKit.COLOR_SUCCESS, MobileUiKit.dp(mActivity, 2), 0, 0));
                holder.progressTrack.setVisibility(GONE);
                holder.detailTv.setText("本地已缓存 · " + MobileDownloadManager.formatFileSize(task.downloadedBytes));
                holder.detailTv.setTextColor(MobileUiKit.COLOR_SUCCESS);
                holder.statusIconBtn.setIconType(MobileUiKit.PlayerIconView.ICON_PLAY);
                holder.statusIconBtn.setIconColor(MobileUiKit.COLOR_SUCCESS);
                holder.statusIconBtn.setContentDescription("本地播放");
                holder.statusIconBtn.setBackground(MobileUiKit.rippleRounded(
                        Color.parseColor("#2430D158"), MobileUiKit.dp(mActivity, 16),
                        Color.parseColor("#6630D158"), MobileUiKit.dp(mActivity, 1)));
            } else {
                holder.progressTrack.setVisibility(VISIBLE);
                final float fraction = Math.max(0.02f, task.progress / 100f);
                final int fillColor = isFailed
                        ? MobileUiKit.COLOR_DANGER
                        : (isPaused ? MobileUiKit.COLOR_WARNING : MobileUiKit.COLOR_ACCENT);
                holder.accentBar.setBackground(MobileUiKit.roundedRect(
                        fillColor, MobileUiKit.dp(mActivity, 2), 0, 0));
                holder.progressFill.setBackground(MobileUiKit.roundedRect(
                        fillColor, MobileUiKit.dp(mActivity, 2), 0, 0));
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
                            ? MobileUiKit.COLOR_WARNING
                            : MobileUiKit.COLOR_ACCENT_BRIGHT);
                    holder.statusIconBtn.setIconType(MobileUiKit.PlayerIconView.ICON_PAUSE);
                    holder.statusIconBtn.setIconColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
                    holder.statusIconBtn.setContentDescription("暂停下载");
                    holder.statusIconBtn.setBackground(MobileUiKit.rippleRounded(
                            Color.parseColor("#240A84FF"), MobileUiKit.dp(mActivity, 16),
                            Color.parseColor("#665AC8FA"), MobileUiKit.dp(mActivity, 1)));
                } else if (isPaused) {
                    holder.detailTv.setText("已暂停 · " + task.progress + "% · "
                            + MobileDownloadManager.formatFileSize(task.downloadedBytes));
                    holder.detailTv.setTextColor(MobileUiKit.COLOR_WARNING);
                    holder.statusIconBtn.setIconType(MobileUiKit.PlayerIconView.ICON_PLAY);
                    holder.statusIconBtn.setIconColor(MobileUiKit.COLOR_WARNING);
                    holder.statusIconBtn.setContentDescription("继续下载");
                    holder.statusIconBtn.setBackground(MobileUiKit.rippleRounded(
                            Color.parseColor("#24FF9F0A"), MobileUiKit.dp(mActivity, 16),
                            Color.parseColor("#66FF9F0A"), MobileUiKit.dp(mActivity, 1)));
                } else {
                    holder.detailTv.setText(!TextUtils.isEmpty(task.errorMessage) ? task.errorMessage : "下载失败");
                    holder.detailTv.setTextColor(MobileUiKit.COLOR_DANGER);
                    holder.statusIconBtn.setIconType(MobileUiKit.PlayerIconView.ICON_REFRESH);
                    holder.statusIconBtn.setIconColor(MobileUiKit.COLOR_DANGER);
                    holder.statusIconBtn.setContentDescription("重试下载");
                    holder.statusIconBtn.setBackground(MobileUiKit.rippleRounded(
                            Color.parseColor("#24FF453A"), MobileUiKit.dp(mActivity, 16),
                            Color.parseColor("#66FF453A"), MobileUiKit.dp(mActivity, 1)));
                }
            }

            OnClickListener primaryClick = new OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (isDone) {
                        if (mListener != null) {
                            mListener.onOpenDownload(task);
                        }
                    } else if (isDownloading || isQueued) {
                        dm.pauseTask(task.taskId);
                    } else {
                        MobileDownloadNotifier.requestPermissionIfNeeded(mActivity);
                        dm.resumeTask(task.taskId);
                    }
                }
            };
            holder.itemView.setOnClickListener(isDone ? primaryClick : null);
            holder.statusIconBtn.setOnClickListener(primaryClick);

            holder.deleteBtn.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    dm.deleteTask(task.taskId);
                    Toast.makeText(mActivity, "已删除下载缓存", Toast.LENGTH_SHORT).show();
                }
            });
        }

        private void updateProgressFillWidth(final FrameLayout track, final View fill, final float fraction) {
            int trackW = track.getWidth();
            if (trackW > 0) {
                ViewGroup.LayoutParams lp = fill.getLayoutParams();
                lp.width = Math.max(MobileUiKit.dp(mActivity, 4), Math.round(trackW * fraction));
                fill.setLayoutParams(lp);
            } else {
                track.post(new Runnable() {
                    @Override
                    public void run() {
                        int w = track.getWidth();
                        if (w > 0) {
                            ViewGroup.LayoutParams lp = fill.getLayoutParams();
                            lp.width = Math.max(MobileUiKit.dp(mActivity, 4), Math.round(w * fraction));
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

        class AlbumVH extends RecyclerView.ViewHolder {
            final ImageView posterImg;
            final TextView monogramTv;
            final TextView statusCorner;
            final TextView titleTv;
            final TextView summaryTv;
            final FrameLayout progressTrack;
            final View progressFill;
            final MobileUiKit.PlayerIconView chevronIcon;
            final MobileUiKit.PlayerIconView deleteBtn;

            AlbumVH(View itemView,
                    ImageView posterImg,
                    TextView monogramTv,
                    TextView statusCorner,
                    TextView titleTv,
                    TextView summaryTv,
                    FrameLayout progressTrack,
                    View progressFill,
                    MobileUiKit.PlayerIconView chevronIcon,
                    MobileUiKit.PlayerIconView deleteBtn) {
                super(itemView);
                this.posterImg = posterImg;
                this.monogramTv = monogramTv;
                this.statusCorner = statusCorner;
                this.titleTv = titleTv;
                this.summaryTv = summaryTv;
                this.progressTrack = progressTrack;
                this.progressFill = progressFill;
                this.chevronIcon = chevronIcon;
                this.deleteBtn = deleteBtn;
            }
        }

        class EpisodeVH extends RecyclerView.ViewHolder {
            final View accentBar;
            final TextView epTv;
            final FrameLayout progressTrack;
            final View progressFill;
            final TextView detailTv;
            final MobileUiKit.PlayerIconView statusIconBtn;
            final MobileUiKit.PlayerIconView deleteBtn;

            EpisodeVH(View itemView,
                      View accentBar,
                      TextView epTv,
                      FrameLayout progressTrack,
                      View progressFill,
                      TextView detailTv,
                      MobileUiKit.PlayerIconView statusIconBtn,
                      MobileUiKit.PlayerIconView deleteBtn) {
                super(itemView);
                this.accentBar = accentBar;
                this.epTv = epTv;
                this.progressTrack = progressTrack;
                this.progressFill = progressFill;
                this.detailTv = detailTv;
                this.statusIconBtn = statusIconBtn;
                this.deleteBtn = deleteBtn;
            }
        }
    }

    private static final class SingleViewAdapter extends RecyclerView.Adapter<SingleViewAdapter.SingleVH> {
        private final View mView;

        SingleViewAdapter(View view) {
            mView = view;
        }

        @NonNull
        @Override
        public SingleVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            FrameLayout container = new FrameLayout(parent.getContext());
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

    private void loadPosterIfChanged(String posterPathOrUrl, ImageView imageView) {
        if (imageView == null) return;
        String target = posterPathOrUrl != null ? posterPathOrUrl : "";
        Object existingTag = imageView.getTag();
        if (target.equals(existingTag) && imageView.getDrawable() != null) {
            return;
        }
        TVBoxSourceManager.getInstance(mActivity).loadImage(target, imageView);
    }

    public static String extractShortEpisodeLabel(String episodeTitle, int episodeIndex) {
        if (TextUtils.isEmpty(episodeTitle)) {
            return "第 " + (episodeIndex + 1) + " 集";
        }
        int dash = episodeTitle.lastIndexOf(" - ");
        if (dash >= 0 && dash + 3 < episodeTitle.length()) {
            return episodeTitle.substring(dash + 3).trim();
        }
        return episodeTitle.trim();
    }
}
