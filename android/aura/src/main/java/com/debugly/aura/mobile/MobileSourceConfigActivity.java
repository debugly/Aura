package com.debugly.aura.mobile;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.debugly.aura.tv.model.TVBoxModels.SubscriptionEntry;
import com.debugly.aura.tv.server.AuraConfigHttpServer;
import com.debugly.aura.tv.server.QrCodeGenerator;
import com.debugly.aura.tv.source.TVBoxSourceManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Dedicated mobile Source Configuration screen.
 * - Portrait: vertical card flow (Add Source + Active Sources + History)
 * - Landscape: adaptive 2-column split (Left: Add Source, Right: Active + History)
 * - Supports system SAF file picker (ACTION_OPEN_DOCUMENT) for local JSON/M3U files
 * - Tuck-away LAN QR Push bottom sheet for pushing from another device
 */
public class MobileSourceConfigActivity extends Activity {

    public static final String EXTRA_RESULT_ACTION = "result_action";
    public static final String EXTRA_RESULT_URL = "result_url";
    public static final String EXTRA_RESULT_APPEND = "result_append";

    public static final String ACTION_LOAD_SOURCE = "load_source";
    public static final String ACTION_ACTIVE_CHANGED = "active_changed";

    private static final int REQ_PICK_LOCAL_FILE = 2001;

    private LinearLayout mBodyContainer;
    private EditText mUrlEdit;
    private TextView mAppendTab;
    private TextView mOverwriteTab;
    private boolean mShouldAppend = true;
    private boolean mActiveListModified = false;

    private TextView mActiveCountLabel;
    private TextView mClearActiveBtn;
    private LinearLayout mActiveListContainer;

    private TextView mHistoryCountLabel;
    private LinearLayout mHistoryListContainer;

    private int mInsetLeft = 0;
    private int mInsetTop = 0;
    private int mInsetRight = 0;
    private int mInsetBottom = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        MobileUiKit.setupTranslucentBackdropBars(this);
        mInsetTop = MobileUiKit.getStatusBarHeight(this);
        buildUI();
        reloadLists();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        MobileUiKit.setupTranslucentBackdropBars(this);
        String draft = mUrlEdit != null && mUrlEdit.getText() != null ? mUrlEdit.getText().toString() : "";
        buildUI();
        if (!TextUtils.isEmpty(draft) && mUrlEdit != null) {
            mUrlEdit.setText(draft);
            mUrlEdit.setSelection(draft.length());
        }
        reloadLists();
    }

    @Override
    public void finish() {
        if (mActiveListModified) {
            Intent data = new Intent();
            data.putExtra(EXTRA_RESULT_ACTION, ACTION_ACTIVE_CHANGED);
            setResult(RESULT_OK, data);
        }
        super.finish();
    }

    private void finishWithLoadSource(String urlOrPath, boolean append) {
        mActiveListModified = false;
        Intent data = new Intent();
        data.putExtra(EXTRA_RESULT_ACTION, ACTION_LOAD_SOURCE);
        data.putExtra(EXTRA_RESULT_URL, urlOrPath);
        data.putExtra(EXTRA_RESULT_APPEND, append);
        setResult(RESULT_OK, data);
        super.finish();
    }

    // ==================== UI Construction ====================

    private void buildUI() {
        final boolean land = MobileUiKit.isLandscape(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(MobileUiKit.COLOR_BG_CANVAS);

        // 1. Top Navigation Bar (extends seamlessly into status bar & notch/cutout)
        final LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(MobileUiKit.COLOR_BG_SURFACE);
        topBar.setPadding(
                mInsetLeft + MobileUiKit.dp(this, 6),
                mInsetTop + MobileUiKit.dp(this, land ? 4 : 8),
                mInsetRight + MobileUiKit.dp(this, 14),
                MobileUiKit.dp(this, land ? 4 : 8)
        );

        View backBtn = MobileUiKit.makeIosBackButton(this);
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        topBar.addView(backBtn);

        TextView titleTv = new TextView(this);
        titleTv.setText("源管理");
        titleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = MobileUiKit.dp(this, 4);
        topBar.addView(titleTv, tLp);

        TextView qrBtn = MobileUiKit.makeIconChip(
                this,
                "扫码添加",
                MobileUiKit.COLOR_LIVE_CYAN,
                Color.parseColor("#1822D3EE"),
                Color.parseColor("#4422D3EE")
        );
        qrBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLanPushSheet();
            }
        });
        topBar.addView(qrBtn);

        root.addView(topBar);

        View divider = new View(this);
        divider.setBackgroundColor(MobileUiKit.COLOR_DIVIDER);
        root.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(this, 1)));

        // 2. Adaptive Content Body
        View addCard = buildAddSourceCard();
        View listsSection = buildListsSection();

        if (land) {
            mBodyContainer = new LinearLayout(this);
            mBodyContainer.setOrientation(LinearLayout.HORIZONTAL);
            int pad = MobileUiKit.dp(this, 14);
            mBodyContainer.setPadding(
                    mInsetLeft + pad,
                    MobileUiKit.dp(this, 12),
                    mInsetRight + pad,
                    mInsetBottom + MobileUiKit.dp(this, 12)
            );

            ScrollView leftScroll = new ScrollView(this);
            leftScroll.setVerticalScrollBarEnabled(false);
            leftScroll.addView(addCard);
            LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 0.46f);
            leftLp.rightMargin = MobileUiKit.dp(this, 12);
            mBodyContainer.addView(leftScroll, leftLp);

            ScrollView rightScroll = new ScrollView(this);
            rightScroll.addView(listsSection);
            LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 0.54f);
            mBodyContainer.addView(rightScroll, rightLp);

            root.addView(mBodyContainer, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            ScrollView mainScroll = new ScrollView(this);
            mBodyContainer = new LinearLayout(this);
            mBodyContainer.setOrientation(LinearLayout.VERTICAL);
            int pad = MobileUiKit.dp(this, 14);
            mBodyContainer.setPadding(
                    mInsetLeft + pad,
                    pad,
                    mInsetRight + pad,
                    mInsetBottom + MobileUiKit.dp(this, 28)
            );

            mBodyContainer.addView(addCard, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams listsLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            listsLp.topMargin = MobileUiKit.dp(this, 18);
            mBodyContainer.addView(listsSection, listsLp);

            mainScroll.addView(mBodyContainer);
            root.addView(mainScroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int left = insets.getSystemWindowInsetLeft();
                    int top = insets.getSystemWindowInsetTop();
                    int right = insets.getSystemWindowInsetRight();
                    int bottom = insets.getSystemWindowInsetBottom();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        DisplayCutout cutout = insets.getDisplayCutout();
                        if (cutout != null) {
                            left = Math.max(left, cutout.getSafeInsetLeft());
                            top = Math.max(top, cutout.getSafeInsetTop());
                            right = Math.max(right, cutout.getSafeInsetRight());
                            bottom = Math.max(bottom, cutout.getSafeInsetBottom());
                        }
                    }
                    mInsetLeft = left;
                    mInsetTop = top;
                    mInsetRight = right;
                    mInsetBottom = bottom;

                    topBar.setPadding(
                            mInsetLeft + MobileUiKit.dp(MobileSourceConfigActivity.this, 6),
                            mInsetTop + MobileUiKit.dp(MobileSourceConfigActivity.this, land ? 4 : 8),
                            mInsetRight + MobileUiKit.dp(MobileSourceConfigActivity.this, 14),
                            MobileUiKit.dp(MobileSourceConfigActivity.this, land ? 4 : 8)
                    );
                    int pad = MobileUiKit.dp(MobileSourceConfigActivity.this, 14);
                    if (land) {
                        mBodyContainer.setPadding(
                                mInsetLeft + pad,
                                MobileUiKit.dp(MobileSourceConfigActivity.this, 12),
                                mInsetRight + pad,
                                mInsetBottom + MobileUiKit.dp(MobileSourceConfigActivity.this, 12)
                        );
                    } else {
                        mBodyContainer.setPadding(
                                mInsetLeft + pad,
                                pad,
                                mInsetRight + pad,
                                mInsetBottom + MobileUiKit.dp(MobileSourceConfigActivity.this, 28)
                        );
                    }
                    return insets;
                }
            });
        }

        setContentView(root);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            root.requestApplyInsets();
        }
        updateAppendToggleUI();
    }

    private View buildAddSourceCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(MobileUiKit.roundedRect(
                MobileUiKit.COLOR_BG_SURFACE,
                MobileUiKit.dp(this, 14),
                MobileUiKit.COLOR_BORDER_SUBTLE,
                MobileUiKit.dp(this, 1)
        ));
        int pad = MobileUiKit.dp(this, 14);
        card.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("添加订阅链接或本地文件");
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(title);

        TextView desc = new TextView(this);
        desc.setText("支持 TVBox 多仓 / 单仓 JSON、直播 (lives)、苹果 CMS 及 M3U");
        desc.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = MobileUiKit.dp(this, 3);
        card.addView(desc, dLp);

        // Input Box
        mUrlEdit = new EditText(this);
        mUrlEdit.setHint("https://example.com/tvbox.json 或 .m3u");
        mUrlEdit.setHintTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        mUrlEdit.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        mUrlEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        mUrlEdit.setSingleLine(true);
        mUrlEdit.setImeOptions(EditorInfo.IME_ACTION_DONE);
        mUrlEdit.setPadding(MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 11),
                MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 11));
        mUrlEdit.setBackground(MobileUiKit.roundedRect(
                MobileUiKit.COLOR_BG_INPUT,
                MobileUiKit.dp(this, 10),
                MobileUiKit.COLOR_BORDER_SUBTLE,
                MobileUiKit.dp(this, 1)
        ));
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
        LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        editLp.topMargin = MobileUiKit.dp(this, 12);
        card.addView(mUrlEdit, editLp);

        // Quick Tools Row: Paste + Local File
        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qLp.topMargin = MobileUiKit.dp(this, 10);

        TextView pasteBtn = MobileUiKit.makePillButton(this, "粘贴剪贴板", false);
        pasteBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pasteFromClipboard();
            }
        });
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pLp.rightMargin = MobileUiKit.dp(this, 8);
        quickRow.addView(pasteBtn, pLp);

        TextView localBtn = MobileUiKit.makePillButton(this, "导入本地文件…", false);
        localBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSystemFilePicker();
            }
        });
        quickRow.addView(localBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(quickRow, qLp);

        // Segmented Mode Toggle: 追加（汇集多源） vs 覆盖（替换现有）
        LinearLayout segWrap = new LinearLayout(this);
        segWrap.setOrientation(LinearLayout.HORIZONTAL);
        segWrap.setBackground(MobileUiKit.roundedRect(
                MobileUiKit.COLOR_BG_INPUT,
                MobileUiKit.dp(this, 10),
                MobileUiKit.COLOR_BORDER_SUBTLE,
                MobileUiKit.dp(this, 1)
        ));
        int segPad = MobileUiKit.dp(this, 3);
        segWrap.setPadding(segPad, segPad, segPad, segPad);
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.topMargin = MobileUiKit.dp(this, 12);

        mAppendTab = new TextView(this);
        mAppendTab.setText("追加（汇集多源）");
        mAppendTab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mAppendTab.setGravity(Gravity.CENTER);
        mAppendTab.setPadding(0, MobileUiKit.dp(this, 8), 0, MobileUiKit.dp(this, 8));
        mAppendTab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mShouldAppend = true;
                updateAppendToggleUI();
            }
        });
        segWrap.addView(mAppendTab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mOverwriteTab = new TextView(this);
        mOverwriteTab.setText("覆盖（替换现有）");
        mOverwriteTab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mOverwriteTab.setGravity(Gravity.CENTER);
        mOverwriteTab.setPadding(0, MobileUiKit.dp(this, 8), 0, MobileUiKit.dp(this, 8));
        mOverwriteTab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mShouldAppend = false;
                updateAppendToggleUI();
            }
        });
        segWrap.addView(mOverwriteTab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(segWrap, segLp);

        // Primary Submit CTA
        TextView submitBtn = MobileUiKit.makePillButton(this, "加载并应用", true);
        submitBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        submitBtn.setPadding(0, MobileUiKit.dp(this, 12), 0, MobileUiKit.dp(this, 12));
        submitBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submitInputUrl();
            }
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = MobileUiKit.dp(this, 12);
        card.addView(submitBtn, sLp);

        return card;
    }

    private View buildListsSection() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        // Active Sources Header
        LinearLayout activeHeader = new LinearLayout(this);
        activeHeader.setOrientation(LinearLayout.HORIZONTAL);
        activeHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView activeTitle = new TextView(this);
        activeTitle.setText("当前已启用源");
        activeTitle.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        activeTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        activeTitle.setTypeface(Typeface.DEFAULT_BOLD);
        activeHeader.addView(activeTitle);

        mActiveCountLabel = new TextView(this);
        mActiveCountLabel.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
        mActiveCountLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        LinearLayout.LayoutParams acLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        acLp.leftMargin = MobileUiKit.dp(this, 8);
        activeHeader.addView(mActiveCountLabel, acLp);

        activeHeader.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        mClearActiveBtn = new TextView(this);
        mClearActiveBtn.setText("全部清空");
        mClearActiveBtn.setTextColor(MobileUiKit.COLOR_DANGER);
        mClearActiveBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mClearActiveBtn.setTypeface(Typeface.DEFAULT_BOLD);
        mClearActiveBtn.setPadding(MobileUiKit.dp(this, 8), MobileUiKit.dp(this, 4),
                MobileUiKit.dp(this, 4), MobileUiKit.dp(this, 4));
        mClearActiveBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TVBoxSourceManager.getInstance(MobileSourceConfigActivity.this).clearActiveSubscriptions();
                mActiveListModified = true;
                reloadLists();
                Toast.makeText(MobileSourceConfigActivity.this, "已清空所有启用源", Toast.LENGTH_SHORT).show();
            }
        });
        activeHeader.addView(mClearActiveBtn);
        col.addView(activeHeader);

        mActiveListContainer = new LinearLayout(this);
        mActiveListContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams alLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alLp.topMargin = MobileUiKit.dp(this, 8);
        col.addView(mActiveListContainer, alLp);

        // History Header
        LinearLayout historyHeader = new LinearLayout(this);
        historyHeader.setOrientation(LinearLayout.HORIZONTAL);
        historyHeader.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hhLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hhLp.topMargin = MobileUiKit.dp(this, 20);

        TextView historyTitle = new TextView(this);
        historyTitle.setText("历史订阅记录");
        historyTitle.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        historyTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        historyTitle.setTypeface(Typeface.DEFAULT_BOLD);
        historyHeader.addView(historyTitle);

        mHistoryCountLabel = new TextView(this);
        mHistoryCountLabel.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        mHistoryCountLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        LinearLayout.LayoutParams hcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hcLp.leftMargin = MobileUiKit.dp(this, 8);
        historyHeader.addView(mHistoryCountLabel, hcLp);
        col.addView(historyHeader, hhLp);

        mHistoryListContainer = new LinearLayout(this);
        mHistoryListContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams hlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlLp.topMargin = MobileUiKit.dp(this, 8);
        col.addView(mHistoryListContainer, hlLp);

        return col;
    }

    private void updateAppendToggleUI() {
        if (mAppendTab == null || mOverwriteTab == null) return;
        mAppendTab.setTextColor(mShouldAppend ? Color.WHITE : MobileUiKit.COLOR_TEXT_SECONDARY);
        mAppendTab.setTypeface(mShouldAppend ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        mAppendTab.setBackground(mShouldAppend
                ? MobileUiKit.roundedRect(MobileUiKit.COLOR_ACCENT, MobileUiKit.dp(this, 8), 0, 0)
                : null);

        mOverwriteTab.setTextColor(!mShouldAppend ? Color.WHITE : MobileUiKit.COLOR_TEXT_SECONDARY);
        mOverwriteTab.setTypeface(!mShouldAppend ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        mOverwriteTab.setBackground(!mShouldAppend
                ? MobileUiKit.roundedRect(MobileUiKit.COLOR_ACCENT, MobileUiKit.dp(this, 8), 0, 0)
                : null);
    }

    // ==================== Lists & Data ====================

    private void reloadLists() {
        if (mActiveListContainer == null || mHistoryListContainer == null) return;
        TVBoxSourceManager mgr = TVBoxSourceManager.getInstance(this);
        List<String> activeUrls = mgr.getActiveSubscriptionUrls();
        List<SubscriptionEntry> saved = mgr.getSavedSubscriptions();

        Map<String, String> savedNames = new HashMap<>();
        for (SubscriptionEntry e : saved) {
            if (!TextUtils.isEmpty(e.url) && !TextUtils.isEmpty(e.name)) {
                savedNames.put(e.url, e.name);
            }
        }

        // Active Sources
        mActiveListContainer.removeAllViews();
        mActiveCountLabel.setText(activeUrls.size() + " 个");
        mClearActiveBtn.setVisibility(activeUrls.isEmpty() ? View.GONE : View.VISIBLE);

        if (activeUrls.isEmpty()) {
            mActiveListContainer.addView(makeEmptyCard("暂未启用任何影视源"));
        } else {
            for (final String url : activeUrls) {
                boolean isLocal = url.startsWith("/") || url.startsWith("file://");
                String name = savedNames.containsKey(url) ? savedNames.get(url) : shortName(url);

                LinearLayout actions = new LinearLayout(this);
                actions.setOrientation(LinearLayout.HORIZONTAL);
                actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);

                TextView copyBtn = makeMiniAction("复制", MobileUiKit.COLOR_TEXT_SECONDARY, MobileUiKit.COLOR_BG_ELEVATED);
                copyBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        copyToClipboard(url);
                    }
                });
                actions.addView(copyBtn);

                TextView removeBtn = makeMiniAction("移除", MobileUiKit.COLOR_DANGER, Color.parseColor("#2E191E"));
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.leftMargin = MobileUiKit.dp(this, 8);
                removeBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        TVBoxSourceManager.getInstance(MobileSourceConfigActivity.this).removeActiveSubscriptionUrl(url);
                        mActiveListModified = true;
                        reloadLists();
                        Toast.makeText(MobileSourceConfigActivity.this, "已移除该源", Toast.LENGTH_SHORT).show();
                    }
                });
                actions.addView(removeBtn, rLp);

                mActiveListContainer.addView(makeSourceCard(
                        name,
                        url,
                        isLocal ? "本地" : "远程",
                        isLocal ? MobileUiKit.COLOR_WARNING : MobileUiKit.COLOR_ACCENT_BRIGHT,
                        actions
                ));
            }
        }

        // History
        mHistoryListContainer.removeAllViews();
        mHistoryCountLabel.setText(saved.size() + " 条");
        Set<String> activeSet = new HashSet<>(activeUrls);

        if (saved.isEmpty()) {
            mHistoryListContainer.addView(makeEmptyCard("暂无历史订阅记录"));
        } else {
            for (final SubscriptionEntry entry : saved) {
                final String url = entry.url;
                String name = !TextUtils.isEmpty(entry.name) ? entry.name : shortName(url);
                boolean isActive = activeSet.contains(url);
                boolean isLocal = url.startsWith("/") || url.startsWith("file://");

                LinearLayout actions = new LinearLayout(this);
                actions.setOrientation(LinearLayout.HORIZONTAL);
                actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);

                TextView fillBtn = makeMiniAction("填入", MobileUiKit.COLOR_TEXT_SECONDARY, MobileUiKit.COLOR_BG_ELEVATED);
                fillBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        mUrlEdit.setText(url);
                        mUrlEdit.setSelection(url.length());
                        Toast.makeText(MobileSourceConfigActivity.this, "已填入输入框", Toast.LENGTH_SHORT).show();
                    }
                });
                actions.addView(fillBtn);

                TextView loadBtn = makeMiniAction(isActive ? "重载" : "加载", Color.WHITE, MobileUiKit.COLOR_ACCENT);
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lLp.leftMargin = MobileUiKit.dp(this, 8);
                loadBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        finishWithLoadSource(url, mShouldAppend);
                    }
                });
                actions.addView(loadBtn, lLp);

                TextView delBtn = makeMiniAction("删除", MobileUiKit.COLOR_DANGER, Color.parseColor("#2E191E"));
                LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                dLp.leftMargin = MobileUiKit.dp(this, 8);
                delBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        TVBoxSourceManager.getInstance(MobileSourceConfigActivity.this).removeSubscriptionWithUrl(url);
                        reloadLists();
                    }
                });
                actions.addView(delBtn, dLp);

                mHistoryListContainer.addView(makeSourceCard(
                        name,
                        url,
                        isActive ? "已启用" : (isLocal ? "本地" : "远程"),
                        isActive ? MobileUiKit.COLOR_SUCCESS : (isLocal ? MobileUiKit.COLOR_WARNING : MobileUiKit.COLOR_ACCENT_BRIGHT),
                        actions
                ));
            }
        }
    }

    private View makeEmptyCard(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(MobileUiKit.dp(this, 16), MobileUiKit.dp(this, 22),
                MobileUiKit.dp(this, 16), MobileUiKit.dp(this, 22));
        tv.setBackground(MobileUiKit.roundedRect(
                MobileUiKit.COLOR_BG_SURFACE,
                MobileUiKit.dp(this, 12),
                MobileUiKit.COLOR_BORDER_SUBTLE,
                MobileUiKit.dp(this, 1)
        ));
        return tv;
    }

    private View makeSourceCard(String name, String url, String tagText, int tagColor, View actionsRow) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(MobileUiKit.roundedRect(
                MobileUiKit.COLOR_BG_SURFACE,
                MobileUiKit.dp(this, 12),
                MobileUiKit.COLOR_BORDER_SUBTLE,
                MobileUiKit.dp(this, 1)
        ));
        int pad = MobileUiKit.dp(this, 12);
        card.setPadding(pad, pad, pad, pad);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView nameTv = new TextView(this);
        nameTv.setText(name);
        nameTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        nameTv.setTypeface(Typeface.DEFAULT_BOLD);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        topRow.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tag = MobileUiKit.makeTag(this, tagText, tagColor);
        LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tagLp.leftMargin = MobileUiKit.dp(this, 8);
        topRow.addView(tag, tagLp);
        card.addView(topRow);

        TextView urlTv = new TextView(this);
        urlTv.setText(url);
        urlTv.setTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        urlTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        urlTv.setSingleLine(true);
        urlTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        uLp.topMargin = MobileUiKit.dp(this, 4);
        card.addView(urlTv, uLp);

        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.topMargin = MobileUiKit.dp(this, 10);
        card.addView(actionsRow, aLp);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = MobileUiKit.dp(this, 8);
        card.setLayoutParams(cardLp);
        return card;
    }

    private TextView makeMiniAction(String label, int textColor, int bgColor) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextColor(textColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setClickable(true);
        btn.setPadding(MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 6),
                MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 6));
        btn.setBackground(MobileUiKit.rippleRounded(bgColor, MobileUiKit.dp(this, 8), 0, 0));
        return btn;
    }

    // ==================== Actions ====================

    private void pasteFromClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData clip = cm.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0) {
                    CharSequence text = clip.getItemAt(0).coerceToText(this);
                    if (text != null && !text.toString().trim().isEmpty()) {
                        String trimmed = text.toString().trim();
                        mUrlEdit.setText(trimmed);
                        mUrlEdit.setSelection(trimmed.length());
                        Toast.makeText(this, "已粘贴剪贴板链接", Toast.LENGTH_SHORT).show();
                        return;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show();
    }

    private void copyToClipboard(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("source_url", text));
                Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
            }
        } catch (Exception ignored) {
        }
    }

    private void submitInputUrl() {
        String url = mUrlEdit.getText() != null ? mUrlEdit.getText().toString().trim() : "";
        if (url.isEmpty()) {
            Toast.makeText(this, "请先输入或粘贴 JSON / M3U 地址", Toast.LENGTH_SHORT).show();
            mUrlEdit.requestFocus();
            return;
        }
        finishWithLoadSource(url, mShouldAppend);
    }

    private void openSystemFilePicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQ_PICK_LOCAL_FILE);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开系统文件选择器：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_LOCAL_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            String copiedPath = copyUriToLocalFile(data.getData());
            if (!TextUtils.isEmpty(copiedPath)) {
                finishWithLoadSource(copiedPath, mShouldAppend);
            } else {
                Toast.makeText(this, "读取本地文件失败", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private String copyUriToLocalFile(Uri uri) {
        InputStream in = null;
        FileOutputStream out = null;
        try {
            String name = queryDisplayName(uri);
            if (TextUtils.isEmpty(name)) {
                name = "source_" + System.currentTimeMillis() + ".json";
            }
            name = name.replaceAll("[^a-zA-Z0-9._\\-\\u4e00-\\u9fa5]", "_");
            File dir = new File(getFilesDir(), "imported_sources");
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File dest = new File(dir, name);
            in = getContentResolver().openInputStream(uri);
            if (in == null) return null;
            out = new FileOutputStream(dest);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
            return dest.getAbsolutePath();
        } catch (Exception e) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
            try {
                if (out != null) out.close();
            } catch (Exception ignored) {
            }
        }
    }

    private String queryDisplayName(Uri uri) {
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getString(0);
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        return null;
    }

    private void showLanPushSheet() {
        AuraConfigHttpServer server = AuraConfigHttpServer.getInstance(this);
        server.startIfNeeded();
        final String serverUrl = server.getServerUrl();

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = MobileUiKit.dp(this, 20);
        content.setPadding(pad, MobileUiKit.dp(this, 6), pad, MobileUiKit.dp(this, 24));

        TextView title = new TextView(this);
        title.setText("局域网扫码 / 浏览器传源");
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(title);

        TextView desc = new TextView(this);
        desc.setText("同一 Wi-Fi 下，电脑或其他设备浏览器打开下方地址即可直接推送源链接或上传 JSON/M3U 文件");
        desc.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        desc.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = MobileUiKit.dp(this, 6);
        content.addView(desc, dLp);

        ImageView qrImg = new ImageView(this);
        qrImg.setBackground(MobileUiKit.roundedRect(Color.WHITE, MobileUiKit.dp(this, 10), 0, 0));
        int qPad = MobileUiKit.dp(this, 6);
        qrImg.setPadding(qPad, qPad, qPad, qPad);
        int qrSize = MobileUiKit.dp(this, MobileUiKit.isLandscape(this) ? 120 : 168);
        Bitmap bmp = QrCodeGenerator.generate(serverUrl, qrSize);
        if (bmp != null) {
            qrImg.setImageBitmap(bmp);
        }
        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(qrSize, qrSize);
        qLp.topMargin = MobileUiKit.dp(this, 14);
        content.addView(qrImg, qLp);

        TextView urlTv = new TextView(this);
        urlTv.setText(serverUrl);
        urlTv.setTextColor(MobileUiKit.COLOR_LIVE_CYAN);
        urlTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        urlTv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        uLp.topMargin = MobileUiKit.dp(this, 12);
        content.addView(urlTv, uLp);

        final Dialog dlg = MobileUiKit.createBottomSheetDialog(this, content, 0.85f);

        TextView copyBtn = MobileUiKit.makePillButton(this, "复制局域网地址", true);
        copyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyToClipboard(serverUrl);
                dlg.dismiss();
            }
        });
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = MobileUiKit.dp(this, 14);
        content.addView(copyBtn, bLp);

        dlg.show();
    }

    private static String shortName(String url) {
        if (TextUtils.isEmpty(url)) return "未命名源";
        int idx = url.lastIndexOf('/');
        String tail = (idx >= 0 && idx + 1 < url.length()) ? url.substring(idx + 1) : url;
        int q = tail.indexOf('?');
        if (q > 0) tail = tail.substring(0, q);
        return TextUtils.isEmpty(tail) ? url : tail;
    }
}
