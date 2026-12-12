package com.debugly.aura.remote;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.UUID;

/**
 * Shared constants & helpers for the Aura LAN remote-control protocol.
 *
 * <p>Receivers (Android TV / macOS) expose the existing LAN HTTP server and show a pairing QR code
 * that encodes their address. The phone scans it, verifies it with {@code POST /api/remote/pair}
 * and stores the device. Later the phone shares its own media through a small HTTP server and
 * asks the receiver to play it with {@code POST /api/remote/cast}.</p>
 *
 * <pre>
 * QR:   http://IP:PORT/remote/pair?v=1&amp;id=DEVICE_ID&amp;token=TOKEN&amp;name=NAME&amp;platform=android-tv
 * GET   /api/remote/info  -&gt; {ok, app:"aura", v, id, name, platform}
 * POST  /api/remote/pair  {token, phoneId, phoneName} -&gt; {ok, id, name, platform}
 * POST  /api/remote/cast  {token, phoneId, phoneName, startIndex,
 *                          items:[{url, title, mediaType:"video|audio|image", rotation}]}
 * </pre>
 */
public final class RemoteProtocol {

    public static final int VERSION = 1;
    public static final String APP_ID = "aura";

    public static final String PATH_PAIR_PAGE = "/remote/pair";
    public static final String PATH_INFO = "/api/remote/info";
    public static final String PATH_PAIR = "/api/remote/pair";
    public static final String PATH_CAST = "/api/remote/cast";
    public static final String PATH_INSTALL_APK = "/api/remote/install-apk";
    public static final String PATH_INSTALL_STATUS = "/api/remote/install-status";

    public static final String PLATFORM_ANDROID_TV = "android-tv";
    public static final String PLATFORM_MACOS = "macos";
    public static final String PLATFORM_ANDROID_PHONE = "android-phone";

    public static final String MEDIA_VIDEO = "video";
    public static final String MEDIA_AUDIO = "audio";
    public static final String MEDIA_IMAGE = "image";

    private static final String PREFS = "aura_remote_identity_v1";
    private static final String KEY_DEVICE_ID = "device_id";
    private static final String KEY_TOKEN = "pair_token";

    private RemoteProtocol() {
    }

    /** Stable random id of this install (used both as receiver id and as phone id). */
    public static synchronized String getDeviceId(Context context) {
        SharedPreferences sp = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String id = sp.getString(KEY_DEVICE_ID, null);
        if (TextUtils.isEmpty(id)) {
            id = UUID.randomUUID().toString().replace("-", "");
            sp.edit().putString(KEY_DEVICE_ID, id).apply();
        }
        return id;
    }

    /** Secret embedded in the pairing QR code; required by every remote cast request. */
    public static synchronized String getPairToken(Context context) {
        SharedPreferences sp = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String token = sp.getString(KEY_TOKEN, null);
        if (TextUtils.isEmpty(token)) {
            token = randomHex(16);
            sp.edit().putString(KEY_TOKEN, token).apply();
        }
        return token;
    }

    /** Invalidates every phone paired with this receiver. */
    public static synchronized String resetPairToken(Context context) {
        String token = randomHex(16);
        context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_TOKEN, token).apply();
        return token;
    }

    public static String getDeviceName(Context context) {
        String name = null;
        try {
            if (Build.VERSION.SDK_INT >= 25) {
                name = Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVICE_NAME);
            }
            if (TextUtils.isEmpty(name)) {
                name = Settings.Secure.getString(context.getContentResolver(), "bluetooth_name");
            }
        } catch (Exception ignored) {
        }
        if (TextUtils.isEmpty(name)) {
            String manufacturer = Build.MANUFACTURER != null ? Build.MANUFACTURER : "";
            String model = Build.MODEL != null ? Build.MODEL : "Android";
            name = model.toLowerCase(Locale.US).startsWith(manufacturer.toLowerCase(Locale.US))
                    ? model : (manufacturer + " " + model).trim();
        }
        return name;
    }

    public static String buildPairUrl(String host, int port, String deviceId, String token,
                                      String name, String platform) {
        return new Uri.Builder()
                .scheme("http")
                .encodedAuthority(host + ":" + port)
                .path(PATH_PAIR_PAGE)
                .appendQueryParameter("v", String.valueOf(VERSION))
                .appendQueryParameter("id", deviceId)
                .appendQueryParameter("token", token)
                .appendQueryParameter("name", name)
                .appendQueryParameter("platform", platform)
                .build()
                .toString();
    }

    /** Parsed content of a pairing QR code. */
    public static final class PairInfo {
        public String host;
        public int port;
        public String deviceId;
        public String token;
        public String name;
        public String platform;

        public String baseUrl() {
            return "http://" + host + ":" + port;
        }
    }

    /** Returns {@code null} when the scanned text is not an Aura pairing code. */
    public static PairInfo parsePairUrl(String text) {
        if (TextUtils.isEmpty(text)) return null;
        try {
            Uri uri = Uri.parse(text.trim());
            if (!"http".equalsIgnoreCase(uri.getScheme())) return null;
            if (!PATH_PAIR_PAGE.equals(uri.getPath())) return null;
            String host = uri.getHost();
            String token = uri.getQueryParameter("token");
            if (TextUtils.isEmpty(host) || TextUtils.isEmpty(token)) return null;
            PairInfo info = new PairInfo();
            info.host = host;
            info.port = uri.getPort() > 0 ? uri.getPort() : 80;
            info.token = token;
            info.deviceId = valueOr(uri.getQueryParameter("id"), host + ":" + info.port);
            info.name = valueOr(uri.getQueryParameter("name"), host);
            info.platform = valueOr(uri.getQueryParameter("platform"), PLATFORM_ANDROID_TV);
            return info;
        } catch (Exception e) {
            return null;
        }
    }

    public static String guessMediaType(String nameOrUrl) {
        if (TextUtils.isEmpty(nameOrUrl)) return MEDIA_VIDEO;
        String lower = nameOrUrl.toLowerCase(Locale.US);
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        String[] images = {".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif"};
        for (String ext : images) {
            if (lower.endsWith(ext)) return MEDIA_IMAGE;
        }
        String[] audios = {".mp3", ".m4a", ".aac", ".flac", ".wav", ".ogg", ".opus", ".ape", ".wma", ".amr"};
        for (String ext : audios) {
            if (lower.endsWith(ext)) return MEDIA_AUDIO;
        }
        return MEDIA_VIDEO;
    }

    private static String valueOr(String v, String fallback) {
        return TextUtils.isEmpty(v) ? fallback : v;
    }

    private static String randomHex(int bytes) {
        byte[] buf = new byte[bytes];
        new SecureRandom().nextBytes(buf);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte b : buf) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }
}
