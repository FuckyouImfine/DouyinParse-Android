package com.douyinparse.app.xhs.network;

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
 * - 独立 OkHttpClient、独立 UA/Referer，不读取抖音 Cookie；
 * - 手动逐跳重定向，每一跳重新校验为小红书官方域名；
 * - Cookie 仅发送给 xiaohongshu.com 主域，不支持跨平台或向未知域名泄漏；
 * - 使用公网地址 SafeDns，拒绝私有 IP 与 DNS rebinding 结果。
 */
public final class XhsNetworkClient implements XhsPageFetcher {

    public static final String UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36";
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
                    throw new XhsException("XHS_COOKIE_EXPIRED", "登录状态已失效，请重新登录小红书");
                }
                if (code < 200 || code >= 300) {
                    throw new XhsException("XHS_HTTP_ERROR", "小红书页面返回 HTTP " + code);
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
}