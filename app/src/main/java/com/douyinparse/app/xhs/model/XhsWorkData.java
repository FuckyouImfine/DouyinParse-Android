package com.douyinparse.app.xhs.model;

import com.douyinparse.app.core.model.UnifiedMediaItem;

import java.util.ArrayList;
import java.util.List;

/**
 * 小红书平台专属数据结构：独立实现字段映射，保留真实响应字段与空值语义。
 * 不包含任何来自受限本地工程或 AGPL 参考项目的代码。
 */
public class XhsWorkData {

    public String workId = "";
    public String sourceUrl = "";
    public String title = "";
    public String description = "";
    public String authorId = "";
    public String authorName = "";
    public String authorAvatar = "";
    public String coverUrl = "";
    public String videoUrl = "";
    public String mediaType = "unknown";
    /** WorkDetail 的 JSON 文本表示，仅来自实际页面响应。 */
    public Object workDetail;
    public final List<UnifiedMediaItem> mediaResources = new ArrayList<>();
    public final List<String> tags = new ArrayList<>();
    public int collectedCount;
    public int likedCount;
    public int commentCount;
    public int shareCount;
    public String detailJson = "";
}