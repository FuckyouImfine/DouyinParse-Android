package com.douyinparse.app.core.parser;

import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** 统一解析调用结果：成功时携带统一模型，失败时携带明确错误码、消息与结构化 HTTP 元数据。 */
public final class ParserResult {

    public final PlatformType platformType;
    public final boolean success;
    public final UnifiedParseResult data;
    public final String errorCode;
    public final String errorMessage;
    /** HTTP 状态码；0 表示未收到 HTTP 响应或该错误与 HTTP 无关。 */
    public final int httpStatus;
    /** 平台返回的原始 Retry-After 头，未返回时为空字符串。 */
    public final String retryAfter;
    /** Retry-After 换算后的等待毫秒数；无或无法解析时为 0。 */
    public final long retryAfterMillis;
    public final boolean rateLimited;
    public final boolean cookieInvalid;
    /** 分类：RATE_LIMITED / ACCESS_RESTRICTED / COOKIE_INVALID / HTTP_FORBIDDEN / NETWORK / UNKNOWN 等。 */
    public final String errorCategory;

    private ParserResult(PlatformType platformType, boolean success, UnifiedParseResult data,
                         String errorCode, String errorMessage, int httpStatus,
                         String retryAfter, boolean rateLimited, boolean cookieInvalid,
                         String errorCategory) {
        this.platformType = platformType == null ? PlatformType.UNKNOWN : platformType;
        this.success = success;
        this.data = data;
        this.errorCode = errorCode == null ? "" : errorCode;
        this.errorMessage = errorMessage == null ? "" : errorMessage;
        this.httpStatus = Math.max(0, httpStatus);
        this.retryAfter = retryAfter == null ? "" : retryAfter.trim();
        this.retryAfterMillis = this.retryAfter.isEmpty()
                ? 0L : parseRetryAfterMillis(this.retryAfter, System.currentTimeMillis());
        this.rateLimited = rateLimited;
        this.cookieInvalid = cookieInvalid;
        this.errorCategory = errorCategory == null ? "" : errorCategory;
    }

    public static ParserResult success(PlatformType platformType, UnifiedParseResult data) {
        return new ParserResult(platformType, true, data, "", "", 0, "", false, false, "");
    }

    public static ParserResult failure(PlatformType platformType, String errorCode,
                                       String errorMessage) {
        return failureWithMeta(platformType, errorCode, errorMessage, 0, "", false, false, "");
    }

    public static ParserResult failureWithHttp(PlatformType platformType, String errorCode,
                                               String errorMessage, int httpStatus,
                                               String retryAfter, boolean rateLimited,
                                               boolean cookieInvalid, String errorCategory) {
        return failureWithMeta(platformType, errorCode, errorMessage, httpStatus, retryAfter,
                rateLimited, cookieInvalid, errorCategory);
    }

    public static ParserResult failureWithMeta(PlatformType platformType, String errorCode,
                                               String errorMessage, int httpStatus,
                                               String retryAfter, boolean rateLimited,
                                               boolean cookieInvalid, String errorCategory) {
        return new ParserResult(platformType, false, null, errorCode, errorMessage, httpStatus,
                retryAfter, rateLimited, cookieInvalid, errorCategory);
    }

    /** 将 Retry-After（秒数或 HTTP-date）换算为毫秒；非法或已过期返回 0。 */
    public static long parseRetryAfterMillis(String header, long nowMillis) {
        if (header == null) {
            return 0L;
        }
        String value = header.trim();
        if (value.isEmpty()) {
            return 0L;
        }
        if (value.matches("^\\d+$")) {
            try {
                long seconds = Long.parseLong(value);
                if (seconds > 86400L) {
                    return 86400L * 1000L;
                }
                return seconds * 1000L;
            } catch (NumberFormatException e) {
                return 0L;
            }
        }
        SimpleDateFormat format = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("GMT"));
        try {
            Date date = format.parse(value);
            if (date == null) {
                return 0L;
            }
            return Math.max(0L, date.getTime() - nowMillis);
        } catch (ParseException e) {
            return 0L;
        }
    }
}