package com.douyinparse.app.cache;

import com.douyinparse.app.cache.model.ParseCacheEntry;

/** 解析仓库向界面回传的统一结果：区分缓存命中、解析中、解析成功、失败与本地未命中。 */
public final class ParseOutcome {

    public enum Type {
        CACHE_HIT,
        LOADING,
        SUCCESS,
        ERROR,
        LOCAL_MISS
    }

    public final Type type;
    public final ParseCacheEntry entry;
    public final boolean stale;
    public final boolean mediaWarning;
    public final boolean refreshing;
    public final boolean refreshed;
    public final String errorCode;
    public final String errorMessage;
    public final String errorCategory;
    public final String requestKey;
    public final int httpStatus;
    public final long retryAfterMillis;
    public final boolean rateLimited;
    public final boolean accessRestricted;
    public final boolean cookieInvalid;

    private ParseOutcome(Type type, ParseCacheEntry entry, boolean stale, boolean mediaWarning,
                         boolean refreshing, boolean refreshed, String errorCode,
                         String errorMessage, String errorCategory, String requestKey,
                         int httpStatus, long retryAfterMillis, boolean rateLimited,
                         boolean accessRestricted, boolean cookieInvalid) {
        this.type = type;
        this.entry = entry;
        this.stale = stale;
        this.mediaWarning = mediaWarning;
        this.refreshing = refreshing;
        this.refreshed = refreshed;
        this.errorCode = errorCode == null ? "" : errorCode;
        this.errorMessage = errorMessage == null ? "" : errorMessage;
        this.errorCategory = errorCategory == null ? "" : errorCategory;
        this.requestKey = requestKey == null ? "" : requestKey;
        this.httpStatus = httpStatus;
        this.retryAfterMillis = retryAfterMillis;
        this.rateLimited = rateLimited;
        this.accessRestricted = accessRestricted;
        this.cookieInvalid = cookieInvalid;
    }

    public static ParseOutcome cacheHit(ParseCacheEntry entry, long now) {
        return new ParseOutcome(Type.CACHE_HIT, entry, entry != null && entry.isStale(now),
                mediaWarning(entry, now), false, false, "", "", "", entry == null ? "" : entry.cacheKey,
                0, 0L, false, false, false);
    }

    public static ParseOutcome loading(boolean refreshing, String requestKey) {
        return new ParseOutcome(Type.LOADING, null, false, false, refreshing, false,
                "", "", "", requestKey, 0, 0L, false, false, false);
    }

    public static ParseOutcome success(ParseCacheEntry entry, boolean refreshed, long now) {
        return new ParseOutcome(Type.SUCCESS, entry, false, mediaWarning(entry, now), false,
                refreshed, "", "", "", entry == null ? "" : entry.cacheKey, 0, 0L, false, false, false);
    }

    public static ParseOutcome localMiss(String message) {
        return new ParseOutcome(Type.LOCAL_MISS, null, false, false, false, false,
                "LOCAL_CACHE_MISS", message, "", "", 0, 0L, false, false, false);
    }

    public static ParseOutcome error(String code, String message, String category,
                                     String requestKey, int httpStatus, long retryAfterMillis,
                                     boolean rateLimited, boolean accessRestricted,
                                     boolean cookieInvalid, ParseCacheEntry fallback, long now) {
        return new ParseOutcome(Type.ERROR, fallback, fallback != null && fallback.isStale(now),
                mediaWarning(fallback, now), false, false, code, message, category, requestKey,
                httpStatus, retryAfterMillis, rateLimited, accessRestricted, cookieInvalid);
    }

    public static ParseOutcome fromParserFailure(com.douyinparse.app.core.parser.ParserResult result,
                                                 ParseCacheEntry fallback, String requestKey,
                                                 long now) {
        String category = result == null ? "" : result.errorCategory;
        boolean accessRestricted = "ACCESS_RESTRICTED".equals(category);
        boolean rateLimited = result != null && (result.rateLimited
                || "RATE_LIMITED".equals(category));
        boolean cookieInvalid = result != null && (result.cookieInvalid
                || "COOKIE_INVALID".equals(category));
        int status = result == null ? 0 : result.httpStatus;
        long retry = result == null ? 0L : result.retryAfterMillis;
        String code = result == null ? "PARSE_FAILED" : result.errorCode;
        String message = result == null ? "解析失败" : result.errorMessage;
        return error(code, message, category, requestKey, status, retry, rateLimited,
                accessRestricted, cookieInvalid, fallback, now);
    }

    public static boolean mediaWarning(ParseCacheEntry entry, long now) {
        if (entry == null) {
            return false;
        }
        return ParseCachePolicy.isMediaExplicitlyExpired(entry, now)
                || ParseCachePolicy.needsMediaSoftWarning(entry, now)
                || ParseCachePolicy.hasStaleMediaUrl(entry);
    }

    public boolean hasFallback() {
        return type == Type.ERROR && entry != null;
    }
}