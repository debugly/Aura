package com.debugly.aura.mobile;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;

import com.debugly.aura.tv.model.TVBoxModels.Site;
import com.debugly.aura.tv.model.TVBoxModels.VodItem;
import com.debugly.aura.tv.source.TVBoxSourceManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Offline episode download manager for mobile Aura.
 * - Supports both HLS (.m3u8 with master variants, AES-128 decryption, #EXT-X-MAP, discontinuity)
 *   and direct progressive media streams (.mp4 / .mkv / .ts / .flv with Range resume).
 * - Persists versioned task metadata in {@code filesDir/aura_user_data/downloads.json}.
 * - Stores local offline media under {@code filesDir/aura_downloads/<taskId>/}.
 */
public final class MobileDownloadManager {

    public static final int STATUS_QUEUED = 0;
    public static final int STATUS_DOWNLOADING = 1;
    public static final int STATUS_PAUSED = 2;
    public static final int STATUS_COMPLETED = 3;
    public static final int STATUS_FAILED = 4;

    private static final String FILE_DOWNLOADS = "downloads.json";
    private static final String DIR_DOWNLOADS = "aura_downloads";
    private static final String DIR_POSTERS = "posters";
    private static final int MAX_CONCURRENT_TASKS = 2;
    private static final int HLS_SEGMENT_THREADS = 3;
    private static final int SEGMENT_MAX_RETRIES = 4;
    private static final int PLAYLIST_MAX_RETRIES = 3;
    private static final int DIRECT_MAX_RETRIES = 4;
    private static final int TASK_MAX_AUTO_RETRIES = 3;
    private static final long[] TASK_RETRY_BACKOFF_MS = new long[]{2000L, 5000L, 10000L};

    public interface DownloadListener {
        void onDownloadsChanged();
    }

    public static final class DownloadTask {
        public String taskId = "";
        public String dramaKey = "";
        public VodItem vodItem;
        public Site site;
        public String sourceName = "";
        public int sourceIndex = 0;
        public int episodeIndex = 0;
        public String episodeTitle = "";
        public String rawUrl = "";
        public String resolvedUrl = "";
        public String localPath = "";
        public String localPosterPath = "";
        public boolean isHls = false;
        public int status = STATUS_QUEUED;
        public int progress = 0;
        public int completedSegments = 0;
        public int totalSegments = 0;
        public long downloadedBytes = 0L;
        public long totalBytes = 0L;
        public int retryAttempt = 0;
        public String errorMessage = "";
        public long createdAt = 0L;
        public long updatedAt = 0L;
        public long completedAt = 0L;

        public String getDramaTitle() {
            if (vodItem != null && !TextUtils.isEmpty(vodItem.vodName)) {
                return vodItem.vodName;
            }
            return MobileProfilePanel.extractShortEpisodeLabel(episodeTitle, episodeIndex);
        }

        public String getBestPosterPathOrUrl() {
            if (!TextUtils.isEmpty(localPosterPath) && new File(localPosterPath).exists()) {
                return localPosterPath;
            }
            return vodItem != null && vodItem.vodPic != null ? vodItem.vodPic : "";
        }

        public boolean isLocalFileReady() {
            return status == STATUS_COMPLETED
                    && !TextUtils.isEmpty(localPath)
                    && new File(localPath).exists();
        }
    }

    public static final class DownloadAlbumGroup {
        public final String albumKey;
        public String title = "";
        public String posterPathOrUrl = "";
        public String sourceName = "";
        public final List<DownloadTask> tasks = new ArrayList<>();
        public int completedCount = 0;
        public int activeCount = 0;
        public int pausedCount = 0;
        public int failedCount = 0;
        public long totalDownloadedBytes = 0L;
        public long latestCreatedAt = 0L;
        public long latestUpdatedAt = 0L;
        public int aggregateProgress = 0;

        public DownloadAlbumGroup(String albumKey) {
            this.albumKey = albumKey != null ? albumKey : "";
        }
    }

    public static String resolveAlbumKey(DownloadTask task) {
        if (task == null) return "";
        if (!TextUtils.isEmpty(task.dramaKey)) {
            return task.dramaKey;
        }
        String title = task.getDramaTitle();
        return !TextUtils.isEmpty(title) ? ("title:" + title) : task.taskId;
    }

    public static List<DownloadAlbumGroup> groupTasksByAlbum(List<DownloadTask> tasks) {
        List<DownloadAlbumGroup> groups = new ArrayList<>();
        if (tasks == null || tasks.isEmpty()) {
            return groups;
        }
        Map<String, DownloadAlbumGroup> map = new LinkedHashMap<>();
        for (DownloadTask t : tasks) {
            if (t == null) continue;
            String key = resolveAlbumKey(t);
            DownloadAlbumGroup g = map.get(key);
            if (g == null) {
                g = new DownloadAlbumGroup(key);
                map.put(key, g);
                groups.add(g);
            }
            g.tasks.add(t);
            if (TextUtils.isEmpty(g.title)) {
                g.title = t.getDramaTitle();
            }
            if (TextUtils.isEmpty(g.posterPathOrUrl)) {
                g.posterPathOrUrl = t.getBestPosterPathOrUrl();
            }
            if (TextUtils.isEmpty(g.sourceName) && !TextUtils.isEmpty(t.sourceName)) {
                g.sourceName = t.sourceName;
            }
            if (t.isLocalFileReady()) {
                g.completedCount++;
            } else if (t.status == STATUS_DOWNLOADING || t.status == STATUS_QUEUED) {
                g.activeCount++;
            } else if (t.status == STATUS_PAUSED) {
                g.pausedCount++;
            } else {
                g.failedCount++;
            }
            g.totalDownloadedBytes += Math.max(0L, t.downloadedBytes);
            if (t.createdAt > g.latestCreatedAt) {
                g.latestCreatedAt = t.createdAt;
            }
            long ts = Math.max(t.updatedAt, t.createdAt);
            if (ts > g.latestUpdatedAt) {
                g.latestUpdatedAt = ts;
            }
        }
        for (DownloadAlbumGroup g : groups) {
            Collections.sort(g.tasks, new Comparator<DownloadTask>() {
                @Override
                public int compare(DownloadTask a, DownloadTask b) {
                    int cmp = Integer.compare(a.episodeIndex, b.episodeIndex);
                    if (cmp != 0) return cmp;
                    return Long.compare(a.createdAt, b.createdAt);
                }
            });
            int totalPct = 0;
            for (DownloadTask t : g.tasks) {
                totalPct += t.isLocalFileReady() ? 100 : Math.max(0, Math.min(100, t.progress));
            }
            g.aggregateProgress = g.tasks.isEmpty() ? 0 : (totalPct / g.tasks.size());
        }
        Collections.sort(groups, new Comparator<DownloadAlbumGroup>() {
            @Override
            public int compare(DownloadAlbumGroup a, DownloadAlbumGroup b) {
                return Long.compare(b.latestCreatedAt, a.latestCreatedAt);
            }
        });
        return groups;
    }

    private static volatile MobileDownloadManager sInstance;

    private final Context mAppContext;
    private final File mDownloadsFile;
    private final File mDownloadsDir;
    private final File mPostersDir;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mTaskExecutor = Executors.newFixedThreadPool(MAX_CONCURRENT_TASKS);
    private final ExecutorService mPersistExecutor = Executors.newSingleThreadExecutor();
    private final CopyOnWriteArrayList<DownloadListener> mListeners = new CopyOnWriteArrayList<>();

    private final Object mLock = new Object();
    private final List<DownloadTask> mTasks = new ArrayList<>();
    private final ConcurrentHashMap<String, AtomicBoolean> mActiveCancels = new ConcurrentHashMap<>();
    private long mUpdatedAt = 0L;

    public static MobileDownloadManager getInstance(Context context) {
        if (sInstance == null) {
            synchronized (MobileDownloadManager.class) {
                if (sInstance == null) {
                    sInstance = new MobileDownloadManager(context.getApplicationContext());
                }
            }
        }
        return sInstance;
    }

    private MobileDownloadManager(Context appContext) {
        mAppContext = appContext;
        mDownloadsFile = new File(MobileUserStore.getInstance(appContext).getDataDir(), FILE_DOWNLOADS);
        mDownloadsDir = new File(appContext.getFilesDir(), DIR_DOWNLOADS);
        mPostersDir = new File(mDownloadsDir, DIR_POSTERS);
        if (!mDownloadsDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mDownloadsDir.mkdirs();
        }
        if (!mPostersDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mPostersDir.mkdirs();
        }
        loadTasksFromDisk();
        MobileDownloadNotifier.ensureChannel(appContext);
    }

    public File getDownloadsFile() {
        return mDownloadsFile;
    }

    public void addListener(DownloadListener listener) {
        if (listener != null && !mListeners.contains(listener)) {
            mListeners.add(listener);
        }
    }

    public void removeListener(DownloadListener listener) {
        if (listener != null) {
            mListeners.remove(listener);
        }
    }

    private void notifyListeners() {
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                for (DownloadListener l : mListeners) {
                    l.onDownloadsChanged();
                }
            }
        });
    }

    // ==================== Task Queries ====================

    public static String buildTaskId(String dramaKey, String sourceName, int episodeIndex, String episodeTitle, String rawUrl) {
        String sig = (dramaKey != null ? dramaKey : "")
                + "|" + (sourceName != null ? sourceName : "")
                + "|" + episodeIndex
                + "|" + (episodeTitle != null ? episodeTitle : "")
                + "|" + (rawUrl != null ? rawUrl : "");
        return "dl_" + sha256Hex(sig).substring(0, 16);
    }

    public List<DownloadTask> getAllTasks() {
        synchronized (mLock) {
            List<DownloadTask> copy = new ArrayList<>(mTasks.size());
            for (DownloadTask t : mTasks) {
                copy.add(cloneTaskSnapshot(t));
            }
            return copy;
        }
    }

    public int getTotalTaskCount() {
        synchronized (mLock) {
            return mTasks.size();
        }
    }

    public int getActiveDownloadCount() {
        int count = 0;
        synchronized (mLock) {
            for (DownloadTask t : mTasks) {
                if (t.status == STATUS_QUEUED || t.status == STATUS_DOWNLOADING) {
                    count++;
                }
            }
        }
        return count;
    }

    public int getCompletedCount() {
        int count = 0;
        synchronized (mLock) {
            for (DownloadTask t : mTasks) {
                if (t.isLocalFileReady()) {
                    count++;
                }
            }
        }
        return count;
    }

    public int getCompletedCountForDrama(String dramaKey) {
        if (TextUtils.isEmpty(dramaKey)) return 0;
        int count = 0;
        synchronized (mLock) {
            for (DownloadTask t : mTasks) {
                if (dramaKey.equals(t.dramaKey) && t.isLocalFileReady()) {
                    count++;
                }
            }
        }
        return count;
    }

    public long getTotalDownloadedBytes() {
        long sum = 0L;
        synchronized (mLock) {
            for (DownloadTask t : mTasks) {
                sum += Math.max(0L, t.downloadedBytes);
            }
        }
        return sum;
    }

    public List<DownloadTask> getCompletedTasksForDrama(String dramaKey) {
        List<DownloadTask> out = new ArrayList<>();
        if (TextUtils.isEmpty(dramaKey)) return out;
        synchronized (mLock) {
            for (DownloadTask t : mTasks) {
                if (dramaKey.equals(t.dramaKey) && t.isLocalFileReady()) {
                    out.add(cloneTaskSnapshot(t));
                }
            }
        }
        Collections.sort(out, new Comparator<DownloadTask>() {
            @Override
            public int compare(DownloadTask a, DownloadTask b) {
                return Integer.compare(a.episodeIndex, b.episodeIndex);
            }
        });
        return out;
    }

    public DownloadTask findTask(String dramaKey, String sourceName, int episodeIndex, String episodeTitle, String rawUrl) {
        String exactId = buildTaskId(dramaKey, sourceName, episodeIndex, episodeTitle, rawUrl);
        synchronized (mLock) {
            for (DownloadTask t : mTasks) {
                if (exactId.equals(t.taskId)) {
                    return cloneTaskSnapshot(t);
                }
            }
            // Secondary match by dramaKey + sourceName + episodeIndex
            if (!TextUtils.isEmpty(dramaKey)) {
                for (DownloadTask t : mTasks) {
                    if (dramaKey.equals(t.dramaKey)
                            && TextUtils.equals(sourceName != null ? sourceName : "", t.sourceName)
                            && t.episodeIndex == episodeIndex) {
                        return cloneTaskSnapshot(t);
                    }
                }
                // Match by dramaKey + episodeTitle across lines
                if (!TextUtils.isEmpty(episodeTitle)) {
                    for (DownloadTask t : mTasks) {
                        if (dramaKey.equals(t.dramaKey) && episodeTitle.equals(t.episodeTitle)) {
                            return cloneTaskSnapshot(t);
                        }
                    }
                }
            }
            // Fallback match by raw/resolved URL
            if (!TextUtils.isEmpty(rawUrl)) {
                for (DownloadTask t : mTasks) {
                    if (rawUrl.equals(t.rawUrl) || rawUrl.equals(t.resolvedUrl)) {
                        return cloneTaskSnapshot(t);
                    }
                }
            }
        }
        return null;
    }

    /**
     * Returns the absolute local file path if this episode has finished downloading and exists on disk.
     */
    public String getCompletedLocalPath(String dramaKey, String sourceName, int episodeIndex, String episodeTitle, String rawUrl) {
        DownloadTask task = findTask(dramaKey, sourceName, episodeIndex, episodeTitle, rawUrl);
        if (task != null && task.isLocalFileReady()) {
            return task.localPath;
        }
        return null;
    }

    // ==================== Queue / Control API ====================

    public DownloadTask enqueueDownload(
            VodItem vodItem,
            Site site,
            String sourceName,
            int sourceIndex,
            int episodeIndex,
            String episodeTitle,
            String rawUrl
    ) {
        if (TextUtils.isEmpty(rawUrl) || rawUrl.startsWith("/") || rawUrl.startsWith("file://")) {
            return null;
        }
        String dramaKey = MobileUserStore.buildDramaKey(vodItem, site, episodeTitle, rawUrl);
        String taskId = buildTaskId(dramaKey, sourceName, episodeIndex, episodeTitle, rawUrl);
        long now = System.currentTimeMillis();

        final DownloadTask target;
        boolean shouldSchedule = false;
        synchronized (mLock) {
            DownloadTask existing = findTaskLockedById(taskId);
            if (existing == null) {
                existing = findTaskLockedByDramaEp(dramaKey, sourceName, episodeIndex);
            }
            if (existing != null) {
                if (existing.isLocalFileReady()) {
                    return cloneTaskSnapshot(existing);
                }
                if (existing.status == STATUS_QUEUED || existing.status == STATUS_DOWNLOADING) {
                    return cloneTaskSnapshot(existing);
                }
                // Resume paused / failed task
                existing.status = STATUS_QUEUED;
                existing.errorMessage = "";
                existing.updatedAt = now;
                if (vodItem != null) {
                    existing.vodItem = MobileUserStore.cloneVodItem(vodItem);
                }
                if (site != null) {
                    existing.site = MobileUserStore.cloneSite(site);
                }
                target = existing;
                shouldSchedule = true;
            } else {
                DownloadTask task = new DownloadTask();
                task.taskId = taskId;
                task.dramaKey = dramaKey;
                task.vodItem = MobileUserStore.cloneVodItem(vodItem);
                if (task.vodItem == null) {
                    VodItem synthetic = new VodItem();
                    synthetic.vodName = !TextUtils.isEmpty(episodeTitle) ? episodeTitle : "点播影片";
                    task.vodItem = synthetic;
                }
                task.site = MobileUserStore.cloneSite(site);
                task.sourceName = sourceName != null ? sourceName : "";
                task.sourceIndex = Math.max(0, sourceIndex);
                task.episodeIndex = Math.max(0, episodeIndex);
                task.episodeTitle = episodeTitle != null ? episodeTitle : ("第 " + (episodeIndex + 1) + " 集");
                task.rawUrl = rawUrl;
                task.status = STATUS_QUEUED;
                task.createdAt = now;
                task.updatedAt = now;
                mTasks.add(0, task);
                target = task;
                shouldSchedule = true;
            }
            mUpdatedAt = now;
            schedulePersistLocked();
        }

        notifyListeners();
        if (shouldSchedule) {
            MobileDownloadNotifier.cancelTaskNotification(mAppContext, target.taskId);
            submitTaskForExecution(target.taskId);
        }
        return cloneTaskSnapshot(target);
    }

    public void pauseTask(String taskId) {
        if (TextUtils.isEmpty(taskId)) return;
        AtomicBoolean cancel = mActiveCancels.get(taskId);
        if (cancel != null) {
            cancel.set(true);
        }
        synchronized (mLock) {
            DownloadTask t = findTaskLockedById(taskId);
            if (t != null && (t.status == STATUS_QUEUED || t.status == STATUS_DOWNLOADING)) {
                t.status = STATUS_PAUSED;
                t.updatedAt = System.currentTimeMillis();
                mUpdatedAt = t.updatedAt;
                schedulePersistLocked();
            }
        }
        notifyListeners();
    }

    public void resumeTask(String taskId) {
        if (TextUtils.isEmpty(taskId)) return;
        boolean shouldRun = false;
        synchronized (mLock) {
            DownloadTask t = findTaskLockedById(taskId);
            if (t != null && (t.status == STATUS_PAUSED || t.status == STATUS_FAILED)) {
                t.status = STATUS_QUEUED;
                t.errorMessage = "";
                t.updatedAt = System.currentTimeMillis();
                mUpdatedAt = t.updatedAt;
                schedulePersistLocked();
                shouldRun = true;
            }
        }
        notifyListeners();
        if (shouldRun) {
            MobileDownloadNotifier.cancelTaskNotification(mAppContext, taskId);
            submitTaskForExecution(taskId);
        }
    }

    public void deleteTask(final String taskId) {
        if (TextUtils.isEmpty(taskId)) return;
        AtomicBoolean cancel = mActiveCancels.remove(taskId);
        if (cancel != null) {
            cancel.set(true);
        }
        synchronized (mLock) {
            for (int i = mTasks.size() - 1; i >= 0; i--) {
                if (taskId.equals(mTasks.get(i).taskId)) {
                    mTasks.remove(i);
                }
            }
            mUpdatedAt = System.currentTimeMillis();
            schedulePersistLocked();
        }
        notifyListeners();
        MobileDownloadNotifier.cancelTaskNotification(mAppContext, taskId);
        mPersistExecutor.execute(new Runnable() {
            @Override
            public void run() {
                deleteDirectoryRecursively(new File(mDownloadsDir, taskId));
            }
        });
    }

    public void deleteAlbum(String albumKey) {
        if (TextUtils.isEmpty(albumKey)) return;
        final List<String> removedIds = new ArrayList<>();
        synchronized (mLock) {
            Iterator<DownloadTask> it = mTasks.iterator();
            while (it.hasNext()) {
                DownloadTask t = it.next();
                if (albumKey.equals(resolveAlbumKey(t))) {
                    removedIds.add(t.taskId);
                    AtomicBoolean cancel = mActiveCancels.remove(t.taskId);
                    if (cancel != null) {
                        cancel.set(true);
                    }
                    it.remove();
                }
            }
            if (removedIds.isEmpty()) {
                return;
            }
            mUpdatedAt = System.currentTimeMillis();
            schedulePersistLocked();
        }
        notifyListeners();
        for (String id : removedIds) {
            MobileDownloadNotifier.cancelTaskNotification(mAppContext, id);
        }
        mPersistExecutor.execute(new Runnable() {
            @Override
            public void run() {
                for (String id : removedIds) {
                    deleteDirectoryRecursively(new File(mDownloadsDir, id));
                }
            }
        });
    }

    public void clearAllDownloads() {
        final List<String> taskIds = new ArrayList<>();
        synchronized (mLock) {
            for (DownloadTask t : mTasks) {
                taskIds.add(t.taskId);
                AtomicBoolean cancel = mActiveCancels.remove(t.taskId);
                if (cancel != null) {
                    cancel.set(true);
                }
            }
            mTasks.clear();
            mUpdatedAt = System.currentTimeMillis();
            schedulePersistLocked();
        }
        notifyListeners();
        MobileDownloadNotifier.cancelAll(mAppContext);
        mPersistExecutor.execute(new Runnable() {
            @Override
            public void run() {
                for (String id : taskIds) {
                    deleteDirectoryRecursively(new File(mDownloadsDir, id));
                }
                deleteDirectoryRecursively(mPostersDir);
                //noinspection ResultOfMethodCallIgnored
                mPostersDir.mkdirs();
            }
        });
    }

    // ==================== Download Execution Engine ====================

    private void submitTaskForExecution(final String taskId) {
        final AtomicBoolean cancelFlag = new AtomicBoolean(false);
        mActiveCancels.put(taskId, cancelFlag);
        mTaskExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    runDownloadTask(taskId, cancelFlag);
                } finally {
                    mActiveCancels.remove(taskId, cancelFlag);
                }
            }
        });
    }

    private void runDownloadTask(String taskId, AtomicBoolean cancelFlag) {
        DownloadTask snapshot;
        synchronized (mLock) {
            DownloadTask t = findTaskLockedById(taskId);
            if (t == null || t.status != STATUS_QUEUED || cancelFlag.get()) {
                return;
            }
            t.status = STATUS_DOWNLOADING;
            t.retryAttempt = 0;
            t.errorMessage = "";
            t.updatedAt = System.currentTimeMillis();
            mUpdatedAt = t.updatedAt;
            schedulePersistLocked();
            snapshot = cloneTaskSnapshot(t);
        }
        notifyListeners();

        File taskDir = new File(mDownloadsDir, taskId);
        if (!taskDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            taskDir.mkdirs();
        }

        // Cache poster locally for offline display
        cachePosterIfAvailable(taskId, snapshot.vodItem != null ? snapshot.vodItem.vodPic : null);

        Exception lastTaskError = null;
        for (int taskAttempt = 0; taskAttempt <= TASK_MAX_AUTO_RETRIES; taskAttempt++) {
            if (cancelFlag.get()) {
                markPausedIfNotDeleted(taskId);
                return;
            }
            if (taskAttempt > 0) {
                long delayMs = TASK_RETRY_BACKOFF_MS[Math.min(taskAttempt - 1, TASK_RETRY_BACKOFF_MS.length - 1)];
                updateTaskRetryState(taskId, taskAttempt,
                        "网络波动，第 " + taskAttempt + "/" + TASK_MAX_AUTO_RETRIES + " 次自动重试中…");
                if (!sleepCancelable(delayMs, cancelFlag)) {
                    markPausedIfNotDeleted(taskId);
                    return;
                }
            }

            try {
                // Step 1: Resolve web share pages if needed (retryable on transient error)
                String resolved;
                synchronized (mLock) {
                    DownloadTask cur = findTaskLockedById(taskId);
                    if (cur == null) return;
                    resolved = cur.resolvedUrl;
                }
                if (TextUtils.isEmpty(resolved)) {
                    resolved = TVBoxSourceManager.getInstance(mAppContext).resolvePlayableUrlSync(snapshot.rawUrl);
                }
                if (TextUtils.isEmpty(resolved)) {
                    throw new Exception("无法解析下载地址");
                }
                synchronized (mLock) {
                    DownloadTask t = findTaskLockedById(taskId);
                    if (t == null) return;
                    t.resolvedUrl = resolved;
                    t.retryAttempt = 0;
                    t.errorMessage = "";
                }
                if (taskAttempt > 0) {
                    notifyListeners();
                }

                if (cancelFlag.get()) {
                    markPausedIfNotDeleted(taskId);
                    return;
                }

                // Step 2: Detect HLS (.m3u8) vs direct stream
                boolean looksHls = isLikelyHlsUrl(resolved);
                String preloadedPlaylist = null;
                String effectiveUrl = resolved;

                if (!looksHls) {
                    ProbeResult probe = probeStreamTypeWithRetry(resolved, cancelFlag);
                    if (cancelFlag.get()) {
                        markPausedIfNotDeleted(taskId);
                        return;
                    }
                    if (probe != null && probe.isHls) {
                        looksHls = true;
                        preloadedPlaylist = probe.playlistText;
                        if (!TextUtils.isEmpty(probe.finalUrl)) {
                            effectiveUrl = probe.finalUrl;
                        }
                    }
                }

                if (looksHls) {
                    downloadHlsStream(taskId, effectiveUrl, preloadedPlaylist, taskDir, cancelFlag);
                } else {
                    downloadDirectStream(taskId, effectiveUrl, taskDir, cancelFlag);
                }
                return; // Completed or cleanly paused
            } catch (NonRetryableHttpException nonRetryable) {
                lastTaskError = nonRetryable;
                break;
            } catch (Exception e) {
                if (cancelFlag.get()) {
                    markPausedIfNotDeleted(taskId);
                    return;
                }
                lastTaskError = e;
            }
        }

        if (cancelFlag.get()) {
            markPausedIfNotDeleted(taskId);
            return;
        }
        String msg = lastTaskError != null && !TextUtils.isEmpty(lastTaskError.getMessage())
                ? lastTaskError.getMessage()
                : "下载失败";
        DownloadTask failedSnapshot = null;
        synchronized (mLock) {
            DownloadTask t = findTaskLockedById(taskId);
            if (t != null && t.status != STATUS_PAUSED && t.status != STATUS_COMPLETED) {
                t.status = STATUS_FAILED;
                t.retryAttempt = 0;
                t.errorMessage = msg;
                t.updatedAt = System.currentTimeMillis();
                mUpdatedAt = t.updatedAt;
                schedulePersistLocked();
                failedSnapshot = cloneTaskSnapshot(t);
            }
        }
        notifyListeners();
        if (failedSnapshot != null) {
            MobileDownloadNotifier.notifyDownloadFailed(mAppContext, failedSnapshot, msg);
        }
    }

    private void cachePosterIfAvailable(String taskId, String posterUrl) {
        if (TextUtils.isEmpty(posterUrl) || posterUrl.startsWith("/") || posterUrl.startsWith("file://")) {
            return;
        }
        try {
            String name = sha256Hex(posterUrl).substring(0, 16) + ".img";
            File posterFile = new File(mPostersDir, name);
            if (!posterFile.exists() || posterFile.length() == 0) {
                HttpURLConnection conn = TVBoxSourceManager.openHttpConnection(new URL(posterUrl), 8000, 12000);
                try {
                    if (conn.getResponseCode() < 400) {
                        byte[] bytes;
                        try (InputStream in = conn.getInputStream()) {
                            bytes = readStreamBytes(in, 4 * 1024 * 1024);
                        }
                        if (bytes.length > 0) {
                            try (FileOutputStream fos = new FileOutputStream(posterFile)) {
                                fos.write(bytes);
                            }
                        }
                    }
                } finally {
                    conn.disconnect();
                }
            }
            if (posterFile.exists() && posterFile.length() > 0) {
                synchronized (mLock) {
                    DownloadTask t = findTaskLockedById(taskId);
                    if (t != null) {
                        t.localPosterPath = posterFile.getAbsolutePath();
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    // ==================== HLS (.m3u8) Downloader ====================

    private static final class HlsSegment {
        final int index;
        final long sequenceNumber;
        final String remoteUrl;
        final String localFileName;
        final byte[] aesKey;
        final byte[] explicitIv;

        HlsSegment(int index, long sequenceNumber, String remoteUrl, String localFileName,
                   byte[] aesKey, byte[] explicitIv) {
            this.index = index;
            this.sequenceNumber = sequenceNumber;
            this.remoteUrl = remoteUrl;
            this.localFileName = localFileName;
            this.aesKey = aesKey;
            this.explicitIv = explicitIv;
        }
    }

    private void downloadHlsStream(
            final String taskId,
            String playlistUrl,
            String preloadedText,
            final File taskDir,
            final AtomicBoolean cancelFlag
    ) throws Exception {
        synchronized (mLock) {
            DownloadTask t = findTaskLockedById(taskId);
            if (t != null) t.isHls = true;
        }

        // Resolve master playlist variants up to 4 levels
        String currentUrl = playlistUrl;
        String text = preloadedText;
        for (int depth = 0; depth < 4; depth++) {
            if (cancelFlag.get()) {
                markPausedIfNotDeleted(taskId);
                return;
            }
            if (TextUtils.isEmpty(text)) {
                FetchedText fetched = fetchTextWithFinalUrlRetry(currentUrl, cancelFlag);
                if (fetched == null) {
                    markPausedIfNotDeleted(taskId);
                    return;
                }
                text = fetched.text;
                if (!TextUtils.isEmpty(fetched.finalUrl)) {
                    currentUrl = fetched.finalUrl;
                }
            }
            if (text.startsWith("\uFEFF")) {
                text = text.substring(1);
            }
            String variantUrl = pickBestMasterVariantUrl(text, currentUrl);
            if (variantUrl == null) {
                break;
            }
            currentUrl = variantUrl;
            text = null;
        }

        if (TextUtils.isEmpty(text) || !text.contains("#EXT")) {
            throw new Exception("M3U8 播放列表无效");
        }

        String[] rawLines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        final List<String> outputManifestLines = new ArrayList<>();
        final List<HlsSegment> segments = new ArrayList<>();
        final Map<String, byte[]> keyCache = new HashMap<>();

        long mediaSequence = 0L;
        int segmentIdx = 0;
        int initMapIdx = 0;
        boolean hasInitMap = false;
        byte[] currentKey = null;
        byte[] currentIv = null;
        boolean wroteHeader = false;

        for (String rawLine : rawLines) {
            if (cancelFlag.get()) {
                markPausedIfNotDeleted(taskId);
                return;
            }
            String line = rawLine.trim();
            if (line.isEmpty()) continue;

            if (line.startsWith("#EXTM3U")) {
                if (!wroteHeader) {
                    outputManifestLines.add("#EXTM3U");
                    wroteHeader = true;
                }
                continue;
            }
            if (!wroteHeader) {
                outputManifestLines.add("#EXTM3U");
                wroteHeader = true;
            }

            if (line.startsWith("#EXT-X-VERSION:")
                    || line.startsWith("#EXT-X-TARGETDURATION:")
                    || line.startsWith("#EXT-X-PLAYLIST-TYPE:")
                    || line.startsWith("#EXT-X-DISCONTINUITY")
                    || line.startsWith("#EXTINF:")) {
                outputManifestLines.add(line);
                continue;
            }

            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                try {
                    mediaSequence = Long.parseLong(line.substring("#EXT-X-MEDIA-SEQUENCE:".length()).trim());
                } catch (Exception ignored) {
                }
                outputManifestLines.add(line);
                continue;
            }

            if (line.startsWith("#EXT-X-KEY:")) {
                String method = extractAttr(line, "METHOD");
                if ("NONE".equalsIgnoreCase(method) || TextUtils.isEmpty(method)) {
                    currentKey = null;
                    currentIv = null;
                } else if ("AES-128".equalsIgnoreCase(method)) {
                    String uriAttr = extractQuotedAttr(line, "URI");
                    if (!TextUtils.isEmpty(uriAttr)) {
                        String keyUrl = resolveRelativeUrl(currentUrl, uriAttr);
                        byte[] keyBytes = keyCache.get(keyUrl);
                        if (keyBytes == null) {
                            keyBytes = fetchBytesWithRetry(keyUrl, cancelFlag);
                            if (keyBytes == null || keyBytes.length != 16) {
                                throw new Exception("无法获取 HLS 加密密钥");
                            }
                            keyCache.put(keyUrl, keyBytes);
                        }
                        currentKey = keyBytes;
                        String ivAttr = extractAttr(line, "IV");
                        currentIv = parseHexIv(ivAttr);
                    }
                } else {
                    throw new Exception("暂不支持加密方式: " + method);
                }
                // Omit #EXT-X-KEY in local manifest because segments are decrypted locally
                continue;
            }

            if (line.startsWith("#EXT-X-MAP:")) {
                String uriAttr = extractQuotedAttr(line, "URI");
                if (!TextUtils.isEmpty(uriAttr)) {
                    String mapUrl = resolveRelativeUrl(currentUrl, uriAttr);
                    String localMapName = "init_" + (initMapIdx++) + ".mp4";
                    File mapFile = new File(taskDir, localMapName);
                    if (!mapFile.exists() || mapFile.length() == 0) {
                        byte[] mapBytes = fetchBytesWithRetry(mapUrl, cancelFlag);
                        if (mapBytes == null || mapBytes.length == 0) {
                            throw new Exception("无法下载初始化分片");
                        }
                        writeBytesAtomically(mapFile, mapBytes);
                    }
                    hasInitMap = true;
                    outputManifestLines.add("#EXT-X-MAP:URI=\"" + localMapName + "\"");
                }
                continue;
            }

            if (line.startsWith("#EXT-X-ENDLIST")) {
                continue;
            }

            if (line.startsWith("#")) {
                // Skip unknown/remote-referencing tags
                continue;
            }

            // Media segment URI line
            String segUrl = resolveRelativeUrl(currentUrl, line);
            String ext = hasInitMap ? ".m4s" : ".ts";
            String localName = String.format(Locale.US, "seg_%05d%s", segmentIdx, ext);
            segments.add(new HlsSegment(
                    segmentIdx,
                    mediaSequence + segmentIdx,
                    segUrl,
                    localName,
                    currentKey,
                    currentIv
            ));
            outputManifestLines.add(localName);
            segmentIdx++;
        }

        if (segments.isEmpty()) {
            throw new Exception("未解析到可下载的视频分片");
        }

        outputManifestLines.add("#EXT-X-ENDLIST");

        final int totalSegs = segments.size();
        final AtomicInteger completedSegs = new AtomicInteger(0);
        final AtomicLong downloadedBytes = new AtomicLong(0L);
        final AtomicInteger nextIndex = new AtomicInteger(0);
        final AtomicReference<Exception> firstError = new AtomicReference<>(null);
        final AtomicLong lastUiUpdateMs = new AtomicLong(0L);

        // Pre-count already downloaded segments for seamless resume
        final boolean[] alreadyDone = new boolean[totalSegs];
        for (int i = 0; i < totalSegs; i++) {
            File segFile = new File(taskDir, segments.get(i).localFileName);
            if (segFile.exists() && segFile.length() > 0) {
                alreadyDone[i] = true;
                completedSegs.incrementAndGet();
                downloadedBytes.addAndGet(segFile.length());
            }
        }

        updateTaskProgress(taskId, completedSegs.get(), totalSegs, downloadedBytes.get(), 0L, true);

        int workerCount = Math.min(HLS_SEGMENT_THREADS, Math.max(1, totalSegs - completedSegs.get()));
        ExecutorService segPool = Executors.newFixedThreadPool(workerCount);
        final CountDownLatch latch = new CountDownLatch(workerCount);

        for (int w = 0; w < workerCount; w++) {
            segPool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        while (!cancelFlag.get() && firstError.get() == null) {
                            int idx = nextIndex.getAndIncrement();
                            if (idx >= totalSegs) break;
                            if (alreadyDone[idx]) continue;

                            HlsSegment seg = segments.get(idx);
                            File segFile = new File(taskDir, seg.localFileName);
                            byte[] raw = fetchBytesWithRetry(seg.remoteUrl, cancelFlag);
                            if (cancelFlag.get()) {
                                return;
                            }
                            if (raw == null || raw.length == 0) {
                                throw new Exception("分片 #" + (idx + 1) + " 下载失败");
                            }
                            byte[] finalBytes = seg.aesKey != null
                                    ? decryptAes128(raw, seg.aesKey, seg.explicitIv, seg.sequenceNumber)
                                    : raw;
                            writeBytesAtomically(segFile, finalBytes);

                            int done = completedSegs.incrementAndGet();
                            long bytes = downloadedBytes.addAndGet(finalBytes.length);
                            long nowMs = SystemClock.elapsedRealtime();
                            long prevMs = lastUiUpdateMs.get();
                            if (done == totalSegs || (nowMs - prevMs >= 260L && lastUiUpdateMs.compareAndSet(prevMs, nowMs))) {
                                updateTaskProgress(taskId, done, totalSegs, bytes, 0L, false);
                            }
                        }
                    } catch (Exception ex) {
                        firstError.compareAndSet(null, ex);
                    } finally {
                        latch.countDown();
                    }
                }
            });
        }

        try {
            latch.await();
        } finally {
            segPool.shutdownNow();
        }

        if (cancelFlag.get()) {
            updateTaskProgress(taskId, completedSegs.get(), totalSegs, downloadedBytes.get(), 0L, true);
            markPausedIfNotDeleted(taskId);
            return;
        }
        if (firstError.get() != null) {
            updateTaskProgress(taskId, completedSegs.get(), totalSegs, downloadedBytes.get(), 0L, true);
            throw firstError.get();
        }

        // Write clean self-contained local index.m3u8
        StringBuilder sb = new StringBuilder();
        for (String l : outputManifestLines) {
            sb.append(l).append('\n');
        }
        File indexFile = new File(taskDir, "index.m3u8");
        MobileUserStore.writeTextFileAtomically(indexFile, sb.toString());

        long finalBytes = computeDirectoryBytes(taskDir);
        markCompleted(taskId, indexFile.getAbsolutePath(), totalSegs, finalBytes);
    }

    // ==================== Direct Progressive Stream Downloader ====================

    private void downloadDirectStream(
            String taskId,
            String mediaUrl,
            File taskDir,
            AtomicBoolean cancelFlag
    ) throws Exception {
        synchronized (mLock) {
            DownloadTask t = findTaskLockedById(taskId);
            if (t != null) t.isHls = false;
        }

        String ext = guessDirectExtension(mediaUrl);
        File finalFile = new File(taskDir, "media" + ext);
        File partFile = new File(taskDir, "media" + ext + ".part");

        Exception lastErr = null;
        for (int attempt = 0; attempt < DIRECT_MAX_RETRIES; attempt++) {
            if (cancelFlag.get()) {
                markPausedIfNotDeleted(taskId);
                return;
            }
            if (attempt > 0) {
                long backoffMs = 1000L * (1L << Math.min(attempt - 1, 3));
                if (!sleepCancelable(backoffMs, cancelFlag)) {
                    markPausedIfNotDeleted(taskId);
                    return;
                }
            }

            long existingBytes = partFile.exists() ? partFile.length() : 0L;
            HttpURLConnection conn = null;
            try {
                conn = TVBoxSourceManager.openHttpConnection(new URL(mediaUrl), 15000, 30000);
                if (existingBytes > 0L) {
                    conn.setRequestProperty("Range", "bytes=" + existingBytes + "-");
                }
                int code = conn.getResponseCode();
                if (code == 416 && existingBytes > 0L) {
                    // Range not satisfiable -> restart cleanly from 0
                    conn.disconnect();
                    //noinspection ResultOfMethodCallIgnored
                    partFile.delete();
                    existingBytes = 0L;
                    conn = TVBoxSourceManager.openHttpConnection(new URL(mediaUrl), 15000, 30000);
                    code = conn.getResponseCode();
                }
                if (code == 404 || code == 410) {
                    throw new NonRetryableHttpException("资源不存在 (HTTP " + code + ")");
                }
                if (code >= 400) {
                    throw new Exception("HTTP 错误 " + code);
                }

                boolean append = (code == 206 && existingBytes > 0L);
                long contentLen = getContentLengthCompat(conn);
                long totalBytes = contentLen > 0L ? (append ? existingBytes + contentLen : contentLen) : 0L;
                long downloaded = append ? existingBytes : 0L;

                updateTaskProgress(taskId, 0, 0, downloaded, totalBytes, true);

                long lastUiMs = SystemClock.elapsedRealtime();
                byte[] buf = new byte[32 * 1024];
                try (InputStream in = conn.getInputStream();
                     FileOutputStream fos = new FileOutputStream(partFile, append)) {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (cancelFlag.get()) {
                            fos.flush();
                            updateTaskProgress(taskId, 0, 0, downloaded, totalBytes, true);
                            markPausedIfNotDeleted(taskId);
                            return;
                        }
                        fos.write(buf, 0, n);
                        downloaded += n;
                        long nowMs = SystemClock.elapsedRealtime();
                        if (nowMs - lastUiMs >= 260L) {
                            lastUiMs = nowMs;
                            updateTaskProgress(taskId, 0, 0, downloaded, totalBytes, false);
                        }
                    }
                    fos.flush();
                }

                if (downloaded <= 0L) {
                    throw new Exception("下载内容为空");
                }
                if (totalBytes > 0L && downloaded < totalBytes) {
                    throw new Exception("连接提前中断 (" + downloaded + "/" + totalBytes + ")");
                }

                if (finalFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    finalFile.delete();
                }
                if (!partFile.renameTo(finalFile)) {
                    throw new Exception("保存本地文件失败");
                }

                markCompleted(taskId, finalFile.getAbsolutePath(), 0, finalFile.length());
                return;
            } catch (NonRetryableHttpException nre) {
                throw nre;
            } catch (Exception e) {
                lastErr = e;
                if (cancelFlag.get()) {
                    markPausedIfNotDeleted(taskId);
                    return;
                }
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        if (lastErr != null) {
            throw lastErr;
        }
    }

    private void updateTaskRetryState(String taskId, int retryAttempt, String statusMsg) {
        synchronized (mLock) {
            DownloadTask t = findTaskLockedById(taskId);
            if (t == null) return;
            t.retryAttempt = retryAttempt;
            t.errorMessage = statusMsg != null ? statusMsg : "";
            t.updatedAt = System.currentTimeMillis();
        }
        notifyListeners();
    }

    // ==================== State Updates ====================

    private void updateTaskProgress(String taskId, int doneSegs, int totalSegs,
                                    long downloadedBytes, long totalBytes, boolean persist) {
        synchronized (mLock) {
            DownloadTask t = findTaskLockedById(taskId);
            if (t == null) return;
            t.completedSegments = doneSegs;
            t.totalSegments = totalSegs;
            t.downloadedBytes = downloadedBytes;
            t.totalBytes = totalBytes;
            if (totalSegs > 0) {
                t.progress = Math.max(0, Math.min(99, (int) ((doneSegs * 100L) / totalSegs)));
            } else if (totalBytes > 0L) {
                t.progress = Math.max(0, Math.min(99, (int) ((downloadedBytes * 100L) / totalBytes)));
            }
            t.updatedAt = System.currentTimeMillis();
            if (persist) {
                mUpdatedAt = t.updatedAt;
                schedulePersistLocked();
            }
        }
        notifyListeners();
    }

    private void markPausedIfNotDeleted(String taskId) {
        synchronized (mLock) {
            DownloadTask t = findTaskLockedById(taskId);
            if (t != null && t.status != STATUS_COMPLETED) {
                t.status = STATUS_PAUSED;
                t.updatedAt = System.currentTimeMillis();
                mUpdatedAt = t.updatedAt;
                schedulePersistLocked();
            }
        }
        notifyListeners();
    }

    private void markCompleted(String taskId, String localPath, int totalSegs, long finalBytes) {
        long now = System.currentTimeMillis();
        DownloadTask completedSnapshot = null;
        synchronized (mLock) {
            DownloadTask t = findTaskLockedById(taskId);
            if (t == null) return;
            t.localPath = localPath;
            t.status = STATUS_COMPLETED;
            t.progress = 100;
            if (totalSegs > 0) {
                t.completedSegments = totalSegs;
                t.totalSegments = totalSegs;
            }
            t.downloadedBytes = finalBytes;
            t.totalBytes = finalBytes;
            t.retryAttempt = 0;
            t.errorMessage = "";
            t.completedAt = now;
            t.updatedAt = now;
            mUpdatedAt = now;
            schedulePersistLocked();
            completedSnapshot = cloneTaskSnapshot(t);
        }
        notifyListeners();
        if (completedSnapshot != null) {
            MobileDownloadNotifier.notifyDownloadCompleted(mAppContext, completedSnapshot);
        }
    }

    // ==================== Network & Crypto Helpers ====================

    private static final class ProbeResult {
        boolean isHls;
        String playlistText;
        String finalUrl;
    }

    private static final class FetchedText {
        String text;
        String finalUrl;
    }

    private static boolean isLikelyHlsUrl(String url) {
        if (TextUtils.isEmpty(url)) return false;
        String lower = url.toLowerCase(Locale.US);
        int q = lower.indexOf('?');
        String pathOnly = q >= 0 ? lower.substring(0, q) : lower;
        return pathOnly.endsWith(".m3u8") || lower.contains(".m3u8?");
    }

    private static final class NonRetryableHttpException extends Exception {
        NonRetryableHttpException(String message) {
            super(message);
        }
    }

    private static boolean sleepCancelable(long durationMs, AtomicBoolean cancelFlag) {
        long deadline = SystemClock.elapsedRealtime() + durationMs;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (cancelFlag != null && cancelFlag.get()) {
                return false;
            }
            long remain = deadline - SystemClock.elapsedRealtime();
            if (remain <= 0L) break;
            try {
                Thread.sleep(Math.min(150L, remain));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return cancelFlag == null || !cancelFlag.get();
    }

    private static ProbeResult probeStreamTypeWithRetry(String urlStr, AtomicBoolean cancelFlag) {
        for (int attempt = 0; attempt < PLAYLIST_MAX_RETRIES; attempt++) {
            if (cancelFlag.get()) return null;
            if (attempt > 0 && !sleepCancelable(600L * (1L << (attempt - 1)), cancelFlag)) {
                return null;
            }
            HttpURLConnection conn = null;
            try {
                conn = TVBoxSourceManager.openHttpConnection(new URL(urlStr), 10000, 12000);
                int code = conn.getResponseCode();
                if (code >= 400) {
                    if (code == 404 || code == 410) return null;
                    continue;
                }
                String ct = conn.getContentType();
                String finalUrl = conn.getURL() != null ? conn.getURL().toString() : urlStr;
                String ctLower = ct != null ? ct.toLowerCase(Locale.US) : "";
                boolean ctHls = ctLower.contains("mpegurl") || isLikelyHlsUrl(finalUrl);
                if (ctHls || ctLower.startsWith("text/")) {
                    byte[] bytes;
                    try (InputStream in = conn.getInputStream()) {
                        bytes = readStreamBytes(in, 2 * 1024 * 1024);
                    }
                    String txt = new String(bytes, StandardCharsets.UTF_8);
                    if (txt.trim().startsWith("#EXTM3U") || txt.contains("#EXTINF")) {
                        ProbeResult pr = new ProbeResult();
                        pr.isHls = true;
                        pr.playlistText = txt;
                        pr.finalUrl = finalUrl;
                        return pr;
                    }
                }
                return null;
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    private static FetchedText fetchTextWithFinalUrlRetry(String urlStr, AtomicBoolean cancelFlag) throws Exception {
        Exception lastErr = null;
        for (int attempt = 0; attempt < PLAYLIST_MAX_RETRIES; attempt++) {
            if (cancelFlag.get()) return null;
            if (attempt > 0 && !sleepCancelable(700L * (1L << (attempt - 1)), cancelFlag)) {
                return null;
            }
            HttpURLConnection conn = null;
            try {
                conn = TVBoxSourceManager.openHttpConnection(new URL(urlStr), 12000, 20000);
                int code = conn.getResponseCode();
                if (code == 404 || code == 410) {
                    throw new NonRetryableHttpException("资源不存在 (HTTP " + code + ")");
                }
                if (code >= 400) {
                    throw new Exception("HTTP 错误 " + code);
                }
                byte[] bytes;
                try (InputStream in = conn.getInputStream()) {
                    bytes = readStreamBytes(in, 4 * 1024 * 1024);
                }
                FetchedText res = new FetchedText();
                res.text = new String(bytes, StandardCharsets.UTF_8);
                res.finalUrl = conn.getURL() != null ? conn.getURL().toString() : urlStr;
                return res;
            } catch (NonRetryableHttpException nre) {
                throw nre;
            } catch (Exception e) {
                lastErr = e;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        if (lastErr != null) throw lastErr;
        return null;
    }

    private static byte[] fetchBytesWithRetry(String urlStr, AtomicBoolean cancelFlag) throws Exception {
        Exception lastErr = null;
        for (int attempt = 0; attempt < SEGMENT_MAX_RETRIES; attempt++) {
            if (cancelFlag.get()) return null;
            if (attempt > 0) {
                long backoffMs = 600L * (1L << Math.min(attempt - 1, 3));
                if (!sleepCancelable(backoffMs, cancelFlag)) {
                    return null;
                }
            }
            HttpURLConnection conn = null;
            try {
                conn = TVBoxSourceManager.openHttpConnection(new URL(urlStr), 12000, 25000);
                int code = conn.getResponseCode();
                if (code == 404 || code == 410) {
                    throw new NonRetryableHttpException("分片不存在 (HTTP " + code + ")");
                }
                if (code >= 400) {
                    throw new Exception("HTTP " + code);
                }
                try (InputStream in = conn.getInputStream()) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (cancelFlag.get()) return null;
                        bos.write(buf, 0, n);
                    }
                    return bos.toByteArray();
                }
            } catch (NonRetryableHttpException nre) {
                throw nre;
            } catch (Exception e) {
                lastErr = e;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        if (lastErr != null) throw lastErr;
        return null;
    }

    private static String pickBestMasterVariantUrl(String playlistText, String baseUrl) {
        if (!playlistText.contains("#EXT-X-STREAM-INF")) {
            return null;
        }
        String[] lines = playlistText.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        String bestUrl = null;
        long bestBandwidth = -1L;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                long bw = 0L;
                String bwStr = extractAttr(line, "BANDWIDTH");
                if (!TextUtils.isEmpty(bwStr)) {
                    try {
                        bw = Long.parseLong(bwStr.trim());
                    } catch (Exception ignored) {
                    }
                }
                for (int j = i + 1; j < lines.length; j++) {
                    String next = lines[j].trim();
                    if (next.isEmpty() || next.startsWith("#")) continue;
                    String resolved = resolveRelativeUrl(baseUrl, next);
                    if (bestUrl == null || bw > bestBandwidth) {
                        bestBandwidth = bw;
                        bestUrl = resolved;
                    }
                    i = j;
                    break;
                }
            }
        }
        return bestUrl;
    }

    private static String resolveRelativeUrl(String baseUrl, String ref) {
        if (TextUtils.isEmpty(ref)) return baseUrl;
        String trimmed = ref.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed;
        }
        try {
            return new URI(baseUrl).resolve(trimmed).toString();
        } catch (Exception e) {
            try {
                return new URL(new URL(baseUrl), trimmed).toString();
            } catch (Exception ignored) {
                return trimmed;
            }
        }
    }

    private static String extractQuotedAttr(String tagLine, String key) {
        Pattern p = Pattern.compile(key + "=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(tagLine);
        return m.find() ? m.group(1) : null;
    }

    private static String extractAttr(String tagLine, String key) {
        Pattern p = Pattern.compile(key + "=([^,\\s\"]+)", Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(tagLine);
        return m.find() ? m.group(1) : null;
    }

    private static byte[] parseHexIv(String ivAttr) {
        if (TextUtils.isEmpty(ivAttr)) return null;
        String hex = ivAttr.trim();
        if (hex.startsWith("0x") || hex.startsWith("0X")) {
            hex = hex.substring(2);
        }
        while (hex.length() < 32) {
            hex = "0" + hex;
        }
        if (hex.length() > 32) {
            hex = hex.substring(hex.length() - 32);
        }
        byte[] out = new byte[16];
        try {
            for (int i = 0; i < 16; i++) {
                out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            }
            return out;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static byte[] decryptAes128(byte[] data, byte[] key, byte[] explicitIv, long sequenceNumber) throws Exception {
        byte[] iv = explicitIv;
        if (iv == null || iv.length != 16) {
            iv = new byte[16];
            long seq = sequenceNumber;
            for (int i = 15; i >= 8; i--) {
                iv[i] = (byte) (seq & 0xFF);
                seq >>>= 8;
            }
        }
        SecretKeySpec keySpec = new SecretKeySpec(key, "AES");
        IvParameterSpec ivSpec = new IvParameterSpec(iv);
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec);
            return cipher.doFinal(data);
        } catch (Exception e) {
            Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec);
            return cipher.doFinal(data);
        }
    }

    private static void writeBytesAtomically(File target, byte[] data) throws Exception {
        File tmp = new File(target.getAbsolutePath() + ".part");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(data);
            fos.flush();
        }
        if (target.exists()) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(data);
                fos.flush();
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private static byte[] readStreamBytes(InputStream in, int maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            bos.write(buf, 0, n);
            if (bos.size() >= maxBytes) break;
        }
        return bos.toByteArray();
    }

    private static long getContentLengthCompat(HttpURLConnection conn) {
        String header = conn.getHeaderField("Content-Length");
        if (!TextUtils.isEmpty(header)) {
            try {
                return Long.parseLong(header.trim());
            } catch (Exception ignored) {
            }
        }
        return conn.getContentLength();
    }

    private static String guessDirectExtension(String urlStr) {
        String lower = urlStr != null ? urlStr.toLowerCase(Locale.US) : "";
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        if (path.endsWith(".mkv")) return ".mkv";
        if (path.endsWith(".ts")) return ".ts";
        if (path.endsWith(".flv")) return ".flv";
        if (path.endsWith(".mov")) return ".mov";
        if (path.endsWith(".webm")) return ".webm";
        return ".mp4";
    }

    private static long computeDirectoryBytes(File dir) {
        if (dir == null || !dir.exists()) return 0L;
        if (dir.isFile()) return dir.length();
        long sum = 0L;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File f : children) {
                sum += computeDirectoryBytes(f);
            }
        }
        return sum;
    }

    private static void deleteDirectoryRecursively(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteDirectoryRecursively(c);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode()) + "0000000000000000";
        }
    }

    // ==================== JSON Persistence ====================

    private DownloadTask findTaskLockedById(String taskId) {
        for (DownloadTask t : mTasks) {
            if (taskId.equals(t.taskId)) {
                return t;
            }
        }
        return null;
    }

    private DownloadTask findTaskLockedByDramaEp(String dramaKey, String sourceName, int episodeIndex) {
        if (TextUtils.isEmpty(dramaKey)) return null;
        String src = sourceName != null ? sourceName : "";
        for (DownloadTask t : mTasks) {
            if (dramaKey.equals(t.dramaKey)
                    && src.equals(t.sourceName)
                    && t.episodeIndex == episodeIndex) {
                return t;
            }
        }
        return null;
    }

    private void loadTasksFromDisk() {
        String raw = MobileUserStore.readTextFileQuietly(mDownloadsFile);
        if (TextUtils.isEmpty(raw)) return;
        try {
            JSONObject root = new JSONObject(raw);
            mUpdatedAt = root.optLong("updatedAt", 0L);
            JSONArray arr = root.optJSONArray("items");
            if (arr == null) return;
            List<DownloadTask> loaded = new ArrayList<>();
            boolean modified = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                DownloadTask t = taskFromJson(o);
                if (t == null || TextUtils.isEmpty(t.taskId)) continue;
                // Interrupted downloads become paused so user can cleanly resume
                if (t.status == STATUS_DOWNLOADING || t.status == STATUS_QUEUED) {
                    t.status = STATUS_PAUSED;
                    modified = true;
                } else if (t.status == STATUS_COMPLETED) {
                    if (TextUtils.isEmpty(t.localPath) || !new File(t.localPath).exists()) {
                        t.status = STATUS_FAILED;
                        t.errorMessage = "本地缓存文件已丢失";
                        modified = true;
                    }
                }
                loaded.add(t);
            }
            synchronized (mLock) {
                mTasks.clear();
                mTasks.addAll(loaded);
                if (modified) {
                    schedulePersistLocked();
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void schedulePersistLocked() {
        final String snapshot = buildJsonStringLocked();
        mPersistExecutor.execute(new Runnable() {
            @Override
            public void run() {
                MobileUserStore.writeTextFileAtomically(mDownloadsFile, snapshot);
            }
        });
    }

    private String buildJsonStringLocked() {
        try {
            JSONObject root = new JSONObject();
            root.put("schemaVersion", MobileUserStore.SCHEMA_VERSION);
            root.put("type", "downloads");
            root.put("deviceId", MobileUserStore.getInstance(mAppContext).getDeviceId());
            root.put("updatedAt", mUpdatedAt);
            JSONArray arr = new JSONArray();
            for (DownloadTask t : mTasks) {
                arr.put(taskToJson(t));
            }
            root.put("items", arr);
            return root.toString(2);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static JSONObject taskToJson(DownloadTask t) throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("taskId", t.taskId);
        obj.put("dramaKey", t.dramaKey);
        obj.put("sourceName", t.sourceName != null ? t.sourceName : "");
        obj.put("sourceIndex", t.sourceIndex);
        obj.put("episodeIndex", t.episodeIndex);
        obj.put("episodeTitle", t.episodeTitle != null ? t.episodeTitle : "");
        obj.put("rawUrl", t.rawUrl != null ? t.rawUrl : "");
        obj.put("resolvedUrl", t.resolvedUrl != null ? t.resolvedUrl : "");
        obj.put("localPath", t.localPath != null ? t.localPath : "");
        obj.put("localPosterPath", t.localPosterPath != null ? t.localPosterPath : "");
        obj.put("isHls", t.isHls);
        obj.put("status", t.status);
        obj.put("progress", t.progress);
        obj.put("completedSegments", t.completedSegments);
        obj.put("totalSegments", t.totalSegments);
        obj.put("downloadedBytes", t.downloadedBytes);
        obj.put("totalBytes", t.totalBytes);
        obj.put("errorMessage", t.errorMessage != null ? t.errorMessage : "");
        obj.put("createdAt", t.createdAt);
        obj.put("updatedAt", t.updatedAt);
        obj.put("completedAt", t.completedAt);
        if (t.vodItem != null) {
            obj.put("vod", MobileUserStore.serializeVodItem(t.vodItem));
        }
        if (t.site != null) {
            obj.put("site", MobileUserStore.serializeSite(t.site));
        }
        return obj;
    }

    private static DownloadTask taskFromJson(JSONObject obj) {
        if (obj == null) return null;
        DownloadTask t = new DownloadTask();
        t.taskId = obj.optString("taskId", "");
        t.dramaKey = obj.optString("dramaKey", "");
        t.sourceName = obj.optString("sourceName", "");
        t.sourceIndex = obj.optInt("sourceIndex", 0);
        t.episodeIndex = obj.optInt("episodeIndex", 0);
        t.episodeTitle = obj.optString("episodeTitle", "");
        t.rawUrl = obj.optString("rawUrl", "");
        t.resolvedUrl = obj.optString("resolvedUrl", "");
        t.localPath = obj.optString("localPath", "");
        t.localPosterPath = obj.optString("localPosterPath", "");
        t.isHls = obj.optBoolean("isHls", false);
        t.status = obj.optInt("status", STATUS_PAUSED);
        t.progress = obj.optInt("progress", 0);
        t.completedSegments = obj.optInt("completedSegments", 0);
        t.totalSegments = obj.optInt("totalSegments", 0);
        t.downloadedBytes = obj.optLong("downloadedBytes", 0L);
        t.totalBytes = obj.optLong("totalBytes", 0L);
        t.errorMessage = obj.optString("errorMessage", "");
        t.createdAt = obj.optLong("createdAt", 0L);
        t.updatedAt = obj.optLong("updatedAt", 0L);
        t.completedAt = obj.optLong("completedAt", 0L);
        t.vodItem = MobileUserStore.deserializeVodItem(obj.optJSONObject("vod"));
        t.site = MobileUserStore.deserializeSite(obj.optJSONObject("site"));
        return t;
    }

    private static DownloadTask cloneTaskSnapshot(DownloadTask src) {
        DownloadTask t = new DownloadTask();
        t.taskId = src.taskId;
        t.dramaKey = src.dramaKey;
        t.vodItem = MobileUserStore.cloneVodItem(src.vodItem);
        t.site = MobileUserStore.cloneSite(src.site);
        t.sourceName = src.sourceName;
        t.sourceIndex = src.sourceIndex;
        t.episodeIndex = src.episodeIndex;
        t.episodeTitle = src.episodeTitle;
        t.rawUrl = src.rawUrl;
        t.resolvedUrl = src.resolvedUrl;
        t.localPath = src.localPath;
        t.localPosterPath = src.localPosterPath;
        t.isHls = src.isHls;
        t.status = src.status;
        t.progress = src.progress;
        t.completedSegments = src.completedSegments;
        t.totalSegments = src.totalSegments;
        t.downloadedBytes = src.downloadedBytes;
        t.totalBytes = src.totalBytes;
        t.retryAttempt = src.retryAttempt;
        t.errorMessage = src.errorMessage;
        t.createdAt = src.createdAt;
        t.updatedAt = src.updatedAt;
        t.completedAt = src.completedAt;
        return t;
    }

    public static String formatFileSize(long bytes) {
        if (bytes <= 0L) return "0 B";
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb);
        double gb = mb / 1024.0;
        return String.format(Locale.US, "%.2f GB", gb);
    }
}
