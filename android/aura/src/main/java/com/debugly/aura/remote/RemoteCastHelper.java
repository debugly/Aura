package com.debugly.aura.remote;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.debugly.aura.mobile.MobileUiKit;
import com.debugly.aura.remote.PairedDeviceStore.PairedDevice;
import com.debugly.aura.ui.AuraFonts;
import com.debugly.aura.ui.AuraPalette;

import java.io.File;
import java.util.List;

/**
 * Shared player-side helpers for casting the currently playing local or network
 * source to paired TV / macOS Aura receivers.
 */
public final class RemoteCastHelper {

    public interface DeviceCallback {
        void onDeviceChosen(PairedDevice device);
    }

    private RemoteCastHelper() {
    }

    /** Compact translucent top-bar cast chip matching player overlay chips ("画中画"). */
    public static LinearLayout makeOverlayCastButton(Context ctx, View.OnClickListener onClick) {
        LinearLayout btn = new LinearLayout(ctx);
        btn.setOrientation(LinearLayout.HORIZONTAL);
        btn.setGravity(Gravity.CENTER_VERTICAL);
        btn.setClickable(true);
        btn.setContentDescription("投屏到已连接设备");
        btn.setPadding(MobileUiKit.dp(ctx, 10), MobileUiKit.dp(ctx, 6),
                MobileUiKit.dp(ctx, 11), MobileUiKit.dp(ctx, 6));
        btn.setBackground(MobileUiKit.overlayGlassDrawable(ctx, 16f));

        MobileUiKit.PlayerIconView icon = new MobileUiKit.PlayerIconView(
                ctx, MobileUiKit.PlayerIconView.ICON_CAST, 14f);
        icon.setIconColor(MobileUiKit.COLOR_LIVE_CYAN);
        icon.setClickable(false);
        icon.setFocusable(false);
        icon.setBackground(null);
        btn.addView(icon, new LinearLayout.LayoutParams(
                MobileUiKit.dp(ctx, 15), MobileUiKit.dp(ctx, 15)));

        TextView label = new TextView(ctx);
        label.setText("投屏");
        label.setTextColor(Color.WHITE);
        AuraFonts.apply(label, 12f, 600, false, 0f);
        label.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = MobileUiKit.dp(ctx, 4);
        btn.addView(label, lp);

        btn.setOnClickListener(onClick);
        return btn;
    }

    /**
     * Converts any playback source into a URL reachable by the remote receiver:
     * - Local file path or {@code file://} (including offline HLS {@code .m3u8}) -> LAN HTTP share URL
     * - {@code content://} URI -> LAN HTTP share URL
     * - Online network URL ({@code http/https/rtsp/rtmp/...}) -> returned directly
     */
    public static String toCastableUrl(Context context, String rawUrl, String title) {
        if (TextUtils.isEmpty(rawUrl)) return null;
        String trimmed = rawUrl.trim();
        if (trimmed.startsWith("/") || trimmed.startsWith("file://")) {
            String path = trimmed.startsWith("file://") ? Uri.parse(trimmed).getPath() : trimmed;
            if (TextUtils.isEmpty(path)) return null;
            File f = new File(path);
            if (!f.exists() || !f.isFile()) return null;
            return RemoteMediaShareServer.getInstance(context).registerLocalFile(f);
        }
        if (trimmed.startsWith("content://")) {
            return RemoteMediaShareServer.getInstance(context)
                    .registerContentUri(Uri.parse(trimmed), title, null);
        }
        return trimmed;
    }

    public static boolean isLocalSource(String url) {
        if (TextUtils.isEmpty(url)) return false;
        String trimmed = url.trim();
        return trimmed.startsWith("/") || trimmed.startsWith("file://") || trimmed.startsWith("content://");
    }

    /**
     * Resolves the target receiver:
     * - 0 paired devices -> bottom sheet prompting to scan QR code
     * - 1 paired device  -> immediately invokes {@code callback}
     * - 2+ paired devices -> bottom sheet to pick a device (plus quick scan-new option)
     */
    public static void resolveTargetDevice(final Activity activity, final int scanRequestCode,
                                           final DeviceCallback callback) {
        if (activity == null || activity.isFinishing()) return;
        final List<PairedDevice> devices = PairedDeviceStore.getInstance(activity).getDevices();
        if (devices.isEmpty()) {
            showNoDeviceSheet(activity, scanRequestCode);
            return;
        }
        if (devices.size() == 1) {
            if (callback != null) callback.onDeviceChosen(devices.get(0));
            return;
        }
        showDevicePickerSheet(activity, devices, scanRequestCode, callback);
    }

    public static void handleScanResultAndPair(final Activity activity, String qrText,
                                               final DeviceCallback onPaired) {
        if (activity == null || activity.isFinishing()) return;
        RemoteProtocol.PairInfo info = RemoteProtocol.parsePairUrl(qrText);
        if (info == null) {
            Toast.makeText(activity, "未识别到有效的 Aura 远程控制配对二维码", Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(activity, "正在配对「" + info.name + "」…", Toast.LENGTH_SHORT).show();
        RemoteCastClient.pair(activity, info, new RemoteCastClient.PairCallback() {
            @Override
            public void onResult(PairedDevice device, String errorMessage) {
                if (activity.isFinishing()) return;
                if (device != null) {
                    Toast.makeText(activity, "已配对「" + device.name + "」", Toast.LENGTH_SHORT).show();
                    if (onPaired != null) onPaired.onDeviceChosen(device);
                } else {
                    Toast.makeText(activity,
                            !TextUtils.isEmpty(errorMessage) ? errorMessage : "配对失败",
                            Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    private static void showNoDeviceSheet(final Activity activity, final int scanRequestCode) {
        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(activity, 18);
        sheet.setPadding(pad, MobileUiKit.dp(activity, 18), pad, MobileUiKit.dp(activity, 24));

        TextView titleTv = new TextView(activity);
        titleTv.setText("尚未配对远程设备");
        titleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(titleTv, 17f, 700, true, -0.01f);
        sheet.addView(titleTv);

        TextView descTv = new TextView(activity);
        descTv.setText("请先扫描电视或 Mac 个人中心「远程控制」里的二维码，配对成功后将自动把当前内容推送播放。");
        descTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        AuraFonts.apply(descTv, 13.5f, 400, false, 0f);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = MobileUiKit.dp(activity, 8);
        sheet.addView(descTv, dLp);

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = MobileUiKit.dp(activity, 18);

        final Dialog[] dlgRef = new Dialog[1];

        TextView cancelBtn = MobileUiKit.makePillButton(activity, "取消", false);
        cancelBtn.setGravity(Gravity.CENTER);
        cancelBtn.setPadding(0, MobileUiKit.dp(activity, 11), 0, MobileUiKit.dp(activity, 11));
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
            }
        });
        btnRow.addView(cancelBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView scanBtn = MobileUiKit.makePillButton(activity, "扫码配对", true);
        scanBtn.setGravity(Gravity.CENTER);
        scanBtn.setPadding(0, MobileUiKit.dp(activity, 11), 0, MobileUiKit.dp(activity, 11));
        scanBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                activity.startActivityForResult(new Intent(activity, QrScanActivity.class), scanRequestCode);
            }
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sLp.leftMargin = MobileUiKit.dp(activity, 10);
        btnRow.addView(scanBtn, sLp);

        sheet.addView(btnRow, brLp);
        dlgRef[0] = MobileUiKit.createBottomSheetDialog(activity, sheet, 0.48f);
        dlgRef[0].show();
    }

    private static void showDevicePickerSheet(final Activity activity, List<PairedDevice> devices,
                                              final int scanRequestCode, final DeviceCallback callback) {
        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(activity, 16);
        sheet.setPadding(pad, MobileUiKit.dp(activity, 16), pad, MobileUiKit.dp(activity, 22));

        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(activity);
        title.setText("投屏到已配对设备");
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(title, 17f, 700, true, -0.01f);
        headerRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Dialog dialog = MobileUiKit.createBottomSheetDialog(activity, sheet, 0.72f);

        TextView scanMoreBtn = MobileUiKit.makeIconChip(activity, "+ 扫码添加",
                MobileUiKit.COLOR_ACCENT_BRIGHT, AuraPalette.BLUE_SOFT, 0x555AC8FA);
        scanMoreBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
                activity.startActivityForResult(new Intent(activity, QrScanActivity.class), scanRequestCode);
            }
        });
        headerRow.addView(scanMoreBtn);
        sheet.addView(headerRow);

        TextView sub = new TextView(activity);
        sub.setText("选择目标设备，推送当前播放源（自动适配本地离线与在线网络源）");
        sub.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        AuraFonts.apply(sub, 12f, 400, false, 0f);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = MobileUiKit.dp(activity, 4);
        sheet.addView(sub, subLp);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout listCol = new LinearLayout(activity);
        listCol.setOrientation(LinearLayout.VERTICAL);

        for (int i = 0; i < devices.size(); i++) {
            final PairedDevice dev = devices.get(i);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClickable(true);
            row.setPadding(MobileUiKit.dp(activity, 13), MobileUiKit.dp(activity, 12),
                    MobileUiKit.dp(activity, 13), MobileUiKit.dp(activity, 12));
            row.setBackground(MobileUiKit.rippleSmooth(
                    AuraPalette.FILL,
                    MobileUiKit.dp(activity, 13),
                    i == 0 ? AuraPalette.LIVE_CYAN_STROKE : AuraPalette.HAIRLINE,
                    MobileUiKit.dp(activity, 1)
            ));

            boolean isMac = RemoteProtocol.PLATFORM_MACOS.equals(dev.platform);
            row.addView(MobileUiKit.makeTag(activity, isMac ? "Mac" : "TV",
                    isMac ? MobileUiKit.COLOR_ACCENT_BRIGHT : MobileUiKit.COLOR_LIVE_CYAN));

            LinearLayout col = new LinearLayout(activity);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cLp.leftMargin = MobileUiKit.dp(activity, 10);

            TextView nTv = new TextView(activity);
            nTv.setText(dev.name);
            nTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
            AuraFonts.apply(nTv, 14.5f, 600, false, 0f);
            col.addView(nTv);

            TextView aTv = new TextView(activity);
            aTv.setText(dev.addressLabel() + " · " + dev.platformLabel());
            aTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
            AuraFonts.apply(aTv, 11.5f, 400, false, 0f);
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            aLp.topMargin = MobileUiKit.dp(activity, 2);
            col.addView(aTv, aLp);
            row.addView(col, cLp);

            TextView arrow = new TextView(activity);
            arrow.setText("推送 ›");
            arrow.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
            AuraFonts.apply(arrow, 13f, 600, false, 0f);
            row.addView(arrow);

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    if (callback != null) callback.onDeviceChosen(dev);
                }
            });

            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = MobileUiKit.dp(activity, i == 0 ? 4 : 9);
            listCol.addView(row, rLp);
        }

        scroll.addView(listCol);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scLp.topMargin = MobileUiKit.dp(activity, 10);
        sheet.addView(scroll, scLp);

        dialog.show();
    }
}
