package com.douyinparse.app.core.platform;

import androidx.annotation.Nullable;

import com.douyinparse.app.core.UnifiedUserAgent;
import com.douyinparse.app.core.network.RequestDeadline;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 短链接安全重定向解析器：
 * - 只处理短链（v.douyin.com / xhslink / 快手短链），route-aware 判断；
 * - 手动逐跳处理 3xx，每一跳重新走 UrlValidationPolicy + PlatformDetector；
 * - 禁止跨平台跳转（快手短链跳抖音必须失败，不沿用原平台身份）；
 * - 检测重定向循环并限制最大跳数；
 * - 重定向请求不携带 Cookie / Authorization / Referer，避免跨平台泄漏；
 * - 快手 2xx 未产生重定向视为 REDIRECT_NOT_RESOLVED（不执行页面 JS 猜测）；
 * - 传入共享 RequestDeadline 时，每跳 Call 注册到请求级 ActiveCallRegistry，
 *   到期取消全部活动 Call 并拒绝新请求/重试。
 */
public final class PlatformRedirectResolver {

    public static final int MAX_REDIRECTS = 5;

    private PlatformRedirectResolver() {
    }

    public interface HopFetcher {
        @Nullable
        default Hop fetch(String url, RequestDeadline deadline) throws IOException {
            return fetch(url);
        }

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
        private final Function<RequestDeadline, okhttp3.Dns> deadlineDnsBinder;

        public OkHttpHopFetcher() {
            this(new com.douyinparse.app.core.security.NetworkAddressPolicy.SafeDns());
        }

        public OkHttpHopFetcher(okhttp3.Dns dns) {
            this(dns, null, true);
        }

        /**
         * @param dns 无 deadline 或未配置 binder 时使用的 DNS；
         * @param deadlineDnsBinder 非空时每跳按共享 deadline 绑定有界 DNS；
         * @param retryOnConnectionFailure 快手路径传 false，禁用 OkHttp 隐式连接重试。
         */
        public OkHttpHopFetcher(okhttp3.Dns dns,
                                @Nullable Function<RequestDeadline, okhttp3.Dns> deadlineDnsBinder,
                                boolean retryOnConnectionFailure) {
            this.deadlineDnsBinder = deadlineDnsBinder;
            this.client = new OkHttpClient.Builder()
                    .dns(dns)
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .retryOnConnectionFailure(retryOnConnectionFailure)
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .readTimeout(8, TimeUnit.SECONDS)
                    .build();
        }

        @Nullable
        @Override
        public Hop fetch(String url) throws IOException {
            return fetch(url, null);
        }

        @Nullable
        @Override
        public Hop fetch(String url, RequestDeadline deadline) throws IOException {
            Request request = buildRequest(url);
            OkHttpClient callClient = client;
            if (deadline != null) {
                deadline.armExpiryWatchdog();
                if (!deadline.ensureActive()) {
                    throw new IOException("DEADLINE_EXPIRED");
                }
                long remainingMs = deadline.remainingMillis();
                if (remainingMs <= 0L) {
                    throw new IOException("DEADLINE_EXPIRED");
                }
                // 快手共享 deadline 下不保留独立 8 秒短超时，避免早于 15 秒预算意外终止。
                OkHttpClient.Builder builder = client.newBuilder()
                        .connectTimeout(remainingMs, TimeUnit.MILLISECONDS)
                        .readTimeout(remainingMs, TimeUnit.MILLISECONDS)
                        .writeTimeout(remainingMs, TimeUnit.MILLISECONDS)
                        .callTimeout(remainingMs, TimeUnit.MILLISECONDS);
                if (deadlineDnsBinder != null) {
                    okhttp3.Dns bound = deadlineDnsBinder.apply(deadline);
                    if (bound != null) {
                        builder.dns(bound);
                    }
                }
                callClient = builder.build();
            }
            Call call = callClient.newCall(request);
            RequestDeadline.CallRegistration registration = null;
            if (deadline != null) {
                registration = deadline.registerActiveCall(call);
                if (!registration.isRegistered()) {
                    throw new IOException("DEADLINE_EXPIRED");
                }
                if (!deadline.ensureActive()) {
                    throw new IOException("DEADLINE_EXPIRED");
                }
            }
            try (Response response = call.execute()) {
                if (deadline != null && !deadline.ensureActive()) {
                    throw new IOException("DEADLINE_EXPIRED");
                }
                return new Hop(response.code(), response.header("Location"));
            } finally {
                if (deadline != null && registration != null) {
                    deadline.unregisterActiveCall(registration);
                }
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
        return resolveIfNeeded(initial, fetcher, null);
    }

    public static PlatformRouteResult resolveIfNeeded(PlatformRouteResult initial,
                                                     HopFetcher fetcher,
                                                     RequestDeadline deadline) {
        if (initial == null || !initial.isSuccess()) {
            return initial;
        }
        if (!PlatformDetector.requiresRedirectVerification(initial)) {
            return initial;
        }
        if (deadline != null) {
            deadline.armExpiryWatchdog();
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
        while (PlatformDetector.requiresRedirectVerification(current)) {
            if (deadline != null && !deadline.ensureActive()) {
                return timeoutFailure(initialPlatform, initial.originalUrl, current);
            }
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
                hop = fetcher.fetch(current.normalizedUrl, deadline);
            } catch (IOException | RuntimeException e) {
                if (deadline != null && (deadline.isExpired() || isDeadlineOrDnsTimeout(e))) {
                    return timeoutFailure(initialPlatform, initial.originalUrl, current);
                }
                return PlatformRouteResult.failure(initialPlatform, initial.originalUrl,
                        current.normalizedUrl, current.host,
                        PlatformRouteResult.Error.REDIRECT_HTTP_ERROR,
                        PlatformRouteResult.describe(PlatformRouteResult.Error.REDIRECT_HTTP_ERROR));
            }
            if (deadline != null && !deadline.ensureActive()) {
                return timeoutFailure(initialPlatform, initial.originalUrl, current);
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
                    if (current.platform == PlatformType.KUAISHOU) {
                        return PlatformRouteResult.failure(initialPlatform, initial.originalUrl,
                                current.normalizedUrl, current.host,
                                PlatformRouteResult.Error.REDIRECT_NOT_RESOLVED,
                                PlatformRouteResult.describe(
                                        PlatformRouteResult.Error.REDIRECT_NOT_RESOLVED));
                    }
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
            // 保留初始短链 originalUrl，不能用跳转目标覆盖，否则缓存别名与刷新会丢失用户输入的短链。
            current = next.withOriginalUrl(initial.originalUrl);
        }
        return current.withRedirectCount(count);
    }

    private static PlatformRouteResult timeoutFailure(PlatformType initialPlatform,
                                                      String originalUrl,
                                                      PlatformRouteResult current) {
        return PlatformRouteResult.failure(initialPlatform, originalUrl,
                current.normalizedUrl, current.host,
                PlatformRouteResult.Error.REDIRECT_TIMEOUT,
                PlatformRouteResult.describe(PlatformRouteResult.Error.REDIRECT_TIMEOUT));
    }

    /**
     * 识别快手共享 Deadline 下的有界 DNS 超时/终止异常；不把普通网络错误或 HTTP 状态误判为超时。
     * 仅当调用方传入 deadline 时由 resolveIfNeeded 使用。
     */
    private static boolean isDeadlineOrDnsTimeout(Throwable error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < 8; depth++) {
            if (current instanceof java.net.SocketTimeoutException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null) {
                String upper = message.toUpperCase(Locale.ROOT);
                if (upper.contains("DEADLINE_EXPIRED")
                        || upper.contains("DNS_TIMEOUT")
                        || upper.contains("DNS_DEADLINE_EXPIRED")
                        || upper.contains("DNS_CANCELLED")
                        || upper.contains("TIMED OUT")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }
}