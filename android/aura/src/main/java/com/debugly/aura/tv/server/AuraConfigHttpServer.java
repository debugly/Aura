package com.debugly.aura.tv.server;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import com.debugly.aura.BuildConfig;
import com.debugly.aura.remote.RemoteCastReceiver;
import com.debugly.aura.remote.TvApkInstaller;
import com.debugly.aura.tv.model.TVBoxModels.Site;
import com.debugly.aura.tv.model.TVBoxModels.SubscriptionEntry;
import com.debugly.aura.tv.model.TVBoxModels.TVBoxConfig;
import com.debugly.aura.tv.source.TVBoxSourceManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Embedded LAN HTTP Server for Aura TV remote configuration via QR code scan.
 * Allows mobile phones / computers on the same LAN to:
 *  - Push remote JSON / M3U subscription URLs (Append or Overwrite)
 *  - Upload local .json / .m3u files from the phone directly to the TV
 *  - View, remove, or clear active aggregated sources on the TV
 *  - View, load, or delete history sources
 *  - Push a direct video / live stream URL to play immediately on the TV
 */
public class AuraConfigHttpServer {

    private static final String TAG = "AuraConfigHttpServer";
    private static final int DEFAULT_PORT = 8989;

    public interface ServerEventListener {
        void onRemoteLoadSource(String urlOrPath, boolean append);
        void onRemoteActiveSourcesChanged();
        void onRemotePlayDirectUrl(String url, String title, boolean isLive);
    }

    private static volatile AuraConfigHttpServer sInstance;

    private final Context mAppContext;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mClientPool = Executors.newCachedThreadPool();

    private ServerSocket mServerSocket;
    private volatile boolean mRunning = false;
    private int mBoundPort = DEFAULT_PORT;
    private ServerEventListener mListener;

    public static AuraConfigHttpServer getInstance(Context context) {
        if (sInstance == null) {
            synchronized (AuraConfigHttpServer.class) {
                if (sInstance == null) {
                    sInstance = new AuraConfigHttpServer(context.getApplicationContext());
                }
            }
        }
        return sInstance;
    }

    private AuraConfigHttpServer(Context appContext) {
        mAppContext = appContext;
    }

    public void setListener(ServerEventListener listener) {
        mListener = listener;
    }

    public synchronized void startIfNeeded() {
        if (mRunning && mServerSocket != null && !mServerSocket.isClosed()) {
            return;
        }
        mRunning = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                for (int port = DEFAULT_PORT; port < DEFAULT_PORT + 15; port++) {
                    try {
                        ServerSocket ss = new ServerSocket();
                        ss.setReuseAddress(true);
                        ss.bind(new InetSocketAddress(port));
                        mServerSocket = ss;
                        mBoundPort = port;
                        Log.i(TAG, "AuraConfigHttpServer listening on port " + port);
                        break;
                    } catch (Exception ignored) {
                    }
                }
                if (mServerSocket == null) {
                    mRunning = false;
                    return;
                }
                while (mRunning && mServerSocket != null && !mServerSocket.isClosed()) {
                    try {
                        final Socket client = mServerSocket.accept();
                        mClientPool.execute(new Runnable() {
                            @Override
                            public void run() {
                                handleClient(client);
                            }
                        });
                    } catch (Exception e) {
                        if (mRunning) {
                            Log.w(TAG, "accept error: " + e.getMessage());
                        }
                    }
                }
            }
        }, "Aura-ConfigHttpServer").start();
    }

    public synchronized void stop() {
        mRunning = false;
        if (mServerSocket != null) {
            try {
                mServerSocket.close();
            } catch (Exception ignored) {
            }
            mServerSocket = null;
        }
    }

    public int getPort() {
        return mBoundPort;
    }

    public String getServerUrl() {
        String ip = getLocalIpv4Address();
        return "http://" + ip + ":" + mBoundPort;
    }

    public static String getLocalIpv4Address() {
        try {
            List<NetworkInterface> interfaces = Collections.list(NetworkInterface.getNetworkInterfaces());
            String fallback = null;
            for (NetworkInterface intf : interfaces) {
                if (!intf.isUp() || intf.isLoopback()) continue;
                String name = intf.getName() != null ? intf.getName().toLowerCase(Locale.US) : "";
                if (name.startsWith("dummy") || name.startsWith("tun") || name.startsWith("p2p")) continue;
                for (InetAddress addr : Collections.list(intf.getInetAddresses())) {
                    if (!addr.isLoopbackAddress() && addr instanceof Inet4Address) {
                        String ip = addr.getHostAddress();
                        if (name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("en")) {
                            return ip;
                        }
                        if (fallback == null) {
                            fallback = ip;
                        }
                    }
                }
            }
            if (fallback != null) {
                return fallback;
            }
        } catch (Exception ignored) {
        }
        return "127.0.0.1";
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(10000);
            InputStream rawIn = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();

            // Read HTTP headers
            ByteArrayOutputStream headerBos = new ByteArrayOutputStream();
            int prev3 = -1, prev2 = -1, prev1 = -1, curr;
            while ((curr = rawIn.read()) != -1) {
                headerBos.write(curr);
                if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && curr == '\n') {
                    break;
                }
                prev3 = prev2;
                prev2 = prev1;
                prev1 = curr;
                if (headerBos.size() > 32768) {
                    break;
                }
            }

            String headerStr = new String(headerBos.toByteArray(), StandardCharsets.UTF_8);
            if (headerStr.isEmpty()) {
                socket.close();
                return;
            }

            String[] lines = headerStr.split("\\r?\\n");
            String[] reqParts = lines[0].split(" ");
            String method = reqParts.length > 0 ? reqParts[0].toUpperCase(Locale.US) : "GET";
            String rawPath = reqParts.length > 1 ? reqParts[1] : "/";
            String path = rawPath;
            String queryStr = "";
            int qIdx = rawPath.indexOf('?');
            if (qIdx >= 0) {
                path = rawPath.substring(0, qIdx);
                queryStr = rawPath.substring(qIdx + 1);
            }

            long contentLength = 0L;
            String xFilename = "";
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i];
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String k = line.substring(0, colon).trim().toLowerCase(Locale.US);
                    String v = line.substring(colon + 1).trim();
                    if ("content-length".equals(k)) {
                        try {
                            contentLength = Long.parseLong(v);
                        } catch (Exception ignored) {
                        }
                    } else if ("x-filename".equals(k)) {
                        xFilename = decodeUrlParam(v);
                    }
                }
            }

            // Stream large binary APK uploads directly to disk without buffering in RAM.
            if ("POST".equals(method) && "/api/upload-apk".equals(path)) {
                socket.setSoTimeout(120000);
                String filename = extractQueryParam(queryStr, "filename");
                if (TextUtils.isEmpty(filename)) {
                    filename = xFilename;
                }
                handleApiUploadApk(out, rawIn, contentLength, filename);
                return;
            }

            String bodyStr = "";
            if (contentLength > 0L && contentLength <= 8L * 1024L * 1024L) {
                int len = (int) contentLength;
                byte[] bodyBytes = new byte[len];
                int readTotal = 0;
                while (readTotal < len) {
                    int n = rawIn.read(bodyBytes, readTotal, len - readTotal);
                    if (n <= 0) break;
                    readTotal += n;
                }
                bodyStr = new String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8);
            }

            RemoteCastReceiver.Response remoteResp = "OPTIONS".equals(method)
                    ? null : RemoteCastReceiver.handle(mAppContext, method, path, bodyStr);
            if (remoteResp != null) {
                sendResponse(out, remoteResp.status, remoteResp.contentType, remoteResp.body);
            } else if ("OPTIONS".equals(method)) {
                sendResponse(out, 200, "text/plain; charset=utf-8", "OK");
            } else if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                sendResponse(out, 200, "text/html; charset=utf-8", buildWebPageHtml());
            } else if ("GET".equals(method) && "/api/state".equals(path)) {
                sendResponse(out, 200, "application/json; charset=utf-8", buildStateJson());
            } else if ("GET".equals(method) && "/api/apk-status".equals(path)) {
                String taskId = extractQueryParam(queryStr, "taskId");
                JSONObject status = TvApkInstaller.getInstance(mAppContext).buildStatusJson(taskId);
                sendResponse(out, 200, "application/json; charset=utf-8", status.toString());
            } else if ("POST".equals(method) && "/api/load".equals(path)) {
                handleApiLoad(out, bodyStr);
            } else if ("POST".equals(method) && "/api/upload".equals(path)) {
                handleApiUpload(out, bodyStr);
            } else if ("POST".equals(method) && "/api/remove-active".equals(path)) {
                handleApiRemoveActive(out, bodyStr);
            } else if ("POST".equals(method) && "/api/clear-active".equals(path)) {
                handleApiClearActive(out);
            } else if ("POST".equals(method) && "/api/delete-history".equals(path)) {
                handleApiDeleteHistory(out, bodyStr);
            } else if ("POST".equals(method) && "/api/play".equals(path)) {
                handleApiPlay(out, bodyStr);
            } else {
                sendResponse(out, 404, "application/json; charset=utf-8", "{\"ok\":false,\"msg\":\"Not Found\"}");
            }
        } catch (Exception ignored) {
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    private String buildStateJson() throws Exception {
        TVBoxSourceManager mgr = TVBoxSourceManager.getInstance(mAppContext);
        List<String> activeUrls = mgr.getActiveSubscriptionUrls();
        List<SubscriptionEntry> saved = mgr.getSavedSubscriptions();
        Site currentSite = mgr.getCurrentSite();
        TVBoxConfig cfg = mgr.getCurrentConfig();

        JSONObject root = new JSONObject();
        root.put("ok", true);
        root.put("serverUrl", getServerUrl());
        root.put("currentSite", currentSite != null ? currentSite.name : "");
        root.put("siteCount", cfg != null && cfg.sites != null ? cfg.sites.size() : 0);
        root.put("liveCount", cfg != null && cfg.lives != null ? cfg.lives.size() : 0);
        root.put("appVersionName", BuildConfig.VERSION_NAME);
        root.put("appVersionCode", BuildConfig.VERSION_CODE);
        root.put("packageName", mAppContext.getPackageName());

        JSONArray activeArr = new JSONArray();
        for (String u : activeUrls) {
            activeArr.put(u);
        }
        root.put("activeUrls", activeArr);

        JSONArray savedArr = new JSONArray();
        for (SubscriptionEntry e : saved) {
            JSONObject o = new JSONObject();
            o.put("name", e.name);
            o.put("url", e.url);
            savedArr.put(o);
        }
        root.put("savedSubscriptions", savedArr);
        return root.toString();
    }

    private void handleApiLoad(OutputStream out, String bodyStr) throws Exception {
        JSONObject req = new JSONObject(bodyStr);
        final String url = req.optString("url", "").trim();
        final boolean append = req.optBoolean("append", true);
        if (url.isEmpty()) {
            sendResponse(out, 400, "application/json; charset=utf-8", "{\"ok\":false,\"msg\":\"地址不能为空\"}");
            return;
        }
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mListener != null) {
                    mListener.onRemoteLoadSource(url, append);
                }
            }
        });
        sendResponse(out, 200, "application/json; charset=utf-8", "{\"ok\":true,\"msg\":\"已推送到电视并开始加载\"}");
    }

    private void handleApiUpload(OutputStream out, String bodyStr) throws Exception {
        JSONObject req = new JSONObject(bodyStr);
        String filename = req.optString("filename", "source.json").trim();
        String content = req.optString("content", "");
        final boolean append = req.optBoolean("append", true);
        if (content.trim().isEmpty()) {
            sendResponse(out, 400, "application/json; charset=utf-8", "{\"ok\":false,\"msg\":\"文件内容为空\"}");
            return;
        }
        filename = filename.replaceAll("[^a-zA-Z0-9._\\-\u4e00-\u9fa5]", "_");
        if (filename.isEmpty()) {
            filename = "uploaded_source.json";
        }
        File dir = new File(mAppContext.getFilesDir(), "uploaded_sources");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        final File target = new File(dir, filename);
        try (FileOutputStream fos = new FileOutputStream(target)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }

        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mListener != null) {
                    mListener.onRemoteLoadSource(target.getAbsolutePath(), append);
                }
            }
        });
        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("path", target.getAbsolutePath());
        resp.put("msg", "文件已上传至电视并开始加载：" + filename);
        sendResponse(out, 200, "application/json; charset=utf-8", resp.toString());
    }

    private void handleApiRemoveActive(OutputStream out, String bodyStr) throws Exception {
        JSONObject req = new JSONObject(bodyStr);
        final String url = req.optString("url", "").trim();
        if (!url.isEmpty()) {
            TVBoxSourceManager.getInstance(mAppContext).removeActiveSubscriptionUrl(url);
            mMainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (mListener != null) {
                        mListener.onRemoteActiveSourcesChanged();
                    }
                }
            });
        }
        sendResponse(out, 200, "application/json; charset=utf-8", "{\"ok\":true,\"msg\":\"已移除该启用源\"}");
    }

    private void handleApiClearActive(OutputStream out) throws Exception {
        TVBoxSourceManager.getInstance(mAppContext).clearActiveSubscriptions();
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mListener != null) {
                    mListener.onRemoteActiveSourcesChanged();
                }
            }
        });
        sendResponse(out, 200, "application/json; charset=utf-8", "{\"ok\":true,\"msg\":\"已清空全部启用源\"}");
    }

    private void handleApiDeleteHistory(OutputStream out, String bodyStr) throws Exception {
        JSONObject req = new JSONObject(bodyStr);
        String url = req.optString("url", "").trim();
        if (!url.isEmpty()) {
            TVBoxSourceManager.getInstance(mAppContext).removeSubscriptionWithUrl(url);
            mMainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (mListener != null) {
                        mListener.onRemoteActiveSourcesChanged();
                    }
                }
            });
        }
        sendResponse(out, 200, "application/json; charset=utf-8", "{\"ok\":true,\"msg\":\"已从历史记录删除\"}");
    }

    private void handleApiPlay(OutputStream out, String bodyStr) throws Exception {
        JSONObject req = new JSONObject(bodyStr);
        final String url = req.optString("url", "").trim();
        final String title = req.optString("title", "").trim();
        final boolean isLive = req.optBoolean("isLive", false);
        if (url.isEmpty()) {
            sendResponse(out, 400, "application/json; charset=utf-8", "{\"ok\":false,\"msg\":\"播放地址不能为空\"}");
            return;
        }
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mListener != null) {
                    mListener.onRemotePlayDirectUrl(url, !TextUtils.isEmpty(title) ? title : url, isLive);
                }
            }
        });
        sendResponse(out, 200, "application/json; charset=utf-8", "{\"ok\":true,\"msg\":\"已在电视上启动播放\"}");
    }

    private void handleApiUploadApk(OutputStream out, InputStream rawIn, long contentLength, String filename)
            throws Exception {
        if (contentLength <= 0L) {
            sendResponse(out, 400, "application/json; charset=utf-8",
                    "{\"ok\":false,\"msg\":\"请选择有效的 APK 文件\"}");
            return;
        }
        if (contentLength > TvApkInstaller.MAX_APK_SIZE_BYTES) {
            sendResponse(out, 413, "application/json; charset=utf-8",
                    "{\"ok\":false,\"msg\":\"APK 文件过大（最大支持 512MB）\"}");
            return;
        }
        TvApkInstaller.InstallSnapshot snap = TvApkInstaller.getInstance(mAppContext)
                .receiveUploadedApkStream(rawIn, contentLength, filename, "浏览器远程上传");
        boolean ok = !TvApkInstaller.STATE_FAILED.equals(snap.state)
                && !TvApkInstaller.STATE_CANCELLED.equals(snap.state);
        JSONObject resp = snap.toJson();
        resp.put("ok", ok);
        resp.put("msg", snap.message);
        sendResponse(out, ok ? 200 : 400, "application/json; charset=utf-8", resp.toString());
    }

    private static String extractQueryParam(String queryStr, String key) {
        if (TextUtils.isEmpty(queryStr) || TextUtils.isEmpty(key)) return "";
        String[] pairs = queryStr.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            if (key.equals(k)) {
                return eq >= 0 ? decodeUrlParam(pair.substring(eq + 1)) : "";
            }
        }
        return "";
    }

    private static String decodeUrlParam(String value) {
        if (TextUtils.isEmpty(value)) return "";
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }

    private void sendResponse(OutputStream out, int statusCode, String contentType, String body) throws Exception {
        byte[] bytes = body != null ? body.getBytes(StandardCharsets.UTF_8) : new byte[0];
        String statusText;
        switch (statusCode) {
            case 200: statusText = "OK"; break;
            case 400: statusText = "Bad Request"; break;
            case 403: statusText = "Forbidden"; break;
            case 413: statusText = "Payload Too Large"; break;
            case 500: statusText = "Internal Server Error"; break;
            default: statusText = "Not Found"; break;
        }
        String headers = "HTTP/1.1 " + statusCode + " " + statusText + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
                + "Access-Control-Allow-Headers: Content-Type, X-Filename\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }

    private String buildWebPageHtml() {
        return "<!DOCTYPE html>\n"
                + "<html lang=\"zh-CN\">\n"
                + "<head>\n"
                + "<meta charset=\"utf-8\">\n"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no\">\n"
                + "<title>Aura 影视库 · 电视端远程配置</title>\n"
                + "<style>\n"
                + ":root{--bg:#000000;--card:rgba(28,28,30,0.72);--fill:rgba(120,120,128,0.18);--fill-strong:rgba(120,120,128,0.32);--input:rgba(118,118,128,0.24);--border:rgba(255,255,255,0.12);--divider:rgba(255,255,255,0.09);--accent:#0a84ff;--cyan:#5ac8fa;--danger:#ff453a;--success:#30d158;--orange:#ff9f0a;--text:#ffffff;--sub:rgba(235,235,245,0.62);--muted:rgba(235,235,245,0.40);}\n"
                + "*{box-sizing:border-box;margin:0;padding:0;-webkit-tap-highlight-color:transparent;}\n"
                + "html{background:var(--bg);color-scheme:dark;}\n"
                + "body{min-height:100vh;background:radial-gradient(90% 42% at 50% -6%,rgba(10,132,255,0.18) 0%,rgba(90,200,250,0.06) 36%,rgba(0,0,0,0) 70%),var(--bg);color:var(--text);font-family:-apple-system,BlinkMacSystemFont,'SF Pro Display','Inter','PingFang SC',sans-serif;padding:22px 16px 52px;max-width:680px;margin:0 auto;letter-spacing:-0.01em;}\n"
                + ".header{display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:18px;padding:4px 2px;}\n"
                + ".brand{display:flex;align-items:center;gap:11px;min-width:0;}\n"
                + ".dot{width:8px;height:22px;border-radius:99px;background:linear-gradient(180deg,var(--cyan),var(--accent));box-shadow:0 0 14px rgba(10,132,255,0.5);flex-shrink:0;}\n"
                + "h1{font-size:19px;font-weight:700;letter-spacing:-0.02em;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}\n"
                + ".status-pill{font-size:12px;font-weight:500;color:var(--cyan);background:rgba(90,200,250,0.14);border:1px solid rgba(90,200,250,0.28);padding:5px 12px;border-radius:99px;backdrop-filter:blur(18px);-webkit-backdrop-filter:blur(18px);white-space:nowrap;}\n"
                + ".card{background:var(--card);border:1px solid var(--border);border-radius:20px;padding:16px;margin-bottom:14px;backdrop-filter:blur(24px) saturate(140%);-webkit-backdrop-filter:blur(24px) saturate(140%);box-shadow:inset 0 1px 0 rgba(255,255,255,0.08),0 12px 32px rgba(0,0,0,0.35);}\n"
                + ".card-title{font-size:14.5px;font-weight:600;margin-bottom:11px;display:flex;justify-content:space-between;align-items:center;gap:8px;letter-spacing:-0.01em;}\n"
                + "input[type=text],textarea{width:100%;background:var(--input);border:1px solid var(--border);color:var(--text);padding:11px 14px;border-radius:12px;font-size:14px;outline:none;transition:border-color .18s ease,background .18s ease;}\n"
                + "input[type=text]::placeholder,textarea::placeholder{color:var(--muted);}\n"
                + "input[type=text]:focus,textarea:focus{border-color:rgba(255,255,255,0.65);background:rgba(118,118,128,0.32);}\n"
                + ".row{display:flex;gap:8px;margin-top:11px;flex-wrap:wrap;align-items:center;}\n"
                + "button,.btn{background:var(--fill);color:var(--text);border:1px solid var(--border);padding:8px 15px;border-radius:99px;font-size:13px;font-weight:600;cursor:pointer;transition:transform .14s cubic-bezier(.23,1,.32,1),background .14s ease,opacity .14s ease;}\n"
                + "button:active,.btn:active{transform:scale(0.96);}\n"
                + "button:disabled{opacity:0.5;cursor:default;}\n"
                + "button.primary{background:var(--accent);border-color:rgba(255,255,255,0.22);color:#fff;box-shadow:0 4px 14px rgba(10,132,255,0.28);}\n"
                + "button.danger{background:rgba(255,69,58,0.16);border-color:rgba(255,69,58,0.34);color:var(--danger);}\n"
                + ".seg{display:inline-flex;background:var(--input);border:1px solid var(--border);border-radius:99px;padding:3px;gap:2px;}\n"
                + ".seg button{border:none;border-radius:99px;background:transparent;padding:6px 13px;color:var(--sub);font-size:12.5px;box-shadow:none;}\n"
                + ".seg button.active{background:#f5f5f7;color:#1d1d1f;}\n"
                + ".item{display:flex;align-items:center;justify-content:space-between;gap:10px;padding:11px 12px;background:var(--fill);border:1px solid var(--divider);border-radius:14px;margin-top:8px;}\n"
                + ".item-info{min-width:0;flex:1;}\n"
                + ".item-name{font-size:13.5px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}\n"
                + ".item-url{font-size:11.5px;color:var(--sub);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;margin-top:2px;}\n"
                + ".toast{position:fixed;bottom:22px;left:50%;transform:translateX(-50%);background:rgba(28,28,31,0.92);border:1px solid rgba(255,255,255,0.16);backdrop-filter:blur(22px);-webkit-backdrop-filter:blur(22px);color:#fff;padding:10px 20px;border-radius:99px;font-size:13px;font-weight:600;box-shadow:0 12px 32px rgba(0,0,0,0.55);display:none;z-index:99;}\n"
                + "</style>\n"
                + "</head>\n"
                + "<body>\n"
                + "<div class=\"header\">\n"
                + "  <div class=\"brand\"><div class=\"dot\"></div><h1>Aura 影视库 · 远程配置</h1></div>\n"
                + "  <div class=\"status-pill\" id=\"tvStatus\">已连接电视</div>\n"
                + "</div>\n"
                + "<div class=\"card\">\n"
                + "  <div class=\"card-title\"><span>1. 推送影视库 JSON / M3U 订阅源</span></div>\n"
                + "  <input type=\"text\" id=\"sourceUrl\" placeholder=\"粘贴 https://.../tvbox.json 或 .m3u 链接\">\n"
                + "  <div class=\"row\" style=\"justify-content:space-between\">\n"
                + "    <div class=\"seg\">\n"
                + "      <button id=\"modeAppend\" class=\"active\" onclick=\"setMode(true)\">追加（汇集多源）</button>\n"
                + "      <button id=\"modeOver\" onclick=\"setMode(false)\">覆盖（替换现有）</button>\n"
                + "    </div>\n"
                + "    <button class=\"primary\" onclick=\"pushSource()\">推送并加载</button>\n"
                + "  </div>\n"
                + "  <div class=\"row\" style=\"margin-top:12px;padding-top:11px;border-top:1px solid var(--divider)\">\n"
                + "    <input type=\"file\" id=\"localFile\" accept=\".json,.m3u,.m3u8,.txt\" style=\"font-size:12.5px;color:var(--sub);flex:1\">\n"
                + "    <button onclick=\"uploadFile()\">上传本地文件到电视</button>\n"
                + "  </div>\n"
                + "</div>\n"
                + "<div class=\"card\">\n"
                + "  <div class=\"card-title\"><span>2. 推送视频直链到电视立即播放</span></div>\n"
                + "  <input type=\"text\" id=\"directUrl\" placeholder=\"粘贴 .m3u8 / .mp4 / rtsp / http://.../rtp/... 直播或点播地址\">\n"
                + "  <div class=\"row\" style=\"justify-content:space-between\">\n"
                + "    <label style=\"font-size:13px;color:var(--sub);display:flex;align-items:center;gap:6px\">\n"
                + "      <input type=\"checkbox\" id=\"directIsLive\"> 作为直播流播放（低延迟无预缓冲）\n"
                + "    </label>\n"
                + "    <button class=\"primary\" onclick=\"pushPlay()\">▶ 电视立即播放</button>\n"
                + "  </div>\n"
                + "</div>\n"
                + "<div class=\"card\">\n"
                + "  <div class=\"card-title\"><span>3. 远程安装 / 更新 APK（支持更新 Aura 自身）</span><span id=\"auraVer\" style=\"font-size:11.5px;color:var(--cyan)\"></span></div>\n"
                + "  <div class=\"row\" style=\"margin-top:0\">\n"
                + "    <input type=\"file\" id=\"apkFile\" accept=\".apk,application/vnd.android.package-archive\" style=\"font-size:12.5px;color:var(--sub);flex:1\">\n"
                + "    <button class=\"primary\" id=\"apkUploadBtn\" onclick=\"uploadApk()\">📦 上传并安装</button>\n"
                + "  </div>\n"
                + "  <div id=\"apkProgressWrap\" style=\"display:none;margin-top:11px\">\n"
                + "    <div style=\"height:6px;background:var(--input);border-radius:99px;overflow:hidden;border:1px solid var(--divider)\">\n"
                + "      <div id=\"apkProgressBar\" style=\"height:100%;width:0%;background:var(--accent);transition:width .15s\"></div>\n"
                + "    </div>\n"
                + "    <div id=\"apkStatusText\" style=\"font-size:12px;color:var(--sub);margin-top:6px;line-height:1.5\"></div>\n"
                + "  </div>\n"
                + "</div>\n"
                + "<div class=\"card\">\n"
                + "  <div class=\"card-title\"><span id=\"activeTitle\">当前已启用源 (0)</span><button class=\"danger\" onclick=\"clearActive()\">全部清空</button></div>\n"
                + "  <div id=\"activeList\"></div>\n"
                + "</div>\n"
                + "<div class=\"card\">\n"
                + "  <div class=\"card-title\"><span id=\"histTitle\">历史订阅记录 (0)</span></div>\n"
                + "  <div id=\"histList\"></div>\n"
                + "</div>\n"
                + "<div class=\"toast\" id=\"toast\"></div>\n"
                + "<script>\n"
                + "let appendMode = true;\n"
                + "function setMode(a){appendMode=a;document.getElementById('modeAppend').className=a?'active':'';document.getElementById('modeOver').className=!a?'active':'';}\n"
                + "function showToast(m){const t=document.getElementById('toast');t.textContent=m;t.style.display='block';setTimeout(()=>t.style.display='none',2400);}\n"
                + "async function api(path,body){const r=await fetch(path,body?{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)}:undefined);return await r.json();}\n"
                + "async function refresh(){try{const s=await api('/api/state');document.getElementById('tvStatus').textContent=(s.currentSite?('当前站点: '+s.currentSite):'就绪')+' · '+s.siteCount+'站点 / '+s.liveCount+'直播';\n"
                + "if(s.appVersionName){document.getElementById('auraVer').textContent='当前 Aura v'+s.appVersionName;}\n"
                + "const act=s.activeUrls||[];document.getElementById('activeTitle').textContent='当前已启用源 ('+act.length+')';\n"
                + "const al=document.getElementById('activeList');al.innerHTML=act.length?'':'<div style=\"color:var(--muted);font-size:13px;padding:8px 0\">暂未启用任何影视源</div>';\n"
                + "act.forEach(u=>{const d=document.createElement('div');d.className='item';d.innerHTML='<div class=\"item-info\"><div class=\"item-name\">'+u.split('/').pop()+'</div><div class=\"item-url\">'+u+'</div></div><button class=\"danger\" onclick=\"removeActive(\\''+u.replace(/'/g,'\\\\\\'')+'\\')\">移除</button>';al.appendChild(d);});\n"
                + "const hist=s.savedSubscriptions||[];document.getElementById('histTitle').textContent='历史订阅记录 ('+hist.length+')';\n"
                + "const hl=document.getElementById('histList');hl.innerHTML=hist.length?'':'<div style=\"color:var(--muted);font-size:13px;padding:8px 0\">暂无历史记录</div>';\n"
                + "hist.forEach(h=>{const d=document.createElement('div');d.className='item';d.innerHTML='<div class=\"item-info\"><div class=\"item-name\">'+(h.name||h.url)+'</div><div class=\"item-url\">'+h.url+'</div></div><div style=\"display:flex;gap:6px\"><button onclick=\"loadHist(\\''+h.url.replace(/'/g,'\\\\\\'')+'\\')\">加载</button><button class=\"danger\" onclick=\"delHist(\\''+h.url.replace(/'/g,'\\\\\\'')+'\\')\">✕</button></div>';hl.appendChild(d);});\n"
                + "}catch(e){}}\n"
                + "async function pushSource(){const u=document.getElementById('sourceUrl').value.trim();if(!u){showToast('请输入源地址');return;}const r=await api('/api/load',{url:u,append:appendMode});showToast(r.msg||'已发送');document.getElementById('sourceUrl').value='';setTimeout(refresh,1200);}\n"
                + "async function uploadFile(){const f=document.getElementById('localFile').files[0];if(!f){showToast('请先选择本地 .json 或 .m3u 文件');return;}const txt=await f.text();const r=await api('/api/upload',{filename:f.name,content:txt,append:appendMode});showToast(r.msg||'已上传');setTimeout(refresh,1000);}\n"
                + "async function removeActive(u){const r=await api('/api/remove-active',{url:u});showToast(r.msg);setTimeout(refresh,600);}\n"
                + "async function clearActive(){const r=await api('/api/clear-active',{});showToast(r.msg);setTimeout(refresh,600);}\n"
                + "async function loadHist(u){const r=await api('/api/load',{url:u,append:appendMode});showToast(r.msg);setTimeout(refresh,1000);}\n"
                + "async function delHist(u){const r=await api('/api/delete-history',{url:u});showToast(r.msg);setTimeout(refresh,400);}\n"
                + "async function pushPlay(){const u=document.getElementById('directUrl').value.trim();if(!u){showToast('请输入播放地址');return;}const live=document.getElementById('directIsLive').checked;const r=await api('/api/play',{url:u,title:u,isLive:live});showToast(r.msg);}\n"
                + "function fmtSize(b){if(!b||b<0)return '';if(b<1048576)return (b/1024).toFixed(1)+' KB';return (b/1048576).toFixed(1)+' MB';}\n"
                + "function uploadApk(){const inp=document.getElementById('apkFile');const f=inp.files[0];if(!f){showToast('请先选择 .apk 安装包文件');return;}\n"
                + "if(!f.name.toLowerCase().endsWith('.apk')){showToast('仅支持 .apk 安装包文件');return;}\n"
                + "const btn=document.getElementById('apkUploadBtn'),wrap=document.getElementById('apkProgressWrap'),bar=document.getElementById('apkProgressBar'),st=document.getElementById('apkStatusText');\n"
                + "btn.disabled=true;btn.textContent='上传中…';wrap.style.display='block';bar.style.width='0%';bar.style.background='var(--accent)';st.style.color='var(--sub)';st.textContent='正在上传 '+f.name+' ('+fmtSize(f.size)+')…';\n"
                + "const xhr=new XMLHttpRequest();xhr.open('POST','/api/upload-apk?filename='+encodeURIComponent(f.name),true);\n"
                + "xhr.setRequestHeader('Content-Type','application/vnd.android.package-archive');\n"
                + "xhr.upload.onprogress=e=>{if(e.lengthComputable){const p=Math.round(e.loaded*100/e.total);bar.style.width=p+'%';st.textContent='正在上传 '+p+'% ('+fmtSize(e.loaded)+' / '+fmtSize(e.total)+')…';}};\n"
                + "xhr.onload=()=>{btn.disabled=false;btn.textContent='📦 上传并安装';let r=null;try{r=JSON.parse(xhr.responseText);}catch(e){}\n"
                + "if(r&&r.ok){bar.style.width='100%';bar.style.background=r.state==='need_permission'?'#ff9f0a':'var(--success)';st.style.color=r.state==='need_permission'?'#ff9f0a':'var(--success)';\n"
                + "let info=(r.appName||f.name)+(r.versionName?(' v'+r.versionName):'');if(r.isSelfUpdate)info='[更新 Aura 自身] '+info;\n"
                + "st.textContent=info+' · '+(r.msg||'请在电视上确认安装')+(r.warning?('（注意：'+r.warning+'）'):'');showToast(r.msg||'已发送到电视');inp.value='';\n"
                + "}else{bar.style.background='var(--danger)';st.style.color='var(--danger)';st.textContent=(r&&r.msg)||('上传失败 (HTTP '+xhr.status+')');showToast(st.textContent);}};\n"
                + "xhr.onerror=()=>{btn.disabled=false;btn.textContent='📦 上传并安装';bar.style.background='var(--danger)';st.style.color='var(--danger)';st.textContent='上传失败，请检查与电视的局域网连接';showToast(st.textContent);};\n"
                + "xhr.send(f);}\n"
                + "refresh();setInterval(refresh,3500);\n"
                + "</script>\n"
                + "</body>\n"
                + "</html>";
    }
}
