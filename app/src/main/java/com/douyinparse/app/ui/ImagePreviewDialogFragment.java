package com.douyinparse.app.ui;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.DialogFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.PagerSnapHelper;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.douyinparse.app.R;
import com.douyinparse.app.databinding.DialogImagePreviewBinding;
import com.douyinparse.app.databinding.ItemPreviewPageBinding;

import java.util.ArrayList;
import java.util.List;

/**
 * 全屏图集预览。只负责浏览、缩放、关闭和回传当前保存动作；
 * 下载任务、权限、命名和下载弹层仍由 ParseFragment 既有链路处理。
 */
public class ImagePreviewDialogFragment extends DialogFragment {

    public interface SaveListener {
        void onSavePreviewImage(@NonNull String url, int index);
    }

    private static final String ARG_URLS = "preview_urls";
    private static final String ARG_INDEX = "preview_index";

    private DialogImagePreviewBinding b;
    private final List<String> urls = new ArrayList<>();
    private int currentIndex;
    private PageAdapter pageAdapter;
    private PagerSnapHelper snapHelper;
    private boolean userPagingStarted;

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
                }
                if (newState == RecyclerView.SCROLL_STATE_IDLE && userPagingStarted
                        && snapHelper != null) {
                    View snapView = snapHelper.findSnapView(layoutManager);
                    if (snapView != null) {
                        int position = layoutManager.getPosition(snapView);
                        if (position != RecyclerView.NO_POSITION) {
                            updatePage(position);
                            resetZoomAt(position);
                        }
                    }
                }
            }
        });

        applyWindowInsets();
        buildDots();
        updatePage(currentIndex);
        View.OnLayoutChangeListener contentInsetListener =
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        updatePagerContentInsets();
        b.previewTopBar.addOnLayoutChangeListener(contentInsetListener);
        b.previewBottomPanel.addOnLayoutChangeListener(contentInsetListener);
        b.previewRoot.post(this::updatePagerContentInsets);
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
    public void onDestroyView() {
        if (b != null) {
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
            topParams.topMargin = statusTop + dp(8);
            b.previewTopBar.setLayoutParams(topParams);

            b.previewBottomPanel.setPadding(dp(20), dp(12), dp(20), navBottom + dp(10));
            return WindowInsetsCompat.CONSUMED;
        });
    }

    private void updatePagerContentInsets() {
        if (b == null || b.previewRoot.getHeight() <= 0) {
            return;
        }
        int topInset = b.previewTopBar.getBottom() + dp(2);
        int bottomInset = b.previewRoot.getHeight() - b.previewBottomPanel.getTop() + dp(2);
        if (topInset >= 0 && bottomInset >= 0
                && (b.previewPager.getPaddingTop() != topInset
                || b.previewPager.getPaddingBottom() != bottomInset)) {
            b.previewPager.setPadding(0, topInset, 0, bottomInset);
            b.previewPager.setClipToPadding(false);
        }
    }

    private void buildDots() {
        b.previewDots.removeAllViews();
        if (urls.size() <= 1) {
            b.previewDots.setVisibility(View.GONE);
            return;
        }
        b.previewDots.setVisibility(View.VISIBLE);
        for (int i = 0; i < urls.size(); i++) {
            View dot = new View(requireContext());
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(6), dp(6));
            params.setMarginEnd(dp(6));
            dot.setLayoutParams(params);
            dot.setBackgroundResource(R.drawable.bg_preview_dot);
            dot.setSelected(i == currentIndex);
            b.previewDots.addView(dot);
        }
    }

    private void updatePage(int position) {
        if (b == null || urls.isEmpty()) {
            return;
        }
        currentIndex = Math.max(0, Math.min(position, urls.size() - 1));
        b.previewCount.setText(getString(R.string.image_preview_count,
                currentIndex + 1, urls.size()));
        for (int i = 0; i < b.previewDots.getChildCount(); i++) {
            View dot = b.previewDots.getChildAt(i);
            boolean active = i == currentIndex;
            dot.setSelected(active);
            ViewGroup.LayoutParams params = dot.getLayoutParams();
            int targetWidth = active ? dp(20) : dp(6);
            if (params.width != targetWidth) {
                params.width = targetWidth;
                dot.setLayoutParams(params);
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
        SaveListener listener = findSaveListener();
        dismissAllowingStateLoss();
        if (listener != null) {
            listener.onSavePreviewImage(url, index);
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

        @Override
        public void onBindViewHolder(@NonNull PageHolder holder, int position) {
            String url = urls.get(position);
            holder.binding.previewImage.resetZoom();
            holder.binding.previewLoading.setVisibility(View.VISIBLE);
            holder.binding.previewError.setVisibility(View.GONE);
            holder.binding.previewRetry.setOnClickListener(v -> loadImage(holder, url));
            holder.binding.previewImage.setDismissListener(new ZoomImageView.DismissListener() {
                @Override
                public void onDismissDrag(float progress) {
                    if (b == null) {
                        return;
                    }
                    float alpha = 1f - progress;
                    b.previewTopBar.setAlpha(alpha);
                    b.previewBottomPanel.setAlpha(alpha);
                }

                @Override
                public void onDismissCancel() {
                    if (b == null) {
                        return;
                    }
                    b.previewTopBar.animate().alpha(1f).setDuration(180).start();
                    b.previewBottomPanel.animate().alpha(1f).setDuration(180).start();
                }

                @Override
                public void onDismissConfirmed() {
                    dismissAllowingStateLoss();
                }
            });
            loadImage(holder, url);
        }

        private void loadImage(PageHolder holder, String url) {
            Glide.with(ImagePreviewDialogFragment.this)
                    .load(url)
                    .listener(new RequestListener<Drawable>() {
                        @Override
                        public boolean onLoadFailed(@Nullable GlideException e, Object model,
                                                    Target<Drawable> target, boolean isFirstResource) {
                            holder.binding.previewLoading.setVisibility(View.GONE);
                            holder.binding.previewError.setVisibility(View.VISIBLE);
                            return false;
                        }

                        @Override
                        public boolean onResourceReady(Drawable resource, Object model,
                                                       Target<Drawable> target, DataSource dataSource,
                                                       boolean isFirstResource) {
                            holder.binding.previewLoading.setVisibility(View.GONE);
                            holder.binding.previewError.setVisibility(View.GONE);
                            holder.binding.previewImage.post(holder.binding.previewImage::resetZoom);
                            return false;
                        }
                    })
                    .into(holder.binding.previewImage);
        }

        @Override
        public void onViewRecycled(@NonNull PageHolder holder) {
            Glide.with(ImagePreviewDialogFragment.this).clear(holder.binding.previewImage);
            super.onViewRecycled(holder);
        }

        @Override
        public int getItemCount() {
            return urls.size();
        }

        class PageHolder extends RecyclerView.ViewHolder {
            final ItemPreviewPageBinding binding;

            PageHolder(ItemPreviewPageBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
