package com.douyinparse.app.ui;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.StaggeredGridLayoutManager;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.MultiTransformation;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.resource.bitmap.CenterCrop;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.douyinparse.app.App;
import com.douyinparse.app.R;
import com.douyinparse.app.cache.ParseOutcome;
import com.douyinparse.app.cache.ParseRepository;
import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.Quality;
import com.douyinparse.app.core.cookie.DouyinCookieProvider;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.download.DownloadNamingPolicy;
import com.douyinparse.app.download.DownloadTaskFactory;
import com.douyinparse.app.kuaishou.model.KuaishouWorkData;
import com.douyinparse.app.xhs.adapter.XhsParserAdapter;
import com.douyinparse.app.xhs.model.XhsWorkData;
import com.douyinparse.app.databinding.FragmentParseBinding;
import com.douyinparse.app.history.HistoryRecord;
import com.douyinparse.app.history.HistoryStore;
import com.douyinparse.app.util.CaptionUtils;
import com.douyinparse.app.util.DownloadCenter;
import com.douyinparse.app.util.DouyinLinks;
import com.douyinparse.app.util.Fmt;
import com.douyinparse.app.util.Prefs;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ParseFragment extends Fragment implements ImagePreviewDialogFragment.SaveListener {

    private FragmentParseBinding b;
    private Context appContext;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private static final Pattern HASHTAG = Pattern.compile("#[^\\s#]+");

    private Aweme current;
    private XhsWorkData currentXhs;
    private KuaishouWorkData currentKuaishou;
    private UnifiedParseResult currentUnified;
    private final List<String> currentXhsImageUrls = new ArrayList<>();
    private final Set<Integer> currentXhsLiveIndexes = new LinkedHashSet<>();
    private final List<String> currentKuaishouImageUrls = new ArrayList<>();
    private int qualityIndex = 0;
    private String pendingLink;
    private String pendingLoadCacheLink;
    private String clipboardLink;
    private String handledClipboardLink;
    private String cachedClipRawText;
    private String cachedClipLink;
    private ClipboardManager clipboardManager;
    private ClipboardManager.OnPrimaryClipChangedListener clipboardChangedListener;
    private ViewTreeObserver.OnWindowFocusChangeListener windowFocusListener;
    private AlbumAdapter albumAdapter;
    private DownloadCenter.Listener downloadListener;

    private BottomSheetDialog downloadSheet;
    private DownloadTaskAdapter sheetAdapter;
    private DownloadCenter.Listener sheetListener;
    private TextView sheetSummary;
    private MaterialButton sheetClear;
    private RecyclerView sheetList;
    private ActivityResultLauncher<String> storagePermission;
    private Runnable pendingStorageAction;

    private boolean selectionMode;
    private final Set<Integer> selected = new LinkedHashSet<>();

    private static final String STATE_ACTIVE_LINK = "parse_active_link";
    private ParseCacheEntry activeEntry;
    private String activeNoticePrefix;
    private boolean parseInFlight;
    private String activeRequestKey = "";
    private String activeRequestToken = "";
    private int viewGeneration;
    private final Set<String> handledStaleMediaTasks = new HashSet<>();

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        storagePermission = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),
                granted -> {
                    Runnable grantedAction = pendingStorageAction;
                    pendingStorageAction = null;
                    if (granted) {
                        if (grantedAction != null) {
                            grantedAction.run();
                        } else {
                            startDownload();
                        }
                    } else {
                        toast(getString(R.string.permission_needed));
                    }
                });
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        b = FragmentParseBinding.inflate(inflater, container, false);
        return b.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewGeneration++;
        appContext = requireContext().getApplicationContext();
        applyScrollInsets();

        windowFocusListener = hasFocus -> {
            if (hasFocus && isAdded() && !isHidden() && isResumed()) {
                detectClipboard();
            }
        };
        b.getRoot().getViewTreeObserver().addOnWindowFocusChangeListener(windowFocusListener);

        b.inputText.setSingleLine(true);
        b.inputText.setMaxLines(1);
        b.inputText.setHorizontallyScrolling(true);
        b.inputText.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.inputText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        b.inputText.setEllipsize(null);
        b.inputText.setOnFocusChangeListener((v, hasFocus) -> {
            if (b != null) {
                b.inputField.setSelected(hasFocus);
            }
        });
        b.inputText.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (b == null) {
                    return;
                }
                if (b.clipboardHint.getVisibility() == View.VISIBLE
                        && (clipboardLink == null || s == null
                        || !s.toString().contains(clipboardLink))) {
                    b.clipboardHint.setVisibility(View.GONE);
                }
                updateUiState();
            }
        });

        albumAdapter = new AlbumAdapter(new AlbumAdapter.Listener() {
            @Override
            public void onClick(int position, String url) {
                if (selectionMode) {
                    toggleSelection(position);
                } else {
                    openImagePreview(position);
                }
            }

            @Override
            public void onLongClick(int position) {
                enterSelection(position);
            }
        });
        StaggeredGridLayoutManager albumLayout = new StaggeredGridLayoutManager(
                2, StaggeredGridLayoutManager.VERTICAL);
        albumLayout.setGapStrategy(StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS);
        b.albumGrid.setLayoutManager(albumLayout);
        b.albumGrid.addItemDecoration(new AlbumWaterfallSpacing(dp(8)));
        b.albumGrid.setAdapter(albumAdapter);

        b.btnHeaderDownload.setOnClickListener(v -> showDownloadSheet());

        b.btnParse.setOnClickListener(v -> startParse());
        b.btnRetry.setOnClickListener(v -> startParse());
        b.btnCacheRefresh.setOnClickListener(v -> refreshParse());
        b.btnClear.setOnClickListener(v -> clearInput());
        b.btnHeaderSettings.setOnClickListener(v -> openSettings());
        b.btnErrorSettings.setOnClickListener(v -> openSettings());
        b.btnPaste.setOnClickListener(v -> pasteFromClipboard());
        b.clipboardHint.setOnClickListener(v -> {
            if (clipboardLink != null) {
                fillLink(clipboardLink);
                b.clipboardHint.setVisibility(View.GONE);
            }
        });
        b.btnCopy.setOnClickListener(v -> {
            if (selectionMode) {
                selectAll();
            } else {
                copyLink();
            }
        });
        b.btnDownload.setOnClickListener(v -> onDownloadClick());
        b.albumCancel.setOnClickListener(v -> exitSelection());
        b.qualityGroup.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) {
                return;
            }
            View chip = group.findViewById(checkedId);
            if (chip != null && chip.getTag() instanceof Integer) {
                qualityIndex = (Integer) chip.getTag();
                renderSelectedQuality();
            }
        });

        downloadListener = this::renderDownload;
        DownloadCenter.get(appContext).addListener(downloadListener);
        applyStaleMediaMarks(DownloadCenter.get(appContext).snapshot());

        if (activeEntry != null && b != null) {
            renderEntry(activeEntry, false, false, getString(R.string.parse_cache_used));
        } else if (savedInstanceState != null) {
            String savedLink = savedInstanceState.getString(STATE_ACTIVE_LINK);
            if (savedLink != null && !savedLink.trim().isEmpty()) {
                fillLink(savedLink);
                loadCachedOnly(savedLink, false);
            }
        }
        if (pendingLink != null) {
            fillLink(pendingLink);
        }
        if (pendingLoadCacheLink != null) {
            String link = pendingLoadCacheLink;
            pendingLoadCacheLink = null;
            fillLink(link);
            loadCachedOnly(link, true);
        }
        // 避免进入解析页时输入框自动获焦并弹出键盘；用户点按输入框后再进入编辑态
        b.getRoot().setFocusableInTouchMode(true);
        b.getRoot().requestFocus();
        updateUiState();
    }

    @Override
    public void onResume() {
        super.onResume();
        startClipboardObserver();
        detectClipboard();
    }

    /**
     * 滚动视口止于悬浮导航上方；Android 15+ 强制 edge-to-edge 时窗口不会因 IME 缩小，
     * 需额外追加键盘高度。Android 8–14 由 adjustResize 缩小窗口，不重复叠加 IME 高度。
     */
    private void applyScrollInsets() {
        final int basePadding = b.scrollContent.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(b.scrollContent, (v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            int systemBottom = Math.max(bars.bottom, 0);
            int imeBottom = Math.max(ime.bottom, 0);
            boolean edgeToEdgeIme = Build.VERSION.SDK_INT >= 35;
            int imeMargin = dp(12);
            int bottomPadding = computeScrollBottomPadding(basePadding, systemBottom,
                    imeBottom, imeMargin, edgeToEdgeIme);
            if (v.getPaddingBottom() != bottomPadding) {
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(),
                        v.getPaddingRight(), bottomPadding);
            }
            if (edgeToEdgeIme && imeBottom > 0 && b != null && b.inputText.hasFocus()) {
                v.post(() -> {
                    if (b == null || !b.inputText.hasFocus()) {
                        return;
                    }
                    Rect rect = new Rect(0, 0, b.parseActionContainer.getWidth(),
                            b.parseActionContainer.getHeight());
                    b.parseActionContainer.requestRectangleOnScreen(rect, true);
                });
            }
            return insets;
        });
    }

    @VisibleForTesting
    public static int computeScrollBottomPadding(int basePadding, int systemBottom,
                                                 int imeBottom, int imeMargin, boolean edgeToEdge) {
        int bottomPadding = Math.max(basePadding, 0) + Math.max(systemBottom, 0);
        if (edgeToEdge && imeBottom > 0) {
            bottomPadding = Math.max(bottomPadding, imeBottom + Math.max(imeMargin, 0));
        }
        return bottomPadding;
    }

    @Override
    public void onPause() {
        stopClipboardObserver();
        super.onPause();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden && isResumed()) {
            detectClipboard();
        }
    }

    @Override
    public void onDestroyView() {
        // 页面销毁/切 Tab 不取消正在进行的请求：请求完成后写缓存，重新进入只读缓存，避免重复解析。
        viewGeneration++;
        parseInFlight = false;
        activeRequestKey = "";
        activeRequestToken = "";
        super.onDestroyView();
        if (sheetListener != null) {
            DownloadCenter.get(appContext).removeListener(sheetListener);
            sheetListener = null;
        }
        dismissDownloadSheet();
        downloadSheet = null;
        sheetAdapter = null;
        sheetSummary = null;
        sheetClear = null;
        sheetList = null;
        if (windowFocusListener != null && b != null) {
            b.getRoot().getViewTreeObserver().removeOnWindowFocusChangeListener(windowFocusListener);
            windowFocusListener = null;
        }
        DownloadCenter.get(appContext).removeListener(downloadListener);
        b = null;
    }

    public void fillLink(String text) {
        pendingLink = text;
        if (b == null || text == null) {
            return;
        }
        b.inputText.setText(text);
        b.inputText.setSelection(0);
        b.inputText.scrollTo(0, 0);
        b.clipboardHint.setVisibility(View.GONE);
        updateUiState();
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (activeEntry != null) {
            String link = activeEntry.normalizedUrl;
            if (link == null || link.trim().isEmpty()) {
                link = activeEntry.resolvedUrl;
            }
            if (link == null || link.trim().isEmpty()) {
                link = activeEntry.originalUrl;
            }
            if (link != null && !link.trim().isEmpty()) {
                outState.putString(STATE_ACTIVE_LINK, link);
            }
        }
    }

    /** 历史页点按后调用：填入链接并只读取本地解析缓存，不自动请求平台。 */
    public void parseLink(String text) {
        fillLink(text);
        if (b == null) {
            pendingLoadCacheLink = text;
        } else {
            loadCachedOnly(text, true);
        }
    }

    private void openSettings() {
        if (requireActivity() instanceof com.douyinparse.app.MainActivity) {
            ((com.douyinparse.app.MainActivity) requireActivity()).selectTab(2);
        }
    }

    private void showLoginRequired() {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.parse_login_required_title)
                .setMessage(R.string.parse_login_required_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.account_login_now, (dialog, which) -> openSettings())
                .show();
    }

    private void clearInput() {
        if (b == null) {
            return;
        }
        // 清空输入即开启新的页面显示代次，取消/迟到回调不得再改写已清空页面。
        viewGeneration++;
        if (parseInFlight && activeRequestKey != null && !activeRequestKey.isEmpty()
                && activeRequestToken != null && !activeRequestToken.isEmpty()) {
            ParseRepository repository = App.cacheRepository();
            if (repository != null) {
                // 只取消当前页面这一次 submit/refresh 的请求，不误伤同 key 下页面重建前仍在运行的旧请求。
                repository.cancelRequest(activeRequestKey, activeRequestToken);
            }
        }
        parseInFlight = false;
        activeRequestKey = "";
        activeRequestToken = "";
        exitSelection();
        b.inputText.setText("");
        clipboardLink = null;
        b.clipboardHint.setVisibility(View.GONE);
        b.resultCard.setVisibility(View.GONE);
        b.errorCard.setVisibility(View.GONE);
        b.statusCard.setVisibility(View.GONE);
        hideCacheNotice();
        activeEntry = null;
        activeNoticePrefix = null;
        current = null;
        currentXhs = null;
        currentKuaishou = null;
        currentUnified = null;
        currentXhsImageUrls.clear();
        currentXhsLiveIndexes.clear();
        currentKuaishouImageUrls.clear();
        b.parseLoadingOverlay.setVisibility(View.GONE);
        resetParseButton();
        updateUiState();
    }

    // ---- 解析 ----

    private void startParse() {
        if (b == null || parseInFlight) {
            return;
        }
        String text = b.inputText.getText() == null ? "" : b.inputText.getText().toString().trim();
        PlatformRouteResult route = App.parser().inspect(text);
        if (!route.isSuccess()) {
            toast(getString(legacyValidationMessageRes(route)));
            return;
        }
        ParseRepository repository = App.cacheRepository();
        if (repository == null) {
            finishError("解析服务暂不可用，请稍后重试");
            return;
        }
        // 先纯本地查缓存：命中（含 TTL 过期）直接展示，不弹登录门禁、不显示解析 loading、不联网。
        ParseOutcome cached = repository.loadCached(text);
        if (cached.type == ParseOutcome.Type.CACHE_HIT || cached.type == ParseOutcome.Type.ERROR) {
            applyOutcome(cached);
            return;
        }
        if (route.platform == PlatformType.DOUYIN) {
            String cookie = new DouyinCookieProvider().getCookie(requireContext());
            if (cookie == null || cookie.trim().isEmpty()) {
                showLoginRequired();
                return;
            }
        }
        exitSelection();
        b.resultCard.setVisibility(View.GONE);
        b.errorCard.setVisibility(View.GONE);
        hideCacheNotice();
        parseInFlight = true;
        activeRequestKey = "";
        activeRequestToken = "";
        showLoading(getString(R.string.resolving_link));
        ParseRepository.RequestId requestId = repository.submitWithRequestId(text, outcomeListener());
        if (requestId != null) {
            activeRequestKey = requestId.requestKey;
            activeRequestToken = requestId.requestToken;
        }
    }

    /** 历史点击/页面恢复入口：只读缓存，未命中仅保留输入框并提示，绝不自动发起解析。 */
    private void loadCachedOnly(String text, boolean toastOnMiss) {
        if (b == null || parseInFlight) {
            return;
        }
        ParseRepository repository = App.cacheRepository();
        if (repository == null) {
            return;
        }
        ParseOutcome outcome = repository.loadCached(text);
        if (outcome.type == ParseOutcome.Type.CACHE_HIT
                || outcome.type == ParseOutcome.Type.ERROR) {
            applyOutcome(outcome);
            return;
        }
        resetDisplayedResult();
        updateUiState();
        if (toastOnMiss && outcome.errorMessage != null
                && !outcome.errorMessage.trim().isEmpty()) {
            toast(outcome.errorMessage);
        }
    }

    private void refreshParse() {
        if (b == null || parseInFlight || activeEntry == null) {
            return;
        }
        ParseRepository repository = App.cacheRepository();
        if (repository == null) {
            return;
        }
        parseInFlight = true;
        activeRequestKey = activeEntry.cacheKey == null ? "" : activeEntry.cacheKey;
        activeRequestToken = "";
        showRefreshingNotice();
        showLoading(getString(R.string.parse_cache_refreshing));
        ParseRepository.RequestId requestId = repository.refreshWithRequestId(
                activeEntry, outcomeListener());
        if (requestId != null) {
            activeRequestKey = requestId.requestKey;
            activeRequestToken = requestId.requestToken;
        }
    }

    private ParseRepository.Listener outcomeListener() {
        final int generation = viewGeneration;
        return outcome -> ui.post(() -> {
            if (b == null || !isAdded() || generation != viewGeneration) {
                return;
            }
            applyOutcome(outcome);
        });
    }

    private void applyOutcome(ParseOutcome outcome) {
        if (outcome == null || b == null) {
            return;
        }
        switch (outcome.type) {
            case LOADING:
                parseInFlight = true;
                if (outcome.requestKey != null && !outcome.requestKey.isEmpty()) {
                    activeRequestKey = outcome.requestKey;
                }
                if (outcome.refreshing && activeEntry != null) {
                    b.errorCard.setVisibility(View.GONE);
                    showRefreshingNotice();
                    showLoading(getString(R.string.parse_cache_refreshing));
                } else {
                    b.resultCard.setVisibility(View.GONE);
                    b.errorCard.setVisibility(View.GONE);
                    hideCacheNotice();
                    showLoading(getString(R.string.resolving_link));
                }
                break;
            case CACHE_HIT:
                parseInFlight = false;
                activeRequestKey = "";
                activeRequestToken = "";
                hideLoading();
                renderEntry(outcome.entry, false, true, getString(R.string.parse_cache_used));
                break;
            case SUCCESS:
                parseInFlight = false;
                activeRequestKey = "";
                activeRequestToken = "";
                hideLoading();
                String successPrefix = outcome.refreshed
                        ? getString(R.string.parse_cache_refreshed)
                        : getString(R.string.parse_cache_success);
                renderEntry(outcome.entry, true, true, successPrefix);
                break;
            case LOCAL_MISS:
                parseInFlight = false;
                activeRequestKey = "";
                activeRequestToken = "";
                hideLoading();
                hideCacheNotice();
                updateUiState();
                break;
            case ERROR:
                parseInFlight = false;
                activeRequestKey = "";
                activeRequestToken = "";
                hideLoading();
                if (outcome.hasFallback() || outcome.entry != null) {
                    activeEntry = outcome.entry;
                    b.resultCard.setVisibility(View.VISIBLE);
                    b.errorCard.setVisibility(View.GONE);
                    String message = outcome.errorMessage == null
                            || outcome.errorMessage.trim().isEmpty()
                            ? "解析失败" : outcome.errorMessage.trim();
                    showRefreshFailedNotice(message);
                    updateUiState();
                    return;
                }
                activeEntry = null;
                activeNoticePrefix = null;
                if (XhsParserAdapter.ERROR_NOT_INTEGRATED.equals(outcome.errorCode)) {
                    showXhsNotIntegrated(outcome.errorMessage);
                } else {
                    showError(formatErrorMessage(outcome), outcome);
                }
                break;
            default:
                break;
        }
    }

    private void resetDisplayedResult() {
        activeEntry = null;
        activeNoticePrefix = null;
        exitSelection();
        current = null;
        currentXhs = null;
        currentKuaishou = null;
        currentUnified = null;
        currentXhsImageUrls.clear();
        currentXhsLiveIndexes.clear();
        currentKuaishouImageUrls.clear();
        if (b != null) {
            b.resultCard.setVisibility(View.GONE);
            b.errorCard.setVisibility(View.GONE);
            hideCacheNotice();
            hideLoading();
        }
    }

    private void renderEntry(ParseCacheEntry entry, boolean recordHistory, boolean clearInput,
                             String noticePrefix) {
        if (b == null || entry == null || entry.result == null) {
            finishError("解析结果不可用，请重新解析");
            return;
        }
        activeEntry = entry;
        UnifiedParseResult result = entry.result;
        if (result.douyinAweme != null) {
            currentUnified = result;
            bind(result.douyinAweme, recordHistory, clearInput);
        } else if (result.platformType == PlatformType.XHS && result.xhsData != null) {
            bindXhs(result, recordHistory, clearInput);
        } else if (result.platformType == PlatformType.KUAISHOU && result.kuaishouData != null) {
            bindKuaishou(result, recordHistory, clearInput);
        } else {
            finishError("暂不支持展示该平台结果");
            return;
        }
        showCacheNoticeForEntry(noticePrefix);
    }

    private void showCacheNoticeForEntry(String prefix) {
        if (b == null || activeEntry == null) {
            hideCacheNotice();
            return;
        }
        long now = System.currentTimeMillis();
        List<String> lines = new ArrayList<>();
        if (prefix != null && !prefix.trim().isEmpty()) {
            activeNoticePrefix = prefix.trim();
        } else if (activeNoticePrefix == null || activeNoticePrefix.trim().isEmpty()) {
            activeNoticePrefix = getString(R.string.parse_cache_used);
        }
        lines.add(activeNoticePrefix);
        if (activeEntry.isStale(now)) {
            lines.add(getString(R.string.parse_cache_stale));
        }
        if (ParseOutcome.mediaWarning(activeEntry, now)) {
            lines.add(getString(R.string.parse_cache_media_warning));
        }
        b.cacheNotice.setVisibility(View.VISIBLE);
        b.cacheNoticeText.setText(TextUtils.join("\n", lines));
        b.btnCacheRefresh.setVisibility(View.VISIBLE);
        b.btnCacheRefresh.setEnabled(!parseInFlight);
    }

    private void showRefreshingNotice() {
        if (b == null || activeEntry == null) {
            return;
        }
        b.cacheNotice.setVisibility(View.VISIBLE);
        b.cacheNoticeText.setText(R.string.parse_cache_refreshing);
        b.btnCacheRefresh.setVisibility(View.VISIBLE);
        b.btnCacheRefresh.setEnabled(false);
    }

    private void showRefreshFailedNotice(String message) {
        if (b == null || activeEntry == null) {
            return;
        }
        long now = System.currentTimeMillis();
        List<String> lines = new ArrayList<>();
        lines.add(getString(R.string.parse_cache_refresh_failed,
                message == null ? "解析失败" : message));
        if (activeEntry.isStale(now)) {
            lines.add(getString(R.string.parse_cache_stale));
        }
        if (ParseOutcome.mediaWarning(activeEntry, now)) {
            lines.add(getString(R.string.parse_cache_media_warning));
        }
        b.cacheNotice.setVisibility(View.VISIBLE);
        b.cacheNoticeText.setText(TextUtils.join("\n", lines));
        b.btnCacheRefresh.setVisibility(View.VISIBLE);
        b.btnCacheRefresh.setEnabled(!parseInFlight);
    }

    private void hideCacheNotice() {
        if (b == null) {
            return;
        }
        b.cacheNotice.setVisibility(View.GONE);
        b.btnCacheRefresh.setEnabled(false);
    }

    private String formatErrorMessage(ParseOutcome outcome) {
        String message = outcome.errorMessage == null || outcome.errorMessage.trim().isEmpty()
                ? "解析失败，请稍后重试" : outcome.errorMessage.trim();
        if (outcome.accessRestricted) {
            return message.startsWith("平台访问受限")
                    ? message : getString(R.string.parse_error_access_restricted, message);
        }
        if (outcome.rateLimited) {
            String text = message.startsWith("平台请求过于频繁")
                    ? message : getString(R.string.parse_error_rate_limited, message);
            if (outcome.retryAfterMillis > 0) {
                long seconds = Math.max(1L, (outcome.retryAfterMillis + 999L) / 1000L);
                text = text + "，" + getString(R.string.parse_error_retry_after, seconds);
            }
            return text;
        }
        if (outcome.cookieInvalid
                && !message.contains("Cookie") && !message.contains("登录")) {
            return getString(R.string.parse_error_cookie_invalid, message);
        }
        return message;
    }

    private void showError(String message, ParseOutcome outcome) {
        if (b == null) {
            return;
        }
        hideLoading();
        b.errorCard.setVisibility(View.VISIBLE);
        b.resultCard.setVisibility(View.GONE);
        String safeMessage = message == null ? "" : message.trim();
        String text = safeMessage;
        if ((outcome == null || (!outcome.rateLimited && !outcome.accessRestricted))
                && (safeMessage.contains("空响应")
                || safeMessage.toLowerCase(Locale.ROOT).contains("cookie"))) {
            text = text + "\n\n" + getString(R.string.need_cookie_tip);
        }
        b.errorText.setText(text);
        applyErrorAppearance(safeMessage, outcome);
        updateUiState();
    }

    /** 未接入平台明确提示，不渲染任何伪造结果。 */
    private void showXhsNotIntegrated(String message) {
        if (b == null) {
            return;
        }
        hideLoading();
        b.resultCard.setVisibility(View.GONE);
        b.errorCard.setVisibility(View.VISIBLE);
        String text = message == null || message.trim().isEmpty()
                ? getString(R.string.xhs_not_integrated) : message;
        b.errorText.setText(text);
        applyErrorAppearance(text);
        updateUiState();
    }

    /** 兼容原有抖音错误文案测试；未知域名仍保持明确拒绝，不误判为其他平台。 */
    private int legacyValidationMessageRes(PlatformRouteResult route) {
        switch (route.error) {
            case EMPTY:
                return R.string.parse_link_empty;
            case MULTIPLE_URLS:
                return R.string.parse_link_mixed;
            case UNSUPPORTED_HOST:
                return R.string.parse_link_non_douyin;
            case INVALID_URL:
            case UNSUPPORTED_SCHEME:
            case USERINFO_NOT_ALLOWED:
            case INVALID_PORT:
            default:
                return R.string.parse_link_invalid_format;
        }
    }

    private void finishError(String message) {
        ui.post(() -> {
            if (b == null) {
                return;
            }
            hideLoading();
            b.errorCard.setVisibility(View.VISIBLE);
            b.resultCard.setVisibility(View.GONE);
            String safeMessage = message == null ? "" : message.trim();
            String text = safeMessage;
            if (safeMessage.contains("空响应")
                    || safeMessage.toLowerCase(Locale.ROOT).contains("cookie")) {
                text = text + "\n\n" + getString(R.string.need_cookie_tip);
            }
            b.errorText.setText(text);
            applyErrorAppearance(safeMessage);
            updateUiState();
        });
    }

    /** 结果封面统一 16dp 圆角，仅做显示裁切，不改变封面地址与下载数据。 */
    private void loadCover(String url) {
        int radius = Math.round(16 * getResources().getDisplayMetrics().density);
        Glide.with(this)
                .load(url)
                .transform(new MultiTransformation<>(new CenterCrop(), new RoundedCorners(radius)))
                .into(b.cover);
    }

    /** 兼容测试/旧调用的默认绑定：视为一次新解析成功，保存历史并清空输入框。 */
    private void bind(Aweme aweme) {
        if (b == null || aweme == null) {
            return;
        }
        activeEntry = null;
        activeNoticePrefix = null;
        currentUnified = UnifiedParseResult.fromDouyin(
                aweme.pageUrl(), aweme.pageUrl(), aweme);
        bind(aweme, true, true);
        hideCacheNotice();
    }

    private void bind(Aweme aweme, boolean recordHistory, boolean clearInput) {
        if (b == null || aweme == null) {
            return;
        }
        if (currentUnified == null || currentUnified.douyinAweme != aweme) {
            currentUnified = UnifiedParseResult.fromDouyin(
                    aweme.pageUrl(), aweme.pageUrl(), aweme);
        }
        current = aweme;
        currentXhs = null;
        currentKuaishou = null;
        currentXhsImageUrls.clear();
        currentXhsLiveIndexes.clear();
        currentKuaishouImageUrls.clear();
        qualityIndex = 0;
        exitSelection();

        loadCover(aweme.coverUrl);
        String name = aweme.authorName == null || aweme.authorName.isEmpty() ? "抖音用户" : aweme.authorName;
        b.author.setText(name);
        b.avatar.setText(name.substring(0, 1));
        loadAuthorAvatar(aweme.authorAvatar);
        bindPlatformBadge(PlatformType.DOUYIN);
        String date = Fmt.date(aweme.createTime);
        String douyin = getString(R.string.parse_platform_douyin);
        b.publishTime.setText(date == null || date.trim().isEmpty()
                ? douyin : getString(R.string.parse_time_with_platform, date.trim(), douyin));
        String rawDesc = aweme.desc == null ? "" : aweme.desc.trim();
        String copyDesc = CaptionUtils.forCopy(rawDesc);
        boolean hasDesc = !rawDesc.isEmpty();
        boolean canCopy = !copyDesc.isEmpty();
        boolean album = aweme.isAlbum() && aweme.album != null;
        bindDescription(rawDesc, album ? 2 : 3);
        b.descCopyHint.setVisibility(canCopy ? View.VISIBLE : View.GONE);
        b.desc.setClickable(hasDesc);
        b.desc.setOnClickListener(hasDesc ? v -> copyCaption() : null);
        b.descCopyHint.setOnClickListener(canCopy ? v -> copyCaption() : null);
        b.stats.setText("赞 " + Fmt.count(aweme.diggCount)
                + "   ·   评论 " + Fmt.count(aweme.commentCount)
                + "   ·   分享 " + Fmt.count(aweme.shareCount));

        if (album) {
            b.descCopyHint.setVisibility(View.GONE);
            b.coverFrame.setVisibility(View.GONE);
            b.typeBadge.setText(getString(R.string.type_album));
            b.qualityLayout.setVisibility(View.GONE);
            b.albumSection.setVisibility(View.VISIBLE);
            b.albumHint.setVisibility(View.VISIBLE);
            b.albumTitle.setText(getString(aweme.album.live ? R.string.album_live : R.string.album_title,
                    aweme.album.count()));
            Set<Integer> liveIndexes = new LinkedHashSet<>();
            if (aweme.album.live) {
                List<String> displayUrls = aweme.album.displayUrls();
                for (int i = 0; i < displayUrls.size(); i++) {
                    if (aweme.album.liveVideoPairAt(i, displayUrls.get(i)) != null) {
                        liveIndexes.add(i);
                    }
                }
            }
            albumAdapter.submit(aweme.album.displayUrls(), liveIndexes);
            b.btnDownload.setText(getString(R.string.download_album_count, aweme.album.count()));
            b.btnDownload.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_download));
            b.footerResultNote.setText(R.string.parse_footer_album);
        } else {
            b.coverFrame.setVisibility(View.VISIBLE);
            String duration = aweme.durationText();
            b.typeBadge.setText(duration.isEmpty()
                    ? getString(R.string.type_video)
                    : getString(R.string.type_badge_format, getString(R.string.type_video), duration));
            b.albumSection.setVisibility(View.GONE);
            b.qualityLayout.setVisibility(View.VISIBLE);
            b.coverQuality.setVisibility(View.VISIBLE);
            buildQualityChips(aweme.qualities);
            b.btnDownload.setText(R.string.download);
            b.btnDownload.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_download));
            b.footerResultNote.setText(R.string.parse_footer_video);
        }
        b.resultCard.setVisibility(View.VISIBLE);
        if (recordHistory) {
            saveHistory(aweme);
        }
        if (clearInput) {
            clearInputAfterParseSuccess();
        }
        b.scrollContent.scrollTo(0, 0);
        updateUiState();
    }

    /** 兼容旧调用/测试的默认绑定：保存历史并清空输入框。 */
    private void bindXhs(UnifiedParseResult result) {
        if (b == null || result == null || result.xhsData == null) {
            return;
        }
        activeEntry = null;
        activeNoticePrefix = null;
        currentUnified = result;
        bindXhs(result, true, true);
        hideCacheNotice();
    }

    /** 渲染小红书统一结果；复用主工程结果卡片、图集多选与下载中心，不复制原小红书页面。 */
    private void bindXhs(UnifiedParseResult result, boolean recordHistory, boolean clearInput) {
        if (b == null || result == null || result.xhsData == null) {
            return;
        }
        XhsWorkData data = result.xhsData;
        current = null;
        currentXhs = data;
        currentKuaishou = null;
        currentUnified = result;
        currentXhsImageUrls.clear();
        currentXhsLiveIndexes.clear();
        currentKuaishouImageUrls.clear();
        for (UnifiedMediaItem item : data.mediaResources) {
            if (item != null && "image".equals(item.mediaType)
                    && item.url != null && !item.url.trim().isEmpty()
                    && !currentXhsImageUrls.contains(item.url)) {
                int imageIndex = currentXhsImageUrls.size();
                currentXhsImageUrls.add(item.url);
                if (item.hasLiveVideo()) {
                    currentXhsLiveIndexes.add(imageIndex);
                }
            }
        }
        boolean xhsAlbum = !currentXhsImageUrls.isEmpty();
        qualityIndex = 0;
        exitSelection();

        if (data.coverUrl != null && !data.coverUrl.isEmpty()) {
            loadCover(data.coverUrl);
        } else {
            b.cover.setImageDrawable(null);
        }
        String name = data.authorName == null || data.authorName.trim().isEmpty()
                ? "小红书用户" : data.authorName.trim();
        b.author.setText(name);
        b.avatar.setText(name.substring(0, 1));
        loadAuthorAvatar(data.authorAvatar);
        bindPlatformBadge(PlatformType.XHS);
        b.publishTime.setText(R.string.parse_platform_xhs);

        String title = data.title == null ? "" : data.title.trim();
        String body = data.description == null ? "" : data.description.trim();
        StringBuilder caption = new StringBuilder();
        if (!title.isEmpty()) {
            caption.append(title);
        }
        if (!body.isEmpty() && !body.equals(title)) {
            if (caption.length() > 0) {
                caption.append('\n');
            }
            caption.append(body);
        }
        if (!data.tags.isEmpty()) {
            if (caption.length() > 0) {
                caption.append('\n');
            }
            for (int i = 0; i < data.tags.size(); i++) {
                if (i > 0) {
                    caption.append(' ');
                }
                caption.append('#').append(data.tags.get(i));
            }
        }
        String rawDesc = caption.toString();
        bindDescription(rawDesc, xhsAlbum ? 2 : 3);
        boolean hasDesc = !rawDesc.isEmpty();
        b.descCopyHint.setVisibility(hasDesc ? View.VISIBLE : View.GONE);
        b.desc.setClickable(hasDesc);
        b.desc.setOnClickListener(hasDesc ? v -> copyCaption() : null);
        b.descCopyHint.setOnClickListener(hasDesc ? v -> copyCaption() : null);
        b.stats.setText("赞 " + Fmt.count(data.likedCount)
                + "   ·   收藏 " + Fmt.count(data.collectedCount)
                + "   ·   评论 " + Fmt.count(data.commentCount));

        if (xhsAlbum) {
            b.descCopyHint.setVisibility(View.GONE);
            b.coverFrame.setVisibility(View.GONE);
            b.typeBadge.setText(getString(R.string.type_album));
            b.qualityLayout.setVisibility(View.GONE);
            b.albumSection.setVisibility(View.VISIBLE);
            b.albumHint.setVisibility(View.VISIBLE);
            b.albumTitle.setText(getString(currentXhsLiveIndexes.isEmpty()
                    ? R.string.album_title : R.string.album_live, currentXhsImageUrls.size()));
            albumAdapter.submit(currentXhsImageUrls, currentXhsLiveIndexes);
            b.btnDownload.setText(getString(R.string.download_album_count,
                    currentXhsImageUrls.size()));
            b.btnDownload.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_download));
            b.footerResultNote.setText(R.string.parse_footer_album);
        } else {
            b.coverFrame.setVisibility(View.VISIBLE);
            b.typeBadge.setText(getString(R.string.type_video));
            b.albumSection.setVisibility(View.GONE);
            b.qualityLayout.setVisibility(View.GONE);
            b.coverQuality.setVisibility(View.GONE);
            b.btnDownload.setText(R.string.download);
            b.btnDownload.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_download));
            b.footerResultNote.setText(R.string.parse_footer_video);
        }
        b.resultCard.setVisibility(View.VISIBLE);
        if (recordHistory) {
            saveHistoryXhs(result);
        }
        if (clearInput) {
            clearInputAfterParseSuccess();
        }
        b.scrollContent.scrollTo(0, 0);
        updateUiState();
    }

    private void saveHistoryXhs(UnifiedParseResult result) {
        XhsWorkData data = result.xhsData;
        if (data == null) {
            return;
        }
        String workId = data.workId == null ? "" : data.workId.trim();
        String url = data.sourceUrl != null && !data.sourceUrl.trim().isEmpty()
                ? data.sourceUrl.trim() : result.originalUrl;
        if (workId.isEmpty()) {
            workId = url;
        }
        if (workId.isEmpty()) {
            return;
        }
        HistoryRecord record = new HistoryRecord();
        record.awemeId = "xhs_" + workId;
        record.url = url == null ? "" : url;
        record.title = data.title == null ? "" : data.title;
        record.author = data.authorName == null ? "" : data.authorName;
        record.coverUrl = data.coverUrl == null ? "" : data.coverUrl;
        record.type = currentXhsImageUrls.isEmpty() ? "video" : "image";
        record.quality = "";
        record.imageCount = currentXhsImageUrls.size();
        record.time = System.currentTimeMillis();
        record.platform = PlatformType.XHS.id;
        HistoryStore.add(appContext, record);
    }

    /** 兼容旧调用/测试的默认绑定：保存历史并清空输入框。 */
    private void bindKuaishou(UnifiedParseResult result) {
        if (b == null || result == null || result.kuaishouData == null) {
            return;
        }
        activeEntry = null;
        activeNoticePrefix = null;
        currentUnified = result;
        bindKuaishou(result, true, true);
        hideCacheNotice();
    }

    /**
     * 渲染快手统一结果：复用主工程结果卡片、图集多选、全屏预览、下载中心与历史记录，
     * 仅按快手媒体形态（视频 / 单图 / 图集）切换展示分支，不新建快手专属页面。
     */
    private void bindKuaishou(UnifiedParseResult result, boolean recordHistory, boolean clearInput) {
        if (b == null || result == null || result.kuaishouData == null) {
            return;
        }
        KuaishouWorkData data = result.kuaishouData;
        current = null;
        currentXhs = null;
        currentKuaishou = data;
        currentUnified = result;
        currentXhsImageUrls.clear();
        currentXhsLiveIndexes.clear();
        currentKuaishouImageUrls.clear();
        boolean galleryType = "gallery".equals(data.mediaType);
        if (galleryType) {
            for (UnifiedMediaItem item : data.mediaResources) {
                if (item != null && "image".equals(item.mediaType)
                        && item.url != null && !item.url.trim().isEmpty()
                        && !currentKuaishouImageUrls.contains(item.url)) {
                    currentKuaishouImageUrls.add(item.url);
                }
            }
        }
        boolean gallery = galleryType && !currentKuaishouImageUrls.isEmpty();
        boolean singleImage = !gallery && ("image".equals(data.mediaType) || data.singleImage);
        qualityIndex = 0;
        exitSelection();

        String cover = data.coverUrl == null ? "" : data.coverUrl.trim();
        if (cover.isEmpty() && !currentKuaishouImageUrls.isEmpty()) {
            cover = currentKuaishouImageUrls.get(0);
        }
        if (!cover.isEmpty()) {
            loadCover(cover);
        } else {
            b.cover.setImageDrawable(null);
        }
        String name = data.authorName == null || data.authorName.trim().isEmpty()
                ? "快手用户" : data.authorName.trim();
        b.author.setText(name);
        b.avatar.setText(name.substring(0, 1));
        loadAuthorAvatar(data.authorAvatar);
        bindPlatformBadge(PlatformType.KUAISHOU);

        String date = Fmt.date(publishSeconds(data.publishTimestampMillis));
        String kuaishou = getString(R.string.parse_platform_kuaishou);
        b.publishTime.setText(date == null || date.trim().isEmpty()
                ? kuaishou : getString(R.string.parse_time_with_platform, date.trim(), kuaishou));

        String rawDesc = kuaishouCaption(data);
        bindDescription(rawDesc, gallery ? 2 : 3);
        boolean hasDesc = !rawDesc.isEmpty();
        b.descCopyHint.setVisibility(hasDesc ? View.VISIBLE : View.GONE);
        b.desc.setClickable(hasDesc);
        b.desc.setOnClickListener(hasDesc ? v -> copyCaption() : null);
        b.descCopyHint.setOnClickListener(hasDesc ? v -> copyCaption() : null);
        b.stats.setText("赞 " + Fmt.count(data.likeCount)
                + "   ·   评论 " + Fmt.count(data.commentCount)
                + "   ·   分享 " + Fmt.count(data.shareCount));

        if (gallery) {
            b.descCopyHint.setVisibility(View.GONE);
            b.coverFrame.setVisibility(View.GONE);
            b.typeBadge.setText(getString(R.string.type_album));
            b.qualityLayout.setVisibility(View.GONE);
            b.albumSection.setVisibility(View.VISIBLE);
            b.albumHint.setVisibility(View.VISIBLE);
            b.albumTitle.setText(getString(R.string.album_title, currentKuaishouImageUrls.size()));
            albumAdapter.submit(currentKuaishouImageUrls, new LinkedHashSet<>());
            b.btnDownload.setText(getString(R.string.download_album_count,
                    currentKuaishouImageUrls.size()));
            b.btnDownload.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_download));
            b.footerResultNote.setText(R.string.parse_footer_album);
        } else {
            b.coverFrame.setVisibility(View.VISIBLE);
            b.albumSection.setVisibility(View.GONE);
            b.qualityLayout.setVisibility(View.GONE);
            b.coverQuality.setVisibility(View.GONE);
            if (singleImage) {
                b.typeBadge.setText(getString(R.string.type_image));
                b.btnDownload.setText(R.string.download_image);
            } else {
                String duration = formatKuaishouDuration(data.durationMs);
                b.typeBadge.setText(duration.isEmpty()
                        ? getString(R.string.type_video)
                        : getString(R.string.type_badge_format,
                        getString(R.string.type_video), duration));
                b.btnDownload.setText(R.string.download);
            }
            b.btnDownload.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_download));
            b.footerResultNote.setText(R.string.parse_footer_video);
        }
        b.resultCard.setVisibility(View.VISIBLE);
        if (recordHistory) {
            saveHistoryKuaishou(result);
        }
        if (clearInput) {
            clearInputAfterParseSuccess();
        }
        b.scrollContent.scrollTo(0, 0);
        updateUiState();
    }

    private void saveHistoryKuaishou(UnifiedParseResult result) {
        KuaishouWorkData data = result.kuaishouData;
        if (data == null) {
            return;
        }
        String workId = data.workId == null ? "" : data.workId.trim();
        String url = data.sourceUrl != null && !data.sourceUrl.trim().isEmpty()
                ? data.sourceUrl.trim() : result.originalUrl;
        if (workId.isEmpty()) {
            workId = url;
        }
        if (workId.isEmpty()) {
            return;
        }
        boolean gallery = "gallery".equals(data.mediaType);
        boolean singleImage = "image".equals(data.mediaType);
        HistoryRecord record = new HistoryRecord();
        record.awemeId = "ks_" + workId;
        record.url = url == null ? "" : url;
        record.title = kuaishouCaption(data);
        record.author = data.authorName == null ? "" : data.authorName;
        record.coverUrl = data.coverUrl == null ? "" : data.coverUrl;
        record.type = (gallery || singleImage) ? "image" : "video";
        record.quality = "";
        record.imageCount = gallery ? currentKuaishouImageUrls.size() : (singleImage ? 1 : 0);
        record.time = System.currentTimeMillis();
        record.platform = PlatformType.KUAISHOU.id;
        HistoryStore.add(appContext, record);
    }

    private static String kuaishouCaption(KuaishouWorkData data) {
        if (data == null) {
            return "";
        }
        String caption = data.caption == null ? "" : data.caption.trim();
        if (!caption.isEmpty()) {
            return caption;
        }
        return data.title == null ? "" : data.title.trim();
    }

    private static long publishSeconds(long timestamp) {
        if (timestamp <= 0L) {
            return 0L;
        }
        // 兼容秒与毫秒时间戳：毫秒值换算为秒后再交由统一日期格式化。
        return timestamp > 100000000000L ? timestamp / 1000L : timestamp;
    }

    private static String formatKuaishouDuration(long durationMs) {
        if (durationMs <= 0L) {
            return "";
        }
        long totalSeconds = durationMs / 1000L;
        long minutes = totalSeconds / 60L;
        long seconds = totalSeconds % 60L;
        return String.format(Locale.CHINA, "%d:%02d", minutes, seconds);
    }

    /** 解析成功后清空输入框，避免旧链接残留在解析页；结果卡片与历史记录保持不变。 */
    private void clearInputAfterParseSuccess() {
        pendingLink = null;
        clipboardLink = null;
        if (b == null) {
            return;
        }
        b.clipboardHint.setVisibility(View.GONE);
        b.inputText.setText("");
        updateUiState();
    }

    private void loadAuthorAvatar(String avatarUrl) {
        if (b == null) {
            return;
        }
        if (avatarUrl == null || avatarUrl.isEmpty()) {
            b.avatarImage.setVisibility(View.GONE);
            b.avatar.setVisibility(View.VISIBLE);
            return;
        }
        b.avatar.setVisibility(View.GONE);
        b.avatarImage.setVisibility(View.VISIBLE);
        Glide.with(this)
                .load(avatarUrl)
                .circleCrop()
                .listener(new RequestListener<Drawable>() {
                    @Override
                    public boolean onLoadFailed(@Nullable GlideException e, Object model,
                                                @NonNull Target<Drawable> target,
                                                boolean isFirstResource) {
                        if (b != null) {
                            b.avatarImage.setVisibility(View.GONE);
                            b.avatar.setVisibility(View.VISIBLE);
                        }
                        return false;
                    }

                    @Override
                    public boolean onResourceReady(@NonNull Drawable resource, @NonNull Object model,
                                                   Target<Drawable> target, @NonNull DataSource dataSource,
                                                   boolean isFirstResource) {
                        if (b != null) {
                            b.avatarImage.setVisibility(View.VISIBLE);
                            b.avatar.setVisibility(View.GONE);
                        }
                        return false;
                    }
                })
                .into(b.avatarImage);
    }

    private void saveHistory(Aweme aweme) {
        if (aweme.awemeId == null || aweme.awemeId.isEmpty()) {
            return;
        }
        HistoryRecord record = new HistoryRecord();
        record.awemeId = aweme.awemeId;
        String input = b.inputText.getText() == null ? "" : b.inputText.getText().toString().trim();
        record.url = input.contains("douyin") ? input : aweme.pageUrl();
        record.title = aweme.desc == null ? "" : aweme.desc;
        record.author = aweme.authorName == null ? "" : aweme.authorName;
        record.coverUrl = aweme.coverUrl == null ? "" : aweme.coverUrl;
        record.type = aweme.isAlbum() ? "image" : "video";
        Quality quality = selectedQuality();
        record.quality = quality == null || quality.ratio == null ? "" : quality.ratio.toUpperCase(Locale.ROOT);
        record.imageCount = aweme.album == null ? 0 : aweme.album.count();
        record.time = System.currentTimeMillis();
        record.platform = com.douyinparse.app.core.platform.PlatformType.DOUYIN.id;
        HistoryStore.add(appContext, record);
    }

    private void buildQualityChips(List<Quality> qualities) {
        if (b == null) {
            return;
        }
        b.qualityGroup.clearChecked();
        b.qualityGroup.removeAllViews();
        b.qualityScroll.scrollTo(0, 0);
        if (qualities.isEmpty()) {
            return;
        }
        // 2-3 档时均分整条轨道；更多档位改为可横向滚动，保证标签完整可读
        boolean fill = qualities.size() <= 3;
        ViewGroup.LayoutParams groupParams = b.qualityGroup.getLayoutParams();
        groupParams.width = fill
                ? ViewGroup.LayoutParams.MATCH_PARENT : ViewGroup.LayoutParams.WRAP_CONTENT;
        b.qualityGroup.setLayoutParams(groupParams);
        for (int i = 0; i < qualities.size(); i++) {
            Quality quality = qualities.get(i);
            MaterialButton chip = (MaterialButton) getLayoutInflater()
                    .inflate(R.layout.view_quality_chip, b.qualityGroup, false);
            String ratio = quality.ratio == null || quality.ratio.isEmpty()
                    ? "原始" : quality.ratio.toUpperCase(Locale.ROOT);
            String label = i == 0 ? ratio + " " + getString(R.string.quality_hd) : ratio;
            chip.setText(label);
            chip.setId(View.generateViewId());
            chip.setTag(i);
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) chip.getLayoutParams();
            if (fill) {
                params.width = 0;
                params.weight = 1f;
            } else {
                params.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                params.weight = 0f;
            }
            if (i == qualities.size() - 1) {
                params.setMarginEnd(0);
            }
            chip.setLayoutParams(params);
            b.qualityGroup.addView(chip);
        }
        View first = b.qualityGroup.getChildAt(0);
        if (first != null) {
            b.qualityGroup.check(first.getId());
        }
        renderSelectedQuality();
    }

    private void renderSelectedQuality() {
        if (b == null || current == null || current.qualities.isEmpty()) {
            return;
        }
        Quality quality = selectedQuality();
        if (quality != null) {
            String ratio = quality.ratio == null || quality.ratio.isEmpty()
                    ? "" : quality.ratio.toUpperCase(Locale.ROOT);
            b.coverQuality.setText(ratio);
            String display = ratio.isEmpty() ? getString(R.string.parse_quality_fallback) : ratio;
            b.selectedQuality.setText(getString(R.string.parse_selected_quality, display));
        }
    }

    // ---- 图集多选 ----

    private void enterSelection(int index) {
        selectionMode = true;
        selected.clear();
        selected.add(index);
        applySelection();
    }

    private void toggleSelection(int index) {
        if (!selected.remove(index)) {
            selected.add(index);
        }
        if (selected.isEmpty()) {
            exitSelection();
            return;
        }
        applySelection();
    }

    private void selectAll() {
        if (current == null) {
            List<String> gallery = currentGalleryUrls();
            if (gallery.isEmpty()) {
                return;
            }
            selected.clear();
            for (int i = 0; i < gallery.size(); i++) {
                selected.add(i);
            }
            applySelection();
            return;
        }
        if (current == null || current.album == null) {
            return;
        }
        selected.clear();
        for (int i = 0; i < current.album.urls.size(); i++) {
            selected.add(i);
        }
        applySelection();
    }

    private void exitSelection() {
        selectionMode = false;
        selected.clear();
        if (b == null) {
            return;
        }
        albumAdapter.setSelectionMode(false);
        albumAdapter.setSelected(selected);
        b.albumCancel.setVisibility(View.GONE);
        b.albumHint.setVisibility(View.VISIBLE);
        b.albumCountPill.setVisibility(View.GONE);
        b.albumTitle.setTextColor(ContextCompat.getColor(requireContext(), R.color.ink));
        b.btnCopy.setText(R.string.copy_link);
        b.btnCopy.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_copy));
        if (current != null && current.isAlbum() && current.album != null) {
            b.albumTitle.setText(getString(current.album.live ? R.string.album_live : R.string.album_title,
                    current.album.count()));
            b.btnDownload.setText(getString(R.string.download_album_count, current.album.count()));
            b.footerResultNote.setText(R.string.parse_footer_album);
        } else if (currentXhs != null && !currentXhsImageUrls.isEmpty()) {
            b.albumTitle.setText(getString(currentXhsLiveIndexes.isEmpty()
                    ? R.string.album_title : R.string.album_live, currentXhsImageUrls.size()));
            b.btnDownload.setText(getString(R.string.download_album_count,
                    currentXhsImageUrls.size()));
            b.footerResultNote.setText(R.string.parse_footer_album);
        } else if (currentKuaishou != null && !currentKuaishouImageUrls.isEmpty()) {
            b.albumTitle.setText(getString(R.string.album_title, currentKuaishouImageUrls.size()));
            b.btnDownload.setText(getString(R.string.download_album_count,
                    currentKuaishouImageUrls.size()));
            b.footerResultNote.setText(R.string.parse_footer_album);
        }
    }

    /** 当前图集可预览/多选的图片列表：小红书与快手图集共用同一套选择、预览与下载交互。 */
    private List<String> currentGalleryUrls() {
        if (currentXhs != null && !currentXhsImageUrls.isEmpty()) {
            return currentXhsImageUrls;
        }
        if (currentKuaishou != null && !currentKuaishouImageUrls.isEmpty()) {
            return currentKuaishouImageUrls;
        }
        return java.util.Collections.emptyList();
    }

    private int albumTotalCount() {
        if (current != null && current.album != null) {
            return current.album.count();
        }
        return currentGalleryUrls().size();
    }

    private void applySelection() {
        if (b == null) {
            return;
        }
        boolean hasAlbum = current != null && current.album != null;
        boolean hasGallery = current == null && !currentGalleryUrls().isEmpty();
        if (!hasAlbum && !hasGallery) {
            return;
        }
        albumAdapter.setSelectionMode(true);
        albumAdapter.setSelected(selected);
        b.albumCancel.setVisibility(View.VISIBLE);
        b.albumHint.setVisibility(View.GONE);
        b.albumTitle.setTextColor(ContextCompat.getColor(requireContext(), R.color.brand));
        b.albumTitle.setText(getString(R.string.album_selected, selected.size()));
        b.albumCountPill.setText(getString(R.string.parse_album_count_pill, albumTotalCount()));
        b.albumCountPill.setVisibility(View.VISIBLE);
        b.btnCopy.setText(R.string.album_select_all);
        b.btnCopy.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_check_circle));
        b.btnDownload.setText(getString(R.string.album_download_selected, selected.size()));
    }

    // ---- 下载 ----

    private void onDownloadClick() {
        if (current == null && currentXhs == null && currentKuaishou == null) {
            return;
        }
        boolean galleryAlbum = current == null && !currentGalleryUrls().isEmpty();
        if ((current != null && current.isAlbum() && current.album != null || galleryAlbum)
                && selectionMode && selected.isEmpty()) {
            toast(getString(R.string.album_selected_none));
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && ContextCompat.checkSelfPermission(requireContext(),
                Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingStorageAction = this::startDownload;
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            return;
        }
        startDownload();
    }

    private UnifiedParseResult currentSnapshot() {
        if (currentUnified != null) {
            return currentUnified;
        }
        if (current != null) {
            return UnifiedParseResult.fromDouyin(
                    current.pageUrl(), current.pageUrl(), current);
        }
        if (currentXhs != null) {
            return UnifiedParseResult.fromXhs(
                    currentXhs.sourceUrl, currentXhs.sourceUrl, currentXhs);
        }
        if (currentKuaishou != null) {
            return UnifiedParseResult.fromKuaishou(
                    currentKuaishou.sourceUrl, currentKuaishou.resolvedUrl, currentKuaishou);
        }
        return null;
    }

    private String activeCacheKey() {
        return activeEntry == null || activeEntry.cacheKey == null
                ? "" : activeEntry.cacheKey;
    }

    private void startDownload() {
        if (b == null) {
            return;
        }
        UnifiedParseResult snapshot = currentSnapshot();
        if (snapshot == null) {
            return;
        }
        List<DownloadCenter.Task> tasks = DownloadTaskFactory.createForSelected(
                snapshot, qualityIndex, selectionMode, selected, activeCacheKey());
        if (tasks.isEmpty()) {
            if (snapshot.douyinAweme != null
                    && !(snapshot.douyinAweme.isAlbum() && snapshot.douyinAweme.album != null)) {
                toast("没有可用的视频地址");
            } else {
                toast(getString(R.string.no_link));
            }
            return;
        }
        lastDownloadResult = null;
        beginDownloadTasks(tasks);
    }

    private Quality selectedQuality() {
        if (current == null || current.qualities.isEmpty()) {
            return null;
        }
        int index = Math.max(0, Math.min(qualityIndex, current.qualities.size() - 1));
        return current.qualities.get(index);
    }

    private String lastDownloadResult;

    private void beginDownloadTasks(List<DownloadCenter.Task> tasks) {
        DownloadCenter.get(appContext).start(tasks);
        showDownloadSheet();
    }

    private void renderDownload(DownloadCenter.State state) {
        applyStaleMediaMarks(state);
        if (b == null) {
            return;
        }
        boolean hasTasks = state.tasks != null && !state.tasks.isEmpty();
        if (!hasTasks) {
            dismissDownloadSheet();
            b.btnHeaderDownload.setVisibility(View.GONE);
            return;
        }
        b.btnHeaderDownload.setVisibility(isDownloadSheetShowing() ? View.GONE : View.VISIBLE);

        if (!state.running && state.resultMessage != null
                && !state.resultMessage.equals(lastDownloadResult)) {
            lastDownloadResult = state.resultMessage;
            toast(state.resultMessage);
        }
    }

    /**
     * 下载遇到 401/403/410 时，仅标记对应缓存媒体 URL 可能失效并提示刷新；
     * 不自动重新解析，不删除作品元数据或完整解析结果。
     */
    private void applyStaleMediaMarks(DownloadCenter.State state) {
        if (state == null || state.tasks == null || state.tasks.isEmpty()) {
            return;
        }
        ParseRepository repository = App.cacheRepository();
        if (repository == null) {
            return;
        }
        boolean activeChanged = false;
        for (DownloadCenter.TaskState item : state.tasks) {
            if (item == null || !item.mediaUrlMaybeStale
                    || item.cacheKey == null || item.cacheKey.trim().isEmpty()
                    || item.sourceUrl == null || item.sourceUrl.trim().isEmpty()) {
                continue;
            }
            String markKey = item.cacheKey + "|" + item.taskId + "|" + item.sourceUrl;
            if (!handledStaleMediaTasks.add(markKey)) {
                continue;
            }
            repository.markMediaUrlStale(item.cacheKey, item.sourceUrl);
            if (activeEntry != null && item.cacheKey.equals(activeEntry.cacheKey)) {
                activeEntry.mediaUrlsStale = true;
                activeEntry.staleMediaUrls.add(item.sourceUrl);
                activeChanged = true;
            }
        }
        if (activeChanged && b != null && activeEntry != null && !parseInFlight) {
            showCacheNoticeForEntry(activeNoticePrefix);
        }
    }

    private boolean isDownloadSheetShowing() {
        return downloadSheet != null && downloadSheet.isShowing();
    }

    private void showDownloadSheet() {
        if (b == null || !isAdded()) {
            return;
        }
        DownloadCenter.State state = DownloadCenter.get(appContext).snapshot();
        if (state.tasks == null || state.tasks.isEmpty()) {
            return;
        }
        if (isDownloadSheetShowing()) {
            downloadSheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
            return;
        }

        View content = LayoutInflater.from(requireContext())
                .inflate(R.layout.dialog_download_tasks, null, false);
        sheetSummary = content.findViewById(R.id.download_summary);
        sheetClear = content.findViewById(R.id.download_clear);
        sheetList = content.findViewById(R.id.download_list);
        sheetAdapter = new DownloadTaskAdapter();
        sheetList.setLayoutManager(new LinearLayoutManager(requireContext()));
        sheetList.setAdapter(sheetAdapter);

        sheetClear.setOnClickListener(v -> {
            if (DownloadCenter.get(appContext).isRunning()) {
                toast(getString(R.string.download_running_busy));
                return;
            }
            DownloadCenter.get(appContext).clearFinished();
            dismissDownloadSheet();
        });
        content.findViewById(R.id.download_close)
                .setOnClickListener(v -> dismissDownloadSheet());

        downloadSheet = new BottomSheetDialog(requireContext());
        downloadSheet.setContentView(content);
        downloadSheet.setCancelable(true);
        downloadSheet.setCanceledOnTouchOutside(true);
        downloadSheet.setOnDismissListener(d -> {
            DownloadCenter.get(appContext).removeListener(sheetListener);
            sheetListener = null;
            downloadSheet = null;
            sheetAdapter = null;
            sheetSummary = null;
            sheetClear = null;
            sheetList = null;
            if (b != null) {
                DownloadCenter.State snapshot = DownloadCenter.get(appContext).snapshot();
                b.btnHeaderDownload.setVisibility(
                        snapshot.tasks == null || snapshot.tasks.isEmpty()
                                ? View.GONE : View.VISIBLE);
            }
        });

        sheetListener = this::bindDownloadSheet;
        DownloadCenter.get(appContext).addListener(sheetListener);
        bindDownloadSheet(state);
        downloadSheet.show();
        if (downloadSheet.getBehavior() != null) {
            downloadSheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        }
        b.btnHeaderDownload.setVisibility(View.GONE);
    }

    private void bindDownloadSheet(DownloadCenter.State state) {
        if (sheetAdapter == null || sheetSummary == null || sheetClear == null || sheetList == null) {
            return;
        }
        if (state.tasks == null || state.tasks.isEmpty()) {
            dismissDownloadSheet();
            return;
        }
        sheetAdapter.submit(state.tasks);
        sheetSummary.setText(state.running
                ? getString(R.string.download_summary_running, state.finished, state.total)
                : getString(R.string.download_summary_done, state.doneCount(), state.total));
        sheetClear.setEnabled(!state.running);
        sheetClear.setAlpha(state.running ? 0.45f : 1f);

        int rowHeight = dp(142);
        int maxHeight = (int) (getResources().getDisplayMetrics().heightPixels * 0.52f);
        int listHeight = Math.max(rowHeight, Math.min(maxHeight,
                state.tasks.size() * rowHeight + dp(8)));
        ViewGroup.LayoutParams params = sheetList.getLayoutParams();
        if (params.height != listHeight) {
            params.height = listHeight;
            sheetList.setLayoutParams(params);
        }
    }

    private void dismissDownloadSheet() {
        if (downloadSheet != null) {
            downloadSheet.dismiss();
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // ---- 复制与预览 ----

    private void copyCaption() {
        if (current == null && currentXhs == null && currentKuaishou == null) {
            return;
        }
        String text;
        if (currentKuaishou != null) {
            text = CaptionUtils.forCopy(kuaishouCaption(currentKuaishou));
        } else if (currentXhs != null) {
            StringBuilder caption = new StringBuilder();
            String title = currentXhs.title == null ? "" : currentXhs.title.trim();
            String body = currentXhs.description == null ? "" : currentXhs.description.trim();
            if (!title.isEmpty()) {
                caption.append(title);
            }
            if (!body.isEmpty() && !body.equals(title)) {
                if (caption.length() > 0) {
                    caption.append('\n');
                }
                caption.append(body);
            }
            for (String tag : currentXhs.tags) {
                if (tag != null && !tag.trim().isEmpty()) {
                    if (caption.length() > 0) {
                        caption.append(' ');
                    }
                    caption.append('#').append(tag.trim());
                }
            }
            text = caption.toString();
        } else {
            text = CaptionUtils.forCopy(current.desc);
        }
        if (text.isEmpty()) {
            toast(getString(R.string.caption_empty));
            return;
        }
        ClipboardManager manager = (ClipboardManager) requireContext()
                .getSystemService(Context.CLIPBOARD_SERVICE);
        if (manager != null) {
            String label = currentKuaishou != null ? "kuaishou-caption"
                    : (currentXhs != null ? "xhs-caption" : "douyin-caption");
            manager.setPrimaryClip(ClipData.newPlainText(label, text));
            toast(getString(R.string.caption_copied));
        }
    }

    private void copyLink() {
        if (current == null && currentXhs == null && currentKuaishou == null) {
            return;
        }
        String url;
        if (currentKuaishou != null) {
            List<String> gallery = currentGalleryUrls();
            if (!gallery.isEmpty()) {
                url = gallery.get(0);
            } else {
                UnifiedParseResult snapshot = currentSnapshot();
                url = firstMediaUrl(snapshot, "video");
                if (url == null || url.trim().isEmpty()) {
                    url = firstMediaUrl(snapshot, "image");
                }
            }
        } else if (currentXhs != null) {
            if (!currentXhsImageUrls.isEmpty()) {
                url = currentXhsImageUrls.get(0);
            } else {
                url = currentXhs.videoUrl;
            }
        } else if (current.isAlbum() && current.album != null && !current.album.urls.isEmpty()) {
            url = current.album.urls.get(0);
        } else {
            Quality quality = selectedQuality();
            url = quality == null ? null : quality.url;
        }
        if (url == null || url.trim().isEmpty()) {
            toast(getString(R.string.no_link));
            return;
        }
        ClipboardManager manager = (ClipboardManager) requireContext()
                .getSystemService(Context.CLIPBOARD_SERVICE);
        if (manager != null) {
            String label = currentKuaishou != null ? "kuaishou"
                    : (currentXhs != null ? "xhs" : "douyin");
            manager.setPrimaryClip(ClipData.newPlainText(label, url));
            toast(getString(R.string.copied));
        }
    }

    /** 取统一结果中指定媒体类型的首个可用地址（快手「复制」复用统一媒体模型）。 */
    private static String firstMediaUrl(UnifiedParseResult result, String mediaType) {
        if (result == null || mediaType == null) {
            return null;
        }
        List<UnifiedMediaItem> list = "video".equals(mediaType) ? result.videos : result.images;
        for (UnifiedMediaItem item : list) {
            if (item != null && item.url != null && !item.url.trim().isEmpty()) {
                return item.url.trim();
            }
        }
        if (result.kuaishouData != null && result.kuaishouData.mediaResources != null) {
            for (UnifiedMediaItem item : result.kuaishouData.mediaResources) {
                if (item != null && mediaType.equals(item.mediaType)
                        && item.url != null && !item.url.trim().isEmpty()) {
                    return item.url.trim();
                }
            }
        }
        return null;
    }

    private void openImagePreview(int initialIndex) {
        if (!isAdded()) {
            return;
        }
        List<String> displayUrls = null;
        List<String> gallery = currentGalleryUrls();
        if (!gallery.isEmpty()) {
            displayUrls = gallery;
        } else if (current != null && current.isAlbum() && current.album != null
                && !current.album.urls.isEmpty()) {
            displayUrls = current.album.displayUrls();
        }
        if (displayUrls == null || displayUrls.isEmpty()) {
            return;
        }
        ArrayList<String> urls = new ArrayList<>(displayUrls);
        int safeIndex = Math.max(0, Math.min(initialIndex, urls.size() - 1));
        ImagePreviewDialogFragment preview =
                ImagePreviewDialogFragment.newInstance(urls, safeIndex);
        preview.show(getChildFragmentManager(), "image_preview");
    }

    @Override
    public void onSavePreviewImage(@NonNull String url, int index) {
        if (url == null || url.trim().isEmpty()) {
            toast(getString(R.string.no_link));
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && ContextCompat.checkSelfPermission(requireContext(),
                Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingStorageAction = () -> downloadPreviewImage(url, index);
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            return;
        }
        downloadPreviewImage(url, index);
    }

    private void downloadPreviewImage(String url, int index) {
        UnifiedParseResult snapshot = currentSnapshot();
        List<DownloadCenter.Task> tasks = DownloadTaskFactory.createForPreview(
                snapshot, url, index, activeCacheKey());
        if (tasks.isEmpty()) {
            toast(getString(R.string.no_link));
            return;
        }
        lastDownloadResult = null;
        beginDownloadTasks(tasks);
    }

    // ---- 辅助 ----

    private void pasteFromClipboard() {
        ClipboardManager manager = getClipboardManager();
        if (manager == null || !manager.hasPrimaryClip() || manager.getPrimaryClip() == null
                || manager.getPrimaryClip().getItemCount() == 0) {
            toast(getString(R.string.parse_link_empty));
            return;
        }
        CharSequence text = manager.getPrimaryClip().getItemAt(0).coerceToText(requireContext());
        String raw = text == null ? "" : text.toString();
        PlatformRouteResult route = App.parser().inspect(raw);
        if (!route.isSuccess()) {
            toast(getString(legacyValidationMessageRes(route)));
            return;
        }
        if (b != null) {
            b.inputText.setText(raw);
            b.inputText.setSelection(0);
            b.inputText.scrollTo(0, 0);
            clipboardLink = null;
            handledClipboardLink = route.normalizedUrl;
            b.clipboardHint.setVisibility(View.GONE);
            updateUiState();
        }
    }

    private void startClipboardObserver() {
        if (!Prefs.isAutoClipboard(appContext)) {
            return;
        }
        clipboardManager = getClipboardManager();
        if (clipboardManager == null) {
            return;
        }
        if (clipboardChangedListener == null) {
            clipboardChangedListener = () -> {
                if (isAdded() && !isHidden() && isResumed()
                        && Prefs.isAutoClipboard(appContext)) {
                    detectClipboard();
                }
            };
        }
        clipboardManager.addPrimaryClipChangedListener(clipboardChangedListener);
    }

    private void stopClipboardObserver() {
        if (clipboardManager != null && clipboardChangedListener != null) {
            clipboardManager.removePrimaryClipChangedListener(clipboardChangedListener);
        }
    }

    private ClipboardManager getClipboardManager() {
        if (getContext() == null) {
            return null;
        }
        return (ClipboardManager) requireContext()
                .getSystemService(Context.CLIPBOARD_SERVICE);
    }

    @VisibleForTesting
    public void detectClipboard() {
        if (b == null || !isAdded() || !Prefs.isAutoClipboard(appContext)) {
            return;
        }
        String link = readClipboardLink();
        if (link == null || link.equals(handledClipboardLink)) {
            return;
        }
        handledClipboardLink = link;

        Editable editable = b.inputText.getText();
        String current = editable == null ? "" : editable.toString().trim();
        if (current.isEmpty()) {
            clipboardLink = link;
            fillLink(link);
            return;
        }

        if (!current.contains(link)) {
            clipboardLink = link;
            setClipboardReplaceHint(link);
            b.clipboardHint.setVisibility(View.VISIBLE);
            updateUiState();
        }
    }

    private void setClipboardReplaceHint(String link) {
        if (b == null) {
            return;
        }
        String platform = getString(R.string.parse_platform_douyin);
        PlatformRouteResult route = App.parser() == null ? null : App.parser().inspect(link);
        if (route != null && route.isSuccess()) {
            platform = getString(parsePlatformNameRes(route.platform));
        }
        String text = getString(R.string.clipboard_replace_found_platform, platform);
        b.clipboardHintText.setText(text);
        b.clipboardHint.setContentDescription(text);
    }

    private String readClipboardLink() {
        ClipboardManager manager = getClipboardManager();
        if (manager == null || !manager.hasPrimaryClip()) {
            return null;
        }
        ClipData clip = manager.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            return null;
        }

        ClipData.Item item = clip.getItemAt(0);
        CharSequence text = item.getText();
        if (text == null) {
            text = item.coerceToText(requireContext());
        }
        if (text == null || text.length() == 0) {
            return null;
        }

        String raw = text.toString();
        if (raw.equals(cachedClipRawText)) {
            return cachedClipLink;
        }
        PlatformRouteResult route = App.parser().inspect(raw);
        String link = route.isSuccess() ? route.normalizedUrl : null;
        cachedClipRawText = raw;
        cachedClipLink = link;
        return link;
    }

    private void showLoading(String text) {
        if (b == null) {
            return;
        }
        b.statusCard.setVisibility(View.VISIBLE);
        b.statusText.setText(text);
        b.progress.setVisibility(View.VISIBLE);
        b.clipboardHint.setVisibility(View.GONE);
        b.btnParse.setEnabled(false);
        b.btnParse.setText("");
        b.btnParse.setContentDescription(getString(R.string.parse_button_loading));
        b.btnParse.setIcon(null);
        b.parseLoadingOverlay.setVisibility(View.VISIBLE);
        updateUiState();
    }

    private void hideLoading() {
        if (b != null) {
            b.statusCard.setVisibility(View.GONE);
            resetParseButton();
        }
    }

    private void resetParseButton() {
        if (b == null) {
            return;
        }
        b.btnParse.setEnabled(true);
        b.btnParse.setText(R.string.parse_link);
        b.btnParse.setContentDescription(null);
        b.btnParse.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_bolt));
        b.parseLoadingOverlay.setVisibility(View.GONE);
    }

    private void bindPlatformBadge(PlatformType platform) {
        if (b == null) {
            return;
        }
        int iconRes;
        if (platform == PlatformType.XHS) {
            iconRes = R.drawable.platform_xhs;
        } else if (platform == PlatformType.KUAISHOU) {
            iconRes = R.drawable.platform_kuaishou;
        } else {
            iconRes = R.drawable.platform_douyin;
        }
        String name = getString(parsePlatformNameRes(platform));
        b.typePill.setImageResource(iconRes);
        b.typePill.setContentDescription(getString(R.string.parse_platform_desc, name));
    }

    /** 解析页展示用平台名（与设置页/登录中心共用同一批 platform_* 资源命名规则）。 */
    private static int parsePlatformNameRes(PlatformType platform) {
        if (platform == PlatformType.XHS) {
            return R.string.parse_platform_xhs;
        }
        if (platform == PlatformType.KUAISHOU) {
            return R.string.parse_platform_kuaishou;
        }
        return R.string.parse_platform_douyin;
    }

    private void bindDescription(String rawDesc, int maxLines) {
        if (b == null) {
            return;
        }
        String safe = rawDesc == null ? "" : rawDesc;
        String shown = safe.isEmpty() ? "（无文案）" : safe;
        SpannableString span = new SpannableString(shown);
        if (!safe.isEmpty()) {
            Matcher matcher = HASHTAG.matcher(shown);
            int tagColor = ContextCompat.getColor(requireContext(), R.color.ink_3);
            while (matcher.find()) {
                span.setSpan(new ForegroundColorSpan(tagColor), matcher.start(), matcher.end(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        b.desc.setText(span);
        b.desc.setMaxLines(maxLines);
        b.desc.setEllipsize(TextUtils.TruncateAt.END);
    }

    private void applyErrorAppearance(String message) {
        applyErrorAppearance(message, null);
    }

    private void applyErrorAppearance(String message, ParseOutcome outcome) {
        if (b == null) {
            return;
        }
        String raw = message == null ? "" : message.trim();
        String lower = raw.toLowerCase(Locale.ROOT);
        boolean rateLimited = outcome != null && outcome.rateLimited;
        boolean accessRestricted = outcome != null && outcome.accessRestricted;
        boolean cookie = lower.contains("cookie") || raw.contains("登录")
                || raw.contains("未配置") || raw.contains("空响应");
        boolean network = raw.contains("网络") || raw.contains("超时")
                || raw.contains("连接") || lower.contains("timeout")
                || lower.contains("connect") || lower.contains("unknownhost")
                || lower.contains("socket");
        int iconRes;
        int noteRes;
        int footerRes;
        if (rateLimited) {
            iconRes = R.drawable.ic_alert_circle;
            noteRes = R.string.parse_error_note_rate_limited;
            footerRes = R.string.parse_error_footer_generic;
        } else if (accessRestricted) {
            iconRes = R.drawable.ic_lock;
            noteRes = R.string.parse_error_note_restricted;
            footerRes = R.string.parse_error_footer_generic;
        } else if (network) {
            iconRes = R.drawable.ic_wifi_off;
            noteRes = R.string.parse_error_note_network;
            footerRes = R.string.parse_error_footer_network;
        } else if (cookie) {
            iconRes = R.drawable.ic_lock;
            noteRes = R.string.parse_error_note_cookie;
            footerRes = R.string.parse_error_footer_generic;
        } else {
            iconRes = R.drawable.ic_alert_circle;
            noteRes = R.string.parse_error_note_generic;
            footerRes = R.string.parse_error_footer_generic;
        }
        b.errorIcon.setImageResource(iconRes);
        b.errorIcon.setColorFilter(ContextCompat.getColor(requireContext(), R.color.danger));
        b.errorNoteText.setText(noteRes);
        b.footerErrorNote.setText(footerRes);
    }

    private void setInputHint(int iconRes, int tintRes, String text) {
        if (b == null) {
            return;
        }
        b.inputHintIcon.setImageResource(iconRes);
        b.inputHintIcon.setColorFilter(ContextCompat.getColor(requireContext(), tintRes));
        b.inputHintText.setText(text);
    }

    /** 解析首页所有可见状态的单一派生入口，避免空态/输入/解析中/错误/结果态互相残留。 */
    private void updateUiState() {
        if (b == null || !isAdded() || getContext() == null) {
            return;
        }
        String raw = b.inputText.getText() == null ? "" : b.inputText.getText().toString();
        String input = raw.trim();
        boolean hasInput = !input.isEmpty();
        boolean parsing = b.statusCard.getVisibility() == View.VISIBLE;
        boolean hasError = b.errorCard.getVisibility() == View.VISIBLE;
        boolean hasResult = b.resultCard.getVisibility() == View.VISIBLE;
        boolean inputFlow = !parsing && !hasError && !hasResult;
        boolean showInput = !hasResult || hasInput;

        b.heroSection.setVisibility(inputFlow ? View.VISIBLE : View.GONE);
        b.inputCard.setVisibility(showInput ? View.VISIBLE : View.GONE);
        b.stepsCard.setVisibility(inputFlow && !hasInput ? View.VISIBLE : View.GONE);
        b.featurePills.setVisibility(inputFlow && hasInput ? View.VISIBLE : View.GONE);
        b.footerLocalNote.setVisibility(inputFlow && !hasInput ? View.VISIBLE : View.GONE);
        b.footerResultNote.setVisibility(hasResult ? View.VISIBLE : View.GONE);
        b.footerErrorNote.setVisibility(hasError ? View.VISIBLE : View.GONE);

        if (parsing || hasError || !showInput) {
            b.clipboardHint.setVisibility(View.GONE);
        }
        boolean showClear = hasInput || parsing || hasError || hasResult;
        b.btnClear.setVisibility(showClear ? View.VISIBLE : View.GONE);
        b.btnClear.setContentDescription(getString(hasResult && !hasInput
                ? R.string.parse_clear_result : R.string.clear_input));

        b.btnPasteLabel.setText(hasInput ? R.string.parse_replace : R.string.paste);
        b.btnPasteLabel.setBackgroundResource(hasInput
                ? R.drawable.bg_parse_chip_replace : R.drawable.bg_parse_chip_brand);
        b.btnPasteLabel.setTextColor(ContextCompat.getColor(requireContext(),
                hasInput ? R.color.ink_2 : R.color.brand));
        b.btnPaste.setContentDescription(getString(hasInput
                ? R.string.parse_replace : R.string.paste));
        b.inputIcon.setColorFilter(ContextCompat.getColor(requireContext(),
                hasInput ? R.color.brand : R.color.ink_3));

        if (inputFlow) {
            if (!hasInput) {
                b.heroTitle.setText(R.string.parse_hero_empty_title);
                b.heroTitle.setTextSize(27f);
                b.heroSubtitle.setText(R.string.parse_hero_empty_subtitle);
            } else {
                PlatformRouteResult route = App.parser() == null ? null : App.parser().inspect(input);
                b.heroTitle.setText(R.string.parse_hero_input_title);
                b.heroTitle.setTextSize(24f);
                if (route != null && route.isSuccess()) {
                    String platform = getString(parsePlatformNameRes(route.platform));
                    b.heroSubtitle.setText(getString(R.string.parse_hero_detected_subtitle, platform));
                } else {
                    b.heroSubtitle.setText(R.string.parse_hero_invalid_subtitle);
                }
            }
        }

        if (showInput) {
            boolean clipboardVisible = b.clipboardHint.getVisibility() == View.VISIBLE;
            b.inputHintRow.setVisibility(clipboardVisible ? View.GONE : View.VISIBLE);
            if (!clipboardVisible) {
                if (parsing) {
                    setInputHint(R.drawable.ic_lock, R.color.ink_3,
                            getString(R.string.parse_input_hint_local));
                } else if (hasError) {
                    setInputHint(R.drawable.ic_link, R.color.ink_3,
                            getString(R.string.parse_input_hint_retained));
                } else if (hasInput) {
                    PlatformRouteResult route = App.parser() == null ? null : App.parser().inspect(input);
                    if (route != null && route.isSuccess()) {
                        String platform = getString(parsePlatformNameRes(route.platform));
                        setInputHint(R.drawable.ic_check_circle, R.color.brand,
                                getString(R.string.parse_input_hint_detected, platform));
                    } else {
                        setInputHint(R.drawable.ic_info, R.color.ink_3,
                                getString(R.string.parse_input_hint));
                    }
                } else {
                    setInputHint(R.drawable.ic_info, R.color.ink_3,
                            getString(R.string.parse_input_hint));
                }
            }
        }
    }

    private void toast(String text) {
        if (isAdded()) {
            Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show();
        }
    }
}