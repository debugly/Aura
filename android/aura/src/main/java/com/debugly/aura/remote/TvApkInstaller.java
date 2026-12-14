package com.debugly.aura.remote;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import androidx.core.content.FileProvider;

import com.debugly.aura.tv.ui.TvApkInstallActivity;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Manages downloading / receiving APK packages on Android TV and handing them off
 * to the system PackageInstaller (including self-updating Aura itself).
 */
public final class TvApkInstaller {

    private static final String TAG = "AuraApkInstaller";
    public static final long MAX_APK_SIZE_BYTES = 512L * 1024L * 1024L;

    public static final String STATE_IDLE = "idle";
    public static final String STATE_DOWNLOADING = "downloading";
    public static final String STATE_VERIFYING = "verifying";
    public static final String STATE_NEED_PERMISSION = "need_permission";
    public static final String STATE_INSTALLING = "installing";
    public static final String STATE_FAILED = "failed";
    public static final String STATE_CANCELLED = "cancelled";

    public static final class InstallSnapshot {
        public String taskId = "";
        public String state = STATE_IDLE;
        public String sourceLabel = "";
        public String filename = "";
        public String apkFilePath = "";
        public long downloadedBytes = 0L;
        public long totalBytes = -1L;
        public int progress = 0;
        public long speedBytesPerSec = 0L;

        // Parsed APK metadata (populated after VERIFYING)
        public String appName = "";
        public String packageName = "";
        public String versionName = "";
        public long versionCode = 0L;
        public boolean isSelfUpdate = false;
        public boolean isInstalled = false;
        public String currentVersionName = "";
        public long currentVersionCode = 0L;
        public boolean isDowngrade = false;
        public boolean signatureMismatch = false;
        public String warning = "";
        public String message = "";

        public InstallSnapshot copy() {
            InstallSnapshot c = new InstallSnapshot();
            c.taskId = taskId;
            c.state = state;
            c.sourceLabel = sourceLabel;
            c.filename = filename;
            c.apkFilePath = apkFilePath;
            c.downloadedBytes = downloadedBytes;
            c.totalBytes = totalBytes;
            c.progress = progress;
            c.speedBytesPerSec = speedBytesPerSec;
            c.appName = appName;
            c.packageName = packageName;
            c.versionName = versionName;
            c.versionCode = versionCode;
            c.isSelfUpdate = isSelfUpdate;
            c.isInstalled = isInstalled;
            c.currentVersionName = currentVersionName;
            c.currentVersionCode = currentVersionCode;
            c.isDowngrade = isDowngrade;
            c.signatureMismatch = signatureMismatch;
            c.warning = warning;
            c.message = message;
            return c;
        }

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("taskId", taskId);
            o.put("state", state);
            o.put("sourceLabel", sourceLabel);
            o.put("filename", filename);
            o.put("downloadedBytes", downloadedBytes);
            o.put("totalBytes", totalBytes);
            o.put("progress", progress);
            o.put("speedBytesPerSec", speedBytesPerSec);
            o.put("appName", appName);
            o.put("packageName", packageName);
            o.put("versionName", versionName);
            o.put("versionCode", versionCode);
            o.put("isSelfUpdate", isSelfUpdate);
            o.put("isInstalled", isInstalled);
            o.put("currentVersionName", currentVersionName);
            o.put("currentVersionCode", currentVersionCode);
            o.put("isDowngrade", isDowngrade);
            o.put("signatureMismatch", signatureMismatch);
            o.put("warning", warning);
            o.put("message", message);
            return o;
        }
    }

    public interface Listener {
        void onInstallStateChanged(InstallSnapshot snapshot);
    }

    private static volatile TvApkInstaller sInstance;

    private final Context mAppContext;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final CopyOnWriteArrayList<Listener> mListeners = new CopyOnWriteArrayList<>();

    private final Object mLock = new Object();
    private InstallSnapshot mCurrent = new InstallSnapshot();
    private AtomicBoolean mActiveCancelToken = null;

    public static TvApkInstaller getInstance(Context context) {
        if (sInstance == null) {
            synchronized (TvApkInstaller.class) {
                if (sInstance == null) {
                    sInstance = new TvApkInstaller(context.getApplicationContext());
                }
            }
        }
        return sInstance;
    }

    private TvApkInstaller(Context appContext) {
        mAppContext = appContext;
    }

    public void addListener(Listener listener) {
        if (listener != null && !mListeners.contains(listener)) {
            mListeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        if (listener != null) {
            mListeners.remove(listener);
        }
    }

    public InstallSnapshot getSnapshot() {
        synchronized (mLock) {
            return mCurrent.copy();
        }
    }

    public JSONObject buildStatusJson(String requestedTaskId) throws Exception {
        InstallSnapshot snap = getSnapshot();
        if (!TextUtils.isEmpty(requestedTaskId) && !TextUtils.isEmpty(snap.taskId)
                && !requestedTaskId.equals(snap.taskId)) {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("taskId", requestedTaskId);
            o.put("state", STATE_CANCELLED);
            o.put("message", "已被新的安装任务替代");
            return o;
        }
        return snap.toJson();
    }

    /** Cancels any active APK download. */
    public void cancelActive() {
        synchronized (mLock) {
            if (mActiveCancelToken != null) {
                mActiveCancelToken.set(true);
            }
            if (STATE_DOWNLOADING.equals(mCurrent.state) || STATE_VERIFYING.equals(mCurrent.state)) {
                mCurrent.state = STATE_CANCELLED;
                mCurrent.message = "已取消安装任务";
                notifyListenersLocked();
            }
        }
    }

    /**
     * Starts downloading an APK from a remote HTTP URL (typically the phone's
     * {@link RemoteMediaShareServer}) and launches installation on TV.
     */
    public String startRemoteDownloadAndInstall(final String downloadUrl,
                                                final String rawFilename,
                                                final long expectedSize,
                                                final String sourceLabel) {
        final String taskId = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        final String safeName = sanitizeApkFilename(rawFilename);
        final AtomicBoolean cancelToken = new AtomicBoolean(false);

        synchronized (mLock) {
            if (mActiveCancelToken != null) {
                mActiveCancelToken.set(true);
            }
            mActiveCancelToken = cancelToken;
            mCurrent = new InstallSnapshot();
            mCurrent.taskId = taskId;
            mCurrent.state = STATE_DOWNLOADING;
            mCurrent.filename = safeName;
            mCurrent.sourceLabel = !TextUtils.isEmpty(sourceLabel) ? sourceLabel : "远程设备";
            mCurrent.totalBytes = expectedSize > 0L ? expectedSize : -1L;
            mCurrent.message = "正在从「" + mCurrent.sourceLabel + "」接收安装包…";
            notifyListenersLocked();
        }

        launchInstallUiActivity();

        mExecutor.execute(new Runnable() {
            @Override
            public void run() {
                File updatesDir = getUpdatesDir(mAppContext);
                if (updatesDir == null) {
                    failTask(taskId, "无法写入电视安装包缓存，请检查存储空间和目录权限");
                    return;
                }
                cleanupOldApks(updatesDir, null);

                File partFile = new File(updatesDir, "remote_" + taskId + ".apk.part");
                File finalFile = new File(updatesDir, "remote_" + taskId + "_" + safeName);
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(downloadUrl).openConnection();
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(60000);
                    conn.setInstanceFollowRedirects(true);
                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 300) {
                        failTask(taskId, "下载安装包失败 (HTTP " + code + ")");
                        return;
                    }
                    long contentLength = -1L;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        contentLength = conn.getContentLengthLong();
                    } else {
                        contentLength = conn.getContentLength();
                    }
                    if (contentLength <= 0L && expectedSize > 0L) {
                        contentLength = expectedSize;
                    }
                    if (contentLength > MAX_APK_SIZE_BYTES) {
                        failTask(taskId, "安装包体积超过限制（最大支持 512MB）");
                        return;
                    }
                    final long total = contentLength;
                    synchronized (mLock) {
                        if (isTaskActiveLocked(taskId, cancelToken)) {
                            mCurrent.totalBytes = total;
                            notifyListenersLocked();
                        }
                    }

                    long downloaded = 0L;
                    long startMs = SystemClock.elapsedRealtime();
                    long lastUiMs = 0L;
                    byte[] buf = new byte[64 * 1024];

                    try (InputStream in = conn.getInputStream();
                         FileOutputStream fos = new FileOutputStream(partFile)) {
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (cancelToken.get()) {
                                safeDelete(partFile);
                                return;
                            }
                            fos.write(buf, 0, n);
                            downloaded += n;
                            if (downloaded > MAX_APK_SIZE_BYTES) {
                                safeDelete(partFile);
                                failTask(taskId, "安装包体积超过限制（最大支持 512MB）");
                                return;
                            }
                            long now = SystemClock.elapsedRealtime();
                            if (now - lastUiMs >= 120L || (total > 0L && downloaded >= total)) {
                                lastUiMs = now;
                                long elapsed = Math.max(1L, now - startMs);
                                long speed = (downloaded * 1000L) / elapsed;
                                int pct = total > 0L ? (int) Math.min(100L, (downloaded * 100L) / total) : 0;
                                synchronized (mLock) {
                                    if (isTaskActiveLocked(taskId, cancelToken)) {
                                        mCurrent.downloadedBytes = downloaded;
                                        mCurrent.totalBytes = total;
                                        mCurrent.progress = pct;
                                        mCurrent.speedBytesPerSec = speed;
                                        mCurrent.message = total > 0L
                                                ? ("正在接收安装包 " + pct + "% (" + formatSize(downloaded) + " / " + formatSize(total) + ")")
                                                : ("正在接收安装包 (" + formatSize(downloaded) + ")");
                                        notifyListenersLocked();
                                    }
                                }
                            }
                        }
                        fos.flush();
                    }

                    if (cancelToken.get()) {
                        safeDelete(partFile);
                        return;
                    }
                    if (downloaded <= 0L) {
                        safeDelete(partFile);
                        failTask(taskId, "下载的安装包为空");
                        return;
                    }
                    if (finalFile.exists()) {
                        finalFile.delete();
                    }
                    if (!partFile.renameTo(finalFile)) {
                        safeDelete(partFile);
                        failTask(taskId, "保存安装包文件失败");
                        return;
                    }
                    ensureLegacyReadable(finalFile);
                    verifyAndDispatchInstall(taskId, cancelToken, finalFile, safeName);
                } catch (Exception e) {
                    safeDelete(partFile);
                    if (!cancelToken.get()) {
                        Log.w(TAG, "APK download failed", e);
                        failTask(taskId, "接收安装包失败：" + (e.getMessage() != null ? e.getMessage() : "网络中断"));
                    }
                } finally {
                    if (conn != null) {
                        conn.disconnect();
                    }
                }
            }
        });
        return taskId;
    }

    /**
     * Streams an uploaded APK directly from an HTTP client socket (browser upload on port 8989)
     * to disk, verifies it, and triggers installation on TV.
     */
    public InstallSnapshot receiveUploadedApkStream(InputStream rawIn,
                                                    long contentLength,
                                                    String rawFilename,
                                                    String sourceLabel) {
        final String taskId = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        final String safeName = sanitizeApkFilename(rawFilename);
        final AtomicBoolean cancelToken = new AtomicBoolean(false);

        if (contentLength <= 0L) {
            failTask(taskId, "上传的 APK 文件为空");
            return getSnapshot();
        }
        if (contentLength > MAX_APK_SIZE_BYTES) {
            failTask(taskId, "APK 体积超过限制（最大支持 512MB）");
            return getSnapshot();
        }

        synchronized (mLock) {
            if (mActiveCancelToken != null) {
                mActiveCancelToken.set(true);
            }
            mActiveCancelToken = cancelToken;
            mCurrent = new InstallSnapshot();
            mCurrent.taskId = taskId;
            mCurrent.state = STATE_DOWNLOADING;
            mCurrent.filename = safeName;
            mCurrent.sourceLabel = !TextUtils.isEmpty(sourceLabel) ? sourceLabel : "浏览器远程上传";
            mCurrent.totalBytes = contentLength;
            mCurrent.message = "正在接收浏览器上传的安装包…";
            notifyListenersLocked();
        }

        launchInstallUiActivity();

        File updatesDir = getUpdatesDir(mAppContext);
        if (updatesDir == null) {
            failTask(taskId, "无法写入电视安装包缓存，请检查存储空间和目录权限");
            return getSnapshot();
        }
        cleanupOldApks(updatesDir, null);

        File partFile = new File(updatesDir, "upload_" + taskId + ".apk.part");
        File finalFile = new File(updatesDir, "upload_" + taskId + "_" + safeName);

        try {
            long received = 0L;
            long startMs = SystemClock.elapsedRealtime();
            long lastUiMs = 0L;
            byte[] buf = new byte[64 * 1024];

            try (FileOutputStream fos = new FileOutputStream(partFile)) {
                while (received < contentLength) {
                    if (cancelToken.get()) {
                        safeDelete(partFile);
                        return getSnapshot();
                    }
                    int toRead = (int) Math.min(buf.length, contentLength - received);
                    int n = rawIn.read(buf, 0, toRead);
                    if (n <= 0) break;
                    fos.write(buf, 0, n);
                    received += n;

                    long now = SystemClock.elapsedRealtime();
                    if (now - lastUiMs >= 120L || received >= contentLength) {
                        lastUiMs = now;
                        long elapsed = Math.max(1L, now - startMs);
                        long speed = (received * 1000L) / elapsed;
                        int pct = (int) Math.min(100L, (received * 100L) / contentLength);
                        synchronized (mLock) {
                            if (isTaskActiveLocked(taskId, cancelToken)) {
                                mCurrent.downloadedBytes = received;
                                mCurrent.totalBytes = contentLength;
                                mCurrent.progress = pct;
                                mCurrent.speedBytesPerSec = speed;
                                mCurrent.message = "正在接收上传 " + pct + "% (" + formatSize(received)
                                        + " / " + formatSize(contentLength) + ")";
                                notifyListenersLocked();
                            }
                        }
                    }
                }
                fos.flush();
            }

            if (cancelToken.get()) {
                safeDelete(partFile);
                return getSnapshot();
            }
            if (received < contentLength) {
                safeDelete(partFile);
                failTask(taskId, "上传中断（已接收 " + formatSize(received) + " / " + formatSize(contentLength) + "）");
                return getSnapshot();
            }
            if (finalFile.exists()) {
                finalFile.delete();
            }
            if (!partFile.renameTo(finalFile)) {
                safeDelete(partFile);
                failTask(taskId, "保存安装包文件失败");
                return getSnapshot();
            }
            ensureLegacyReadable(finalFile);
            verifyAndDispatchInstall(taskId, cancelToken, finalFile, safeName);
            return getSnapshot();
        } catch (Exception e) {
            safeDelete(partFile);
            if (!cancelToken.get()) {
                Log.w(TAG, "APK upload stream failed", e);
                failTask(taskId, "接收安装包失败：" + (e.getMessage() != null ? e.getMessage() : "连接中断"));
            }
            return getSnapshot();
        }
    }

    private void verifyAndDispatchInstall(final String taskId,
                                          final AtomicBoolean cancelToken,
                                          final File apkFile,
                                          final String safeName) {
        synchronized (mLock) {
            if (!isTaskActiveLocked(taskId, cancelToken)) {
                safeDelete(apkFile);
                return;
            }
            mCurrent.state = STATE_VERIFYING;
            mCurrent.progress = 100;
            mCurrent.downloadedBytes = apkFile.length();
            mCurrent.totalBytes = apkFile.length();
            mCurrent.apkFilePath = apkFile.getAbsolutePath();
            mCurrent.message = "正在解析并校验 APK 安装包…";
            notifyListenersLocked();
        }

        if (!hasZipMagic(apkFile)) {
            safeDelete(apkFile);
            failTask(taskId, "所选文件不是有效的 APK 安装包");
            return;
        }

        PackageManager pm = mAppContext.getPackageManager();
        PackageInfo archiveInfo = readPackageArchiveInfo(pm, apkFile.getAbsolutePath());
        if (archiveInfo == null || TextUtils.isEmpty(archiveInfo.packageName)) {
            safeDelete(apkFile);
            failTask(taskId, "无法解析 APK 信息，文件可能已损坏或不兼容当前电视系统");
            return;
        }

        String appName = safeName;
        ApplicationInfo ai = archiveInfo.applicationInfo;
        if (ai != null) {
            ai.sourceDir = apkFile.getAbsolutePath();
            ai.publicSourceDir = apkFile.getAbsolutePath();
            CharSequence label = ai.loadLabel(pm);
            if (!TextUtils.isEmpty(label)) {
                appName = label.toString().trim();
            }
        }

        String pkgName = archiveInfo.packageName;
        String verName = !TextUtils.isEmpty(archiveInfo.versionName) ? archiveInfo.versionName : "";
        long verCode = getVersionCodeCompat(archiveInfo);
        boolean isSelfUpdate = mAppContext.getPackageName().equals(pkgName);

        boolean isInstalled = false;
        String currentVerName = "";
        long currentVerCode = 0L;
        boolean isDowngrade = false;
        boolean sigMismatch = false;
        try {
            PackageInfo installed = readInstalledPackageInfo(pm, pkgName);
            if (installed != null) {
                isInstalled = true;
                currentVerName = !TextUtils.isEmpty(installed.versionName) ? installed.versionName : "";
                currentVerCode = getVersionCodeCompat(installed);
                if (verCode > 0L && currentVerCode > 0L && verCode < currentVerCode) {
                    isDowngrade = true;
                }
                sigMismatch = isSignatureDefinitelyMismatched(installed, archiveInfo);
            }
        } catch (Exception ignored) {
        }

        StringBuilder warn = new StringBuilder();
        if (sigMismatch) {
            warn.append("签名与已安装版本不一致（例如 Debug 与 Release 包混装），系统可能会提示安装失败");
        }
        if (isDowngrade) {
            if (warn.length() > 0) warn.append("；");
            warn.append("安装包版本号低于当前已安装版本，系统可能拒绝降级覆盖");
        }

        boolean needsPerm = !canRequestPackageInstalls(mAppContext);
        synchronized (mLock) {
            if (!isTaskActiveLocked(taskId, cancelToken)) {
                return;
            }
            mCurrent.appName = appName;
            mCurrent.packageName = pkgName;
            mCurrent.versionName = verName;
            mCurrent.versionCode = verCode;
            mCurrent.isSelfUpdate = isSelfUpdate;
            mCurrent.isInstalled = isInstalled;
            mCurrent.currentVersionName = currentVerName;
            mCurrent.currentVersionCode = currentVerCode;
            mCurrent.isDowngrade = isDowngrade;
            mCurrent.signatureMismatch = sigMismatch;
            mCurrent.warning = warn.toString();

            if (needsPerm) {
                mCurrent.state = STATE_NEED_PERMISSION;
                mCurrent.message = "需要开启「允许安装未知应用」权限后才能安装";
                notifyListenersLocked();
                return;
            }
            mCurrent.state = STATE_INSTALLING;
            mCurrent.message = isSelfUpdate
                    ? "已唤起系统安装器更新 Aura，请在电视上确认安装"
                    : "已唤起系统安装器，请在电视上确认安装";
            notifyListenersLocked();
        }

        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                String err = launchSystemInstallerInternal(mAppContext, apkFile);
                if (!TextUtils.isEmpty(err)) {
                    failTask(taskId, err);
                }
            }
        });
    }

    /**
     * Re-attempts launching the system package installer for the current verified APK
     * (e.g., after returning from the Unknown App Sources settings page or tapping retry).
     */
    public String triggerInstallForCurrentApk(Context activityOrAppContext) {
        Context ctx = activityOrAppContext != null ? activityOrAppContext : mAppContext;
        File apkFile;
        String taskId;
        boolean isSelfUpdate;
        synchronized (mLock) {
            if (TextUtils.isEmpty(mCurrent.apkFilePath)) {
                return "当前没有可安装的 APK 文件";
            }
            apkFile = new File(mCurrent.apkFilePath);
            taskId = mCurrent.taskId;
            isSelfUpdate = mCurrent.isSelfUpdate;
        }
        if (!apkFile.exists() || !apkFile.isFile()) {
            failTask(taskId, "安装包文件已失效，请重新推送");
            return "安装包文件已失效，请重新推送";
        }
        if (!canRequestPackageInstalls(ctx)) {
            synchronized (mLock) {
                if (taskId.equals(mCurrent.taskId)) {
                    mCurrent.state = STATE_NEED_PERMISSION;
                    mCurrent.message = "尚未开启「允许安装未知应用」权限，请先在系统设置中允许";
                    notifyListenersLocked();
                }
            }
            return "尚未开启安装未知应用权限";
        }

        String err = launchSystemInstallerInternal(ctx, apkFile);
        if (!TextUtils.isEmpty(err)) {
            failTask(taskId, err);
            return err;
        }
        synchronized (mLock) {
            if (taskId.equals(mCurrent.taskId)) {
                mCurrent.state = STATE_INSTALLING;
                mCurrent.message = isSelfUpdate
                        ? "已唤起系统安装器更新 Aura，请在电视上确认安装"
                        : "已唤起系统安装器，请在电视上确认安装";
                notifyListenersLocked();
            }
        }
        return null;
    }

    public static boolean canRequestPackageInstalls(Context context) {
        if (context == null) return false;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return true;
        }
        try {
            return context.getPackageManager().canRequestPackageInstalls();
        } catch (Exception e) {
            return true;
        }
    }

    public static boolean openUnknownSourcesSettings(Context context) {
        if (context == null) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                intent.setData(Uri.parse("package:" + context.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
                return true;
            } catch (Exception ignored) {
            }
        }
        try {
            Intent fallback = new Intent(Settings.ACTION_SECURITY_SETTINGS);
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(fallback);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static Drawable loadApkIcon(Context context, String apkPath) {
        if (context == null || TextUtils.isEmpty(apkPath)) return null;
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo pi = pm.getPackageArchiveInfo(apkPath, 0);
            if (pi != null && pi.applicationInfo != null) {
                pi.applicationInfo.sourceDir = apkPath;
                pi.applicationInfo.publicSourceDir = apkPath;
                return pi.applicationInfo.loadIcon(pm);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private String launchSystemInstallerInternal(Context context, File apkFile) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            Uri uri;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                uri = FileProvider.getUriForFile(
                        context,
                        context.getPackageName() + ".fileprovider",
                        apkFile
                );
                intent.setDataAndType(uri, "application/vnd.android.package-archive");
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    List<ResolveInfo> resList = context.getPackageManager()
                            .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY);
                    if (resList != null) {
                        for (ResolveInfo ri : resList) {
                            if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                                context.grantUriPermission(
                                        ri.activityInfo.packageName,
                                        uri,
                                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                                );
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            } else {
                ensureLegacyReadable(apkFile);
                uri = Uri.fromFile(apkFile);
                intent.setDataAndType(uri, "application/vnd.android.package-archive");
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(intent);
            return null;
        } catch (Exception e) {
            Log.e(TAG, "Failed to launch system package installer", e);
            return "无法唤起系统安装器：" + (e.getMessage() != null ? e.getMessage() : "系统不支持安装");
        }
    }

    private void launchInstallUiActivity() {
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    Intent intent = new Intent(mAppContext, TvApkInstallActivity.class);
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    mAppContext.startActivity(intent);
                } catch (Exception e) {
                    Log.w(TAG, "Failed to start TvApkInstallActivity", e);
                }
            }
        });
    }

    private void failTask(String taskId, String errorMsg) {
        synchronized (mLock) {
            if (!TextUtils.isEmpty(mCurrent.taskId) && !mCurrent.taskId.equals(taskId)) {
                return;
            }
            mCurrent.taskId = taskId;
            mCurrent.state = STATE_FAILED;
            mCurrent.message = errorMsg;
            notifyListenersLocked();
        }
    }

    private boolean isTaskActiveLocked(String taskId, AtomicBoolean cancelToken) {
        return !cancelToken.get() && taskId.equals(mCurrent.taskId);
    }

    private void notifyListenersLocked() {
        final InstallSnapshot snap = mCurrent.copy();
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : mListeners) {
                    l.onInstallStateChanged(snap);
                }
            }
        });
    }

    private static File getUpdatesDir(Context context) {
        // Some legacy TV ROMs return an external cache path that the app cannot write to.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            try {
                File external = prepareUpdatesDir(context.getExternalCacheDir());
                if (external != null) return external;
            } catch (SecurityException e) {
                Log.w(TAG, "External APK cache unavailable", e);
            }
        }
        // Matches the FileProvider cache-path on Android 7+.
        try {
            File internal = prepareUpdatesDir(context.getCacheDir());
            if (internal != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                // Legacy file:// installers need traversal, but not directory listing.
                internal.setExecutable(true, false);
            }
            return internal;
        } catch (SecurityException e) {
            Log.w(TAG, "Internal APK cache unavailable", e);
            return null;
        }
    }

    private static File prepareUpdatesDir(File cache) {
        if (cache == null) return null;
        File dir = new File(cache, "updates");
        if ((!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) || !dir.canWrite()) {
            Log.w(TAG, "APK cache is not writable: " + dir);
            return null;
        }
        return dir;
    }

    private static void ensureLegacyReadable(File file) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N && file != null) {
            try {
                file.setReadable(true, false);
            } catch (Exception ignored) {
            }
        }
    }

    private static void cleanupOldApks(File dir, File keepFile) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f == null || !f.isFile()) continue;
            if (keepFile != null && keepFile.getAbsolutePath().equals(f.getAbsolutePath())) continue;
            String n = f.getName().toLowerCase(Locale.US);
            if (n.endsWith(".apk") || n.endsWith(".part")) {
                safeDelete(f);
            }
        }
    }

    private static void safeDelete(File file) {
        if (file != null && file.exists()) {
            try {
                file.delete();
            } catch (Exception ignored) {
            }
        }
    }

    private static boolean hasZipMagic(File file) {
        if (file == null || !file.isFile() || file.length() < 4L) return false;
        byte[] magic = new byte[4];
        try (FileInputStream fis = new FileInputStream(file)) {
            int n = fis.read(magic);
            return n == 4 && magic[0] == 0x50 && magic[1] == 0x4B
                    && magic[2] == 0x03 && magic[3] == 0x04;
        } catch (Exception e) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static PackageInfo readPackageArchiveInfo(PackageManager pm, String apkPath) {
        try {
            int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo pi = pm.getPackageArchiveInfo(apkPath, flags);
            if (pi != null) return pi;
        } catch (Exception ignored) {
        }
        try {
            return pm.getPackageArchiveInfo(apkPath, 0);
        } catch (Exception ignored) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static PackageInfo readInstalledPackageInfo(PackageManager pm, String pkgName) {
        try {
            int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            return pm.getPackageInfo(pkgName, flags);
        } catch (Exception e) {
            try {
                return pm.getPackageInfo(pkgName, 0);
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static long getVersionCodeCompat(PackageInfo pi) {
        if (pi == null) return 0L;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return pi.getLongVersionCode();
        }
        return pi.versionCode;
    }

    @SuppressWarnings("deprecation")
    private static Signature[] extractSignatures(PackageInfo pi) {
        if (pi == null) return null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            SigningInfo si = pi.signingInfo;
            if (si != null) {
                Signature[] sigs = si.hasMultipleSigners()
                        ? si.getApkContentsSigners()
                        : si.getSigningCertificateHistory();
                if (sigs != null && sigs.length > 0) return sigs;
            }
        }
        return (pi.signatures != null && pi.signatures.length > 0) ? pi.signatures : null;
    }

    private static boolean isSignatureDefinitelyMismatched(PackageInfo installed, PackageInfo archive) {
        Signature[] a = extractSignatures(installed);
        Signature[] b = extractSignatures(archive);
        if (a == null || b == null || a.length == 0 || b.length == 0) {
            return false;
        }
        for (Signature sa : a) {
            for (Signature sb : b) {
                if (sa != null && sb != null && Arrays.equals(sa.toByteArray(), sb.toByteArray())) {
                    return false;
                }
            }
        }
        return true;
    }

    public static String sanitizeApkFilename(String raw) {
        String name = raw != null ? raw.trim() : "";
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[^a-zA-Z0-9._\\-\u4e00-\u9fa5]", "_");
        if (name.isEmpty()) {
            name = "package.apk";
        }
        if (!name.toLowerCase(Locale.US).endsWith(".apk")) {
            name = name + ".apk";
        }
        if (name.length() > 80) {
            name = name.substring(0, 76) + ".apk";
        }
        return name;
    }

    public static String formatSize(long bytes) {
        if (bytes < 0L) return "--";
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }
}
