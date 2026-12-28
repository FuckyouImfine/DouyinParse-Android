package com.douyinparse.app.cache.model;

import com.douyinparse.app.cache.ParseCachePolicy;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 统一解析结果缓存条目。保留平台原始解析结果对象，不扁平化丢失抖音 Quality / Album / Live
 * 与小红书 WorkDetail / MediaResource / tags / detailJson。
 */
public final class ParseCacheEntry {

    public String cacheKey = "";
    public PlatformType platform = PlatformType.UNKNOWN;
    public String workId = "";
    public String originalUrl = "";
    public String normalizedUrl = "";
    public String resolvedUrl = "";
    public String resolvedHost = "";
    public int redirectCount;
    public int schemaVersion = ParseCachePolicy.SCHEMA_VERSION;
    public int dataVersion = ParseCachePolicy.DATA_VERSION;
    public long fetchedAt;
    public long expiresAt;
    public long mediaUrlExpiresAt;
    public String status = ParseCachePolicy.STATUS_SUCCESS;
    public long lastAccessAt;
    public String lastErrorCode = "";
    public String lastErrorMessage = "";
    public boolean mediaUrlsStale;
    public final Set<String> staleMediaUrls = new LinkedHashSet<>();
    public long payloadSize;
    public UnifiedParseResult result;

    public boolean hasStaleMediaUrls() {
        return mediaUrlsStale || !staleMediaUrls.isEmpty();
    }

    public boolean isFresh(long now) {
        return ParseCachePolicy.isFresh(this, now);
    }

    public boolean isStale(long now) {
        return ParseCachePolicy.isStale(this, now);
    }

    public boolean isHardExpired(long now) {
        return ParseCachePolicy.isHardExpired(this, now);
    }

    public Set<String> staleMediaUrlsSafe() {
        return Collections.unmodifiableSet(staleMediaUrls);
    }
}