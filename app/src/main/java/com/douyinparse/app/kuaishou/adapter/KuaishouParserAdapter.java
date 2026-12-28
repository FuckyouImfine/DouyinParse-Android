package com.douyinparse.app.kuaishou.adapter;

import android.app.Application;
import android.content.Context;

import androidx.annotation.VisibleForTesting;

import com.douyinparse.app.core.cookie.KuaishouCookieProvider;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.parser.ParserAdapter;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.kuaishou.link.KuaishouLink;
import com.douyinparse.app.kuaishou.link.KuaishouLinkResolver;
import com.douyinparse.app.kuaishou.model.KuaishouWorkData;
import com.douyinparse.app.kuaishou.network.KuaishouNetworkClient;
import com.douyinparse.app.kuaishou.parser.KuaishouException;
import com.douyinparse.app.kuaishou.parser.KuaishouHtmlParser;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPolicySnapshot;

import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.HttpUrl;

/**
 * 快手平台适配器：仅负责快手专属调度（PC/App 页面选择、一次瞬时重试、一次回退、限速由网络层处理、
 * 结果转换与错误映射），复用既有 ParserAdapter / UnifiedParser / UnifiedParseResult 体系。
 *
 * - 只消费调用方传入的共享 RequestDeadline，不自行创建/重置；
 * - 同一请求的短链重定向、页面 GET、重试、回退共享同一 deadline；
 * - generation 替换与 cancel 均终止旧 RequestDeadline，旧请求不能续发 Call、重试或回退；
 * - 单 worker + 有界等待队列（容量 1）只保留最新一代请求，旧排队任务取消时从队列移除；
 * - Adapter 锁只在状态检查/单次投递标记期间持有，callback 始终在锁外执行；
 * - 未确认媒体 Host 在解析阶段 fail-closed，不产生成功结果/缓存/下载入口。
 */
public final class KuaishouParserAdapter implements ParserAdapter {

    public interface CookieSource {
        String getCookie();
    }

    private static final int MAX_PAGE_REQUESTS = 2;
    public static final int MAX_PENDING_TASKS = 1;
    public static final String ERR_ADAPTER_QUEUE_FULL = "KUAISHOU_ADAPTER_QUEUE_FULL";

    private final KuaishouNetworkClient networkClient;
    private final CookieSource cookieSource;
    private final MediaPolicySnapshot mediaPolicy;
    private final ThreadPoolExecutor executor;
    private final Object lock = new Object();
    private int generation;
    private Future<?> current;
    private RequestDeadline activeDeadline;
    private AtomicBoolean activeCancelled;
    @VisibleForTesting
    private volatile Runnable beforeCallbackHookForTest;

    public KuaishouParserAdapter(Context context,
                                 KuaishouNetworkClient networkClient,
                                 KuaishouCookieProvider cookieProvider) {
        this(networkClient,
                applicationCookieSource(context, cookieProvider),
                KuaishouHostPolicy.productionMediaPolicy());
    }

    public KuaishouParserAdapter(KuaishouNetworkClient networkClient,
                                 CookieSource cookieSource) {
        this(networkClient, cookieSource, KuaishouHostPolicy.productionMediaPolicy());
    }

    @VisibleForTesting
    public KuaishouParserAdapter(KuaishouNetworkClient networkClient,
                                 CookieSource cookieSource,
                                 Set<String> trustedMediaHosts) {
        this(networkClient, cookieSource,
                KuaishouHostPolicy.mediaPolicyForHosts(trustedMediaHosts));
    }

    @VisibleForTesting
    public KuaishouParserAdapter(KuaishouNetworkClient networkClient,
                                 CookieSource cookieSource,
                                 MediaPolicySnapshot mediaPolicy) {
        if (networkClient == null) {
            throw new IllegalArgumentException("networkClient == null");
        }
        this.networkClient = networkClient;
        this.cookieSource = cookieSource == null ? () -> "" : cookieSource;
        this.mediaPolicy = mediaPolicy == null
                ? KuaishouHostPolicy.productionMediaPolicy() : mediaPolicy;
        this.executor = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(MAX_PENDING_TASKS),
                runnable -> {
                    Thread thread = new Thread(runnable, "kuaishou-parser-adapter");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    private static CookieSource applicationCookieSource(Context context,
                                                       KuaishouCookieProvider cookieProvider) {
        if (cookieProvider == null || context == null) {
            return () -> "";
        }
        Context appContext = null;
        if (context instanceof Application) {
            // Application 构造早期（如 Robolectric）可能尚未 attach base，不能在此刻调用 getApplicationContext()。
            appContext = context;
        } else {
            try {
                appContext = context.getApplicationContext();
            } catch (RuntimeException ignored) {
                // 不保留 Activity Context。
            }
        }
        if (!(appContext instanceof Application)) {
            return () -> "";
        }
        final Context retained = appContext;
        return () -> cookieProvider.getCookie(retained);
    }

    @Override
    public boolean supports(String normalizedUrl) {
        PlatformRouteResult route = PlatformDetector.detectDirect(normalizedUrl);
        if (!route.isSuccess() || route.platform != PlatformType.KUAISHOU) {
            return false;
        }
        KuaishouLink.Result link = KuaishouLinkResolver.resolve(normalizedUrl);
        return link.isSuccess() && link.link != null;
    }

    @Override
    public void parse(String normalizedUrl, Callback callback) {
        parse(normalizedUrl, callback, null);
    }

    @Override
    public void parse(String normalizedUrl, Callback callback, RequestDeadline deadline) {
        final int token;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        Future<?> previousFuture;
        RequestDeadline previousDeadline;
        synchronized (lock) {
            generation++;
            token = generation;
            if (activeCancelled != null) {
                activeCancelled.set(true);
            }
            previousFuture = current;
            previousDeadline = activeDeadline;
            current = null;
            activeDeadline = null;
            activeCancelled = null;
        }
        cancelFuture(previousFuture);
        if (previousDeadline != null) {
            previousDeadline.terminate();
        }

        if (deadline == null) {
            deliverResult(token, new AtomicBoolean(false), callback,
                    ParserResult.failureWithMeta(PlatformType.KUAISHOU,
                            KuaishouNetworkClient.ERR_DEADLINE_MISSING, "缺少共享请求超时预算",
                            0, "", false, false, "TIMEOUT"));
            return;
        }
        deadline.armExpiryWatchdog();
        if (!deadline.ensureActive()) {
            deliverResult(token, new AtomicBoolean(false), callback, deadlineFailure(deadline));
            return;
        }

        boolean rejected = false;
        ParserResult rejectedResult = null;
        RequestDeadline staleDeadline = null;
        synchronized (lock) {
            if (token != generation) {
                // 在取消上一代与提交本代之间被更新的 generation 替换：
                // 本代从未发布到 activeDeadline，需要自行终止，避免旧预算继续存活。
                if (activeDeadline != deadline) {
                    staleDeadline = deadline;
                }
            } else {
                activeDeadline = deadline;
                activeCancelled = cancelled;
                try {
                    current = executor.submit(() -> runParse(token, normalizedUrl, callback,
                            deadline, cancelled));
                } catch (RejectedExecutionException e) {
                    activeDeadline = null;
                    activeCancelled = null;
                    current = null;
                    cancelled.set(true);
                    rejected = true;
                    rejectedResult = queueFullFailure();
                }
            }
        }
        if (staleDeadline != null) {
            staleDeadline.terminate();
        }
        if (rejected) {
            deliverResult(token, new AtomicBoolean(false), callback, rejectedResult);
        }
    }

    @Override
    public void cancel() {
        RequestDeadline deadline;
        Future<?> future;
        synchronized (lock) {
            generation++;
            if (activeCancelled != null) {
                activeCancelled.set(true);
            }
            deadline = activeDeadline;
            activeDeadline = null;
            activeCancelled = null;
            future = current;
            current = null;
        }
        cancelFuture(future);
        if (deadline != null) {
            deadline.terminate();
        }
    }

    @Override
    public PlatformType getPlatformType() {
        return PlatformType.KUAISHOU;
    }

    private void cancelFuture(Future<?> future) {
        if (future == null) {
            return;
        }
        future.cancel(true);
        // Future.cancel 不会自动移除单线程 ThreadPoolExecutor 队列中的未执行 FutureTask。
        if (future instanceof Runnable) {
            executor.remove((Runnable) future);
        }
    }

    private void runParse(int token, String normalizedUrl, Callback callback,
                          RequestDeadline deadline, AtomicBoolean cancelled) {
        final AtomicBoolean delivered = new AtomicBoolean(false);
        try {
            checkActive(token, deadline, cancelled);
            KuaishouLink.Result linkResult = KuaishouLinkResolver.resolve(normalizedUrl);
            if (!linkResult.isSuccess() || linkResult.link == null) {
                throw new KuaishouException("KUAISHOU_UNSUPPORTED_PATH",
                        linkResult.message == null || linkResult.message.isEmpty()
                                ? "不支持的快手链接" : linkResult.message);
            }
            KuaishouLink link = linkResult.link;
            if (!link.isDetailLink() || !link.hasWorkId()) {
                throw new KuaishouException("KUAISHOU_REDIRECT_NOT_RESOLVED",
                        "快手短链尚未解析为详情页", null, 0, "", false, false,
                        "REDIRECT_ERROR");
            }
            String cookie = readCookie();
            String firstUrl;
            String fallbackUrl;
            if (link.isAppSharePage()) {
                firstUrl = link.normalizedUrl;
                fallbackUrl = KuaishouLinkResolver.canonicalDetailUrl(link.workId);
            } else {
                firstUrl = KuaishouLinkResolver.canonicalDetailUrl(link.workId);
                fallbackUrl = link.authorId.isEmpty() ? "" : appPhotoUrl(link.workId, link.authorId);
            }

            String targetUrl = firstUrl;
            int pageRequests = 0;
            boolean transientRetryUsed = false;
            KuaishouException firstFailure = null;
            while (pageRequests < MAX_PAGE_REQUESTS && !targetUrl.isEmpty()) {
                checkActive(token, deadline, cancelled);
                pageRequests++;
                try {
                    while (true) {
                        checkActive(token, deadline, cancelled);
                        KuaishouNetworkClient.Page page;
                        try {
                            page = networkClient.fetchPage(targetUrl, cookie, deadline);
                        } catch (KuaishouException e) {
                            if (!transientRetryUsed && isTransientRetryable(e)) {
                                transientRetryUsed = true;
                                checkActive(token, deadline, cancelled);
                                continue;
                            }
                            throw e;
                        }
                        checkActive(token, deadline, cancelled);
                        verifyFinalPage(page.finalUrl, link.workId);
                        KuaishouWorkData data = KuaishouHtmlParser.parse(
                                page.html, page.finalUrl, link.workId, mediaPolicy);
                        checkActive(token, deadline, cancelled);
                        UnifiedParseResult unified = UnifiedParseResult.fromKuaishou(
                                normalizedUrl, page.finalUrl, data);
                        if (unified.images.isEmpty() && unified.videos.isEmpty()) {
                            throw new KuaishouException("KUAISHOU_NO_MEDIA", "未识别到快手作品媒体");
                        }
                        deliverResult(token, delivered, callback, ParserResult.success(
                                PlatformType.KUAISHOU, unified));
                        return;
                    }
                } catch (KuaishouException e) {
                    if (isCancellationOrTimeout(e) || cancelled.get()
                            || !isCurrent(token)) {
                        throw e;
                    }
                    if (pageRequests == 1 && !fallbackUrl.isEmpty()
                            && isFallbackEligible(e)) {
                        firstFailure = e;
                        targetUrl = fallbackUrl;
                        continue;
                    }
                    throw e;
                }
            }
            if (firstFailure != null) {
                throw firstFailure;
            }
            throw new KuaishouException("KUAISHOU_NO_MEDIA", "未识别到快手作品媒体");
        } catch (KuaishouException e) {
            deliverResult(token, delivered, callback, mapFailure(e, deadline));
        } catch (RuntimeException e) {
            deliverResult(token, delivered, callback, ParserResult.failureWithMeta(
                    PlatformType.KUAISHOU, "KUAISHOU_HTML_PARSE_ERROR", "快手解析内部异常",
                    0, "", false, false, "UNKNOWN"));
        } finally {
            synchronized (lock) {
                if (token == generation) {
                    current = null;
                    activeDeadline = null;
                    activeCancelled = null;
                }
            }
        }
    }

    private String readCookie() {
        try {
            String cookie = cookieSource.getCookie();
            return cookie == null ? "" : cookie.trim();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String appPhotoUrl(String workId, String authorId) {
        HttpUrl base = HttpUrl.parse("https://v.m.chenzhongtech.com/fw/photo/" + workId);
        if (base == null) {
            return "https://v.m.chenzhongtech.com/fw/photo/" + workId
                    + "?userId=" + authorId;
        }
        return base.newBuilder().addQueryParameter("userId", authorId).build().toString();
    }

    private static void verifyFinalPage(String finalUrl, String expectedWorkId)
            throws KuaishouException {
        KuaishouLink.Result result = KuaishouLinkResolver.resolve(finalUrl);
        if (!result.isSuccess() || result.link == null || !result.link.isDetailLink()) {
            throw new KuaishouException("KUAISHOU_REDIRECT_UNTRUSTED",
                    "快手最终页面不是受信任详情页", null, 0, "", false, false,
                    "REDIRECT_ERROR");
        }
        if (!expectedWorkId.equals(result.link.workId)) {
            throw new KuaishouException("KUAISHOU_ID_MISMATCH", "快手链接作品 ID 不一致");
        }
    }

    private static boolean isTransientRetryable(KuaishouException e) {
        if (e == null) {
            return false;
        }
        if (KuaishouNetworkClient.ERR_NETWORK_ERROR.equals(e.code)
                && "NETWORK".equals(e.category)) {
            return e.httpStatus == 0 || (e.httpStatus >= 500 && e.httpStatus < 600);
        }
        return false;
    }

    private static boolean isFallbackEligible(KuaishouException e) {
        if (e == null) {
            return false;
        }
        return "KUAISHOU_NO_MEDIA".equals(e.code)
                || "KUAISHOU_MEDIA_UNTRUSTED".equals(e.code)
                || "KUAISHOU_HTML_PARSE_ERROR".equals(e.code);
    }

    private static boolean isCancellationOrTimeout(KuaishouException e) {
        if (e == null) {
            return false;
        }
        return "TIMEOUT".equals(e.category) || "CANCELLED".equals(e.category)
                || KuaishouNetworkClient.ERR_TIMEOUT.equals(e.code)
                || KuaishouNetworkClient.ERR_CANCELLED.equals(e.code)
                || KuaishouNetworkClient.ERR_DEADLINE_MISSING.equals(e.code);
    }

    private boolean isCurrent(int token) {
        synchronized (lock) {
            return token == generation;
        }
    }

    private void checkActive(int token, RequestDeadline deadline, AtomicBoolean cancelled)
            throws KuaishouException {
        if (!isCurrent(token) || cancelled.get()) {
            throw new KuaishouException(KuaishouNetworkClient.ERR_CANCELLED,
                    "解析已取消", null, 0, "", false, false, "CANCELLED");
        }
        if (!deadline.ensureActive()) {
            if (deadline.isCancelled()) {
                throw new KuaishouException(KuaishouNetworkClient.ERR_CANCELLED,
                        "解析已取消", null, 0, "", false, false, "CANCELLED");
            }
            throw new KuaishouException(KuaishouNetworkClient.ERR_TIMEOUT,
                    "快手请求超时", null, 0, "", false, false, "TIMEOUT");
        }
    }

    private static ParserResult queueFullFailure() {
        return ParserResult.failureWithMeta(PlatformType.KUAISHOU, ERR_ADAPTER_QUEUE_FULL,
                "快手解析任务过多，请稍后重试", 0, "", false, false, "BUSY");
    }

    private static ParserResult deadlineFailure(RequestDeadline deadline) {
        if (deadline != null && deadline.isCancelled()) {
            return ParserResult.failureWithMeta(PlatformType.KUAISHOU, "PARSE_CANCELLED",
                    "解析已取消", 0, "", false, false, "CANCELLED");
        }
        return ParserResult.failureWithMeta(PlatformType.KUAISHOU, "PARSE_TIMEOUT",
                "解析超时，请稍后重试", 0, "", false, false, "TIMEOUT");
    }

    private static ParserResult mapFailure(KuaishouException e, RequestDeadline deadline) {
        if (KuaishouNetworkClient.ERR_CANCELLED.equals(e.code)
                || "CANCELLED".equals(e.category)
                || (deadline != null && deadline.isCancelled())) {
            return ParserResult.failureWithMeta(PlatformType.KUAISHOU, "PARSE_CANCELLED",
                    "解析已取消", 0, "", false, false, "CANCELLED");
        }
        if (KuaishouNetworkClient.ERR_TIMEOUT.equals(e.code)
                || KuaishouNetworkClient.ERR_DEADLINE_MISSING.equals(e.code)
                || "TIMEOUT".equals(e.category)) {
            return ParserResult.failureWithMeta(PlatformType.KUAISHOU, "PARSE_TIMEOUT",
                    "解析超时，请稍后重试", 0, "", false, false, "TIMEOUT");
        }
        if (KuaishouNetworkClient.ERR_ACCESS_RESTRICTED.equals(e.code)) {
            String category = e.cookieInvalid ? "COOKIE_INVALID" : "ACCESS_RESTRICTED";
            String message = e.cookieInvalid
                    ? "快手登录已失效，请更新 Cookie" : "快手访问受限，请稍后重试";
            return ParserResult.failureWithMeta(PlatformType.KUAISHOU,
                    KuaishouNetworkClient.ERR_ACCESS_RESTRICTED, message,
                    e.httpStatus, e.retryAfter, false, e.cookieInvalid, category);
        }
        if (KuaishouNetworkClient.ERR_RATE_LIMITED.equals(e.code)) {
            return ParserResult.failureWithMeta(PlatformType.KUAISHOU,
                    KuaishouNetworkClient.ERR_RATE_LIMITED, "快手请求过于频繁，请稍后重试",
                    e.httpStatus, e.retryAfter, true, false, "RATE_LIMITED");
        }
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = "快手解析失败";
        }
        String category = e.category == null || e.category.isEmpty() ? "UNKNOWN" : e.category;
        return ParserResult.failureWithMeta(PlatformType.KUAISHOU, e.code, message,
                e.httpStatus, e.retryAfter, e.rateLimited, e.cookieInvalid, category);
    }

    /**
     * 锁内只校验 generation、标记单次投递并捕获 callback；释放 lock 后再次核对 generation 再执行回调。
     * 若回调在释放锁后、执行前被新一代替换，最终检查会丢弃过期结果；上游 UnifiedParser 还会按
     * 解析代际再校验一次。结果投递开始时清空 current，避免回调内同步触发新 parse 时自我中断。
     */
    private void deliverResult(int token, AtomicBoolean delivered, Callback callback,
                               ParserResult result) {
        if (callback == null) {
            return;
        }
        Callback target;
        synchronized (lock) {
            if (token != generation) {
                return;
            }
            if (!delivered.compareAndSet(false, true)) {
                return;
            }
            if (token == generation) {
                current = null;
            }
            target = callback;
        }
        Runnable hook = beforeCallbackHookForTest;
        if (hook != null) {
            try {
                hook.run();
            } catch (RuntimeException ignored) {
            }
        }
        if (target == null || !isCurrent(token)) {
            return;
        }
        try {
            target.onResult(result);
        } catch (RuntimeException ignored) {
        }
    }

    @VisibleForTesting
    ThreadPoolExecutor executorForTest() {
        return executor;
    }

    @VisibleForTesting
    void setBeforeCallbackHookForTest(Runnable hook) {
        this.beforeCallbackHookForTest = hook;
    }
}