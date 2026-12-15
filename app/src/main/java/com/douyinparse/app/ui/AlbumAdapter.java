package com.douyinparse.app.ui;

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
    private final Set<Integer> selected = new HashSet<>();
    private final Listener listener;
    private boolean selectionMode;

    public AlbumAdapter(Listener listener) {
        this.listener = listener;
    }

    public void submit(List<String> list) {
        urls.clear();
        selected.clear();
        if (list != null) {
            urls.addAll(list);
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

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        String url = urls.get(position);
        ItemAlbumImageBinding b = holder.binding;

        // 图片返回前使用稳定的竖向占位比例，加载完成后按真实比例形成瀑布流。
        ConstraintLayout.LayoutParams imageParams =
                (ConstraintLayout.LayoutParams) b.albumThumb.getLayoutParams();
        imageParams.dimensionRatio = "4:5";
        b.albumThumb.setLayoutParams(imageParams);

        Glide.with(b.albumThumb)
                .load(url)
                .centerCrop()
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
                        ConstraintLayout.LayoutParams params =
                                (ConstraintLayout.LayoutParams) b.albumThumb.getLayoutParams();
                        String ratio = w + ":" + h;
                        if (!ratio.equals(params.dimensionRatio)) {
                            params.dimensionRatio = ratio;
                            b.albumThumb.setLayoutParams(params);
                        }
                        return false;
                    }
                })
                .into(b.albumThumb);

        boolean isSelected = selected.contains(position);
        b.albumRing.setVisibility(isSelected ? View.VISIBLE : View.GONE);
        b.albumCheck.setVisibility(isSelected ? View.VISIBLE : View.GONE);
        b.albumCheckEmpty.setVisibility(selectionMode && !isSelected ? View.VISIBLE : View.GONE);
        b.albumDim.setVisibility(selectionMode && !isSelected ? View.VISIBLE : View.GONE);

        b.albumThumb.setOnClickListener(v -> {
            int adapterPosition = holder.getBindingAdapterPosition();
            if (adapterPosition != RecyclerView.NO_POSITION && listener != null) {
                listener.onClick(adapterPosition, url);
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
