package com.debugly.aura.tv.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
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
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.debugly.aura.mobile.MobileDownloadManager;
import com.debugly.aura.mobile.MobileDownloadManager.DownloadTask;
import com.debugly.aura.mobile.MobileDownloadNotifier;
import com.debugly.aura.mobile.MobileProfilePanel;
import com.debugly.aura.mobile.MobileUiKit;
import com.debugly.aura.mobile.MobileUserStore;
import com.debugly.aura.tv.model.TVBoxModels.PlayEpisode;
import com.debugly.aura.tv.model.TVBoxModels.PlaySource;
import com.debugly.aura.tv.model.TVBoxModels.Site;
import com.debugly.aura.tv.model.TVBoxModels.VodItem;

import java.util.List;

/**
 * Android TV D-pad friendly episode offline download picker dialog.
 * Reusable from both VodDetailDialog and AuraTvPlayerActivity.
 */
public final class TvDownloadEpisodesDialog extends Dialog {

    public interface OnPlayLocalEpisodeListener {
        void onPlayEpisodeIndex(int episodeIndex);
    }

    private final Activity mHostActivity;
    private final VodItem mVodItem;
    private final Site mSite;
    private final PlaySource mPlaySource;
    private final int mSourceIndex;
    private final int mHighlightEpisodeIndex;
    private final OnPlayLocalEpisodeListener mPlayLocalListener;

    private TextView mSubtitleLabel;
    private TextView mCacheCurrentBtn;
    private RecyclerView mEpisodeGrid;
    private DownloadEpisodeAdapter mAdapter;

    private final MobileDownloadManager.DownloadListener mDownloadListener =
            new MobileDownloadManager.DownloadListener() {
                @Override
                public void onDownloadsChanged() {
                    if (isShowing()) {
                        refreshState();
                    }
                }
            };

    public TvDownloadEpisodesDialog(
            Activity hostActivity,
            VodItem vodItem,
            Site site,
            PlaySource playSource,
            int sourceIndex,
            int highlightEpisodeIndex,
            OnPlayLocalEpisodeListener playLocalListener
    ) {
        super(hostActivity, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        mHostActivity = hostActivity;
        mVodItem = vodItem;
        mSite = site;
        mPlaySource = playSource;
        mSourceIndex = Math.max(0, sourceIndex);
        mHighlightEpisodeIndex = highlightEpisodeIndex;
        mPlayLocalListener = playLocalListener;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        Context ctx = getContext();
        FrameLayout overlay = new FrameLayout(ctx);
        overlay.setClipChildren(false);
        overlay.setClipToPadding(false);
        overlay.setBackgroundColor(Color.parseColor("#CC07090D"));
        overlay.setPadding(TvUiKit.dp(ctx, 88), TvUiKit.dp(ctx, 36),
                TvUiKit.dp(ctx, 88), TvUiKit.dp(ctx, 36));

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
        card.setPadding(TvUiKit.dp(ctx, 22), TvUiKit.dp(ctx, 18),
                TvUiKit.dp(ctx, 22), TvUiKit.dp(ctx, 18));

        // Header Row
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        String dramaName = mVodItem != null && !TextUtils.isEmpty(mVodItem.vodName) ? mVodItem.vodName : "离线下载";
        String srcName = mPlaySource != null && !TextUtils.isEmpty(mPlaySource.sourceName)
                ? (" · " + mPlaySource.sourceName) : "";
        TextView titleTv = new TextView(ctx);
        titleTv.setText("离线下载 · " + dramaName + srcName);
        titleTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(titleTv);

        mSubtitleLabel = new TextView(ctx);
        mSubtitleLabel.setText("下载完成后播放自动优先走本地缓存，断网可看");
        mSubtitleLabel.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        mSubtitleLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = TvUiKit.dp(ctx, 3);
        titleCol.addView(mSubtitleLabel, subLp);

        header.addView(titleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (mPlaySource != null && mPlaySource.episodes != null
                && mHighlightEpisodeIndex >= 0 && mHighlightEpisodeIndex < mPlaySource.episodes.size()) {
            mCacheCurrentBtn = TvUiKit.makeActionButton(ctx, "缓存当前集", true);
            mCacheCurrentBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    enqueueOrToggleEpisode(mHighlightEpisodeIndex);
                }
            });
            LinearLayout.LayoutParams curLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            curLp.rightMargin = TvUiKit.dp(ctx, 10);
            header.addView(mCacheCurrentBtn, curLp);
        }

        TextView closeBtn = TvUiKit.makeActionButton(ctx, "返回", false);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        header.addView(closeBtn);

        card.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider = new View(ctx);
        divider.setBackgroundColor(Color.parseColor("#242C3D"));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(ctx, 1));
        divLp.topMargin = TvUiKit.dp(ctx, 12);
        divLp.bottomMargin = TvUiKit.dp(ctx, 10);
        card.addView(divider, divLp);

        // 3-column TV Episode Download Grid
        FrameLayout gridWrap = new FrameLayout(ctx);
        mEpisodeGrid = new RecyclerView(ctx);
        mEpisodeGrid.setClipToPadding(false);
        int dlGridPad = TvUiKit.dp(ctx, 6);
        mEpisodeGrid.setPadding(dlGridPad, dlGridPad, dlGridPad, dlGridPad);
        mEpisodeGrid.setItemAnimator(null);
        mEpisodeGrid.setLayoutManager(new GridLayoutManager(ctx, 3));
        mAdapter = new DownloadEpisodeAdapter();
        mEpisodeGrid.setAdapter(mAdapter);
        gridWrap.addView(mEpisodeGrid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        card.addView(gridWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        overlay.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(overlay);

        Window win = getWindow();
        if (win != null) {
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        }

        refreshState();
        if (mCacheCurrentBtn != null) {
            mCacheCurrentBtn.requestFocus();
        } else {
            mEpisodeGrid.post(new Runnable() {
                @Override
                public void run() {
                    mEpisodeGrid.requestFocus();
                }
            });
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        MobileDownloadManager.getInstance(getContext()).addListener(mDownloadListener);
        refreshState();
    }

    @Override
    protected void onStop() {
        MobileDownloadManager.getInstance(getContext()).removeListener(mDownloadListener);
        super.onStop();
    }

    private String getDramaKey() {
        String sampleTitle = mVodItem != null ? mVodItem.vodName : "";
        String sampleUrl = "";
        if (mPlaySource != null && mPlaySource.episodes != null && !mPlaySource.episodes.isEmpty()) {
            sampleUrl = mPlaySource.episodes.get(0).url;
        }
        return MobileUserStore.buildDramaKey(mVodItem, mSite, sampleTitle, sampleUrl);
    }

    private void refreshState() {
        if (mAdapter == null || mPlaySource == null || mPlaySource.episodes == null) {
            return;
        }
        MobileDownloadManager dm = MobileDownloadManager.getInstance(getContext());
        int doneCount = dm.getCompletedCountForDrama(getDramaKey());
        if (mSubtitleLabel != null) {
            mSubtitleLabel.setText(doneCount > 0
                    ? ("本剧已离线 " + doneCount + " 集 · 播放时自动优先走本地缓存，断网可看")
                    : "下载完成后播放自动优先走本地缓存，断网可看");
        }
        if (mCacheCurrentBtn != null
                && mHighlightEpisodeIndex >= 0
                && mHighlightEpisodeIndex < mPlaySource.episodes.size()) {
            PlayEpisode cur = mPlaySource.episodes.get(mHighlightEpisodeIndex);
            DownloadTask curTask = dm.findTask(getDramaKey(), mPlaySource.sourceName,
                    mHighlightEpisodeIndex, cur.title, cur.url);
            if (curTask != null && curTask.isLocalFileReady()) {
                mCacheCurrentBtn.setText("✓ 当前集已离线");
            } else if (curTask != null && (curTask.status == MobileDownloadManager.STATUS_DOWNLOADING
                    || curTask.status == MobileDownloadManager.STATUS_QUEUED)) {
                mCacheCurrentBtn.setText(curTask.status == MobileDownloadManager.STATUS_DOWNLOADING
                        ? ("下载中 " + curTask.progress + "%") : "排队下载中");
            } else {
                mCacheCurrentBtn.setText("缓存当前集");
            }
        }
        mAdapter.notifyDataSetChanged();
    }

    private void enqueueOrToggleEpisode(int idx) {
        if (mPlaySource == null || mPlaySource.episodes == null
                || idx < 0 || idx >= mPlaySource.episodes.size()) {
            return;
        }
        PlayEpisode ep = mPlaySource.episodes.get(idx);
        MobileDownloadManager dm = MobileDownloadManager.getInstance(getContext());
        String dramaKey = getDramaKey();
        DownloadTask task = dm.findTask(dramaKey, mPlaySource.sourceName, idx, ep.title, ep.url);
        String shortEp = MobileProfilePanel.extractShortEpisodeLabel(ep.title, idx);

        if (task != null && task.isLocalFileReady()) {
            if (mPlayLocalListener != null) {
                dismiss();
                mPlayLocalListener.onPlayEpisodeIndex(idx);
            } else {
                Toast.makeText(getContext(), shortEp + " 已缓存到本地", Toast.LENGTH_SHORT).show();
            }
        } else if (task != null && (task.status == MobileDownloadManager.STATUS_DOWNLOADING
                || task.status == MobileDownloadManager.STATUS_QUEUED)) {
            dm.pauseTask(task.taskId);
            Toast.makeText(getContext(), "已暂停下载：" + shortEp, Toast.LENGTH_SHORT).show();
        } else if (task != null && (task.status == MobileDownloadManager.STATUS_PAUSED
                || task.status == MobileDownloadManager.STATUS_FAILED)) {
            MobileDownloadNotifier.requestPermissionIfNeeded(mHostActivity);
            dm.resumeTask(task.taskId);
            Toast.makeText(getContext(), "继续下载：" + shortEp, Toast.LENGTH_SHORT).show();
        } else {
            MobileDownloadNotifier.requestPermissionIfNeeded(mHostActivity);
            DownloadTask created = dm.enqueueDownload(
                    mVodItem, mSite, mPlaySource.sourceName, mSourceIndex, idx, ep.title, ep.url);
            Toast.makeText(getContext(),
                    created == null ? "无法下载该剧集" : ("已加入离线下载：" + shortEp),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private final class DownloadEpisodeAdapter extends RecyclerView.Adapter<DownloadEpisodeAdapter.EpVH> {

        DownloadEpisodeAdapter() {
            setHasStableIds(true);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @NonNull
        @Override
        public EpVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(TvUiKit.dp(ctx, 12), TvUiKit.dp(ctx, 10),
                    TvUiKit.dp(ctx, 12), TvUiKit.dp(ctx, 10));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            int m = TvUiKit.dp(ctx, 5);
            lp.setMargins(m, m, m, m);
            card.setLayoutParams(lp);

            LinearLayout topRow = new LinearLayout(ctx);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView titleTv = new TextView(ctx);
            titleTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            topRow.addView(titleTv, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            MobileUiKit.PlayerIconView iconView = new MobileUiKit.PlayerIconView(
                    ctx, MobileUiKit.PlayerIconView.ICON_DOWNLOAD, 15f);
            iconView.setClickable(false);
            iconView.setFocusable(false);
            iconView.setBackground(null);
            topRow.addView(iconView, new LinearLayout.LayoutParams(
                    TvUiKit.dp(ctx, 22), TvUiKit.dp(ctx, 22)));
            card.addView(topRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView statusTv = new TextView(ctx);
            statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            statusTv.setSingleLine(true);
            statusTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stLp.topMargin = TvUiKit.dp(ctx, 4);
            card.addView(statusTv, stLp);

            FrameLayout progressTrack = new FrameLayout(ctx);
            progressTrack.setBackground(TvUiKit.roundedRect(
                    Color.parseColor("#2A3244"), TvUiKit.dp(ctx, 2), 0, 0));
            View progressFill = new View(ctx);
            progressTrack.addView(progressFill, new FrameLayout.LayoutParams(
                    TvUiKit.dp(ctx, 4), ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(ctx, 3));
            ptLp.topMargin = TvUiKit.dp(ctx, 6);
            card.addView(progressTrack, ptLp);

            return new EpVH(card, titleTv, iconView, statusTv, progressTrack, progressFill);
        }

        @Override
        public void onBindViewHolder(@NonNull final EpVH holder, int position) {
            final int idx = position;
            PlayEpisode ep = mPlaySource.episodes.get(position);
            MobileDownloadManager dm = MobileDownloadManager.getInstance(getContext());
            DownloadTask task = dm.findTask(getDramaKey(), mPlaySource.sourceName, idx, ep.title, ep.url);

            boolean isCurrent = (idx == mHighlightEpisodeIndex);
            String shortEp = MobileProfilePanel.extractShortEpisodeLabel(ep.title, idx);
            holder.titleTv.setText(isCurrent ? (shortEp + " (当前)") : shortEp);

            boolean isDone = task != null && task.isLocalFileReady();
            boolean isActive = task != null && (task.status == MobileDownloadManager.STATUS_DOWNLOADING
                    || task.status == MobileDownloadManager.STATUS_QUEUED);
            boolean isPaused = task != null && task.status == MobileDownloadManager.STATUS_PAUSED;
            boolean isFailed = task != null && task.status == MobileDownloadManager.STATUS_FAILED;

            int normalBg = Color.parseColor("#1E2330");
            int normalStroke = Color.parseColor("#2E374B");

            if (isDone) {
                normalBg = Color.parseColor("#183024");
                normalStroke = Color.parseColor("#5534C759");
                holder.iconView.setIconType(MobileUiKit.PlayerIconView.ICON_DOWNLOAD_DONE);
                holder.iconView.setIconColor(TvUiKit.COLOR_SUCCESS);
                holder.statusTv.setText("已离线 · " + MobileDownloadManager.formatFileSize(task.downloadedBytes));
                holder.statusTv.setTextColor(TvUiKit.COLOR_SUCCESS);
                holder.progressTrack.setVisibility(View.GONE);
            } else if (isActive) {
                normalBg = Color.parseColor("#182840");
                normalStroke = Color.parseColor("#6647B2FF");
                holder.iconView.setIconType(MobileUiKit.PlayerIconView.ICON_PAUSE);
                holder.iconView.setIconColor(TvUiKit.COLOR_ACCENT_BRIGHT);
                if (task.retryAttempt > 0 && !TextUtils.isEmpty(task.errorMessage)) {
                    holder.statusTv.setText(task.errorMessage);
                    holder.statusTv.setTextColor(TvUiKit.COLOR_WARNING);
                } else if (task.status == MobileDownloadManager.STATUS_QUEUED) {
                    holder.statusTv.setText("排队等待下载… · 点击暂停");
                    holder.statusTv.setTextColor(TvUiKit.COLOR_ACCENT_BRIGHT);
                } else {
                    String extra = task.totalSegments > 0
                            ? (" · " + task.completedSegments + "/" + task.totalSegments)
                            : (" · " + MobileDownloadManager.formatFileSize(task.downloadedBytes));
                    holder.statusTv.setText("下载中 " + task.progress + "%" + extra);
                    holder.statusTv.setTextColor(TvUiKit.COLOR_ACCENT_BRIGHT);
                }
                bindProgress(holder, task.progress, TvUiKit.COLOR_ACCENT);
            } else if (isPaused) {
                normalBg = Color.parseColor("#2A2418");
                normalStroke = Color.parseColor("#66FF9F0A");
                holder.iconView.setIconType(MobileUiKit.PlayerIconView.ICON_PLAY);
                holder.iconView.setIconColor(TvUiKit.COLOR_WARNING);
                holder.statusTv.setText("已暂停 " + task.progress + "% · 点击继续");
                holder.statusTv.setTextColor(TvUiKit.COLOR_WARNING);
                bindProgress(holder, task.progress, TvUiKit.COLOR_WARNING);
            } else if (isFailed) {
                normalBg = Color.parseColor("#2E1A1D");
                normalStroke = Color.parseColor("#66FF453A");
                holder.iconView.setIconType(MobileUiKit.PlayerIconView.ICON_REFRESH);
                holder.iconView.setIconColor(TvUiKit.COLOR_DANGER);
                String err = !TextUtils.isEmpty(task.errorMessage) ? task.errorMessage : "下载失败";
                holder.statusTv.setText(err + " · 点击重试");
                holder.statusTv.setTextColor(TvUiKit.COLOR_DANGER);
                bindProgress(holder, Math.max(4, task.progress), TvUiKit.COLOR_DANGER);
            } else {
                holder.iconView.setIconType(MobileUiKit.PlayerIconView.ICON_DOWNLOAD);
                holder.iconView.setIconColor(TvUiKit.COLOR_TEXT_SECONDARY);
                holder.statusTv.setText("点击缓存到本地");
                holder.statusTv.setTextColor(TvUiKit.COLOR_TEXT_MUTED);
                holder.progressTrack.setVisibility(View.GONE);
            }

            TvUiKit.bindTvFocusStyle(
                    holder.itemView,
                    normalBg,
                    Color.parseColor("#283652"),
                    normalStroke,
                    Color.WHITE,
                    9f,
                    1.03f
            );

            holder.itemView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    enqueueOrToggleEpisode(idx);
                }
            });
        }

        private void bindProgress(final EpVH holder, int progress, int fillColor) {
            holder.progressTrack.setVisibility(View.VISIBLE);
            final float fraction = Math.max(0.03f, progress / 100f);
            holder.progressFill.setBackground(TvUiKit.roundedRect(fillColor, TvUiKit.dp(getContext(), 2), 0, 0));
            int trackW = holder.progressTrack.getWidth();
            if (trackW > 0) {
                ViewGroup.LayoutParams lp = holder.progressFill.getLayoutParams();
                lp.width = Math.max(TvUiKit.dp(getContext(), 4), Math.round(trackW * fraction));
                holder.progressFill.setLayoutParams(lp);
            } else {
                holder.progressTrack.post(new Runnable() {
                    @Override
                    public void run() {
                        int w = holder.progressTrack.getWidth();
                        if (w > 0) {
                            ViewGroup.LayoutParams lp = holder.progressFill.getLayoutParams();
                            lp.width = Math.max(TvUiKit.dp(getContext(), 4), Math.round(w * fraction));
                            holder.progressFill.setLayoutParams(lp);
                        }
                    }
                });
            }
        }

        @Override
        public int getItemCount() {
            return mPlaySource != null && mPlaySource.episodes != null ? mPlaySource.episodes.size() : 0;
        }

        final class EpVH extends RecyclerView.ViewHolder {
            final TextView titleTv;
            final MobileUiKit.PlayerIconView iconView;
            final TextView statusTv;
            final FrameLayout progressTrack;
            final View progressFill;

            EpVH(View itemView,
                 TextView titleTv,
                 MobileUiKit.PlayerIconView iconView,
                 TextView statusTv,
                 FrameLayout progressTrack,
                 View progressFill) {
                super(itemView);
                this.titleTv = titleTv;
                this.iconView = iconView;
                this.statusTv = statusTv;
                this.progressTrack = progressTrack;
                this.progressFill = progressFill;
            }
        }
    }
}
