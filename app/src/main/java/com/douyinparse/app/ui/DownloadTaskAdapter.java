package com.douyinparse.app.ui;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.douyinparse.app.R;
import com.douyinparse.app.databinding.ItemDownloadTaskBinding;
import com.douyinparse.app.util.DownloadCenter;
import com.douyinparse.app.util.Fmt;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 下载任务卡片列表。进度更新只改当前卡片的进度相关字段，避免整页闪烁。 */
public class DownloadTaskAdapter extends RecyclerView.Adapter<DownloadTaskAdapter.Holder> {

    private static final Object PAYLOAD_PROGRESS = new Object();

    private final List<DownloadCenter.TaskState> items = new ArrayList<>();

    public void submit(List<DownloadCenter.TaskState> next) {
        if (next == null) {
            next = new ArrayList<>();
        }
        if (next.size() != items.size() || !sameStructure(next)) {
            items.clear();
            items.addAll(next);
            notifyDataSetChanged();
            return;
        }

        List<Integer> full = new ArrayList<>();
        List<Integer> progress = new ArrayList<>();
        for (int i = 0; i < next.size(); i++) {
            DownloadCenter.TaskState old = items.get(i);
            DownloadCenter.TaskState item = next.get(i);
            if (old.status != item.status || !sameText(old.message, item.message)
                    || old.totalBytes != item.totalBytes) {
                full.add(i);
            } else if (old.percent != item.percent || old.bytes != item.bytes
                    || old.speed != item.speed) {
                progress.add(i);
            }
            items.set(i, item);
        }
        for (int index : full) {
            notifyItemChanged(index);
        }
        for (int index : progress) {
            notifyItemChanged(index, PAYLOAD_PROGRESS);
        }
    }

    private boolean sameStructure(List<DownloadCenter.TaskState> next) {
        for (int i = 0; i < next.size(); i++) {
            DownloadCenter.TaskState old = items.get(i);
            DownloadCenter.TaskState item = next.get(i);
            if (!sameText(old.url, item.url) || !sameText(old.name, item.name)) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameText(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(ItemDownloadTaskBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        holder.bind(items.get(position));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position,
                                 @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && payloads.contains(PAYLOAD_PROGRESS)) {
            holder.bindProgress(items.get(position));
        } else {
            holder.bind(items.get(position));
        }
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class Holder extends RecyclerView.ViewHolder {
        private final ItemDownloadTaskBinding b;

        Holder(ItemDownloadTaskBinding binding) {
            super(binding.getRoot());
            this.b = binding;
        }

        void bind(DownloadCenter.TaskState item) {
            b.downloadItemTitle.setText(item.title);
            b.downloadItemName.setText(item.name);
            b.downloadItemPlay.setVisibility(item.kind == DownloadCenter.Kind.VIDEO
                    ? android.view.View.VISIBLE : android.view.View.GONE);

            Object tag = b.downloadItemCover.getTag();
            if (item.coverUrl == null || item.coverUrl.isEmpty()) {
                if (tag != null) {
                    Glide.with(b.downloadItemCover).clear(b.downloadItemCover);
                    b.downloadItemCover.setTag(null);
                }
                b.downloadItemCover.setImageDrawable(null);
            } else if (!item.coverUrl.equals(tag)) {
                b.downloadItemCover.setTag(item.coverUrl);
                Glide.with(b.downloadItemCover)
                        .load(item.coverUrl)
                        .centerCrop()
                        .into(b.downloadItemCover);
            }

            applyStatus(item);
        }

        void bindProgress(DownloadCenter.TaskState item) {
            int percent = Math.max(0, Math.min(100, item.percent));
            b.downloadItemProgress.setMax(100);
            b.downloadItemProgress.setProgress(percent);
            b.downloadItemPercent.setText(String.format(Locale.CHINA, "%d%%", percent));
            b.downloadItemSize.setText(sizeText(item));
            if (item.status == DownloadCenter.ItemStatus.DOWNLOADING) {
                String speed = Fmt.speed(item.speed);
                b.downloadItemSpeed.setText(speed);
                b.downloadItemSpeed.setTextColor(ContextCompat.getColor(
                        b.getRoot().getContext(), R.color.ink_3));
            }
        }

        private void applyStatus(DownloadCenter.TaskState item) {
            int percent = Math.max(0, Math.min(100, item.percent));
            b.downloadItemProgress.setMax(100);
            b.downloadItemProgress.setProgress(percent);
            b.downloadItemSize.setText(sizeText(item));
            b.downloadItemSpeed.setTextColor(ContextCompat.getColor(
                    b.getRoot().getContext(), R.color.ink_3));

            switch (item.status) {
                case DONE:
                    boolean caveat = item.visibilityRisk || item.tempCleanupFailed
                            || !item.mediaLibraryVisibilityConfirmed;
                    b.downloadItemStatus.setText(R.string.download_status_done);
                    b.downloadItemStatus.setTextColor(color(caveat ? R.color.warn : R.color.cyan));
                    b.downloadItemStatus.setBackgroundResource(
                            caveat ? R.drawable.bg_pill_warn : R.drawable.bg_pill_ok);
                    b.downloadItemPercent.setText("100%");
                    b.downloadItemSpeed.setText(item.message == null || item.message.isEmpty()
                            ? b.getRoot().getContext().getString(R.string.download_status_done)
                            : item.message);
                    b.downloadItemSpeed.setTextColor(
                            color(caveat ? R.color.warn : R.color.ink_3));
                    break;
                case FAILED:
                    b.downloadItemStatus.setText(R.string.download_status_failed);
                    b.downloadItemStatus.setTextColor(color(R.color.danger));
                    b.downloadItemStatus.setBackgroundResource(R.drawable.bg_pill_warn);
                    b.downloadItemPercent.setText(String.format(Locale.CHINA, "%d%%", percent));
                    b.downloadItemSpeed.setText(item.message == null || item.message.isEmpty()
                            ? b.getRoot().getContext().getString(R.string.download_status_failed)
                            : item.message);
                    b.downloadItemSpeed.setTextColor(color(R.color.danger));
                    break;
                case PAUSED:
                    b.downloadItemStatus.setText(R.string.download_status_paused);
                    b.downloadItemStatus.setTextColor(color(R.color.warn));
                    b.downloadItemStatus.setBackgroundResource(R.drawable.bg_pill_warn);
                    b.downloadItemPercent.setText(String.format(Locale.CHINA, "%d%%", percent));
                    b.downloadItemSpeed.setText(R.string.download_status_paused);
                    break;
                case DOWNLOADING:
                    b.downloadItemStatus.setText(R.string.download_status_downloading);
                    b.downloadItemStatus.setTextColor(color(R.color.brand));
                    b.downloadItemStatus.setBackgroundResource(R.drawable.bg_pill_brand);
                    b.downloadItemPercent.setText(String.format(Locale.CHINA, "%d%%", percent));
                    b.downloadItemSpeed.setText(Fmt.speed(item.speed));
                    break;
                case WAITING:
                default:
                    b.downloadItemStatus.setText(R.string.download_status_waiting);
                    b.downloadItemStatus.setTextColor(color(R.color.warn));
                    b.downloadItemStatus.setBackgroundResource(R.drawable.bg_pill_warn);
                    b.downloadItemPercent.setText("—");
                    b.downloadItemSpeed.setText("");
                    break;
            }
        }

        private String sizeText(DownloadCenter.TaskState item) {
            if (item.totalBytes > 0) {
                return Fmt.bytes(item.bytes) + " / " + Fmt.bytes(item.totalBytes);
            }
            if (item.bytes > 0) {
                return Fmt.bytes(item.bytes);
            }
            if (item.status == DownloadCenter.ItemStatus.WAITING) {
                return b.getRoot().getContext().getString(R.string.download_waiting_start);
            }
            return b.getRoot().getContext().getString(R.string.download_size_unknown);
        }

        private int color(int id) {
            return ContextCompat.getColor(b.getRoot().getContext(), id);
        }
    }
}