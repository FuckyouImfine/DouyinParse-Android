package com.douyinparse.app.core.platform;

import java.util.Locale;

/** 平台识别/路由中间结果，所有错误都带明确错误码与可展示信息。 */
public final class PlatformRouteResult {

    public enum Error {
        OK,
        EMPTY,
        INVALID_URL,
        UNSUPPORTED_SCHEME,
        USERINFO_NOT_ALLOWED,
        INVALID_PORT,
        UNSUPPORTED_HOST,
        MULTIPLE_URLS,
        CROSS_PLATFORM_REDIRECT,
        REDIRECT_LOOP,
        TOO_MANY_REDIRECTS,
        REDIRECT_HTTP_ERROR,
        REDIRECT_INVALID_LOCATION
    }

    public final PlatformType platform;
    public final String originalUrl;
    public final String normalizedUrl;
    public final String host;
    public final Error error;
    public final String message;
    public final int redirectCount;

    private PlatformRouteResult(PlatformType platform, String originalUrl, String normalizedUrl,
                                String host, Error error, String message, int redirectCount) {
        this.platform = platform == null ? PlatformType.UNKNOWN : platform;
        this.originalUrl = originalUrl == null ? "" : originalUrl;
        this.normalizedUrl = normalizedUrl == null ? "" : normalizedUrl;
        this.host = host == null ? "" : host;
        this.error = error == null ? Error.INVALID_URL : error;
        this.message = message == null ? "" : message;
        this.redirectCount = redirectCount;
    }

    public static PlatformRouteResult ok(PlatformType platform, String originalUrl,
                                         String normalizedUrl, String host) {
        return new PlatformRouteResult(platform, originalUrl, normalizedUrl, host, Error.OK, "", 0);
    }

    public static PlatformRouteResult failure(PlatformType platform, String originalUrl,
                                              String normalizedUrl, String host, Error error,
                                              String message) {
        return new PlatformRouteResult(platform, originalUrl, normalizedUrl, host, error,
                message, 0);
    }

    public PlatformRouteResult withRedirectCount(int count) {
        return new PlatformRouteResult(platform, originalUrl, normalizedUrl, host, error, message,
                Math.max(0, count));
    }

    public PlatformRouteResult redirectedTo(String nextNormalizedUrl, String nextHost,
                                           PlatformType nextPlatform, int count) {
        return new PlatformRouteResult(nextPlatform, originalUrl, nextNormalizedUrl, nextHost,
                Error.OK, "", count);
    }

    public boolean isSuccess() {
        return error == Error.OK && platform != PlatformType.UNKNOWN;
    }

    public boolean isCrossPlatformRedirect() {
        return error == Error.CROSS_PLATFORM_REDIRECT;
    }

    public String errorCode() {
        return error == Error.OK ? "" : error.name();
    }

    @Override
    public String toString() {
        return "PlatformRouteResult{platform=" + platform
                + ", host='" + host + '\''
                + ", error=" + error
                + ", redirectCount=" + redirectCount
                + ", normalizedUrl='" + normalizedUrl + '\'' + '}';
    }

    public static String describe(Error error) {
        if (error == null) {
            return "";
        }
        switch (error) {
            case OK:
                return "ok";
            case EMPTY:
                return "请输入分享链接";
            case MULTIPLE_URLS:
                return "一次只能输入一个链接";
            case UNSUPPORTED_HOST:
                return "不支持的平台域名";
            case UNSUPPORTED_SCHEME:
                return "仅支持 http/https 链接";
            case USERINFO_NOT_ALLOWED:
                return "链接不支持 userinfo";
            case INVALID_PORT:
                return "链接端口不受支持";
            case CROSS_PLATFORM_REDIRECT:
                return "短链接跳转到了其他平台";
            case REDIRECT_LOOP:
                return "短链接重定向循环";
            case TOO_MANY_REDIRECTS:
                return "短链接重定向次数过多";
            case REDIRECT_HTTP_ERROR:
                return "短链接重定向失败";
            case REDIRECT_INVALID_LOCATION:
                return "短链接重定向目标无效";
            case INVALID_URL:
            default:
                return "链接格式不正确";
        }
    }
}