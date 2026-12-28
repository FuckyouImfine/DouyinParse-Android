package com.douyinparse.app.core.model;

import java.util.HashMap;
import java.util.Map;

/** 统一媒体资源项：图片、视频或 Live 图集封面图（可关联 liveVideoUrl）。 */
public class UnifiedMediaItem {

    public String url = "";
    /** 平台返回的原始资源地址（不将缩略图冒充原图）。 */
    public String originalUrl = "";
    /** 缩略图/预览图地址，仅用于展示。 */
    public String thumbnailUrl = "";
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