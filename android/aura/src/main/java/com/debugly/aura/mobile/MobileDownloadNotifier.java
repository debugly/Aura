package com.debugly.aura.mobile;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.text.TextUtils;

import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.debugly.aura.R;
import com.debugly.aura.mobile.MobileDownloadManager.DownloadTask;
import com.debugly.aura.tv.ui.TvLibraryActivity;

import java.io.File;

/**
 * Local Android notification helper for offline download completion and error alerts.
 * - Creates an Android 8+ NotificationChannel ("离线下载通知").
 * - Requests POST_NOTIFICATIONS runtime permission cleanly on Android 13+ when a download starts.
 * - Tapping a notification opens MobileSourceHubActivity directly on 我的 -> 下载管理.
 */
public final class MobileDownloadNotifier {

    public static final String CHANNEL_ID = "aura_download_status";
    private static final String CHANNEL_NAME = "离线下载通知";
    private static final String CHANNEL_DESC = "剧集离线下载完成或出错时通知提醒";

    public static final String EXTRA_OPEN_TAB = "extra_open_tab";
    public static final String EXTRA_PROFILE_SECTION = "extra_profile_section";

    private static final String PREFS_NAME = "aura_download_notifier";
    private static final String KEY_ASKED_PERMISSION = "asked_post_notifications";
    private static final int REQ_POST_NOTIFICATIONS = 9102;
    private static final int NOTIFICATION_ID_BASE = 21000;
    private static final int NOTIFICATION_ID_RANGE = 10000;

    private MobileDownloadNotifier() {
    }

    public static void ensureChannel(Context context) {
        if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel existing = nm.getNotificationChannel(CHANNEL_ID);
        if (existing != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_DEFAULT
        );
        channel.setDescription(CHANNEL_DESC);
        channel.enableLights(true);
        channel.setLightColor(MobileUiKit.COLOR_ACCENT);
        channel.enableVibration(true);
        nm.createNotificationChannel(channel);
    }

    /**
     * Prompts for POST_NOTIFICATIONS once on Android 13+ when the user initiates/resumes a download.
     */
    public static void requestPermissionIfNeeded(Activity activity) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        ensureChannel(activity);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) {
            return;
        }
        SharedPreferences prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean alreadyAsked = prefs.getBoolean(KEY_ASKED_PERMISSION, false);
        if (alreadyAsked && !ActivityCompat.shouldShowRequestPermissionRationale(
                activity, Manifest.permission.POST_NOTIFICATIONS)) {
            return;
        }
        prefs.edit().putBoolean(KEY_ASKED_PERMISSION, true).apply();
        try {
            ActivityCompat.requestPermissions(
                    activity,
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQ_POST_NOTIFICATIONS
            );
        } catch (Exception ignored) {
        }
    }

    public static boolean canPostNotifications(Context context) {
        if (context == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled();
    }

    public static void notifyDownloadCompleted(Context context, DownloadTask task) {
        if (context == null || task == null) {
            return;
        }
        Context appCtx = context.getApplicationContext();
        ensureChannel(appCtx);
        if (!canPostNotifications(appCtx)) {
            return;
        }

        String dramaTitle = !TextUtils.isEmpty(task.getDramaTitle()) ? task.getDramaTitle() : "离线剧集";
        String epLabel = MobileProfilePanel.extractShortEpisodeLabel(task.episodeTitle, task.episodeIndex);
        String sizeText = task.downloadedBytes > 0L
                ? MobileDownloadManager.formatFileSize(task.downloadedBytes)
                : "";

        String title = "下载完成 · " + dramaTitle;
        StringBuilder body = new StringBuilder();
        body.append(epLabel);
        if (!TextUtils.isEmpty(sizeText)) {
            body.append(" · ").append(sizeText);
        }
        body.append("，已缓存到本地，点击查看");

        int notifId = notificationIdForTask(task.taskId);
        PendingIntent contentIntent = buildOpenDownloadsIntent(appCtx, notifId);
        Bitmap largeIcon = decodePosterThumbnail(task.localPosterPath);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(appCtx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_download_done)
                .setColor(MobileUiKit.COLOR_SUCCESS)
                .setContentTitle(title)
                .setContentText(body.toString())
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body.toString()))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(contentIntent)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true);

        if (largeIcon != null) {
            builder.setLargeIcon(largeIcon);
        }

        try {
            NotificationManagerCompat.from(appCtx).notify(notifId, builder.build());
        } catch (SecurityException ignored) {
        }
    }

    public static void notifyDownloadFailed(Context context, DownloadTask task, String errorMessage) {
        if (context == null || task == null) {
            return;
        }
        Context appCtx = context.getApplicationContext();
        ensureChannel(appCtx);
        if (!canPostNotifications(appCtx)) {
            return;
        }

        String dramaTitle = !TextUtils.isEmpty(task.getDramaTitle()) ? task.getDramaTitle() : "离线剧集";
        String epLabel = MobileProfilePanel.extractShortEpisodeLabel(task.episodeTitle, task.episodeIndex);
        String reason = !TextUtils.isEmpty(errorMessage) ? errorMessage : "网络异常或资源不可用";

        String title = "下载出错 · " + dramaTitle;
        String body = epLabel + " · " + reason + "（点击前往下载管理重试）";

        int notifId = notificationIdForTask(task.taskId);
        PendingIntent contentIntent = buildOpenDownloadsIntent(appCtx, notifId);
        Bitmap largeIcon = decodePosterThumbnail(task.localPosterPath);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(appCtx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_download_error)
                .setColor(MobileUiKit.COLOR_DANGER)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setContentIntent(contentIntent)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true);

        if (largeIcon != null) {
            builder.setLargeIcon(largeIcon);
        }

        try {
            NotificationManagerCompat.from(appCtx).notify(notifId, builder.build());
        } catch (SecurityException ignored) {
        }
    }

    public static void cancelTaskNotification(Context context, String taskId) {
        if (context == null || TextUtils.isEmpty(taskId)) {
            return;
        }
        try {
            NotificationManagerCompat.from(context.getApplicationContext())
                    .cancel(notificationIdForTask(taskId));
        } catch (Exception ignored) {
        }
    }

    public static void cancelAll(Context context) {
        if (context == null) {
            return;
        }
        try {
            NotificationManagerCompat.from(context.getApplicationContext()).cancelAll();
        } catch (Exception ignored) {
        }
    }

    private static int notificationIdForTask(String taskId) {
        if (TextUtils.isEmpty(taskId)) {
            return NOTIFICATION_ID_BASE;
        }
        return NOTIFICATION_ID_BASE + ((taskId.hashCode() & 0x7FFFFFFF) % NOTIFICATION_ID_RANGE);
    }

    private static PendingIntent buildOpenDownloadsIntent(Context context, int requestCode) {
        Intent intent;
        if (MobileUiKit.isTvDevice(context)) {
            intent = new Intent(context, TvLibraryActivity.class);
            intent.putExtra(TvLibraryActivity.EXTRA_OPEN_SECTION, TvLibraryActivity.SECTION_DOWNLOADS);
        } else {
            intent = new Intent(context, MobileSourceHubActivity.class);
            intent.putExtra(EXTRA_OPEN_TAB, MobileSourceHubActivity.TAB_PROFILE);
            intent.putExtra(EXTRA_PROFILE_SECTION, MobileProfilePanel.SECTION_DOWNLOADS);
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(context, requestCode, intent, flags);
    }

    private static Bitmap decodePosterThumbnail(String localPosterPath) {
        if (TextUtils.isEmpty(localPosterPath)) {
            return null;
        }
        File file = new File(localPosterPath);
        if (!file.exists() || file.length() <= 0L) {
            return null;
        }
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(localPosterPath, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null;
            }
            int targetPx = 128;
            int sample = 1;
            int minSide = Math.min(bounds.outWidth, bounds.outHeight);
            while (minSide / (sample * 2) >= targetPx) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap raw = BitmapFactory.decodeFile(localPosterPath, opts);
            if (raw == null) {
                return null;
            }
            int w = raw.getWidth();
            int h = raw.getHeight();
            int side = Math.min(w, h);
            if (side <= 0) {
                return raw;
            }
            int x = (w - side) / 2;
            int y = Math.max(0, (h - side) / 4); // bias slightly upward for poster faces/titles
            Bitmap cropped = Bitmap.createBitmap(raw, x, y, side, side);
            if (cropped != raw) {
                raw.recycle();
            }
            return cropped;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
