package com.debugly.aura.tv.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.debugly.aura.mobile.MobileDownloadManager;
import com.debugly.aura.mobile.MobileDownloadManager.DownloadTask;
import com.debugly.aura.mobile.MobileProfilePanel;
import com.debugly.aura.mobile.MobileUserStore;
import com.debugly.aura.mobile.MobileUserStore.WatchHistoryEntry;
import com.debugly.aura.tv.model.TVBoxModels.PlayEpisode;
import com.debugly.aura.tv.model.TVBoxModels.PlaySource;
import com.debugly.aura.tv.model.TVBoxModels.Site;
import com.debugly.aura.tv.model.TVBoxModels.VodItem;
import com.debugly.aura.tv.source.TVBoxSourceManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Android TV Episode & Play Line Detail Dialog (1:1 port of macOS MRSourceHubDetailViewController).
 */
public class VodDetailDialog extends Dialog {

    public interface OnPlayEpisodeListener {
        void onPlayEpisode(VodItem vodItem, PlaySource playSource, int episodeIndex);
    }

    private VodItem mVodItem;
    private final Site mSite;
    private final OnPlayEpisodeListener mPlayListener;
    private int mSelectedSourceIndex = 0;

    private ImageView mPosterView;
    private TextView mTitleLabel;
    private TextView mMetaLabel;
    private TextView mDirectorLabel;
    private TextView mCastLabel;
    private TextView mSynopsisLabel;
    private TextView mPlayFirstBtn;
    private TextView mFavoriteBtn;
    private TextView mDownloadBtn;
    private LinearLayout mSourceTabContainer;
    private RecyclerView mEpisodeGrid;
    private TextView mEmptyEpisodeLabel;
    private ProgressBar mSpinner;
    private EpisodeAdapter mEpisodeAdapter;

    private final MobileDownloadManager.DownloadListener mDownloadListener =
            new MobileDownloadManager.DownloadListener() {
                @Override
                public void onDownloadsChanged() {
                    if (isShowing()) {
                        updateActionButtonsState();
                        if (mEpisodeAdapter != null) {
                            mEpisodeAdapter.notifyDataSetChanged();
                        }
                    }
                }
            };

    public VodDetailDialog(Context context, VodItem vodItem, Site site, OnPlayEpisodeListener playListener) {
        super(context, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        mVodItem = vodItem;
        mSite = site;
        mPlayListener = playListener;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        Context ctx = getContext();
        FrameLayout overlay = new FrameLayout(ctx);
        overlay.setClipChildren(false);
        overlay.setClipToPadding(false);
        overlay.setBackgroundColor(Color.parseColor("#BF07090D"));
        int padH = TvUiKit.dp(ctx, 72);
        int padV = TvUiKit.dp(ctx, 28);
        overlay.setPadding(padH, padV, padH, padV);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setBackground(TvUiKit.roundedRect(
                Color.parseColor("#161922"),
                TvUiKit.dp(ctx, 14),
                Color.parseColor("#2E374A"),
                TvUiKit.dp(ctx, 1.5f)
        ));
        int innerPad = TvUiKit.dp(ctx, 22);
        card.setPadding(innerPad, TvUiKit.dp(ctx, 18), innerPad, TvUiKit.dp(ctx, 18));

        // 1. Top Info Area: Poster on Left + Meta & Play button on Right
        LinearLayout topSection = new LinearLayout(ctx);
        topSection.setOrientation(LinearLayout.HORIZONTAL);
        topSection.setClipChildren(false);
        topSection.setClipToPadding(false);

        FrameLayout posterWrap = new FrameLayout(ctx);
        posterWrap.setBackground(TvUiKit.roundedRect(
                Color.parseColor("#232836"),
                TvUiKit.dp(ctx, 10),
                Color.parseColor("#353E54"),
                TvUiKit.dp(ctx, 1)
        ));
        mPosterView = new ImageView(ctx);
        mPosterView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        posterWrap.addView(mPosterView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        topSection.addView(posterWrap, new LinearLayout.LayoutParams(
                TvUiKit.dp(ctx, 145), TvUiKit.dp(ctx, 205)));

        // Right metadata column
        LinearLayout infoCol = new LinearLayout(ctx);
        infoCol.setOrientation(LinearLayout.VERTICAL);
        infoCol.setClipChildren(false);
        infoCol.setClipToPadding(false);
        LinearLayout.LayoutParams infoColLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        infoColLp.leftMargin = TvUiKit.dp(ctx, 20);

        LinearLayout titleBar = new LinearLayout(ctx);
        titleBar.setOrientation(LinearLayout.HORIZONTAL);
        titleBar.setGravity(Gravity.CENTER_VERTICAL);
        titleBar.setClipChildren(false);
        titleBar.setClipToPadding(false);

        mTitleLabel = new TextView(ctx);
        mTitleLabel.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        mTitleLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        mTitleLabel.setTypeface(Typeface.DEFAULT_BOLD);
        mTitleLabel.setSingleLine(true);
        mTitleLabel.setEllipsize(TextUtils.TruncateAt.END);
        titleBar.addView(mTitleLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = TvUiKit.makeActionButton(ctx, "返回", false);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        titleBar.addView(closeBtn);
        infoCol.addView(titleBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mMetaLabel = new TextView(ctx);
        mMetaLabel.setTextColor(TvUiKit.COLOR_ACCENT_BRIGHT);
        mMetaLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mMetaLabel.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = TvUiKit.dp(ctx, 6);
        infoCol.addView(mMetaLabel, metaLp);

        mDirectorLabel = new TextView(ctx);
        mDirectorLabel.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        mDirectorLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mDirectorLabel.setSingleLine(true);
        mDirectorLabel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams dirLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dirLp.topMargin = TvUiKit.dp(ctx, 5);
        infoCol.addView(mDirectorLabel, dirLp);

        mCastLabel = new TextView(ctx);
        mCastLabel.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        mCastLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mCastLabel.setMaxLines(2);
        mCastLabel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams castLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        castLp.topMargin = TvUiKit.dp(ctx, 2);
        infoCol.addView(mCastLabel, castLp);

        mSynopsisLabel = new TextView(ctx);
        mSynopsisLabel.setTextColor(Color.parseColor("#C5CEE0"));
        mSynopsisLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mSynopsisLabel.setMaxLines(3);
        mSynopsisLabel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams synLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        synLp.topMargin = TvUiKit.dp(ctx, 6);
        infoCol.addView(mSynopsisLabel, synLp);

        LinearLayout actionRow = new LinearLayout(ctx);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionRow.setClipChildren(false);
        actionRow.setClipToPadding(false);

        mPlayFirstBtn = TvUiKit.makeActionButton(ctx, "▶  立即播放", true);
        mPlayFirstBtn.setPadding(TvUiKit.dp(ctx, 20), TvUiKit.dp(ctx, 9), TvUiKit.dp(ctx, 20), TvUiKit.dp(ctx, 9));
        mPlayFirstBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                triggerPrimaryPlay();
            }
        });
        actionRow.addView(mPlayFirstBtn);

        mFavoriteBtn = TvUiKit.makeActionButton(ctx, "☆ 收藏想看", false);
        mFavoriteBtn.setPadding(TvUiKit.dp(ctx, 16), TvUiKit.dp(ctx, 9), TvUiKit.dp(ctx, 16), TvUiKit.dp(ctx, 9));
        mFavoriteBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean saved = MobileUserStore.getInstance(getContext()).toggleFavorite(
                        mVodItem, mSite, mVodItem != null ? mVodItem.vodName : "", "");
                updateActionButtonsState();
                Toast.makeText(getContext(), saved ? "已加入想看收藏" : "已取消收藏", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams favLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        favLp.leftMargin = TvUiKit.dp(ctx, 10);
        actionRow.addView(mFavoriteBtn, favLp);

        mDownloadBtn = TvUiKit.makeActionButton(ctx, "↓ 离线下载", false);
        mDownloadBtn.setPadding(TvUiKit.dp(ctx, 16), TvUiKit.dp(ctx, 9), TvUiKit.dp(ctx, 16), TvUiKit.dp(ctx, 9));
        mDownloadBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openDownloadDialog();
            }
        });
        LinearLayout.LayoutParams dlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlLp.leftMargin = TvUiKit.dp(ctx, 10);
        actionRow.addView(mDownloadBtn, dlLp);

        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        playLp.topMargin = TvUiKit.dp(ctx, 12);
        infoCol.addView(actionRow, playLp);

        topSection.addView(infoCol, infoColLp);
        card.addView(topSection, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. Divider
        View divider = new View(ctx);
        divider.setBackgroundColor(Color.parseColor("#242C3D"));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(ctx, 1));
        divLp.topMargin = TvUiKit.dp(ctx, 14);
        divLp.bottomMargin = TvUiKit.dp(ctx, 10);
        card.addView(divider, divLp);

        // 3. Play Source Switcher Header
        LinearLayout sourceHeaderRow = new LinearLayout(ctx);
        sourceHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        sourceHeaderRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView epHeader = new TextView(ctx);
        epHeader.setText("选集与线路");
        epHeader.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        epHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        epHeader.setTypeface(Typeface.DEFAULT_BOLD);
        sourceHeaderRow.addView(epHeader);

        final int srcScrollMarginPx = TvUiKit.dp(ctx, 12);
        HorizontalScrollView sourceScroll = new HorizontalScrollView(ctx) {
            @Override
            protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect rect) {
                if (rect != null) {
                    android.graphics.Rect expanded = new android.graphics.Rect(rect);
                    expanded.left = Math.max(0, expanded.left - srcScrollMarginPx);
                    expanded.right = expanded.right + srcScrollMarginPx;
                    return super.computeScrollDeltaToGetChildRectOnScreen(expanded);
                }
                return super.computeScrollDeltaToGetChildRectOnScreen(rect);
            }
        };
        sourceScroll.setHorizontalScrollBarEnabled(false);
        sourceScroll.setClipToPadding(false);
        mSourceTabContainer = new LinearLayout(ctx);
        mSourceTabContainer.setOrientation(LinearLayout.HORIZONTAL);
        mSourceTabContainer.setGravity(Gravity.CENTER_VERTICAL);
        mSourceTabContainer.setClipChildren(false);
        mSourceTabContainer.setClipToPadding(false);
        int tabPad = TvUiKit.dp(ctx, 6);
        mSourceTabContainer.setPadding(tabPad, tabPad, tabPad, tabPad);
        sourceScroll.addView(mSourceTabContainer);

        LinearLayout.LayoutParams srcScrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srcScrollLp.leftMargin = TvUiKit.dp(ctx, 8);
        sourceHeaderRow.addView(sourceScroll, srcScrollLp);
        card.addView(sourceHeaderRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 4. Episode Grid Container
        FrameLayout gridContainer = new FrameLayout(ctx);
        LinearLayout.LayoutParams gridLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        gridLp.topMargin = TvUiKit.dp(ctx, 10);

        mEpisodeGrid = new RecyclerView(ctx);
        mEpisodeGrid.setClipToPadding(false);
        int epGridPad = TvUiKit.dp(ctx, 4);
        mEpisodeGrid.setPadding(epGridPad, epGridPad, epGridPad, epGridPad);
        mEpisodeGrid.setItemAnimator(null);
        mEpisodeGrid.setLayoutManager(new GridLayoutManager(ctx, 6));
        mEpisodeAdapter = new EpisodeAdapter();
        mEpisodeGrid.setAdapter(mEpisodeAdapter);
        gridContainer.addView(mEpisodeGrid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mEmptyEpisodeLabel = new TextView(ctx);
        mEmptyEpisodeLabel.setText("暂无可播放剧集");
        mEmptyEpisodeLabel.setTextColor(TvUiKit.COLOR_TEXT_MUTED);
        mEmptyEpisodeLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mEmptyEpisodeLabel.setGravity(Gravity.CENTER);
        mEmptyEpisodeLabel.setVisibility(View.GONE);
        gridContainer.addView(mEmptyEpisodeLabel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mSpinner = new ProgressBar(ctx);
        FrameLayout.LayoutParams spinLp = new FrameLayout.LayoutParams(
                TvUiKit.dp(ctx, 36), TvUiKit.dp(ctx, 36), Gravity.CENTER);
        mSpinner.setVisibility(View.GONE);
        gridContainer.addView(mSpinner, spinLp);

        card.addView(gridContainer, gridLp);
        overlay.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(overlay);

        Window win = getWindow();
        if (win != null) {
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        }

        populateUI();
        mPlayFirstBtn.requestFocus();

        if ((mVodItem.playSources == null || mVodItem.playSources.isEmpty())
                && !TextUtils.isEmpty(mVodItem.vodId)) {
            loadFullDetail();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        MobileDownloadManager.getInstance(getContext()).addListener(mDownloadListener);
        updateActionButtonsState();
    }

    @Override
    protected void onStop() {
        MobileDownloadManager.getInstance(getContext()).removeListener(mDownloadListener);
        super.onStop();
    }

    private void loadFullDetail() {
        mSpinner.setVisibility(View.VISIBLE);
        mEmptyEpisodeLabel.setVisibility(View.GONE);
        TVBoxSourceManager.getInstance(getContext()).fetchDetailForVodId(
                mVodItem.vodId,
                mSite,
                new TVBoxSourceManager.VodDetailCallback() {
                    @Override
                    public void onResult(VodItem detail, Exception error) {
                        mSpinner.setVisibility(View.GONE);
                        if (detail != null) {
                            mVodItem = detail;
                            MobileUserStore.getInstance(getContext())
                                    .refreshFavoriteMetadataIfPresent(mVodItem, mSite);
                            populateUI();
                        } else if (mVodItem.playSources == null || mVodItem.playSources.isEmpty()) {
                            // Offline fallback: load locally downloaded episodes if network fetch failed
                            List<DownloadTask> offlineTasks = MobileDownloadManager.getInstance(getContext())
                                    .getCompletedTasksForDrama(getDramaKey());
                            if (!offlineTasks.isEmpty()) {
                                PlaySource offlineSrc = new PlaySource();
                                offlineSrc.sourceName = "离线缓存";
                                for (DownloadTask dt : offlineTasks) {
                                    PlayEpisode ep = new PlayEpisode();
                                    ep.title = MobileProfilePanel.extractShortEpisodeLabel(
                                            dt.episodeTitle, dt.episodeIndex);
                                    ep.url = dt.rawUrl;
                                    offlineSrc.episodes.add(ep);
                                }
                                mVodItem.playSources = new ArrayList<>();
                                mVodItem.playSources.add(offlineSrc);
                                populateUI();
                            } else {
                                mEmptyEpisodeLabel.setVisibility(View.VISIBLE);
                            }
                        }
                    }
                }
        );
    }

    private String getDramaKey() {
        String sampleTitle = mVodItem != null ? mVodItem.vodName : "";
        String sampleUrl = "";
        if (mVodItem != null && mVodItem.playSources != null && !mVodItem.playSources.isEmpty()) {
            PlaySource first = mVodItem.playSources.get(0);
            if (first != null && first.episodes != null && !first.episodes.isEmpty()) {
                sampleUrl = first.episodes.get(0).url;
            }
        }
        return MobileUserStore.buildDramaKey(mVodItem, mSite, sampleTitle, sampleUrl);
    }

    private Activity resolveHostActivity() {
        Context c = getContext();
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) {
                return (Activity) c;
            }
            c = ((ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    private void updateActionButtonsState() {
        if (mFavoriteBtn == null || mDownloadBtn == null) return;
        String dramaKey = getDramaKey();
        boolean isFav = MobileUserStore.getInstance(getContext()).isFavorite(dramaKey);
        mFavoriteBtn.setText(isFav ? "★ 已收藏" : "☆ 收藏想看");
        mFavoriteBtn.setTextColor(isFav ? TvUiKit.COLOR_WARNING : TvUiKit.COLOR_TEXT_PRIMARY);
        TvUiKit.bindTvFocusStyle(
                mFavoriteBtn,
                isFav ? Color.parseColor("#2BFF9F0A") : Color.parseColor("#232836"),
                isFav ? Color.parseColor("#4DFF9F0A") : Color.parseColor("#30384C"),
                isFav ? Color.parseColor("#99FF9F0A") : Color.parseColor("#363F54"),
                Color.WHITE,
                8f,
                1.04f
        );

        int doneCount = MobileDownloadManager.getInstance(getContext()).getCompletedCountForDrama(dramaKey);
        mDownloadBtn.setText(doneCount > 0 ? ("✓ 已离线 (" + doneCount + ")") : "↓ 离线下载");
        mDownloadBtn.setTextColor(doneCount > 0 ? TvUiKit.COLOR_SUCCESS : TvUiKit.COLOR_TEXT_PRIMARY);
        TvUiKit.bindTvFocusStyle(
                mDownloadBtn,
                doneCount > 0 ? Color.parseColor("#2634C759") : Color.parseColor("#232836"),
                doneCount > 0 ? Color.parseColor("#4D34C759") : Color.parseColor("#30384C"),
                doneCount > 0 ? Color.parseColor("#8834C759") : Color.parseColor("#363F54"),
                Color.WHITE,
                8f,
                1.04f
        );

        WatchHistoryEntry hist = MobileUserStore.getInstance(getContext()).findWatchHistory(dramaKey);
        if (hist != null) {
            String shortEp = MobileProfilePanel.extractShortEpisodeLabel(hist.episodeTitle, hist.episodeIndex);
            mPlayFirstBtn.setText("▶  续播 " + shortEp);
        } else {
            mPlayFirstBtn.setText("▶  立即播放");
        }
    }

    private void openDownloadDialog() {
        List<PlaySource> sources = mVodItem != null ? mVodItem.playSources : null;
        if (sources == null || mSelectedSourceIndex < 0 || mSelectedSourceIndex >= sources.size()) {
            Toast.makeText(getContext(), "暂无可下载的剧集", Toast.LENGTH_SHORT).show();
            return;
        }
        PlaySource src = sources.get(mSelectedSourceIndex);
        if (src == null || src.episodes == null || src.episodes.isEmpty()) {
            Toast.makeText(getContext(), "暂无可下载的剧集", Toast.LENGTH_SHORT).show();
            return;
        }
        Activity host = resolveHostActivity();
        if (host == null) return;
        TvDownloadEpisodesDialog dlg = new TvDownloadEpisodesDialog(
                host,
                mVodItem,
                mSite,
                src,
                mSelectedSourceIndex,
                -1,
                new TvDownloadEpisodesDialog.OnPlayLocalEpisodeListener() {
                    @Override
                    public void onPlayEpisodeIndex(int episodeIndex) {
                        triggerPlayEpisode(episodeIndex);
                    }
                }
        );
        dlg.show();
    }

    private void triggerPrimaryPlay() {
        List<PlaySource> sources = mVodItem != null ? mVodItem.playSources : null;
        if (sources == null || sources.isEmpty()) {
            return;
        }
        WatchHistoryEntry hist = MobileUserStore.getInstance(getContext()).findWatchHistory(getDramaKey());
        if (hist != null) {
            for (int sIdx = 0; sIdx < sources.size(); sIdx++) {
                PlaySource src = sources.get(sIdx);
                if (src == null || src.episodes == null) continue;
                if (!TextUtils.isEmpty(hist.sourceName) && !TextUtils.equals(hist.sourceName, src.sourceName)) {
                    continue;
                }
                for (int eIdx = 0; eIdx < src.episodes.size(); eIdx++) {
                    if (!TextUtils.isEmpty(hist.episodeUrl) && hist.episodeUrl.equals(src.episodes.get(eIdx).url)) {
                        mSelectedSourceIndex = sIdx;
                        triggerPlayEpisode(eIdx);
                        return;
                    }
                }
                if (hist.episodeIndex >= 0 && hist.episodeIndex < src.episodes.size()) {
                    mSelectedSourceIndex = sIdx;
                    triggerPlayEpisode(hist.episodeIndex);
                    return;
                }
            }
        }
        triggerPlayEpisode(0);
    }

    private void populateUI() {
        Context ctx = getContext();
        mTitleLabel.setText(!TextUtils.isEmpty(mVodItem.vodName) ? mVodItem.vodName : "未知影片");

        List<String> metaParts = new ArrayList<>();
        if (!TextUtils.isEmpty(mVodItem.typeName)) metaParts.add(mVodItem.typeName);
        if (!TextUtils.isEmpty(mVodItem.vodRemarks)) metaParts.add(mVodItem.vodRemarks);
        if (!TextUtils.isEmpty(mVodItem.vodYear)) metaParts.add(mVodItem.vodYear);
        if (!TextUtils.isEmpty(mVodItem.vodArea)) metaParts.add(mVodItem.vodArea);
        mMetaLabel.setText(metaParts.isEmpty() ? "影视详情" : TextUtils.join("  ·  ", metaParts));

        mDirectorLabel.setText("导演：" + (!TextUtils.isEmpty(mVodItem.vodDirector) ? mVodItem.vodDirector : "未知"));
        mCastLabel.setText("主演：" + (!TextUtils.isEmpty(mVodItem.vodActor) ? mVodItem.vodActor : "未知"));
        mSynopsisLabel.setText(!TextUtils.isEmpty(mVodItem.vodContent) ? mVodItem.vodContent : "暂无剧情简介");

        TVBoxSourceManager.getInstance(ctx).loadImage(mVodItem.vodPic, mPosterView);

        rebuildSourceTabs();
        rebuildEpisodes();
        updateActionButtonsState();
    }

    private void rebuildSourceTabs() {
        Context ctx = getContext();
        mSourceTabContainer.removeAllViews();
        List<PlaySource> sources = mVodItem.playSources;
        if (sources == null || sources.isEmpty()) {
            return;
        }
        if (mSelectedSourceIndex < 0 || mSelectedSourceIndex >= sources.size()) {
            mSelectedSourceIndex = 0;
        }
        for (int i = 0; i < sources.size(); i++) {
            final int idx = i;
            PlaySource src = sources.get(i);
            boolean selected = (i == mSelectedSourceIndex);
            TextView tab = TvUiKit.makeActionButton(
                    ctx,
                    src.sourceName + " (" + src.episodes.size() + ")",
                    selected
            );
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                lp.leftMargin = TvUiKit.dp(ctx, 8);
            }
            tab.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mSelectedSourceIndex = idx;
                    rebuildSourceTabs();
                    rebuildEpisodes();
                }
            });
            mSourceTabContainer.addView(tab, lp);
        }
    }

    private void rebuildEpisodes() {
        List<PlaySource> sources = mVodItem.playSources;
        boolean hasEpisodes = sources != null
                && mSelectedSourceIndex >= 0
                && mSelectedSourceIndex < sources.size()
                && !sources.get(mSelectedSourceIndex).episodes.isEmpty();

        mPlayFirstBtn.setEnabled(hasEpisodes);
        mPlayFirstBtn.setAlpha(hasEpisodes ? 1.0f : 0.45f);
        if (mDownloadBtn != null) {
            mDownloadBtn.setEnabled(hasEpisodes);
            mDownloadBtn.setAlpha(hasEpisodes ? 1.0f : 0.45f);
        }

        if (!hasEpisodes) {
            mEpisodeAdapter.setEpisodes(new ArrayList<PlayEpisode>());
            mEmptyEpisodeLabel.setVisibility(mSpinner.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            return;
        }

        mEmptyEpisodeLabel.setVisibility(View.GONE);
        mEpisodeAdapter.setEpisodes(sources.get(mSelectedSourceIndex).episodes);
    }

    private void triggerPlayEpisode(int episodeIndex) {
        List<PlaySource> sources = mVodItem.playSources;
        if (sources == null || mSelectedSourceIndex < 0 || mSelectedSourceIndex >= sources.size()) {
            return;
        }
        PlaySource src = sources.get(mSelectedSourceIndex);
        if (src.episodes.isEmpty()) {
            return;
        }
        int safeIdx = (episodeIndex >= 0 && episodeIndex < src.episodes.size()) ? episodeIndex : 0;
        dismiss();
        if (mPlayListener != null) {
            mPlayListener.onPlayEpisode(mVodItem, src, safeIdx);
        }
    }

    private class EpisodeAdapter extends RecyclerView.Adapter<EpisodeAdapter.VH> {
        private List<PlayEpisode> mEpisodes = new ArrayList<>();

        public void setEpisodes(List<PlayEpisode> episodes) {
            mEpisodes = episodes != null ? episodes : new ArrayList<PlayEpisode>();
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            TextView btn = new TextView(ctx);
            btn.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            btn.setGravity(Gravity.CENTER);
            btn.setSingleLine(true);
            btn.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            int padH = TvUiKit.dp(ctx, 10);
            int padV = TvUiKit.dp(ctx, 9);
            btn.setPadding(padH, padV, padH, padV);

            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            int m = TvUiKit.dp(ctx, 4);
            lp.setMargins(m, m, m, m);
            btn.setLayoutParams(lp);

            TvUiKit.bindTvFocusStyle(
                    btn,
                    Color.parseColor("#222736"),
                    TvUiKit.COLOR_ACCENT,
                    Color.parseColor("#323B4E"),
                    Color.WHITE,
                    7f,
                    1.05f
            );
            return new VH(btn);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            final int pos = position;
            PlayEpisode ep = mEpisodes.get(position);
            String sourceName = "";
            if (mVodItem != null && mVodItem.playSources != null
                    && mSelectedSourceIndex >= 0 && mSelectedSourceIndex < mVodItem.playSources.size()) {
                sourceName = mVodItem.playSources.get(mSelectedSourceIndex).sourceName;
            }
            String dramaKey = getDramaKey();
            String localPath = MobileDownloadManager.getInstance(getContext())
                    .getCompletedLocalPath(dramaKey, sourceName, pos, ep.title, ep.url);
            boolean isOffline = !TextUtils.isEmpty(localPath);

            WatchHistoryEntry hist = MobileUserStore.getInstance(getContext()).findWatchHistory(dramaKey);
            boolean isLastWatched = hist != null && (
                    (!TextUtils.isEmpty(ep.url) && ep.url.equals(hist.episodeUrl))
                            || (TextUtils.equals(sourceName, hist.sourceName) && hist.episodeIndex == pos)
            );

            holder.button.setText(isOffline ? ("↓ " + ep.title) : ep.title);
            holder.button.setTextColor(isOffline
                    ? TvUiKit.COLOR_SUCCESS
                    : (isLastWatched ? TvUiKit.COLOR_ACCENT_BRIGHT : TvUiKit.COLOR_TEXT_PRIMARY));
            TvUiKit.bindTvFocusStyle(
                    holder.button,
                    isOffline ? Color.parseColor("#183024")
                            : (isLastWatched ? Color.parseColor("#1B2D47") : Color.parseColor("#222736")),
                    TvUiKit.COLOR_ACCENT,
                    isOffline ? Color.parseColor("#5534C759")
                            : (isLastWatched ? Color.parseColor("#6647B2FF") : Color.parseColor("#323B4E")),
                    Color.WHITE,
                    7f,
                    1.05f
            );

            holder.button.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    triggerPlayEpisode(pos);
                }
            });
        }

        @Override
        public int getItemCount() {
            return mEpisodes.size();
        }

        class VH extends RecyclerView.ViewHolder {
            final TextView button;

            VH(TextView itemView) {
                super(itemView);
                button = itemView;
            }
        }
    }
}
