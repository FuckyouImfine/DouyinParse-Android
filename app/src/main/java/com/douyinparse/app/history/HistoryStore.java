package com.douyinparse.app.history;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 解析历史：SharedPreferences 里存一个 JSON 数组，最多 50 条，
 * 同一作品重复解析只更新时间并置顶。
 */
public final class HistoryStore {

    private static final String NAME = "douyin_history";
    private static final String KEY_ITEMS = "items";
    public static final int MAX = 50;

    private HistoryStore() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static List<HistoryRecord> load(Context context) {
        List<HistoryRecord> result = new ArrayList<>();
        String raw = sp(context).getString(KEY_ITEMS, "");
        if (raw == null || raw.isEmpty()) {
            return result;
        }
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                JSONObject json = array.optJSONObject(i);
                if (json != null) {
                    result.add(HistoryRecord.fromJson(json));
                }
            }
        } catch (JSONException ignored) {
        }
        result.sort((left, right) -> Long.compare(right.time, left.time));
        return result;
    }

    public static void add(Context context, HistoryRecord record) {
        if (record == null || record.awemeId == null || record.awemeId.isEmpty()) {
            return;
        }
        List<HistoryRecord> items = load(context);
        for (int i = items.size() - 1; i >= 0; i--) {
            if (record.awemeId.equals(items.get(i).awemeId)) {
                items.remove(i);
            }
        }
        items.add(0, record);
        if (items.size() > MAX) {
            items = new ArrayList<>(items.subList(0, MAX));
        }
        save(context, items);
    }

    public static void delete(Context context, String awemeId) {
        List<HistoryRecord> items = load(context);
        for (int i = items.size() - 1; i >= 0; i--) {
            if (items.get(i).awemeId.equals(awemeId)) {
                items.remove(i);
            }
        }
        save(context, items);
    }

    public static void clear(Context context) {
        sp(context).edit().remove(KEY_ITEMS).apply();
    }

    private static void save(Context context, List<HistoryRecord> items) {
        JSONArray array = new JSONArray();
        for (HistoryRecord record : items) {
            array.put(record.toJson());
        }
        sp(context).edit().putString(KEY_ITEMS, array.toString()).apply();
    }
}