package com.douyinparse.app.history;

import com.douyinparse.app.core.platform.PlatformType;

import org.json.JSONException;
import org.json.JSONObject;

/** 一条本地解析历史。 */
public class HistoryRecord {

    public String awemeId = "";
    public String url = "";
    public String title = "";
    public String author = "";
    public String coverUrl = "";
    public String type = "video";
    public String quality = "";
    public int imageCount;
    public long time;
    /** 平台标识：douyin/xhs，旧记录缺省按 douyin 兼容。 */
    public String platform = PlatformType.DOUYIN.id;

    public boolean isAlbum() {
        return "image".equals(type);
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("aweme_id", awemeId);
            json.put("url", url);
            json.put("title", title);
            json.put("author", author);
            json.put("cover", coverUrl);
            json.put("type", type);
            json.put("quality", quality);
            json.put("count", imageCount);
            json.put("time", time);
            json.put("platform", platform);
        } catch (JSONException ignored) {
        }
        return json;
    }

    public static HistoryRecord fromJson(JSONObject json) {
        HistoryRecord record = new HistoryRecord();
        if (json == null) {
            return record;
        }
        record.awemeId = json.optString("aweme_id", "");
        record.url = json.optString("url", "");
        record.title = json.optString("title", "");
        record.author = json.optString("author", "");
        record.coverUrl = json.optString("cover", "");
        record.type = json.optString("type", "video");
        record.quality = json.optString("quality", "");
        record.imageCount = json.optInt("count", 0);
        record.time = json.optLong("time", 0);
        record.platform = PlatformType.fromId(json.optString("platform", "douyin")).id;
        return record;
    }
}