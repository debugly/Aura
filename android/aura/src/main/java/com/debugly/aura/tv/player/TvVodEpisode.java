package com.debugly.aura.tv.player;

import android.content.Context;
import android.text.TextUtils;

import com.debugly.aura.mobile.MobileDownloadManager;
import com.debugly.aura.mobile.MobileDownloadManager.DownloadTask;
import com.debugly.aura.mobile.MobileUserStore;
import com.debugly.aura.tv.model.TVBoxModels.PlayEpisode;
import com.debugly.aura.tv.model.TVBoxModels.PlaySource;
import com.debugly.aura.tv.model.TVBoxModels.PlaylistItemMeta;
import com.debugly.aura.tv.model.TVBoxModels.Site;
import com.debugly.aura.tv.model.TVBoxModels.VodItem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * TV VOD playlist item that preserves full drama/site/episode identity
 * even when playback resolves to a redirected remote URL or a local offline file.
 */
public final class TvVodEpisode extends PlaylistItemMeta {
    public final VodItem vod;
    public final Site site;
    public final String episodeTitle;
    public final String rawUrl;
    public final int sourceIndex;
    public final int episodeIndex;

    public TvVodEpisode(VodItem vod, Site site, String sourceName, int sourceIndex,
                        int episodeIndex, String episodeTitle, String rawUrl) {
        super(
                rawUrl,
                buildDisplayTitle(vod, episodeTitle, episodeIndex),
                vod != null && vod.vodPic != null ? vod.vodPic : "",
                sourceName != null ? sourceName : "",
                false
        );
        this.vod = vod;
        this.site = site;
        this.sourceIndex = Math.max(0, sourceIndex);
        this.episodeIndex = Math.max(0, episodeIndex);
        this.episodeTitle = !TextUtils.isEmpty(episodeTitle) ? episodeTitle : ("第 " + (episodeIndex + 1) + " 集");
        this.rawUrl = rawUrl != null ? rawUrl : "";
    }

    private static String buildDisplayTitle(VodItem vod, String epTitle, int epIndex) {
        String drama = vod != null && !TextUtils.isEmpty(vod.vodName) ? vod.vodName : "";
        String ep = !TextUtils.isEmpty(epTitle) ? epTitle : ("第 " + (epIndex + 1) + " 集");
        if (TextUtils.isEmpty(drama) || drama.equals(ep) || ep.startsWith(drama + " - ")) {
            return ep;
        }
        return drama + " - " + ep;
    }

    public static void play(Context context, VodItem vod, Site site, PlaySource source, int index) {
        if (context == null || vod == null || source == null || source.episodes == null || source.episodes.isEmpty()) {
            return;
        }
        List<PlaylistItemMeta> items = new ArrayList<>(source.episodes.size());
        int line = vod.playSources != null ? Math.max(0, vod.playSources.indexOf(source)) : 0;
        for (int i = 0; i < source.episodes.size(); i++) {
            PlayEpisode ep = source.episodes.get(i);
            items.add(new TvVodEpisode(vod, site, source.sourceName, line, i, ep.title, ep.url));
        }
        int safeIdx = (index >= 0 && index < items.size()) ? index : 0;
        AuraTvPlayerActivity.launchWithPlaylist(context, items, safeIdx, false);
    }

    public static void playSaved(Context context, VodItem vod, Site site, String sourceName,
                                 int line, int index, String title, String url) {
        if (context == null || TextUtils.isEmpty(url)) {
            return;
        }
        if (vod != null && vod.playSources != null && !vod.playSources.isEmpty()) {
            PlaySource matchedSource = null;
            int matchedEpIndex = -1;
            for (PlaySource source : vod.playSources) {
                if (source == null || source.episodes == null) continue;
                if (!TextUtils.isEmpty(sourceName) && !TextUtils.equals(sourceName, source.sourceName)) {
                    continue;
                }
                for (int i = 0; i < source.episodes.size(); i++) {
                    PlayEpisode ep = source.episodes.get(i);
                    if (ep != null && url.equals(ep.url)) {
                        matchedSource = source;
                        matchedEpIndex = i;
                        break;
                    }
                }
                if (matchedSource != null) break;
            }
            if (matchedSource == null && line >= 0 && line < vod.playSources.size()) {
                PlaySource candidate = vod.playSources.get(line);
                if (candidate != null && candidate.episodes != null && !candidate.episodes.isEmpty()) {
                    matchedSource = candidate;
                    matchedEpIndex = (index >= 0 && index < candidate.episodes.size()) ? index : 0;
                }
            }
            if (matchedSource != null && matchedEpIndex >= 0) {
                play(context, vod, site, matchedSource, matchedEpIndex);
                return;
            }
        }

        // Offline / fallback: include all locally downloaded episodes of the same drama if present
        String dramaKey = MobileUserStore.buildDramaKey(vod, site, title, url);
        List<DownloadTask> offlineTasks = MobileDownloadManager.getInstance(context).getCompletedTasksForDrama(dramaKey);
        if (!offlineTasks.isEmpty()) {
            List<PlaylistItemMeta> batch = new ArrayList<>(offlineTasks.size());
            int targetIdx = -1;
            for (int i = 0; i < offlineTasks.size(); i++) {
                DownloadTask dt = offlineTasks.get(i);
                batch.add(new TvVodEpisode(
                        dt.vodItem != null ? dt.vodItem : vod,
                        dt.site != null ? dt.site : site,
                        dt.sourceName,
                        dt.sourceIndex,
                        dt.episodeIndex,
                        dt.episodeTitle,
                        dt.rawUrl
                ));
                if (url.equals(dt.rawUrl) || (dt.episodeIndex == index && TextUtils.equals(sourceName, dt.sourceName))) {
                    targetIdx = i;
                }
            }
            if (targetIdx >= 0) {
                AuraTvPlayerActivity.launchWithPlaylist(context, batch, targetIdx, false);
                return;
            }
        }

        TvVodEpisode episode = new TvVodEpisode(vod, site, sourceName, line, index, title, url);
        AuraTvPlayerActivity.launchWithPlaylist(context, Collections.<PlaylistItemMeta>singletonList(episode), 0, false);
    }

    public String key() {
        return MobileUserStore.buildDramaKey(vod, site, episodeTitle, rawUrl);
    }

    public String localPath(Context context) {
        if (context == null) return null;
        return MobileDownloadManager.getInstance(context).getCompletedLocalPath(
                key(), group, episodeIndex, episodeTitle, rawUrl);
    }

    public void save(Context context, long position, long duration) {
        if (context == null) return;
        MobileUserStore.getInstance(context).recordWatchProgress(
                vod, site, group, sourceIndex, episodeIndex, episodeTitle, rawUrl, position, duration);
    }
}
