package com.debugly.aura.remote;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.debugly.aura.remote.PairedDeviceStore.PairedDevice;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Phone-side HTTP client for pairing with and pushing media to paired TV / macOS receivers.
 */
public final class RemoteCastClient {

    public static final class CastItem {
        public final String url;
        public final String title;
        public final String mediaType;
        public final int rotation;
        public final boolean isLive;

        public CastItem(String url, String title, String mediaType, int rotation) {
            this(url, title, mediaType, rotation, false);
        }

        public CastItem(String url, String title, String mediaType, int rotation, boolean isLive) {
            this.url = url;
            this.title = title;
            this.mediaType = mediaType;
            this.rotation = rotation;
            this.isLive = isLive;
        }
    }

    public interface PairCallback {
        void onResult(PairedDevice device, String errorMessage);
    }

    public interface CastCallback {
        void onResult(boolean ok, String message);
    }

    public interface InstallCallback {
        void onResult(boolean ok, String taskId, String message);
    }

    public interface InstallStatusCallback {
        void onResult(boolean ok, JSONObject status, String errorMessage);
    }

    private static final ExecutorService sPool = Executors.newCachedThreadPool();
    private static final Handler sMain = new Handler(Looper.getMainLooper());

    private RemoteCastClient() {
    }

    public static void pair(final Context context, final RemoteProtocol.PairInfo info, final PairCallback cb) {
        final Context appCtx = context.getApplicationContext();
        sPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("token", info.token);
                    body.put("phoneId", RemoteProtocol.getDeviceId(appCtx));
                    body.put("phoneName", RemoteProtocol.getDeviceName(appCtx));

                    HttpResult res = postJson(info.baseUrl() + RemoteProtocol.PATH_PAIR, body.toString(), 6000);
                    JSONObject resp = parseJsonQuietly(res.body);
                    if (res.code == 200 && resp != null && resp.optBoolean("ok", false)) {
                        PairedDevice dev = new PairedDevice();
                        dev.deviceId = !TextUtils.isEmpty(resp.optString("id")) ? resp.optString("id") : info.deviceId;
                        dev.name = !TextUtils.isEmpty(resp.optString("name")) ? resp.optString("name") : info.name;
                        dev.platform = !TextUtils.isEmpty(resp.optString("platform"))
                                ? resp.optString("platform") : info.platform;
                        dev.host = info.host;
                        dev.port = info.port;
                        dev.token = info.token;
                        final PairedDevice saved = PairedDeviceStore.getInstance(appCtx).upsert(dev);
                        sMain.post(new Runnable() {
                            @Override
                            public void run() {
                                if (cb != null) cb.onResult(saved, null);
                            }
                        });
                        return;
                    }
                    final String err = (resp != null && !TextUtils.isEmpty(resp.optString("msg")))
                            ? resp.optString("msg")
                            : ("配对失败 (HTTP " + res.code + ")");
                    sMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cb != null) cb.onResult(null, err);
                        }
                    });
                } catch (Exception e) {
                    final String msg = "无法连接到 " + info.host + ":" + info.port + "，请确认在同一局域网且目标设备已打开影视库";
                    sMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cb != null) cb.onResult(null, msg);
                        }
                    });
                }
            }
        });
    }

    public static void cast(final Context context, final PairedDevice device,
                            final List<CastItem> items, final int startIndex, final CastCallback cb) {
        final Context appCtx = context.getApplicationContext();
        final boolean needsLocalShare = containsLocalShareUrl(items);
        final boolean wasKeepAliveRunning = RemoteShareKeepAliveService.isRunning();
        if (needsLocalShare) {
            int safeStart = (items != null && !items.isEmpty())
                    ? Math.max(0, Math.min(items.size() - 1, startIndex)) : 0;
            String title = (items != null && !items.isEmpty() && items.get(safeStart) != null)
                    ? items.get(safeStart).title : "";
            // Start foreground service synchronously while Activity is still in foreground (Android 12+)
            RemoteShareKeepAliveService.start(appCtx, device != null ? device.name : "", title);
        }
        sPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("token", device.token);
                    body.put("phoneId", RemoteProtocol.getDeviceId(appCtx));
                    body.put("phoneName", RemoteProtocol.getDeviceName(appCtx));
                    body.put("startIndex", Math.max(0, startIndex));
                    JSONArray arr = new JSONArray();
                    for (CastItem it : items) {
                        JSONObject o = new JSONObject();
                        o.put("url", it.url);
                        o.put("title", it.title != null ? it.title : "");
                        o.put("mediaType", it.mediaType);
                        o.put("rotation", it.rotation);
                        if (it.isLive) {
                            o.put("isLive", true);
                        }
                        arr.put(o);
                    }
                    body.put("items", arr);

                    HttpResult res = postJson(device.baseUrl() + RemoteProtocol.PATH_CAST, body.toString(), 8000);
                    JSONObject resp = parseJsonQuietly(res.body);
                    if (res.code == 200 && resp != null && resp.optBoolean("ok", false)) {
                        PairedDeviceStore.getInstance(appCtx).touchUsed(device.deviceId);
                        if (needsLocalShare) {
                            RemoteMediaShareServer.getInstance(appCtx).touchActivity();
                        }
                        final String okMsg = !TextUtils.isEmpty(resp.optString("msg"))
                                ? resp.optString("msg") : ("已推送到「" + device.name + "」");
                        sMain.post(new Runnable() {
                            @Override
                            public void run() {
                                if (cb != null) cb.onResult(true, okMsg);
                            }
                        });
                        return;
                    }
                    if (needsLocalShare && !wasKeepAliveRunning) {
                        RemoteShareKeepAliveService.stop(appCtx);
                    }
                    final String err = (resp != null && !TextUtils.isEmpty(resp.optString("msg")))
                            ? resp.optString("msg")
                            : ("推送失败 (HTTP " + res.code + ")");
                    sMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cb != null) cb.onResult(false, err);
                        }
                    });
                } catch (Exception e) {
                    if (needsLocalShare && !wasKeepAliveRunning) {
                        RemoteShareKeepAliveService.stop(appCtx);
                    }
                    final String msg = "无法连接到「" + device.name + "」(" + device.addressLabel()
                            + ")，请确认设备在线且处于同一局域网";
                    sMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cb != null) cb.onResult(false, msg);
                        }
                    });
                }
            }
        });
    }

    private static boolean containsLocalShareUrl(List<CastItem> items) {
        if (items == null) return false;
        for (CastItem it : items) {
            if (it != null && it.url != null && it.url.contains("/aura-share/")) {
                return true;
            }
        }
        return false;
    }

    public static void installApk(final Context context, final PairedDevice device,
                                  final String apkUrl, final String filename, final long fileSize,
                                  final InstallCallback cb) {
        final Context appCtx = context.getApplicationContext();
        final boolean needsLocalShare = apkUrl != null && apkUrl.contains("/aura-share/");
        final boolean wasKeepAliveRunning = RemoteShareKeepAliveService.isRunning();
        if (needsLocalShare) {
            String title = !TextUtils.isEmpty(filename) ? ("安装 " + filename) : "安装 APK";
            RemoteShareKeepAliveService.start(appCtx, device != null ? device.name : "", title);
        }
        sPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("token", device.token);
                    body.put("phoneId", RemoteProtocol.getDeviceId(appCtx));
                    body.put("phoneName", RemoteProtocol.getDeviceName(appCtx));
                    body.put("url", apkUrl);
                    body.put("filename", filename != null ? filename : "package.apk");
                    if (fileSize > 0L) {
                        body.put("size", fileSize);
                    }

                    HttpResult res = postJson(device.baseUrl() + RemoteProtocol.PATH_INSTALL_APK,
                            body.toString(), 8000);
                    JSONObject resp = parseJsonQuietly(res.body);
                    if (res.code == 200 && resp != null && resp.optBoolean("ok", false)) {
                        PairedDeviceStore.getInstance(appCtx).touchUsed(device.deviceId);
                        if (needsLocalShare) {
                            RemoteMediaShareServer.getInstance(appCtx).touchActivity();
                        }
                        final String taskId = resp.optString("taskId", "");
                        final String okMsg = !TextUtils.isEmpty(resp.optString("msg"))
                                ? resp.optString("msg") : ("已发送到「" + device.name + "」");
                        sMain.post(new Runnable() {
                            @Override
                            public void run() {
                                if (cb != null) cb.onResult(true, taskId, okMsg);
                            }
                        });
                        return;
                    }
                    if (needsLocalShare && !wasKeepAliveRunning) {
                        RemoteShareKeepAliveService.stop(appCtx);
                    }
                    final String err;
                    if (res.code == 404) {
                        err = "电视端 Aura 版本较旧，暂不支持远程安装 APK（请先更新电视端 Aura）";
                    } else if (resp != null && !TextUtils.isEmpty(resp.optString("msg"))) {
                        err = resp.optString("msg");
                    } else {
                        err = "推送安装包失败 (HTTP " + res.code + ")";
                    }
                    sMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cb != null) cb.onResult(false, "", err);
                        }
                    });
                } catch (Exception e) {
                    if (needsLocalShare && !wasKeepAliveRunning) {
                        RemoteShareKeepAliveService.stop(appCtx);
                    }
                    final String msg = "无法连接到「" + device.name + "」(" + device.addressLabel()
                            + ")，请确认电视在线且处于同一局域网";
                    sMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cb != null) cb.onResult(false, "", msg);
                        }
                    });
                }
            }
        });
    }

    public static void queryInstallStatus(final Context context, final PairedDevice device,
                                          final String taskId, final InstallStatusCallback cb) {
        sPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("token", device.token);
                    body.put("taskId", taskId != null ? taskId : "");
                    HttpResult res = postJson(device.baseUrl() + RemoteProtocol.PATH_INSTALL_STATUS,
                            body.toString(), 4000);
                    JSONObject resp = parseJsonQuietly(res.body);
                    if (res.code == 200 && resp != null && resp.optBoolean("ok", false)) {
                        sMain.post(new Runnable() {
                            @Override
                            public void run() {
                                if (cb != null) cb.onResult(true, resp, null);
                            }
                        });
                        return;
                    }
                    final String err = (resp != null && !TextUtils.isEmpty(resp.optString("msg")))
                            ? resp.optString("msg") : ("状态查询失败 (HTTP " + res.code + ")");
                    sMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cb != null) cb.onResult(false, null, err);
                        }
                    });
                } catch (Exception e) {
                    sMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cb != null) cb.onResult(false, null, "连接已断开");
                        }
                    });
                }
            }
        });
    }

    private static final class HttpResult {
        final int code;
        final String body;

        HttpResult(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    private static HttpResult postJson(String urlStr, String json, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] payload = json.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            int code = conn.getResponseCode();
            InputStream in = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            String respBody = "";
            if (in != null) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                in.close();
                respBody = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
            return new HttpResult(code, respBody);
        } finally {
            conn.disconnect();
        }
    }

    private static JSONObject parseJsonQuietly(String s) {
        if (TextUtils.isEmpty(s)) return null;
        try {
            return new JSONObject(s);
        } catch (Exception e) {
            return null;
        }
    }
}
