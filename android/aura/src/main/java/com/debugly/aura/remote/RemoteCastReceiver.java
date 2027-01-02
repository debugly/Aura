package com.debugly.aura.remote;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.widget.Toast;

import com.debugly.aura.BuildConfig;
import com.debugly.aura.tv.model.TVBoxModels.PlaylistItemMeta;
import com.debugly.aura.tv.player.AuraTvLivePlayerActivity;
import com.debugly.aura.tv.player.AuraTvPlayerActivity;
import com.debugly.aura.tv.player.TvImageViewerActivity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Receiver side (Android TV) of the remote-control protocol. Wired into
 * {@link com.debugly.aura.tv.server.AuraConfigHttpServer}.
 */
public final class RemoteCastReceiver {

    private static final String TAG = "AuraRemote";

    /** Minimal HTTP response returned to the embedding server. */
    public static final class Response {
        public final int status;
        public final String contentType;
        public final String body;

        Response(int status, String contentType, String body) {
            this.status = status;
            this.contentType = contentType;
            this.body = body;
        }
    }

    private static final String JSON = "application/json; charset=utf-8";
    private static final String PREFS_PAIRED_PHONES = "aura_remote_paired_phones_v1";
    private static final String KEY_PAIRED_PHONES = "phones_json";
    private static final Handler sMain = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<PairedPhoneListener> sListeners = new CopyOnWriteArrayList<>();

    public static final class PairedPhone {
        public final String phoneId;
        public final String phoneName;
        public final long pairedAtMs;

        public PairedPhone(String phoneId, String phoneName, long pairedAtMs) {
            this.phoneId = phoneId;
            this.phoneName = phoneName;
            this.pairedAtMs = pairedAtMs;
        }
    }

    public interface PairedPhoneListener {
        void onPairedPhonesChanged(String latestPhoneName);
    }

    public static void addPairedPhoneListener(PairedPhoneListener listener) {
        if (listener != null && !sListeners.contains(listener)) {
            sListeners.add(listener);
        }
    }

    public static void removePairedPhoneListener(PairedPhoneListener listener) {
        if (listener != null) {
            sListeners.remove(listener);
        }
    }

    public static synchronized List<PairedPhone> getPairedPhones(Context context) {
        List<PairedPhone> list = new ArrayList<>();
        if (context == null) return list;
        SharedPreferences sp = context.getApplicationContext()
                .getSharedPreferences(PREFS_PAIRED_PHONES, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY_PAIRED_PHONES, "");
        if (TextUtils.isEmpty(raw)) return list;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String name = o.optString("name", "").trim();
                if (name.isEmpty()) continue;
                String id = o.optString("id", name);
                long ts = o.optLong("ts", 0L);
                list.add(new PairedPhone(id, name, ts));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public static synchronized void recordPairedPhone(Context context, String phoneId, String phoneName) {
        if (context == null || TextUtils.isEmpty(phoneName)) return;
        String cleanName = phoneName.trim();
        String cleanId = !TextUtils.isEmpty(phoneId) ? phoneId.trim() : cleanName;
        List<PairedPhone> existing = getPairedPhones(context);
        List<PairedPhone> updated = new ArrayList<>();
        updated.add(new PairedPhone(cleanId, cleanName, System.currentTimeMillis()));
        for (PairedPhone p : existing) {
            if (!cleanId.equals(p.phoneId) && !cleanName.equals(p.phoneName)) {
                updated.add(p);
            }
        }
        savePairedPhones(context, updated);
        notifyPairedPhonesChanged(cleanName);
    }

    public static synchronized void clearPairedPhones(Context context) {
        if (context == null) return;
        context.getApplicationContext()
                .getSharedPreferences(PREFS_PAIRED_PHONES, Context.MODE_PRIVATE)
                .edit().remove(KEY_PAIRED_PHONES).apply();
        notifyPairedPhonesChanged(null);
    }

    private static void savePairedPhones(Context context, List<PairedPhone> list) {
        try {
            JSONArray arr = new JSONArray();
            for (PairedPhone p : list) {
                JSONObject o = new JSONObject();
                o.put("id", p.phoneId);
                o.put("name", p.phoneName);
                o.put("ts", p.pairedAtMs);
                arr.put(o);
            }
            context.getApplicationContext()
                    .getSharedPreferences(PREFS_PAIRED_PHONES, Context.MODE_PRIVATE)
                    .edit().putString(KEY_PAIRED_PHONES, arr.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private static void notifyPairedPhonesChanged(final String latestPhoneName) {
        sMain.post(new Runnable() {
            @Override
            public void run() {
                for (PairedPhoneListener l : sListeners) {
                    l.onPairedPhonesChanged(latestPhoneName);
                }
            }
        });
    }

    private RemoteCastReceiver() {
    }

    /** Returns {@code null} when the path is not a remote-control route. */
    public static Response handle(Context context, String method, String path, String body) {
        try {
            if ("GET".equals(method) && RemoteProtocol.PATH_PAIR_PAGE.equals(path)) {
                return new Response(200, "text/html; charset=utf-8", buildPairPageHtml(context));
            }
            if ("GET".equals(method) && RemoteProtocol.PATH_INFO.equals(path)) {
                return new Response(200, JSON, buildInfo(context).toString());
            }
            if ("POST".equals(method) && RemoteProtocol.PATH_PAIR.equals(path)) {
                return handlePair(context, body);
            }
            if ("POST".equals(method) && RemoteProtocol.PATH_CAST.equals(path)) {
                return handleCast(context, body);
            }
            if ("POST".equals(method) && RemoteProtocol.PATH_INSTALL_APK.equals(path)) {
                return handleInstallApk(context, body);
            }
            if ("POST".equals(method) && RemoteProtocol.PATH_INSTALL_STATUS.equals(path)) {
                return handleInstallStatus(context, body);
            }
        } catch (Exception e) {
            Log.w(TAG, "remote request failed: " + e);
            return error(400, "请求格式错误");
        }
        return null;
    }

    private static JSONObject buildInfo(Context context) throws Exception {
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("app", RemoteProtocol.APP_ID);
        o.put("v", RemoteProtocol.VERSION);
        o.put("id", RemoteProtocol.getDeviceId(context));
        o.put("name", RemoteProtocol.getDeviceName(context));
        o.put("platform", RemoteProtocol.PLATFORM_ANDROID_TV);
        o.put("packageName", context.getPackageName());
        o.put("versionName", BuildConfig.VERSION_NAME);
        o.put("versionCode", BuildConfig.VERSION_CODE);
        o.put("canInstallApk", true);
        return o;
    }

    private static Response handlePair(final Context context, String body) throws Exception {
        JSONObject req = new JSONObject(TextUtils.isEmpty(body) ? "{}" : body);
        if (!checkToken(context, req)) {
            return error(403, "配对码已失效，请在电视上重新打开配对二维码扫码");
        }
        final String phoneId = req.optString("phoneId", "");
        final String phoneName = req.optString("phoneName", "手机");
        recordPairedPhone(context, phoneId, phoneName);
        sMain.post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(context, "已与「" + phoneName + "」配对成功", Toast.LENGTH_SHORT).show();
            }
        });
        JSONObject resp = buildInfo(context);
        resp.put("msg", "配对成功");
        return new Response(200, JSON, resp.toString());
    }

    private static Response handleCast(final Context context, String body) throws Exception {
        JSONObject req = new JSONObject(TextUtils.isEmpty(body) ? "{}" : body);
        if (!checkToken(context, req)) {
            return error(403, "配对已失效，请重新扫码配对");
        }
        JSONArray arr = req.optJSONArray("items");
        if (arr == null || arr.length() == 0) {
            return error(400, "没有可播放的内容");
        }
        int startIndex = Math.max(0, Math.min(arr.length() - 1, req.optInt("startIndex", 0)));
        JSONObject start = arr.getJSONObject(startIndex);
        final String type = normalizeType(start);
        final boolean isLive = start.optBoolean("isLive", false);

        // Keep only items of the same media type so the receiver can page through them.
        final ArrayList<String> urls = new ArrayList<>();
        final ArrayList<String> titles = new ArrayList<>();
        final ArrayList<Integer> rotations = new ArrayList<>();
        int newStart = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            String url = it.optString("url", "").trim();
            if (url.isEmpty() || !type.equals(normalizeType(it))) continue;
            if (i == startIndex) newStart = urls.size();
            urls.add(url);
            titles.add(it.optString("title", ""));
            rotations.add(it.optInt("rotation", 0));
        }
        if (urls.isEmpty()) {
            return error(400, "没有可播放的内容");
        }
        final int finalStart = newStart;
        final String phoneId = req.optString("phoneId", "");
        final String phoneName = req.optString("phoneName", "手机");
        if (!TextUtils.isEmpty(phoneName)) {
            recordPairedPhone(context, phoneId, phoneName);
        }
        Log.i(TAG, "cast from " + phoneName + ": type=" + type + " live=" + isLive
                + " count=" + urls.size() + " start=" + finalStart);

        sMain.post(new Runnable() {
            @Override
            public void run() {
                dispatch(context, type, isLive, urls, titles, rotations, finalStart, phoneName);
            }
        });
        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("msg", RemoteProtocol.MEDIA_IMAGE.equals(type) ? "已在电视上打开图片" : "已在电视上开始播放");
        return new Response(200, JSON, resp.toString());
    }

    private static Response handleInstallApk(final Context context, String body) throws Exception {
        JSONObject req = new JSONObject(TextUtils.isEmpty(body) ? "{}" : body);
        if (!checkToken(context, req)) {
            return error(403, "配对已失效，请重新扫码配对");
        }
        String url = req.optString("url", "").trim();
        if (url.isEmpty() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            return error(400, "无效的 APK 下载地址");
        }
        String filename = req.optString("filename", "package.apk").trim();
        long size = req.optLong("size", -1L);
        String phoneId = req.optString("phoneId", "");
        String phoneName = req.optString("phoneName", "手机");
        if (!TextUtils.isEmpty(phoneName)) {
            recordPairedPhone(context, phoneId, phoneName);
        }
        Log.i(TAG, "install-apk from " + phoneName + ": file=" + filename + " size=" + size);
        String taskId = TvApkInstaller.getInstance(context)
                .startRemoteDownloadAndInstall(url, filename, size, phoneName);
        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("taskId", taskId);
        resp.put("msg", "已发送安装包到电视，正在接收…");
        return new Response(200, JSON, resp.toString());
    }

    private static Response handleInstallStatus(final Context context, String body) throws Exception {
        JSONObject req = new JSONObject(TextUtils.isEmpty(body) ? "{}" : body);
        if (!checkToken(context, req)) {
            return error(403, "配对已失效，请重新扫码配对");
        }
        String taskId = req.optString("taskId", "").trim();
        JSONObject status = TvApkInstaller.getInstance(context).buildStatusJson(taskId);
        return new Response(200, JSON, status.toString());
    }

    private static void dispatch(Context context, String type, boolean isLive, ArrayList<String> urls,
                                 ArrayList<String> titles, ArrayList<Integer> rotations,
                                 int start, String phoneName) {
        if (RemoteProtocol.MEDIA_IMAGE.equals(type)) {
            AuraTvPlayerActivity.finishActiveInstance();
            AuraTvLivePlayerActivity.finishActiveInstance();
            Intent intent = new Intent(context, TvImageViewerActivity.class);
            intent.putStringArrayListExtra(TvImageViewerActivity.EXTRA_URLS, urls);
            intent.putStringArrayListExtra(TvImageViewerActivity.EXTRA_TITLES, titles);
            intent.putIntegerArrayListExtra(TvImageViewerActivity.EXTRA_ROTATIONS, rotations);
            intent.putExtra(TvImageViewerActivity.EXTRA_START_INDEX, start);
            intent.putExtra(TvImageViewerActivity.EXTRA_SOURCE_NAME, phoneName);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            context.startActivity(intent);
            return;
        }
        TvImageViewerActivity.finishActiveInstance();
        AuraTvPlayerActivity.finishActiveInstance();
        AuraTvLivePlayerActivity.finishActiveInstance();
        List<PlaylistItemMeta> playlist = new ArrayList<>();
        for (int i = 0; i < urls.size(); i++) {
            String title = titles.get(i);
            playlist.add(new PlaylistItemMeta(urls.get(i), TextUtils.isEmpty(title) ? urls.get(i) : title,
                    "", phoneName, isLive));
        }
        AuraTvPlayerActivity.launchWithPlaylist(context, playlist, start, isLive);
    }

    private static String normalizeType(JSONObject item) {
        String t = item.optString("mediaType", "");
        if (RemoteProtocol.MEDIA_IMAGE.equals(t) || RemoteProtocol.MEDIA_AUDIO.equals(t)
                || RemoteProtocol.MEDIA_VIDEO.equals(t)) {
            return t;
        }
        return RemoteProtocol.guessMediaType(item.optString("url", ""));
    }

    private static boolean checkToken(Context context, JSONObject req) {
        String token = req.optString("token", "");
        return !token.isEmpty() && token.equals(RemoteProtocol.getPairToken(context));
    }

    private static Response error(int status, String msg) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("msg", msg);
            return new Response(status, JSON, o.toString());
        } catch (Exception e) {
            return new Response(status, JSON, "{\"ok\":false}");
        }
    }

    private static String buildPairPageHtml(Context context) {
        String name = RemoteProtocol.getDeviceName(context)
                .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        return "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>Aura 远程控制配对</title>"
                + "<style>html{background:#000;color-scheme:dark}body{min-height:100vh;margin:0;"
                + "background:radial-gradient(90% 45% at 50% -6%,rgba(10,132,255,.18) 0%,rgba(0,0,0,0) 70%),#000;"
                + "color:#fff;font-family:-apple-system,BlinkMacSystemFont,'SF Pro Display','Inter','PingFang SC',sans-serif;"
                + "padding:48px 20px;text-align:center;box-sizing:border-box}"
                + "h1{font-size:21px;font-weight:700;letter-spacing:-.02em;margin:0 0 12px}"
                + "p{color:rgba(235,235,245,.66);font-size:14px;line-height:1.7;margin:10px 0}"
                + ".card{background:rgba(28,28,30,.76);border:1px solid rgba(255,255,255,.14);border-radius:22px;"
                + "padding:26px 22px;max-width:420px;margin:24px auto;backdrop-filter:blur(24px);-webkit-backdrop-filter:blur(24px);"
                + "box-shadow:inset 0 1px 0 rgba(255,255,255,.08),0 16px 40px rgba(0,0,0,.45)}"
                + "b{color:#5ac8fa}</style></head><body><div class=\"card\"><h1>" + name + "</h1>"
                + "<p>这是 Aura 影视库的<b>远程控制配对码</b>。</p>"
                + "<p>请在手机上打开「影视库」App → <b>个人中心</b> → <b>远程控制</b>，点击右上角扫码按钮扫描电视上的二维码完成配对。</p>"
                + "<p style=\"margin-top:20px\"><a href=\"/\" style=\"display:inline-block;background:#0a84ff;color:#fff;text-decoration:none;padding:11px 20px;border-radius:99px;font-weight:600;font-size:14px\">打开电视端远程管理（配置源 / 安装 APK）</a></p>"
                + "</div></body></html>";
    }
}
