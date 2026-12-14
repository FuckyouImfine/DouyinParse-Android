package com.douyinparse.app.core;

import java.util.ArrayList;
import java.util.List;

/** 一条抖音作品（视频或图集）。 */
public class Aweme {
    public String awemeId = "";
    public String desc = "";
    public long createTime;
    public String authorName = "";
    public String authorAvatar = "";
    public String authorSecUid = "";
    public String coverUrl;
    public String contentType = "video";
    public long durationMs;
    public int diggCount;
    public int commentCount;
    public int shareCount;

    public final List<Quality> qualities = new ArrayList<>();
    public Album album;

    public boolean isAlbum() {
        return "image".equals(contentType);
    }

    public String bestUrl() {
        return qualities.isEmpty() ? null : qualities.get(0).url;
    }

    public String pageUrl() {
        return isAlbum()
                ? "https://www.douyin.com/note/" + awemeId
                : "https://www.douyin.com/video/" + awemeId;
    }

    public String durationText() {
        if (durationMs <= 0) {
            return "";
        }
        long totalSeconds = durationMs / 1000;
        long minutes = totalSeconds / 60;
        long seconds = totalSeconds % 60;
        return String.format(java.util.Locale.CHINA, "%d:%02d", minutes, seconds);
    }
}