package com.debugly.aura.mobile;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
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

import com.debugly.aura.tv.model.TVBoxModels.Category;
import com.debugly.aura.tv.model.TVBoxModels.LiveSource;
import com.debugly.aura.tv.model.TVBoxModels.PlaylistItemMeta;
import com.debugly.aura.tv.model.TVBoxModels.RepoItem;
import com.debugly.aura.tv.model.TVBoxModels.Site;
import com.debugly.aura.tv.model.TVBoxModels.TVBoxConfig;
import com.debugly.aura.tv.model.TVBoxModels.VodItem;
import com.debugly.aura.tv.server.AuraConfigHttpServer;
import com.debugly.aura.tv.source.M3UParser;
import com.debugly.aura.tv.source.TVBoxSourceManager;
import com.debugly.aura.ui.AuraAmbientBackdrop;
import com.debugly.aura.ui.AuraFonts;
import com.debugly.aura.ui.AuraPalette;

import java.util.ArrayList;
import java.util.List;

/**
 * Dedicated mobile-first Source Hub screen.
 * Designed for touch ergonomics and seamless portrait <-> landscape switching:
 * - Adaptive 3-col (portrait) / 5-6-col (landscape) proportional 2:3 poster grid
 * - Infinite scroll pagination with footer status
 * - Expandable mobile search bar & bottom-sheet pickers for sites, repos, and live sources
 */
public class MobileSourceHubActivity extends Activity {

    static final int TAB_HOME = 0;
    static final int TAB_PROFILE = 1;

    // Header & Search
    private LinearLayout mRootLayout;
    private FrameLayout mTabPageContainer;
    private LinearLayout mHomeTabPage;
    private MobileProfilePanel mProfilePanel;
    private LinearLayout mBottomTabBar;
    private final LinearLayout[] mTabItems = new LinearLayout[2];
    private final FrameLayout[] mTabIconPills = new FrameLayout[2];
    private final MobileUiKit.PlayerIconView[] mTabIcons = new MobileUiKit.PlayerIconView[2];
    private final TextView[] mTabLabels = new TextView[2];
    private View mProfileTabBadgeDot;
    private int mActiveTab = TAB_HOME;

    private final MobileUserStore.StoreListener mUserStoreListener = new MobileUserStore.StoreListener() {
        @Override
        public void onUserStoreChanged() {
            if (mProfilePanel != null) {
                mProfilePanel.refreshData();
            }
        }
    };

    private final MobileDownloadManager.DownloadListener mDownloadListener = new MobileDownloadManager.DownloadListener() {
        @Override
        public void onDownloadsChanged() {
            updateProfileTabDownloadBadge();
            if (mProfilePanel != null) {
                mProfilePanel.refreshData();
            }
        }
    };

    private LinearLayout mHeaderContainer;
    private LinearLayout mTopBarRow;
    private TextView mBrandTitleTv;
    private View mBrandDivider;
    private TextView mRepoChip;
    private TextView mSiteChip;
    private MobileUiKit.PlayerIconView mSearchToggleBtn;
    private MobileUiKit.PlayerIconView mLiveBtn;

    private LinearLayout mSearchBarRow;
    private EditText mSearchInput;
    private TextView mSearchClearBtn;
    private TextView mSearchCancelBtn;

    // Active search banner
    private LinearLayout mSearchContextBar;
    private TextView mSearchContextLabel;

    // Category capsules
    private HorizontalScrollView mCategoryScroll;
    private LinearLayout mCategoryContainer;
    private final List<TextView> mCategoryChips = new ArrayList<>();

    // Poster grid & states
    private RecyclerView mPosterGrid;
    private GridLayoutManager mGridLayoutManager;
    private PosterAdapter mPosterAdapter;
    private ScrollView mEmptyStateScroll;
    private LinearLayout mEmptyStateView;
    private TextView mEmptyTitleLabel;
    private TextView mEmptySubLabel;
    private LinearLayout mEmptyActionRow;
    private TextView mEmptyCtaBtn;
    private ProgressBar mLoadingSpinner;
    private TextView mLoadingStatusLabel;
    private LinearLayout mLoadingOverlay;

    // Data & State
    private List<Category> mCategories = new ArrayList<>();
    private final List<VodItem> mVodItems = new ArrayList<>();
    private List<RepoItem> mCurrentMultiRepos = new ArrayList<>();
    private int mCurrentRepoIndex = 0;
    private String mSelectedCategoryId = null;
    private String mActiveSearchKeyword = null;
    private int mCurrentPage = 1;
    private int mTotalPages = 1;
    private static final long LIVE_SEARCH_DEBOUNCE_MS = 280L;

    private final Handler mSearchHandler = new Handler(Looper.getMainLooper());
    private Runnable mLiveSearchRunnable;
    private int mRequestToken = 0;
    private boolean mLoadingConfig = false;
    private boolean mLoadingHome = false;
    private boolean mLoadingMore = false;
    private boolean mLoadMoreFailed = false;
    private int mCurrentSpanCount = 3;
    private int mPosterHeightPx = 0;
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
        mInsetBottom = MobileUiKit.getNavBarHeight(this);

        computeGridMetrics();
        setupUI();
        applyAdaptiveLayoutMetrics();
        MobileUserStore.getInstance(this).addListener(mUserStoreListener);
        MobileDownloadManager.getInstance(this).addListener(mDownloadListener);
        updateProfileTabDownloadBadge();
        handleNavigationIntent(getIntent());
        startConfigServer();
        autoLoadLastSubscription();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleNavigationIntent(intent);
    }

    private void handleNavigationIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        int targetTab = intent.getIntExtra(MobileDownloadNotifier.EXTRA_OPEN_TAB, -1);
        if (targetTab == TAB_HOME || targetTab == TAB_PROFILE) {
            selectTab(targetTab);
            if (targetTab == TAB_PROFILE && mProfilePanel != null) {
                int targetSection = intent.getIntExtra(MobileDownloadNotifier.EXTRA_PROFILE_SECTION, -1);
                if (targetSection >= MobileProfilePanel.SECTION_HISTORY
                        && targetSection <= MobileProfilePanel.SECTION_DOWNLOADS) {
                    mProfilePanel.setActiveSection(targetSection);
                }
            }
            intent.removeExtra(MobileDownloadNotifier.EXTRA_OPEN_TAB);
            intent.removeExtra(MobileDownloadNotifier.EXTRA_PROFILE_SECTION);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateProfileTabDownloadBadge();
        if (mProfilePanel != null) {
            mProfilePanel.refreshData();
        }
    }

    @Override
    protected void onDestroy() {
        mSearchHandler.removeCallbacksAndMessages(null);
        MobileUserStore.getInstance(this).removeListener(mUserStoreListener);
        MobileDownloadManager.getInstance(this).removeListener(mDownloadListener);
        AuraConfigHttpServer.getInstance(this).setListener(null);
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        MobileUiKit.setupTranslucentBackdropBars(this);
        computeGridMetrics();
        applyAdaptiveLayoutMetrics();
        if (mRootLayout != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            mRootLayout.requestApplyInsets();
        }
    }

    private void computeGridMetrics() {
        int widthDp = MobileUiKit.screenWidthDp(this);
        boolean land = MobileUiKit.isLandscape(this);
        if (land) {
            mCurrentSpanCount = Math.max(5, Math.min(7, widthDp / 132));
        } else {
            mCurrentSpanCount = widthDp >= 600 ? 4 : 3;
        }
        int horizontalPadPx = MobileUiKit.dp(this, 20) + mInsetLeft + mInsetRight;
        int itemGapPx = MobileUiKit.dp(this, 10) * mCurrentSpanCount;
        int colWidth = Math.max(MobileUiKit.dp(this, 90),
                (MobileUiKit.screenWidthPx(this) - horizontalPadPx - itemGapPx) / mCurrentSpanCount);
        // Classic 2:3 movie poster aspect ratio
        mPosterHeightPx = (int) (colWidth * 1.46f);
    }

    private void applyAdaptiveLayoutMetrics() {
        boolean land = MobileUiKit.isLandscape(this);
        if (mHeaderContainer != null) {
            int padH = MobileUiKit.dp(this, land ? 16 : 14);
            int padTop = MobileUiKit.dp(this, land ? 6 : 10);
            int padBottom = MobileUiKit.dp(this, land ? 6 : 8);
            mHeaderContainer.setPadding(
                    mInsetLeft + padH,
                    mInsetTop + padTop,
                    mInsetRight + padH,
                    padBottom
            );
        }
        if (mCategoryScroll != null) {
            int catPadH = MobileUiKit.dp(this, 12);
            mCategoryScroll.setPadding(
                    mInsetLeft + catPadH,
                    MobileUiKit.dp(this, 6),
                    mInsetRight + catPadH,
                    MobileUiKit.dp(this, 8)
            );
        }
        if (mSearchContextBar != null) {
            int ctxPadH = MobileUiKit.dp(this, 14);
            mSearchContextBar.setPadding(
                    mInsetLeft + ctxPadH,
                    MobileUiKit.dp(this, 8),
                    mInsetRight + ctxPadH,
                    MobileUiKit.dp(this, 8)
            );
        }
        if (mPosterGrid != null) {
            int gridPadH = MobileUiKit.dp(this, 10);
            mPosterGrid.setPadding(
                    mInsetLeft + gridPadH,
                    MobileUiKit.dp(this, 10),
                    mInsetRight + gridPadH,
                    MobileUiKit.dp(this, 16)
            );
        }
        if (mProfilePanel != null) {
            mProfilePanel.applyInsetsAndOrientation(mInsetLeft, mInsetTop, mInsetRight);
        }
        if (mBottomTabBar != null) {
            mBottomTabBar.setPadding(
                    mInsetLeft + MobileUiKit.dp(this, 12),
                    MobileUiKit.dp(this, land ? 4 : 6),
                    mInsetRight + MobileUiKit.dp(this, 12),
                    mInsetBottom + MobileUiKit.dp(this, land ? 4 : 6)
            );
            for (int i = 0; i < 2; i++) {
                if (mTabItems[i] != null) {
                    mTabItems[i].setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams lblLp = (LinearLayout.LayoutParams) mTabLabels[i].getLayoutParams();
                    if (lblLp != null) {
                        lblLp.topMargin = land ? 0 : MobileUiKit.dp(this, 2);
                        lblLp.leftMargin = land ? MobileUiKit.dp(this, 6) : 0;
                        mTabLabels[i].setLayoutParams(lblLp);
                    }
                }
            }
        }
        if (mBrandTitleTv != null) {
            mBrandTitleTv.setVisibility(land ? View.VISIBLE : View.GONE);
        }
        if (mBrandDivider != null) {
            mBrandDivider.setVisibility(land ? View.VISIBLE : View.GONE);
        }
        if (mGridLayoutManager != null) {
            mGridLayoutManager.setSpanCount(mCurrentSpanCount);
        }
        if (mPosterAdapter != null) {
            mPosterAdapter.notifyDataSetChanged();
        }
    }

    // ==================== UI Construction ====================

    private void setupUI() {
        LinearLayout root = new LinearLayout(this);
        mRootLayout = root;
        root.setOrientation(LinearLayout.VERTICAL);
        AuraAmbientBackdrop.attachTo(root);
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
                    if (left != mInsetLeft || top != mInsetTop
                            || right != mInsetRight || bottom != mInsetBottom) {
                        mInsetLeft = left;
                        mInsetTop = top;
                        mInsetRight = right;
                        mInsetBottom = bottom;
                        computeGridMetrics();
                        applyAdaptiveLayoutMetrics();
                    }
                    return insets;
                }
            });
        }

        // Top-level Tab Page Container (Page 0: Home, Page 1: Profile)
        mTabPageContainer = new FrameLayout(this);

        mHomeTabPage = new LinearLayout(this);
        mHomeTabPage.setOrientation(LinearLayout.VERTICAL);
        mHomeTabPage.setBackgroundColor(Color.TRANSPARENT);

        // 1. Header Container (Top Bar + Expandable Search Bar)
        mHeaderContainer = new LinearLayout(this);
        mHeaderContainer.setOrientation(LinearLayout.VERTICAL);
        mHeaderContainer.setBackgroundColor(Color.TRANSPARENT);
        boolean land = MobileUiKit.isLandscape(this);
        mHeaderContainer.setPadding(
                mInsetLeft + MobileUiKit.dp(this, land ? 16 : 14),
                mInsetTop + MobileUiKit.dp(this, land ? 6 : 10),
                mInsetRight + MobileUiKit.dp(this, land ? 16 : 14),
                MobileUiKit.dp(this, land ? 6 : 8)
        );

        // 1a. Primary Top Bar Row
        mTopBarRow = new LinearLayout(this);
        mTopBarRow.setOrientation(LinearLayout.HORIZONTAL);
        mTopBarRow.setGravity(Gravity.CENTER_VERTICAL);

        // Landscape brand title on the left
        mBrandTitleTv = new TextView(this);
        mBrandTitleTv.setText("Aura 影视库");
        mBrandTitleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(mBrandTitleTv, 17f, 700, true, -0.015f);
        mBrandTitleTv.setSingleLine(true);
        mBrandTitleTv.setGravity(Gravity.CENTER_VERTICAL);
        mBrandTitleTv.setVisibility(land ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams brandLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        brandLp.rightMargin = MobileUiKit.dp(this, 10);
        mTopBarRow.addView(mBrandTitleTv, brandLp);

        mBrandDivider = new View(this);
        mBrandDivider.setBackgroundColor(MobileUiKit.COLOR_BORDER_SUBTLE);
        mBrandDivider.setVisibility(land ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams brandDivLp = new LinearLayout.LayoutParams(
                MobileUiKit.dp(this, 1), MobileUiKit.dp(this, 16));
        brandDivLp.rightMargin = MobileUiKit.dp(this, 10);
        mTopBarRow.addView(mBrandDivider, brandDivLp);

        // Repo chip (hidden unless multi-repo)
        mRepoChip = MobileUiKit.makeIconChip(
                this,
                "仓库 ▾",
                MobileUiKit.COLOR_TEXT_SECONDARY,
                AuraPalette.FILL,
                AuraPalette.HAIRLINE
        );
        mRepoChip.setVisibility(View.GONE);
        mRepoChip.setMaxWidth(MobileUiKit.dp(this, 108));
        mRepoChip.setEllipsize(TextUtils.TruncateAt.END);
        mRepoChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showRepoPickerSheet();
            }
        });
        LinearLayout.LayoutParams repoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        repoLp.rightMargin = MobileUiKit.dp(this, 8);
        mTopBarRow.addView(mRepoChip, repoLp);

        // Site Selector Pill (takes available left space)
        mSiteChip = new TextView(this);
        mSiteChip.setText("影视库 ▾");
        mSiteChip.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(mSiteChip, 17f, 700, true, -0.015f);
        mSiteChip.setSingleLine(true);
        mSiteChip.setEllipsize(TextUtils.TruncateAt.END);
        mSiteChip.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        mSiteChip.setClickable(true);
        mSiteChip.setPadding(MobileUiKit.dp(this, 8), 0,
                MobileUiKit.dp(this, 10), 0);
        mSiteChip.setBackground(MobileUiKit.rippleRounded(
                Color.TRANSPARENT, MobileUiKit.dp(this, 10), 0, 0));
        mSiteChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSitePickerSheet();
            }
        });
        LinearLayout.LayoutParams siteLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        siteLp.rightMargin = MobileUiKit.dp(this, 8);
        mTopBarRow.addView(mSiteChip, siteLp);

        int actionBtnSize = MobileUiKit.dp(this, 36);
        int actionBtnRadius = MobileUiKit.dp(this, 18);

        // Search toggle icon button
        mSearchToggleBtn = new MobileUiKit.PlayerIconView(
                this, MobileUiKit.PlayerIconView.ICON_SEARCH, 19f);
        mSearchToggleBtn.setIconColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        mSearchToggleBtn.setContentDescription("搜索");
        mSearchToggleBtn.setBackground(MobileUiKit.rippleRounded(
                AuraPalette.FILL,
                actionBtnRadius,
                AuraPalette.HAIRLINE,
                MobileUiKit.dp(this, 1)
        ));
        mSearchToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSearchBar();
            }
        });
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(actionBtnSize, actionBtnSize);
        mTopBarRow.addView(mSearchToggleBtn, stLp);

        // Live icon button
        mLiveBtn = new MobileUiKit.PlayerIconView(
                this, MobileUiKit.PlayerIconView.ICON_LIVE, 19f);
        mLiveBtn.setIconColor(MobileUiKit.COLOR_LIVE_CYAN);
        mLiveBtn.setContentDescription("直播");
        mLiveBtn.setBackground(MobileUiKit.rippleRounded(
                AuraPalette.LIVE_CYAN_SOFT,
                actionBtnRadius,
                AuraPalette.LIVE_CYAN_STROKE,
                MobileUiKit.dp(this, 1)
        ));
        mLiveBtn.setVisibility(View.GONE);
        mLiveBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onLiveClicked();
            }
        });
        LinearLayout.LayoutParams liveLp = new LinearLayout.LayoutParams(actionBtnSize, actionBtnSize);
        liveLp.leftMargin = MobileUiKit.dp(this, 8);
        mTopBarRow.addView(mLiveBtn, liveLp);

        mTopBarRow.setMinimumHeight(actionBtnSize);
        mHeaderContainer.addView(mTopBarRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 1b. Expandable Inline Search Bar Row (identical height to mTopBarRow to avoid layout shift)
        mSearchBarRow = new LinearLayout(this);
        mSearchBarRow.setOrientation(LinearLayout.HORIZONTAL);
        mSearchBarRow.setGravity(Gravity.CENTER_VERTICAL);
        mSearchBarRow.setVisibility(View.GONE);

        LinearLayout searchBox = new LinearLayout(this);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackground(MobileUiKit.smoothSurface(
                AuraPalette.FILL_INPUT,
                actionBtnRadius,
                AuraPalette.HAIRLINE,
                MobileUiKit.dp(this, 1)
        ));
        searchBox.setPadding(MobileUiKit.dp(this, 12), 0, MobileUiKit.dp(this, 6), 0);

        mSearchInput = new EditText(this);
        mSearchInput.setHint("搜索影片、演员或导演…");
        mSearchInput.setHintTextColor(MobileUiKit.COLOR_TEXT_MUTED);
        mSearchInput.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(mSearchInput, 14f, 400, false, 0f);
        mSearchInput.setSingleLine(true);
        mSearchInput.setGravity(Gravity.CENTER_VERTICAL);
        mSearchInput.setBackground(null);
        mSearchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        mSearchInput.setPadding(0, 0, 0, 0);
        mSearchInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    submitSearch();
                    return true;
                }
                return false;
            }
        });
        mSearchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                mSearchClearBtn.setVisibility(s != null && s.length() > 0 ? View.VISIBLE : View.GONE);
            }

            @Override
            public void afterTextChanged(Editable s) {
                cancelPendingLiveSearch();
                if (mSearchBarRow == null || mSearchBarRow.getVisibility() != View.VISIBLE) {
                    return;
                }
                final String kw = s != null ? s.toString().trim() : "";
                String cur = mActiveSearchKeyword != null ? mActiveSearchKeyword : "";
                if (kw.equals(cur)) {
                    return;
                }
                if (kw.isEmpty()) {
                    clearActiveSearch(false);
                    return;
                }
                mLiveSearchRunnable = new Runnable() {
                    @Override
                    public void run() {
                        performLiveSearch(kw);
                    }
                };
                mSearchHandler.postDelayed(mLiveSearchRunnable, LIVE_SEARCH_DEBOUNCE_MS);
            }
        });
        searchBox.addView(mSearchInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        mSearchClearBtn = new TextView(this);
        mSearchClearBtn.setText("✕");
        mSearchClearBtn.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        AuraFonts.apply(mSearchClearBtn, 13f, 600, false, 0f);
        mSearchClearBtn.setGravity(Gravity.CENTER);
        mSearchClearBtn.setVisibility(View.GONE);
        mSearchClearBtn.setPadding(MobileUiKit.dp(this, 8), 0,
                MobileUiKit.dp(this, 8), 0);
        mSearchClearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mSearchInput.setText("");
                mSearchInput.requestFocus();
            }
        });
        searchBox.addView(mSearchClearBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mSearchBarRow.addView(searchBox, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        mSearchCancelBtn = new TextView(this);
        mSearchCancelBtn.setText("取消");
        mSearchCancelBtn.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
        AuraFonts.apply(mSearchCancelBtn, 14f, 500, false, 0f);
        mSearchCancelBtn.setGravity(Gravity.CENTER_VERTICAL);
        mSearchCancelBtn.setPadding(MobileUiKit.dp(this, 12), 0,
                MobileUiKit.dp(this, 4), 0);
        mSearchCancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSearchBar(true);
            }
        });
        mSearchBarRow.addView(mSearchCancelBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mSearchBarRow.setMinimumHeight(actionBtnSize);
        mHeaderContainer.addView(mSearchBarRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mHomeTabPage.addView(mHeaderContainer);

        // 2. Category Capsule Bar
        mCategoryScroll = new HorizontalScrollView(this);
        mCategoryScroll.setHorizontalScrollBarEnabled(false);
        mCategoryScroll.setBackgroundColor(Color.TRANSPARENT);
        mCategoryScroll.setPadding(MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 6),
                MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 8));
        mCategoryScroll.setClipToPadding(false);
        mCategoryScroll.setVisibility(View.GONE);

        mCategoryContainer = new LinearLayout(this);
        mCategoryContainer.setOrientation(LinearLayout.HORIZONTAL);
        mCategoryContainer.setGravity(Gravity.CENTER_VERTICAL);
        mCategoryScroll.addView(mCategoryContainer);
        mHomeTabPage.addView(mCategoryScroll);

        // Active search context bar (shown when viewing search results)
        mSearchContextBar = new LinearLayout(this);
        mSearchContextBar.setOrientation(LinearLayout.HORIZONTAL);
        mSearchContextBar.setGravity(Gravity.CENTER_VERTICAL);
        mSearchContextBar.setBackgroundColor(Color.TRANSPARENT);
        mSearchContextBar.setPadding(MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 8),
                MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 8));
        mSearchContextBar.setVisibility(View.GONE);

        mSearchContextLabel = new TextView(this);
        mSearchContextLabel.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        AuraFonts.apply(mSearchContextLabel, 12.5f, 400, false, 0f);
        mSearchContextLabel.setSingleLine(true);
        mSearchContextLabel.setEllipsize(TextUtils.TruncateAt.END);
        mSearchContextBar.addView(mSearchContextLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clearSearchAction = new TextView(this);
        clearSearchAction.setText("返回频道");
        clearSearchAction.setTextColor(MobileUiKit.COLOR_ACCENT_BRIGHT);
        AuraFonts.apply(clearSearchAction, 12.5f, 600, false, 0f);
        clearSearchAction.setPadding(MobileUiKit.dp(this, 8), MobileUiKit.dp(this, 4),
                MobileUiKit.dp(this, 4), MobileUiKit.dp(this, 4));
        clearSearchAction.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearActiveSearch();
            }
        });
        mSearchContextBar.addView(clearSearchAction);
        mHomeTabPage.addView(mSearchContextBar);

        // 3. Main Content Frame (Grid + Empty + Loading)
        FrameLayout contentFrame = new FrameLayout(this);

        mPosterGrid = new RecyclerView(this);
        int gridPadH = MobileUiKit.dp(this, 10);
        mPosterGrid.setPadding(gridPadH, MobileUiKit.dp(this, 10), gridPadH, MobileUiKit.dp(this, 16));
        mPosterGrid.setClipToPadding(false);
        mGridLayoutManager = new GridLayoutManager(this, mCurrentSpanCount);
        mGridLayoutManager.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                if (mPosterAdapter != null && mPosterAdapter.isFooterPosition(position)) {
                    return mCurrentSpanCount;
                }
                return 1;
            }
        });
        mPosterGrid.setLayoutManager(mGridLayoutManager);
        mPosterAdapter = new PosterAdapter();
        mPosterGrid.setAdapter(mPosterAdapter);

        // Infinite scroll listener
        mPosterGrid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (dy <= 0) return;
                if (mLoadingConfig || mLoadingHome || mLoadingMore || mLoadMoreFailed) return;
                if (mCurrentPage >= mTotalPages) return;
                int lastVisible = mGridLayoutManager.findLastVisibleItemPosition();
                int totalCount = mPosterAdapter.getItemCount();
                if (lastVisible >= totalCount - mCurrentSpanCount * 2) {
                    loadNextPage();
                }
            }
        });
        contentFrame.addView(mPosterGrid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Empty State View (wrapped in ScrollView for compact landscape screens)
        mEmptyStateScroll = new ScrollView(this);
        mEmptyStateScroll.setFillViewport(true);
        mEmptyStateScroll.setVisibility(View.GONE);
        mEmptyStateView = new LinearLayout(this);
        mEmptyStateView.setOrientation(LinearLayout.VERTICAL);
        mEmptyStateView.setGravity(Gravity.CENTER);
        int ePad = MobileUiKit.dp(this, 28);
        mEmptyStateView.setPadding(ePad, ePad, ePad, ePad);

        mEmptyTitleLabel = new TextView(this);
        mEmptyTitleLabel.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(mEmptyTitleLabel, 18f, 700, true, -0.01f);
        mEmptyTitleLabel.setGravity(Gravity.CENTER);
        mEmptyStateView.addView(mEmptyTitleLabel);

        mEmptySubLabel = new TextView(this);
        mEmptySubLabel.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        AuraFonts.apply(mEmptySubLabel, 13.5f, 400, false, 0f);
        mEmptySubLabel.setGravity(Gravity.CENTER);
        mEmptySubLabel.setMaxWidth(MobileUiKit.dp(this, 360));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = MobileUiKit.dp(this, 8);
        mEmptyStateView.addView(mEmptySubLabel, subLp);

        mEmptyActionRow = new LinearLayout(this);
        mEmptyActionRow.setOrientation(LinearLayout.HORIZONTAL);
        mEmptyActionRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.topMargin = MobileUiKit.dp(this, 20);

        mEmptyCtaBtn = MobileUiKit.makePillButton(this, "导入 / 配置 JSON 源", true);
        mEmptyCtaBtn.setPadding(MobileUiKit.dp(this, 22), MobileUiKit.dp(this, 11),
                MobileUiKit.dp(this, 22), MobileUiKit.dp(this, 11));
        mEmptyCtaBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openConfigScreen();
            }
        });
        mEmptyActionRow.addView(mEmptyCtaBtn);
        mEmptyStateView.addView(mEmptyActionRow, actLp);

        mEmptyStateScroll.addView(mEmptyStateView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        contentFrame.addView(mEmptyStateScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Centered Loading Overlay
        mLoadingOverlay = new LinearLayout(this);
        mLoadingOverlay.setOrientation(LinearLayout.VERTICAL);
        mLoadingOverlay.setGravity(Gravity.CENTER);
        mLoadingOverlay.setVisibility(View.GONE);
        mLoadingOverlay.setPadding(MobileUiKit.dp(this, 24), MobileUiKit.dp(this, 18),
                MobileUiKit.dp(this, 24), MobileUiKit.dp(this, 18));
        mLoadingOverlay.setBackground(MobileUiKit.liquidGlass(this, mLoadingOverlay, 20f, true, false));

        mLoadingSpinner = new ProgressBar(this);
        mLoadingOverlay.addView(mLoadingSpinner, new LinearLayout.LayoutParams(
                MobileUiKit.dp(this, 34), MobileUiKit.dp(this, 34)));

        mLoadingStatusLabel = new TextView(this);
        mLoadingStatusLabel.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
        AuraFonts.apply(mLoadingStatusLabel, 12.5f, 500, false, 0f);
        mLoadingStatusLabel.setGravity(Gravity.CENTER);
        mLoadingStatusLabel.setMaxWidth(MobileUiKit.dp(this, 240));
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lsLp.topMargin = MobileUiKit.dp(this, 10);
        mLoadingOverlay.addView(mLoadingStatusLabel, lsLp);

        contentFrame.addView(mLoadingOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        mHomeTabPage.addView(contentFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mTabPageContainer.addView(mHomeTabPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Page 1: Personal Center ("我的")
        mProfilePanel = new MobileProfilePanel(this, new MobileProfilePanel.ActionListener() {
            @Override
            public void onResumeWatchHistory(MobileUserStore.WatchHistoryEntry entry) {
                MobilePlayerActivity.launchFromWatchHistory(MobileSourceHubActivity.this, entry);
            }

            @Override
            public void onOpenFavorite(MobileUserStore.FavoriteEntry entry) {
                if (entry == null) return;
                MobileUserStore.WatchHistoryEntry hist =
                        MobileUserStore.getInstance(MobileSourceHubActivity.this).findWatchHistory(entry.dramaKey);
                if (hist != null) {
                    MobilePlayerActivity.launchFromWatchHistory(MobileSourceHubActivity.this, hist);
                } else if (entry.vodItem != null) {
                    MobilePlayerActivity.launchWithVod(
                            MobileSourceHubActivity.this,
                            MobileUserStore.cloneVodItem(entry.vodItem),
                            MobileUserStore.cloneSite(entry.site)
                    );
                }
            }

            @Override
            public void onOpenDownload(MobileDownloadManager.DownloadTask task) {
                MobilePlayerActivity.launchFromDownload(MobileSourceHubActivity.this, task);
            }

            @Override
            public void onOpenConfigScreen() {
                openConfigScreen();
            }

            @Override
            public void onOpenRemoteControl() {
                startActivity(new Intent(MobileSourceHubActivity.this, MobileRemoteControlActivity.class));
            }
        });
        mProfilePanel.setVisibility(View.GONE);
        mTabPageContainer.addView(mProfilePanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(mTabPageContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 4. Bottom Tab Bar ("首页" & "我的")
        mBottomTabBar = buildBottomTabBar(land);
        root.addView(mBottomTabBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        selectTab(TAB_HOME);

        setContentView(root);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            root.requestApplyInsets();
        }
    }

    private LinearLayout buildBottomTabBar(boolean land) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Color.TRANSPARENT);
        bar.setPadding(
                mInsetLeft + MobileUiKit.dp(this, 12),
                MobileUiKit.dp(this, land ? 4 : 6),
                mInsetRight + MobileUiKit.dp(this, 12),
                mInsetBottom + MobileUiKit.dp(this, land ? 4 : 6)
        );

        String[] titles = new String[]{"首页", "我的"};
        int[] defaultIcons = new int[]{
                MobileUiKit.PlayerIconView.ICON_TAB_HOME_ACTIVE,
                MobileUiKit.PlayerIconView.ICON_TAB_PROFILE
        };

        for (int i = 0; i < 2; i++) {
            final int tabIndex = i;
            LinearLayout tabItem = new LinearLayout(this);
            tabItem.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            tabItem.setGravity(Gravity.CENTER);
            tabItem.setClickable(true);
            tabItem.setPadding(MobileUiKit.dp(this, 8), MobileUiKit.dp(this, 4),
                    MobileUiKit.dp(this, 8), MobileUiKit.dp(this, 4));
            tabItem.setBackground(null);

            FrameLayout iconPill = new FrameLayout(this);
            MobileUiKit.PlayerIconView iconView = new MobileUiKit.PlayerIconView(
                    this, defaultIcons[i], 32f);
            iconView.setStrokeWidthDp(1.9f);
            iconView.setClickable(false);
            iconView.setFocusable(false);
            iconView.setBackground(null);
            iconPill.addView(iconView, new FrameLayout.LayoutParams(
                    MobileUiKit.dp(this, 36), MobileUiKit.dp(this, 34), Gravity.CENTER));
            if (i == TAB_PROFILE) {
                mProfileTabBadgeDot = new View(this);
                mProfileTabBadgeDot.setBackground(MobileUiKit.smoothSurface(
                        MobileUiKit.COLOR_SUCCESS, MobileUiKit.dp(this, 4),
                        0xFF060810, MobileUiKit.dp(this, 1)));
                mProfileTabBadgeDot.setVisibility(View.GONE);
                FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(
                        MobileUiKit.dp(this, 8), MobileUiKit.dp(this, 8), Gravity.TOP | Gravity.END);
                dotLp.topMargin = MobileUiKit.dp(this, 2);
                dotLp.rightMargin = MobileUiKit.dp(this, 4);
                iconPill.addView(mProfileTabBadgeDot, dotLp);
            }
            tabItem.addView(iconPill, new LinearLayout.LayoutParams(
                    MobileUiKit.dp(this, 44), MobileUiKit.dp(this, 34)));

            TextView labelTv = new TextView(this);
            labelTv.setText(titles[i]);
            labelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            labelTv.setSingleLine(true);
            LinearLayout.LayoutParams lblLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lblLp.topMargin = land ? 0 : MobileUiKit.dp(this, 2);
            lblLp.leftMargin = land ? MobileUiKit.dp(this, 6) : 0;
            tabItem.addView(labelTv, lblLp);

            tabItem.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectTab(tabIndex);
                }
            });

            mTabItems[i] = tabItem;
            mTabIconPills[i] = iconPill;
            mTabIcons[i] = iconView;
            mTabLabels[i] = labelTv;

            bar.addView(tabItem, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        return bar;
    }

    private void updateProfileTabDownloadBadge() {
        if (mProfileTabBadgeDot == null) return;
        int active = MobileDownloadManager.getInstance(this).getActiveDownloadCount();
        mProfileTabBadgeDot.setVisibility(active > 0 ? View.VISIBLE : View.GONE);
    }

    private void selectTab(int tabIndex) {
        mActiveTab = tabIndex;
        boolean isHome = (tabIndex == TAB_HOME);
        if (mHomeTabPage != null) {
            mHomeTabPage.setVisibility(isHome ? View.VISIBLE : View.GONE);
        }
        if (mProfilePanel != null) {
            mProfilePanel.setVisibility(isHome ? View.GONE : View.VISIBLE);
            if (!isHome) {
                closeSearchBar(false);
                mProfilePanel.refreshData();
            }
        }

        for (int i = 0; i < 2; i++) {
            boolean active = (i == tabIndex);
            if (mTabIcons[i] != null) {
                if (i == TAB_HOME) {
                    mTabIcons[i].setIconType(active
                            ? MobileUiKit.PlayerIconView.ICON_TAB_HOME_ACTIVE
                            : MobileUiKit.PlayerIconView.ICON_TAB_HOME);
                } else {
                    mTabIcons[i].setIconType(active
                            ? MobileUiKit.PlayerIconView.ICON_TAB_PROFILE_ACTIVE
                            : MobileUiKit.PlayerIconView.ICON_TAB_PROFILE);
                }
                mTabIcons[i].setIconColor(active
                        ? MobileUiKit.COLOR_ACCENT_BRIGHT
                        : MobileUiKit.COLOR_TEXT_SECONDARY);
            }
            if (mTabIconPills[i] != null) {
                mTabIconPills[i].setBackground(null);
            }
            if (mTabLabels[i] != null) {
                mTabLabels[i].setTextColor(active
                        ? MobileUiKit.COLOR_ACCENT_BRIGHT
                        : MobileUiKit.COLOR_TEXT_SECONDARY);
                mTabLabels[i].setTypeface(active ? AuraFonts.semiBold(this) : AuraFonts.medium(this));
            }
        }
    }

    // ==================== LAN Config Server ====================

    private void startConfigServer() {
        AuraConfigHttpServer server = AuraConfigHttpServer.getInstance(this);
        server.startIfNeeded();
        server.setListener(new AuraConfigHttpServer.ServerEventListener() {
            @Override
            public void onRemoteLoadSource(final String urlOrPath, final boolean append) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(
                                MobileSourceHubActivity.this,
                                (append ? "收到推送，正在追加源…" : "收到推送，正在加载源…"),
                                Toast.LENGTH_SHORT
                        ).show();
                        loadConfigFromUrl(urlOrPath, false, append);
                    }
                });
            }

            @Override
            public void onRemoteActiveSourcesChanged() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        List<String> remaining = TVBoxSourceManager.getInstance(MobileSourceHubActivity.this).getActiveSubscriptionUrls();
                        if (remaining.isEmpty()) {
                            resetToEmptySourceState();
                        } else {
                            autoLoadLastSubscription();
                        }
                    }
                });
            }

            @Override
            public void onRemotePlayDirectUrl(final String url, final String title, final boolean isLive) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (TextUtils.isEmpty(url)) return;
                        List<PlaylistItemMeta> single = new ArrayList<>();
                        single.add(new PlaylistItemMeta(url, !TextUtils.isEmpty(title) ? title : "远程推送", "", isLive ? "直播" : "点播", isLive));
                        if (isLive) {
                            MobileLivePlayerActivity.launchWithLiveList(MobileSourceHubActivity.this, single, 0);
                        } else {
                            MobilePlayerActivity.launchWithPlaylist(MobileSourceHubActivity.this, single, 0);
                        }
                    }
                });
            }
        });
    }

    // ==================== Source Loading ====================

    private void autoLoadLastSubscription() {
        List<String> activeUrls = TVBoxSourceManager.getInstance(this).getActiveSubscriptionUrls();
        if (!activeUrls.isEmpty()) {
            if (activeUrls.size() == 1) {
                loadConfigFromUrl(activeUrls.get(0), false, false);
            } else {
                loadAggregatedConfigsFromUrls(activeUrls);
            }
        } else {
            resetToEmptySourceState();
        }
    }

    private void clearDisplayedContent() {
        mCategories.clear();
        mVodItems.clear();
        mSelectedCategoryId = null;
        mActiveSearchKeyword = null;
        mCurrentPage = 1;
        mTotalPages = 1;
        mLoadingMore = false;
        mLoadMoreFailed = false;
        mSearchContextBar.setVisibility(View.GONE);
        rebuildCategoryChips();
        mPosterAdapter.notifyDataSetChanged();
    }

    private void resetToEmptySourceState() {
        mCurrentMultiRepos.clear();
        mRepoChip.setVisibility(View.GONE);
        mSiteChip.setText("影视库 ▾");
        mSearchToggleBtn.setVisibility(View.GONE);
        mLiveBtn.setVisibility(View.GONE);
        closeSearchBar(false);
        clearDisplayedContent();
        showEmptyState(
                "尚未导入 JSON 影视源",
                "支持 TVBox 单仓/多仓 JSON、直播 (lives)、苹果 CMS 及 M3U 播放列表",
                true
        );
    }

    private void showEmptyState(String title, String sub, boolean showConfigCta) {
        mEmptyTitleLabel.setText(title);
        mEmptySubLabel.setText(sub);
        mEmptyActionRow.setVisibility(showConfigCta ? View.VISIBLE : View.GONE);
        mEmptyStateView.setVisibility(View.VISIBLE);
        if (mEmptyStateScroll != null) {
            mEmptyStateScroll.setVisibility(View.VISIBLE);
        }
    }

    private void hideEmptyState() {
        if (mEmptyStateScroll != null) {
            mEmptyStateScroll.setVisibility(View.GONE);
        }
        if (mEmptyStateView != null) {
            mEmptyStateView.setVisibility(View.GONE);
        }
    }

    private void applyLoadedConfig(TVBoxConfig config, boolean isSubRepo, boolean append, Site previousSite) {
        if (config.isMultiRepo() && !isSubRepo) {
            mCurrentMultiRepos = new ArrayList<>(config.repos);
            mCurrentRepoIndex = 0;
            if (!mCurrentMultiRepos.isEmpty()) {
                RepoItem firstRepo = mCurrentMultiRepos.get(0);
                mRepoChip.setText(firstRepo.name + " ▾");
                mRepoChip.setVisibility(View.VISIBLE);
                loadConfigFromUrl(firstRepo.url, true, append);
            }
            return;
        }

        if (!isSubRepo && !append) {
            mCurrentMultiRepos.clear();
            mRepoChip.setVisibility(View.GONE);
        }

        Site activeSite = TVBoxSourceManager.getInstance(this).getCurrentSite();
        updateSiteChipLabel(config, activeSite);

        boolean hasLive = config.lives != null && !config.lives.isEmpty();
        mLiveBtn.setVisibility(hasLive ? View.VISIBLE : View.GONE);
        mSearchToggleBtn.setVisibility(activeSite != null ? View.VISIBLE : View.GONE);

        if (activeSite != null) {
            if (append && activeSite == previousSite && !mVodItems.isEmpty()) {
                Toast.makeText(this, "已追加源 · 共 " + config.sites.size() + " 个站点", Toast.LENGTH_SHORT).show();
            } else {
                loadHomeForSite(activeSite);
            }
        } else if (hasLive) {
            clearDisplayedContent();
            showEmptyState("已加载直播源", "点击右上角「● 直播」即可观看频道，或继续追加点播 JSON 源", true);
        } else {
            clearDisplayedContent();
            showEmptyState("无可用站点", "当前配置未包含可解析的点播站点，请重新配置或追加其他 JSON 源", true);
        }
    }

    private void updateSiteChipLabel(TVBoxConfig config, Site activeSite) {
        if (config == null || config.sites.isEmpty() || activeSite == null) {
            mSiteChip.setText("影视库 ▾");
            return;
        }
        String suffix = config.sites.size() > 1 ? (" (" + config.sites.size() + ") ▾") : " ▾";
        mSiteChip.setText(activeSite.name + suffix);
    }

    private void loadAggregatedConfigsFromUrls(List<String> urls) {
        final int token = ++mRequestToken;
        mLoadingConfig = true;
        mLoadingHome = false;
        setLoading(true, "正在恢复 " + urls.size() + " 个影视源…");
        TVBoxSourceManager.getInstance(this).loadConfigsFromUrlStrings(urls, new TVBoxSourceManager.ConfigCallback() {
            @Override
            public void onResult(TVBoxConfig config, Exception error) {
                if (mRequestToken != token) return;
                mLoadingConfig = false;
                setLoading(false, null);
                if (error != null || config == null) {
                    String msg = error != null && !TextUtils.isEmpty(error.getMessage()) ? error.getMessage() : "未知错误";
                    if (mVodItems.isEmpty()) {
                        showEmptyState("源加载失败", msg, true);
                    } else {
                        Toast.makeText(MobileSourceHubActivity.this, "加载失败：" + msg, Toast.LENGTH_SHORT).show();
                    }
                    return;
                }
                applyLoadedConfig(config, false, false, null);
            }
        });
    }

    private void loadConfigFromUrl(final String urlString, final boolean isSubRepo, final boolean append) {
        final int token = ++mRequestToken;
        final Site previousSite = TVBoxSourceManager.getInstance(this).getCurrentSite();
        mLoadingConfig = true;
        mLoadingHome = false;
        setLoading(true, append ? "正在追加影视源…" : "正在加载影视源…");
        TVBoxSourceManager.getInstance(this).loadConfigFromUrlString(urlString, append, new TVBoxSourceManager.ConfigCallback() {
            @Override
            public void onResult(TVBoxConfig config, Exception error) {
                if (mRequestToken != token) return;
                mLoadingConfig = false;
                setLoading(false, null);
                if (error != null || config == null) {
                    String msg = error != null && !TextUtils.isEmpty(error.getMessage()) ? error.getMessage() : "请检查网络或 JSON 格式";
                    if (mVodItems.isEmpty()) {
                        showEmptyState("源加载失败", msg, true);
                    } else {
                        Toast.makeText(MobileSourceHubActivity.this, "加载失败：" + msg, Toast.LENGTH_SHORT).show();
                    }
                    return;
                }
                applyLoadedConfig(config, isSubRepo, append, previousSite);
            }
        });
    }

    private void loadHomeForSite(final Site site) {
        final int token = ++mRequestToken;
        mLoadingHome = true;
        mLoadingMore = false;
        mLoadMoreFailed = false;
        mSelectedCategoryId = null;
        mActiveSearchKeyword = null;
        mSearchContextBar.setVisibility(View.GONE);
        closeSearchBar(false);
        mCurrentPage = 1;
        mTotalPages = 1;
        mCategories.clear();
        mVodItems.clear();
        rebuildCategoryChips();
        mPosterAdapter.notifyDataSetChanged();

        setLoading(true, "正在加载「" + site.name + "」…");
        TVBoxSourceManager.getInstance(this).fetchHomeForSite(site, new TVBoxSourceManager.HomeCallback() {
            @Override
            public void onResult(List<Category> categories, List<VodItem> vods, Exception error) {
                if (mRequestToken != token) return;
                mLoadingHome = false;
                setLoading(false, null);

                mCategories = categories != null ? new ArrayList<>(categories) : new ArrayList<Category>();
                mVodItems.clear();
                if (vods != null) {
                    mVodItems.addAll(vods);
                }
                rebuildCategoryChips();
                mPosterAdapter.notifyDataSetChanged();
                mPosterGrid.scrollToPosition(0);

                if (error != null && mVodItems.isEmpty()) {
                    String errMsg = !TextUtils.isEmpty(error.getMessage()) ? error.getMessage() : "站点暂不可用";
                    showEmptyState(site.name, errMsg, false);
                } else if (mVodItems.isEmpty()) {
                    showEmptyState(site.name, "该分类暂无影片，可尝试点击上方其他频道", false);
                } else {
                    hideEmptyState();
                }
            }
        });
    }

    private void loadFirstPage() {
        final Site site = TVBoxSourceManager.getInstance(this).getCurrentSite();
        if (site == null || mLoadingConfig) return;

        final int token = ++mRequestToken;
        final String categoryId = mSelectedCategoryId;
        mCurrentPage = 1;
        mTotalPages = 1;
        mLoadingMore = false;
        mLoadMoreFailed = false;
        mVodItems.clear();
        mPosterAdapter.notifyDataSetChanged();

        if (!TextUtils.isEmpty(mActiveSearchKeyword)) {
            mSearchContextBar.setVisibility(View.VISIBLE);
            mSearchContextLabel.setText("搜索「" + mActiveSearchKeyword + "」…");
            setLoading(true, "正在搜索「" + mActiveSearchKeyword + "」…");
            TVBoxSourceManager.getInstance(this).searchKeyword(
                    mActiveSearchKeyword, site, 1, new TVBoxSourceManager.VodListCallback() {
                        @Override
                        public void onResult(List<VodItem> vods, int pageCount, Exception error) {
                            if (mRequestToken != token) return;
                            setLoading(false, null);
                            mVodItems.clear();
                            if (vods != null) mVodItems.addAll(vods);
                            mTotalPages = Math.max(1, pageCount);
                            mPosterAdapter.notifyDataSetChanged();
                            mPosterGrid.scrollToPosition(0);
                            mSearchContextLabel.setText("搜索「" + mActiveSearchKeyword + "」· 已加载 " + mVodItems.size() + " 条");
                            if (mVodItems.isEmpty()) {
                                showEmptyState("未找到相关内容", "可以尝试切换顶部站点或更换关键词", false);
                            } else {
                                hideEmptyState();
                            }
                        }
                    });
        } else {
            mSearchContextBar.setVisibility(View.GONE);
            setLoading(true, "正在加载频道…");
            TVBoxSourceManager.getInstance(this).fetchCategory(
                    categoryId, site, 1, new TVBoxSourceManager.VodListCallback() {
                        @Override
                        public void onResult(List<VodItem> vods, int pageCount, Exception error) {
                            if (mRequestToken != token) return;
                            setLoading(false, null);
                            mVodItems.clear();
                            if (vods != null) mVodItems.addAll(vods);
                            mTotalPages = Math.max(1, pageCount);
                            mPosterAdapter.notifyDataSetChanged();
                            mPosterGrid.scrollToPosition(0);
                            if (mVodItems.isEmpty()) {
                                String sub = error != null && !TextUtils.isEmpty(error.getMessage())
                                        ? error.getMessage()
                                        : "当前频道暂无影片";
                                showEmptyState(site.name, sub, false);
                            } else {
                                hideEmptyState();
                            }
                        }
                    });
        }
    }

    private void loadNextPage() {
        final Site site = TVBoxSourceManager.getInstance(this).getCurrentSite();
        if (site == null || mLoadingConfig || mLoadingHome || mLoadingMore) return;
        if (mCurrentPage >= mTotalPages) return;

        final int token = mRequestToken;
        final int targetPage = mCurrentPage + 1;
        mLoadingMore = true;
        mLoadMoreFailed = false;
        mPosterAdapter.notifyFooterChanged();

        TVBoxSourceManager.VodListCallback cb = new TVBoxSourceManager.VodListCallback() {
            @Override
            public void onResult(List<VodItem> vods, int pageCount, Exception error) {
                if (mRequestToken != token) return;
                mLoadingMore = false;
                if (error != null) {
                    mLoadMoreFailed = true;
                    mPosterAdapter.notifyFooterChanged();
                    return;
                }
                mCurrentPage = targetPage;
                mTotalPages = Math.max(mTotalPages, pageCount);
                if (vods != null && !vods.isEmpty()) {
                    int startPos = mVodItems.size();
                    mVodItems.addAll(vods);
                    mPosterAdapter.notifyItemRangeInserted(startPos, vods.size());
                } else {
                    // Server returned empty next page; stop trying further
                    mTotalPages = mCurrentPage;
                }
                if (!TextUtils.isEmpty(mActiveSearchKeyword)) {
                    mSearchContextLabel.setText("搜索「" + mActiveSearchKeyword + "」· 已加载 " + mVodItems.size() + " 条");
                }
                mPosterAdapter.notifyFooterChanged();
            }
        };

        if (!TextUtils.isEmpty(mActiveSearchKeyword)) {
            TVBoxSourceManager.getInstance(this).searchKeyword(mActiveSearchKeyword, site, targetPage, cb);
        } else {
            TVBoxSourceManager.getInstance(this).fetchCategory(mSelectedCategoryId, site, targetPage, cb);
        }
    }

    // ==================== Category Capsules ====================

    private void rebuildCategoryChips() {
        mCategoryContainer.removeAllViews();
        mCategoryChips.clear();

        if (mCategories.isEmpty() && mVodItems.isEmpty()) {
            mCategoryScroll.setVisibility(View.GONE);
            return;
        }
        mCategoryScroll.setVisibility(View.VISIBLE);

        addCategoryChip(0, "", "推荐");
        for (int i = 0; i < mCategories.size(); i++) {
            Category c = mCategories.get(i);
            addCategoryChip(i + 1, c.typeId, c.typeName);
        }
        updateCategoryHighlight();
    }

    private void addCategoryChip(final int index, final String typeId, String name) {
        final TextView chip = new TextView(this);
        chip.setText(name);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setClickable(true);
        chip.setPadding(MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 6),
                MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 6));
        chip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mLoadingConfig || mLoadingHome) return;
                mActiveSearchKeyword = null;
                mSearchContextBar.setVisibility(View.GONE);
                closeSearchBar(false);
                mSelectedCategoryId = TextUtils.isEmpty(typeId) ? null : typeId;
                updateCategoryHighlight();
                scrollChipIntoView(chip);
                loadFirstPage();
            }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (index > 0) {
            lp.leftMargin = MobileUiKit.dp(this, 8);
        }
        mCategoryContainer.addView(chip, lp);
        mCategoryChips.add(chip);
    }

    private void scrollChipIntoView(final View chip) {
        mCategoryScroll.post(new Runnable() {
            @Override
            public void run() {
                int targetX = chip.getLeft() - (mCategoryScroll.getWidth() - chip.getWidth()) / 2;
                mCategoryScroll.smoothScrollTo(Math.max(0, targetX), 0);
            }
        });
    }

    private void updateCategoryHighlight() {
        for (int i = 0; i < mCategoryChips.size(); i++) {
            TextView chip = mCategoryChips.get(i);
            boolean selected = false;
            if (i == 0 && TextUtils.isEmpty(mSelectedCategoryId) && TextUtils.isEmpty(mActiveSearchKeyword)) {
                selected = true;
            } else if (i > 0 && (i - 1) < mCategories.size()) {
                selected = mCategories.get(i - 1).typeId.equals(mSelectedCategoryId)
                        && TextUtils.isEmpty(mActiveSearchKeyword);
            }
            chip.setTextColor(selected ? AuraPalette.ON_FOCUS : MobileUiKit.COLOR_TEXT_SECONDARY);
            chip.setTypeface(selected ? AuraFonts.semiBold(this) : AuraFonts.medium(this));
            chip.setBackground(MobileUiKit.rippleSmooth(
                    selected ? AuraPalette.FOCUS : AuraPalette.FILL,
                    MobileUiKit.dp(this, 17),
                    selected ? 0x33FFFFFF : AuraPalette.HAIRLINE,
                    MobileUiKit.dp(this, 1)
            ));
        }
    }

    // ==================== Search Interactions ====================

    private void openSearchBar() {
        cancelPendingLiveSearch();
        if (!TextUtils.isEmpty(mActiveSearchKeyword)) {
            mSearchInput.setText(mActiveSearchKeyword);
            mSearchInput.setSelection(mActiveSearchKeyword.length());
        }
        mTopBarRow.setVisibility(View.GONE);
        mSearchBarRow.setVisibility(View.VISIBLE);
        mSearchInput.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(mSearchInput, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void closeSearchBar(boolean clearIfSearching) {
        cancelPendingLiveSearch();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && mSearchInput != null) {
            imm.hideSoftInputFromWindow(mSearchInput.getWindowToken(), 0);
        }
        mSearchBarRow.setVisibility(View.GONE);
        mTopBarRow.setVisibility(View.VISIBLE);
        if (clearIfSearching && !TextUtils.isEmpty(mActiveSearchKeyword)) {
            clearActiveSearch();
        }
    }

    private void cancelPendingLiveSearch() {
        if (mLiveSearchRunnable != null) {
            mSearchHandler.removeCallbacks(mLiveSearchRunnable);
            mLiveSearchRunnable = null;
        }
    }

    private void performLiveSearch(String kw) {
        if (mLoadingConfig) return;
        if (TextUtils.isEmpty(kw)) {
            clearActiveSearch(false);
            return;
        }
        if (kw.equals(mActiveSearchKeyword)) return;
        mActiveSearchKeyword = kw;
        updateCategoryHighlight();
        loadFirstPage();
    }

    private void submitSearch() {
        cancelPendingLiveSearch();
        if (mLoadingConfig) return;
        String kw = mSearchInput.getText() != null ? mSearchInput.getText().toString().trim() : "";
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(mSearchInput.getWindowToken(), 0);
        }
        if (kw.isEmpty()) {
            closeSearchBar(true);
            return;
        }
        boolean changed = !kw.equals(mActiveSearchKeyword);
        mActiveSearchKeyword = kw;
        mSearchBarRow.setVisibility(View.GONE);
        mTopBarRow.setVisibility(View.VISIBLE);
        if (changed) {
            updateCategoryHighlight();
            loadFirstPage();
        }
    }

    private void clearActiveSearch() {
        clearActiveSearch(true);
    }

    private void clearActiveSearch(boolean clearInputText) {
        cancelPendingLiveSearch();
        mActiveSearchKeyword = null;
        if (clearInputText && mSearchInput != null) {
            mSearchInput.setText("");
        }
        mSearchContextBar.setVisibility(View.GONE);
        updateCategoryHighlight();
        loadFirstPage();
    }

    // ==================== Bottom Sheet Pickers ====================

    private void showSitePickerSheet() {
        final TVBoxConfig cfg = TVBoxSourceManager.getInstance(this).getCurrentConfig();
        if (cfg == null || cfg.sites == null || cfg.sites.isEmpty()) {
            openConfigScreen();
            return;
        }

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 16);
        content.setPadding(pad, MobileUiKit.dp(this, 4), pad, MobileUiKit.dp(this, 20));

        TextView title = new TextView(this);
        title.setText("切换采集站点（共 " + cfg.sites.size() + " 个）");
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(title, 16.5f, 700, true, -0.01f);
        content.addView(title);

        final LinearLayout listLayout = new LinearLayout(this);
        listLayout.setOrientation(LinearLayout.VERTICAL);

        final Site currentSite = TVBoxSourceManager.getInstance(this).getCurrentSite();
        final Dialog[] dlgRef = new Dialog[1];

        final Runnable[] rebuildList = new Runnable[1];
        final EditText filterInput;
        if (cfg.sites.size() > 8) {
            filterInput = new EditText(this);
            filterInput.setHint("快速筛选站点…");
            filterInput.setHintTextColor(MobileUiKit.COLOR_TEXT_MUTED);
            filterInput.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
            AuraFonts.apply(filterInput, 13.5f, 400, false, 0f);
            filterInput.setSingleLine(true);
            filterInput.setPadding(MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 9),
                    MobileUiKit.dp(this, 12), MobileUiKit.dp(this, 9));
            filterInput.setBackground(MobileUiKit.smoothSurface(
                    AuraPalette.FILL_INPUT,
                    MobileUiKit.dp(this, 12),
                    AuraPalette.HAIRLINE,
                    MobileUiKit.dp(this, 1)
            ));
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fLp.topMargin = MobileUiKit.dp(this, 10);
            content.addView(filterInput, fLp);
        } else {
            filterInput = null;
        }

        rebuildList[0] = new Runnable() {
            @Override
            public void run() {
                listLayout.removeAllViews();
                String kw = (filterInput != null && filterInput.getText() != null)
                        ? filterInput.getText().toString().trim().toLowerCase()
                        : "";
                for (final Site s : cfg.sites) {
                    if (!kw.isEmpty() && (s.name == null || !s.name.toLowerCase().contains(kw))) {
                        continue;
                    }
                    boolean isCurrent = (s == currentSite);
                    TextView row = new TextView(MobileSourceHubActivity.this);
                    String label = (isCurrent ? "✓  " : "") + s.name + (s.isJsonSupported() ? "" : " (非JSON)");
                    row.setText(label);
                    row.setTextColor(isCurrent ? MobileUiKit.COLOR_ACCENT_BRIGHT : MobileUiKit.COLOR_TEXT_PRIMARY);
                    AuraFonts.apply(row, 14f, isCurrent ? 600 : 400, false, 0f);
                    row.setSingleLine(true);
                    row.setEllipsize(TextUtils.TruncateAt.END);
                    row.setPadding(MobileUiKit.dp(MobileSourceHubActivity.this, 14),
                            MobileUiKit.dp(MobileSourceHubActivity.this, 12),
                            MobileUiKit.dp(MobileSourceHubActivity.this, 14),
                            MobileUiKit.dp(MobileSourceHubActivity.this, 12));
                    row.setBackground(MobileUiKit.rippleSmooth(
                            isCurrent ? AuraPalette.BLUE_SOFT : AuraPalette.FILL,
                            MobileUiKit.dp(MobileSourceHubActivity.this, 12),
                            isCurrent ? AuraPalette.BLUE : AuraPalette.HAIRLINE,
                            MobileUiKit.dp(MobileSourceHubActivity.this, isCurrent ? 1.2f : 0.8f)
                    ));
                    row.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            if (dlgRef[0] != null) dlgRef[0].dismiss();
                            TVBoxSourceManager.getInstance(MobileSourceHubActivity.this).selectSite(s);
                            updateSiteChipLabel(cfg, s);
                            loadHomeForSite(s);
                        }
                    });
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rLp.topMargin = MobileUiKit.dp(MobileSourceHubActivity.this, 8);
                    listLayout.addView(row, rLp);
                }
            }
        };

        if (filterInput != null) {
            filterInput.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                }

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    rebuildList[0].run();
                }

                @Override
                public void afterTextChanged(Editable s) {
                }
            });
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(listLayout);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = MobileUiKit.dp(this, 6);
        content.addView(scroll, sLp);

        rebuildList[0].run();

        dlgRef[0] = MobileUiKit.createBottomSheetDialog(this, content, 0.78f);
        dlgRef[0].show();
    }

    private void showRepoPickerSheet() {
        if (mCurrentMultiRepos.isEmpty()) return;

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 16);
        content.setPadding(pad, MobileUiKit.dp(this, 4), pad, MobileUiKit.dp(this, 20));

        TextView title = new TextView(this);
        title.setText("切换子仓库");
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(title, 16.5f, 700, true, -0.01f);
        content.addView(title);

        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);

        final Dialog[] dlgRef = new Dialog[1];
        for (int i = 0; i < mCurrentMultiRepos.size(); i++) {
            final int idx = i;
            final RepoItem repo = mCurrentMultiRepos.get(i);
            boolean isCurrent = (i == mCurrentRepoIndex);
            TextView row = new TextView(this);
            row.setText((isCurrent ? "✓  " : "") + repo.name);
            row.setTextColor(isCurrent ? MobileUiKit.COLOR_ACCENT_BRIGHT : MobileUiKit.COLOR_TEXT_PRIMARY);
            AuraFonts.apply(row, 14f, isCurrent ? 600 : 400, false, 0f);
            row.setPadding(MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 12),
                    MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 12));
            row.setBackground(MobileUiKit.rippleSmooth(
                    isCurrent ? AuraPalette.BLUE_SOFT : AuraPalette.FILL,
                    MobileUiKit.dp(this, 12),
                    isCurrent ? AuraPalette.BLUE : AuraPalette.HAIRLINE,
                    MobileUiKit.dp(this, isCurrent ? 1.2f : 0.8f)
            ));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    mCurrentRepoIndex = idx;
                    mRepoChip.setText(repo.name + " ▾");
                    loadConfigFromUrl(repo.url, true, false);
                }
            });
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = MobileUiKit.dp(this, 8);
            list.addView(row, rLp);
        }
        scroll.addView(list);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = MobileUiKit.dp(this, 8);
        content.addView(scroll, sLp);

        dlgRef[0] = MobileUiKit.createBottomSheetDialog(this, content, 0.72f);
        dlgRef[0].show();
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

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = MobileUiKit.dp(this, 16);
        content.setPadding(pad, MobileUiKit.dp(this, 4), pad, MobileUiKit.dp(this, 20));

        TextView title = new TextView(this);
        title.setText("选择直播源");
        title.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
        AuraFonts.apply(title, 16.5f, 700, true, -0.01f);
        content.addView(title);

        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);

        final Dialog[] dlgRef = new Dialog[1];
        for (final LiveSource live : cfg.lives) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 11),
                    MobileUiKit.dp(this, 14), MobileUiKit.dp(this, 11));
            row.setBackground(MobileUiKit.rippleSmooth(
                    AuraPalette.FILL,
                    MobileUiKit.dp(this, 12),
                    AuraPalette.HAIRLINE,
                    MobileUiKit.dp(this, 0.8f)
            ));

            LinearLayout nameRow = new LinearLayout(this);
            nameRow.setOrientation(LinearLayout.HORIZONTAL);
            nameRow.setGravity(Gravity.CENTER_VERTICAL);

            View dot = new View(this);
            dot.setBackground(MobileUiKit.smoothSurface(AuraPalette.LIVE_CYAN, MobileUiKit.dp(this, 3.5f), 0, 0f));
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                    MobileUiKit.dp(this, 7), MobileUiKit.dp(this, 7));
            dotLp.rightMargin = MobileUiKit.dp(this, 8);
            nameRow.addView(dot, dotLp);

            TextView nameTv = new TextView(this);
            nameTv.setText(live.name);
            nameTv.setTextColor(MobileUiKit.COLOR_LIVE_CYAN);
            AuraFonts.apply(nameTv, 14.5f, 600, false, 0f);
            nameTv.setSingleLine(true);
            nameRow.addView(nameTv);
            row.addView(nameRow);

            TextView urlTv = new TextView(this);
            urlTv.setText(live.url);
            urlTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
            AuraFonts.apply(urlTv, 11.5f, 400, false, 0f);
            urlTv.setSingleLine(true);
            urlTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.addView(urlTv);

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    openLiveSourceUrl(live.url, live.name);
                }
            });
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = MobileUiKit.dp(this, 8);
            list.addView(row, rLp);
        }
        scroll.addView(list);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = MobileUiKit.dp(this, 8);
        content.addView(scroll, sLp);

        dlgRef[0] = MobileUiKit.createBottomSheetDialog(this, content, 0.72f);
        dlgRef[0].show();
    }

    // ==================== Navigation to Child Screens ====================

    private static final int REQ_SOURCE_CONFIG = 1001;

    private void openConfigScreen() {
        Intent intent = new Intent(this, MobileSourceConfigActivity.class);
        startActivityForResult(intent, REQ_SOURCE_CONFIG);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SOURCE_CONFIG && resultCode == RESULT_OK && data != null) {
            String action = data.getStringExtra(MobileSourceConfigActivity.EXTRA_RESULT_ACTION);
            if (MobileSourceConfigActivity.ACTION_LOAD_SOURCE.equals(action)) {
                String url = data.getStringExtra(MobileSourceConfigActivity.EXTRA_RESULT_URL);
                boolean append = data.getBooleanExtra(MobileSourceConfigActivity.EXTRA_RESULT_APPEND, true);
                if (!TextUtils.isEmpty(url)) {
                    selectTab(TAB_HOME);
                    loadConfigFromUrl(url, false, append);
                }
            } else if (MobileSourceConfigActivity.ACTION_ACTIVE_CHANGED.equals(action)) {
                List<String> remaining = TVBoxSourceManager.getInstance(this).getActiveSubscriptionUrls();
                if (remaining.isEmpty()) {
                    resetToEmptySourceState();
                } else {
                    autoLoadLastSubscription();
                }
                if (mProfilePanel != null) {
                    mProfilePanel.refreshData();
                }
            }
        }
    }

    private void openLiveSourceUrl(final String liveUrl, final String liveName) {
        if (TextUtils.isEmpty(liveUrl)) return;
        TVBoxSourceManager.getInstance(this).saveLastLiveSource(liveUrl, liveName);
        if (M3UParser.isM3UUrl(liveUrl)) {
            setLoading(true, "正在解析直播列表…");
            M3UParser.parseM3UUrl(this, liveUrl, true, new M3UParser.Callback() {
                @Override
                public void onResult(List<PlaylistItemMeta> items, Exception error) {
                    setLoading(false, null);
                    if (items != null && !items.isEmpty()) {
                        MobileLivePlayerActivity.launchWithLiveList(MobileSourceHubActivity.this, items, -1);
                    } else {
                        List<PlaylistItemMeta> fallback = new ArrayList<>();
                        fallback.add(new PlaylistItemMeta(liveUrl, !TextUtils.isEmpty(liveName) ? liveName : "直播", "", "直播", true));
                        MobileLivePlayerActivity.launchWithLiveList(MobileSourceHubActivity.this, fallback, 0);
                    }
                }
            });
        } else {
            List<PlaylistItemMeta> single = new ArrayList<>();
            single.add(new PlaylistItemMeta(liveUrl, !TextUtils.isEmpty(liveName) ? liveName : "直播", "", "直播", true));
            MobileLivePlayerActivity.launchWithLiveList(this, single, 0);
        }
    }

    private void openDetailForVodItem(VodItem vod) {
        Site site = TVBoxSourceManager.getInstance(this).getCurrentSite();
        if (site == null || mLoadingConfig) return;
        MobilePlayerActivity.launchWithVod(this, vod, site);
    }

    private void setLoading(boolean loading, String status) {
        if (loading) {
            hideEmptyState();
            mLoadingStatusLabel.setText(!TextUtils.isEmpty(status) ? status : "加载中…");
            mLoadingOverlay.setVisibility(View.VISIBLE);
        } else {
            mLoadingOverlay.setVisibility(View.GONE);
        }
    }

    @Override
    public void onBackPressed() {
        if (mActiveTab == TAB_PROFILE) {
            selectTab(TAB_HOME);
            return;
        }
        if (mSearchBarRow.getVisibility() == View.VISIBLE) {
            closeSearchBar(false);
            return;
        }
        if (!TextUtils.isEmpty(mActiveSearchKeyword)) {
            clearActiveSearch();
            return;
        }
        if (!TextUtils.isEmpty(mSelectedCategoryId)) {
            mSelectedCategoryId = null;
            updateCategoryHighlight();
            Site site = TVBoxSourceManager.getInstance(this).getCurrentSite();
            if (site != null) {
                loadHomeForSite(site);
                return;
            }
        }
        super.onBackPressed();
    }

    // ==================== Mobile Poster Grid Adapter ====================

    private class PosterAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        private static final int VIEW_TYPE_POSTER = 0;
        private static final int VIEW_TYPE_FOOTER = 1;

        boolean hasFooter() {
            return !mVodItems.isEmpty();
        }

        boolean isFooterPosition(int position) {
            return hasFooter() && position == mVodItems.size();
        }

        void notifyFooterChanged() {
            if (hasFooter()) {
                notifyItemChanged(mVodItems.size());
            }
        }

        @Override
        public int getItemViewType(int position) {
            return isFooterPosition(position) ? VIEW_TYPE_FOOTER : VIEW_TYPE_POSTER;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            if (viewType == VIEW_TYPE_FOOTER) {
                LinearLayout footer = new LinearLayout(ctx);
                footer.setOrientation(LinearLayout.HORIZONTAL);
                footer.setGravity(Gravity.CENTER);
                footer.setPadding(0, MobileUiKit.dp(ctx, 16), 0, MobileUiKit.dp(ctx, 20));
                footer.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                ProgressBar pb = new ProgressBar(ctx, null, android.R.attr.progressBarStyleSmall);
                pb.setVisibility(View.GONE);
                LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                        MobileUiKit.dp(ctx, 18), MobileUiKit.dp(ctx, 18));
                pbLp.rightMargin = MobileUiKit.dp(ctx, 8);
                footer.addView(pb, pbLp);

                TextView label = new TextView(ctx);
                label.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
                AuraFonts.apply(label, 12.5f, 500, false, 0f);
                footer.addView(label);
                return new FooterVH(footer, pb, label);
            }

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            int m = MobileUiKit.dp(ctx, 5);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(m, m, m, MobileUiKit.dp(ctx, 8));
            card.setLayoutParams(lp);
            card.setClickable(true);
            card.setBackground(MobileUiKit.rippleSmooth(Color.TRANSPARENT, MobileUiKit.dp(ctx, 12), 0, 0f));

            // 2:3 Poster Frame (Aerial continuous-corner card with top-layer inner rim)
            FrameLayout posterBox = new MobileUiKit.MobilePosterFrame(ctx, 12f);

            TextView monogram = new TextView(ctx);
            monogram.setTextColor(AuraPalette.TERTIARY_LABEL);
            AuraFonts.apply(monogram, 26f, 700, true, 0f);
            monogram.setGravity(Gravity.CENTER);
            posterBox.addView(monogram, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            ImageView posterImg = new ImageView(ctx);
            posterImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            posterBox.addView(posterImg, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // Bottom gradient scrim for remark readability
            View bottomScrim = new View(ctx);
            bottomScrim.setBackground(MobileUiKit.verticalGradient(
                    Color.TRANSPARENT, 0xCC000000, 0f));
            posterBox.addView(bottomScrim, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, MobileUiKit.dp(ctx, 42), Gravity.BOTTOM));

            // Bottom-right crisp remark text
            TextView remarkTv = new TextView(ctx);
            remarkTv.setTextColor(AuraPalette.FOCUS);
            AuraFonts.apply(remarkTv, 10.5f, 600, false, 0f);
            remarkTv.setSingleLine(true);
            remarkTv.setEllipsize(TextUtils.TruncateAt.END);
            remarkTv.setPadding(MobileUiKit.dp(ctx, 6), MobileUiKit.dp(ctx, 2),
                    MobileUiKit.dp(ctx, 6), MobileUiKit.dp(ctx, 5));
            posterBox.addView(remarkTv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.END));
            remarkTv.setGravity(Gravity.END);

            card.addView(posterBox, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, mPosterHeightPx));

            // Title below poster
            TextView titleTv = new TextView(ctx);
            titleTv.setTextColor(MobileUiKit.COLOR_TEXT_PRIMARY);
            AuraFonts.apply(titleTv, 12.5f, 600, false, -0.005f);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tLp.topMargin = MobileUiKit.dp(ctx, 6);
            tLp.leftMargin = MobileUiKit.dp(ctx, 2);
            tLp.rightMargin = MobileUiKit.dp(ctx, 2);
            card.addView(titleTv, tLp);

            // Subtle meta subtitle
            TextView subTv = new TextView(ctx);
            subTv.setTextColor(MobileUiKit.COLOR_TEXT_SECONDARY);
            AuraFonts.apply(subTv, 10.5f, 400, false, 0f);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.topMargin = MobileUiKit.dp(ctx, 1);
            sLp.leftMargin = MobileUiKit.dp(ctx, 2);
            sLp.rightMargin = MobileUiKit.dp(ctx, 2);
            card.addView(subTv, sLp);

            return new PosterVH(card, posterBox, posterImg, monogram, bottomScrim, remarkTv, titleTv, subTv);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            if (holder instanceof FooterVH) {
                FooterVH fvh = (FooterVH) holder;
                if (mLoadingMore) {
                    fvh.spinner.setVisibility(View.VISIBLE);
                    fvh.label.setText("正在加载更多…");
                    fvh.itemView.setOnClickListener(null);
                } else if (mLoadMoreFailed) {
                    fvh.spinner.setVisibility(View.GONE);
                    fvh.label.setText("加载失败，点击重试");
                    fvh.itemView.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            loadNextPage();
                        }
                    });
                } else if (mCurrentPage < mTotalPages) {
                    fvh.spinner.setVisibility(View.GONE);
                    fvh.label.setText("上拉加载更多 (" + mCurrentPage + "/" + mTotalPages + ")");
                    fvh.itemView.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            loadNextPage();
                        }
                    });
                } else {
                    fvh.spinner.setVisibility(View.GONE);
                    fvh.label.setText("— 共 " + mVodItems.size() + " 部影片 —");
                    fvh.itemView.setOnClickListener(null);
                }
                return;
            }

            PosterVH pvh = (PosterVH) holder;
            // Ensure poster height stays synced across orientation changes
            ViewGroup.LayoutParams boxLp = pvh.posterBox.getLayoutParams();
            if (boxLp.height != mPosterHeightPx) {
                boxLp.height = mPosterHeightPx;
                pvh.posterBox.setLayoutParams(boxLp);
            }

            final VodItem item = mVodItems.get(position);
            String title = !TextUtils.isEmpty(item.vodName) ? item.vodName : "未知影片";
            pvh.titleTv.setText(title);
            pvh.monogramTv.setText(title.substring(0, 1));

            List<String> subParts = new ArrayList<>();
            if (!TextUtils.isEmpty(item.typeName)) subParts.add(item.typeName);
            if (!TextUtils.isEmpty(item.vodYear)) subParts.add(item.vodYear);
            if (!TextUtils.isEmpty(item.vodArea)) subParts.add(item.vodArea);
            pvh.subTv.setText(!subParts.isEmpty() ? TextUtils.join(" · ", subParts) : "影视");

            if (!TextUtils.isEmpty(item.vodRemarks)) {
                pvh.remarkTv.setText(item.vodRemarks);
                pvh.remarkTv.setVisibility(View.VISIBLE);
                pvh.bottomScrim.setVisibility(View.VISIBLE);
            } else {
                pvh.remarkTv.setVisibility(View.GONE);
                pvh.bottomScrim.setVisibility(View.GONE);
            }

            TVBoxSourceManager.getInstance(MobileSourceHubActivity.this).loadImage(item.vodPic, pvh.posterImg);

            pvh.itemView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openDetailForVodItem(item);
                }
            });
        }

        @Override
        public int getItemCount() {
            return mVodItems.size() + (hasFooter() ? 1 : 0);
        }

        class PosterVH extends RecyclerView.ViewHolder {
            final FrameLayout posterBox;
            final ImageView posterImg;
            final TextView monogramTv;
            final View bottomScrim;
            final TextView remarkTv;
            final TextView titleTv;
            final TextView subTv;

            PosterVH(View itemView,
                     FrameLayout posterBox,
                     ImageView posterImg,
                     TextView monogramTv,
                     View bottomScrim,
                     TextView remarkTv,
                     TextView titleTv,
                     TextView subTv) {
                super(itemView);
                this.posterBox = posterBox;
                this.posterImg = posterImg;
                this.monogramTv = monogramTv;
                this.bottomScrim = bottomScrim;
                this.remarkTv = remarkTv;
                this.titleTv = titleTv;
                this.subTv = subTv;
            }
        }

        class FooterVH extends RecyclerView.ViewHolder {
            final ProgressBar spinner;
            final TextView label;

            FooterVH(View itemView, ProgressBar spinner, TextView label) {
                super(itemView);
                this.spinner = spinner;
                this.label = label;
            }
        }
    }
}
