package com.douyinparse.app.cache;

import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.xhs.model.XhsWorkData;

/**
 * 缓存完整性校验：拒绝空结果、跨平台错配、作品 ID 与主键不一致、缺少可下载媒体等无效条目，
 * 避免解析失败或半成品污染成功缓存。
 */
public final class ParseCacheValidator {

    private ParseCacheValidator() {
    }

    public static boolean isValid(ParseCacheEntry entry) {
        if (entry == null) {
            return false;
        }
        if (entry.schemaVersion != ParseCachePolicy.SCHEMA_VERSION
                || entry.dataVersion != ParseCachePolicy.DATA_VERSION) {
            return false;
        }
        if (entry.platform == null || entry.platform == PlatformType.UNKNOWN) {
            return false;
        }
        if (isBlank(entry.workId) || isBlank(entry.cacheKey)
                || !entry.cacheKey.equals(ParseLinkIdentity.keyFor(entry.platform, entry.workId))) {
            return false;
        }
        if (!ParseCachePolicy.STATUS_SUCCESS.equals(entry.status)) {
            return false;
        }
        if (entry.fetchedAt <= 0 || entry.result == null) {
            return false;
        }
        UnifiedParseResult result = entry.result;
        if (result.platformType != entry.platform) {
            return false;
        }
        if (entry.platform == PlatformType.DOUYIN) {
            return validDouyin(entry, result);
        }
        if (entry.platform == PlatformType.XHS) {
            return validXhs(entry, result);
        }
        return false;
    }

    private static boolean validDouyin(ParseCacheEntry entry, UnifiedParseResult result) {
        Aweme aweme = result.douyinAweme;
        if (aweme == null || isBlank(aweme.awemeId)
                || !aweme.awemeId.trim().equals(entry.workId.trim())) {
            return false;
        }
        if (aweme.isAlbum()) {
            if (aweme.album == null || aweme.album.urls.isEmpty()) {
                return false;
            }
            for (String url : aweme.album.displayUrls()) {
                if (!isBlank(url)) {
                    return hasNonBlankMedia(result.images);
                }
            }
            return false;
        }
        if (aweme.qualities == null || aweme.qualities.isEmpty()) {
            return false;
        }
        for (com.douyinparse.app.core.Quality quality : aweme.qualities) {
            if (quality != null && !isBlank(quality.url)) {
                return hasNonBlankVideo(result.videos);
            }
        }
        return false;
    }

    private static boolean validXhs(ParseCacheEntry entry, UnifiedParseResult result) {
        XhsWorkData data = result.xhsData;
        if (data == null || isBlank(data.workId)
                || !data.workId.trim().equals(entry.workId.trim())) {
            return false;
        }
        if (data.mediaResources == null || data.mediaResources.isEmpty()) {
            return false;
        }
        boolean hasMedia = false;
        for (UnifiedMediaItem item : data.mediaResources) {
            if (item != null && (!isBlank(item.url) || !isBlank(item.liveVideoUrl))) {
                hasMedia = true;
                break;
            }
        }
        if (!hasMedia) {
            return false;
        }
        return hasNonBlankMedia(result.images) || hasNonBlankVideo(result.videos);
    }

    private static boolean hasNonBlankMedia(java.util.List<UnifiedMediaItem> items) {
        if (items == null) {
            return false;
        }
        for (UnifiedMediaItem item : items) {
            if (item != null && !isBlank(item.url)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasNonBlankVideo(java.util.List<UnifiedMediaItem> items) {
        if (items == null) {
            return false;
        }
        for (UnifiedMediaItem item : items) {
            if (item != null && !isBlank(item.url)
                    && ("video".equals(item.mediaType) || "live_video".equals(item.mediaType))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}