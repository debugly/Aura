package com.debugly.aura.tv.ui;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Environment;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.debugly.aura.tv.model.TVBoxModels.SubscriptionEntry;
import com.debugly.aura.tv.server.AuraConfigHttpServer;
import com.debugly.aura.tv.server.QrCodeGenerator;
import com.debugly.aura.tv.source.TVBoxSourceManager;
import com.debugly.aura.ui.AuraFonts;
import com.debugly.aura.ui.AuraPalette;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Redesigned TV Source Configuration Modal (1:1 feature parity with macOS MRSourceHubConfigSheetViewController).
 * - Clean dark card layout without oversized app logo
 * - Input field with clipboard paste and local JSON/M3U browser
 * - Append (default, aggregate multiple sources) vs Overwrite toggle
 * - Active aggregated sources list with Copy, Remove single source, and Clear All
 * - Saved history list with Active status badge, Fill, Load/Reload, and Delete
 */
public class SourceConfigDialog extends Dialog {

    public interface Listener {
        void onLoadSource(String urlOrPath, boolean append);
        void onActiveSourcesChanged();
    }

    private final Listener mListener;
    private EditText mUrlEdit;
    private TextView mAppendModeBtn;
    private TextView mOverwriteModeBtn;
    private boolean mShouldAppend = true; // 默认追加（汇集多源）

    private TextView mActiveCountBadge;
    private TextView mClearActiveBtn;
    private LinearLayout mActiveListContainer;

    private TextView mHistoryCountLabel;
    private LinearLayout mHistoryListContainer;

    private TextView mFooterHintLabel;

    public SourceConfigDialog(Context context, Listener listener) {
        super(context, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        mListener = listener;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        Context ctx = getContext();
        FrameWrapper rootOverlay = new FrameWrapper(ctx);
        rootOverlay.setBackgroundColor(0x8A000000);
        rootOverlay.setGravity(Gravity.CENTER);
        int outerPadH = TvUiKit.dp(ctx, 44);
        int outerPadV = TvUiKit.dp(ctx, 26);
        rootOverlay.setPadding(outerPadH, outerPadV, outerPadH, outerPadV);

        LinearLayout panel = new LinearLayout(ctx);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(TvUiKit.glassPanel(ctx, panel, 24f, false, true));
        int pad = TvUiKit.dp(ctx, 22);
        panel.setPadding(pad, TvUiKit.dp(ctx, 20), pad, TvUiKit.dp(ctx, 16));

        // 1. Header Row (No big logo — focused configuration title & close button)
        LinearLayout headerRow = new LinearLayout(ctx);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView titleTv = new TextView(ctx);
        titleTv.setText("配置影视库 JSON / M3U 源");
        titleTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(titleTv, 20f, 600, true, -0.01f);
        titleCol.addView(titleTv);

        TextView subTv = new TextView(ctx);
        subTv.setText("支持 TVBox 多仓 (urls)、单仓 (sites)、直播 (lives)、苹果 CMS JSON 接口及 M3U 直播列表");
        subTv.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        subTv.setTypeface(AuraFonts.regular(ctx));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = TvUiKit.dp(ctx, 3);
        titleCol.addView(subTv, subLp);

        headerRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = TvUiKit.makeActionButton(ctx, "✕ 关闭", false);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        headerRow.addView(closeBtn);
        panel.addView(headerRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. Add / Import Card
        LinearLayout importCard = new LinearLayout(ctx);
        importCard.setOrientation(LinearLayout.VERTICAL);
        importCard.setBackground(TvUiKit.smoothRect(
                AuraPalette.FILL,
                TvUiKit.dp(ctx, 14),
                AuraPalette.HAIRLINE,
                TvUiKit.dp(ctx, 1)
        ));
        int cardPad = TvUiKit.dp(ctx, 14);
        importCard.setPadding(cardPad, TvUiKit.dp(ctx, 12), cardPad, TvUiKit.dp(ctx, 12));

        TextView cardTitle = new TextView(ctx);
        cardTitle.setText("添加远程订阅或本地文件");
        cardTitle.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        cardTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cardTitle.setTypeface(AuraFonts.semiBold(ctx));
        importCard.addView(cardTitle);

        // Input row: EditText + Paste + Local File
        LinearLayout inputRow = new LinearLayout(ctx);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams inputRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inputRowLp.topMargin = TvUiKit.dp(ctx, 8);

        mUrlEdit = new EditText(ctx);
        mUrlEdit.setSingleLine(true);
        mUrlEdit.setHint("输入或粘贴 https://example.com/tvbox.json 或 .m3u 链接");
        mUrlEdit.setHintTextColor(TvUiKit.COLOR_TEXT_MUTED);
        mUrlEdit.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        mUrlEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mUrlEdit.setImeOptions(EditorInfo.IME_ACTION_DONE);
        int editPadH = TvUiKit.dp(ctx, 12);
        int editPadV = TvUiKit.dp(ctx, 8);
        mUrlEdit.setPadding(editPadH, editPadV, editPadH, editPadV);
        TvUiKit.bindTvFocusStyle(
                mUrlEdit,
                AuraPalette.FILL_INPUT,
                0x521C1C22,
                AuraPalette.HAIRLINE,
                AuraPalette.FOCUS,
                10f,
                1.0f
        );
        mUrlEdit.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    submitInputUrl();
                    return true;
                }
                return false;
            }
        });
        inputRow.addView(mUrlEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pasteBtn = TvUiKit.makeActionButton(ctx, "粘贴", false);
        LinearLayout.LayoutParams btnGap = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnGap.leftMargin = TvUiKit.dp(ctx, 8);
        pasteBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pasteFromClipboard();
            }
        });
        inputRow.addView(pasteBtn, btnGap);

        TextView localBtn = TvUiKit.makeActionButton(ctx, "本地文件…", false);
        LinearLayout.LayoutParams localLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        localLp.leftMargin = TvUiKit.dp(ctx, 8);
        localBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLocalFilePickerDialog();
            }
        });
        inputRow.addView(localBtn, localLp);
        importCard.addView(inputRow, inputRowLp);

        // Mode & Submit Row: 导入方式 [追加（汇集多源） | 覆盖（替换现有）]  ---- [加载并应用]
        LinearLayout modeRow = new LinearLayout(ctx);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setGravity(Gravity.CENTER_VERTICAL);
        modeRow.setClipChildren(false);
        modeRow.setClipToPadding(false);
        LinearLayout.LayoutParams modeRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modeRowLp.topMargin = TvUiKit.dp(ctx, 10);

        TextView modeLbl = new TextView(ctx);
        modeLbl.setText("导入方式：");
        modeLbl.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        modeLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        modeLbl.setTypeface(AuraFonts.medium(ctx));
        modeRow.addView(modeLbl);

        int modePadH = TvUiKit.dp(ctx, 11);
        int modePadV = TvUiKit.dp(ctx, 6);
        mAppendModeBtn = TvUiKit.makeActionButton(ctx, "✓ 追加（汇集多源）", true);
        mAppendModeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mAppendModeBtn.setPadding(modePadH, modePadV, modePadH, modePadV);
        mAppendModeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setAppendMode(true);
            }
        });
        LinearLayout.LayoutParams appendLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        appendLp.leftMargin = TvUiKit.dp(ctx, 6);
        modeRow.addView(mAppendModeBtn, appendLp);

        mOverwriteModeBtn = TvUiKit.makeActionButton(ctx, "覆盖（替换现有）", false);
        mOverwriteModeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mOverwriteModeBtn.setPadding(modePadH, modePadV, modePadH, modePadV);
        mOverwriteModeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setAppendMode(false);
            }
        });
        LinearLayout.LayoutParams overLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        overLp.leftMargin = TvUiKit.dp(ctx, 8);
        modeRow.addView(mOverwriteModeBtn, overLp);

        View spacer = new View(ctx);
        modeRow.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView loadBtn = TvUiKit.makeActionButton(ctx, "加载并应用", true);
        loadBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        loadBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submitInputUrl();
            }
        });
        LinearLayout.LayoutParams loadLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        loadLp.leftMargin = TvUiKit.dp(ctx, 8);
        modeRow.addView(loadBtn, loadLp);
        importCard.addView(modeRow, modeRowLp);

        // Top section combining Import Card (Left) + QR Code Remote Config Card (Right)
        LinearLayout topCardsRow = new LinearLayout(ctx);
        topCardsRow.setOrientation(LinearLayout.HORIZONTAL);
        topCardsRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topCardsRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topCardsRowLp.topMargin = TvUiKit.dp(ctx, 12);

        LinearLayout.LayoutParams importCardLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        importCardLp.rightMargin = TvUiKit.dp(ctx, 12);
        topCardsRow.addView(importCard, importCardLp);

        // QR Code Remote Web Config Card
        AuraConfigHttpServer server = AuraConfigHttpServer.getInstance(ctx);
        server.startIfNeeded();
        String serverUrl = server.getServerUrl();

        LinearLayout qrCard = new LinearLayout(ctx);
        qrCard.setOrientation(LinearLayout.HORIZONTAL);
        qrCard.setGravity(Gravity.CENTER_VERTICAL);
        qrCard.setBackground(TvUiKit.smoothRect(
                AuraPalette.FILL,
                TvUiKit.dp(ctx, 14),
                AuraPalette.HAIRLINE_STRONG,
                TvUiKit.dp(ctx, 1)
        ));
        int qrPad = TvUiKit.dp(ctx, 12);
        qrCard.setPadding(qrPad, qrPad, qrPad, qrPad);

        ImageView qrImg = new ImageView(ctx);
        qrImg.setBackground(TvUiKit.smoothRect(Color.WHITE, TvUiKit.dp(ctx, 10), 0, 0));
        int qrImgPad = TvUiKit.dp(ctx, 4);
        qrImg.setPadding(qrImgPad, qrImgPad, qrImgPad, qrImgPad);
        Bitmap qrBmp = QrCodeGenerator.generate(serverUrl, TvUiKit.dp(ctx, 110));
        if (qrBmp != null) {
            qrImg.setImageBitmap(qrBmp);
        }
        qrCard.addView(qrImg, new LinearLayout.LayoutParams(TvUiKit.dp(ctx, 94), TvUiKit.dp(ctx, 94)));

        LinearLayout qrTextCol = new LinearLayout(ctx);
        qrTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams qrTextLp = new LinearLayout.LayoutParams(
                TvUiKit.dp(ctx, 175), ViewGroup.LayoutParams.WRAP_CONTENT);
        qrTextLp.leftMargin = TvUiKit.dp(ctx, 12);

        TextView qrTitle = new TextView(ctx);
        qrTitle.setText("手机扫码免输入配置");
        qrTitle.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        qrTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        qrTitle.setTypeface(AuraFonts.semiBold(ctx));
        qrTextCol.addView(qrTitle);

        TextView qrDesc = new TextView(ctx);
        qrDesc.setText("手机扫码或浏览器访问下方地址，可推送源、上传 JSON/M3U、推送播放或安装 APK：");
        qrDesc.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        qrDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        qrDesc.setTypeface(AuraFonts.regular(ctx));
        LinearLayout.LayoutParams qrDescLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qrDescLp.topMargin = TvUiKit.dp(ctx, 3);
        qrTextCol.addView(qrDesc, qrDescLp);

        TextView qrUrlTv = new TextView(ctx);
        qrUrlTv.setText(serverUrl);
        qrUrlTv.setTextColor(TvUiKit.COLOR_LIVE_CYAN);
        qrUrlTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        qrUrlTv.setTypeface(AuraFonts.semiBold(ctx));
        LinearLayout.LayoutParams qrUrlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qrUrlLp.topMargin = TvUiKit.dp(ctx, 5);
        qrTextCol.addView(qrUrlTv, qrUrlLp);

        qrCard.addView(qrTextCol, qrTextLp);
        topCardsRow.addView(qrCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        panel.addView(topCardsRow, topCardsRowLp);

        // 3. Two-Column Lists Area (Left: 当前已启用源, Right: 历史订阅源) — ideal for 16:9 1080p TV screen!
        LinearLayout listsRow = new LinearLayout(ctx);
        listsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams listsRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        listsRowLp.topMargin = TvUiKit.dp(ctx, 12);

        // Left Column: Active Sources
        LinearLayout activeCol = new LinearLayout(ctx);
        activeCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout activeHeader = new LinearLayout(ctx);
        activeHeader.setOrientation(LinearLayout.HORIZONTAL);
        activeHeader.setGravity(Gravity.CENTER_VERTICAL);
        activeHeader.setMinimumHeight(TvUiKit.dp(ctx, 32));

        TextView activeTitle = new TextView(ctx);
        activeTitle.setText("当前已启用源");
        activeTitle.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        activeTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        activeTitle.setTypeface(AuraFonts.semiBold(ctx));
        activeHeader.addView(activeTitle);

        mActiveCountBadge = new TextView(ctx);
        mActiveCountBadge.setTextColor(TvUiKit.COLOR_ACCENT_BRIGHT);
        mActiveCountBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mActiveCountBadge.setTypeface(AuraFonts.medium(ctx));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.leftMargin = TvUiKit.dp(ctx, 8);
        activeHeader.addView(mActiveCountBadge, badgeLp);

        activeHeader.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));

        mClearActiveBtn = TvUiKit.makeDangerActionButton(ctx, "全部清空");
        mClearActiveBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mClearActiveBtn.setPadding(TvUiKit.dp(ctx, 11), TvUiKit.dp(ctx, 4.5f),
                TvUiKit.dp(ctx, 11), TvUiKit.dp(ctx, 4.5f));
        mClearActiveBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TvSounds.playSelect(getContext());
                TVBoxSourceManager.getInstance(getContext()).clearActiveSubscriptions();
                reloadLists();
                showFooterToast("已清空所有启用源");
                if (mListener != null) {
                    mListener.onActiveSourcesChanged();
                }
            }
        });
        activeHeader.addView(mClearActiveBtn);
        activeCol.addView(activeHeader, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView activeScroll = new ScrollView(ctx);
        activeScroll.setFocusable(false);
        activeScroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        activeScroll.setBackground(TvUiKit.smoothRect(
                0x22787880,
                TvUiKit.dp(ctx, 14),
                AuraPalette.HAIRLINE,
                TvUiKit.dp(ctx, 1)
        ));
        mActiveListContainer = new LinearLayout(ctx);
        mActiveListContainer.setOrientation(LinearLayout.VERTICAL);
        int listPad = TvUiKit.dp(ctx, 8);
        mActiveListContainer.setPadding(listPad, listPad, listPad, listPad);
        activeScroll.addView(mActiveListContainer);
        LinearLayout.LayoutParams activeScrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        activeScrollLp.topMargin = TvUiKit.dp(ctx, 6);
        activeCol.addView(activeScroll, activeScrollLp);

        LinearLayout.LayoutParams leftColLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        leftColLp.rightMargin = TvUiKit.dp(ctx, 8);
        listsRow.addView(activeCol, leftColLp);

        // Right Column: History Subscriptions
        LinearLayout historyCol = new LinearLayout(ctx);
        historyCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout historyHeader = new LinearLayout(ctx);
        historyHeader.setOrientation(LinearLayout.HORIZONTAL);
        historyHeader.setGravity(Gravity.CENTER_VERTICAL);
        historyHeader.setMinimumHeight(TvUiKit.dp(ctx, 32));

        TextView historyTitle = new TextView(ctx);
        historyTitle.setText("历史订阅记录");
        historyTitle.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        historyTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        historyTitle.setTypeface(AuraFonts.semiBold(ctx));
        historyHeader.addView(historyTitle);

        mHistoryCountLabel = new TextView(ctx);
        mHistoryCountLabel.setTextColor(TvUiKit.COLOR_TEXT_MUTED);
        mHistoryCountLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mHistoryCountLabel.setTypeface(AuraFonts.medium(ctx));
        LinearLayout.LayoutParams hCountLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hCountLp.leftMargin = TvUiKit.dp(ctx, 8);
        historyHeader.addView(mHistoryCountLabel, hCountLp);
        historyCol.addView(historyHeader, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView historyScroll = new ScrollView(ctx);
        historyScroll.setFocusable(false);
        historyScroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        historyScroll.setBackground(TvUiKit.smoothRect(
                0x22787880,
                TvUiKit.dp(ctx, 14),
                AuraPalette.HAIRLINE,
                TvUiKit.dp(ctx, 1)
        ));
        mHistoryListContainer = new LinearLayout(ctx);
        mHistoryListContainer.setOrientation(LinearLayout.VERTICAL);
        mHistoryListContainer.setPadding(listPad, listPad, listPad, listPad);
        historyScroll.addView(mHistoryListContainer);
        LinearLayout.LayoutParams historyScrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        historyScrollLp.topMargin = TvUiKit.dp(ctx, 6);
        historyCol.addView(historyScroll, historyScrollLp);

        LinearLayout.LayoutParams rightColLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rightColLp.leftMargin = TvUiKit.dp(ctx, 8);
        listsRow.addView(historyCol, rightColLp);

        panel.addView(listsRow, listsRowLp);

        // 4. Footer Bar
        LinearLayout footerRow = new LinearLayout(ctx);
        footerRow.setOrientation(LinearLayout.HORIZONTAL);
        footerRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footerLp.topMargin = TvUiKit.dp(ctx, 10);

        mFooterHintLabel = new TextView(ctx);
        mFooterHintLabel.setText("提示：遥控器方向键选择，OK 键确认，返回键关闭窗口；默认「追加」可汇集多个源");
        mFooterHintLabel.setTextColor(TvUiKit.COLOR_TEXT_MUTED);
        mFooterHintLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mFooterHintLabel.setTypeface(AuraFonts.regular(ctx));
        footerRow.addView(mFooterHintLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView doneBtn = TvUiKit.makeActionButton(ctx, "完成", false);
        doneBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        footerRow.addView(doneBtn);
        panel.addView(footerRow, footerLp);

        rootOverlay.addView(panel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(rootOverlay);

        Window win = getWindow();
        if (win != null) {
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        }

        setAppendMode(true);
        reloadLists();
        mUrlEdit.requestFocus();
    }

    private void setAppendMode(boolean append) {
        mShouldAppend = append;
        mAppendModeBtn.setText(append ? "✓ 追加（汇集多源）" : "追加（汇集多源）");
        mOverwriteModeBtn.setText(!append ? "✓ 覆盖（替换现有）" : "覆盖（替换现有）");

        TvUiKit.bindTvWhitePlateFocus(
                mAppendModeBtn,
                append ? AuraPalette.BLUE : AuraPalette.FILL,
                append ? 0x33FFFFFF : AuraPalette.HAIRLINE,
                AuraPalette.LABEL,
                10f,
                1.04f,
                null
        );
        TvUiKit.bindTvWhitePlateFocus(
                mOverwriteModeBtn,
                !append ? AuraPalette.BLUE : AuraPalette.FILL,
                !append ? 0x33FFFFFF : AuraPalette.HAIRLINE,
                AuraPalette.LABEL,
                10f,
                1.04f,
                null
        );
    }

    private void pasteFromClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData clip = cm.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0) {
                    CharSequence text = clip.getItemAt(0).coerceToText(getContext());
                    if (text != null && !text.toString().trim().isEmpty()) {
                        String trimmed = text.toString().trim();
                        mUrlEdit.setText(trimmed);
                        mUrlEdit.setSelection(trimmed.length());
                        showFooterToast("已从剪贴板粘贴地址");
                        return;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        showFooterToast("剪贴板为空");
    }

    private void submitInputUrl() {
        String url = mUrlEdit.getText() != null ? mUrlEdit.getText().toString().trim() : "";
        if (url.isEmpty()) {
            showFooterToast("请先输入或粘贴 JSON / M3U 源地址");
            mUrlEdit.requestFocus();
            return;
        }
        dismiss();
        if (mListener != null) {
            mListener.onLoadSource(url, mShouldAppend);
        }
    }

    private void showFooterToast(String msg) {
        if (mFooterHintLabel != null) {
            mFooterHintLabel.setText(msg);
            mFooterHintLabel.setTextColor(TvUiKit.COLOR_ACCENT_BRIGHT);
        }
    }

    public void refreshFromRemote() {
        reloadLists();
        showFooterToast("已同步手机端远程配置更改");
    }

    private void reloadLists() {
        Context ctx = getContext();
        TVBoxSourceManager mgr = TVBoxSourceManager.getInstance(ctx);
        List<String> activeUrls = mgr.getActiveSubscriptionUrls();
        List<SubscriptionEntry> saved = mgr.getSavedSubscriptions();

        Map<String, String> savedNames = new HashMap<>();
        for (SubscriptionEntry e : saved) {
            if (!TextUtils.isEmpty(e.url) && !TextUtils.isEmpty(e.name)) {
                savedNames.put(e.url, e.name);
            }
        }

        // 1. Active Sources
        mActiveListContainer.removeAllViews();
        mActiveCountBadge.setText(activeUrls.size() + " 个源");
        mClearActiveBtn.setVisibility(activeUrls.isEmpty() ? View.GONE : View.VISIBLE);

        if (activeUrls.isEmpty()) {
            mActiveListContainer.addView(makeEmptyView(ctx, "暂未启用任何影视源"));
        } else {
            for (int i = 0; i < activeUrls.size(); i++) {
                final String url = activeUrls.get(i);
                boolean isLocal = url.startsWith("/") || url.startsWith("file://");
                String name = savedNames.containsKey(url) ? savedNames.get(url) : shortName(url);

                List<View> actions = new ArrayList<>();
                TextView copyBtn = makeRowActionBtn(ctx, "复制", TvUiKit.COLOR_TEXT_PRIMARY, AuraPalette.FILL, AuraPalette.HAIRLINE, AuraPalette.ON_FOCUS);
                copyBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        TvSounds.playSelect(getContext());
                        copyToClipboard(url);
                    }
                });
                actions.add(copyBtn);

                TextView removeBtn = makeRowActionBtn(ctx, "移除", TvUiKit.COLOR_DANGER, AuraPalette.RED_SOFT, AuraPalette.RED_STROKE, AuraPalette.DANGER_ON_FOCUS);
                removeBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        TvSounds.playSelect(getContext());
                        TVBoxSourceManager.getInstance(getContext()).removeActiveSubscriptionUrl(url);
                        reloadLists();
                        showFooterToast("已移除该启用源");
                        if (mListener != null) {
                            mListener.onActiveSourcesChanged();
                        }
                    }
                });
                actions.add(removeBtn);

                mActiveListContainer.addView(makeSourceRow(
                        ctx,
                        name,
                        url,
                        isLocal ? "本地" : "远程",
                        isLocal ? TvUiKit.COLOR_WARNING : TvUiKit.COLOR_ACCENT_BRIGHT,
                        actions
                ));
            }
        }

        // 2. Saved History
        mHistoryListContainer.removeAllViews();
        mHistoryCountLabel.setText(saved.size() + " 条");
        Set<String> activeSet = new HashSet<>(activeUrls);

        if (saved.isEmpty()) {
            mHistoryListContainer.addView(makeEmptyView(ctx, "暂无历史订阅记录"));
        } else {
            for (int i = 0; i < saved.size(); i++) {
                final SubscriptionEntry entry = saved.get(i);
                final String url = entry.url;
                String name = !TextUtils.isEmpty(entry.name) ? entry.name : shortName(url);
                boolean isActive = activeSet.contains(url);
                boolean isLocal = url.startsWith("/") || url.startsWith("file://");

                List<View> actions = new ArrayList<>();
                TextView fillBtn = makeRowActionBtn(ctx, "填入", TvUiKit.COLOR_TEXT_PRIMARY, AuraPalette.FILL, AuraPalette.HAIRLINE, AuraPalette.ON_FOCUS);
                fillBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        TvSounds.playSelect(getContext());
                        mUrlEdit.setText(url);
                        mUrlEdit.setSelection(url.length());
                        showFooterToast("已填入地址栏");
                    }
                });
                actions.add(fillBtn);

                TextView loadBtn = makeRowActionBtn(ctx, isActive ? "重载" : "加载", Color.WHITE, AuraPalette.BLUE, 0x33FFFFFF, AuraPalette.ON_FOCUS);
                loadBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        TvSounds.playSelect(getContext());
                        dismiss();
                        if (mListener != null) {
                            mListener.onLoadSource(url, mShouldAppend);
                        }
                    }
                });
                actions.add(loadBtn);

                TextView delBtn = makeRowActionBtn(ctx, "✕", TvUiKit.COLOR_TEXT_SECONDARY, AuraPalette.FILL, AuraPalette.HAIRLINE, AuraPalette.DANGER_ON_FOCUS);
                delBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        TvSounds.playSelect(getContext());
                        TVBoxSourceManager.getInstance(getContext()).removeSubscriptionWithUrl(url);
                        reloadLists();
                        showFooterToast("已从历史记录删除");
                    }
                });
                actions.add(delBtn);

                mHistoryListContainer.addView(makeSourceRow(
                        ctx,
                        name,
                        url,
                        isActive ? "已启用" : (isLocal ? "本地" : "远程"),
                        isActive ? TvUiKit.COLOR_SUCCESS : (isLocal ? TvUiKit.COLOR_WARNING : TvUiKit.COLOR_ACCENT_BRIGHT),
                        actions
                ));
            }
        }
    }

    private View makeEmptyView(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(TvUiKit.COLOR_TEXT_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(AuraFonts.regular(ctx));
        tv.setGravity(Gravity.CENTER);
        int pad = TvUiKit.dp(ctx, 28);
        tv.setPadding(pad, pad, pad, pad);
        return tv;
    }

    private TextView makeRowActionBtn(Context ctx, String title, int textColor,
                                      int normalBg, int normalStroke, int focusedTextColor) {
        TextView btn = new TextView(ctx);
        btn.setText(title);
        btn.setTextColor(textColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        btn.setTypeface(AuraFonts.semiBold(ctx));
        btn.setGravity(Gravity.CENTER);
        int padH = TvUiKit.dp(ctx, 10);
        int padV = TvUiKit.dp(ctx, 4.5f);
        btn.setPadding(padH, padV, padH, padV);
        TvUiKit.bindTvWhitePlateFocus(btn, normalBg, normalStroke, textColor, focusedTextColor, 8f, 1.05f, null);
        return btn;
    }

    private View makeSourceRow(Context ctx,
                               String name,
                               String url,
                               String badgeText,
                               int badgeColor,
                               List<View> actions) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setBackground(TvUiKit.smoothRect(
                AuraPalette.FILL,
                TvUiKit.dp(ctx, 10),
                AuraPalette.HAIRLINE,
                TvUiKit.dp(ctx, 1)
        ));
        int padH = TvUiKit.dp(ctx, 10);
        int padV = TvUiKit.dp(ctx, 7);
        row.setPadding(padH, padV, padH, padV);

        TextView badge = TvUiKit.makeBadge(ctx, badgeText, badgeColor);
        row.addView(badge);

        LinearLayout infoCol = new LinearLayout(ctx);
        infoCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        infoLp.leftMargin = TvUiKit.dp(ctx, 8);
        infoLp.rightMargin = TvUiKit.dp(ctx, 8);

        TextView nameTv = new TextView(ctx);
        nameTv.setText(name);
        nameTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        nameTv.setTypeface(AuraFonts.semiBold(ctx));
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        infoCol.addView(nameTv);

        TextView urlTv = new TextView(ctx);
        urlTv.setText(url);
        urlTv.setTextColor(TvUiKit.COLOR_TEXT_MUTED);
        urlTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        urlTv.setTypeface(AuraFonts.regular(ctx));
        urlTv.setSingleLine(true);
        urlTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        infoCol.addView(urlTv);

        row.addView(infoCol, infoLp);

        for (int i = 0; i < actions.size(); i++) {
            View act = actions.get(i);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                lp.leftMargin = TvUiKit.dp(ctx, 6);
            }
            row.addView(act, lp);
        }

        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.bottomMargin = TvUiKit.dp(ctx, 6);
        row.setLayoutParams(rowLp);
        return row;
    }

    private void copyToClipboard(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("aura_source_url", text));
                showFooterToast("已复制源地址到剪贴板");
            }
        } catch (Exception ignored) {
        }
    }

    private void showLocalFilePickerDialog() {
        Context ctx = getContext();
        final List<File> candidates = new ArrayList<>();
        scanJsonAndM3uFiles(Environment.getExternalStorageDirectory(), candidates, 0);
        scanJsonAndM3uFiles(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), candidates, 0);
        scanJsonAndM3uFiles(ctx.getExternalFilesDir(null), candidates, 0);
        scanJsonAndM3uFiles(new File("/data/local/tmp"), candidates, 0);

        if (candidates.isEmpty()) {
            showFooterToast("未在本地存储找到 .json / .m3u 文件，可直接在输入框填入路径");
            return;
        }

        final Dialog picker = new Dialog(ctx, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        FrameWrapper wrap = new FrameWrapper(ctx);
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);
        wrap.setBackgroundColor(0x99000000);
        wrap.setGravity(Gravity.CENTER);
        int pad = TvUiKit.dp(ctx, 160);
        wrap.setPadding(pad, TvUiKit.dp(ctx, 56), pad, TvUiKit.dp(ctx, 56));

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setBackground(TvUiKit.glassPanel(ctx, box, 24f, false, true));
        int inner = TvUiKit.dp(ctx, 22);
        box.setPadding(inner, TvUiKit.dp(ctx, 20), inner, inner);

        TextView header = new TextView(ctx);
        header.setText("选择本地 .json / .m3u 源");
        header.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(header, 17f, 600, true, -0.01f);
        box.addView(header);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setClipToPadding(false);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        int listPad = TvUiKit.dp(ctx, 4);
        list.setPadding(listPad, listPad, listPad, listPad);
        View firstItem = null;
        for (final File f : candidates) {
            TextView itemBtn = TvUiKit.makeActionButton(ctx, f.getName() + "  (" + f.getAbsolutePath() + ")", false);
            itemBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = TvUiKit.dp(ctx, 6);
            itemBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    TvSounds.playSelect(getContext());
                    picker.dismiss();
                    dismiss();
                    if (mListener != null) {
                        mListener.onLoadSource(f.getAbsolutePath(), mShouldAppend);
                    }
                }
            });
            if (firstItem == null) firstItem = itemBtn;
            list.addView(itemBtn, lp);
        }
        scroll.addView(list);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scrollLp.topMargin = TvUiKit.dp(ctx, 10);
        box.addView(scroll, scrollLp);

        TextView cancelBtn = TvUiKit.makeActionButton(ctx, "取消", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = TvUiKit.dp(ctx, 12);
        cLp.gravity = Gravity.END;
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TvSounds.playBack(getContext());
                picker.dismiss();
            }
        });
        box.addView(cancelBtn, cLp);

        wrap.addView(box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        picker.setContentView(wrap);
        picker.show();
        if (firstItem != null) {
            firstItem.requestFocus();
        } else {
            cancelBtn.requestFocus();
        }
    }

    private void scanJsonAndM3uFiles(File dir, List<File> out, int depth) {
        if (dir == null || depth > 2 || !dir.exists() || !dir.canRead() || out.size() >= 40) {
            return;
        }
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isFile()) {
                String lower = f.getName().toLowerCase(Locale.US);
                if ((lower.endsWith(".json") || lower.endsWith(".m3u") || lower.endsWith(".m3u8"))
                        && !out.contains(f)) {
                    out.add(f);
                }
            } else if (f.isDirectory() && !f.getName().startsWith(".")) {
                scanJsonAndM3uFiles(f, out, depth + 1);
            }
        }
    }

    private static String shortName(String url) {
        if (TextUtils.isEmpty(url)) return "自定义源";
        int slash = url.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < url.length()) {
            return url.substring(slash + 1);
        }
        return url;
    }

    private static class FrameWrapper extends LinearLayout {
        public FrameWrapper(Context context) {
            super(context);
            setOrientation(VERTICAL);
        }
    }
}
