package com.douyinparse.app.ui;

import android.annotation.SuppressLint;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.douyinparse.app.R;
import com.douyinparse.app.databinding.ItemAlbumImageBinding;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class AlbumAdapter extends RecyclerView.Adapter<AlbumAdapter.VH> {

    public interface Listener {
        void onClick(int position, String url);

        void onLongClick(int position);
    }

    private final List<String> urls = new ArrayList<>();
    private final List<String> ratios = new ArrayList<>();
    private final Set<Integer> selected = new HashSet<>();
    private final Set<Integer> liveIndexes = new HashSet<>();
    private final Listener listener;
    private boolean selectionMode;

    public AlbumAdapter(Listener listener) {
        this.listener = listener;
    }

    public void submit(List<String> list) {
        submit(list, null);
    }

    /** 提交图集展示地址与 Live 图位置；仅影响 UI 角标，不改变媒体业务数据。 */
    public void submit(List<String> list, Set<Integer> live) {
        urls.clear();
        ratios.clear();
        selected.clear();
        liveIndexes.clear();
        if (list != null) {
            urls.addAll(list);
            for (int i = 0; i < list.size(); i++) {
                ratios.add("");
            }
        }
        if (live != null) {
            liveIndexes.addAll(live);
        }
        notifyDataSetChanged();
    }

    public void setSelectionMode(boolean enabled) {
        if (selectionMode != enabled) {
            selectionMode = enabled;
            notifyDataSetChanged();
        }
    }

    public void setSelected(Set<Integer> indexes) {
        selected.clear();
        if (indexes != null) {
            selected.addAll(indexes);
        }
        notifyDataSetChanged();
    }

    public boolean isSelectionMode() {
        return selectionMode;
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemAlbumImageBinding binding = ItemAlbumImageBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new VH(binding);
    }

    // 所有异步/延迟回调均已改为 holder.getBindingAdapterPosition()，不持有绑定位置；
// 此处仅保留 onBind 同步阶段使用 position，lint 对此类含匿名回调的方法存在保守误报。
    @SuppressLint("RecyclerView")
    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        String url = urls.get(position);
        ItemAlbumImageBinding b = holder.binding;

        // 等宽瀑布流：先读取未裁切原图尺寸，按真实宽高比设置每列高度；不再用 CenterCrop 后的目标尺寸反推比例。
        String storedRatio = ratios.get(position);
        applyRatio(b, storedRatio == null || storedRatio.isEmpty() ? "4:3" : storedRatio);

        Glide.with(b.albumThumb)
                .load(url)
                .dontTransform()
                .placeholder(R.drawable.bg_parse_thumb_placeholder)
                .error(R.drawable.bg_parse_thumb_placeholder)
                .fallback(R.drawable.bg_parse_thumb_placeholder)
                .listener(new RequestListener<Drawable>() {
                    @Override
                    public boolean onLoadFailed(@Nullable GlideException e, Object model,
                                                Target<Drawable> target, boolean isFirstResource) {
                        return false;
                    }

                    @Override
                    public boolean onResourceReady(Drawable resource, Object model,
                                                   Target<Drawable> target, DataSource dataSource,
                                                   boolean isFirstResource) {
                        if (resource == null || resource.getIntrinsicWidth() <= 0
                                || resource.getIntrinsicHeight() <= 0) {
                            return false;
                        }
                        int w = resource.getIntrinsicWidth();
                        int h = resource.getIntrinsicHeight();
                        String ratio = w + ":" + h;
                        int adapterPosition = holder.getBindingAdapterPosition();
                        if (adapterPosition != RecyclerView.NO_POSITION
                                && adapterPosition < ratios.size()
                                && !ratio.equals(ratios.get(adapterPosition))) {
                            ratios.set(adapterPosition, ratio);
                            applyRatio(b, ratio);
                            b.albumThumb.requestLayout();
                        }
                        return false;
                    }
                })
                .into(b.albumThumb);

        boolean isSelected = selected.contains(position);
        boolean isLive = liveIndexes.contains(position);
        b.albumDim.setVisibility(View.GONE);
        b.albumRing.setVisibility(isSelected ? View.VISIBLE : View.GONE);
        b.albumCheck.setVisibility(isSelected ? View.VISIBLE : View.GONE);
        b.albumCheckEmpty.setVisibility(selectionMode && !isSelected ? View.VISIBLE : View.GONE);
        b.albumLive.setVisibility(isLive ? View.VISIBLE : View.GONE);
        b.albumCheck.setSelected(isSelected);

        StringBuilder desc = new StringBuilder(b.getRoot().getContext().getString(
                com.douyinparse.app.R.string.parse_album_item_desc, position + 1));
        if (isSelected) {
            desc.append(b.getRoot().getContext().getString(
                    com.douyinparse.app.R.string.parse_album_item_selected));
        }
        if (isLive) {
            desc.append(b.getRoot().getContext().getString(
                    com.douyinparse.app.R.string.parse_album_item_live));
        }
        b.albumThumb.setContentDescription(desc);

        b.albumThumb.setOnClickListener(v -> {
            int adapterPosition = holder.getBindingAdapterPosition();
            if (adapterPosition != RecyclerView.NO_POSITION && listener != null
                    && adapterPosition < urls.size()) {
                listener.onClick(adapterPosition, urls.get(adapterPosition));
            }
        });
        b.albumThumb.setOnLongClickListener(v -> {
            int adapterPosition = holder.getBindingAdapterPosition();
            if (!selectionMode && adapterPosition != RecyclerView.NO_POSITION && listener != null) {
                listener.onLongClick(adapterPosition);
                return true;
            }
            return false;
        });
    }

    private static void applyRatio(ItemAlbumImageBinding b, String ratio) {
        ConstraintLayout.LayoutParams params =
                (ConstraintLayout.LayoutParams) b.albumThumb.getLayoutParams();
        if (!ratio.equals(params.dimensionRatio)) {
            params.dimensionRatio = ratio;
            b.albumThumb.setLayoutParams(params);
        }
    }

    @Override
    public int getItemCount() {
        return urls.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final ItemAlbumImageBinding binding;

        VH(ItemAlbumImageBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
