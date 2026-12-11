package com.debugly.aura.remote;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Persists paired remote playback receivers (Android TV / macOS) on the phone.
 */
public final class PairedDeviceStore {

    private static final String PREFS = "aura_remote_paired_devices_v1";
    private static final String KEY_LIST = "devices_json";

    public static final class PairedDevice {
        public String deviceId = "";
        public String name = "";
        public String host = "";
        public int port = 8989;
        public String token = "";
        public String platform = RemoteProtocol.PLATFORM_ANDROID_TV;
        public long pairedAtMs = 0L;
        public long lastUsedAtMs = 0L;

        public String baseUrl() {
            return "http://" + host + ":" + port;
        }

        public String addressLabel() {
            return host + ":" + port;
        }

        public String platformLabel() {
            if (RemoteProtocol.PLATFORM_MACOS.equals(platform)) {
                return "macOS";
            }
            return "Android TV";
        }

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("deviceId", deviceId != null ? deviceId : "");
            o.put("name", name != null ? name : "");
            o.put("host", host != null ? host : "");
            o.put("port", port);
            o.put("token", token != null ? token : "");
            o.put("platform", platform != null ? platform : RemoteProtocol.PLATFORM_ANDROID_TV);
            o.put("pairedAtMs", pairedAtMs);
            o.put("lastUsedAtMs", lastUsedAtMs);
            return o;
        }

        public static PairedDevice fromJson(JSONObject o) {
            if (o == null) return null;
            String host = o.optString("host", "").trim();
            String token = o.optString("token", "").trim();
            if (host.isEmpty() || token.isEmpty()) return null;
            PairedDevice d = new PairedDevice();
            d.deviceId = o.optString("deviceId", host + ":" + o.optInt("port", 8989));
            d.name = o.optString("name", host);
            d.host = host;
            d.port = o.optInt("port", 8989);
            d.token = token;
            d.platform = o.optString("platform", RemoteProtocol.PLATFORM_ANDROID_TV);
            d.pairedAtMs = o.optLong("pairedAtMs", 0L);
            d.lastUsedAtMs = o.optLong("lastUsedAtMs", 0L);
            return d;
        }
    }

    private static volatile PairedDeviceStore sInstance;
    private final SharedPreferences mPrefs;
    private final List<PairedDevice> mDevices = new ArrayList<>();

    public static PairedDeviceStore getInstance(Context context) {
        if (sInstance == null) {
            synchronized (PairedDeviceStore.class) {
                if (sInstance == null) {
                    sInstance = new PairedDeviceStore(context.getApplicationContext());
                }
            }
        }
        return sInstance;
    }

    private PairedDeviceStore(Context appContext) {
        mPrefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        loadLocked();
    }

    public synchronized List<PairedDevice> getDevices() {
        List<PairedDevice> copy = new ArrayList<>(mDevices.size());
        for (PairedDevice d : mDevices) {
            PairedDevice c = new PairedDevice();
            c.deviceId = d.deviceId;
            c.name = d.name;
            c.host = d.host;
            c.port = d.port;
            c.token = d.token;
            c.platform = d.platform;
            c.pairedAtMs = d.pairedAtMs;
            c.lastUsedAtMs = d.lastUsedAtMs;
            copy.add(c);
        }
        return copy;
    }

    public synchronized int count() {
        return mDevices.size();
    }

    public synchronized PairedDevice upsert(PairedDevice incoming) {
        if (incoming == null || TextUtils.isEmpty(incoming.host) || TextUtils.isEmpty(incoming.token)) {
            return null;
        }
        long now = System.currentTimeMillis();
        PairedDevice existing = null;
        for (PairedDevice d : mDevices) {
            if ((!TextUtils.isEmpty(incoming.deviceId) && incoming.deviceId.equals(d.deviceId))
                    || (incoming.host.equals(d.host) && incoming.port == d.port)) {
                existing = d;
                break;
            }
        }
        if (existing != null) {
            if (!TextUtils.isEmpty(incoming.deviceId)) existing.deviceId = incoming.deviceId;
            if (!TextUtils.isEmpty(incoming.name)) existing.name = incoming.name;
            existing.host = incoming.host;
            existing.port = incoming.port;
            existing.token = incoming.token;
            if (!TextUtils.isEmpty(incoming.platform)) existing.platform = incoming.platform;
            existing.lastUsedAtMs = now;
            if (existing.pairedAtMs <= 0L) existing.pairedAtMs = now;
        } else {
            incoming.pairedAtMs = now;
            incoming.lastUsedAtMs = now;
            mDevices.add(incoming);
            existing = incoming;
        }
        sortLocked();
        saveLocked();
        return existing;
    }

    public synchronized void touchUsed(String deviceId) {
        if (TextUtils.isEmpty(deviceId)) return;
        for (PairedDevice d : mDevices) {
            if (deviceId.equals(d.deviceId)) {
                d.lastUsedAtMs = System.currentTimeMillis();
                sortLocked();
                saveLocked();
                return;
            }
        }
    }

    public synchronized boolean remove(String deviceId) {
        if (TextUtils.isEmpty(deviceId)) return false;
        for (int i = 0; i < mDevices.size(); i++) {
            if (deviceId.equals(mDevices.get(i).deviceId)) {
                mDevices.remove(i);
                saveLocked();
                return true;
            }
        }
        return false;
    }

    private void sortLocked() {
        Collections.sort(mDevices, new Comparator<PairedDevice>() {
            @Override
            public int compare(PairedDevice a, PairedDevice b) {
                long ta = Math.max(a.lastUsedAtMs, a.pairedAtMs);
                long tb = Math.max(b.lastUsedAtMs, b.pairedAtMs);
                return Long.compare(tb, ta);
            }
        });
    }

    private void loadLocked() {
        mDevices.clear();
        String raw = mPrefs.getString(KEY_LIST, "");
        if (TextUtils.isEmpty(raw)) return;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                PairedDevice d = PairedDevice.fromJson(arr.optJSONObject(i));
                if (d != null) mDevices.add(d);
            }
            sortLocked();
        } catch (Exception ignored) {
        }
    }

    private void saveLocked() {
        try {
            JSONArray arr = new JSONArray();
            for (PairedDevice d : mDevices) {
                arr.put(d.toJson());
            }
            mPrefs.edit().putString(KEY_LIST, arr.toString()).apply();
        } catch (Exception ignored) {
        }
    }
}
