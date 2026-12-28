package com.douyinparse.app.kuaishou.model;

import com.douyinparse.app.core.model.UnifiedMediaItem;

import java.util.ArrayList;
import java.util.List;

/**
 * 快手作品页解析数据模型。
 * 字段只来自实际页面状态对象，缺失计数使用 -1，不伪造标题、作者或媒体地址。
 */
public class KuaishouWorkData {

    public String workId = "";
    public String sourceUrl = "";
    public String resolvedUrl = "";
    public String canonicalUrl = "";
    public String authorId = "";
    public String authorName = "";
    public String authorAvatar = "";
    public String title = "";
    public String caption = "";
    public String coverUrl = "";
    /** video / image / gallery / unknown */
    public String mediaType = "";
    public boolean singleImage;
    public long publishTimestampMillis;
    public int likeCount = -1;
    public int viewCount = -1;
    /** PC 页面未提供时为 -1。 */
    public int commentCount = -1;
    /** PC 页面未提供时为 -1。 */
    public int shareCount = -1;
    public long durationMs;
    /** pc-html / app-html */
    public String parserVariant = "";
    /** 页面提供的原始 photoType，缺失为空字符串。 */
    public String rawPhotoType = "";
    /** 仅保存归一化摘要字段，不写入原始 HTML、Cookie 或敏感 query。 */
    public String detailJson = "";
    public final List<UnifiedMediaItem> mediaResources = new ArrayList<>();
}