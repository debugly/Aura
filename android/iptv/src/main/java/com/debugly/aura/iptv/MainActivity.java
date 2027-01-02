package com.debugly.aura.iptv;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Lightweight standalone launcher APK ("IPTV") for Android TV launchers
 * (such as Orchard TV and Xiaomi PatchWall) that deduplicate multiple
 * launcher activities sharing the same packageName.
 */
public class MainActivity extends Activity {

    private static final String[][] TARGETS = new String[][]{
            {"com.debugly.aura", "com.debugly.aura.tv.ui.IptvLauncherActivity"},
            {"com.debugly.aura.debug", "com.debugly.aura.tv.ui.IptvLauncherActivity"},
            {"com.debugly.aura", "com.debugly.aura.tv.ui.SourceHubTvActivity"},
            {"com.debugly.aura.debug", "com.debugly.aura.tv.ui.SourceHubTvActivity"},
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!launchAuraIptv()) {
            Toast.makeText(this, "未找到 Aura 影视库，请先安装主应用", Toast.LENGTH_SHORT).show();
        }
        overridePendingTransition(0, 0);
        finish();
    }

    private boolean launchAuraIptv() {
        PackageManager pm = getPackageManager();
        for (String[] target : TARGETS) {
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.setComponent(new ComponentName(target[0], target[1]));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (pm.resolveActivity(intent, 0) != null) {
                try {
                    startActivity(intent);
                    return true;
                } catch (Exception ignored) {
                }
            }
        }
        return false;
    }
}
