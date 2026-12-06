package com.debugly.aura.mobile;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.debugly.aura.tv.model.TVBoxModels.PlayEpisode;
import com.debugly.aura.tv.model.TVBoxModels.PlaySource;
import com.debugly.aura.tv.model.TVBoxModels.Site;
import com.debugly.aura.tv.model.TVBoxModels.VodItem;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Local JSON-backed user profile store for mobile Aura.
 * Stores versioned, cloud-sync-ready JSON documents under {@code filesDir/aura_user_data/}.
 */
public final class MobileUserStore {

    public static final int SCHEMA_VERSION = 1;
    private static final int MAX_HISTORY_ITEMS = 120;
    private static final int MAX_FAVORITE_ITEMS = 300;
    private static final String DIR_USER_DATA = "aura_user_data";
    private static final String FILE_META = "profile_meta.json";
    private static final String FILE_HISTORY = "watch_history.json";
    private static final String FILE_FAVORITES = "favorites.json";

    public interface StoreListener {
        void onUserStoreChanged();
    }

    public static final class WatchHistoryEntry {
        public String dramaKey = "";
        public VodItem vodItem;
        public Site site;
        public String sourceName = "";
        public int sourceIndex = 0;
        public int episodeIndex = 0;
        public String episodeTitle = "";
        public String episodeUrl = "";
        public long positionMs = 0L;
        public long durationMs = 0L;
        public long updatedAt = 0L;

        public String getDisplayTitle() {
            if (vodItem != null && !TextUtils.isEmpty(vodItem.vodName)) {
                return vodItem.vodName;
            }
            if (!TextUtils.isEmpty(episodeTitle)) {
                return episodeTitle;
            }
            return "未知影片";
        }

        public String getPosterUrl() {
            return vodItem != null && vodItem.vodPic != null ? vodItem.vodPic : "";
        }

        public String getSiteName() {
            if (site != null && !TextUtils.isEmpty(site.name)) {
                return site.name;
            }
            return "";
        }

        public float getProgressFraction() {
            if (durationMs <= 0L || positionMs <= 0L) {
                return 0f;
            }
            return Math.max(0f, Math.min(1f, (float) positionMs / (float) durationMs));
        }

        public boolean isNearlyFinished() {
            if (durationMs <= 0L) {
                return false;
            }
            return positionMs >= durationMs - 5000L || getProgressFraction() >= 0.96f;
        }
    }

    public static final class FavoriteEntry {
        public String dramaKey = "";
        public VodItem vodItem;
        public Site site;
        public String note = "想看";
        public long addedAt = 0L;
        public long updatedAt = 0L;

        public String getDisplayTitle() {
            if (vodItem != null && !TextUtils.isEmpty(vodItem.vodName)) {
                return vodItem.vodName;
            }
            return "未知影片";
        }

        public String getPosterUrl() {
            return vodItem != null && vodItem.vodPic != null ? vodItem.vodPic : "";
        }

        public String getSiteName() {
            return site != null && !TextUtils.isEmpty(site.name) ? site.name : "";
        }

        public String getMetaSummary() {
            if (vodItem == null) return "";
            List<String> parts = new ArrayList<>();
            if (!TextUtils.isEmpty(vodItem.typeName)) parts.add(vodItem.typeName);
            if (!TextUtils.isEmpty(vodItem.vodRemarks)) parts.add(vodItem.vodRemarks);
            if (!TextUtils.isEmpty(vodItem.vodYear)) parts.add(vodItem.vodYear);
            if (!TextUtils.isEmpty(vodItem.vodArea)) parts.add(vodItem.vodArea);
            return TextUtils.join(" · ", parts);
        }
    }

    private static volatile MobileUserStore sInstance;

    private final Context mAppContext;
    private final File mDataDir;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mIoExecutor = Executors.newSingleThreadExecutor();
    private final CopyOnWriteArrayList<StoreListener> mListeners = new CopyOnWriteArrayList<>();

    private final Object mLock = new Object();
    private final List<WatchHistoryEntry> mWatchHistory = new ArrayList<>();
    private final List<FavoriteEntry> mFavorites = new ArrayList<>();
    private String mDeviceId = "";
    private long mHistoryUpdatedAt = 0L;
    private long mFavoritesUpdatedAt = 0L;

    public static MobileUserStore getInstance(Context context) {
        if (sInstance == null) {
            synchronized (MobileUserStore.class) {
                if (sInstance == null) {
                    sInstance = new MobileUserStore(context.getApplicationContext());
                }
            }
        }
        return sInstance;
    }

    private MobileUserStore(Context appContext) {
        mAppContext = appContext;
        mDataDir = new File(appContext.getFilesDir(), DIR_USER_DATA);
        if (!mDataDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mDataDir.mkdirs();
        }
        loadOrCreateDeviceId();
        loadWatchHistoryFromDisk();
        loadFavoritesFromDisk();
    }

    public File getDataDir() {
        return mDataDir;
    }

    public File getHistoryFile() {
        return new File(mDataDir, FILE_HISTORY);
    }

    public File getFavoritesFile() {
        return new File(mDataDir, FILE_FAVORITES);
    }

    public String getDeviceId() {
        return mDeviceId;
    }

    public void addListener(StoreListener listener) {
        if (listener != null && !mListeners.contains(listener)) {
            mListeners.add(listener);
        }
    }

    public void removeListener(StoreListener listener) {
        if (listener != null) {
            mListeners.remove(listener);
        }
    }

    private void notifyListeners() {
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                for (StoreListener l : mListeners) {
                    l.onUserStoreChanged();
                }
            }
        });
    }

    // ==================== Canonical Drama Key ====================

    public static String buildDramaKey(VodItem vod, Site site, String fallbackTitle, String fallbackUrl) {
        String siteKey = "";
        if (site != null && !TextUtils.isEmpty(site.key)) {
            siteKey = site.key.trim();
        } else if (vod != null && !TextUtils.isEmpty(vod.siteKey)) {
            siteKey = vod.siteKey.trim();
        }
        if (vod != null && !TextUtils.isEmpty(vod.vodId)) {
            return siteKey + "::" + vod.vodId.trim();
        }
        if (vod != null && !TextUtils.isEmpty(vod.vodName)) {
            return "name::" + vod.vodName.trim();
        }
        if (!TextUtils.isEmpty(fallbackTitle)) {
            return "name::" + fallbackTitle.trim();
        }
        if (!TextUtils.isEmpty(fallbackUrl)) {
            return "url::" + fallbackUrl.trim();
        }
        return "unknown";
    }

    // ==================== Watch History API ====================

    public List<WatchHistoryEntry> getWatchHistory() {
        synchronized (mLock) {
            return new ArrayList<>(mWatchHistory);
        }
    }

    public int getWatchHistoryCount() {
        synchronized (mLock) {
            return mWatchHistory.size();
        }
    }

    public WatchHistoryEntry findWatchHistory(String dramaKey) {
        if (TextUtils.isEmpty(dramaKey)) {
            return null;
        }
        synchronized (mLock) {
            for (WatchHistoryEntry e : mWatchHistory) {
                if (dramaKey.equals(e.dramaKey)) {
                    return e;
                }
            }
        }
        return null;
    }

    public void recordWatchProgress(
            VodItem vodItem,
            Site site,
            String sourceName,
            int sourceIndex,
            int episodeIndex,
            String episodeTitle,
            String episodeUrl,
            long positionMs,
            long durationMs
    ) {
        String key = buildDramaKey(vodItem, site, episodeTitle, episodeUrl);
        if ("unknown".equals(key)) {
            return;
        }
        long now = System.currentTimeMillis();

        WatchHistoryEntry entry = new WatchHistoryEntry();
        entry.dramaKey = key;
        entry.vodItem = cloneVodItem(vodItem);
        entry.site = cloneSite(site);
        entry.sourceName = sourceName != null ? sourceName : "";
        entry.sourceIndex = Math.max(0, sourceIndex);
        entry.episodeIndex = Math.max(0, episodeIndex);
        entry.episodeTitle = episodeTitle != null ? episodeTitle : "";
        entry.episodeUrl = episodeUrl != null ? episodeUrl : "";
        entry.positionMs = Math.max(0L, positionMs);
        entry.durationMs = Math.max(0L, durationMs);
        entry.updatedAt = now;

        // If vodItem was null (direct playlist play), synthesize a lightweight VodItem for uniform UI
        if (entry.vodItem == null) {
            VodItem synthetic = new VodItem();
            synthetic.vodName = !TextUtils.isEmpty(episodeTitle) ? episodeTitle : "点播影片";
            entry.vodItem = synthetic;
        }

        final String jsonSnapshot;
        synchronized (mLock) {
            // Preserve richer metadata from previous record if incoming vodItem is lighter
            WatchHistoryEntry existing = null;
            for (int i = 0; i < mWatchHistory.size(); i++) {
                if (key.equals(mWatchHistory.get(i).dramaKey)) {
                    existing = mWatchHistory.remove(i);
                    break;
                }
            }
            if (existing != null) {
                mergePreservedVodFields(entry, existing);
                if (entry.durationMs <= 0L && existing.durationMs > 0L
                        && entry.episodeIndex == existing.episodeIndex
                        && entry.sourceName.equals(existing.sourceName)) {
                    entry.durationMs = existing.durationMs;
                }
            }

            mWatchHistory.add(0, entry);
            while (mWatchHistory.size() > MAX_HISTORY_ITEMS) {
                mWatchHistory.remove(mWatchHistory.size() - 1);
            }
            mHistoryUpdatedAt = now;
            jsonSnapshot = buildWatchHistoryJsonStringLocked();
        }

        scheduleWriteFile(getHistoryFile(), jsonSnapshot);
        notifyListeners();
    }

    public void removeWatchHistory(String dramaKey) {
        if (TextUtils.isEmpty(dramaKey)) {
            return;
        }
        final String jsonSnapshot;
        boolean removed = false;
        synchronized (mLock) {
            for (int i = mWatchHistory.size() - 1; i >= 0; i--) {
                if (dramaKey.equals(mWatchHistory.get(i).dramaKey)) {
                    mWatchHistory.remove(i);
                    removed = true;
                }
            }
            if (!removed) {
                return;
            }
            mHistoryUpdatedAt = System.currentTimeMillis();
            jsonSnapshot = buildWatchHistoryJsonStringLocked();
        }
        scheduleWriteFile(getHistoryFile(), jsonSnapshot);
        notifyListeners();
    }

    public void clearWatchHistory() {
        final String jsonSnapshot;
        synchronized (mLock) {
            if (mWatchHistory.isEmpty()) {
                return;
            }
            mWatchHistory.clear();
            mHistoryUpdatedAt = System.currentTimeMillis();
            jsonSnapshot = buildWatchHistoryJsonStringLocked();
        }
        scheduleWriteFile(getHistoryFile(), jsonSnapshot);
        notifyListeners();
    }

    // ==================== Favorites (想看收藏) API ====================

    public List<FavoriteEntry> getFavorites() {
        synchronized (mLock) {
            return new ArrayList<>(mFavorites);
        }
    }

    public int getFavoritesCount() {
        synchronized (mLock) {
            return mFavorites.size();
        }
    }

    public boolean isFavorite(String dramaKey) {
        if (TextUtils.isEmpty(dramaKey)) {
            return false;
        }
        synchronized (mLock) {
            for (FavoriteEntry e : mFavorites) {
                if (dramaKey.equals(e.dramaKey)) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean toggleFavorite(VodItem vodItem, Site site, String fallbackTitle, String fallbackUrl) {
        String key = buildDramaKey(vodItem, site, fallbackTitle, fallbackUrl);
        if ("unknown".equals(key)) {
            return false;
        }
        long now = System.currentTimeMillis();
        final String jsonSnapshot;
        final boolean added;
        synchronized (mLock) {
            int existingIdx = -1;
            for (int i = 0; i < mFavorites.size(); i++) {
                if (key.equals(mFavorites.get(i).dramaKey)) {
                    existingIdx = i;
                    break;
                }
            }
            if (existingIdx >= 0) {
                mFavorites.remove(existingIdx);
                added = false;
            } else {
                FavoriteEntry entry = new FavoriteEntry();
                entry.dramaKey = key;
                entry.vodItem = cloneVodItem(vodItem);
                if (entry.vodItem == null) {
                    VodItem synthetic = new VodItem();
                    synthetic.vodName = !TextUtils.isEmpty(fallbackTitle) ? fallbackTitle : "点播影片";
                    if (!TextUtils.isEmpty(fallbackUrl)) {
                        PlaySource ps = new PlaySource();
                        ps.sourceName = "默认线路";
                        ps.episodes.add(new PlayEpisode(synthetic.vodName, fallbackUrl));
                        synthetic.playSources.add(ps);
                    }
                    entry.vodItem = synthetic;
                }
                entry.site = cloneSite(site);
                entry.note = "想看";
                entry.addedAt = now;
                entry.updatedAt = now;
                mFavorites.add(0, entry);
                while (mFavorites.size() > MAX_FAVORITE_ITEMS) {
                    mFavorites.remove(mFavorites.size() - 1);
                }
                added = true;
            }
            mFavoritesUpdatedAt = now;
            jsonSnapshot = buildFavoritesJsonStringLocked();
        }
        scheduleWriteFile(getFavoritesFile(), jsonSnapshot);
        notifyListeners();
        return added;
    }

    public void refreshFavoriteMetadataIfPresent(VodItem vodItem, Site site) {
        if (vodItem == null) return;
        String key = buildDramaKey(vodItem, site, null, null);
        if ("unknown".equals(key)) return;
        final String jsonSnapshot;
        boolean updated = false;
        synchronized (mLock) {
            for (FavoriteEntry entry : mFavorites) {
                if (key.equals(entry.dramaKey)) {
                    VodItem incoming = cloneVodItem(vodItem);
                    if (incoming != null) {
                        if ((incoming.playSources == null || incoming.playSources.isEmpty())
                                && entry.vodItem != null && entry.vodItem.playSources != null) {
                            incoming.playSources = clonePlaySources(entry.vodItem.playSources);
                        }
                        entry.vodItem = incoming;
                    }
                    if (site != null) {
                        entry.site = cloneSite(site);
                    }
                    entry.updatedAt = System.currentTimeMillis();
                    mFavoritesUpdatedAt = entry.updatedAt;
                    updated = true;
                    break;
                }
            }
            if (!updated) {
                return;
            }
            jsonSnapshot = buildFavoritesJsonStringLocked();
        }
        scheduleWriteFile(getFavoritesFile(), jsonSnapshot);
        notifyListeners();
    }

    public void removeFavorite(String dramaKey) {
        if (TextUtils.isEmpty(dramaKey)) {
            return;
        }
        final String jsonSnapshot;
        boolean removed = false;
        synchronized (mLock) {
            for (int i = mFavorites.size() - 1; i >= 0; i--) {
                if (dramaKey.equals(mFavorites.get(i).dramaKey)) {
                    mFavorites.remove(i);
                    removed = true;
                }
            }
            if (!removed) {
                return;
            }
            mFavoritesUpdatedAt = System.currentTimeMillis();
            jsonSnapshot = buildFavoritesJsonStringLocked();
        }
        scheduleWriteFile(getFavoritesFile(), jsonSnapshot);
        notifyListeners();
    }

    public void clearFavorites() {
        final String jsonSnapshot;
        synchronized (mLock) {
            if (mFavorites.isEmpty()) {
                return;
            }
            mFavorites.clear();
            mFavoritesUpdatedAt = System.currentTimeMillis();
            jsonSnapshot = buildFavoritesJsonStringLocked();
        }
        scheduleWriteFile(getFavoritesFile(), jsonSnapshot);
        notifyListeners();
    }

    /**
     * Exports watch history and favorites into a single versioned JSON document
     * prepared for future cloud synchronization.
     */
    public String exportSyncBundleJson() {
        synchronized (mLock) {
            try {
                JSONObject bundle = new JSONObject();
                bundle.put("schemaVersion", SCHEMA_VERSION);
                bundle.put("deviceId", mDeviceId);
                bundle.put("exportedAt", System.currentTimeMillis());

                JSONArray histArr = new JSONArray();
                for (WatchHistoryEntry e : mWatchHistory) {
                    histArr.put(watchHistoryToJson(e));
                }
                bundle.put("watchHistory", histArr);

                JSONArray favArr = new JSONArray();
                for (FavoriteEntry f : mFavorites) {
                    favArr.put(favoriteToJson(f));
                }
                bundle.put("favorites", favArr);
                return bundle.toString(2);
            } catch (Exception e) {
                return "{}";
            }
        }
    }

    private static void mergePreservedVodFields(WatchHistoryEntry target, WatchHistoryEntry prev) {
        if (target.site == null && prev.site != null) {
            target.site = cloneSite(prev.site);
        }
        if (prev.vodItem == null || target.vodItem == null) {
            return;
        }
        if (TextUtils.isEmpty(target.vodItem.vodPic) && !TextUtils.isEmpty(prev.vodItem.vodPic)) {
            target.vodItem.vodPic = prev.vodItem.vodPic;
        }
        if (TextUtils.isEmpty(target.vodItem.vodRemarks) && !TextUtils.isEmpty(prev.vodItem.vodRemarks)) {
            target.vodItem.vodRemarks = prev.vodItem.vodRemarks;
        }
        if (TextUtils.isEmpty(target.vodItem.typeName) && !TextUtils.isEmpty(prev.vodItem.typeName)) {
            target.vodItem.typeName = prev.vodItem.typeName;
        }
        if (TextUtils.isEmpty(target.vodItem.vodYear) && !TextUtils.isEmpty(prev.vodItem.vodYear)) {
            target.vodItem.vodYear = prev.vodItem.vodYear;
        }
        if (TextUtils.isEmpty(target.vodItem.vodArea) && !TextUtils.isEmpty(prev.vodItem.vodArea)) {
            target.vodItem.vodArea = prev.vodItem.vodArea;
        }
        if (TextUtils.isEmpty(target.vodItem.vodActor) && !TextUtils.isEmpty(prev.vodItem.vodActor)) {
            target.vodItem.vodActor = prev.vodItem.vodActor;
        }
        if (TextUtils.isEmpty(target.vodItem.vodDirector) && !TextUtils.isEmpty(prev.vodItem.vodDirector)) {
            target.vodItem.vodDirector = prev.vodItem.vodDirector;
        }
        if (TextUtils.isEmpty(target.vodItem.vodContent) && !TextUtils.isEmpty(prev.vodItem.vodContent)) {
            target.vodItem.vodContent = prev.vodItem.vodContent;
        }
        if ((target.vodItem.playSources == null || target.vodItem.playSources.isEmpty())
                && prev.vodItem.playSources != null && !prev.vodItem.playSources.isEmpty()) {
            target.vodItem.playSources = clonePlaySources(prev.vodItem.playSources);
        }
    }

    // ==================== Disk Load / Save ====================

    private void loadOrCreateDeviceId() {
        File metaFile = new File(mDataDir, FILE_META);
        String raw = readTextFileQuietly(metaFile);
        if (!TextUtils.isEmpty(raw)) {
            try {
                JSONObject obj = new JSONObject(raw);
                String id = obj.optString("deviceId", "").trim();
                if (!id.isEmpty()) {
                    mDeviceId = id;
                    return;
                }
            } catch (Exception ignored) {
            }
        }
        mDeviceId = UUID.randomUUID().toString();
        try {
            JSONObject obj = new JSONObject();
            obj.put("schemaVersion", SCHEMA_VERSION);
            obj.put("deviceId", mDeviceId);
            obj.put("createdAt", System.currentTimeMillis());
            writeTextFileAtomically(metaFile, obj.toString(2));
        } catch (Exception ignored) {
        }
    }

    private void loadWatchHistoryFromDisk() {
        String raw = readTextFileQuietly(getHistoryFile());
        if (TextUtils.isEmpty(raw)) {
            return;
        }
        try {
            JSONObject root = new JSONObject(raw);
            mHistoryUpdatedAt = root.optLong("updatedAt", 0L);
            JSONArray arr = root.optJSONArray("items");
            if (arr == null) {
                return;
            }
            List<WatchHistoryEntry> loaded = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                WatchHistoryEntry entry = watchHistoryFromJson(o);
                if (entry != null && !TextUtils.isEmpty(entry.dramaKey)) {
                    loaded.add(entry);
                }
            }
            Collections.sort(loaded, new Comparator<WatchHistoryEntry>() {
                @Override
                public int compare(WatchHistoryEntry a, WatchHistoryEntry b) {
                    return Long.compare(b.updatedAt, a.updatedAt);
                }
            });
            synchronized (mLock) {
                mWatchHistory.clear();
                mWatchHistory.addAll(loaded);
            }
        } catch (Exception ignored) {
        }
    }

    private String buildWatchHistoryJsonStringLocked() {
        try {
            JSONObject root = new JSONObject();
            root.put("schemaVersion", SCHEMA_VERSION);
            root.put("type", "watch_history");
            root.put("deviceId", mDeviceId);
            root.put("updatedAt", mHistoryUpdatedAt);
            JSONArray arr = new JSONArray();
            for (WatchHistoryEntry entry : mWatchHistory) {
                arr.put(watchHistoryToJson(entry));
            }
            root.put("items", arr);
            return root.toString(2);
        } catch (Exception e) {
            return "{}";
        }
    }

    private void loadFavoritesFromDisk() {
        String raw = readTextFileQuietly(getFavoritesFile());
        if (TextUtils.isEmpty(raw)) {
            return;
        }
        try {
            JSONObject root = new JSONObject(raw);
            mFavoritesUpdatedAt = root.optLong("updatedAt", 0L);
            JSONArray arr = root.optJSONArray("items");
            if (arr == null) {
                return;
            }
            List<FavoriteEntry> loaded = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                FavoriteEntry entry = favoriteFromJson(o);
                if (entry != null && !TextUtils.isEmpty(entry.dramaKey)) {
                    loaded.add(entry);
                }
            }
            Collections.sort(loaded, new Comparator<FavoriteEntry>() {
                @Override
                public int compare(FavoriteEntry a, FavoriteEntry b) {
                    return Long.compare(b.addedAt, a.addedAt);
                }
            });
            synchronized (mLock) {
                mFavorites.clear();
                mFavorites.addAll(loaded);
            }
        } catch (Exception ignored) {
        }
    }

    private String buildFavoritesJsonStringLocked() {
        try {
            JSONObject root = new JSONObject();
            root.put("schemaVersion", SCHEMA_VERSION);
            root.put("type", "favorites");
            root.put("deviceId", mDeviceId);
            root.put("updatedAt", mFavoritesUpdatedAt);
            JSONArray arr = new JSONArray();
            for (FavoriteEntry entry : mFavorites) {
                arr.put(favoriteToJson(entry));
            }
            root.put("items", arr);
            return root.toString(2);
        } catch (Exception e) {
            return "{}";
        }
    }

    private void scheduleWriteFile(final File targetFile, final String content) {
        if (targetFile == null || content == null) return;
        mIoExecutor.execute(new Runnable() {
            @Override
            public void run() {
                writeTextFileAtomically(targetFile, content);
            }
        });
    }

    public static String readTextFileQuietly(File file) {
        if (file == null || !file.exists() || !file.isFile()) {
            return null;
        }
        try (FileInputStream fis = new FileInputStream(file)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return null;
        }
    }

    public static void writeTextFileAtomically(File targetFile, String content) {
        if (targetFile == null || content == null) {
            return;
        }
        File parent = targetFile.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        File tmpFile = new File(targetFile.getAbsolutePath() + ".tmp");
        try {
            try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
                fos.flush();
                try {
                    fos.getFD().sync();
                } catch (Exception ignored) {
                }
            }
            if (targetFile.exists() && !targetFile.delete()) {
                // Best effort fallback overwrite
                try (FileOutputStream fos = new FileOutputStream(targetFile)) {
                    fos.write(content.getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                }
                //noinspection ResultOfMethodCallIgnored
                tmpFile.delete();
                return;
            }
            if (!tmpFile.renameTo(targetFile)) {
                try (FileOutputStream fos = new FileOutputStream(targetFile)) {
                    fos.write(content.getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                }
                //noinspection ResultOfMethodCallIgnored
                tmpFile.delete();
            }
        } catch (Exception ignored) {
            //noinspection ResultOfMethodCallIgnored
            tmpFile.delete();
        }
    }

    // ==================== Shared JSON Serializers (Cloud-Sync Ready) ====================

    private static JSONObject watchHistoryToJson(WatchHistoryEntry entry) throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("dramaKey", entry.dramaKey);
        obj.put("sourceName", entry.sourceName != null ? entry.sourceName : "");
        obj.put("sourceIndex", entry.sourceIndex);
        obj.put("episodeIndex", entry.episodeIndex);
        obj.put("episodeTitle", entry.episodeTitle != null ? entry.episodeTitle : "");
        obj.put("episodeUrl", entry.episodeUrl != null ? entry.episodeUrl : "");
        obj.put("positionMs", entry.positionMs);
        obj.put("durationMs", entry.durationMs);
        obj.put("updatedAt", entry.updatedAt);
        if (entry.vodItem != null) {
            obj.put("vod", serializeVodItem(entry.vodItem));
        }
        if (entry.site != null) {
            obj.put("site", serializeSite(entry.site));
        }
        return obj;
    }

    private static WatchHistoryEntry watchHistoryFromJson(JSONObject obj) {
        if (obj == null) return null;
        WatchHistoryEntry entry = new WatchHistoryEntry();
        entry.dramaKey = obj.optString("dramaKey", "");
        entry.sourceName = obj.optString("sourceName", "");
        entry.sourceIndex = obj.optInt("sourceIndex", 0);
        entry.episodeIndex = obj.optInt("episodeIndex", 0);
        entry.episodeTitle = obj.optString("episodeTitle", "");
        entry.episodeUrl = obj.optString("episodeUrl", "");
        entry.positionMs = obj.optLong("positionMs", 0L);
        entry.durationMs = obj.optLong("durationMs", 0L);
        entry.updatedAt = obj.optLong("updatedAt", 0L);
        entry.vodItem = deserializeVodItem(obj.optJSONObject("vod"));
        entry.site = deserializeSite(obj.optJSONObject("site"));
        return entry;
    }

    private static JSONObject favoriteToJson(FavoriteEntry entry) throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("dramaKey", entry.dramaKey);
        obj.put("note", entry.note != null ? entry.note : "想看");
        obj.put("addedAt", entry.addedAt);
        obj.put("updatedAt", entry.updatedAt);
        if (entry.vodItem != null) {
            obj.put("vod", serializeVodItem(entry.vodItem));
        }
        if (entry.site != null) {
            obj.put("site", serializeSite(entry.site));
        }
        return obj;
    }

    private static FavoriteEntry favoriteFromJson(JSONObject obj) {
        if (obj == null) return null;
        FavoriteEntry entry = new FavoriteEntry();
        entry.dramaKey = obj.optString("dramaKey", "");
        entry.note = obj.optString("note", "想看");
        entry.addedAt = obj.optLong("addedAt", 0L);
        entry.updatedAt = obj.optLong("updatedAt", entry.addedAt);
        entry.vodItem = deserializeVodItem(obj.optJSONObject("vod"));
        entry.site = deserializeSite(obj.optJSONObject("site"));
        return entry;
    }

    public static JSONObject serializeSite(Site site) throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("key", site.key != null ? site.key : "");
        obj.put("name", site.name != null ? site.name : "");
        obj.put("type", site.type);
        obj.put("api", site.api != null ? site.api : "");
        obj.put("searchable", site.searchable);
        obj.put("ext", site.ext != null ? site.ext : "");
        return obj;
    }

    public static Site deserializeSite(JSONObject obj) {
        if (obj == null) return null;
        Site s = new Site();
        s.key = obj.optString("key", "");
        s.name = obj.optString("name", "");
        s.type = obj.optInt("type", 1);
        s.api = obj.optString("api", "");
        s.searchable = obj.optBoolean("searchable", true);
        s.ext = obj.optString("ext", "");
        if (TextUtils.isEmpty(s.key) && TextUtils.isEmpty(s.api) && TextUtils.isEmpty(s.name)) {
            return null;
        }
        return s;
    }

    public static JSONObject serializeVodItem(VodItem vod) throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("vodId", vod.vodId != null ? vod.vodId : "");
        obj.put("vodName", vod.vodName != null ? vod.vodName : "");
        obj.put("vodPic", vod.vodPic != null ? vod.vodPic : "");
        obj.put("vodRemarks", vod.vodRemarks != null ? vod.vodRemarks : "");
        obj.put("typeId", vod.typeId != null ? vod.typeId : "");
        obj.put("typeName", vod.typeName != null ? vod.typeName : "");
        obj.put("vodYear", vod.vodYear != null ? vod.vodYear : "");
        obj.put("vodArea", vod.vodArea != null ? vod.vodArea : "");
        obj.put("vodActor", vod.vodActor != null ? vod.vodActor : "");
        obj.put("vodDirector", vod.vodDirector != null ? vod.vodDirector : "");
        obj.put("vodContent", vod.vodContent != null ? vod.vodContent : "");
        obj.put("siteKey", vod.siteKey != null ? vod.siteKey : "");
        if (vod.playSources != null && !vod.playSources.isEmpty()) {
            JSONArray sourcesArr = new JSONArray();
            for (PlaySource src : vod.playSources) {
                if (src == null) continue;
                JSONObject sObj = new JSONObject();
                sObj.put("sourceName", src.sourceName != null ? src.sourceName : "");
                JSONArray epsArr = new JSONArray();
                if (src.episodes != null) {
                    for (PlayEpisode ep : src.episodes) {
                        if (ep == null) continue;
                        JSONObject eObj = new JSONObject();
                        eObj.put("title", ep.title != null ? ep.title : "");
                        eObj.put("url", ep.url != null ? ep.url : "");
                        epsArr.put(eObj);
                    }
                }
                sObj.put("episodes", epsArr);
                sourcesArr.put(sObj);
            }
            obj.put("playSources", sourcesArr);
        }
        return obj;
    }

    public static VodItem deserializeVodItem(JSONObject obj) {
        if (obj == null) return null;
        VodItem vod = new VodItem();
        vod.vodId = obj.optString("vodId", "");
        vod.vodName = obj.optString("vodName", "");
        vod.vodPic = obj.optString("vodPic", "");
        vod.vodRemarks = obj.optString("vodRemarks", "");
        vod.typeId = obj.optString("typeId", "");
        vod.typeName = obj.optString("typeName", "");
        vod.vodYear = obj.optString("vodYear", "");
        vod.vodArea = obj.optString("vodArea", "");
        vod.vodActor = obj.optString("vodActor", "");
        vod.vodDirector = obj.optString("vodDirector", "");
        vod.vodContent = obj.optString("vodContent", "");
        vod.siteKey = obj.optString("siteKey", "");
        JSONArray sourcesArr = obj.optJSONArray("playSources");
        if (sourcesArr != null) {
            List<PlaySource> sources = new ArrayList<>();
            for (int i = 0; i < sourcesArr.length(); i++) {
                JSONObject sObj = sourcesArr.optJSONObject(i);
                if (sObj == null) continue;
                PlaySource src = new PlaySource();
                src.sourceName = sObj.optString("sourceName", "");
                JSONArray epsArr = sObj.optJSONArray("episodes");
                if (epsArr != null) {
                    for (int j = 0; j < epsArr.length(); j++) {
                        JSONObject eObj = epsArr.optJSONObject(j);
                        if (eObj == null) continue;
                        src.episodes.add(new PlayEpisode(
                                eObj.optString("title", ""),
                                eObj.optString("url", "")
                        ));
                    }
                }
                if (!src.episodes.isEmpty()) {
                    sources.add(src);
                }
            }
            vod.playSources = sources;
        }
        return vod;
    }

    public static VodItem cloneVodItem(VodItem src) {
        if (src == null) return null;
        VodItem dst = new VodItem();
        dst.vodId = src.vodId != null ? src.vodId : "";
        dst.vodName = src.vodName != null ? src.vodName : "";
        dst.vodPic = src.vodPic != null ? src.vodPic : "";
        dst.vodRemarks = src.vodRemarks != null ? src.vodRemarks : "";
        dst.typeId = src.typeId != null ? src.typeId : "";
        dst.typeName = src.typeName != null ? src.typeName : "";
        dst.vodYear = src.vodYear != null ? src.vodYear : "";
        dst.vodArea = src.vodArea != null ? src.vodArea : "";
        dst.vodActor = src.vodActor != null ? src.vodActor : "";
        dst.vodDirector = src.vodDirector != null ? src.vodDirector : "";
        dst.vodContent = src.vodContent != null ? src.vodContent : "";
        dst.siteKey = src.siteKey != null ? src.siteKey : "";
        dst.playSources = clonePlaySources(src.playSources);
        return dst;
    }

    public static List<PlaySource> clonePlaySources(List<PlaySource> list) {
        List<PlaySource> out = new ArrayList<>();
        if (list == null) return out;
        for (PlaySource s : list) {
            if (s == null) continue;
            PlaySource copy = new PlaySource();
            copy.sourceName = s.sourceName != null ? s.sourceName : "";
            if (s.episodes != null) {
                for (PlayEpisode ep : s.episodes) {
                    if (ep != null) {
                        copy.episodes.add(new PlayEpisode(ep.title, ep.url));
                    }
                }
            }
            out.add(copy);
        }
        return out;
    }

    public static Site cloneSite(Site src) {
        if (src == null) return null;
        Site dst = new Site();
        dst.key = src.key != null ? src.key : "";
        dst.name = src.name != null ? src.name : "";
        dst.type = src.type;
        dst.api = src.api != null ? src.api : "";
        dst.searchable = src.searchable;
        dst.ext = src.ext != null ? src.ext : "";
        return dst;
    }

    public static String formatRelativeTime(long timestampMs) {
        if (timestampMs <= 0L) return "";
        long diff = Math.max(0L, System.currentTimeMillis() - timestampMs);
        long minutes = diff / 60_000L;
        if (minutes < 1) return "刚刚";
        if (minutes < 60) return minutes + " 分钟前";
        long hours = minutes / 60;
        if (hours < 24) return hours + " 小时前";
        long days = hours / 24;
        if (days == 1) return "昨天";
        if (days < 30) return days + " 天前";
        long months = days / 30;
        if (months < 12) return months + " 个月前";
        return (months / 12) + " 年前";
    }

    public static String formatDuration(long ms) {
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
}
