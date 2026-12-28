package com.douyinparse.app.kuaishou.network;

import com.douyinparse.app.core.UnifiedUserAgent;
import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.link.KuaishouLink;
import com.douyinparse.app.kuaishou.link.KuaishouLinkResolver;
import com.douyinparse.app.kuaishou.parser.KuaishouException;
import com.douyinparse.app.kuaishou.security.KuaishouCookiePolicy;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;

/**
 * 快手详情页网络客户端（1B）。
 *
 * - 复用现有 OkHttp 4.12，不新增依赖；
 * - 禁止自动重定向（followRedirects/followSslRedirects=false），每跳手动校验精确页面 Host 与详情路径；
 * - 每跳重建请求头，Cookie 仅精确发送到 www.kuaishou.com / kuaishou.com；
 * - 每次 Call 执行前注册到共享 RequestDeadline，finally 先关闭响应体再注销；
 * - 每跳使用共享 KuaishouBoundedDns + 剩余 deadline 作为连接/读写/call 超时；
 * - 响应体按实际读取字节流式累计，超过 4 MiB 立即停止并关闭，不把部分 HTML 交给解析器；
 * - 全进程串行执行页面请求，开始间隔至少 1.2 秒，等待消耗同一 deadline；
 * - 不创建新的 RequestDeadline，只消费调用方传入的共享 deadline。
 */
public final class KuaishouNetworkClient {

    public static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    public static final int MAX_PAGE_REDIRECTS = 5;
    public static final long MIN_REQUEST_INTERVAL_MS = 1200L;

    public static final String ERR_DEADLINE_MISSING = "KUAISHOU_DEADLINE_MISSING";
    public static final String ERR_TIMEOUT = "KUAISHOU_TIMEOUT";
    public static final String ERR_CANCELLED = "KUAISHOU_CANCELLED";
    public static final String ERR_UNTRUSTED_HOST = "KUAISHOU_UNTRUSTED_HOST";
    public static final String ERR_REDIRECT_INVALID = "KUAISHOU_REDIRECT_INVALID";
    public static final String ERR_REDIRECT_UNTRUSTED = "KUAISHOU_REDIRECT_UNTRUSTED";
    public static final String ERR_REDIRECT_LOOP = "KUAISHOU_REDIRECT_LOOP";
    public static final String ERR_REDIRECT_TOO_MANY = "KUAISHOU_REDIRECT_TOO_MANY";
    public static final String ERR_RESPONSE_INVALID = "KUAISHOU_RESPONSE_INVALID";
    public static final String ERR_RESPONSE_TOO_LARGE = "KUAISHOU_RESPONSE_TOO_LARGE";
    public static final String ERR_HTTP_NOT_FOUND = "KUAISHOU_HTTP_NOT_FOUND";
    public static final String ERR_HTTP_ERROR = "KUAISHOU_HTTP_ERROR";
    public static final String ERR_ACCESS_RESTRICTED = "KUAISHOU_ACCESS_RESTRICTED";
    public static final String ERR_RATE_LIMITED = "KUAISHOU_RATE_LIMITED";
    public static final String ERR_NETWORK_ERROR = "KUAISHOU_NETWORK_ERROR";

    private static final ReentrantLock PAGE_REQUEST_LOCK = new ReentrantLock(true);
    private static long lastRequestStartNanos = 0L;

    public static final class Page {
        public final String html;
        public final String finalUrl;
        public final int statusCode;
        public final boolean cookieSent;

        Page(String html, String finalUrl, int statusCode, boolean cookieSent) {
            this.html = html == null ? "" : html;
            this.finalUrl = finalUrl == null ? "" : finalUrl;
            this.statusCode = statusCode;
            this.cookieSent = cookieSent;
        }
    }

    private final OkHttpClient baseClient;
    private final KuaishouBoundedDns boundedDns;
    private final long minRequestIntervalMs;

    public KuaishouNetworkClient() {
        this(createBaseClient(), new KuaishouBoundedDns(), MIN_REQUEST_INTERVAL_MS);
    }

    public KuaishouNetworkClient(KuaishouBoundedDns boundedDns) {
        this(createBaseClient(), boundedDns, MIN_REQUEST_INTERVAL_MS);
    }

    /** 测试可注入带拦截器的 OkHttpClient 与更小限速间隔；生产路径使用默认构造。 */
    public KuaishouNetworkClient(OkHttpClient baseClient, KuaishouBoundedDns boundedDns,
                                 long minRequestIntervalMs) {
        if (baseClient == null) {
            throw new IllegalArgumentException("baseClient == null");
        }
        if (boundedDns == null) {
            throw new IllegalArgumentException("boundedDns == null");
        }
        this.baseClient = baseClient;
        this.boundedDns = boundedDns;
        this.minRequestIntervalMs = Math.max(0L, minRequestIntervalMs);
    }

    private static OkHttpClient createBaseClient() {
        return new OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(RequestDeadline.DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(RequestDeadline.DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .writeTimeout(RequestDeadline.DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(RequestDeadline.DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build();
    }

    /**
     * 获取详情页。所有重定向、重试与回退必须由上层在同一个 deadline 下调度；
     * 本方法不创建新 deadline。
     */
    public Page fetchPage(String url, String cookie, RequestDeadline deadline)
            throws KuaishouException {
        if (deadline == null) {
            throw new KuaishouException(ERR_DEADLINE_MISSING,
                    "缺少共享请求超时预算", null, 0, "", false, false, "TIMEOUT");
        }
        deadline.armExpiryWatchdog();
        checkActive(deadline);
        acquirePageLock(deadline);
        try {
            String currentUrl = url;
            Set<String> visited = new HashSet<>();
            int redirectCount = 0;
            while (true) {
                checkActive(deadline);
                KuaishouLink currentLink = validatePageUrl(currentUrl);
                if (!visited.add(currentLink.normalizedUrl)) {
                    throw new KuaishouException(ERR_REDIRECT_LOOP,
                            "快手页面重定向循环", null, 0, "", false, false, "REDIRECT_ERROR");
                }
                awaitRateSlot(deadline);
                checkActive(deadline);

                HttpUrl parsed = HttpUrl.parse(currentLink.normalizedUrl);
                if (parsed == null || !parsed.isHttps()) {
                    throw new KuaishouException(ERR_UNTRUSTED_HOST,
                            "快手页面地址无效", null, 0, "", false, false, "UNKNOWN");
                }
                boolean cookieSent = hasCookie(cookie)
                        && KuaishouCookiePolicy.isCookieSendHost(parsed.host());
                Request request = buildRequest(parsed, cookie, cookieSent);
                OkHttpClient callClient = clientForDeadline(deadline);
                Call call = callClient.newCall(request);
                RequestDeadline.CallRegistration registration = deadline.registerActiveCall(call);
                if (!registration.isRegistered()) {
                    throw deadlineException(deadline);
                }
                Response response = null;
                try {
                    response = call.execute();
                    checkActive(deadline);
                    int code = response.code();
                    if (code >= 300 && code < 400) {
                        String location = response.header("Location");
                        if (!hasText(location)) {
                            throw new KuaishouException(ERR_REDIRECT_INVALID,
                                    "快手页面重定向缺少目标", null, code, "", false, false,
                                    "REDIRECT_ERROR");
                        }
                        if (redirectCount >= MAX_PAGE_REDIRECTS) {
                            throw new KuaishouException(ERR_REDIRECT_TOO_MANY,
                                    "快手页面重定向次数过多", null, code, "", false, false,
                                    "REDIRECT_ERROR");
                        }
                        String nextUrl = resolveRedirectLocation(currentLink.normalizedUrl, location);
                        HttpUrl rawNext = HttpUrl.parse(nextUrl);
                        if (rawNext == null || !rawNext.isHttps()) {
                            throw new KuaishouException(ERR_REDIRECT_UNTRUSTED,
                                    "快手页面重定向目标不是 HTTPS", null, code, "", false, false,
                                    "REDIRECT_ERROR");
                        }
                        PlatformRouteResult nextRoute = PlatformDetector.detectDirect(nextUrl);
                        KuaishouLink.Result nextLinkResult = nextRoute.isSuccess()
                                ? KuaishouLinkResolver.resolve(nextRoute.normalizedUrl) : null;
                        if (!nextRoute.isSuccess()
                                || nextRoute.platform != PlatformType.KUAISHOU
                                || !KuaishouHostPolicy.isPageTrustedHost(nextRoute.host)
                                || nextLinkResult == null
                                || !nextLinkResult.isSuccess()
                                || nextLinkResult.link == null
                                || !nextLinkResult.link.isDetailLink()
                                || !currentLink.workId.equals(nextLinkResult.link.workId)) {
                            throw new KuaishouException(ERR_REDIRECT_UNTRUSTED,
                                    "快手页面重定向目标不受信任", null, code, "", false, false,
                                    "REDIRECT_ERROR");
                        }
                        currentUrl = nextRoute.normalizedUrl;
                        redirectCount++;
                        // finally 关闭本跳响应并注销 Call，下一跳重新构建请求头。
                        continue;
                    }
                    if (code >= 200 && code < 300) {
                        return readPage(response, currentLink.normalizedUrl, code, cookieSent,
                                deadline);
                    }
                    throw classifyHttpError(response, cookieSent, deadline);
                } catch (IOException e) {
                    checkActive(deadline);
                    throw classifyIOException(e, deadline);
                } finally {
                    closeQuietly(response);
                    deadline.unregisterActiveCall(registration);
                }
            }
        } finally {
            PAGE_REQUEST_LOCK.unlock();
        }
    }

    private void acquirePageLock(RequestDeadline deadline) throws KuaishouException {
        while (true) {
            checkActive(deadline);
            long remaining = deadline.remainingMillis();
            if (remaining <= 0L) {
                throw deadlineException(deadline);
            }
            long waitMs = Math.min(remaining, 100L);
            boolean acquired;
            try {
                acquired = PAGE_REQUEST_LOCK.tryLock(waitMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw cancelledException();
            }
            if (acquired) {
                return;
            }
        }
    }

    private void awaitRateSlot(RequestDeadline deadline) throws KuaishouException {
        if (minRequestIntervalMs <= 0L) {
            checkActive(deadline);
            synchronized (KuaishouNetworkClient.class) {
                lastRequestStartNanos = System.nanoTime();
            }
            return;
        }
        long intervalNanos = TimeUnit.MILLISECONDS.toNanos(minRequestIntervalMs);
        while (true) {
            checkActive(deadline);
            long last;
            synchronized (KuaishouNetworkClient.class) {
                last = lastRequestStartNanos;
            }
            long now = System.nanoTime();
            long waitNanos = last == 0L ? 0L : intervalNanos - (now - last);
            if (waitNanos <= 0L) {
                synchronized (KuaishouNetworkClient.class) {
                    lastRequestStartNanos = System.nanoTime();
                }
                return;
            }
            long remainingMs = deadline.remainingMillis();
            if (remainingMs <= 0L) {
                throw deadlineException(deadline);
            }
            long sleepNanos = Math.min(waitNanos,
                    Math.min(TimeUnit.MILLISECONDS.toNanos(remainingMs),
                            TimeUnit.MILLISECONDS.toNanos(25L)));
            if (sleepNanos <= 0L) {
                continue;
            }
            try {
                TimeUnit.NANOSECONDS.sleep(sleepNanos);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw cancelledException();
            }
        }
    }

    private OkHttpClient clientForDeadline(RequestDeadline deadline) throws KuaishouException {
        checkActive(deadline);
        long remaining = deadline.remainingMillis();
        if (remaining <= 0L) {
            throw deadlineException(deadline);
        }
        return baseClient.newBuilder()
                .dns(boundedDns.boundTo(deadline))
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(remaining, TimeUnit.MILLISECONDS)
                .readTimeout(remaining, TimeUnit.MILLISECONDS)
                .writeTimeout(remaining, TimeUnit.MILLISECONDS)
                .callTimeout(remaining, TimeUnit.MILLISECONDS)
                .build();
    }

    private Request buildRequest(HttpUrl url, String cookie, boolean cookieSent) {
        Request.Builder builder = new Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", UnifiedUserAgent.VALUE)
                // App 分享页使用完整浏览器 Accept；仅 text/html,application/xhtml+xml
                // 会触发快手返回空 window.INIT_STATE，丢失 photo 对象。
                .header("Accept", KuaishouHostPolicy.isAppLandingHost(url.host())
                        ? "text/html,application/xhtml+xml,application/xml;q=0.9,"
                        + "image/avif,image/webp,image/apng,*/*;q=0.8,"
                        + "application/signed-exchange;v=b3;q=0.7"
                        : "text/html,application/xhtml+xml")
                .header("Accept-Language", "zh-CN,zh;q=0.9");
        if (KuaishouHostPolicy.isPageTrustedHost(url.host())) {
            builder.header("Referer", "https://www.kuaishou.com/");
        }
        if (cookieSent && hasCookie(cookie)) {
            builder.header("Cookie", cookie.trim());
        }
        return builder.build();
    }

    private KuaishouLink validatePageUrl(String url) throws KuaishouException {
        HttpUrl raw = HttpUrl.parse(url);
        if (raw == null || !raw.isHttps()) {
            throw new KuaishouException(ERR_UNTRUSTED_HOST,
                    "快手页面仅支持 HTTPS", null, 0, "", false, false, "ACCESS_RESTRICTED");
        }
        PlatformRouteResult route = PlatformDetector.detectDirect(url);
        if (!route.isSuccess() || route.platform != PlatformType.KUAISHOU
                || !KuaishouHostPolicy.isPageTrustedHost(route.host)) {
            throw new KuaishouException(ERR_UNTRUSTED_HOST,
                    "快手页面 Host 不受信任", null, 0, "", false, false, "ACCESS_RESTRICTED");
        }
        HttpUrl parsed = HttpUrl.parse(route.normalizedUrl);
        if (parsed == null || !parsed.isHttps()) {
            throw new KuaishouException(ERR_UNTRUSTED_HOST,
                    "快手页面仅支持 HTTPS", null, 0, "", false, false, "ACCESS_RESTRICTED");
        }
        KuaishouLink.Result linkResult = KuaishouLinkResolver.resolve(parsed);
        if (!linkResult.isSuccess() || linkResult.link == null
                || !linkResult.link.isDetailLink()) {
            throw new KuaishouException(ERR_UNTRUSTED_HOST,
                    "快手页面路径不受信任", null, 0, "", false, false, "ACCESS_RESTRICTED");
        }
        return linkResult.link;
    }

    private String resolveRedirectLocation(String currentUrl, String location)
            throws KuaishouException {
        HttpUrl base = HttpUrl.parse(currentUrl);
        HttpUrl resolved = base == null ? null : base.resolve(location);
        if (resolved == null) {
            throw new KuaishouException(ERR_REDIRECT_INVALID,
                    "快手页面重定向目标无效", null, 0, "", false, false, "REDIRECT_ERROR");
        }
        return resolved.toString();
    }

    private Page readPage(Response response, String finalUrl, int code, boolean cookieSent,
                          RequestDeadline deadline) throws KuaishouException {
        ResponseBody body = response.body();
        if (body == null) {
            throw new KuaishouException(ERR_RESPONSE_INVALID,
                    "快手页面响应体为空", null, code, "", false, false, "UNKNOWN");
        }
        if (!isHtmlContentType(body.contentType())) {
            throw new KuaishouException(ERR_RESPONSE_INVALID,
                    "快手页面响应不是 HTML", null, code, "", false, false, "UNKNOWN");
        }
        long contentLength = body.contentLength();
        if (contentLength > MAX_RESPONSE_BYTES) {
            throw new KuaishouException(ERR_RESPONSE_TOO_LARGE,
                    "快手页面响应体超过 4 MiB", null, code, "", false, false, "UNKNOWN");
        }
        try {
            BufferedSource source = body.source();
            ByteArrayOutputStream out = new ByteArrayOutputStream(
                    contentLength > 0 && contentLength <= MAX_RESPONSE_BYTES
                            ? (int) contentLength : 8192);
            byte[] buffer = new byte[8192];
            int total = 0;
            while (true) {
                checkActive(deadline);
                int want = Math.min(buffer.length, (MAX_RESPONSE_BYTES - total) + 1);
                if (want <= 0) {
                    throw responseTooLarge(code);
                }
                int read = source.read(buffer, 0, want);
                if (read == -1) {
                    break;
                }
                if (read == 0) {
                    continue;
                }
                checkActive(deadline);
                total += read;
                if (total > MAX_RESPONSE_BYTES) {
                    throw responseTooLarge(code);
                }
                out.write(buffer, 0, read);
            }
            String html = new String(out.toByteArray(), StandardCharsets.UTF_8);
            return new Page(html, finalUrl, code, cookieSent);
        } catch (IOException e) {
            checkActive(deadline);
            throw classifyIOException(e, deadline);
        }
    }

    private KuaishouException responseTooLarge(int code) {
        return new KuaishouException(ERR_RESPONSE_TOO_LARGE,
                "快手页面响应体超过 4 MiB", null, code, "", false, false, "UNKNOWN");
    }

    private KuaishouException classifyHttpError(Response response, boolean cookieSent,
                                               RequestDeadline deadline) throws KuaishouException {
        int code = response.code();
        String retryAfter = response.header("Retry-After");
        if (retryAfter == null) {
            retryAfter = "";
        }
        if (code == 401 || code == 403 || code == 412) {
            String snippet = readSnippet(response.body(), 16 * 1024, deadline);
            String lower = snippet.toLowerCase(Locale.ROOT);
            boolean captcha = containsAny(lower, "验证码", "captcha", "安全验证", "滑块",
                    "人机验证", "verify", "challenge", "robot");
            boolean loginExpired = containsAny(lower, "登录已过期", "登录失效",
                    "登录状态已失效", "请先登录", "请登录", "未登录", "重新登录", "login");
            boolean cookieInvalid = cookieSent && !captcha
                    && (code == 401 || loginExpired);
            String category = cookieInvalid ? "COOKIE_INVALID" : "ACCESS_RESTRICTED";
            String message = cookieInvalid ? "快手登录已失效，请更新 Cookie" : "快手访问受限，请稍后重试";
            return new KuaishouException(ERR_ACCESS_RESTRICTED, message, null, code,
                    retryAfter, false, cookieInvalid, category);
        }
        if (code == 429) {
            return new KuaishouException(ERR_RATE_LIMITED, "快手请求过于频繁，请稍后重试",
                    null, code, retryAfter, true, false, "RATE_LIMITED");
        }
        if (code == 404 || code == 410) {
            return new KuaishouException(ERR_HTTP_NOT_FOUND, "快手作品不存在或已删除",
                    null, code, retryAfter, false, false, "HTTP_NOT_FOUND");
        }
        if (code >= 500 && code < 600) {
            return new KuaishouException(ERR_NETWORK_ERROR, "快手服务暂时不可用",
                    null, code, retryAfter, false, false, "NETWORK");
        }
        return new KuaishouException(ERR_HTTP_ERROR, "快手请求失败（HTTP " + code + "）",
                null, code, retryAfter, false, false, "HTTP_ERROR");
    }

    private String readSnippet(ResponseBody body, int maxBytes, RequestDeadline deadline)
            throws KuaishouException {
        if (body == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            BufferedSource source = body.source();
            byte[] buffer = new byte[1024];
            int total = 0;
            while (total < maxBytes) {
                checkActive(deadline);
                int read = source.read(buffer, 0, Math.min(buffer.length, maxBytes - total));
                if (read == -1 || read == 0) {
                    break;
                }
                total += read;
                out.write(buffer, 0, read);
            }
        } catch (IOException e) {
            checkActive(deadline);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private KuaishouException classifyIOException(IOException error, RequestDeadline deadline)
            throws KuaishouException {
        if (deadline.isCancelled()) {
            return cancelledException();
        }
        if (deadline.isExpired() || isTimeoutOrDnsBounded(error)) {
            return new KuaishouException(ERR_TIMEOUT, "快手请求超时", error,
                    0, "", false, false, "TIMEOUT");
        }
        if (error instanceof IOException) {
            return new KuaishouException(ERR_NETWORK_ERROR, "快手网络请求失败", error,
                    0, "", false, false, "NETWORK");
        }
        return new KuaishouException(ERR_HTTP_ERROR, "快手请求失败", error,
                0, "", false, false, "HTTP_ERROR");
    }

    private boolean isTimeoutOrDnsBounded(Throwable error) {
        Throwable cursor = error;
        int depth = 0;
        while (cursor != null && depth < 8) {
            String name = cursor.getClass().getSimpleName();
            String msg = cursor.getMessage() == null ? "" : cursor.getMessage();
            String upper = msg.toUpperCase(Locale.ROOT);
            if (name.contains("SocketTimeout") || name.contains("InterruptedIO")
                    || name.contains("Timeout") || upper.contains("TIMEOUT")
                    || upper.contains("DNS_TIMEOUT") || upper.contains("DNS_DEADLINE_EXPIRED")
                    || upper.contains("DNS_BUSY") || upper.contains("DNS_INTERRUPTED")
                    || upper.contains("CANCELED") || upper.contains("CANCELLED")) {
                return true;
            }
            cursor = cursor.getCause();
            depth++;
        }
        return false;
    }

    private static boolean isHtmlContentType(MediaType mediaType) {
        if (mediaType == null) {
            return false;
        }
        String type = mediaType.type() == null ? "" : mediaType.type().toLowerCase(Locale.ROOT);
        String subtype = mediaType.subtype() == null ? ""
                : mediaType.subtype().toLowerCase(Locale.ROOT);
        return ("text".equals(type) && "html".equals(subtype))
                || ("application".equals(type) && "xhtml+xml".equals(subtype));
    }

    private static boolean containsAny(String text, String... needles) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (String needle : needles) {
            if (needle != null && !needle.isEmpty() && text.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCookie(String cookie) {
        return cookie != null && !cookie.trim().isEmpty();
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private void checkActive(RequestDeadline deadline) throws KuaishouException {
        if (!deadline.ensureActive()) {
            throw deadlineException(deadline);
        }
    }

    private KuaishouException deadlineException(RequestDeadline deadline) {
        if (deadline != null && deadline.isCancelled()) {
            return cancelledException();
        }
        return new KuaishouException(ERR_TIMEOUT, "快手请求超时", null,
                0, "", false, false, "TIMEOUT");
    }

    private KuaishouException cancelledException() {
        return new KuaishouException(ERR_CANCELLED, "解析已取消", null,
                0, "", false, false, "CANCELLED");
    }

    private static void closeQuietly(Response response) {
        if (response != null) {
            try {
                response.close();
            } catch (RuntimeException ignored) {
            }
        }
    }
}