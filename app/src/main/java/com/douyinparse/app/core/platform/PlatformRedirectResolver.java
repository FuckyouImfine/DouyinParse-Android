package com.douyinparse.app.core.platform;

import androidx.annotation.Nullable;

import com.douyinparse.app.core.UnifiedUserAgent;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 短链接安全重定向解析器：
 * - 只处理短链 host（v.douyin.com / xhslink.com / xhslink.cn）；
 * - 手动逐跳处理 3xx，每一跳重新走 UrlValidationPolicy + PlatformDetector；
 * - 禁止跨平台跳转（抖音短链跳小红书必须失败，不沿用原平台身份）；
 * - 检测重定向循环并限制最大跳数；
 * - 重定向请求不携带 Cookie / Authorization / Referer，避免跨平台泄漏。
 */
public final class PlatformRedirectResolver {

    public static final int MAX_REDIRECTS = 5;

    private PlatformRedirectResolver() {
    }

    public interface HopFetcher {
        @Nullable
        Hop fetch(String url) throws IOException;
    }

    public static final class Hop {
        public final int code;
        public final String location;

        public Hop(int code, String location) {
            this.code = code;
            this.location = location == null ? "" : location.trim();
        }
    }

    /** 手动逐跳的 OkHttp 实现，不自动跟随重定向，也不发送任何认证头。 */
    public static final class OkHttpHopFetcher implements HopFetcher {
        private final OkHttpClient client;

        public OkHttpHopFetcher() {
            this(new com.douyinparse.app.core.security.NetworkAddressPolicy.SafeDns());
        }

        public OkHttpHopFetcher(okhttp3.Dns dns) {
            this.client = new OkHttpClient.Builder()
                    .dns(dns)
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .readTimeout(8, TimeUnit.SECONDS)
                    .build();
        }

        @Nullable
        @Override
        public Hop fetch(String url) throws IOException {
            Request request = buildRequest(url);
            try (Response response = client.newCall(request).execute()) {
                return new Hop(response.code(), response.header("Location"));
            }
        }

        static Request buildRequest(String url) {
            return new Request.Builder()
                    .url(url)
                    .header("User-Agent", UnifiedUserAgent.VALUE)
                    .get()
                    .build();
        }
    }

    public static PlatformRouteResult resolveIfNeeded(PlatformRouteResult initial,
                                                     HopFetcher fetcher) {
        if (initial == null || !initial.isSuccess()) {
            return initial;
        }
        if (!PlatformDetector.requiresRedirectVerification(initial.host)) {
            return initial;
        }
        if (fetcher == null) {
            return PlatformRouteResult.failure(initial.platform, initial.originalUrl,
                    initial.normalizedUrl, initial.host,
                    PlatformRouteResult.Error.REDIRECT_HTTP_ERROR, "缺少短链接重定向校验器");
        }
        PlatformRouteResult current = initial;
        PlatformType initialPlatform = initial.platform;
        Set<String> visited = new HashSet<>();
        int count = 0;
        while (PlatformDetector.requiresRedirectVerification(current.host)) {
            if (count >= MAX_REDIRECTS) {
                return PlatformRouteResult.failure(initialPlatform, initial.originalUrl,
                        current.normalizedUrl, current.host,
                        PlatformRouteResult.Error.TOO_MANY_REDIRECTS,
                        PlatformRouteResult.describe(PlatformRouteResult.Error.TOO_MANY_REDIRECTS));
            }
            if (!visited.add(current.normalizedUrl)) {
                return PlatformRouteResult.failure(initialPlatform, initial.originalUrl,
                        current.normalizedUrl, current.host,
                        PlatformRouteResult.Error.REDIRECT_LOOP,
                        PlatformRouteResult.describe(PlatformRouteResult.Error.REDIRECT_LOOP));
            }
            Hop hop;
            try {
                hop = fetcher.fetch(current.normalizedUrl);
            } catch (IOException | RuntimeException e) {
                return PlatformRouteResult.failure(initialPlatform, initial.originalUrl,
                        current.normalizedUrl, current.host,
                        PlatformRouteResult.Error.REDIRECT_HTTP_ERROR,
                        PlatformRouteResult.describe(PlatformRouteResult.Error.REDIRECT_HTTP_ERROR));
            }
            if (hop == null) {
                return PlatformRouteResult.failure(initialPlatform, initial.originalUrl,
                        current.normalizedUrl, current.host,
                        PlatformRouteResult.Error.REDIRECT_HTTP_ERROR,
                        PlatformRouteResult.describe(PlatformRouteResult.Error.REDIRECT_HTTP_ERROR));
            }
            boolean redirect = hop.code >= 300 && hop.code < 400;
            if (!redirect) {
                if (hop.code >= 200 && hop.code < 300) {
                    return current.withRedirectCount(count);
                }
                return PlatformRouteResult.failure(initialPlatform, initial.originalUrl,
                        current.normalizedUrl, current.host,
                        PlatformRouteResult.Error.REDIRECT_HTTP_ERROR,
                        "短链接返回 HTTP " + hop.code);
            }
            if (hop.location.isEmpty()) {
                return PlatformRouteResult.failure(initialPlatform, initial.originalUrl,
                        current.normalizedUrl, current.host,
                        PlatformRouteResult.Error.REDIRECT_INVALID_LOCATION,
                        PlatformRouteResult.describe(
                                PlatformRouteResult.Error.REDIRECT_INVALID_LOCATION));
            }
            String nextUrl;
            try {
                URI base = new URI(current.normalizedUrl);
                nextUrl = base.resolve(hop.location).toString();
            } catch (URISyntaxException | IllegalArgumentException e) {
                return PlatformRouteResult.failure(initialPlatform, initial.originalUrl,
                        current.normalizedUrl, current.host,
                        PlatformRouteResult.Error.REDIRECT_INVALID_LOCATION,
                        PlatformRouteResult.describe(
                                PlatformRouteResult.Error.REDIRECT_INVALID_LOCATION));
            }
            PlatformRouteResult next = PlatformDetector.detectDirect(nextUrl);
            if (!next.isSuccess()) {
                return PlatformRouteResult.failure(initialPlatform, initial.originalUrl,
                        nextUrl, next.host, next.error, next.message);
            }
            if (next.platform != initialPlatform) {
                return PlatformRouteResult.failure(initialPlatform, initial.originalUrl,
                        nextUrl, next.host,
                        PlatformRouteResult.Error.CROSS_PLATFORM_REDIRECT,
                        PlatformRouteResult.describe(
                                PlatformRouteResult.Error.CROSS_PLATFORM_REDIRECT));
            }
            count++;
            current = next;
        }
        return current.withRedirectCount(count);
    }
}