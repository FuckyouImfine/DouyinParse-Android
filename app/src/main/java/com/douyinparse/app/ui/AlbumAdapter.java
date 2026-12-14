package com.douyinparse.app.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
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
        Glide.with(b.albumThumb).load(url).centerCrop().into(b.albumThumb);

        boolean isSelected = selected.contains(position);
        b.albumRing.setVisibility(isSelected ? View.VISIBLE : View.GONE);
        b.albumCheck.setVisibility(isSelected ? View.VISIBLE : View.GONE);
        b.albumCheckEmpty.setVisibility(selectionMode && !isSelected ? View.VISIBLE : View.GONE);
        b.albumDim.setVisibility(selectionMode && !isSelected ? View.VISIBLE : View.GONE);

        b.albumThumb.setOnClickListener(v -> {
            if (listener != null) {
                listener.onClick(position, url);
            }
        });
        b.albumThumb.setOnLongClickListener(v -> {
            if (!selectionMode && listener != null) {
                listener.onLongClick(position);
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