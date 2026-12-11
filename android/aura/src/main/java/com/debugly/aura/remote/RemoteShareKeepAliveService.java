package com.debugly.aura.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import com.debugly.aura.R;
import com.debugly.aura.mobile.MobileRemoteControlActivity;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Foreground service keeping {@link RemoteMediaShareServer} alive while the phone
 * is backgrounded or screen-locked during LAN casting of offline episodes, gallery
 * media, or local storage files.
 *
 * <p>Uses {@code FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK} (no 6-hour Android 15 dataSync cap),
 * holds a {@link PowerManager#PARTIAL_WAKE_LOCK} and {@link WifiManager.WifiLock}, and
 * automatically stops after 30 minutes of HTTP inactivity to avoid battery drain.</p>
 */
public final class RemoteShareKeepAliveService extends Service {

    private static final String TAG = "AuraShareKeepAlive";
    private static final String CHANNEL_ID = "aura_remote_cast_keepalive";
    private static final String CHANNEL_NAME = "远程投屏后台共享";
    private static final int NOTIFICATION_ID = 29191;

    private static final String ACTION_START = "com.debugly.aura.remote.action.START_KEEPALIVE";
    private static final String ACTION_STOP = "com.debugly.aura.remote.action.STOP_KEEPALIVE";
    private static final String EXTRA_DEVICE_NAME = "extra_device_name";
    private static final String EXTRA_MEDIA_TITLE = "extra_media_title";

    private static final long IDLE_CHECK_INTERVAL_MS = 60_000L;
    private static final long IDLE_TIMEOUT_MS = 30 * 60_000L;

    public interface StateListener {
        void onKeepAliveStateChanged(boolean running, String deviceName, String title);
    }

    private static volatile boolean sRunning = false;
    private static volatile String sActiveDeviceName = "";
    private static volatile String sActiveTitle = "";
    private static final CopyOnWriteArrayList<StateListener> sListeners = new CopyOnWriteArrayList<>();
    private static final Handler sMain = new Handler(Looper.getMainLooper());

    private PowerManager.WakeLock mWakeLock;
    private WifiManager.WifiLock mWifiLock;

    private final Runnable mIdleCheckRunnable = new Runnable() {
        @Override
        public void run() {
            if (!sRunning) return;
            long lastAct = RemoteMediaShareServer.getInstance(RemoteShareKeepAliveService.this)
                    .getLastActivityElapsedMs();
            long idleMs = SystemClock.elapsedRealtime() - lastAct;
            if (lastAct > 0L && idleMs >= IDLE_TIMEOUT_MS) {
                Log.i(TAG, "Auto-stopping share keep-alive after " + (idleMs / 60000L) + " min idle");
                stopSelfCleanly();
                return;
            }
            sMain.postDelayed(this, IDLE_CHECK_INTERVAL_MS);
        }
    };

    public static boolean isRunning() {
        return sRunning;
    }

    public static String getActiveDeviceName() {
        return sActiveDeviceName;
    }

    public static String getActiveTitle() {
        return sActiveTitle;
    }

    public static void addListener(StateListener listener) {
        if (listener != null && !sListeners.contains(listener)) {
            sListeners.add(listener);
        }
    }

    public static void removeListener(StateListener listener) {
        if (listener != null) {
            sListeners.remove(listener);
        }
    }

    private static void notifyStateChanged() {
        final boolean running = sRunning;
        final String dev = sActiveDeviceName;
        final String title = sActiveTitle;
        sMain.post(new Runnable() {
            @Override
            public void run() {
                for (StateListener l : sListeners) {
                    l.onKeepAliveStateChanged(running, dev, title);
                }
            }
        });
    }

    /**
     * Starts (or updates) the foreground keep-alive service. Must be called while
     * the app is in the foreground on Android 12+.
     */
    public static void start(Context context, String deviceName, String mediaTitle) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        Intent intent = new Intent(app, RemoteShareKeepAliveService.class);
        intent.setAction(ACTION_START);
        intent.putExtra(EXTRA_DEVICE_NAME, deviceName != null ? deviceName : "");
        intent.putExtra(EXTRA_MEDIA_TITLE, mediaTitle != null ? mediaTitle : "");
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.startForegroundService(intent);
            } else {
                app.startService(intent);
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to start foreground keep-alive service: " + e.getMessage());
        }
    }

    public static void stop(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (!sRunning) return;
        try {
            Intent intent = new Intent(app, RemoteShareKeepAliveService.class);
            intent.setAction(ACTION_STOP);
            app.startService(intent);
        } catch (Exception e) {
            try {
                app.stopService(new Intent(app, RemoteShareKeepAliveService.class));
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopSelfCleanly();
            return START_NOT_STICKY;
        }

        String dev = intent != null ? intent.getStringExtra(EXTRA_DEVICE_NAME) : "";
        String title = intent != null ? intent.getStringExtra(EXTRA_MEDIA_TITLE) : "";
        if (!TextUtils.isEmpty(dev)) sActiveDeviceName = dev;
        if (!TextUtils.isEmpty(title)) sActiveTitle = title;

        ensureChannel();
        Notification notification = buildNotification(sActiveDeviceName, sActiveTitle);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Exception e) {
            Log.w(TAG, "startForeground failed: " + e.getMessage());
            stopSelfCleanly();
            return START_NOT_STICKY;
        }

        RemoteMediaShareServer.getInstance(this).ensureStarted();
        RemoteMediaShareServer.getInstance(this).touchActivity();
        acquireLocks();

        sRunning = true;
        notifyStateChanged();

        sMain.removeCallbacks(mIdleCheckRunnable);
        sMain.postDelayed(mIdleCheckRunnable, IDLE_CHECK_INTERVAL_MS);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        sMain.removeCallbacks(mIdleCheckRunnable);
        releaseLocks();
        sRunning = false;
        sActiveDeviceName = "";
        sActiveTitle = "";
        notifyStateChanged();
        super.onDestroy();
    }

    private void stopSelfCleanly() {
        sMain.removeCallbacks(mIdleCheckRunnable);
        releaseLocks();
        sRunning = false;
        sActiveDeviceName = "";
        sActiveTitle = "";
        notifyStateChanged();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Exception ignored) {
        }
        stopSelf();
    }

    private void acquireLocks() {
        try {
            if (mWakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Aura:RemoteMediaShare");
                    mWakeLock.setReferenceCounted(false);
                }
            }
            if (mWakeLock != null && !mWakeLock.isHeld()) {
                mWakeLock.acquire(4 * 60 * 60_000L);
            }
        } catch (Exception e) {
            Log.w(TAG, "acquire WakeLock failed: " + e.getMessage());
        }

        try {
            if (mWifiLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    int mode = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                            ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                            : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    mWifiLock = wm.createWifiLock(mode, "Aura:RemoteMediaShareWifi");
                    mWifiLock.setReferenceCounted(false);
                }
            }
            if (mWifiLock != null && !mWifiLock.isHeld()) {
                mWifiLock.acquire();
            }
        } catch (Exception e) {
            Log.w(TAG, "acquire WifiLock failed: " + e.getMessage());
        }
    }

    private void releaseLocks() {
        try {
            if (mWakeLock != null && mWakeLock.isHeld()) {
                mWakeLock.release();
            }
        } catch (Exception ignored) {
        }
        try {
            if (mWifiLock != null && mWifiLock.isHeld()) {
                mWifiLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW
        );
        ch.setDescription("投屏共享手机本地/离线媒体时保持后台局域网连接不断开");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String deviceName, String mediaTitle) {
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }

        Intent openIntent = new Intent(this, MobileRemoteControlActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 101, openIntent, piFlags);

        Intent stopIntent = new Intent(this, RemoteShareKeepAliveService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 102, stopIntent, piFlags);

        String title = TextUtils.isEmpty(deviceName)
                ? "正在局域网投屏共享"
                : ("正在投屏至「" + deviceName + "」");
        String text = TextUtils.isEmpty(mediaTitle)
                ? "后台保活运行中，切后台或锁屏不断连"
                : (mediaTitle + " · 后台保活中");

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setContentIntent(openPi)
                .addAction(0, "停止共享", stopPi)
                .build();
    }
}
