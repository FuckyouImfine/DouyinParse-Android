package com.douyinparse.app.ui;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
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
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.StaggeredGridLayoutManager;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.douyinparse.app.App;
import com.douyinparse.app.R;
import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.Quality;
import com.douyinparse.app.core.cookie.DouyinCookieProvider;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.download.DownloadNamingPolicy;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ParseFragment extends Fragment implements ImagePreviewDialogFragment.SaveListener {

    private FragmentParseBinding b;
    private Context appContext;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private Aweme current;
    private XhsWorkData currentXhs;
    private UnifiedParseResult currentUnified;
    private final List<String> currentXhsImageUrls = new ArrayList<>();
    private int qualityIndex = 0;
    private String pendingLink;
    private boolean pendingParse;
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
        appContext = requireContext().getApplicationContext();
        ScreenInsets.appendBottomInset(b.getRoot());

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
        b.inputText.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (b != null && b.clipboardHint.getVisibility() == View.VISIBLE
                        && (clipboardLink == null || s == null
                        || !s.toString().contains(clipboardLink))) {
                    b.clipboardHint.setVisibility(View.GONE);
                }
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
        b.albumGrid.addItemDecoration(new AlbumWaterfallSpacing(dp(5)));
        b.albumGrid.setAdapter(albumAdapter);

        b.btnHeaderDownload.setOnClickListener(v -> showDownloadSheet());

        b.btnParse.setOnClickListener(v -> startParse());
        b.btnRetry.setOnClickListener(v -> startParse());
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

        if (pendingLink != null) {
            fillLink(pendingLink);
        }
        if (pendingParse) {
            pendingParse = false;
            startParse();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        startClipboardObserver();
        detectClipboard();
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
        if (App.parser() != null) {
            App.parser().cancel();
        }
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
    }

    /** 历史页点按后调用：填入链接并立即解析。 */
    public void parseLink(String text) {
        fillLink(text);
        if (b == null) {
            pendingParse = true;
        } else {
            startParse();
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
        exitSelection();
        b.inputText.setText("");
        clipboardLink = null;
        b.clipboardHint.setVisibility(View.GONE);
        b.resultCard.setVisibility(View.GONE);
        b.errorCard.setVisibility(View.GONE);
        b.statusCard.setVisibility(View.GONE);
        current = null;
        currentXhs = null;
        currentUnified = null;
        currentXhsImageUrls.clear();
    }

    // ---- 解析 ----

    private void startParse() {
        if (b == null) {
            return;
        }
        String text = b.inputText.getText() == null ? "" : b.inputText.getText().toString().trim();
        PlatformRouteResult route = App.parser().inspect(text);
        if (!route.isSuccess()) {
            toast(getString(legacyValidationMessageRes(route)));
            return;
        }
        final String parseUrl = route.normalizedUrl;
        if (route.platform == PlatformType.DOUYIN) {
            String cookie = new DouyinCookieProvider().getCookie(requireContext());
            if (cookie == null || cookie.trim().isEmpty()) {
                showLoginRequired();
                return;
            }
        }
        exitSelection();
        showLoading(getString(R.string.resolving_link));
        b.btnParse.setEnabled(false);
        b.resultCard.setVisibility(View.GONE);
        b.errorCard.setVisibility(View.GONE);

        App.parser().parse(text, result -> ui.post(() -> {
            if (b == null) {
                return;
            }
            if (result != null && result.success && result.data != null) {
                handledClipboardLink = parseUrl;
                hideLoading();
                if (result.data.douyinAweme != null) {
                    bind(result.data.douyinAweme);
                } else if (result.data.platformType == PlatformType.XHS
                        && result.data.xhsData != null) {
                    bindXhs(result.data);
                } else {
                    finishError("暂不支持展示该平台结果");
                }
                return;
            }
            String code = result == null ? "" : result.errorCode;
            String message = result == null || result.errorMessage == null
                    || result.errorMessage.trim().isEmpty()
                    ? "解析失败，请稍后重试" : result.errorMessage;
            if (XhsParserAdapter.ERROR_NOT_INTEGRATED.equals(code)) {
                showXhsNotIntegrated(message);
            } else {
                finishError(message);
            }
        }));
    }

    /** 未接入平台明确提示，不渲染任何伪造结果。 */
    private void showXhsNotIntegrated(String message) {
        if (b == null) {
            return;
        }
        hideLoading();
        b.resultCard.setVisibility(View.GONE);
        b.errorCard.setVisibility(View.VISIBLE);
        b.errorText.setText(message == null || message.trim().isEmpty()
                ? getString(R.string.xhs_not_integrated) : message);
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
            String text = getString(R.string.parse_failed, message);
            if (message.contains("空响应") || message.toLowerCase(Locale.ROOT).contains("cookie")) {
                text = text + "\n\n" + getString(R.string.need_cookie_tip);
            }
            b.errorText.setText(text);
        });
    }

    private void bind(Aweme aweme) {
        if (b == null) {
            return;
        }
        current = aweme;
        currentXhs = null;
        currentUnified = null;
        currentXhsImageUrls.clear();
        qualityIndex = 0;
        exitSelection();

        Glide.with(this).load(aweme.coverUrl).centerCrop().into(b.cover);
        String name = aweme.authorName == null || aweme.authorName.isEmpty() ? "抖音用户" : aweme.authorName;
        b.author.setText(name);
        b.avatar.setText(name.substring(0, 1));
        loadAuthorAvatar(aweme.authorAvatar);
        b.publishTime.setText(Fmt.date(aweme.createTime));
        String rawDesc = aweme.desc == null ? "" : aweme.desc.trim();
        String copyDesc = CaptionUtils.forCopy(rawDesc);
        b.desc.setText(rawDesc.isEmpty() ? "（无文案）" : rawDesc);
        boolean hasDesc = !rawDesc.isEmpty();
        boolean canCopy = !copyDesc.isEmpty();
        b.descCopyHint.setVisibility(canCopy ? View.VISIBLE : View.GONE);
        b.desc.setClickable(hasDesc);
        b.desc.setOnClickListener(hasDesc ? v -> copyCaption() : null);
        b.descCopyHint.setOnClickListener(canCopy ? v -> copyCaption() : null);
        b.stats.setText("赞 " + Fmt.count(aweme.diggCount)
                + "   ·   评论 " + Fmt.count(aweme.commentCount)
                + "   ·   分享 " + Fmt.count(aweme.shareCount));

        if (aweme.isAlbum() && aweme.album != null) {
            b.coverFrame.setVisibility(View.GONE);
            b.typeBadge.setText(getString(R.string.type_album));
            b.typePill.setText(getString(R.string.type_album));
            b.qualityLayout.setVisibility(View.GONE);
            b.albumSection.setVisibility(View.VISIBLE);
            b.albumHint.setVisibility(View.VISIBLE);
            b.albumTitle.setText(getString(aweme.album.live ? R.string.album_live : R.string.album_title,
                    aweme.album.count()));
            albumAdapter.submit(aweme.album.displayUrls());
            b.btnDownload.setText(getString(R.string.download_album_count, aweme.album.count()));
            b.btnDownload.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_download));
        } else {
            b.coverFrame.setVisibility(View.VISIBLE);
            String duration = aweme.durationText();
            b.typeBadge.setText(duration.isEmpty()
                    ? getString(R.string.type_video)
                    : getString(R.string.type_badge_format, getString(R.string.type_video), duration));
            b.typePill.setText(getString(R.string.type_video));
            b.albumSection.setVisibility(View.GONE);
            b.qualityLayout.setVisibility(View.VISIBLE);
            b.coverQuality.setVisibility(View.VISIBLE);
            buildQualityChips(aweme.qualities);
            b.btnDownload.setText(R.string.download);
            b.btnDownload.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_download));
        }
        b.resultCard.setVisibility(View.VISIBLE);
        saveHistory(aweme);
        clearInputAfterParseSuccess();
    }

    /** 渲染小红书统一结果；复用主工程结果卡片、图集多选与下载中心，不复制原小红书页面。 */
    private void bindXhs(UnifiedParseResult result) {
        if (b == null || result == null || result.xhsData == null) {
            return;
        }
        XhsWorkData data = result.xhsData;
        current = null;
        currentXhs = data;
        currentUnified = result;
        currentXhsImageUrls.clear();
        for (UnifiedMediaItem item : data.mediaResources) {
            if (item != null && "image".equals(item.mediaType)
                    && item.url != null && !item.url.trim().isEmpty()
                    && !currentXhsImageUrls.contains(item.url)) {
                currentXhsImageUrls.add(item.url);
            }
        }
        qualityIndex = 0;
        exitSelection();

        if (data.coverUrl != null && !data.coverUrl.isEmpty()) {
            Glide.with(this).load(data.coverUrl).centerCrop().into(b.cover);
        } else {
            b.cover.setImageDrawable(null);
        }
        String name = data.authorName == null || data.authorName.trim().isEmpty()
                ? "小红书用户" : data.authorName.trim();
        b.author.setText(name);
        b.avatar.setText(name.substring(0, 1));
        loadAuthorAvatar(data.authorAvatar);
        b.publishTime.setText("");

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
        b.desc.setText(rawDesc.isEmpty() ? "（无文案）" : rawDesc);
        boolean hasDesc = !rawDesc.isEmpty();
        b.descCopyHint.setVisibility(hasDesc ? View.VISIBLE : View.GONE);
        b.desc.setClickable(hasDesc);
        b.desc.setOnClickListener(hasDesc ? v -> copyCaption() : null);
        b.descCopyHint.setOnClickListener(hasDesc ? v -> copyCaption() : null);
        b.stats.setText("赞 " + Fmt.count(data.likedCount)
                + "   ·   收藏 " + Fmt.count(data.collectedCount)
                + "   ·   评论 " + Fmt.count(data.commentCount));

        if (!currentXhsImageUrls.isEmpty()) {
            b.coverFrame.setVisibility(View.GONE);
            b.typeBadge.setText(getString(R.string.type_album));
            b.typePill.setText(getString(R.string.type_album));
            b.qualityLayout.setVisibility(View.GONE);
            b.albumSection.setVisibility(View.VISIBLE);
            b.albumHint.setVisibility(View.VISIBLE);
            b.albumTitle.setText(getString(R.string.album_title, currentXhsImageUrls.size()));
            albumAdapter.submit(currentXhsImageUrls);
            b.btnDownload.setText(getString(R.string.download_album_count,
                    currentXhsImageUrls.size()));
            b.btnDownload.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_download));
        } else {
            b.coverFrame.setVisibility(View.VISIBLE);
            b.typeBadge.setText(getString(R.string.type_video));
            b.typePill.setText(getString(R.string.type_video));
            b.albumSection.setVisibility(View.GONE);
            b.qualityLayout.setVisibility(View.GONE);
            b.coverQuality.setVisibility(View.GONE);
            b.btnDownload.setText(R.string.download);
            b.btnDownload.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_download));
        }
        b.resultCard.setVisibility(View.VISIBLE);
        saveHistoryXhs(result);
        clearInputAfterParseSuccess();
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

    /** 解析成功后清空输入框，避免旧链接残留在解析页；结果卡片与历史记录保持不变。 */
    private void clearInputAfterParseSuccess() {
        pendingLink = null;
        clipboardLink = null;
        if (b == null) {
            return;
        }
        b.inputText.setText("");
        b.clipboardHint.setVisibility(View.GONE);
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
        if (current == null && currentXhs != null) {
            if (currentXhsImageUrls.isEmpty()) {
                return;
            }
            selected.clear();
            for (int i = 0; i < currentXhsImageUrls.size(); i++) {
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
        b.albumTitle.setTextColor(ContextCompat.getColor(requireContext(), R.color.ink));
        b.btnCopy.setText(R.string.copy_link);
        b.btnCopy.setIcon(ContextCompat.getDrawable(requireContext(), R.drawable.ic_copy));
        if (current != null && current.isAlbum() && current.album != null) {
            b.albumTitle.setText(getString(current.album.live ? R.string.album_live : R.string.album_title,
                    current.album.count()));
            b.btnDownload.setText(getString(R.string.download_album_count, current.album.count()));
        } else if (currentXhs != null && !currentXhsImageUrls.isEmpty()) {
            b.albumTitle.setText(getString(R.string.album_title, currentXhsImageUrls.size()));
            b.btnDownload.setText(getString(R.string.download_album_count,
                    currentXhsImageUrls.size()));
        }
    }

    private void applySelection() {
        if (b == null || (current == null && currentXhs == null)) {
            return;
        }
        if (current == null && (currentXhs == null || currentXhsImageUrls.isEmpty())) {
            return;
        }
        if (current != null && current.album == null && currentXhsImageUrls.isEmpty()) {
            return;
        }
        albumAdapter.setSelectionMode(true);
        albumAdapter.setSelected(selected);
        b.albumCancel.setVisibility(View.VISIBLE);
        b.albumHint.setVisibility(View.GONE);
        b.albumTitle.setTextColor(ContextCompat.getColor(requireContext(), R.color.brand));
        b.albumTitle.setText(getString(R.string.album_selected, selected.size()));
        b.btnCopy.setText(R.string.album_select_all);
        b.btnCopy.setIcon(null);
        b.btnDownload.setText(getString(R.string.album_download_selected, selected.size()));
    }

    // ---- 下载 ----

    private void onDownloadClick() {
        if (current == null && currentXhs == null) {
            return;
        }
        boolean xhsAlbum = currentXhs != null && !currentXhsImageUrls.isEmpty();
        if ((current != null && current.isAlbum() && current.album != null || xhsAlbum)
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

    private void startDownload() {
        if (b == null) {
            return;
        }
        if (current == null && currentXhs != null) {
            startXhsDownload();
            return;
        }
        if (current == null) {
            return;
        }
        List<DownloadCenter.Task> tasks = new ArrayList<>();
        String base = Fmt.fileName(current.desc, current.awemeId);
        if (current.isAlbum() && current.album != null) {
            DownloadCenter.Kind kind = current.album.live
                    ? DownloadCenter.Kind.VIDEO : DownloadCenter.Kind.IMAGE;
            List<Integer> indexes = new ArrayList<>();
            if (selectionMode) {
                indexes.addAll(selected);
            } else {
                for (int i = 0; i < current.album.urls.size(); i++) {
                    indexes.add(i);
                }
            }
            for (int index : indexes) {
                if (index < 0 || index >= current.album.urls.size()) {
                    continue;
                }
                String title = current.desc == null || current.desc.trim().isEmpty()
                        ? base
                        : current.desc.trim() + " · " + (index + 1);
                String mediaUrl = current.album.urls.get(index);
                String ext = DownloadNamingPolicy.resolveExtension(mediaUrl,
                        kind == DownloadCenter.Kind.IMAGE ? ".jpg" : ".mp4");
                tasks.add(new DownloadCenter.Task(mediaUrl,
                        DownloadNamingPolicy.generateCandidate(ext),
                        current.coverUrl, title, kind, PlatformType.DOUYIN, ext,
                        DownloadNamingPolicy.folderFor(PlatformType.DOUYIN)));
            }
        } else {
            Quality quality = selectedQuality();
            if (quality == null) {
                toast("没有可用的视频地址");
                return;
            }
            String videoExt = DownloadNamingPolicy.resolveExtension(quality.url, ".mp4");
            tasks.add(new DownloadCenter.Task(quality.url,
                    DownloadNamingPolicy.generateCandidate(videoExt),
                    current.coverUrl, current.desc, DownloadCenter.Kind.VIDEO,
                    PlatformType.DOUYIN, videoExt,
                    DownloadNamingPolicy.folderFor(PlatformType.DOUYIN)));
        }
        lastDownloadResult = null;
        beginDownloadTasks(tasks);
    }

    private void startXhsDownload() {
        XhsWorkData data = currentXhs;
        if (data == null) {
            return;
        }
        List<DownloadCenter.Task> tasks = new ArrayList<>();
        String folder = DownloadNamingPolicy.folderFor(PlatformType.XHS);
        String title = data.title == null || data.title.trim().isEmpty()
                ? (data.description == null ? "" : data.description.trim())
                : data.title.trim();
        String cover = data.coverUrl == null ? "" : data.coverUrl;
        if (!currentXhsImageUrls.isEmpty()) {
            List<UnifiedMediaItem> imageItems = new ArrayList<>();
            for (UnifiedMediaItem item : data.mediaResources) {
                if (item != null && "image".equals(item.mediaType)
                        && item.url != null && !item.url.trim().isEmpty()
                        && !containsItemUrl(imageItems, item.url)) {
                    imageItems.add(item);
                }
            }
            List<Integer> indexes = new ArrayList<>();
            if (selectionMode) {
                indexes.addAll(selected);
            } else {
                for (int i = 0; i < currentXhsImageUrls.size(); i++) {
                    indexes.add(i);
                }
            }
            for (int index : indexes) {
                if (index < 0 || index >= currentXhsImageUrls.size()) {
                    continue;
                }
                String mediaUrl = currentXhsImageUrls.get(index);
                String imageExt = DownloadNamingPolicy.resolveExtension(mediaUrl, ".jpg");
                tasks.add(new DownloadCenter.Task(mediaUrl,
                        DownloadNamingPolicy.generateCandidate(imageExt),
                        cover, title, DownloadCenter.Kind.IMAGE, PlatformType.XHS,
                        imageExt, folder));
                if (index < imageItems.size()) {
                    String liveUrl = imageItems.get(index).liveVideoUrl;
                    if (liveUrl != null && !liveUrl.trim().isEmpty()) {
                        String liveExt = DownloadNamingPolicy.resolveExtension(liveUrl, ".mp4");
                        tasks.add(new DownloadCenter.Task(liveUrl,
                                DownloadNamingPolicy.generateCandidate(liveExt),
                                cover, title, DownloadCenter.Kind.VIDEO, PlatformType.XHS,
                                liveExt, folder));
                    }
                }
            }
        } else {
            String videoUrl = data.videoUrl == null ? "" : data.videoUrl.trim();
            if (videoUrl.isEmpty()) {
                for (UnifiedMediaItem item : data.mediaResources) {
                    if (item != null && "video".equals(item.mediaType)
                            && item.url != null && !item.url.trim().isEmpty()) {
                        videoUrl = item.url.trim();
                        break;
                    }
                }
            }
            if (videoUrl.isEmpty()) {
                toast(getString(R.string.no_link));
                return;
            }
            String videoExt = DownloadNamingPolicy.resolveExtension(videoUrl, ".mp4");
            tasks.add(new DownloadCenter.Task(videoUrl,
                    DownloadNamingPolicy.generateCandidate(videoExt),
                    cover, title, DownloadCenter.Kind.VIDEO, PlatformType.XHS,
                    videoExt, folder));
        }
        if (tasks.isEmpty()) {
            toast(getString(R.string.no_link));
            return;
        }
        lastDownloadResult = null;
        beginDownloadTasks(tasks);
    }

    private static boolean containsItemUrl(List<UnifiedMediaItem> items, String url) {
        for (UnifiedMediaItem item : items) {
            if (item != null && url.equals(item.url)) {
                return true;
            }
        }
        return false;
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
        if (current == null && currentXhs == null) {
            return;
        }
        String text;
        if (currentXhs != null) {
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
            manager.setPrimaryClip(ClipData.newPlainText(
                    currentXhs != null ? "xhs-caption" : "douyin-caption", text));
            toast(getString(R.string.caption_copied));
        }
    }

    private void copyLink() {
        if (current == null && currentXhs == null) {
            return;
        }
        String url;
        if (currentXhs != null) {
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
            manager.setPrimaryClip(ClipData.newPlainText(
                    currentXhs != null ? "xhs" : "douyin", url));
            toast(getString(R.string.copied));
        }
    }

    private void openImagePreview(int initialIndex) {
        if (!isAdded()) {
            return;
        }
        List<String> displayUrls = null;
        if (currentXhs != null && !currentXhsImageUrls.isEmpty()) {
            displayUrls = currentXhsImageUrls;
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
        List<DownloadCenter.Task> tasks = new ArrayList<>();
        if (currentXhs != null) {
            String folder = DownloadNamingPolicy.folderFor(PlatformType.XHS);
            String title = currentXhs.title == null || currentXhs.title.trim().isEmpty()
                    ? (currentXhs.description == null ? "" : currentXhs.description.trim())
                    : currentXhs.title.trim();
            String cover = currentXhs.coverUrl == null ? "" : currentXhs.coverUrl;
            String imageExt = DownloadNamingPolicy.resolveExtension(url, ".jpg");
            tasks.add(new DownloadCenter.Task(url,
                    DownloadNamingPolicy.generateCandidate(imageExt), cover, title,
                    DownloadCenter.Kind.IMAGE, PlatformType.XHS, imageExt, folder));
            for (UnifiedMediaItem item : currentXhs.mediaResources) {
                if (item != null && "image".equals(item.mediaType) && url.equals(item.url)
                        && item.liveVideoUrl != null && !item.liveVideoUrl.trim().isEmpty()) {
                    String liveExt = DownloadNamingPolicy.resolveExtension(item.liveVideoUrl, ".mp4");
                    tasks.add(new DownloadCenter.Task(item.liveVideoUrl,
                            DownloadNamingPolicy.generateCandidate(liveExt), cover, title,
                            DownloadCenter.Kind.VIDEO, PlatformType.XHS, liveExt, folder));
                    break;
                }
            }
            lastDownloadResult = null;
            beginDownloadTasks(tasks);
            return;
        }
        String name = Fmt.fileName(current == null ? "" : current.desc, "douyin_image");
        String title = current == null || current.desc == null || current.desc.trim().isEmpty()
                ? name : current.desc.trim();
        String cover = current == null ? "" : current.coverUrl;
        String imageExt = DownloadNamingPolicy.resolveExtension(url, ".jpg");
        tasks.add(new DownloadCenter.Task(url,
                DownloadNamingPolicy.generateCandidate(imageExt), cover, title,
                DownloadCenter.Kind.IMAGE, PlatformType.DOUYIN, imageExt,
                DownloadNamingPolicy.folderFor(PlatformType.DOUYIN)));

        if (current != null && current.isAlbum() && current.album != null) {
            String videoUrl = current.album.liveVideoPairAt(index, url);
            if (videoUrl != null && !videoUrl.equals(url)) {
                String liveExt = DownloadNamingPolicy.resolveExtension(videoUrl, ".mp4");
                tasks.add(new DownloadCenter.Task(videoUrl,
                        DownloadNamingPolicy.generateCandidate(liveExt), cover, title,
                        DownloadCenter.Kind.VIDEO, PlatformType.DOUYIN, liveExt,
                        DownloadNamingPolicy.folderFor(PlatformType.DOUYIN)));
            }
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
            b.clipboardHint.setText(R.string.clipboard_replace_found);
            b.clipboardHint.setVisibility(View.VISIBLE);
        }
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
        b.statusCard.setVisibility(View.VISIBLE);
        b.statusText.setText(text);
        b.progress.setVisibility(View.VISIBLE);
    }

    private void hideLoading() {
        if (b != null) {
            b.statusCard.setVisibility(View.GONE);
            b.btnParse.setEnabled(true);
        }
    }

    private void toast(String text) {
        if (isAdded()) {
            Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show();
        }
    }
}