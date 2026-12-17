package com.douyinparse.app.core.model;

import java.util.HashMap;
import java.util.Map;

/** 统一媒体资源项：图片、视频或 Live 图集封面图（可关联 liveVideoUrl）。 */
public class UnifiedMediaItem {

    public String url = "";
    public String coverUrl = "";
    public String title = "";
    public String quality = "";
    public String mimeType = "";
    public String extension = "";
    public String mediaType = "";
    public String liveVideoUrl = "";
    public int bitRate;
    public int index;
    public final Map<String, Object> extras = new HashMap<>();

    public boolean hasLiveVideo() {
        return liveVideoUrl != null && !liveVideoUrl.trim().isEmpty();
    }
}