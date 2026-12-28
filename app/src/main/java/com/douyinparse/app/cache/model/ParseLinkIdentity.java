package com.douyinparse.app.cache;

import com.douyinparse.app.core.platform.PlatformType;

/** 链接规范化后的缓存身份：平台隔离，只有权威作品 ID 存在时才生成缓存主键。 */
public final class ParseLinkIdentity {

    public final PlatformType platform;
    public final String workId;
    public final String cacheKey;
    public final String normalizedUrl;
    public final String resolvedUrl;
    public final boolean shortLink;

    private ParseLinkIdentity(PlatformType platform, String workId, String cacheKey,
                              String normalizedUrl, String resolvedUrl, boolean shortLink) {
        this.platform = platform == null ? PlatformType.UNKNOWN : platform;
        this.workId = workId == null ? "" : workId.trim();
        this.cacheKey = cacheKey == null ? "" : cacheKey;
        this.normalizedUrl = normalizedUrl == null ? "" : normalizedUrl;
        this.resolvedUrl = resolvedUrl == null ? "" : resolvedUrl;
        this.shortLink = shortLink;
    }

    public static ParseLinkIdentity of(PlatformType platform, String workId,
                                       String normalizedUrl, String resolvedUrl,
                                       boolean shortLink) {
        String id = workId == null ? "" : workId.trim();
        String key = id.isEmpty() || platform == null || platform == PlatformType.UNKNOWN
                ? "" : keyFor(platform, id);
        return new ParseLinkIdentity(platform, id, key, normalizedUrl, resolvedUrl, shortLink);
    }

    public static String keyFor(PlatformType platform, String workId) {
        if (platform == null || platform == PlatformType.UNKNOWN
                || workId == null || workId.trim().isEmpty()) {
            return "";
        }
        return platform.id + ":" + workId.trim();
    }

    public boolean hasWorkId() {
        return !workId.isEmpty() && !cacheKey.isEmpty();
    }
}