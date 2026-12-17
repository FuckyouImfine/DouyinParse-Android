package com.douyinparse.app.xhs.model;

import com.douyinparse.app.core.model.UnifiedMediaItem;

import java.util.ArrayList;
import java.util.List;

/**
 * 小红书平台专属数据结构占位（WorkDetail / MediaResource / tags / collectedCount / detailJson）。
 * 仅定义字段，不包含、不复制任何未授权源码实现。
 */
public class XhsWorkData {

    public Object workDetail;
    public final List<UnifiedMediaItem> mediaResources = new ArrayList<>();
    public final List<String> tags = new ArrayList<>();
    public int collectedCount;
    public String detailJson = "";
}