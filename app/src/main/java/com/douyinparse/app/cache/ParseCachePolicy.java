package com.douyinparse.app.cache;

import com.douyinparse.app.cache.model.ParseCacheEntry;

/**
 * 解析结果缓存的集中参数与状态判定。所有时间窗口、容量和软阈值只在此处维护，
 * 后续调整无需改动业务调用方。
 */
public final class ParseCachePolicy {

    /** 元数据 TTL：超过后仅标记为过期，不删除、不自动重新解析。 */
    public static final long CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L;
    /** 硬保留期限：到期后由独立清理机制删除缓存（不影响历史摘要）。 */
    public static final long HARD_RETENTION_MS = 30L * 24L * 60L * 60L * 1000L;
    /** L1 内存缓存条数上限。 */
    public static final int L1_MAX_ENTRIES = 16;
    /** L2 缓存条数上限。 */
    public static final int L2_MAX_ENTRIES = 100;
    /** L2 SQLite 总容量上限（20 MB）。 */
    public static final long L2_MAX_TOTAL_BYTES = 20L * 1024L * 1024L;
    /** 单条缓存 payload 上限（5 MB）。 */
    public static final long L2_MAX_SINGLE_BYTES = 5L * 1024L * 1024L;
    /** 无显式过期参数时，媒体 URL 超过该时长仅提示“可能已过期”。 */
    public static final long MEDIA_URL_SOFT_WARN_MS = 24L * 60L * 60L * 1000L;
    /** payload 分块存储的单块字符数。 */
    public static final int PAYLOAD_CHUNK_CHARS = 32 * 1024;
    /** SQLite 表结构版本。 */
    public static final int SCHEMA_VERSION = 1;
    /** 缓存数据版本，与解析数据结构不兼容时递增，旧缓存判为不可用。 */
    public static final int DATA_VERSION = 1;
    /** 缓存中保存的解析状态：仅成功结果可写入。 */
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_EXPIRED = "EXPIRED";

    private ParseCachePolicy() {
    }

    public static boolean isFresh(long fetchedAt, long now) {
        return fetchedAt > 0 && now - fetchedAt < CACHE_TTL_MS;
    }

    public static boolean isStale(long fetchedAt, long now) {
        return fetchedAt > 0 && now - fetchedAt >= CACHE_TTL_MS;
    }

    public static boolean isHardExpired(long fetchedAt, long now) {
        return fetchedAt > 0 && now - fetchedAt >= HARD_RETENTION_MS;
    }

    public static String statusFor(long fetchedAt, long now) {
        return isFresh(fetchedAt, now) ? STATUS_SUCCESS : STATUS_EXPIRED;
    }

    public static boolean isFresh(ParseCacheEntry entry, long now) {
        return entry != null && isFresh(entry.fetchedAt, now);
    }

    public static boolean isStale(ParseCacheEntry entry, long now) {
        return entry != null && isStale(entry.fetchedAt, now);
    }

    public static boolean isHardExpired(ParseCacheEntry entry, long now) {
        return entry != null && isHardExpired(entry.fetchedAt, now);
    }

    /** 媒体 URL 是否已有明确过期时间且已过期。 */
    public static boolean isMediaExplicitlyExpired(ParseCacheEntry entry, long now) {
        return entry != null && entry.mediaUrlExpiresAt > 0 && now >= entry.mediaUrlExpiresAt;
    }

    /** 无显式过期参数时是否已超过 24 小时软提示阈值。 */
    public static boolean needsMediaSoftWarning(ParseCacheEntry entry, long now) {
        return entry != null && entry.mediaUrlExpiresAt <= 0
                && entry.fetchedAt > 0 && now - entry.fetchedAt >= MEDIA_URL_SOFT_WARN_MS;
    }

    /** 下载失败（401/403/410）已标记部分资源可能失效。 */
    public static boolean hasStaleMediaUrl(ParseCacheEntry entry) {
        return entry != null && entry.hasStaleMediaUrls();
    }
}