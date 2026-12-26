package com.douyinparse.app.xhs.parser;

/** 小红书解析/网络错误，带稳定错误码与结构化 HTTP 元数据，禁止把失败伪装成成功。 */
public class XhsException extends Exception {

    public final String code;
    public final int httpStatus;
    public final String retryAfter;
    public final boolean rateLimited;
    public final boolean cookieInvalid;
    public final String category;

    public XhsException(String code, String message) {
        this(code, message, null, 0, "", false, "XHS_COOKIE_EXPIRED".equals(code), null);
    }

    public XhsException(String code, String message, Throwable cause) {
        this(code, message, cause, 0, "", false, "XHS_COOKIE_EXPIRED".equals(code), null);
    }

    public XhsException(String code, String message, Throwable cause, int httpStatus,
                        String retryAfter, boolean rateLimited, boolean cookieInvalid,
                        String category) {
        super(message, cause);
        this.code = code == null ? "XHS_ERROR" : code;
        this.httpStatus = Math.max(0, httpStatus);
        this.retryAfter = retryAfter == null ? "" : retryAfter.trim();
        this.rateLimited = rateLimited;
        this.cookieInvalid = cookieInvalid;
        this.category = category == null || category.isEmpty()
                ? deriveCategory(this.code, rateLimited, cookieInvalid, httpStatus) : category;
    }

    private static String deriveCategory(String code, boolean rateLimited, boolean cookieInvalid,
                                         int httpStatus) {
        if (rateLimited || "XHS_RATE_LIMITED".equals(code)) {
            return "RATE_LIMITED";
        }
        if (cookieInvalid || "XHS_COOKIE_EXPIRED".equals(code)) {
            return "COOKIE_INVALID";
        }
        if ("XHS_ACCESS_RESTRICTED".equals(code)) {
            return "ACCESS_RESTRICTED";
        }
        if ("XHS_NETWORK_ERROR".equals(code)) {
            return "NETWORK";
        }
        if (httpStatus == 403) {
            return "HTTP_FORBIDDEN";
        }
        return "UNKNOWN";
    }
}