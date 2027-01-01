package com.debugly.aura.tv.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.debugly.aura.mobile.MobileDownloadManager;
import com.debugly.aura.mobile.MobileUiKit;
import com.debugly.aura.tv.model.TVBoxModels.Category;
import com.debugly.aura.tv.model.TVBoxModels.LiveSource;
import com.debugly.aura.tv.model.TVBoxModels.PlaylistItemMeta;
import com.debugly.aura.tv.model.TVBoxModels.PlaySource;
import com.debugly.aura.tv.model.TVBoxModels.RepoItem;
import com.debugly.aura.tv.model.TVBoxModels.Site;
import com.debugly.aura.tv.model.TVBoxModels.TVBoxConfig;
import com.debugly.aura.tv.model.TVBoxModels.VodItem;
import com.debugly.aura.tv.player.AuraTvLivePlayerActivity;
import com.debugly.aura.tv.player.AuraTvPlayerActivity;
import com.debugly.aura.tv.player.TvVodEpisode;
import com.debugly.aura.tv.server.AuraConfigHttpServer;
import com.debugly.aura.tv.source.M3UParser;
import com.debugly.aura.tv.source.TVBoxSourceManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Android TV Source Hub (Aura 影视库) — 1:1 port of macOS MRSourceHubViewController.
 */
public class SourceHubTvActivity extends Activity {

    // Top bar controls
    private LinearLayout mLibraryBtn;
    private View mLibraryDownloadDot;
    private static final int REQ_LIBRARY = 1001;
    private static final int CATEGORY_FOCUS_LOAD_DELAY_MS = 180;
    private static final int CATEGORY_LOADING_SPINNER_DELAY_MS = 2000;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private boolean mHasPendingCategoryLoad = false;
    private boolean mIsLoading = false;
    private final Runnable mPendingCategoryLoadRunnable = new Runnable() {
        @Override
        public void run() {
            mHasPendingCategoryLoad = false;
            if (isFinishing() || mLoadingConfig || mLoadingHome || !TextUtils.isEmpty(mActiveSearchKeyword)) {
                return;
            }
            loadCurrentPage();
        }
    };
    private final Runnable mShowLoadingSpinnerRunnable = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || !mIsLoading) return;
            hideEmptyState();
            mLoadingSpinner.setVisibility(View.VISIBLE);
        }
    };

    private TextView mRepoBtn;
    private TextView mSiteBtn;
    private EditText mSearchEdit;
    private FrameLayout mSearchBox;
    private View mSearchIcon;
    private TextView mLiveBtn;

    // Category bar
    private HorizontalScrollView mCategoryScroll;
    private LinearLayout mCategoryContainer;
    private final List<TextView> mCategoryButtons = new ArrayList<>();

    // Poster grid & states
    private RecyclerView mPosterGrid;
    private PosterAdapter mPosterAdapter;
    private LinearLayout mEmptyStateView;
    private TextView mEmptyTitleLabel;
    private TextView mEmptySubLabel;
    private LinearLayout mEmptyActionRow;
    private TextView mEmptyCtaBtn;
    private ProgressBar mLoadingSpinner;

    // Bottom pagination bar
    private LinearLayout mBottomBar;
    private TextView mStatusLabel;
    private TextView mPrevPageBtn;
    private TextView mPageLabel;
    private TextView mNextPageBtn;

    // State
    private List<Category> mCategories = new ArrayList<>();
    private List<VodItem> mVodItems = new ArrayList<>();
    private List<RepoItem> mCurrentMultiRepos = new ArrayList<>();
    private int mCurrentRepoIndex = 0;
    private String mSelectedCategoryId = null;
    private String mActiveSearchKeyword = null;
    private int mCurrentPage = 1;
    private int mTotalPages = 1;
    private int mRequestToken = 0;
    private boolean mLoadingConfig = false;
    private boolean mLoadingHome = false;
    private SourceConfigDialog mActiveConfigDialog;

    private final MobileDownloadManager.DownloadListener mDownloadListener =
            new MobileDownloadManager.DownloadListener() {
                @Override
                public void onDownloadsChanged() {
                    updateLibraryDownloadBadge();
                }
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!com.debugly.aura.mobile.MobileUiKit.isTvDevice(this)) {
            startActivity(new android.content.Intent(this, com.debugly.aura.mobile.MobileSourceHubActivity.class));
            overridePendingTransition(0, 0);
            finish();
            return;
        }
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN
        );

        startLocalConfigServer();
        setupUI();
        updateLibraryDownloadBadge();
        autoLoadLastSubscription();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mLibraryBtn != null) {
            MobileDownloadManager.getInstance(this).addListener(mDownloadListener);
            updateLibraryDownloadBadge();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mLibraryBtn != null) {
            MobileDownloadManager.getInstance(this).removeListener(mDownloadListener);
        }
    }

    @Override
    protected void onDestroy() {
        cancelPendingCategoryLoad();
        mHandler.removeCallbacks(mShowLoadingSpinnerRunnable);
        mIsLoading = false;
        super.onDestroy();
    }

    private void updateLibraryDownloadBadge() {
        if (mLibraryDownloadDot == null) return;
        int active = MobileDownloadManager.getInstance(this).getActiveDownloadCount();
        mLibraryDownloadDot.setVisibility(active > 0 ? View.VISIBLE : View.GONE);
    }

    private void startLocalConfigServer() {
        AuraConfigHttpServer server = AuraConfigHttpServer.getInstance(this);
        server.startIfNeeded();
        server.setListener(new AuraConfigHttpServer.ServerEventListener() {
            @Override
            public void onRemoteLoadSource(String urlOrPath, boolean append) {
                if (mActiveConfigDialog != null && mActiveConfigDialog.isShowing()) {
                    mActiveConfigDialog.dismiss();
                }
                TvLibraryActivity.onRemoteSourceLoaded();
                Toast.makeText(SourceHubTvActivity.this,
                        (append ? "手机推送追加源：" : "手机推送覆盖源：") + urlOrPath,
                        Toast.LENGTH_SHORT).show();
                loadConfigFromUrl(urlOrPath, false, append);
            }

            @Override
            public void onRemoteActiveSourcesChanged() {
                if (mActiveConfigDialog != null && mActiveConfigDialog.isShowing()) {
                    mActiveConfigDialog.refreshFromRemote();
                }
                TvLibraryActivity.onRemoteActiveSourcesChanged();
                List<String> remaining = TVBoxSourceManager.getInstance(SourceHubTvActivity.this).getActiveSubscriptionUrls();
                if (remaining.isEmpty()) {
                    resetToEmptySourceState();
                } else {
                    autoLoadLastSubscription();
                }
            }

            @Override
            public void onRemotePlayDirectUrl(final String url, final String title, final boolean isLive) {
                if (mActiveConfigDialog != null && mActiveConfigDialog.isShowing()) {
                    mActiveConfigDialog.dismiss();
                }
                TvLibraryActivity.onRemoteSourceLoaded();
                if (M3UParser.isM3UUrl(url)) {
                    setLoading(true, "正在解析手机推送的播放列表…");
                    M3UParser.parseM3UUrl(SourceHubTvActivity.this, url, isLive, new M3UParser.Callback() {
                        @Override
                        public void onResult(List<PlaylistItemMeta> items, Exception error) {
                            setLoading(false, "就绪");
                            if (items != null && !items.isEmpty()) {
                                AuraTvPlayerActivity.launchWithPlaylist(SourceHubTvActivity.this, items, 0, isLive);
                            } else {
                                List<PlaylistItemMeta> single = new ArrayList<>();
                                single.add(new PlaylistItemMeta(url, title, "", "", isLive));
                                AuraTvPlayerActivity.launchWithPlaylist(SourceHubTvActivity.this, single, 0, isLive);
                            }
                        }
                    });
                } else {
                    List<PlaylistItemMeta> single = new ArrayList<>();
                    single.add(new PlaylistItemMeta(url, title, "", "", isLive));
                    AuraTvPlayerActivity.launchWithPlaylist(SourceHubTvActivity.this, single, 0, isLive);
                }
            }
        });
    }

    private void setupUI() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(TvUiKit.COLOR_BG_PRIMARY);
        root.setClipChildren(false);

        // ==================== 1. Top Navigation Bar ====================
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(TvUiKit.COLOR_BG_TOPBAR);
        topBar.setClipChildren(false);
        topBar.setClipToPadding(false);
        int topPadH = TvUiKit.dp(this, 24);
        int topPadV = TvUiKit.dp(this, 12);
        topBar.setPadding(topPadH, topPadV, topPadH, topPadV);

        // Brand badge + title
        LinearLayout brandBox = new LinearLayout(this);
        brandBox.setOrientation(LinearLayout.HORIZONTAL);
        brandBox.setGravity(Gravity.CENTER_VERTICAL);

        View brandDot = new View(this);
        brandDot.setBackground(TvUiKit.roundedRect(TvUiKit.COLOR_ACCENT, TvUiKit.dp(this, 5), 0, 0));
        brandBox.addView(brandDot, new LinearLayout.LayoutParams(TvUiKit.dp(this, 10), TvUiKit.dp(this, 22)));

        TextView brandTitle = new TextView(this);
        brandTitle.setText("Aura 影视库");
        brandTitle.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        brandTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        brandTitle.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams brandTitleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brandTitleLp.leftMargin = TvUiKit.dp(this, 9);
        brandBox.addView(brandTitle, brandTitleLp);
        topBar.addView(brandBox);

        // Personal Center entry button (播放记录 / 收藏 / 下载管理)
        mLibraryBtn = new LinearLayout(this);
        mLibraryBtn.setOrientation(LinearLayout.HORIZONTAL);
        mLibraryBtn.setGravity(Gravity.CENTER_VERTICAL);
        mLibraryBtn.setPadding(TvUiKit.dp(this, 12), TvUiKit.dp(this, 7),
                TvUiKit.dp(this, 13), TvUiKit.dp(this, 7));
        TvUiKit.bindTvFocusStyle(
                mLibraryBtn,
                Color.parseColor("#232836"),
                Color.parseColor("#30384C"),
                Color.parseColor("#363F54"),
                Color.WHITE,
                8f,
                1.04f
        );

        FrameLayout libIconWrap = new FrameLayout(this);
        MobileUiKit.PlayerIconView libIcon = new MobileUiKit.PlayerIconView(
                this, MobileUiKit.PlayerIconView.ICON_TAB_PROFILE_ACTIVE, 15.5f);
        libIcon.setIconColor(TvUiKit.COLOR_ACCENT_BRIGHT);
        libIcon.setClickable(false);
        libIcon.setFocusable(false);
        libIcon.setBackground(null);
        libIconWrap.addView(libIcon, new FrameLayout.LayoutParams(
                TvUiKit.dp(this, 18), TvUiKit.dp(this, 18), Gravity.CENTER));

        mLibraryDownloadDot = new View(this);
        mLibraryDownloadDot.setBackground(TvUiKit.roundedRect(
                TvUiKit.COLOR_SUCCESS, TvUiKit.dp(this, 4), Color.parseColor("#171A22"), TvUiKit.dp(this, 1)));
        mLibraryDownloadDot.setVisibility(View.GONE);
        libIconWrap.addView(mLibraryDownloadDot, new FrameLayout.LayoutParams(
                TvUiKit.dp(this, 7), TvUiKit.dp(this, 7), Gravity.TOP | Gravity.END));
        mLibraryBtn.addView(libIconWrap, new LinearLayout.LayoutParams(
                TvUiKit.dp(this, 20), TvUiKit.dp(this, 20)));

        TextView libLabel = new TextView(this);
        libLabel.setText("个人中心");
        libLabel.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        libLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        libLabel.setSingleLine(true);
        LinearLayout.LayoutParams libLblLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        libLblLp.leftMargin = TvUiKit.dp(this, 6);
        mLibraryBtn.addView(libLabel, libLblLp);

        mLibraryBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivityForResult(
                        new android.content.Intent(SourceHubTvActivity.this, TvLibraryActivity.class),
                        REQ_LIBRARY
                );
            }
        });
        LinearLayout.LayoutParams libLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        libLp.leftMargin = TvUiKit.dp(this, 14);
        topBar.addView(mLibraryBtn, libLp);

        // Multi-repo selector button (hidden unless multi-repo)
        mRepoBtn = TvUiKit.makeActionButton(this, "仓库 ▾", false);
        mRepoBtn.setVisibility(View.GONE);
        mRepoBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showRepoSelectorDialog();
            }
        });
        LinearLayout.LayoutParams repoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        repoLp.leftMargin = TvUiKit.dp(this, 14);
        topBar.addView(mRepoBtn, repoLp);

        // Site selector button
        mSiteBtn = TvUiKit.makeActionButton(this, "站点：无可用站点 ▾", false);
        mSiteBtn.setMaxWidth(TvUiKit.dp(this, 240));
        mSiteBtn.setEllipsize(TextUtils.TruncateAt.END);
        mSiteBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSiteSelectorDialog();
            }
        });
        LinearLayout.LayoutParams siteLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        siteLp.leftMargin = TvUiKit.dp(this, 10);
        topBar.addView(mSiteBtn, siteLp);

        // Only the icon participates in D-pad navigation until explicitly activated.
        mSearchBox = new FrameLayout(this);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        searchLp.leftMargin = TvUiKit.dp(this, 12);
        topBar.addView(mSearchBox, searchLp);

        mSearchIcon = new MobileUiKit.PlayerIconView(this, MobileUiKit.PlayerIconView.ICON_SEARCH, 23f);
        mSearchIcon.setContentDescription("搜索");
        TvUiKit.bindTvFocusStyle(mSearchIcon, TvUiKit.COLOR_BG_INPUT, Color.parseColor("#30384C"),
                Color.parseColor("#2E374B"), Color.WHITE, 8f, 1.05f);
        mSearchIcon.setOnClickListener(v -> openSearch());
        int iconSize = TvUiKit.dp(this, 34);
        mSearchBox.addView(mSearchIcon, new FrameLayout.LayoutParams(
                iconSize, iconSize, Gravity.END | Gravity.CENTER_VERTICAL));

        mSearchEdit = new EditText(this);
        mSearchEdit.setVisibility(View.GONE);
        mSearchEdit.setSingleLine(true);
        mSearchEdit.setHint("搜索片名 / 频道…");
        mSearchEdit.setHintTextColor(TvUiKit.COLOR_TEXT_MUTED);
        mSearchEdit.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        mSearchEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mSearchEdit.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        int sPadH = TvUiKit.dp(this, 12);
        int sPadV = TvUiKit.dp(this, 6);
        mSearchEdit.setPadding(sPadH, sPadV, sPadH, sPadV);
        TvUiKit.bindTvFocusStyle(
                mSearchEdit,
                TvUiKit.COLOR_BG_INPUT,
                Color.parseColor("#141923"),
                Color.parseColor("#2E374B"),
                TvUiKit.COLOR_ACCENT_BRIGHT,
                8f,
                1.0f
        );
        View.OnFocusChangeListener focusStyle = mSearchEdit.getOnFocusChangeListener();
        mSearchEdit.setOnFocusChangeListener((v, focused) -> {
            focusStyle.onFocusChange(v, focused);
            if (!focused) {
                mSearchIcon.setVisibility(View.VISIBLE);
                mSearchEdit.setVisibility(View.GONE);
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            }
        });
        mSearchEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                updateSearch();
            }
        });
        mSearchEdit.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH
                        || actionId == EditorInfo.IME_ACTION_DONE
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    closeSearch();
                    return true;
                }
                return false;
            }
        });
        mSearchBox.addView(mSearchEdit, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Live button (matches macOS top-right 直播 pill)
        mLiveBtn = new TextView(this);
        mLiveBtn.setText("● 直播");
        mLiveBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mLiveBtn.setTypeface(Typeface.DEFAULT_BOLD);
        mLiveBtn.setTextColor(TvUiKit.COLOR_LIVE_CYAN);
        mLiveBtn.setGravity(Gravity.CENTER);
        mLiveBtn.setPadding(TvUiKit.dp(this, 14), TvUiKit.dp(this, 7), TvUiKit.dp(this, 14), TvUiKit.dp(this, 7));
        TvUiKit.bindTvFocusStyle(
                mLiveBtn,
                Color.parseColor("#162E38"),
                Color.parseColor("#1F4959"),
                Color.parseColor("#2A6F85"),
                Color.WHITE,
                14f,
                1.05f
        );
        mLiveBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onLiveClicked();
            }
        });
        LinearLayout.LayoutParams liveLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        liveLp.leftMargin = TvUiKit.dp(this, 10);
        topBar.addView(mLiveBtn, liveLp);
        setLiveButtonEnabled(false);

        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Subtle divider below top bar
        View topDivider = new View(this);
        topDivider.setBackgroundColor(Color.parseColor("#222836"));
        root.addView(topDivider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(this, 1)));

        // ==================== 2. Category Bar ====================
        final int catScrollMarginPx = TvUiKit.dp(this, 22);
        mCategoryScroll = new HorizontalScrollView(this) {
            @Override
            protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect rect) {
                if (rect != null) {
                    android.graphics.Rect expanded = new android.graphics.Rect(rect);
                    expanded.left = Math.max(0, expanded.left - catScrollMarginPx);
                    expanded.right = expanded.right + catScrollMarginPx;
                    return super.computeScrollDeltaToGetChildRectOnScreen(expanded);
                }
                return super.computeScrollDeltaToGetChildRectOnScreen(rect);
            }
        };
        mCategoryScroll.setHorizontalScrollBarEnabled(false);
        mCategoryScroll.setBackgroundColor(Color.parseColor("#141720"));
        mCategoryScroll.setClipChildren(false);
        mCategoryScroll.setClipToPadding(false);

        mCategoryContainer = new LinearLayout(this);
        mCategoryContainer.setOrientation(LinearLayout.HORIZONTAL);
        mCategoryContainer.setGravity(Gravity.CENTER_VERTICAL);
        mCategoryContainer.setClipChildren(false);
        mCategoryContainer.setClipToPadding(false);
        mCategoryContainer.setPadding(
                catScrollMarginPx, TvUiKit.dp(this, 9),
                catScrollMarginPx, TvUiKit.dp(this, 9)
        );
        mCategoryScroll.addView(mCategoryContainer);
        mCategoryScroll.setVisibility(View.GONE);

        root.addView(mCategoryScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ==================== 3. Main Content Area (Poster Wall + Empty State + Spinner) ====================
        FrameLayout contentFrame = new FrameLayout(this);

        mPosterGrid = new RecyclerView(this);
        mPosterGrid.setFocusable(false);
        mPosterGrid.setClipChildren(true);
        mPosterGrid.setClipToPadding(false);
        int gridPadH = TvUiKit.dp(this, 16);
        int gridPadV = TvUiKit.dp(this, 12);
        mPosterGrid.setPadding(gridPadH, gridPadV, gridPadH, gridPadV);
        mPosterGrid.setLayoutManager(new GridLayoutManager(this, 6));
        mPosterAdapter = new PosterAdapter();
        mPosterGrid.setAdapter(mPosterAdapter);
        contentFrame.addView(mPosterGrid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Empty State View
        mEmptyStateView = new LinearLayout(this);
        mEmptyStateView.setOrientation(LinearLayout.VERTICAL);
        mEmptyStateView.setGravity(Gravity.CENTER);
        mEmptyStateView.setClipChildren(false);
        mEmptyStateView.setClipToPadding(false);
        int ePad = TvUiKit.dp(this, 32);
        mEmptyStateView.setPadding(ePad, ePad, ePad, ePad);

        mEmptyTitleLabel = new TextView(this);
        mEmptyTitleLabel.setText("尚未导入 JSON 影视源");
        mEmptyTitleLabel.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        mEmptyTitleLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        mEmptyTitleLabel.setTypeface(Typeface.DEFAULT_BOLD);
        mEmptyTitleLabel.setGravity(Gravity.CENTER);
        mEmptyStateView.addView(mEmptyTitleLabel);

        mEmptySubLabel = new TextView(this);
        mEmptySubLabel.setText("支持 TVBox 单仓 JSON、多仓 JSON（urls）、直播（lives）、苹果 CMS 接口及 M3U 播放列表");
        mEmptySubLabel.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        mEmptySubLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mEmptySubLabel.setGravity(Gravity.CENTER);
        mEmptySubLabel.setMaxWidth(TvUiKit.dp(this, 560));
        LinearLayout.LayoutParams eSubLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        eSubLp.topMargin = TvUiKit.dp(this, 8);
        mEmptyStateView.addView(mEmptySubLabel, eSubLp);

        mEmptyActionRow = new LinearLayout(this);
        mEmptyActionRow.setOrientation(LinearLayout.HORIZONTAL);
        mEmptyActionRow.setGravity(Gravity.CENTER);
        mEmptyActionRow.setClipChildren(false);
        mEmptyActionRow.setClipToPadding(false);
        LinearLayout.LayoutParams eActLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        eActLp.topMargin = TvUiKit.dp(this, 20);

        mEmptyCtaBtn = TvUiKit.makeActionButton(this, "导入 / 配置 JSON 源", true);
        mEmptyCtaBtn.setId(View.generateViewId());
        mEmptyCtaBtn.setPadding(TvUiKit.dp(this, 22), TvUiKit.dp(this, 10), TvUiKit.dp(this, 22), TvUiKit.dp(this, 10));
        mEmptyCtaBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openConfigDialog();
            }
        });
        mEmptyActionRow.addView(mEmptyCtaBtn);

        mEmptyStateView.addView(mEmptyActionRow, eActLp);
        contentFrame.addView(mEmptyStateView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Loading Spinner
        mLoadingSpinner = new ProgressBar(this);
        mLoadingSpinner.setVisibility(View.GONE);
        contentFrame.addView(mLoadingSpinner, new FrameLayout.LayoutParams(
                TvUiKit.dp(this, 44), TvUiKit.dp(this, 44), Gravity.CENTER));

        root.addView(contentFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ==================== 4. Bottom Status & Pagination Bar (< 1 / 1 >) ====================
        View bottomDivider = new View(this);
        bottomDivider.setBackgroundColor(Color.parseColor("#222836"));
        root.addView(bottomDivider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(this, 1)));

        mBottomBar = new LinearLayout(this);
        mBottomBar.setOrientation(LinearLayout.HORIZONTAL);
        mBottomBar.setGravity(Gravity.CENTER_VERTICAL);
        mBottomBar.setClipChildren(false);
        mBottomBar.setClipToPadding(false);
        mBottomBar.setBackgroundColor(Color.parseColor("#151821"));
        mBottomBar.setPadding(TvUiKit.dp(this, 22), TvUiKit.dp(this, 8), TvUiKit.dp(this, 22), TvUiKit.dp(this, 8));
        mBottomBar.setVisibility(View.GONE);

        mStatusLabel = new TextView(this);
        mStatusLabel.setText("");
        mStatusLabel.setTextColor(TvUiKit.COLOR_TEXT_SECONDARY);
        mStatusLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mStatusLabel.setSingleLine(true);
        mStatusLabel.setEllipsize(TextUtils.TruncateAt.END);
        mBottomBar.addView(mStatusLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mPrevPageBtn = TvUiKit.makeActionButton(this, "<", false);
        mPrevPageBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onPrevPage();
            }
        });
        mBottomBar.addView(mPrevPageBtn);

        mPageLabel = new TextView(this);
        mPageLabel.setText("1 / 1");
        mPageLabel.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        mPageLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mPageLabel.setGravity(Gravity.CENTER);
        int pPadH = TvUiKit.dp(this, 12);
        mPageLabel.setPadding(pPadH, 0, pPadH, 0);
        mBottomBar.addView(mPageLabel);

        mNextPageBtn = TvUiKit.makeActionButton(this, ">", false);
        mNextPageBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onNextPage();
            }
        });
        mBottomBar.addView(mNextPageBtn);

        root.addView(mBottomBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        updatePaginationUI();
    }

    private void setLiveButtonEnabled(boolean enabled) {
        mLiveBtn.setEnabled(enabled);
        mLiveBtn.setFocusable(enabled);
        mLiveBtn.setAlpha(enabled ? 1.0f : 0.42f);
    }

    // ==================== Config & Data Loading ====================

    private void autoLoadLastSubscription() {
        List<String> urls = TVBoxSourceManager.getInstance(this).getActiveSubscriptionUrls();
        if (urls.size() > 1) {
            loadAggregatedConfigsFromUrls(urls);
        } else if (urls.size() == 1) {
            loadConfigFromUrl(urls.get(0), false, false);
        } else {
            resetToEmptySourceState();
        }
    }

    private void setTopBarActionsVisible(boolean visible) {
        int v = visible ? View.VISIBLE : View.GONE;
        if (mSiteBtn != null) mSiteBtn.setVisibility(v);
        if (mSearchBox != null) mSearchBox.setVisibility(v);
        if (mLiveBtn != null) mLiveBtn.setVisibility(v);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LIBRARY && resultCode == RESULT_OK && data != null) {
            String action = data.getStringExtra(TvLibraryActivity.EXTRA_RESULT_ACTION);
            if (TvLibraryActivity.ACTION_LOAD_SOURCE.equals(action)) {
                String url = data.getStringExtra(TvLibraryActivity.EXTRA_RESULT_URL);
                boolean append = data.getBooleanExtra(TvLibraryActivity.EXTRA_RESULT_APPEND, true);
                if (!TextUtils.isEmpty(url)) {
                    loadConfigFromUrl(url, false, append);
                }
            } else if (TvLibraryActivity.ACTION_ACTIVE_CHANGED.equals(action)) {
                List<String> remaining = TVBoxSourceManager.getInstance(this).getActiveSubscriptionUrls();
                if (remaining.isEmpty()) {
                    resetToEmptySourceState();
                } else {
                    autoLoadLastSubscription();
                }
            }
        }
    }

    private void clearDisplayedContent() {
        cancelPendingCategoryLoad();
        mSelectedCategoryId = null;
        mActiveSearchKeyword = null;
        if (mSearchEdit != null) {
            mSearchEdit.setText("");
        }
        mCurrentPage = 1;
        mTotalPages = 1;
        mCategories.clear();
        mVodItems.clear();
        rebuildCategoryButtons();
        mPosterAdapter.notifyDataSetChanged();
        updatePaginationUI();
    }

    private void resetToEmptySourceState() {
        mCurrentMultiRepos.clear();
        mRepoBtn.setVisibility(View.GONE);
        mSiteBtn.setText("站点：无可用站点 ▾");
        setLiveButtonEnabled(false);
        setTopBarActionsVisible(false);
        clearDisplayedContent();
        String serverUrl = AuraConfigHttpServer.getInstance(this).getServerUrl();
        mBottomBar.setVisibility(View.GONE);
        showEmptyState(
                "尚未导入 JSON 影视源",
                "支持 TVBox 单仓/多仓 JSON、直播 (lives)、苹果 CMS 及 M3U · 手机访问 " + serverUrl + " 可扫码配置",
                true
        );
        mEmptyCtaBtn.requestFocus();
    }

    private void showEmptyState(String title, String sub, boolean showConfigCta) {
        mEmptyTitleLabel.setText(title);
        mEmptySubLabel.setText(sub);
        if (mEmptyActionRow != null) {
            mEmptyActionRow.setVisibility(showConfigCta ? View.VISIBLE : View.GONE);
        }
        mEmptyStateView.setVisibility(View.VISIBLE);
        if (mPosterGrid != null) {
            mPosterGrid.setVisibility(View.GONE);
        }
        updateTopBarDownFocus();
    }

    private void hideEmptyState() {
        mEmptyStateView.setVisibility(View.GONE);
        if (mPosterGrid != null) {
            mPosterGrid.setVisibility(View.VISIBLE);
        }
        updateTopBarDownFocus();
    }

    private void updateTopBarDownFocus() {
        boolean routeToEmptyCta = mEmptyStateView != null
                && mEmptyStateView.getVisibility() == View.VISIBLE
                && mEmptyActionRow != null
                && mEmptyActionRow.getVisibility() == View.VISIBLE
                && (mCategoryScroll == null || mCategoryScroll.getVisibility() != View.VISIBLE)
                && mEmptyCtaBtn != null;
        int downId = routeToEmptyCta ? mEmptyCtaBtn.getId() : View.NO_ID;
        View[] topControls = new View[]{mLibraryBtn, mRepoBtn, mSiteBtn, mSearchEdit, mSearchIcon, mLiveBtn};
        for (View v : topControls) {
            if (v != null) {
                v.setNextFocusDownId(downId);
            }
        }
    }

    private void applyLoadedConfig(TVBoxConfig config, boolean isSubRepo, boolean append, Site previousSite) {
        if (config.isMultiRepo() && !isSubRepo) {
            mCurrentMultiRepos = new ArrayList<>(config.repos);
            mCurrentRepoIndex = 0;
            if (!mCurrentMultiRepos.isEmpty()) {
                RepoItem firstRepo = mCurrentMultiRepos.get(0);
                mRepoBtn.setText("仓库：" + firstRepo.name + " ▾");
                mRepoBtn.setVisibility(View.VISIBLE);
                loadConfigFromUrl(firstRepo.url, true, append);
            }
            return;
        }

        if (!isSubRepo && !append) {
            mCurrentMultiRepos.clear();
            mRepoBtn.setVisibility(View.GONE);
        }

        Site activeSite = TVBoxSourceManager.getInstance(this).getCurrentSite();
        updateSiteButtonLabel(config, activeSite);

        setTopBarActionsVisible(true);
        setLiveButtonEnabled(config.lives != null && !config.lives.isEmpty());

        if (activeSite != null) {
            if (append && activeSite == previousSite && !mVodItems.isEmpty()) {
                mBottomBar.setVisibility(View.VISIBLE);
                mStatusLabel.setText(String.format(
                        "已追加源 · 共 %d 个站点 · %d 个直播源",
                        config.sites.size(),
                        config.lives.size()
                ));
            } else {
                loadHomeForSite(activeSite);
            }
        } else if (config.lives != null && !config.lives.isEmpty()) {
            clearDisplayedContent();
            mBottomBar.setVisibility(View.VISIBLE);
            mStatusLabel.setText("已加载 " + config.lives.size() + " 个直播源，可点击右上角「直播」播放");
            showEmptyState("已加载直播源", "点击右上角「● 直播」按钮即可展开全部频道播放，或继续追加点播 JSON 源", true);
            mLiveBtn.requestFocus();
        } else {
            clearDisplayedContent();
            mBottomBar.setVisibility(View.VISIBLE);
            mStatusLabel.setText("配置已加载，但未找到可解析站点");
            showEmptyState("无可用站点", "当前配置未包含可解析的点播站点，请重新配置或追加其他 JSON 源", true);
        }
    }

    private void updateSiteButtonLabel(TVBoxConfig config, Site activeSite) {
        if (config == null || config.sites.isEmpty() || activeSite == null) {
            mSiteBtn.setText("站点：无可用站点 ▾");
            return;
        }
        String suffix = config.sites.size() > 1 ? (" (" + config.sites.size() + ") ▾") : " ▾";
        mSiteBtn.setText("站点：" + activeSite.name + suffix);
    }

    private void loadAggregatedConfigsFromUrls(List<String> urls) {
        cancelPendingCategoryLoad();
        final int token = ++mRequestToken;
        mLoadingConfig = true;
        mLoadingHome = false;
        setLoading(true, "正在恢复 " + urls.size() + " 个已汇集影视源…");
        TVBoxSourceManager.getInstance(this).loadConfigsFromUrlStrings(urls, new TVBoxSourceManager.ConfigCallback() {
            @Override
            public void onResult(TVBoxConfig config, Exception error) {
                if (mRequestToken != token) return;
                mLoadingConfig = false;
                setLoading(false, null);
                if (error != null || config == null) {
                    String msg = error != null && !TextUtils.isEmpty(error.getMessage()) ? error.getMessage() : "未知错误";
                    mBottomBar.setVisibility(View.VISIBLE);
                    mStatusLabel.setText("加载失败：" + msg);
                    if (mVodItems.isEmpty()) {
                        showEmptyState("源加载失败", msg, true);
                    } else {
                        hideEmptyState();
                    }
                    return;
                }
                applyLoadedConfig(config, false, false, null);
            }
        });
    }

    private void loadConfigFromUrl(final String urlString, final boolean isSubRepo, final boolean append) {
        cancelPendingCategoryLoad();
        final int token = ++mRequestToken;
        final Site previousSite = TVBoxSourceManager.getInstance(this).getCurrentSite();
        mLoadingConfig = true;
        mLoadingHome = false;
        setLoading(true, (append ? "正在追加源：" : "正在加载源：") + urlString);
        TVBoxSourceManager.getInstance(this).loadConfigFromUrlString(urlString, append, new TVBoxSourceManager.ConfigCallback() {
            @Override
            public void onResult(TVBoxConfig config, Exception error) {
                if (mRequestToken != token) return;
                mLoadingConfig = false;
                setLoading(false, null);
                if (error != null || config == null) {
                    String msg = error != null && !TextUtils.isEmpty(error.getMessage()) ? error.getMessage() : "请检查网络或 JSON 格式";
                    mBottomBar.setVisibility(View.VISIBLE);
                    mStatusLabel.setText("加载失败：" + msg);
                    if (mVodItems.isEmpty()) {
                        showEmptyState("源加载失败", msg, true);
                    } else {
                        hideEmptyState();
                    }
                    return;
                }
                applyLoadedConfig(config, isSubRepo, append, previousSite);
            }
        });
    }

    private void loadHomeForSite(final Site site) {
        cancelPendingCategoryLoad();
        final int token = ++mRequestToken;
        mLoadingHome = true;
        mSelectedCategoryId = null;
        mActiveSearchKeyword = null;
        mSearchEdit.setText("");
        mCurrentPage = 1;
        mTotalPages = 1;
        mCategories.clear();
        mVodItems.clear();
        rebuildCategoryButtons();
        mPosterAdapter.notifyDataSetChanged();
        updatePaginationUI();

        setLoading(true, "正在加载「" + site.name + "」首页…");
        TVBoxSourceManager.getInstance(this).fetchHomeForSite(site, new TVBoxSourceManager.HomeCallback() {
            @Override
            public void onResult(List<Category> categories, List<VodItem> vods, Exception error) {
                if (mRequestToken != token) return;
                mLoadingHome = false;
                setLoading(false, null);

                mCategories = categories != null ? new ArrayList<>(categories) : new ArrayList<Category>();
                mVodItems = vods != null ? new ArrayList<>(vods) : new ArrayList<VodItem>();
                rebuildCategoryButtons();
                // Apply any text entered while the site was loading.
                if (!TextUtils.isEmpty(mSearchEdit.getText().toString().trim())) {
                    mBottomBar.setVisibility(View.VISIBLE);
                    updateSearch();
                    return;
                }
                mPosterAdapter.notifyDataSetChanged();
                updatePaginationUI();

                if (error != null && mVodItems.isEmpty()) {
                    String errMsg = !TextUtils.isEmpty(error.getMessage()) ? error.getMessage() : "站点暂不可用";
                    mBottomBar.setVisibility(View.VISIBLE);
                    mStatusLabel.setText(errMsg);
                    showEmptyState(site.name, errMsg, false);
                } else {
                    mBottomBar.setVisibility(View.VISIBLE);
                    mStatusLabel.setText("当前站点：" + site.name + " · 共 " + mVodItems.size() + " 部影片");
                    if (mVodItems.isEmpty()) {
                        showEmptyState(site.name, "该分类暂无影片，可尝试点击上方其他频道", false);
                    } else {
                        hideEmptyState();
                        mPosterGrid.post(new Runnable() {
                            @Override
                            public void run() {
                                if (token != mRequestToken || mSearchEdit.hasFocus() || mSearchIcon.hasFocus() || mCategoryContainer.hasFocus()) return;
                                View first = mPosterGrid.getChildAt(0);
                                if (first != null) {
                                    first.requestFocus();
                                }
                            }
                        });
                    }
                }
            }
        });
    }

    private void loadCurrentPage() {
        final Site site = TVBoxSourceManager.getInstance(this).getCurrentSite();
        if (site == null || mLoadingConfig) return;

        final int token = ++mRequestToken;
        final String categoryId = mSelectedCategoryId;

        if (!TextUtils.isEmpty(mActiveSearchKeyword)) {
            mVodItems.clear();
            mPosterAdapter.notifyDataSetChanged();
            setLoading(true, "正在「" + site.name + "」搜索「" + mActiveSearchKeyword + "」…");
            TVBoxSourceManager.getInstance(this).searchKeyword(
                    mActiveSearchKeyword,
                    site,
                    mCurrentPage,
                    new TVBoxSourceManager.VodListCallback() {
                        @Override
                        public void onResult(List<VodItem> vods, int pageCount, Exception error) {
                            if (mRequestToken != token) return;
                            setLoading(false, null);
                            mVodItems = vods != null ? new ArrayList<>(vods) : new ArrayList<VodItem>();
                            mTotalPages = Math.max(1, pageCount);
                            mPosterAdapter.notifyDataSetChanged();
                            updatePaginationUI();
                            mStatusLabel.setText("搜索「" + mActiveSearchKeyword + "」· 找到 " + mVodItems.size() + " 条结果");
                            if (mVodItems.isEmpty()) {
                                showEmptyState("未找到相关内容", "可以尝试切换顶部站点或更换关键词", false);
                            } else {
                                hideEmptyState();
                            }
                        }
                    }
            );
        } else {
            setLoading(true, "正在加载「" + site.name + "」第 " + mCurrentPage + " 页…", CATEGORY_LOADING_SPINNER_DELAY_MS);
            TVBoxSourceManager.getInstance(this).fetchCategory(
                    categoryId,
                    site,
                    mCurrentPage,
                    new TVBoxSourceManager.VodListCallback() {
                        @Override
                        public void onResult(List<VodItem> vods, int pageCount, Exception error) {
                            if (mRequestToken != token) return;
                            setLoading(false, null);
                            mVodItems = vods != null ? new ArrayList<>(vods) : new ArrayList<VodItem>();
                            mTotalPages = Math.max(1, pageCount);
                            mPosterAdapter.notifyDataSetChanged();
                            if (!mVodItems.isEmpty()) {
                                mPosterGrid.scrollToPosition(0);
                            }
                            updatePaginationUI();
                            mStatusLabel.setText(error != null
                                    ? (site.name + " · 频道加载失败")
                                    : ("当前站点：" + site.name + " · 本页 " + mVodItems.size() + " 部"));
                            if (mVodItems.isEmpty()) {
                                showEmptyState(
                                        site.name,
                                        error != null && !TextUtils.isEmpty(error.getMessage())
                                                ? error.getMessage()
                                                : "当前频道暂无影片",
                                        false
                                );
                            } else {
                                hideEmptyState();
                            }
                        }
                    }
            );
        }
    }

    // ==================== Category Bar ====================

    private void rebuildCategoryButtons() {
        mCategoryContainer.removeAllViews();
        mCategoryButtons.clear();

        // Hide category bar completely when switching sources / empty (matches our macOS fix!)
        if (mCategories.isEmpty() && mVodItems.isEmpty()) {
            mCategoryScroll.setVisibility(View.GONE);
            updateTopBarDownFocus();
            return;
        }
        mCategoryScroll.setVisibility(View.VISIBLE);

        addCategoryButton(0, "", "推荐");
        for (int i = 0; i < mCategories.size(); i++) {
            Category c = mCategories.get(i);
            addCategoryButton(i + 1, c.typeId, c.typeName);
        }
        updateCategoryHighlight();
        updateTopBarDownFocus();
    }

    private void cancelPendingCategoryLoad() {
        if (mHasPendingCategoryLoad) {
            mHandler.removeCallbacks(mPendingCategoryLoadRunnable);
            mHasPendingCategoryLoad = false;
        }
    }

    private void scheduleCategoryLoad() {
        cancelPendingCategoryLoad();
        mHasPendingCategoryLoad = true;
        mHandler.postDelayed(mPendingCategoryLoadRunnable, CATEGORY_FOCUS_LOAD_DELAY_MS);
    }

    private void onCategoryFocused(String typeId) {
        if (mLoadingConfig || mLoadingHome || !TextUtils.isEmpty(mActiveSearchKeyword)) return;
        String normalized = TextUtils.isEmpty(typeId) ? null : typeId;
        if (TextUtils.equals(normalized, mSelectedCategoryId)) return;
        mSelectedCategoryId = normalized;
        mCurrentPage = 1;
        mTotalPages = 1;
        updatePaginationUI();
        updateCategoryHighlight();
        scheduleCategoryLoad();
    }

    private void onCategoryClicked(String typeId) {
        if (mLoadingConfig || mLoadingHome) return;
        cancelPendingCategoryLoad();
        mActiveSearchKeyword = null;
        if (mSearchEdit.length() > 0) {
            mSearchEdit.setText("");
        }
        mCurrentPage = 1;
        mTotalPages = 1;
        updatePaginationUI();
        mSelectedCategoryId = TextUtils.isEmpty(typeId) ? null : typeId;
        updateCategoryHighlight();
        loadCurrentPage();
    }

    private void addCategoryButton(final int tagIndex, final String typeId, String name) {
        TextView btn = new TextView(this);
        btn.setText(name);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        int padH = TvUiKit.dp(this, 14);
        int padV = TvUiKit.dp(this, 5);
        btn.setPadding(padH, padV, padH, padV);
        btn.setTag(tagIndex);
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onCategoryClicked(typeId);
            }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (tagIndex > 0) {
            lp.leftMargin = TvUiKit.dp(this, 8);
        }
        mCategoryContainer.addView(btn, lp);
        mCategoryButtons.add(btn);
    }

    private void updateCategoryHighlight() {
        boolean isSearching = !TextUtils.isEmpty(mActiveSearchKeyword);
        for (int i = 0; i < mCategoryButtons.size(); i++) {
            TextView btn = mCategoryButtons.get(i);
            final String typeId = (i == 0) ? "" : ((i - 1) < mCategories.size() ? mCategories.get(i - 1).typeId : "");
            boolean isSelected = false;
            if (!isSearching) {
                if (i == 0 && TextUtils.isEmpty(mSelectedCategoryId)) {
                    isSelected = true;
                } else if (i > 0 && (i - 1) < mCategories.size()) {
                    isSelected = mCategories.get(i - 1).typeId.equals(mSelectedCategoryId);
                }
            }
            btn.setTextColor(isSelected ? Color.WHITE : TvUiKit.COLOR_TEXT_SECONDARY);
            btn.setTypeface(isSelected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            TvUiKit.bindTvFocusStyle(
                    btn,
                    isSelected ? TvUiKit.COLOR_ACCENT : Color.parseColor("#1E2330"),
                    isSelected ? Color.parseColor("#2494FF") : Color.parseColor("#2B3245"),
                    isSelected ? TvUiKit.COLOR_ACCENT_BRIGHT : Color.parseColor("#2C3446"),
                    Color.WHITE,
                    14f,
                    1.05f,
                    new Runnable() {
                        @Override
                        public void run() {
                            onCategoryFocused(typeId);
                        }
                    }
            );
        }
    }

    // ==================== Actions & Dialogs ====================

    private void openSearch() {
        if (!mSearchBox.isShown() || mLoadingConfig) return;
        mSearchEdit.setVisibility(View.VISIBLE);
        if (!mSearchEdit.requestFocus()) {
            mSearchEdit.setVisibility(View.GONE);
            return;
        }
        mSearchIcon.setVisibility(View.GONE);
        mSearchEdit.setSelection(mSearchEdit.length());
        mSearchEdit.post(() -> {
            if (!mSearchEdit.hasFocus()) return;
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(mSearchEdit, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void closeSearch() {
        mSearchIcon.setVisibility(View.VISIBLE);
        // The focus listener also handles leaving the field with the D-pad.
        if (!mSearchIcon.requestFocus()) mSearchEdit.clearFocus();
    }

    private void updateSearch() {
        if (mLoadingConfig || mLoadingHome) return;
        cancelPendingCategoryLoad();
        String kw = mSearchEdit.getText().toString().trim();
        String keyword = kw.isEmpty() ? null : kw;
        if (TextUtils.equals(keyword, mActiveSearchKeyword)) return;
        mActiveSearchKeyword = keyword;
        mTotalPages = 1;
        mCurrentPage = 1;
        updatePaginationUI();
        updateCategoryHighlight();
        loadCurrentPage();
    }

    private void openConfigDialog() {
        mActiveConfigDialog = new SourceConfigDialog(this, new SourceConfigDialog.Listener() {
            @Override
            public void onLoadSource(String urlOrPath, boolean append) {
                loadConfigFromUrl(urlOrPath, false, append);
            }

            @Override
            public void onActiveSourcesChanged() {
                List<String> remaining = TVBoxSourceManager.getInstance(SourceHubTvActivity.this).getActiveSubscriptionUrls();
                if (remaining.isEmpty()) {
                    resetToEmptySourceState();
                } else {
                    autoLoadLastSubscription();
                }
            }
        });
        mActiveConfigDialog.show();
    }

    private void onLiveClicked() {
        TVBoxConfig cfg = TVBoxSourceManager.getInstance(this).getCurrentConfig();
        if (cfg == null || cfg.lives == null || cfg.lives.isEmpty()) {
            return;
        }
        if (cfg.lives.size() == 1) {
            openLiveSourceUrl(cfg.lives.get(0).url, cfg.lives.get(0).name);
            return;
        }

        // Multiple live sources: show TV picker dialog
        final Dialog dlg = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER);
        wrap.setBackgroundColor(Color.parseColor("#B0000000"));
        int padH = TvUiKit.dp(this, 200);
        wrap.setPadding(padH, TvUiKit.dp(this, 80), padH, TvUiKit.dp(this, 80));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setBackground(TvUiKit.roundedRect(
                TvUiKit.COLOR_BG_CARD,
                TvUiKit.dp(this, 12),
                Color.parseColor("#354056"),
                TvUiKit.dp(this, 1.5f)
        ));
        int inner = TvUiKit.dp(this, 18);
        card.setPadding(inner, inner, inner, inner);

        TextView title = new TextView(this);
        title.setText("选择直播源");
        title.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(title);

        ScrollView scroll = new ScrollView(this);
        scroll.setFocusable(false);
        scroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        int listPadH = TvUiKit.dp(this, 10);
        int listPadV = TvUiKit.dp(this, 4);
        list.setPadding(listPadH, listPadV, listPadH, listPadV);
        TextView firstBtn = null;
        for (final LiveSource live : cfg.lives) {
            TextView btn = TvUiKit.makeActionButton(this, "●  " + live.name + "  (" + live.url + ")", false);
            btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            btn.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = TvUiKit.dp(this, 8);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dlg.dismiss();
                    openLiveSourceUrl(live.url, live.name);
                }
            });
            list.addView(btn, lp);
            if (firstBtn == null) {
                firstBtn = btn;
            }
        }
        scroll.addView(list);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = TvUiKit.dp(this, 10);
        card.addView(scroll, sLp);

        wrap.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.setContentView(wrap);
        dlg.show();
        if (firstBtn != null) {
            firstBtn.requestFocus();
        }
    }

    /**
     * Propagates isLive = true strictly from the Source Hub Live entry (matching macOS onOpenLive).
     */
    private void openLiveSourceUrl(final String liveUrl, final String liveName) {
        if (TextUtils.isEmpty(liveUrl)) return;
        if (M3UParser.isM3UUrl(liveUrl)) {
            setLoading(true, "正在解析直播列表：" + (!TextUtils.isEmpty(liveName) ? liveName : liveUrl));
            M3UParser.parseM3UUrl(this, liveUrl, true, new M3UParser.Callback() {
                @Override
                public void onResult(List<PlaylistItemMeta> items, Exception error) {
                    setLoading(false, "就绪");
                    if (items != null && !items.isEmpty()) {
                        AuraTvLivePlayerActivity.launchWithLiveList(SourceHubTvActivity.this, items, -1);
                    } else {
                        List<PlaylistItemMeta> fallback = new ArrayList<>();
                        fallback.add(new PlaylistItemMeta(liveUrl, !TextUtils.isEmpty(liveName) ? liveName : "直播", "", "直播", true));
                        AuraTvLivePlayerActivity.launchWithLiveList(SourceHubTvActivity.this, fallback, 0);
                    }
                }
            });
        } else {
            List<PlaylistItemMeta> single = new ArrayList<>();
            single.add(new PlaylistItemMeta(liveUrl, !TextUtils.isEmpty(liveName) ? liveName : "直播", "", "直播", true));
            AuraTvLivePlayerActivity.launchWithLiveList(this, single, 0);
        }
    }

    private void showSiteSelectorDialog() {
        final TVBoxConfig cfg = TVBoxSourceManager.getInstance(this).getCurrentConfig();
        if (cfg == null || cfg.sites == null || cfg.sites.isEmpty()) {
            Toast.makeText(this, "当前暂无可切换站点", Toast.LENGTH_SHORT).show();
            return;
        }

        final Dialog dlg = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER);
        wrap.setBackgroundColor(Color.parseColor("#B4000000"));
        int padH = TvUiKit.dp(this, 240);
        wrap.setPadding(padH, TvUiKit.dp(this, 48), padH, TvUiKit.dp(this, 48));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setBackground(TvUiKit.roundedRect(
                TvUiKit.COLOR_BG_CARD,
                TvUiKit.dp(this, 12),
                Color.parseColor("#354056"),
                TvUiKit.dp(this, 1.5f)
        ));
        int inner = TvUiKit.dp(this, 18);
        card.setPadding(inner, inner, inner, inner);

        TextView title = new TextView(this);
        title.setText("切换采集站点（共 " + cfg.sites.size() + " 个）");
        title.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(title);

        ScrollView scroll = new ScrollView(this);
        scroll.setFocusable(false);
        scroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        int listPadH = TvUiKit.dp(this, 10);
        int listPadV = TvUiKit.dp(this, 4);
        list.setPadding(listPadH, listPadV, listPadH, listPadV);
        Site currentSite = TVBoxSourceManager.getInstance(this).getCurrentSite();
        TextView focusTarget = null;

        for (final Site s : cfg.sites) {
            boolean isCurrent = (s == currentSite);
            String label = (isCurrent ? "✓  " : "") + s.name + (s.isJsonSupported() ? "" : " (非JSON)");
            TextView btn = TvUiKit.makeActionButton(this, label, isCurrent);
            btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            btn.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = TvUiKit.dp(this, 7);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dlg.dismiss();
                    TVBoxSourceManager.getInstance(SourceHubTvActivity.this).selectSite(s);
                    updateSiteButtonLabel(cfg, s);
                    loadHomeForSite(s);
                }
            });
            list.addView(btn, lp);
            if (isCurrent || focusTarget == null) {
                focusTarget = btn;
            }
        }
        scroll.addView(list);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        sLp.topMargin = TvUiKit.dp(this, 10);
        card.addView(scroll, sLp);

        wrap.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dlg.setContentView(wrap);
        dlg.show();
        if (focusTarget != null) {
            focusTarget.requestFocus();
        }
    }

    private void showRepoSelectorDialog() {
        if (mCurrentMultiRepos.isEmpty()) return;
        final Dialog dlg = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER);
        wrap.setBackgroundColor(Color.parseColor("#B4000000"));
        int padH = TvUiKit.dp(this, 260);
        wrap.setPadding(padH, TvUiKit.dp(this, 60), padH, TvUiKit.dp(this, 60));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setBackground(TvUiKit.roundedRect(
                TvUiKit.COLOR_BG_CARD,
                TvUiKit.dp(this, 12),
                Color.parseColor("#354056"),
                TvUiKit.dp(this, 1.5f)
        ));
        int inner = TvUiKit.dp(this, 18);
        card.setPadding(inner, inner, inner, inner);

        TextView title = new TextView(this);
        title.setText("切换子仓库");
        title.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(title);

        ScrollView scroll = new ScrollView(this);
        scroll.setFocusable(false);
        scroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        int listPadH = TvUiKit.dp(this, 10);
        int listPadV = TvUiKit.dp(this, 4);
        list.setPadding(listPadH, listPadV, listPadH, listPadV);
        TextView focusTarget = null;
        for (int i = 0; i < mCurrentMultiRepos.size(); i++) {
            final int idx = i;
            final RepoItem repo = mCurrentMultiRepos.get(i);
            boolean isCurrent = (i == mCurrentRepoIndex);
            TextView btn = TvUiKit.makeActionButton(this, (isCurrent ? "✓  " : "") + repo.name, isCurrent);
            btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            btn.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = TvUiKit.dp(this, 7);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dlg.dismiss();
                    mCurrentRepoIndex = idx;
                    mRepoBtn.setText("仓库：" + repo.name + " ▾");
                    loadConfigFromUrl(repo.url, true, false);
                }
            });
            list.addView(btn, lp);
            if (isCurrent || focusTarget == null) {
                focusTarget = btn;
            }
        }
        scroll.addView(list);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        sLp.topMargin = TvUiKit.dp(this, 10);
        card.addView(scroll, sLp);

        wrap.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dlg.setContentView(wrap);
        dlg.show();
        if (focusTarget != null) {
            focusTarget.requestFocus();
        }
    }

    private void openDetailForVodItem(VodItem vod) {
        final Site site = TVBoxSourceManager.getInstance(this).getCurrentSite();
        if (site == null || mLoadingConfig) return;

        VodDetailDialog detailDlg = new VodDetailDialog(this, vod, site, new VodDetailDialog.OnPlayEpisodeListener() {
            @Override
            public void onPlayEpisode(final VodItem vodItem, final PlaySource playSource, final int episodeIndex) {
                TvVodEpisode.play(SourceHubTvActivity.this, vodItem, site, playSource, episodeIndex);
            }
        });
        detailDlg.show();
    }

    // ==================== Pagination & Loading UI ====================

    private void onPrevPage() {
        if (!mLoadingConfig && mCurrentPage > 1) {
            mCurrentPage--;
            loadCurrentPage();
        }
    }

    private void onNextPage() {
        if (!mLoadingConfig && mCurrentPage < mTotalPages) {
            mCurrentPage++;
            loadCurrentPage();
        }
    }

    private void setLoading(boolean loading, String status) {
        setLoading(loading, status, 0);
    }

    private void setLoading(boolean loading, String status, int spinnerDelayMs) {
        mHandler.removeCallbacks(mShowLoadingSpinnerRunnable);
        mIsLoading = loading;
        if (loading) {
            if (spinnerDelayMs > 0) {
                mLoadingSpinner.setVisibility(View.GONE);
                mHandler.postDelayed(mShowLoadingSpinnerRunnable, spinnerDelayMs);
            } else {
                hideEmptyState();
                mLoadingSpinner.setVisibility(View.VISIBLE);
            }
            if (!TextUtils.isEmpty(status)) {
                mStatusLabel.setText(status);
            }
        } else {
            mLoadingSpinner.setVisibility(View.GONE);
            if (!TextUtils.isEmpty(status)) {
                mStatusLabel.setText(status);
            }
        }
    }

    private void updatePaginationUI() {
        mPageLabel.setText(mCurrentPage + " / " + Math.max(1, mTotalPages));
        boolean hasPrev = mCurrentPage > 1;
        boolean hasNext = mCurrentPage < mTotalPages;
        mPrevPageBtn.setEnabled(hasPrev);
        mPrevPageBtn.setFocusable(hasPrev);
        mPrevPageBtn.setAlpha(hasPrev ? 1.0f : 0.4f);

        mNextPageBtn.setEnabled(hasNext);
        mNextPageBtn.setFocusable(hasNext);
        mNextPageBtn.setAlpha(hasNext ? 1.0f : 0.4f);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            openConfigDialog();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_SEARCH) {
            openSearch();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (mSearchEdit.hasFocus()) {
                closeSearch();
                return true;
            }
            if (!TextUtils.isEmpty(mActiveSearchKeyword) || !TextUtils.isEmpty(mSelectedCategoryId)) {
                cancelPendingCategoryLoad();
                mActiveSearchKeyword = null;
                mSelectedCategoryId = null;
                mSearchEdit.setText("");
                mCurrentPage = 1;
                updateCategoryHighlight();
                Site site = TVBoxSourceManager.getInstance(this).getCurrentSite();
                if (site != null) {
                    loadHomeForSite(site);
                    return true;
                }
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    // ==================== Poster Grid Adapter (1:1 port of MRSourceHubPosterItem) ====================

    private class PosterAdapter extends RecyclerView.Adapter<PosterAdapter.PosterVH> {

        @NonNull
        @Override
        public PosterVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            final Context ctx = parent.getContext();
            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            int m = TvUiKit.dp(ctx, 7);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, TvUiKit.dp(ctx, 224));
            lp.setMargins(m, m, m, m);
            card.setLayoutParams(lp);
            int pad = TvUiKit.dp(ctx, 3);
            card.setPadding(pad, pad, pad, TvUiKit.dp(ctx, 7));

            // Poster area
            FrameLayout posterBox = new FrameLayout(ctx);
            posterBox.setBackground(TvUiKit.roundedRect(
                    Color.parseColor("#212636"),
                    TvUiKit.dp(ctx, 9),
                    0,
                    0
            ));

            TextView placeholderMonogram = new TextView(ctx);
            placeholderMonogram.setTextColor(Color.parseColor("#4D5975"));
            placeholderMonogram.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
            placeholderMonogram.setTypeface(Typeface.DEFAULT_BOLD);
            placeholderMonogram.setGravity(Gravity.CENTER);
            posterBox.addView(placeholderMonogram, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            ImageView posterImg = new ImageView(ctx);
            posterImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            posterBox.addView(posterImg, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // Top-right remark badge
            TextView remarkBadge = new TextView(ctx);
            remarkBadge.setTextColor(Color.WHITE);
            remarkBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
            remarkBadge.setTypeface(Typeface.DEFAULT_BOLD);
            remarkBadge.setSingleLine(true);
            remarkBadge.setEllipsize(TextUtils.TruncateAt.END);
            remarkBadge.setMaxWidth(TvUiKit.dp(ctx, 110));
            remarkBadge.setPadding(TvUiKit.dp(ctx, 6), TvUiKit.dp(ctx, 2), TvUiKit.dp(ctx, 6), TvUiKit.dp(ctx, 2));
            remarkBadge.setBackground(TvUiKit.roundedRect(
                    Color.parseColor("#CC0A84FF"),
                    TvUiKit.dp(ctx, 5),
                    0,
                    0
            ));
            FrameLayout.LayoutParams rLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.END);
            rLp.topMargin = TvUiKit.dp(ctx, 6);
            rLp.rightMargin = TvUiKit.dp(ctx, 6);
            posterBox.addView(remarkBadge, rLp);

            card.addView(posterBox, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            // Title & subtitle below poster
            TextView titleTv = new TextView(ctx);
            titleTv.setTextColor(TvUiKit.COLOR_TEXT_PRIMARY);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tLp.topMargin = TvUiKit.dp(ctx, 6);
            tLp.leftMargin = TvUiKit.dp(ctx, 5);
            tLp.rightMargin = TvUiKit.dp(ctx, 5);
            card.addView(titleTv, tLp);

            TextView subTv = new TextView(ctx);
            subTv.setTextColor(TvUiKit.COLOR_TEXT_MUTED);
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.topMargin = TvUiKit.dp(ctx, 1);
            sLp.leftMargin = TvUiKit.dp(ctx, 5);
            sLp.rightMargin = TvUiKit.dp(ctx, 5);
            card.addView(subTv, sLp);

            TvUiKit.bindTvFocusStyle(
                    card,
                    Color.parseColor("#1A1E29"),
                    Color.parseColor("#252C3D"),
                    Color.parseColor("#283042"),
                    TvUiKit.COLOR_ACCENT_BRIGHT,
                    11f,
                    1.06f
            );

            return new PosterVH(card, posterImg, placeholderMonogram, remarkBadge, titleTv, subTv);
        }

        @Override
        public void onBindViewHolder(@NonNull PosterVH holder, int position) {
            final VodItem item = mVodItems.get(position);
            String title = !TextUtils.isEmpty(item.vodName) ? item.vodName : "未知影片";
            holder.titleTv.setText(title);
            holder.monogramTv.setText(title.substring(0, 1));

            List<String> subParts = new ArrayList<>();
            if (!TextUtils.isEmpty(item.typeName)) subParts.add(item.typeName);
            if (!TextUtils.isEmpty(item.vodYear)) subParts.add(item.vodYear);
            if (!TextUtils.isEmpty(item.vodArea)) subParts.add(item.vodArea);
            holder.subTv.setText(!subParts.isEmpty() ? TextUtils.join(" · ", subParts) : "影视");

            if (!TextUtils.isEmpty(item.vodRemarks)) {
                holder.remarkBadge.setText(item.vodRemarks);
                holder.remarkBadge.setVisibility(View.VISIBLE);
            } else {
                holder.remarkBadge.setVisibility(View.GONE);
            }

            TVBoxSourceManager.getInstance(SourceHubTvActivity.this).loadImage(item.vodPic, holder.posterImg);

            holder.itemView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openDetailForVodItem(item);
                }
            });
        }

        @Override
        public int getItemCount() {
            return mVodItems.size();
        }

        class PosterVH extends RecyclerView.ViewHolder {
            final ImageView posterImg;
            final TextView monogramTv;
            final TextView remarkBadge;
            final TextView titleTv;
            final TextView subTv;

            PosterVH(View itemView,
                     ImageView posterImg,
                     TextView monogramTv,
                     TextView remarkBadge,
                     TextView titleTv,
                     TextView subTv) {
                super(itemView);
                this.posterImg = posterImg;
                this.monogramTv = monogramTv;
                this.remarkBadge = remarkBadge;
                this.titleTv = titleTv;
                this.subTv = subTv;
            }
        }
    }
}
