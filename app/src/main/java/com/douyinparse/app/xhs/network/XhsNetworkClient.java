package com.douyinparse.app.xhs.network;

import com.douyinparse.app.core.UnifiedUserAgent;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.core.security.NetworkAddressPolicy;
import com.douyinparse.app.xhs.parser.XhsException;

import java.io.IOException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 小红书独立网络客户端：
 * - 独立 OkHttpClient、统一 UA/独立 Referer，不读取抖音 Cookie；
 * - 手动逐跳重定向，每一跳重新校验为小红书官方域名；
 * - Cookie 仅发送给 xiaohongshu.com 主域，不支持跨平台或向未知域名泄漏；
 * - 使用公网地址 SafeDns，拒绝私有 IP 与 DNS rebinding 结果。
 */
public final class XhsNetworkClient implements XhsPageFetcher {

    public static final String UA = UnifiedUserAgent.VALUE;
    public static final String REFERER = "https://www.xiaohongshu.com/";
    public static final int MAX_REDIRECTS = 5;

    private final OkHttpClient client;

    public XhsNetworkClient() {
        this.client = new OkHttpClient.Builder()
                .dns(new NetworkAddressPolicy.SafeDns())
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
    }

    @Override
    public XhsPage fetch(String normalizedUrl, String cookie) throws XhsException {
        String current = normalizedUrl;
        Set<String> visited = new HashSet<>();
        int redirects = 0;
        while (true) {
            PlatformRouteResult route = PlatformDetector.detectDirect(current);
            if (!route.isSuccess() || route.platform != PlatformType.XHS) {
                throw new XhsException("XHS_UNTRUSTED_HOST", "重定向目标不是受信任的小红书域名");
            }
            if (!visited.add(route.normalizedUrl)) {
                throw new XhsException("XHS_REDIRECT_LOOP", "小红书页面重定向循环");
            }
            Request request = buildRequest(route.normalizedUrl, cookie);
            try (Response response = client.newCall(request).execute()) {
                int code = response.code();
                if (code >= 300 && code < 400) {
                    String location = response.header("Location");
                    if (location == null || location.trim().isEmpty()) {
                        throw new XhsException("XHS_REDIRECT_INVALID", "重定向缺少 Location");
                    }
                    if (redirects >= MAX_REDIRECTS) {
                        throw new XhsException("XHS_REDIRECT_TOO_MANY", "小红书页面重定向次数过多");
                    }
                    String next;
                    try {
                        next = okhttp3.HttpUrl.parse(route.normalizedUrl).resolve(location.trim())
                                .toString();
                    } catch (RuntimeException e) {
                        throw new XhsException("XHS_REDIRECT_INVALID", "重定向目标非法");
                    }
                    current = next;
                    redirects++;
                    continue;
                }
                if (code == 401 || code == 403) {
                    String retryAfter = response.header("Retry-After");
                    String errorBody = "";
                    ResponseBody errorResponseBody = response.body();
                    if (errorResponseBody != null) {
                        try {
                            errorBody = errorResponseBody.string();
                        } catch (IOException ignored) {
                            errorBody = "";
                        }
                    }
                    if (code == 401) {
                        throw new XhsException("XHS_COOKIE_EXPIRED",
                                "登录状态已失效，请重新登录小红书", null, 401, retryAfter,
                                false, true, "COOKIE_INVALID");
                    }
                    throw classify403(errorBody, response.header("Location"), retryAfter);
                }
                if (code < 200 || code >= 300) {
                    String retryAfter = response.header("Retry-After");
                    if (code == 429) {
                        throw new XhsException("XHS_RATE_LIMITED",
                                "小红书请求过于频繁，请稍后重试", null, 429, retryAfter,
                                true, false, "RATE_LIMITED");
                    }
                    String category = code >= 500 ? "SERVER_ERROR" : "HTTP_ERROR";
                    throw new XhsException("XHS_HTTP_ERROR", "小红书页面返回 HTTP " + code,
                            null, code, retryAfter, false, false, category);
                }
                ResponseBody body = response.body();
                String html = body == null ? "" : body.string();
                return new XhsPage(html, route.normalizedUrl, code);
            } catch (IOException e) {
                throw new XhsException("XHS_NETWORK_ERROR", "小红书网络连接异常: "
                        + e.getClass().getSimpleName(), e);
            }
        }
    }

    private static Request buildRequest(String url, String cookie) {
        Request.Builder builder = new Request.Builder().url(url).get()
                .header("User-Agent", UA)
                .header("Referer", REFERER)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        String host = okhttp3.HttpUrl.parse(url).host().toLowerCase(Locale.ROOT);
        if (cookie != null && !cookie.trim().isEmpty() && isXhsCookieHost(host)) {
            builder.header("Cookie", cookie.trim());
        }
        return builder.build();
    }

    private static boolean isXhsCookieHost(String host) {
        return "xiaohongshu.com".equals(host) || host.endsWith(".xiaohongshu.com");
    }

    /**
     * HTTP 403 按实际响应分类，不再一律视为 Cookie 失效：
     * 限流信号/Retry-After -> RATE_LIMITED；明确登录失效标记 -> COOKIE_INVALID；
     * 验证/风控挑战 -> ACCESS_RESTRICTED；无明确信号 -> 普通 HTTP_FORBIDDEN。
     */
    static XhsException classify403(String body, String location, String retryAfter) {
        String bodyLower = body == null ? "" : body.toLowerCase(Locale.ROOT);
        String locationLower = location == null ? "" : location.toLowerCase(Locale.ROOT);
        String header = retryAfter == null ? "" : retryAfter.trim();
        if (!header.isEmpty() || containsAny(bodyLower, new String[]{
                "访问频繁", "操作频繁", "请求过于频繁", "请稍后再试", "rate limit",
                "too many requests", "ratelimit"})) {
            return new XhsException("XHS_RATE_LIMITED", "小红书请求过于频繁，请稍后重试",
                    null, 403, header, true, false, "RATE_LIMITED");
        }
        if (containsAny(locationLower, new String[]{"website-login", "/login"})
                || containsAny(bodyLower, new String[]{
                "website-login", "登录已过期", "登录失效", "登录状态已失效", "请先登录",
                "请登录后", "未登录", "重新登录", "扫码登录", "登录已失效"})) {
            return new XhsException("XHS_COOKIE_EXPIRED", "登录状态已失效，请重新登录小红书",
                    null, 403, header, false, true, "COOKIE_INVALID");
        }
        if (containsAny(bodyLower, new String[]{
                "captcha", "验证码", "安全验证", "滑块", "人机验证", "风控", "访问受限",
                "security check", "challenge", "verify", "robot"})) {
            return new XhsException("XHS_ACCESS_RESTRICTED", "小红书要求完成安全验证，已停止自动重试",
                    null, 403, header, false, false, "ACCESS_RESTRICTED");
        }
        return new XhsException("XHS_HTTP_ERROR", "小红书拒绝访问（HTTP 403）",
                null, 403, header, false, false, "HTTP_FORBIDDEN");
    }

    private static boolean containsAny(String text, String[] markers) {
        for (String marker : markers) {
            if (text.contains(marker)) {
                return true;
            }
        }
        return false;
    }
}