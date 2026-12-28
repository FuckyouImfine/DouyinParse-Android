package com.douyinparse.app.cache;

import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.model.KuaishouWorkData;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPolicySnapshot;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPurpose;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaUrlStatus;
import com.douyinparse.app.xhs.model.XhsWorkData;

import java.util.List;
import java.util.Set;

/**
 * 缓存完整性校验：拒绝空结果、跨平台错配、作品 ID 与主键不一致、缺少可下载媒体等无效条目，
 * 避免解析失败或半成品污染成功缓存。
 *
 * 快手条目与解析器、下载层共用 {@link KuaishouHostPolicy#checkMediaUrl} 与
 * {@link KuaishouHostPolicy#PRODUCTION_MEDIA_POLICY}：每次从 SQLite 读取缓存都会按当前生产策略
 * 重新校验 Host、HTTPS 与安全路径；策略变化后旧缓存不匹配即失效并删除。
 */
public final class ParseCacheValidator {

    private ParseCacheValidator() {
    }

    public static boolean isValid(ParseCacheEntry entry) {
        return isValid(entry, KuaishouHostPolicy.productionMediaPolicy());
    }

    /** 仅供测试/已确认精确配置注入媒体信任集合；生产入口固定使用生产不可变快照。 */
    static boolean isValid(ParseCacheEntry entry, Set<String> trustedKuaishouMediaHosts) {
        return isValid(entry, KuaishouHostPolicy.mediaPolicyForHosts(trustedKuaishouMediaHosts));
    }

    /** 使用指定不可变策略快照重新校验缓存（策略更新/回滚测试入口）。 */
    static boolean isValid(ParseCacheEntry entry, MediaPolicySnapshot mediaPolicy) {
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
        if (entry.platform == PlatformType.KUAISHOU) {
            return validKuaishou(entry, result, mediaPolicy);
        }
        return false;
    }

    private static boolean validKuaishou(ParseCacheEntry entry, UnifiedParseResult result,
                                         MediaPolicySnapshot mediaPolicy) {
        KuaishouWorkData data = result.kuaishouData;
        if (data == null || isBlank(data.workId)
                || !data.workId.trim().equals(entry.workId.trim())) {
            return false;
        }
        if (data.mediaResources == null || data.mediaResources.isEmpty()) {
            return false;
        }
        if (!isBlank(data.coverUrl)
                && !isTrustedKuaishouMediaUrl(data.coverUrl, MediaPurpose.COVER, mediaPolicy)) {
            return false;
        }
        boolean hasVideo = false;
        boolean hasImage = false;
        for (UnifiedMediaItem item : data.mediaResources) {
            if (item == null || isBlank(item.url) || isBlank(item.mediaType)) {
                return false;
            }
            MediaPurpose purpose;
            if ("video".equals(item.mediaType)) {
                purpose = MediaPurpose.VIDEO;
                hasVideo = true;
            } else if ("image".equals(item.mediaType)) {
                purpose = MediaPurpose.IMAGE;
                hasImage = true;
            } else {
                return false;
            }
            if (!isTrustedKuaishouMediaUrl(item.url, purpose, mediaPolicy)) {
                return false;
            }
            if (!isBlank(item.coverUrl)
                    && !isTrustedKuaishouMediaUrl(item.coverUrl, MediaPurpose.COVER, mediaPolicy)) {
                return false;
            }
        }
        if ("video".equals(data.mediaType)) {
            if (!hasVideo || !allTrustedVideos(result.videos, mediaPolicy)) {
                return false;
            }
        } else if ("image".equals(data.mediaType) || "gallery".equals(data.mediaType)) {
            if (!hasImage || !allTrustedImages(result.images, mediaPolicy)) {
                return false;
            }
        } else {
            return false;
        }
        return true;
    }

    private static boolean allTrustedVideos(List<UnifiedMediaItem> items,
                                            MediaPolicySnapshot mediaPolicy) {
        if (items == null || items.isEmpty()) {
            return false;
        }
        for (UnifiedMediaItem item : items) {
            if (item == null || isBlank(item.url) || !"video".equals(item.mediaType)
                    || !isTrustedKuaishouMediaUrl(item.url, MediaPurpose.VIDEO, mediaPolicy)) {
                return false;
            }
        }
        return true;
    }

    private static boolean allTrustedImages(List<UnifiedMediaItem> items,
                                            MediaPolicySnapshot mediaPolicy) {
        if (items == null || items.isEmpty()) {
            return false;
        }
        for (UnifiedMediaItem item : items) {
            if (item == null || isBlank(item.url) || !"image".equals(item.mediaType)
                    || !isTrustedKuaishouMediaUrl(item.url, MediaPurpose.IMAGE, mediaPolicy)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isTrustedKuaishouMediaUrl(String url, MediaPurpose purpose,
                                                     MediaPolicySnapshot mediaPolicy) {
        return KuaishouHostPolicy.checkMediaUrl(url, purpose, mediaPolicy).status
                == MediaUrlStatus.TRUSTED;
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

    private static boolean hasNonBlankMedia(List<UnifiedMediaItem> items) {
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

    private static boolean hasNonBlankVideo(List<UnifiedMediaItem> items) {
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