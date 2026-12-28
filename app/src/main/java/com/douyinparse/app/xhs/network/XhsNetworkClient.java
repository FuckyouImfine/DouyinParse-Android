package com.douyinparse.app.xhs.network;

import androidx.annotation.VisibleForTesting;

import com.douyinparse.app.core.UnifiedUserAgent;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.core.security.NetworkAddressPolicy;
import com.douyinparse.app.xhs.parser.XhsException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Call;
import okhttp3.MediaType;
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
    /** 成功页面与错误响应正文统一的硬上限（4MiB），先查 Content-Length 再按字节流截断。 */
    public static final long MAX_BODY_BYTES = 4L * 1024L * 1024L;
    private static final int READ_CHUNK_BYTES = 8192;

    private final OkHttpClient client;
    private final long maxBodyBytes;
    private final AtomicReference<Call> activeCall = new AtomicReference<>();

    public XhsNetworkClient() {
        this.client = new OkHttpClient.Builder()
                .dns(new NetworkAddressPolicy.SafeDns())
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
        this.maxBodyBytes = MAX_BODY_BYTES;
    }

    @VisibleForTesting
    XhsNetworkClient(OkHttpClient client, long maxBodyBytes) {
        this.client = client;
        this.maxBodyBytes = maxBodyBytes > 0L ? maxBodyBytes : MAX_BODY_BYTES;
    }

    @Override
    public void cancelActiveRequest() {
        Call call = activeCall.getAndSet(null);
        if (call != null) {
            call.cancel();
        }
    }

    @Override
    public XhsPage fetch(String normalizedUrl, String cookie) throws XhsException {
        String current = normalizedUrl;
        Set<String> visited = new HashSet<>();
        int redirects = 0;
        Call fetchCall = null;
        try {
            while (true) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new XhsException("XHS_CANCELLED", "小红书请求已取消",
                            null, 0, "", false, false, "CANCELLED");
                }
                PlatformRouteResult route = PlatformDetector.detectDirect(current);
                if (!route.isSuccess() || route.platform != PlatformType.XHS) {
                    throw new XhsException("XHS_UNTRUSTED_HOST", "重定向目标不是受信任的小红书域名");
                }
                if (!visited.add(route.normalizedUrl)) {
                    throw new XhsException("XHS_REDIRECT_LOOP", "小红书页面重定向循环");
                }
                Request request = buildRequest(route.normalizedUrl, cookie);
                Call call = client.newCall(request);
                fetchCall = call;
                Call previous = activeCall.getAndSet(call);
                if (previous != null && previous != call) {
                    previous.cancel();
                }
                try (Response response = call.execute()) {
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
                        if (code == 403) {
                            // 仅 403 分类需要正文；同样执行 4MiB 硬上限，防止异常错误体撑爆内存。
                            errorBody = readBodyBounded(response);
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
                    String html = readBodyBounded(response);
                    return new XhsPage(html, route.normalizedUrl, code);
                } catch (IOException e) {
                    if (call.isCanceled() || Thread.currentThread().isInterrupted()) {
                        throw new XhsException("XHS_CANCELLED", "小红书请求已取消", e);
                    }
                    throw new XhsException("XHS_NETWORK_ERROR", "小红书网络连接异常: "
                            + e.getClass().getSimpleName(), e);
                }
            }
        } finally {
            if (fetchCall != null) {
                activeCall.compareAndSet(fetchCall, null);
            }
        }
    }

    /** 有界读取响应体：先拒绝超限 Content-Length，再按字节计数防御 chunked/虚假长度。 */
    private String readBodyBounded(Response response) throws IOException, XhsException {
        ResponseBody body = response.body();
        if (body == null) {
            return "";
        }
        long declared = body.contentLength();
        if (declared > maxBodyBytes) {
            throw responseTooLarge();
        }
        String header = response.header("Content-Length");
        if (header != null) {
            try {
                long parsed = Long.parseLong(header.trim());
                if (parsed > maxBodyBytes) {
                    throw responseTooLarge();
                }
            } catch (NumberFormatException ignored) {
                // 头部非法时依赖流式字节计数兜底。
            }
        }
        Charset charset = StandardCharsets.UTF_8;
        MediaType contentType = body.contentType();
        if (contentType != null) {
            Charset parsed = contentType.charset(StandardCharsets.UTF_8);
            if (parsed != null) {
                charset = parsed;
            }
        }
        int initial = (int) Math.min(declared > 0L ? declared : READ_CHUNK_BYTES, 64L * 1024L);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(initial, 0));
        try (InputStream input = body.byteStream()) {
            byte[] buffer = new byte[READ_CHUNK_BYTES];
            long total = 0L;
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (read == 0) {
                    continue;
                }
                total += read;
                if (total > maxBodyBytes) {
                    throw responseTooLarge();
                }
                out.write(buffer, 0, read);
            }
        }
        return out.toString(charset.name());
    }

    private XhsException responseTooLarge() {
        return new XhsException("XHS_RESPONSE_TOO_LARGE",
                "小红书页面响应超过 " + (maxBodyBytes / (1024L * 1024L) > 0
                        ? (maxBodyBytes / (1024L * 1024L)) + "MB" : maxBodyBytes + "B")
                        + " 上限，已停止读取",
                null, 0, "", false, false, "RESPONSE_TOO_LARGE");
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