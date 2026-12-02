package com.debugly.aura.mobile;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.debugly.aura.tv.model.TVBoxModels.PlayEpisode;
import com.debugly.aura.tv.model.TVBoxModels.PlaySource;
import com.debugly.aura.tv.model.TVBoxModels.PlaylistItemMeta;
import com.debugly.aura.tv.model.TVBoxModels.Site;
import com.debugly.aura.tv.model.TVBoxModels.VodItem;
import com.debugly.aura.tv.player.AuraTvPlayerActivity;
import com.debugly.aura.tv.source.TVBoxSourceManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Dedicated mobile VOD Detail screen.
 * - Portrait: Hero poster header + full-width Play CTA + expandable synopsis + play line pills + episode grid
 * - Landscape: Adaptive 2-column split (Left: poster/meta/CTA/synopsis, Right: play lines + episode grid)
 * - Supports ascending/descending episode sort toggle
 */
public class MobileVodDetailActivity extends Activity {

    private static VodItem sPendingVodItem;
    private static Site sPendingSite;

    public static void launch(Context context, VodItem vodItem, Site site) {
        sPendingVodItem = vodItem;
        sPendingSite = site;
        Intent intent = new Intent(context, MobileVodDetailActivity.class);
        context.startActivity(intent);
    }

    private VodItem mVodItem;
    private Site mSite;
    private int mSelectedSourceIndex = 0;
    private boolean mReverseEpisodes = false;
    private boolean mSynopsisExpanded = false;
    private boolean mResolvingPlay = false;

    // UI references
    private ImageView mBackdropImg;
    private ImageView mPosterImg;
    private TextView mTopTitleTv;
    private TextView mTitleTv;
    private TextView mMetaTv;
    private TextView mDirectorTv;
    private TextView mCastTv;
    private TextView mSynopsisTv;
    private TextView mSynopsisToggleTv;
    private TextView mPlayCtaBtn;
    private TextView mSortToggleBtn;
    private TextView mEpisodeCountTv;
    private LinearLayout mSourceTabContainer;
    private RecyclerView mEpisodeGrid;
    private EpisodeAdapter mEpisodeAdapter;
    private TextView mEmptyEpisodeTv;
    private ProgressBar mDetailSpinner;
    private LinearLayout mResolvingOverlay;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        MobileUiKit.setupEdgeToEdgeBars(this, false);

        mVodItem = sPendingVodItem;
        mSite = sPendingSite;
        if (mVodItem == null) {
            finish();
            return;
        }

        buildUI();
        populateUI();

        if ((mVodItem.playSources == null || mVodItem.playSources.isEmpty())
                && !TextUtils.isEmpty(mVodItem.vodId) && mSite != null) {
            loadFullDetail();
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        MobileUiKit.setupEdgeToEdgeBars(this, false);
        buildUI();
        populateUI();
    }

    // ==================== UI Construction ====================

    private void buildUI() {
        boolean land = MobileUiKit.isLandscape(this);

        FrameLayout outerFrame = new FrameLayout(this);
        outerFrame.setBackgroundColor(MobileUiKit.COLOR_BG_CANVAS);
        outerFrame.setFitsSystemWindows(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        // 1. Top Navigation Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(MobileUiKit.COLOR_BG_SURFACE);
        topBar.setPadding(
                MobileUiKit.dp(this, 8),
                MobileUiKit.dp(this, land ? 6 : 10),
                MobileUiKit.dp(this, 14),
                MobileUiKit.dp(this, land ? 6 : 10)
        );

        TextView backBtn = new TextView(this);
        backBtn.setText("←");
        backBtn.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        backBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        backBtn.setGravity(Gravity.CENTER);
        backBtn.setPadding(MobileUiKit.dp(this, 10), MobileUiKit.dp(this, 4),
                MobileUiKit.dp(this, 10), MobileUiKit.dp(this, 4));
        backBtn.setBackground(MobileUiKit.rippleRounded(Color.TRANSPARENT, MobileUiKit.dp(this, 18), 0, 0));
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        topBar.addView(backBtn);

        mTopTitleTv = new TextView(this);
        mTopTitleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        mTopTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        mTopTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        mTopTitleTv.setSingleLine(true);
        mTopTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams ttLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ttLp.leftMargin = MobileUiKit.dp(this, 6);
        topBar.addView(mTopTitleTv, ttLp);

        root.addView(topBar);

        View topDiv = new View(this);
        topDiv.setBackgroundColor(MobileUiKit.COLOR_DIVIDER);
        root.addView(topDiv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(this, 1)));

        // 2. Adaptive Body
        View infoPane = buildInfoPane(land);
        View episodesPane = buildEpisodesPane(land);

        if (land) {
            LinearLayout split = new LinearLayout(this);
            split.setOrientation(LinearLayout.HORIZONTAL);

            ScrollView leftScroll = new ScrollView(this);
            leftScroll.setVerticalScrollBarEnabled(false);
            leftScroll.addView(infoPane);
            split.addView(leftScroll, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 0.44f));

            View vDiv = new View(this);
            vDiv.setBackgroundColor(MobileUiKit.COLOR_DIVIDER);
            split.addView(vDiv, new LinearLayout.LayoutParams(
                    MobileUiKit.dp(this, 1), ViewGroup.LayoutParams.MATCH_PARENT));

            split.addView(episodesPane, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 0.56f));

            root.addView(split, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            LinearLayout portraitBody = new LinearLayout(this);
            portraitBody.setOrientation(LinearLayout.VERTICAL);

            ScrollView topScroll = new ScrollView(this);
            topScroll.setVerticalScrollBarEnabled(false);
            topScroll.addView(infoPane);
            portraitBody.addView(topScroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            View hDiv = new View(this);
            hDiv.setBackgroundColor(MobileUiKit.COLOR_DIVIDER);
            portraitBody.addView(hDiv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(this, 1)));

            portraitBody.addView(episodesPane, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            root.addView(portraitBody, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        outerFrame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Resolving playback overlay
        mResolvingOverlay = new LinearLayout(this);
        mResolvingOverlay.setOrientation(LinearLayout.HORIZONTAL);
        mResolvingOverlay.setGravity(Gravity.CENTER);
        mResolvingOverlay.setVisibility(View.GONE);
        mResolvingOverlay.setPadding(MobileUiKit.dp(this, 20), MobileUiKit.dp(this, 14),
                MobileUiKit.dp(this, 20), MobileUiKit.dp(this, 14));
        mResolvingOverlay.setBackground(MobileUiKit.roundedRect(
                Color.parseColor("#E6131722"),
                MobileUiKit.dp(this, 14),
                MobileUiKit.COLOR_BORDER_SUBTLE,
                MobileUiKit.dp(this, 1)
        ));
        ProgressBar rPb = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        mResolvingOverlay.addView(rPb);
        TextView rTv = new TextView(this);
        rTv.setText("正在解析播放地址…");
        rTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        rTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        LinearLayout.LayoutParams rTvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rTvLp.leftMargin = MobileUiKit.dp(this, 10);
        mResolvingOverlay.addView(rTv, rTvLp);
        outerFrame.addView(mResolvingOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        setContentView(outerFrame);
    }

    private View buildInfoPane(boolean land) {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);

        // Hero Banner Frame (subtle poster backdrop + dark scrim)
        FrameLayout heroFrame = new FrameLayout(this);

        mBackdropImg = new ImageView(this);
        mBackdropImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mBackdropImg.setAlpha(0.22f);
        heroFrame.addView(mBackdropImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View scrim = new View(this);
        scrim.setBackground(MobileUiKit.verticalGradient(
                Color.parseColor("#550B0D12"),
                MobileUiKit.COLOR_BG_CANVAS,
                0f
        ));
        heroFrame.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout heroInner = new LinearLayout(this);
        heroInner.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 14);
        heroInner.setPadding(pad, MobileUiKit.dp(this, 14), pad, MobileUiKit.dp(this, 12));

        // Poster + Metadata Row
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);

        FrameLayout posterWrap = new FrameLayout(this);
        posterWrap.setBackground(MobileUiKit.roundedRect(
                MobileUiKit.COLOR_BG_ELEVATED,
                MobileUiKit.dp(this, 10),
                MobileUiKit.COLOR_BORDER_SUBTLE,
                MobileUiKit.dp(this, 1)
        ));
        MobileUiKit.clipToRoundedRect(posterWrap, MobileUiKit.dp(this, 10));

        mPosterImg = new ImageView(this);
        mPosterImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        posterWrap.addView(mPosterImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int posterW = MobileUiKit.dp(this, land ? 96 : 108);
        int posterH = MobileUiKit.dp(this, land ? 140 : 156);
        topRow.addView(posterWrap, new LinearLayout.LayoutParams(posterW, posterH));

        LinearLayout metaCol = new LinearLayout(this);
        metaCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mColLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mColLp.leftMargin = MobileUiKit.dp(this, 14);

        mTitleTv = new TextView(this);
        mTitleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        mTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f);
        mTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        mTitleTv.setMaxLines(2);
        mTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        metaCol.addView(mTitleTv);

        mMetaTv = new TextView(this);
        mMetaTv.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
        mMetaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mMetaTv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = MobileUiKit.dp(this, 6);
        metaCol.addView(mMetaTv, metaLp);

        mDirectorTv = new TextView(this);
        mDirectorTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        mDirectorTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mDirectorTv.setSingleLine(true);
        mDirectorTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams dirLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dirLp.topMargin = MobileUiKit.dp(this, 6);
        metaCol.addView(mDirectorTv, dirLp);

        mCastTv = new TextView(this);
        mCastTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        mCastTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mCastTv.setMaxLines(2);
        mCastTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams castLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        castLp.topMargin = MobileUiKit.dp(this, 3);
        metaCol.addView(mCastTv, castLp);

        topRow.addView(metaCol, mColLp);
        heroInner.addView(topRow);

        // Full-width Primary Play CTA
        mPlayCtaBtn = MobileUiKit.makePillButton(this, "▶  立即播放", true);
        mPlayCtaBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        mPlayCtaBtn.setPadding(0, MobileUiKit.dp(this, 12), 0, MobileUiKit.dp(this, 12));
        mPlayCtaBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                triggerPlayEpisode(0);
            }
        });
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        playLp.topMargin = MobileUiKit.dp(this, 14);
        heroInner.addView(mPlayCtaBtn, playLp);

        // Expandable Synopsis
        mSynopsisTv = new TextView(this);
        mSynopsisTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        mSynopsisTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mSynopsisTv.setLineSpacing(MobileUiKit.dp(this, 2), 1.0f);
        mSynopsisTv.setMaxLines(mSynopsisExpanded ? 20 : 3);
        mSynopsisTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams synLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        synLp.topMargin = MobileUiKit.dp(this, 12);
        heroInner.addView(mSynopsisTv, synLp);

        mSynopsisToggleTv = new TextView(this);
        mSynopsisToggleTv.setText(mSynopsisExpanded ? "收起简介 ▴" : "展开简介 ▾");
        mSynopsisToggleTv.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
        mSynopsisToggleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mSynopsisToggleTv.setPadding(0, MobileUiKit.dp(this, 4), MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 2));
        mSynopsisToggleTv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mSynopsisExpanded = !mSynopsisExpanded;
                mSynopsisTv.setMaxLines(mSynopsisExpanded ? 20 : 3);
                mSynopsisToggleTv.setText(mSynopsisExpanded ? "收起简介 ▴" : "展开简介 ▾");
            }
        });
        heroInner.addView(mSynopsisToggleTv);

        heroFrame.addView(heroInner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        container.addView(heroFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return container;
    }

    private View buildEpisodesPane(boolean land) {
        LinearLayout pane = new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 14);
        pane.setPadding(pad, MobileUiKit.dp(this, 12), pad, MobileUiKit.dp(this, 12));

        // Header Row: 选集与线路 + Count + Sort Toggle
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView epTitle = new TextView(this);
        epTitle.setText("选集与线路");
        epTitle.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        epTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        epTitle.setTypeface(Typeface.DEFAULT_BOLD);
        headerRow.addView(epTitle);

        mEpisodeCountTv = new TextView(this);
        mEpisodeCountTv.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        mEpisodeCountTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        LinearLayout.LayoutParams ecLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ecLp.leftMargin = MobileUiKit.dp(this, 8);
        headerRow.addView(mEpisodeCountTv, ecLp);

        headerRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        mSortToggleBtn = MobileUiKit.makeIconChip(
                this,
                mReverseEpisodes ? "倒序 ⇅" : "正序 ⇅",
                MobileUiKit.COLOR_TEXT_SECONDARY,
                MobileUiKit.COLOR_BG_ELEVATED,
                MobileUiKit.COLOR_BORDER_SUBTLE
        );
        mSortToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mSortToggleBtn.setPadding(MobileUiKit.dp(this, 10), MobileUiKit.dp(this, 5),
                MobileUiKit.dp(this, 10), MobileUiKit.dp(this, 5));
        mSortToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mReverseEpisodes = !mReverseEpisodes;
                mSortToggleBtn.setText(mReverseEpisodes ? "倒序 ⇅" : "正序 ⇅");
                rebuildEpisodes();
            }
        });
        headerRow.addView(mSortToggleBtn);
        pane.addView(headerRow);

        // Play Source Pills Row
        HorizontalScrollView srcScroll = new HorizontalScrollView(this);
        srcScroll.setHorizontalScrollBarEnabled(false);
        mSourceTabContainer = new LinearLayout(this);
        mSourceTabContainer.setOrientation(LinearLayout.HORIZONTAL);
        mSourceTabContainer.setGravity(Gravity.CENTER_VERTICAL);
        srcScroll.addView(mSourceTabContainer);
        LinearLayout.LayoutParams ssLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ssLp.topMargin = MobileUiKit.dp(this, 10);
        pane.addView(srcScroll, ssLp);

        // Episode Grid Frame
        FrameLayout gridWrap = new FrameLayout(this);
        LinearLayout.LayoutParams gwLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        gwLp.topMargin = MobileUiKit.dp(this, 10);

        mEpisodeGrid = new RecyclerView(this);
        int epSpan = land ? 4 : (MobileUiKit.screenWidthDp(this) >= 520 ? 5 : 3);
        mEpisodeGrid.setLayoutManager(new GridLayoutManager(this, epSpan));
        mEpisodeAdapter = new EpisodeAdapter();
        mEpisodeGrid.setAdapter(mEpisodeAdapter);
        gridWrap.addView(mEpisodeGrid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mEmptyEpisodeTv = new TextView(this);
        mEmptyEpisodeTv.setText("暂无可播放剧集");
        mEmptyEpisodeTv.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        mEmptyEpisodeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mEmptyEpisodeTv.setGravity(Gravity.CENTER);
        mEmptyEpisodeTv.setVisibility(View.GONE);
        gridWrap.addView(mEmptyEpisodeTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mDetailSpinner = new ProgressBar(this);
        mDetailSpinner.setVisibility(View.GONE);
        gridWrap.addView(mDetailSpinner, new FrameLayout.LayoutParams(
                MobileUiKit.dp(this, 36), MobileUiKit.dp(this, 36), Gravity.CENTER));

        pane.addView(gridWrap, gwLp);
        return pane;
    }

    // ==================== Data & Population ====================

    private void loadFullDetail() {
        mDetailSpinner.setVisibility(View.VISIBLE);
        mEmptyEpisodeTv.setVisibility(View.GONE);
        TVBoxSourceManager.getInstance(this).fetchDetailForVodId(
                mVodItem.vodId,
                mSite,
                new TVBoxSourceManager.VodDetailCallback() {
                    @Override
                    public void onResult(VodItem detail, Exception error) {
                        mDetailSpinner.setVisibility(View.GONE);
                        if (detail != null) {
                            mVodItem = detail;
                            populateUI();
                        } else if (mVodItem.playSources == null || mVodItem.playSources.isEmpty()) {
                            mEmptyEpisodeTv.setVisibility(View.VISIBLE);
                        }
                    }
                }
        );
    }

    private void populateUI() {
        String name = !TextUtils.isEmpty(mVodItem.vodName) ? mVodItem.vodName : "未知影片";
        mTopTitleTv.setText(name);
        mTitleTv.setText(name);

        List<String> metaParts = new ArrayList<>();
        if (!TextUtils.isEmpty(mVodItem.typeName)) metaParts.add(mVodItem.typeName);
        if (!TextUtils.isEmpty(mVodItem.vodRemarks)) metaParts.add(mVodItem.vodRemarks);
        if (!TextUtils.isEmpty(mVodItem.vodYear)) metaParts.add(mVodItem.vodYear);
        if (!TextUtils.isEmpty(mVodItem.vodArea)) metaParts.add(mVodItem.vodArea);
        mMetaTv.setText(metaParts.isEmpty() ? "影视详情" : TextUtils.join(" · ", metaParts));

        mDirectorTv.setText("导演：" + (!TextUtils.isEmpty(mVodItem.vodDirector) ? mVodItem.vodDirector : "未知"));
        mCastTv.setText("主演：" + (!TextUtils.isEmpty(mVodItem.vodActor) ? mVodItem.vodActor : "未知"));

        String syn = !TextUtils.isEmpty(mVodItem.vodContent) ? mVodItem.vodContent : "暂无剧情简介";
        mSynopsisTv.setText(syn);
        mSynopsisToggleTv.setVisibility(syn.length() > 60 ? View.VISIBLE : View.GONE);

        TVBoxSourceManager mgr = TVBoxSourceManager.getInstance(this);
        mgr.loadImage(mVodItem.vodPic, mPosterImg);
        mgr.loadImage(mVodItem.vodPic, mBackdropImg);

        rebuildSourceTabs();
        rebuildEpisodes();
    }

    private void rebuildSourceTabs() {
        mSourceTabContainer.removeAllViews();
        List<PlaySource> sources = mVodItem.playSources;
        if (sources == null || sources.isEmpty()) {
            return;
        }
        if (mSelectedSourceIndex >= sources.size()) {
            mSelectedSourceIndex = 0;
        }
        for (int i = 0; i < sources.size(); i++) {
            final int idx = i;
            PlaySource src = sources.get(i);
            boolean selected = (i == mSelectedSourceIndex);
            TextView tab = new TextView(this);
            tab.setText(src.sourceName + " (" + src.episodes.size() + ")");
            tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tab.setTextColor(selected ? Color.WHITE : MobileUiKit.COLOR_TEXT_SECONDARY);
            tab.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            tab.setSingleLine(true);
            tab.setClickable(true);
            tab.setPadding(MobileUiKit.dp(this, 13), MobileUiKit.dp(this, 6),
                    MobileUiKit.dp(this, 13), MobileUiKit.dp(this, 6));
            tab.setBackground(MobileUiKit.rippleRounded(
                    selected ? MobileUiKit.COLOR_ACCENT : MobileUiKit.COLOR_BG_CHIP,
                    MobileUiKit.dp(this, 16),
                    selected ? MobileUiKit.COLOR_ACCENT_BRIGHT : MobileUiKit.COLOR_BORDER_SUBTLE,
                    MobileUiKit.dp(this, 1)
            ));
            tab.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mSelectedSourceIndex = idx;
                    rebuildSourceTabs();
                    rebuildEpisodes();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.leftMargin = MobileUiKit.dp(this, 8);
            mSourceTabContainer.addView(tab, lp);
        }
    }

    private void rebuildEpisodes() {
        List<PlaySource> sources = mVodItem.playSources;
        if (sources == null || sources.isEmpty() || mSelectedSourceIndex >= sources.size()) {
            mEpisodeAdapter.setEpisodes(new ArrayList<PlayEpisode>(), false);
            mEpisodeCountTv.setText("");
            mSortToggleBtn.setVisibility(View.GONE);
            mPlayCtaBtn.setEnabled(false);
            mPlayCtaBtn.setAlpha(0.45f);
            if (mDetailSpinner.getVisibility() != View.VISIBLE) {
                mEmptyEpisodeTv.setVisibility(View.VISIBLE);
            }
            return;
        }
        PlaySource src = sources.get(mSelectedSourceIndex);
        mEmptyEpisodeTv.setVisibility(src.episodes.isEmpty() ? View.VISIBLE : View.GONE);
        mEpisodeCountTv.setText("共 " + src.episodes.size() + " 集");
        mSortToggleBtn.setVisibility(src.episodes.size() > 1 ? View.VISIBLE : View.GONE);
        mPlayCtaBtn.setEnabled(!src.episodes.isEmpty());
        mPlayCtaBtn.setAlpha(src.episodes.isEmpty() ? 0.45f : 1.0f);
        if (!src.episodes.isEmpty()) {
            mPlayCtaBtn.setText("▶  立即播放（" + src.episodes.get(0).title + "）");
        }
        mEpisodeAdapter.setEpisodes(src.episodes, mReverseEpisodes);
    }

    private void triggerPlayEpisode(int originalEpisodeIndex) {
        if (mResolvingPlay) return;
        List<PlaySource> sources = mVodItem.playSources;
        if (sources == null || sources.isEmpty() || mSelectedSourceIndex >= sources.size()) {
            Toast.makeText(this, "暂无可播放剧集", Toast.LENGTH_SHORT).show();
            return;
        }
        final PlaySource playSource = sources.get(mSelectedSourceIndex);
        if (playSource.episodes == null || playSource.episodes.isEmpty()) return;

        final int targetIdx = (originalEpisodeIndex >= 0 && originalEpisodeIndex < playSource.episodes.size())
                ? originalEpisodeIndex : 0;
        final PlayEpisode selectedEp = playSource.episodes.get(targetIdx);

        mResolvingPlay = true;
        mResolvingOverlay.setVisibility(View.VISIBLE);
        TVBoxSourceManager.getInstance(this).resolvePlayableUrl(
                selectedEp.url,
                new TVBoxSourceManager.ResolveUrlCallback() {
                    @Override
                    public void onResolved(String playableUrl) {
                        mResolvingPlay = false;
                        mResolvingOverlay.setVisibility(View.GONE);
                        List<PlaylistItemMeta> batch = new ArrayList<>();
                        for (int i = 0; i < playSource.episodes.size(); i++) {
                            PlayEpisode ep = playSource.episodes.get(i);
                            String finalUrl = (i == targetIdx) ? playableUrl : ep.url;
                            String epTitle = mVodItem.vodName.equals(ep.title)
                                    ? mVodItem.vodName
                                    : (mVodItem.vodName + " - " + ep.title);
                            batch.add(new PlaylistItemMeta(
                                    finalUrl,
                                    epTitle,
                                    mVodItem.vodPic,
                                    playSource.sourceName,
                                    false
                            ));
                        }
                        launchVodPlayer(batch, targetIdx);
                    }
                }
        );
    }

    private void launchVodPlayer(List<PlaylistItemMeta> playlist, int startIndex) {
        // Temporary fallback to AuraTvPlayerActivity until Screen 4 (MobilePlayerActivity) is built
        AuraTvPlayerActivity.launchWithPlaylist(this, playlist, startIndex, false);
    }

    // ==================== Episode Grid Adapter ====================

    private class EpisodeAdapter extends RecyclerView.Adapter<EpisodeAdapter.EpVH> {

        private final List<PlayEpisode> mEpisodes = new ArrayList<>();
        private boolean mReversed = false;

        void setEpisodes(List<PlayEpisode> list, boolean reversed) {
            mEpisodes.clear();
            if (list != null) {
                mEpisodes.addAll(list);
            }
            mReversed = reversed;
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public EpVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            TextView btn = new TextView(ctx);
            btn.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            btn.setGravity(Gravity.CENTER);
            btn.setSingleLine(true);
            btn.setEllipsize(TextUtils.TruncateAt.END);
            btn.setClickable(true);
            btn.setPadding(MobileUiKit.dp(ctx, 8), MobileUiKit.dp(ctx, 11),
                    MobileUiKit.dp(ctx, 8), MobileUiKit.dp(ctx, 11));
            btn.setBackground(MobileUiKit.rippleRounded(
                    MobileUiKit.COLOR_BG_ELEVATED,
                    MobileUiKit.dp(ctx, 9),
                    MobileUiKit.COLOR_BORDER_SUBTLE,
                    MobileUiKit.dp(ctx, 1)
            ));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            int m = MobileUiKit.dp(ctx, 4);
            lp.setMargins(m, m, m, m);
            btn.setLayoutParams(lp);
            return new EpVH(btn);
        }

        @Override
        public void onBindViewHolder(@NonNull EpVH holder, int position) {
            final int originalIdx = mReversed ? (mEpisodes.size() - 1 - position) : position;
            PlayEpisode ep = mEpisodes.get(originalIdx);
            holder.label.setText(ep.title);
            holder.label.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    triggerPlayEpisode(originalIdx);
                }
            });
        }

        @Override
        public int getItemCount() {
            return mEpisodes.size();
        }

        class EpVH extends RecyclerView.ViewHolder {
            final TextView label;

            EpVH(TextView itemView) {
                super(itemView);
                this.label = itemView;
            }
        }
    }
}
