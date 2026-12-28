package com.douyinparse.app.kuaishou.parser;

/** 快手解析错误，带稳定错误码；禁止把解析失败伪装成成功。 */
public class KuaishouException extends Exception {

    public final String code;
    public final String category;
    public final int httpStatus;
    public final String retryAfter;
    public final boolean rateLimited;
    public final boolean cookieInvalid;

    public KuaishouException(String code, String message) {
        this(code, message, null);
    }

    public KuaishouException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code == null || code.trim().isEmpty() ? "KUAISHOU_HTML_PARSE_ERROR" : code;
        this.category = deriveCategory(this.code);
        this.httpStatus = 0;
        this.retryAfter = "";
        this.rateLimited = false;
        this.cookieInvalid = false;
    }

    /** 网络/HTTP 错误元数据构造：与 ParserResult 的字段语义保持一致。 */
    public KuaishouException(String code, String message, Throwable cause, int httpStatus,
                             String retryAfter, boolean rateLimited, boolean cookieInvalid,
                             String category) {
        super(message, cause);
        this.code = code == null || code.trim().isEmpty() ? "KUAISHOU_HTML_PARSE_ERROR" : code;
        this.category = category == null || category.trim().isEmpty()
                ? deriveCategory(this.code) : category;
        this.httpStatus = Math.max(0, httpStatus);
        this.retryAfter = retryAfter == null ? "" : retryAfter.trim();
        this.rateLimited = rateLimited;
        this.cookieInvalid = cookieInvalid;
    }

    private static String deriveCategory(String code) {
        if ("KUAISHOU_MEDIA_UNTRUSTED".equals(code)) {
            return "MEDIA_UNTRUSTED";
        }
        if ("KUAISHOU_ID_MISMATCH".equals(code)) {
            return "ID_MISMATCH";
        }
        if ("KUAISHOU_NO_MEDIA".equals(code)) {
            return "NO_MEDIA";
        }
        if ("KUAISHOU_MEDIA_LIMIT_EXCEEDED".equals(code)) {
            return "LIMIT";
        }
        return "PARSE";
    }
}