package com.douyinparse.app.history;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.douyinparse.app.R;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.databinding.ItemHistoryGroupBinding;
import com.douyinparse.app.databinding.ItemHistoryHeaderBinding;
import com.douyinparse.app.databinding.ItemHistoryRowBinding;
import com.douyinparse.app.xhs.parser.XhsHtmlParser;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 历史列表：日期分组标题 + 玻璃卡片（卡片内多行，行间细分隔线）。 */
public class HistoryAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    public interface Listener {
        void onClick(HistoryRecord record);

        void onLongClick(HistoryRecord record);
    }

    private static final int TYPE_HEADER = 0;
    private static final int TYPE_GROUP = 1;

    private final List<Row> rows = new ArrayList<>();
    private final Listener listener;
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private final SimpleDateFormat dateFormat = new SimpleDateFormat("M月d日", Locale.CHINA);

    private static class Row {
        String header;
        boolean showDate;
        final List<HistoryRecord> records = new ArrayList<>();
    }

    public HistoryAdapter(Listener listener) {
        this.listener = listener;
    }

    public void submit(List<HistoryRecord> records) {
        rows.clear();
        long todayStart = startOfToday();
        List<HistoryRecord> today = new ArrayList<>();
        List<HistoryRecord> yesterday = new ArrayList<>();
        List<HistoryRecord> earlier = new ArrayList<>();
        for (HistoryRecord record : records) {
            if (record.time >= todayStart) {
                today.add(record);
            } else if (record.time >= todayStart - 24L * 60 * 60 * 1000) {
                yesterday.add(record);
            } else {
                earlier.add(record);
            }
        }
        addGroup("今天", today, false);
        addGroup("昨天", yesterday, false);
        addGroup("更早", earlier, true);
        notifyDataSetChanged();
    }

    private void addGroup(String title, List<HistoryRecord> records, boolean showDate) {
        if (records.isEmpty()) {
            return;
        }
        Row header = new Row();
        header.header = title;
        rows.add(header);

        Row group = new Row();
        group.header = title;
        group.showDate = showDate;
        group.records.addAll(records);
        rows.add(group);
    }

    private static long startOfToday() {
        Calendar calendar = Calendar.getInstance();
        calendar.set(Calendar.HOUR_OF_DAY, 0);
        calendar.set(Calendar.MINUTE, 0);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        return calendar.getTimeInMillis();
    }

    @Override
    public int getItemViewType(int position) {
        return rows.get(position).records.isEmpty() ? TYPE_HEADER : TYPE_GROUP;
    }

    @Override
    public int getItemCount() {
        return rows.size();
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == TYPE_HEADER) {
            return new HeaderVH(ItemHistoryHeaderBinding.inflate(inflater, parent, false));
        }
        return new GroupVH(ItemHistoryGroupBinding.inflate(inflater, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        Row row = rows.get(position);
        if (holder instanceof HeaderVH) {
            ((HeaderVH) holder).binding.historyGroupTitle.setText(row.header);
        } else if (holder instanceof GroupVH) {
            ((GroupVH) holder).bind(row);
        }
    }

    /** 分组头（当前实现把标题放进卡片前的独立行）。 */
    static class HeaderVH extends RecyclerView.ViewHolder {
        final ItemHistoryHeaderBinding binding;

        HeaderVH(ItemHistoryHeaderBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }

    class GroupVH extends RecyclerView.ViewHolder {
        final ItemHistoryGroupBinding binding;
        final Context context;

        GroupVH(ItemHistoryGroupBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            this.context = binding.getRoot().getContext();
        }

        void bind(Row row) {
            LinearLayout container = binding.historyGroupCard;
            container.removeAllViews();
            LayoutInflater inflater = LayoutInflater.from(context);
            for (int i = 0; i < row.records.size(); i++) {
                if (i > 0) {
                    View divider = new View(context);
                    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
                    params.setMarginStart(dp(60));
                    divider.setLayoutParams(params);
                    divider.setBackgroundColor(
                            androidx.core.content.ContextCompat.getColor(context, R.color.hairline));
                    container.addView(divider);
                }
                ItemHistoryRowBinding rowBinding = ItemHistoryRowBinding.inflate(
                        inflater, container, false);
                bindRow(rowBinding, row.records.get(i), row.showDate);
                container.addView(rowBinding.getRoot());
            }
        }

        private void bindRow(ItemHistoryRowBinding rowBinding, HistoryRecord record, boolean showDate) {
            String title = record.title == null || record.title.isEmpty() ? "无文案" : record.title;
            rowBinding.historyTitle.setText(title);

            boolean xhs = PlatformType.XHS.id.equals(record.platform);
            boolean kuaishou = PlatformType.KUAISHOU.id.equals(record.platform);
            // 快手单图与图集共用 image 类型，按图片数量区分「图片」与「图集」。
            boolean singleImage = kuaishou && "image".equals(record.type) && record.imageCount <= 1;
            String typeText = singleImage
                    ? context.getString(R.string.type_image)
                    : (record.isAlbum()
                    ? context.getString(R.string.type_album)
                    : context.getString(R.string.type_video));
            rowBinding.historyType.setText(typeText);
            String platformName = xhs ? context.getString(R.string.platform_xhs)
                    : (kuaishou ? context.getString(R.string.platform_kuaishou)
                    : context.getString(R.string.platform_douyin));
            rowBinding.historyType.setContentDescription(platformName + " · " + typeText);

            String metaType;
            if (singleImage) {
                metaType = context.getString(R.string.type_image);
            } else if (record.isAlbum()) {
                metaType = context.getString(R.string.history_type_album,
                        Math.max(record.imageCount, 0));
            } else if ((xhs || kuaishou) && (record.quality == null || record.quality.isEmpty())) {
                metaType = context.getString(R.string.type_video);
            } else {
                metaType = record.quality == null || record.quality.isEmpty()
                        ? context.getString(R.string.history_unknown_quality) : record.quality;
            }
            String time = showDate
                    ? dateFormat.format(new Date(record.time))
                    : timeFormat.format(new Date(record.time));
            String author = record.author == null || record.author.isEmpty()
                    ? (xhs ? "小红书用户" : (kuaishou ? "快手用户" : "抖音用户")) : record.author;
            rowBinding.historyMeta.setText(author + " · " + metaType + " · " + time);

            rowBinding.historyThumb.setImageResource(R.drawable.bg_cover_placeholder);
            String coverUrl = normalizeCoverUrl(record.coverUrl);
            if (!coverUrl.isEmpty()) {
                Glide.with(rowBinding.historyThumb)
                        .load(coverUrl)
                        .placeholder(R.drawable.bg_cover_placeholder)
                        .error(R.drawable.bg_cover_placeholder)
                        .fallback(R.drawable.bg_cover_placeholder)
                        .centerCrop()
                        .into(rowBinding.historyThumb);
            }
            rowBinding.getRoot().setOnClickListener(v -> {
                if (listener != null) {
                    listener.onClick(record);
                }
            });
            rowBinding.getRoot().setOnLongClickListener(v -> {
                if (listener != null) {
                    listener.onLongClick(record);
                }
                return true;
            });
        }

        private static String normalizeCoverUrl(String coverUrl) {
            if (coverUrl == null) {
                return "";
            }
            String trimmed = coverUrl.trim();
            if (trimmed.startsWith("http://")) {
                // 兼容旧历史里的明文 urlPre：统一转换到 HTTPS 稳定图源，避免被明文策略拦截。
                String stable = XhsHtmlParser.stableImageUrl(trimmed);
                if (!stable.isEmpty()) {
                    return stable;
                }
            }
            return trimmed;
        }

        private int dp(int value) {
            return Math.round(value * context.getResources().getDisplayMetrics().density);
        }
    }
}