package com.douyinparse.app.xhs.adapter;

import android.content.Context;

import com.douyinparse.app.core.cookie.XhsCookieProvider;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.core.parser.ParserAdapter;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.xhs.model.XhsIntegrationStatus;
import com.douyinparse.app.xhs.model.XhsWorkData;
import com.douyinparse.app.xhs.network.XhsPage;
import com.douyinparse.app.xhs.network.XhsPageFetcher;
import com.douyinparse.app.xhs.parser.XhsException;
import com.douyinparse.app.xhs.parser.XhsHtmlParser;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 小红书统一解析适配器：
 * - 无参构造保持占位失败，绝不伪造结果（向后兼容旧测试/未配置场景）；
 * - 生产构造使用独立 XhsCookieProvider + XhsNetworkClient；
 * - 解析失败明确区分 Cookie 缺失、Cookie 失效、网络/页面解析错误。
 */
public final class XhsParserAdapter implements ParserAdapter {

    public static final String ERROR_NOT_INTEGRATED = "XHS_NOT_INTEGRATED";
    public static final String ERROR_COOKIE_MISSING = "XHS_COOKIE_MISSING";
    public static final String ERROR_COOKIE_EXPIRED = "XHS_COOKIE_EXPIRED";
    public static final String ERROR_NETWORK = "XHS_NETWORK_ERROR";
    public static final String ERROR_PARSE = "XHS_PARSE_ERROR";
    public static final String ERROR_RATE_LIMITED = "XHS_RATE_LIMITED";
    public static final String ERROR_ACCESS_RESTRICTED = "XHS_ACCESS_RESTRICTED";

    public interface CookieSource {
        String getCookie();
    }

    private final XhsIntegrationStatus status;
    private final XhsPageFetcher fetcher;
    private final CookieSource cookieSource;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Object lock = new Object();
    private int generation;
    private Future<?> current;

    /** 占位构造：仅用于未接入场景/旧测试，始终返回 XHS_NOT_INTEGRATED。 */
    public XhsParserAdapter() {
        this(XhsIntegrationStatus.NOT_INTEGRATED);
    }

    public XhsParserAdapter(XhsIntegrationStatus status) {
        this.status = status == null ? XhsIntegrationStatus.NOT_INTEGRATED : status;
        this.fetcher = null;
        this.cookieSource = null;
    }

    public XhsParserAdapter(Context context, XhsPageFetcher fetcher,
                            XhsCookieProvider cookieProvider) {
        this.status = XhsIntegrationStatus.INTEGRATED;
        this.fetcher = fetcher;
        final XhsCookieProvider provider = cookieProvider == null
                ? new XhsCookieProvider() : cookieProvider;
        this.cookieSource = () -> provider.getCookie(context);
    }

    public XhsParserAdapter(XhsPageFetcher fetcher, CookieSource cookieSource) {
        this.status = XhsIntegrationStatus.INTEGRATED;
        this.fetcher = fetcher;
        this.cookieSource = cookieSource;
    }

    public XhsIntegrationStatus getStatus() {
        return status;
    }

    public XhsWorkData parsePageForTest(String html, String sourceUrl) throws XhsException {
        return XhsHtmlParser.parse(html, sourceUrl, workIdFromUrl(sourceUrl));
    }

    @Override
    public boolean supports(String normalizedUrl) {
        return PlatformDetector.detectDirect(normalizedUrl).platform == PlatformType.XHS;
    }

    @Override
    public void parse(String normalizedUrl, Callback callback) {
        if (status != XhsIntegrationStatus.INTEGRATED || fetcher == null || cookieSource == null) {
            deliver(callback, ParserResult.failure(PlatformType.XHS, ERROR_NOT_INTEGRATED,
                    status.userMessage));
            return;
        }
        final int token;
        final Future<?>[] holder = new Future<?>[1];
        synchronized (lock) {
            generation++;
            token = generation;
            if (current != null) {
                current.cancel(true);
                current = null;
            }
            cancelActiveFetcher();
            holder[0] = executor.submit(() -> runParse(token, normalizedUrl, callback));
            current = holder[0];
        }
    }

    private void runParse(int token, String normalizedUrl, Callback callback) {
        try {
            String cookie = cookieSource.getCookie();
            if (cookie == null || cookie.trim().isEmpty()) {
                deliverIfCurrent(token, callback, ParserResult.failure(PlatformType.XHS,
                        ERROR_COOKIE_MISSING, "小红书 Cookie 未配置，请先在设置中填写或登录小红书"));
                return;
            }
            XhsPage page = fetcher.fetch(normalizedUrl, cookie.trim());
            if (!isCurrent(token)) {
                return;
            }
            String finalUrl = page.finalUrl == null ? normalizedUrl : page.finalUrl;
            String lowerUrl = finalUrl.toLowerCase(Locale.ROOT);
            if (lowerUrl.contains("/login") || lowerUrl.contains("website-login")) {
                deliverIfCurrent(token, callback, ParserResult.failure(PlatformType.XHS,
                        ERROR_COOKIE_EXPIRED, "小红书登录状态已失效，请重新登录"));
                return;
            }
            XhsWorkData data;
            try {
                data = XhsHtmlParser.parse(page.html, finalUrl, workIdFromUrl(finalUrl));
            } catch (XhsException e) {
                String lowerHtml = page.html == null ? "" : page.html.toLowerCase(Locale.ROOT);
                if ("XHS_INITIAL_STATE_MISSING".equals(e.code)
                        || "XHS_NO_NOTE".equals(e.code)) {
                    if (lowerHtml.contains("登录") || lowerHtml.contains("login")) {
                        deliverIfCurrent(token, callback, ParserResult.failure(PlatformType.XHS,
                                ERROR_COOKIE_EXPIRED, "小红书 Cookie 已失效或无法查看该笔记，请重新登录"));
                        return;
                    }
                }
                throw e;
            }
            UnifiedParseResult unified = UnifiedParseResult.fromXhs(normalizedUrl, finalUrl, data);
            deliverIfCurrent(token, callback, ParserResult.success(PlatformType.XHS, unified));
        } catch (XhsException e) {
            deliverIfCurrent(token, callback, ParserResult.failureWithMeta(PlatformType.XHS,
                    e.code, e.getMessage(), e.httpStatus, e.retryAfter, e.rateLimited,
                    e.cookieInvalid, e.category));
        } catch (RuntimeException e) {
            deliverIfCurrent(token, callback, ParserResult.failure(PlatformType.XHS,
                    ERROR_PARSE, "小红书解析异常: " + e.getClass().getSimpleName()));
        }
    }

    private void deliverIfCurrent(int token, Callback callback, ParserResult result) {
        if (isCurrent(token)) {
            deliver(callback, result);
        }
    }

    private void deliver(Callback callback, ParserResult result) {
        if (callback != null) {
            try {
                callback.onResult(result);
            } catch (RuntimeException ignored) {
                // 回调异常不得触发二次回调或破坏解析线程。
            }
        }
    }

    private boolean isCurrent(int token) {
        synchronized (lock) {
            return token == generation;
        }
    }

    @Override
    public void cancel() {
        synchronized (lock) {
            generation++;
            if (current != null) {
                current.cancel(true);
                current = null;
            }
            cancelActiveFetcher();
        }
    }

    private void cancelActiveFetcher() {
        if (fetcher == null) {
            return;
        }
        try {
            fetcher.cancelActiveRequest();
        } catch (RuntimeException ignored) {
            // 取消失败不能阻断取消流程或新请求启动。
        }
    }

    @Override
    public PlatformType getPlatformType() {
        return PlatformType.XHS;
    }

    private static String workIdFromUrl(String url) {
        if (url == null || url.isEmpty()) {
            return "";
        }
        try {
            String path = okhttp3.HttpUrl.parse(url).encodedPath();
            while (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            int slash = path.lastIndexOf('/');
            return slash >= 0 ? path.substring(slash + 1) : path;
        } catch (RuntimeException e) {
            return "";
        }
    }
}