package com.douyinparse.app.ui;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.PagerSnapHelper;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.douyinparse.app.R;
import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.databinding.DialogImagePreviewBinding;
import com.douyinparse.app.databinding.ItemPreviewPageBinding;
import com.douyinparse.app.xhs.model.XhsWorkData;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 全屏图集预览（暗夜液态玻璃 4.0）。负责浏览、缩放、关闭和单张保存交互；
 * 下载任务构建、命名和 Live 图与视频配对仍复用 ParseFragment 既有链路。
 */
public class ImagePreviewDialogFragment extends DialogFragment {

    public interface SaveListener {
        void onSavePreviewImage(@NonNull String url, int index);
    }

    private static final String ARG_URLS = "preview_urls";
    private static final String ARG_INDEX = "preview_index";
    private static final long SAVE_CLICK_COOLDOWN_MS = 800L;
    private static final int MAX_VISIBLE_DOTS = 8;

    private DialogImagePreviewBinding b;
    private final List<String> urls = new ArrayList<>();
    private int currentIndex;
    private PageAdapter pageAdapter;
    private PagerSnapHelper snapHelper;
    private boolean userPagingStarted;

    private ActivityResultLauncher<String> storagePermission;
    private String pendingSaveUrl;
    private int pendingSaveIndex = -1;
    private final Map<String, Long> recentSaveClicks = new HashMap<>();

    private final Map<Integer, Boolean> pageLoaded = new HashMap<>();
    private boolean currentPageLive;
    @Nullable
    private String currentLiveVideoUrl;
    private int currentLiveState = LivePhotoView.STATE_IDLE;
    private boolean liveUserPaused;
    private boolean pagerIdle = true;
    private boolean resumed;
    private boolean currentPageLoaded;
    private boolean zoomActive;
    private float currentZoomFactor = 1f;
    private boolean homeIndicatorAllowed = true;
    private int dotInactiveWidthPx;
    private int dotActiveWidthPx;
    private int dotHeightPx;
    private int dotGapPx;
    private int dotWindowStart;

    public static ImagePreviewDialogFragment newInstance(@NonNull ArrayList<String> urls, int index) {
        ImagePreviewDialogFragment fragment = new ImagePreviewDialogFragment();
        Bundle args = new Bundle();
        args.putStringArrayList(ARG_URLS, urls);
        args.putInt(ARG_INDEX, index);
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setStyle(STYLE_NO_FRAME, R.style.Theme_DouyinParse_ImagePreview);
        storagePermission = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),
                granted -> {
                    String url = pendingSaveUrl;
                    int index = pendingSaveIndex;
                    pendingSaveUrl = null;
                    pendingSaveIndex = -1;
                    if (url == null) {
                        return;
                    }
                    if (granted) {
                        submitPreviewSave(url, index);
                    } else {
                        toast(getString(R.string.permission_needed));
                    }
                });
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        b = DialogImagePreviewBinding.inflate(inflater, container, false);
        return b.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Bundle args = getArguments();
        ArrayList<String> passed = args == null ? null : args.getStringArrayList(ARG_URLS);
        if (passed == null || passed.isEmpty()) {
            dismissAllowingStateLoss();
            return;
        }

        urls.clear();
        urls.addAll(passed);
        int initial = args.getInt(ARG_INDEX, 0);
        currentIndex = Math.max(0, Math.min(initial, urls.size() - 1));

        LinearLayoutManager layoutManager = new LinearLayoutManager(
                requireContext(), LinearLayoutManager.HORIZONTAL, false);
        b.previewPager.setLayoutManager(layoutManager);
        b.previewPager.setOverScrollMode(View.OVER_SCROLL_NEVER);
        snapHelper = new PagerSnapHelper();
        snapHelper.attachToRecyclerView(b.previewPager);
        pageAdapter = new PageAdapter();
        b.previewPager.setAdapter(pageAdapter);
        b.previewPager.post(() -> {
            if (b != null) {
                b.previewPager.scrollToPosition(currentIndex);
                updatePage(currentIndex);
            }
        });

        b.previewClose.setOnClickListener(v -> dismissAllowingStateLoss());
        b.previewSave.setOnClickListener(v -> saveCurrentImage());
        b.previewLiveBadge.setOnClickListener(v -> toggleLivePlayback());

        b.previewPager.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (!userPagingStarted || snapHelper == null) {
                    return;
                }
                View snapView = snapHelper.findSnapView(layoutManager);
                if (snapView == null) {
                    return;
                }
                int position = layoutManager.getPosition(snapView);
                if (position != RecyclerView.NO_POSITION && position != currentIndex) {
                    updatePage(position);
                }
            }

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    userPagingStarted = true;
                    pagerIdle = false;
                    pauseCurrentLive();
                } else if (newState == RecyclerView.SCROLL_STATE_SETTLING) {
                    pagerIdle = false;
                }
                if (newState == RecyclerView.SCROLL_STATE_IDLE && userPagingStarted
                        && snapHelper != null) {
                    pagerIdle = true;
                    View snapView = snapHelper.findSnapView(layoutManager);
                    if (snapView != null) {
                        int position = layoutManager.getPosition(snapView);
                        if (position != RecyclerView.NO_POSITION) {
                            updatePage(position);
                            resetZoomAt(position);
                            maybeStartLivePlayback();
                        }
                    }
                }
            }
        });

        applyWindowInsets();
        initDotMetrics();
        buildDots();
        updatePage(currentIndex);
        View.OnLayoutChangeListener contentInsetListener =
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                    updatePagerContentInsets();
                    updateGestureHintPosition();
                };
        b.previewTopBar.addOnLayoutChangeListener(contentInsetListener);
        b.previewBottomPanel.addOnLayoutChangeListener(contentInsetListener);
        b.previewRoot.post(() -> {
            applyChromeScreenOffset();
            updatePagerContentInsets();
            updateGestureHintPosition();
        });
    }

    /**
     * 对齐设计稿：顶部栏距屏幕顶端 56dp，缩放胶囊距屏幕顶端 58dp。
     * Dialog 的根布局有时从状态栏下方开始，这里按根布局在屏幕中的实际位置换算。
     */
    private void applyChromeScreenOffset() {
        if (b == null) {
            return;
        }
        int[] location = new int[2];
        b.previewRoot.getLocationOnScreen(location);
        int rootTop = location[1];

        ViewGroup.MarginLayoutParams topParams =
                (ViewGroup.MarginLayoutParams) b.previewTopBar.getLayoutParams();
        int topMargin = Math.max(0, dp(56) - rootTop);
        if (topParams.topMargin != topMargin) {
            topParams.topMargin = topMargin;
            b.previewTopBar.setLayoutParams(topParams);
        }

        ViewGroup.MarginLayoutParams zoomParams =
                (ViewGroup.MarginLayoutParams) b.previewZoomChip.getLayoutParams();
        int zoomMargin = Math.max(0, dp(58) - rootTop);
        if (zoomParams.topMargin != zoomMargin) {
            zoomParams.topMargin = zoomMargin;
            b.previewZoomChip.setLayoutParams(zoomParams);
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog == null || dialog.getWindow() == null) {
            return;
        }
        Window window = dialog.getWindow();
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        window.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        window.setDimAmount(1f);
    }

    @Override
    public void onResume() {
        super.onResume();
        resumed = true;
        maybeStartLivePlayback();
    }

    @Override
    public void onPause() {
        resumed = false;
        pauseCurrentLive();
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        pendingSaveUrl = null;
        pendingSaveIndex = -1;
        pageLoaded.clear();
        if (b != null) {
            stopAndReleaseAllLive();
            b.previewSave.animate().cancel();
            b.previewTopBar.animate().cancel();
            b.previewBottomPanel.animate().cancel();
            b.previewGestureHint.animate().cancel();
            b.previewPager.setAdapter(null);
        }
        b = null;
        super.onDestroyView();
    }

    private void applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(b.previewRoot, (root, insets) -> {
            int statusTop = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top;
            int navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;

            ViewGroup.MarginLayoutParams topParams =
                    (ViewGroup.MarginLayoutParams) b.previewTopBar.getLayoutParams();
            topParams.leftMargin = dp(16);
            topParams.rightMargin = dp(16);
            topParams.topMargin = dp(56);
            b.previewTopBar.setLayoutParams(topParams);

            ViewGroup.MarginLayoutParams bottomParams =
                    (ViewGroup.MarginLayoutParams) b.previewBottomPanel.getLayoutParams();
            bottomParams.leftMargin = dp(14);
            bottomParams.rightMargin = dp(14);
            bottomParams.bottomMargin = Math.max(dp(24), navBottom + dp(12));
            b.previewBottomPanel.setLayoutParams(bottomParams);

            ViewGroup.MarginLayoutParams zoomParams =
                    (ViewGroup.MarginLayoutParams) b.previewZoomChip.getLayoutParams();
            zoomParams.topMargin = dp(58);
            b.previewZoomChip.setLayoutParams(zoomParams);
            b.previewRoot.post(this::applyChromeScreenOffset);

            homeIndicatorAllowed = navBottom <= dp(4);
            if (b.previewHomeIndicator != null) {
                b.previewHomeIndicator.setVisibility(
                        homeIndicatorAllowed && !zoomActive ? View.VISIBLE : View.INVISIBLE);
            }
            updateGestureHintPosition();
            return WindowInsetsCompat.CONSUMED;
        });
    }

    private void updatePagerContentInsets() {
        if (b == null || b.previewRoot.getHeight() <= 0) {
            return;
        }
        int rootHeight = b.previewRoot.getHeight();
        int topInset = b.previewTopBar.getBottom() + dp(18);
        int bottomInset = dp(18);
        View bottomPanel = b.previewBottomPanel;
        if (bottomPanel != null && bottomPanel.getHeight() > 0 && bottomPanel.getTop() > 0) {
            // 让图片/实况的可视区域止于底部保存栏上方，避免图片被底部面板遮挡并整体偏下。
            bottomInset = Math.max(bottomInset,
                    rootHeight - bottomPanel.getTop() + dp(12));
        }
        if (topInset >= 0 && bottomInset >= 0
                && (b.previewPager.getPaddingTop() != topInset
                || b.previewPager.getPaddingBottom() != bottomInset)) {
            b.previewPager.setPadding(0, topInset, 0, bottomInset);
            b.previewPager.setClipToPadding(false);
        }
    }

    private void updateGestureHintPosition() {
        if (b == null) {
            return;
        }
        int rootHeight = b.previewRoot.getHeight();
        int panelTop = b.previewBottomPanel.getTop();
        if (rootHeight <= 0 || panelTop <= 0) {
            return;
        }
        int bottomMargin = rootHeight - panelTop + dp(6);
        ViewGroup.MarginLayoutParams params =
                (ViewGroup.MarginLayoutParams) b.previewGestureHint.getLayoutParams();
        if (params.bottomMargin != bottomMargin) {
            params.bottomMargin = bottomMargin;
            b.previewGestureHint.setLayoutParams(params);
        }
    }

    private void initDotMetrics() {
        dotInactiveWidthPx = dp(6);
        dotActiveWidthPx = dp(22);
        dotHeightPx = dp(6);
        dotGapPx = dp(6);
    }

    private int visibleDotCount() {
        return Math.min(urls.size(), MAX_VISIBLE_DOTS);
    }

    private void buildDots() {
        b.previewDots.removeAllViews();
        if (urls.size() <= 1) {
            b.previewDots.setVisibility(View.GONE);
            return;
        }
        b.previewDots.setVisibility(View.VISIBLE);
        int count = visibleDotCount();
        for (int i = 0; i < count; i++) {
            View dot = new View(requireContext());
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    dotInactiveWidthPx, dotHeightPx);
            params.setMarginEnd(i == count - 1 ? 0 : dotGapPx);
            dot.setLayoutParams(params);
            dot.setBackgroundResource(R.drawable.bg_preview_dot);
            b.previewDots.addView(dot);
        }
        updateDots();
    }

    private void updatePage(int position) {
        if (b == null || urls.isEmpty()) {
            return;
        }
        int previousIndex = currentIndex;
        currentIndex = Math.max(0, Math.min(position, urls.size() - 1));
        currentZoomFactor = 1f;
        zoomActive = false;
        String url = urls.get(currentIndex);
        currentLiveVideoUrl = liveVideoUrlAt(currentIndex, url);
        currentPageLive = currentLiveVideoUrl != null;
        currentLiveState = LivePhotoView.STATE_IDLE;
        liveUserPaused = false;
        Boolean loaded = pageLoaded.get(currentIndex);
        currentPageLoaded = loaded != null && loaded;
        stopLivePlaybackExcept(currentIndex);
        if (previousIndex == currentIndex) {
            PageAdapter.PageHolder holder = findHolder(currentIndex);
            if (holder != null && currentPageLive) {
                holder.setLiveLayerVisible(true);
            }
        }
        updateCountText();
        updateDots();
        refreshPreviewChrome(false);
        maybeStartLivePlayback();
    }

    private void updateCountText() {
        String current = String.valueOf(currentIndex + 1);
        String total = String.valueOf(urls.size());
        String full = getString(R.string.image_preview_count, currentIndex + 1, urls.size());
        SpannableStringBuilder styled = new SpannableStringBuilder(full);
        int currentEnd = Math.min(current.length(), full.length());
        styled.setSpan(new AbsoluteSizeSpan(15, true), 0, currentEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        styled.setSpan(new StyleSpan(Typeface.BOLD), 0, currentEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        styled.setSpan(new ForegroundColorSpan(0xFFFFFFFF), 0, currentEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        int slashStart = full.indexOf('/');
        if (slashStart >= 0) {
            styled.setSpan(new AbsoluteSizeSpan(12, true), slashStart, slashStart + 1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            styled.setSpan(new ForegroundColorSpan(0x57FFFFFF), slashStart, slashStart + 1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        int totalStart = full.length() - total.length();
        if (totalStart >= current.length()) {
            styled.setSpan(new AbsoluteSizeSpan(13, true), totalStart, full.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            styled.setSpan(new StyleSpan(Typeface.BOLD), totalStart, full.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            styled.setSpan(new ForegroundColorSpan(0x94FFFFFF), totalStart, full.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        b.previewCount.setText(styled);
    }

    private void updateDots() {
        int count = visibleDotCount();
        if (count <= 0 || b.previewDots.getChildCount() != count) {
            return;
        }
        dotWindowStart = Math.max(0, Math.min(currentIndex - (count - 1) / 2,
                urls.size() - count));
        int activePosition = currentIndex - dotWindowStart;
        for (int i = 0; i < count; i++) {
            View dot = b.previewDots.getChildAt(i);
            boolean active = i == activePosition;
            dot.setSelected(active);
            ViewGroup.LayoutParams params = dot.getLayoutParams();
            int targetWidth = active ? dotActiveWidthPx : dotInactiveWidthPx;
            if (params.width != targetWidth || params.height != dotHeightPx) {
                params.width = targetWidth;
                params.height = dotHeightPx;
                dot.setLayoutParams(params);
            }
        }
    }

    private void refreshPreviewChrome(boolean animate) {
        if (b == null) {
            return;
        }
        boolean chromeVisible = !zoomActive;
        setOverlayVisible(b.previewTopBar, chromeVisible, animate);
        setOverlayVisible(b.previewBottomPanel, chromeVisible, animate);
        boolean showHint = chromeVisible && currentPageLoaded;
        setOverlayVisible(b.previewGestureHint, showHint, animate);
        if (b.previewGestureHint != null) {
            b.previewGestureHint.setText(currentPageLive
                    ? liveHintTextRes() : R.string.preview_gesture_hint);
        }
        if (b.previewHomeIndicator != null) {
            setOverlayVisible(b.previewHomeIndicator,
                    chromeVisible && homeIndicatorAllowed, animate);
        }
        b.previewZoomChip.setVisibility(zoomActive ? View.VISIBLE : View.GONE);
        b.previewLiveBadge.setVisibility(currentPageLive ? View.VISIBLE : View.GONE);
        b.previewSaveText.setText(currentPageLive
                ? R.string.preview_save_live : R.string.save_this_image);
        b.previewSave.setEnabled(currentPageLoaded);
        b.previewSave.setAlpha(currentPageLoaded ? 1f : 0.36f);
        if (b.previewZoomValue != null) {
            b.previewZoomValue.setText(String.format(Locale.CHINA, "%.1f×", currentZoomFactor));
        }
    }

    private void setOverlayVisible(@Nullable View view, boolean visible, boolean animate) {
        if (view == null) {
            return;
        }
        view.animate().cancel();
        if (visible) {
            view.setVisibility(View.VISIBLE);
            if (animate) {
                view.animate().alpha(1f).setDuration(180).start();
            } else {
                view.setAlpha(1f);
            }
        } else if (animate && view.getVisibility() == View.VISIBLE) {
            view.animate().alpha(0f).setDuration(180).withEndAction(() -> {
                if (view.getAlpha() <= 0.01f) {
                    view.setVisibility(View.INVISIBLE);
                }
            }).start();
        } else {
            view.setAlpha(0f);
            view.setVisibility(View.INVISIBLE);
        }
    }

    private void onZoomChanged(int position, float zoomFactor) {
        if (b == null || position != currentIndex) {
            return;
        }
        currentZoomFactor = zoomFactor;
        boolean zoomed = zoomFactor > 1.02f;
        if (b.previewZoomValue != null) {
            b.previewZoomValue.setText(String.format(Locale.CHINA, "%.1f×", zoomFactor));
        }
        if (zoomed != zoomActive) {
            zoomActive = zoomed;
            PageAdapter.PageHolder holder = findHolder(currentIndex);
            if (zoomActive) {
                pauseCurrentLive();
                if (holder != null) {
                    holder.setLiveLayerVisible(false);
                }
            } else {
                if (holder != null) {
                    holder.setLiveLayerVisible(true);
                }
                maybeStartLivePlayback();
            }
            refreshPreviewChrome(true);
        }
    }

    @Nullable
    private String liveVideoUrlAt(int position, String url) {
        if (url == null || url.trim().isEmpty()) {
            return null;
        }
        Fragment parent = getParentFragment();
        if (parent == null) {
            return null;
        }
        try {
            Field currentField = parent.getClass().getDeclaredField("current");
            currentField.setAccessible(true);
            Object current = currentField.get(parent);
            if (current instanceof Aweme) {
                Aweme aweme = (Aweme) current;
                return aweme.album == null ? null : aweme.album.liveVideoPairAt(position, url);
            }
            Field xhsField = parent.getClass().getDeclaredField("currentXhs");
            xhsField.setAccessible(true);
            Object xhs = xhsField.get(parent);
            if (!(xhs instanceof XhsWorkData)) {
                return null;
            }
            for (UnifiedMediaItem item : ((XhsWorkData) xhs).mediaResources) {
                if (item != null && "image".equals(item.mediaType) && url.equals(item.url)
                        && item.hasLiveVideo()) {
                    return item.liveVideoUrl;
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean isLivePair(int position, String url) {
        return liveVideoUrlAt(position, url) != null;
    }

    private int liveHintTextRes() {
        switch (currentLiveState) {
            case LivePhotoView.STATE_PLAYING:
                return R.string.preview_live_playing_hint;
            case LivePhotoView.STATE_PAUSED:
                return R.string.preview_live_paused_hint;
            case LivePhotoView.STATE_ERROR:
                return R.string.preview_live_error_hint;
            case LivePhotoView.STATE_LOADING:
            default:
                return R.string.preview_live_loading_hint;
        }
    }

    private void onImageTapped(int position) {
        if (position != currentIndex) {
            return;
        }
        if (currentPageLive) {
            toggleLivePlayback();
        }
    }

    private void toggleLivePlayback() {
        if (b == null || !currentPageLive || currentLiveVideoUrl == null || zoomActive) {
            return;
        }
        if (currentLiveState == LivePhotoView.STATE_PLAYING) {
            liveUserPaused = true;
            pauseCurrentLive();
        } else if (currentLiveState == LivePhotoView.STATE_ERROR) {
            liveUserPaused = false;
            currentLiveState = LivePhotoView.STATE_LOADING;
            refreshPreviewChrome(false);
            PageAdapter.PageHolder holder = findHolder(currentIndex);
            if (holder != null) {
                holder.playLive(currentLiveVideoUrl);
            }
        } else {
            liveUserPaused = false;
            resumeCurrentLive();
        }
    }

    private void pauseCurrentLive() {
        if (!currentPageLive) {
            return;
        }
        PageAdapter.PageHolder holder = findHolder(currentIndex);
        if (holder != null) {
            holder.pauseLive();
        }
        if (currentLiveState != LivePhotoView.STATE_PAUSED) {
            currentLiveState = LivePhotoView.STATE_PAUSED;
            refreshPreviewChrome(false);
        }
    }

    private void resumeCurrentLive() {
        if (!currentPageLive || currentLiveVideoUrl == null) {
            return;
        }
        currentLiveState = LivePhotoView.STATE_LOADING;
        refreshPreviewChrome(false);
        PageAdapter.PageHolder holder = findHolder(currentIndex);
        if (holder != null) {
            holder.setLiveLayerVisible(true);
            holder.playLive(currentLiveVideoUrl);
        }
    }

    private void maybeStartLivePlayback() {
        if (b == null || !resumed || !pagerIdle || zoomActive || liveUserPaused) {
            return;
        }
        if (!currentPageLive || currentLiveVideoUrl == null || !currentPageLoaded) {
            return;
        }
        PageAdapter.PageHolder holder = findHolder(currentIndex);
        if (holder == null) {
            return;
        }
        holder.setLiveLayerVisible(true);
        holder.playLive(currentLiveVideoUrl);
    }

    private void onLiveStateChanged(int position, int state) {
        if (b == null || position != currentIndex || !currentPageLive) {
            return;
        }
        if (currentLiveState != state) {
            currentLiveState = state;
            refreshPreviewChrome(false);
        }
    }

    @Nullable
    private PageAdapter.PageHolder findHolder(int position) {
        if (b == null || position < 0) {
            return null;
        }
        RecyclerView.ViewHolder holder =
                b.previewPager.findViewHolderForAdapterPosition(position);
        if (holder instanceof PageAdapter.PageHolder) {
            return (PageAdapter.PageHolder) holder;
        }
        LinearLayoutManager layoutManager =
                (LinearLayoutManager) b.previewPager.getLayoutManager();
        if (layoutManager == null) {
            return null;
        }
        View page = layoutManager.findViewByPosition(position);
        if (page == null) {
            return null;
        }
        RecyclerView.ViewHolder childHolder = b.previewPager.getChildViewHolder(page);
        return childHolder instanceof PageAdapter.PageHolder
                ? (PageAdapter.PageHolder) childHolder : null;
    }

    private void stopLivePlaybackExcept(int keepPosition) {
        if (b == null) {
            return;
        }
        for (int i = 0; i < b.previewPager.getChildCount(); i++) {
            View child = b.previewPager.getChildAt(i);
            RecyclerView.ViewHolder holder = b.previewPager.getChildViewHolder(child);
            if (!(holder instanceof PageAdapter.PageHolder)) {
                continue;
            }
            int adapterPosition = holder.getBindingAdapterPosition();
            if (adapterPosition != RecyclerView.NO_POSITION && adapterPosition != keepPosition) {
                ((PageAdapter.PageHolder) holder).stopLive();
            }
        }
    }

    private void stopAndReleaseAllLive() {
        if (b == null || b.previewPager == null) {
            return;
        }
        for (int i = 0; i < b.previewPager.getChildCount(); i++) {
            View child = b.previewPager.getChildAt(i);
            RecyclerView.ViewHolder holder = b.previewPager.getChildViewHolder(child);
            if (holder instanceof PageAdapter.PageHolder) {
                ((PageAdapter.PageHolder) holder).releaseLive();
            }
        }
    }

    private void resetZoomAt(int position) {
        if (b == null) {
            return;
        }
        LinearLayoutManager layoutManager =
                (LinearLayoutManager) b.previewPager.getLayoutManager();
        if (layoutManager == null) {
            return;
        }
        View page = layoutManager.findViewByPosition(position);
        if (page != null) {
            ZoomImageView image = page.findViewById(R.id.preview_image);
            if (image != null) {
                image.resetZoom();
            }
        }
    }

    private void saveCurrentImage() {
        if (urls.isEmpty() || currentIndex < 0 || currentIndex >= urls.size()) {
            return;
        }
        int index = currentIndex;
        String url = urls.get(index);
        if (url == null || url.trim().isEmpty()) {
            toast(getString(R.string.preview_save_failed));
            return;
        }
        if (pendingSaveUrl != null) {
            return;
        }

        String key = saveKey(url, index);
        long now = SystemClock.elapsedRealtime();
        Long lastClick = recentSaveClicks.get(key);
        if (lastClick != null && now - lastClick < SAVE_CLICK_COOLDOWN_MS) {
            return;
        }
        if (recentSaveClicks.size() > 64) {
            recentSaveClicks.clear();
        }
        recentSaveClicks.put(key, now);

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && ContextCompat.checkSelfPermission(requireContext(),
                Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingSaveUrl = url;
            pendingSaveIndex = index;
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            return;
        }
        submitPreviewSave(url, index);
    }

    private void submitPreviewSave(String url, int index) {
        SaveListener listener = findSaveListener();
        if (listener == null) {
            toast(getString(R.string.preview_save_failed));
            return;
        }
        int result = PreviewSaveCoordinator.get(requireContext())
                .enqueue(listener, getParentFragment(), url, index);
        if (result == PreviewSaveCoordinator.RESULT_SUBMITTED
                || result == PreviewSaveCoordinator.RESULT_QUEUED) {
            playSaveFeedback();
            toast(getString(R.string.preview_save_added));
        } else if (result == PreviewSaveCoordinator.RESULT_DUPLICATE) {
            toast(getString(R.string.preview_save_duplicate));
        } else {
            toast(getString(R.string.preview_save_failed));
        }
    }

    private void playSaveFeedback() {
        if (b == null) {
            return;
        }
        View button = b.previewSave;
        button.animate().cancel();
        button.setScaleX(1f);
        button.setScaleY(1f);
        button.animate()
                .scaleX(0.97f)
                .scaleY(0.97f)
                .setDuration(70)
                .withEndAction(() -> {
                    if (b == null || b.previewSave != button) {
                        return;
                    }
                    button.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(140)
                            .start();
                })
                .start();
    }

    private static String saveKey(String url, int index) {
        return index + "|" + url;
    }

    private void toast(String text) {
        if (getContext() != null) {
            Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show();
        }
    }

    @Nullable
    private SaveListener findSaveListener() {
        if (getParentFragment() instanceof SaveListener) {
            return (SaveListener) getParentFragment();
        }
        if (getActivity() instanceof SaveListener) {
            return (SaveListener) getActivity();
        }
        return null;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private class PageAdapter extends RecyclerView.Adapter<PageAdapter.PageHolder> {

        @NonNull
        @Override
        public PageHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemPreviewPageBinding itemBinding = ItemPreviewPageBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new PageHolder(itemBinding);
        }

        // 所有异步/延迟回调均已通过 holder.getBindingAdapterPosition() 获取实时位置；
// onBind 内仅同步使用 position，lint 对含 DismissListener 匿名类的绑定方法存在保守误报。
        @SuppressLint("RecyclerView")
        @Override
        public void onBindViewHolder(@NonNull PageHolder holder, int position) {
            String url = urls.get(position);
            ItemPreviewPageBinding item = holder.binding;
            item.previewLiveVideo.setStateListener(null);
            item.previewLiveVideo.stop();
            holder.liveVideoUrl = liveVideoUrlAt(position, url);
            pageLoaded.put(position, false);
            item.previewImage.setZoomListener(null);
            item.previewImage.setTapListener(null);
            item.previewImage.resetZoom();
            item.previewImage.setDismissListener(new ZoomImageView.DismissListener() {
                @Override
                public void onDismissDrag(float progress) {
                    if (b == null) {
                        return;
                    }
                    float alpha = 1f - progress;
                    b.previewTopBar.setAlpha(alpha);
                    b.previewBottomPanel.setAlpha(alpha);
                    b.previewGestureHint.setAlpha(alpha);
                    b.previewHomeIndicator.setAlpha(alpha);
                    applyLiveDismissDrag(item.previewLiveVideo, progress);
                }

                @Override
                public void onDismissCancel() {
                    if (b == null) {
                        return;
                    }
                    b.previewTopBar.animate().alpha(1f).setDuration(180).start();
                    b.previewBottomPanel.animate().alpha(1f).setDuration(180).start();
                    b.previewGestureHint.animate().alpha(1f).setDuration(180).start();
                    b.previewHomeIndicator.animate().alpha(1f).setDuration(180).start();
                    item.previewLiveVideo.animate()
                            .translationY(0f)
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(200)
                            .start();
                }

                @Override
                public void onDismissConfirmed() {
                    if (b != null && item.previewLiveVideo.getVisibility() == View.VISIBLE) {
                        item.previewLiveVideo.animate()
                                .translationY(b.previewPager.getHeight() * 1.15f)
                                .alpha(0f)
                                .setDuration(220)
                                .start();
                    }
                    dismissAllowingStateLoss();
                }
            });
            item.previewImage.setZoomListener(
                    factor -> onZoomChanged(holder.getBindingAdapterPosition(), factor));
            item.previewImage.setTapListener(
                    () -> onImageTapped(holder.getBindingAdapterPosition()));
            item.previewRetry.setOnClickListener(v -> {
                int adapterPosition = holder.getBindingAdapterPosition();
                if (adapterPosition != RecyclerView.NO_POSITION
                        && adapterPosition < urls.size()) {
                    loadImage(holder, urls.get(adapterPosition));
                }
            });
            if (holder.liveVideoUrl != null) {
                item.previewLiveVideo.setStateListener(state -> {
                    if (holder.getBindingAdapterPosition() == currentIndex) {
                        onLiveStateChanged(currentIndex, state);
                    }
                });
            }
            if (position == currentIndex) {
                currentPageLoaded = false;
                refreshPreviewChrome(false);
            }
            loadImage(holder, url);
        }

        private void applyLiveDismissDrag(LivePhotoView view, float progress) {
            if (view == null || b == null || view.getVisibility() != View.VISIBLE) {
                return;
            }
            float dragY = progress * b.previewPager.getHeight() * 0.38f;
            view.setTranslationY(dragY);
            float scale = 1f - progress * 0.05f;
            view.setScaleX(scale);
            view.setScaleY(scale);
        }

        private void loadImage(PageHolder holder, String url) {
            int adapterPosition = holder.getBindingAdapterPosition();
            if (adapterPosition == RecyclerView.NO_POSITION) {
                return;
            }
            pageLoaded.put(adapterPosition, false);
            holder.stopLive();
            holder.binding.previewLoading.setVisibility(View.VISIBLE);
            holder.binding.previewError.setVisibility(View.GONE);
            if (adapterPosition == currentIndex) {
                currentPageLoaded = false;
                currentLiveState = LivePhotoView.STATE_IDLE;
                refreshPreviewChrome(false);
            }
            final String loadUrl = url;
            Glide.with(ImagePreviewDialogFragment.this)
                    .load(loadUrl)
                    .listener(new RequestListener<Drawable>() {
                        @Override
                        public boolean onLoadFailed(@Nullable GlideException e, Object model,
                                                    Target<Drawable> target, boolean isFirstResource) {
                            int pos = holder.getBindingAdapterPosition();
                            holder.binding.previewLoading.setVisibility(View.GONE);
                            holder.binding.previewError.setVisibility(View.VISIBLE);
                            if (pos == RecyclerView.NO_POSITION) {
                                return false;
                            }
                            pageLoaded.put(pos, false);
                            if (pos == currentIndex) {
                                currentPageLoaded = false;
                                refreshPreviewChrome(false);
                            }
                            return false;
                        }

                        @Override
                        public boolean onResourceReady(Drawable resource, Object model,
                                                       Target<Drawable> target, DataSource dataSource,
                                                       boolean isFirstResource) {
                            int pos = holder.getBindingAdapterPosition();
                            holder.binding.previewLoading.setVisibility(View.GONE);
                            holder.binding.previewError.setVisibility(View.GONE);
                            if (pos == RecyclerView.NO_POSITION) {
                                return false;
                            }
                            pageLoaded.put(pos, true);
                            if (pos == currentIndex) {
                                currentPageLoaded = true;
                                refreshPreviewChrome(true);
                                maybeStartLivePlayback();
                            }
                            holder.binding.previewImage.post(holder.binding.previewImage::resetZoom);
                            return false;
                        }
                    })
                    .into(holder.binding.previewImage);
        }

        @Override
        public void onViewRecycled(@NonNull PageHolder holder) {
            holder.binding.previewImage.setZoomListener(null);
            holder.binding.previewImage.setTapListener(null);
            holder.binding.previewImage.setDismissListener(null);
            holder.releaseLive();
            Glide.with(ImagePreviewDialogFragment.this).clear(holder.binding.previewImage);
            super.onViewRecycled(holder);
        }

        @Override
        public int getItemCount() {
            return urls.size();
        }

        class PageHolder extends RecyclerView.ViewHolder {
            final ItemPreviewPageBinding binding;
            @Nullable
            String liveVideoUrl;

            PageHolder(ItemPreviewPageBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }

            void playLive(@Nullable String url) {
                if (url == null || url.trim().isEmpty()) {
                    return;
                }
                liveVideoUrl = url;
                binding.previewLiveVideo.play(url);
            }

            void pauseLive() {
                binding.previewLiveVideo.pause();
            }

            void resumeLive() {
                binding.previewLiveVideo.resume();
            }

            void setLiveLayerVisible(boolean visible) {
                binding.previewLiveVideo.setLayerVisible(visible);
            }

            void stopLive() {
                binding.previewLiveVideo.stop();
            }

            void releaseLive() {
                binding.previewLiveVideo.setStateListener(null);
                binding.previewLiveVideo.release();
            }
        }
    }
}
