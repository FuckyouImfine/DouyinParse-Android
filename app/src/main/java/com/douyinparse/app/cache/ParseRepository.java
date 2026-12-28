package com.douyinparse.app.cache;

import android.content.Context;
import android.database.sqlite.SQLiteException;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 解析结果仓库：
 * - loadCached：历史点击/页面恢复/进程重启恢复，纯本地只读，禁止任何联网行为；
 * - submit：用户主动提交链接，先查缓存，未命中才执行安全重定向与 SingleFlight 解析；
 * - refresh：用户主动点击「刷新解析」，绕过新鲜度检查并复用 SingleFlight，失败保留旧缓存；
 * - 任何 TTL 到期、媒体 URL 过期、页面恢复都不会自动重新请求平台。
 */
public final class ParseRepository {

    private static final String TAG = "ParseRepository";

    public interface Listener {
        void onOutcome(ParseOutcome outcome);
    }

    /** 单次 submit()/refresh() 的请求标识：requestKey 用于复用 Flight，requestToken 用于精确取消。 */
    public static final class RequestId {
        public final String requestKey;
        public final String requestToken;

        RequestId(String requestKey, String requestToken) {
            this.requestKey = requestKey;
            this.requestToken = requestToken;
        }
    }

    public interface Dispatcher {
        void dispatch(Runnable action);
    }

    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    public interface Clock {
        long now();
    }

    public static final class RetryConfig {
        public final int maxAttempts;
        public final long baseBackoffMs;
        public final long maxBackoffMs;
        public final long maxRetryAfterWaitMs;
        public final long parseTimeoutMs;

        public RetryConfig(int maxAttempts, long baseBackoffMs, long maxBackoffMs,
                           long maxRetryAfterWaitMs, long parseTimeoutMs) {
            this.maxAttempts = Math.max(1, maxAttempts);
            this.baseBackoffMs = Math.max(0L, baseBackoffMs);
            this.maxBackoffMs = Math.max(0L, maxBackoffMs);
            this.maxRetryAfterWaitMs = Math.max(0L, maxRetryAfterWaitMs);
            this.parseTimeoutMs = Math.max(1L, parseTimeoutMs);
        }

        public static RetryConfig defaults() {
            return new RetryConfig(3, 1000L, 8000L, 30000L, 60000L);
        }
    }

    /** 测试专用故障注入点；生产构造传入 null，不改变正常运行路径。 */
    static final class TestHooks {
        Runnable afterCommitBeforePrepare;
        Runnable afterPrepareComplete;
        Runnable beforeFinishControl;
        Runnable afterSecondCacheCheck;
    }

    private interface MainHolder {
        Dispatcher INSTANCE = new Dispatcher() {
            private final Handler handler = new Handler(Looper.getMainLooper());

            @Override
            public void dispatch(Runnable action) {
                handler.post(action);
            }
        };
    }

    private static final Dispatcher DIRECT = Runnable::run;
    private static final Sleeper THREAD_SLEEPER = Thread::sleep;
    private static final Clock SYSTEM_CLOCK = System::currentTimeMillis;

    private final ParseCacheStore store;
    private final ParserEngine engine;
    private final Dispatcher dispatcher;
    private final Sleeper sleeper;
    private final Clock clock;
    private final RetryConfig retryConfig;
    private final TestHooks testHooks;
    private final ParseSingleFlight<FlightResult> singleFlight = new ParseSingleFlight<>();
    private final ExecutorService parseQueue;
    private final Map<String, ParseTaskControl> controls = new LinkedHashMap<>();
    private final AtomicReference<ParseTaskControl> activeControl = new AtomicReference<>();
    private final Object requestLock = new Object();
    private final Map<String, List<RequestHandle>> requests = new LinkedHashMap<>();
    private final AtomicLong requestSequence = new AtomicLong();

    private final Object l1Lock = new Object();
    private final LinkedHashMap<String, ParseCacheEntry> l1 =
            new LinkedHashMap<>(16, 0.75f, true);
    private final LinkedHashMap<String, String> l1Aliases =
            new LinkedHashMap<>(64, 0.75f, true);

    private static final int L1_ALIAS_MAX = 64;

    public ParseRepository(Context context, ParserEngine engine) {
        this(new ParseCacheStore(context), engine, MainHolder.INSTANCE, THREAD_SLEEPER,
                SYSTEM_CLOCK, RetryConfig.defaults());
    }

    public ParseRepository(ParseCacheStore store, ParserEngine engine, Dispatcher dispatcher,
                           Sleeper sleeper, Clock clock, RetryConfig retryConfig) {
        this(store, engine, dispatcher, sleeper, clock, retryConfig, null);
    }

    ParseRepository(ParseCacheStore store, ParserEngine engine, Dispatcher dispatcher,
                    Sleeper sleeper, Clock clock, RetryConfig retryConfig, TestHooks testHooks) {
        this.store = store;
        this.engine = engine;
        this.dispatcher = dispatcher == null ? DIRECT : dispatcher;
        this.sleeper = sleeper == null ? THREAD_SLEEPER : sleeper;
        this.clock = clock == null ? SYSTEM_CLOCK : clock;
        this.retryConfig = retryConfig == null ? RetryConfig.defaults() : retryConfig;
        this.testHooks = testHooks;
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "parse-cache-repository");
            thread.setDaemon(true);
            return thread;
        };
        this.parseQueue = Executors.newSingleThreadExecutor(factory);
    }

    // ---------- 只读入口：历史点击 / 页面与 Activity 恢复 / 应用重启恢复 ----------

    /**
     * 纯本地读取：不发起任何网络请求（包括短链重定向）。命中（含 7 天过期但未到 30 天）返回缓存；
     * 未命中只提示用户主动点击解析。
     */
    public ParseOutcome loadCached(CharSequence input) {
        long now = clock.now();
        PlatformRouteResult route = engine.inspect(input);
        if (route == null || !route.isSuccess()) {
            return ParseOutcome.error(route == null ? "INVALID_URL" : route.errorCode(),
                    route == null ? "链接格式不正确" : route.message, "ROUTE_ERROR",
                    "", 0, 0L, false, false, false, null, now);
        }
        ParseCacheEntry entry = findLocal(route, now);
        if (entry != null) {
            return ParseOutcome.cacheHit(entry, now);
        }
        return ParseOutcome.localMiss("未找到本地解析结果，请点击解析按钮");
    }

    // ---------- 用户主动提交 ----------

    public void submit(CharSequence input, Listener listener) {
        submitWithRequestId(input, listener);
    }

    /**
     * 与 submit 行为一致，但为本次调用分配独立 RequestId，供页面/调用方精确取消，不影响同 key 其他请求。
     * 校验失败、缓存命中或参数不可用时返回 null（对应 Outcome 仍照常投递）。
     */
    public RequestId submitWithRequestId(CharSequence input, Listener listener) {
        long now = clock.now();
        PlatformRouteResult route = engine.inspect(input);
        if (route == null || !route.isSuccess()) {
            dispatchError(route == null ? "INVALID_URL" : route.errorCode(),
                    route == null ? "链接格式不正确" : route.message, "ROUTE_ERROR",
                    "", 0, 0L, false, false, false, null, now, listener);
            return null;
        }
        ParseCacheEntry cached = findLocal(route, now);
        if (cached != null) {
            dispatchOutcome(ParseOutcome.cacheHit(cached, now), listener);
            return null;
        }
        ParseLinkIdentity identity = LinkIdentityResolver.fromRoute(route);
        final String requestKey = identity.hasWorkId()
                ? identity.cacheKey
                : "url:" + route.platform.id + ":" + identity.normalizedUrl;
        final String requestToken = nextRequestToken();
        RequestHandle handle = new RequestHandle(requestKey, requestToken, listener, null, false);
        registerRequest(handle);
        dispatchOutcome(ParseOutcome.loading(false, requestKey), listener);
        if (handle.preStartCancelled) {
            return new RequestId(requestKey, requestToken);
        }
        startRequest(handle,
                (join, control) -> runSubmitOwner(join, control, route, requestKey));
        return new RequestId(requestKey, requestToken);
    }

    private String nextRequestToken() {
        return "req-" + requestSequence.incrementAndGet();
    }

    private void runSubmitOwner(ParseSingleFlight.Join<FlightResult> join, ParseTaskControl control,
                                PlatformRouteResult initialRoute, String requestKey) {
        if (isCancelled(control, join.flight)) {
            complete(join, FlightResult.failure(cancelledFailure(initialRoute.platform)));
            return;
        }
        // 出队执行前二次复查：请求在队列等待期间缓存可能已被其他请求写入。
        if (completeFromSecondCache(join, control, initialRoute)) {
            return;
        }
        PlatformRouteResult targetRoute = initialRoute;
        RequestDeadline kuaishouDeadline = ensureKuaishouDeadline(control, initialRoute.platform);
        if (PlatformDetector.requiresRedirectVerification(initialRoute)) {
            if (kuaishouDeadline != null && !kuaishouDeadline.ensureActive()) {
                complete(join, FlightResult.failure(deadlineFailure(initialRoute.platform,
                        kuaishouDeadline)));
                return;
            }
            PlatformRouteResult resolved = kuaishouDeadline != null
                    ? engine.resolveRedirect(initialRoute, kuaishouDeadline)
                    : engine.resolveRedirect(initialRoute);
            if (isCancelled(control, join.flight)) {
                complete(join, FlightResult.failure(cancelledFailure(initialRoute.platform)));
                return;
            }
            if (resolved == null || !resolved.isSuccess()) {
                if (initialRoute.platform == PlatformType.KUAISHOU && resolved != null
                        && resolved.error == PlatformRouteResult.Error.REDIRECT_TIMEOUT) {
                    complete(join, FlightResult.failure(ParserResult.failureWithMeta(
                            initialRoute.platform, "PARSE_TIMEOUT", "解析超时，请稍后重试",
                            0, "", false, false, "TIMEOUT")));
                    return;
                }
                ParserResult failure = resolved == null
                        ? ParserResult.failure(initialRoute.platform, "REDIRECT_FAILED",
                        "短链接重定向失败")
                        : ParserResult.failureWithMeta(resolved.platform, resolved.errorCode(),
                        resolved.message, 0, "", false, false, "REDIRECT_ERROR");
                complete(join, FlightResult.failure(failure));
                return;
            }
            targetRoute = resolved;
            if (completeFromSecondCache(join, control, targetRoute)) {
                return;
            }
        }
        ParseLinkIdentity resolvedIdentity = LinkIdentityResolver.fromRoute(targetRoute);
        String workKey = resolvedIdentity.hasWorkId() ? resolvedIdentity.cacheKey : "";
        if (!workKey.isEmpty() && !workKey.equals(join.flight.key)) {
            final PlatformRouteResult finalRoute = targetRoute;
            final ParseSingleFlight.Flight<FlightResult> parentFlight = join.flight;
            boolean cancelled;
            ParseSingleFlight.Join<FlightResult> rejectedChildJoin = null;
            FlightResult childRejection = null;
            synchronized (control.gate) {
                cancelled = control.finished || isCancelled(control, parentFlight);
                if (!cancelled) {
                    FlightStart childStart = startOwnedFlight(workKey,
                            workValue -> complete(parentFlight, workValue),
                            (workJoin, workControl) ->
                                    runParseFlowWithCacheCheck(workJoin, workControl, finalRoute, workKey),
                            false, kuaishouDeadline);
                    if (!control.finished) {
                        control.childKey = workKey;
                        control.childJoin = childStart.join;
                    }
                    if (childStart.rejection != null) {
                        rejectedChildJoin = childStart.join;
                        childRejection = childStart.rejection;
                    }
                }
            }
            // 队列拒绝不得在持有父 control.gate 时同步完成/通知，统一在退出 gate 后执行。
            if (childRejection != null) {
                complete(rejectedChildJoin, childRejection);
            }
            if (cancelled) {
                complete(join, FlightResult.failure(cancelledFailure(finalRoute.platform)));
            }
            return;
        }
        runParseFlow(join, control, targetRoute, requestKey);
    }

    // ---------- 用户主动刷新解析 ----------

    public void refresh(String activeCacheKey, Listener listener) {
        refreshWithRequestId(activeCacheKey, listener);
    }

    public RequestId refreshWithRequestId(String activeCacheKey, Listener listener) {
        long now = clock.now();
        ParseCacheEntry active = activeCacheKey == null || activeCacheKey.isEmpty()
                ? null : findEntryByKey(activeCacheKey, now);
        return refreshWithRequestId(active, listener);
    }

    /**
     * 使用当前展示缓存条目的 originalUrl / normalizedUrl / resolvedUrl 刷新，不依赖输入框；
     * 绕过新鲜度检查但复用 SingleFlight；失败保留旧缓存，不删除任何作品元数据。
     */
    public void refresh(ParseCacheEntry activeEntry, Listener listener) {
        refreshWithRequestId(activeEntry, listener);
    }

    public RequestId refreshWithRequestId(ParseCacheEntry activeEntry, Listener listener) {
        long now = clock.now();
        if (activeEntry == null || activeEntry.cacheKey == null
                || activeEntry.cacheKey.trim().isEmpty()) {
            dispatchError("NO_ACTIVE_CACHE", "没有可刷新的本地解析结果，请重新提交链接",
                    "REFRESH_UNAVAILABLE", "", 0, 0L, false, false, false, null, now, listener);
            return null;
        }
        PlatformRouteResult route = resolveRefreshRoute(activeEntry);
        if (route == null) {
            dispatchError("REFRESH_LINK_MISSING", "缺少可刷新的原始链接，请重新提交链接",
                    "REFRESH_UNAVAILABLE", activeEntry.cacheKey, 0, 0L, false, false, false,
                    activeEntry, now, listener);
            return null;
        }
        String key = activeEntry.cacheKey;
        String requestToken = nextRequestToken();
        RequestHandle handle = new RequestHandle(key, requestToken, listener, activeEntry, true);
        registerRequest(handle);
        dispatchOutcome(ParseOutcome.loading(true, key), listener);
        if (handle.preStartCancelled) {
            return new RequestId(key, requestToken);
        }
        startRequest(handle,
                (join, control) -> runRefreshOwner(join, control, activeEntry, route));
        return new RequestId(key, requestToken);
    }

    private void runRefreshOwner(ParseSingleFlight.Join<FlightResult> join, ParseTaskControl control,
                                 ParseCacheEntry activeEntry, PlatformRouteResult route) {
        if (isCancelled(control, join.flight)) {
            complete(join, FlightResult.failure(cancelledFailure(activeEntry.platform)));
            return;
        }
        PlatformRouteResult targetRoute = route;
        RequestDeadline kuaishouDeadline = ensureKuaishouDeadline(control, route.platform);
        if (PlatformDetector.requiresRedirectVerification(route)) {
            if (kuaishouDeadline != null && !kuaishouDeadline.ensureActive()) {
                complete(join, FlightResult.failure(deadlineFailure(activeEntry.platform,
                        kuaishouDeadline)));
                return;
            }
            PlatformRouteResult resolved = kuaishouDeadline != null
                    ? engine.resolveRedirect(route, kuaishouDeadline)
                    : engine.resolveRedirect(route);
            if (isCancelled(control, join.flight)) {
                complete(join, FlightResult.failure(cancelledFailure(activeEntry.platform)));
                return;
            }
            if (resolved == null || !resolved.isSuccess()) {
                if (route.platform == PlatformType.KUAISHOU && resolved != null
                        && resolved.error == PlatformRouteResult.Error.REDIRECT_TIMEOUT) {
                    complete(join, FlightResult.failure(ParserResult.failureWithMeta(
                            activeEntry.platform, "PARSE_TIMEOUT", "解析超时，请稍后重试",
                            0, "", false, false, "TIMEOUT")));
                    return;
                }
                ParserResult failure = resolved == null
                        ? ParserResult.failure(activeEntry.platform, "REDIRECT_FAILED",
                        "短链接重定向失败")
                        : ParserResult.failureWithMeta(resolved.platform, resolved.errorCode(),
                        resolved.message, 0, "", false, false, "REDIRECT_ERROR");
                complete(join, FlightResult.failure(failure));
                return;
            }
            targetRoute = resolved;
        }
        if (targetRoute.platform != activeEntry.platform) {
            complete(join, FlightResult.failure(ParserResult.failureWithMeta(
                    activeEntry.platform, "REFRESH_PLATFORM_MISMATCH", "缓存平台与刷新链接不一致",
                    0, "", false, false, "REFRESH_UNAVAILABLE")));
            return;
        }
        runParseFlow(join, control, targetRoute, activeEntry.cacheKey);
    }

    private PlatformRouteResult resolveRefreshRoute(ParseCacheEntry entry) {
        String[] candidates = new String[]{entry.resolvedUrl, entry.normalizedUrl, entry.originalUrl};
        PlatformRouteResult shortFallback = null;
        for (String candidate : candidates) {
            if (candidate == null || candidate.trim().isEmpty()) {
                continue;
            }
            PlatformRouteResult route = PlatformDetector.detectDirect(candidate.trim());
            if (!route.isSuccess() || route.platform != entry.platform) {
                continue;
            }
            if (!PlatformDetector.requiresRedirectVerification(route)) {
                return route;
            }
            if (shortFallback == null) {
                shortFallback = route;
            }
        }
        return shortFallback;
    }

    // ---------- 解析执行、重试、SingleFlight 完成 ----------

    /**
     * 子 Work Flight 在队列中出队执行前的二次缓存复查入口。
     * refresh 路径不经过此方法，保持强制刷新语义。
     */
    private void runParseFlowWithCacheCheck(ParseSingleFlight.Join<FlightResult> join,
                                            ParseTaskControl control,
                                            PlatformRouteResult route, String requestKey) {
        if (completeFromSecondCache(join, control, route)) {
            return;
        }
        runParseFlow(join, control, route, requestKey);
    }

    /**
     * 解析任务真正出队执行前的二次缓存复查：复用与首次提交相同的 L1 -> L2 查找与有效性判定。
     * 命中时直接以缓存结果完成当前 Flight，不调用底层网络解析；未命中返回 false 继续原流程。
     */
    private boolean completeFromSecondCache(ParseSingleFlight.Join<FlightResult> join,
                                            ParseTaskControl control,
                                            PlatformRouteResult route) {
        if (isCancelled(control, join.flight)) {
            complete(join, FlightResult.failure(cancelledFailure(route.platform)));
            return true;
        }
        ParseCacheEntry hit = findLocal(route, clock.now());
        if (hit == null) {
            return false;
        }
        if (testHooks != null && testHooks.afterSecondCacheCheck != null) {
            testHooks.afterSecondCacheCheck.run();
        }
        if (isCancelled(control, join.flight)) {
            complete(join, FlightResult.failure(cancelledFailure(route.platform)));
            return true;
        }
        FlightResult cacheValue = FlightResult.cache(hit);
        ParseSingleFlight.CacheDecision<FlightResult> decision;
        if (control != null) {
            synchronized (control.gate) {
                decision = singleFlight.prepareCompleteFromCache(join.flight, cacheValue);
                if (decision.isCompleted()) {
                    finishControlLocked(control, join.flight);
                }
            }
        } else {
            decision = singleFlight.prepareCompleteFromCache(join.flight, cacheValue);
        }
        // 存在有效 refresh Registration：拒绝缓存短路，继续原有网络解析流程。
        if (decision.mustContinueParse()) {
            return false;
        }
        if (decision.isCompleted()) {
            // 监听者通知必须在 control.gate 与 SingleFlight 锁释放后执行。
            decision.completion().notifyListeners(cacheValue);
        }
        return true;
    }

    private void runParseFlow(ParseSingleFlight.Join<FlightResult> join, ParseTaskControl control,
                              PlatformRouteResult route, String requestKey) {
        ParserResult finalFailure = null;
        RequestDeadline kuaishouDeadline = ensureKuaishouDeadline(control, route.platform);
        // 快手请求只允许共享同一个 15 秒 RequestDeadline；外层只等待该预算，不执行通用重试/退避。
        int maxAttempts = route.platform == PlatformType.KUAISHOU
                ? 1 : retryConfig.maxAttempts;
        long parseTimeoutMs = route.platform == PlatformType.KUAISHOU
                ? RequestDeadline.DEFAULT_TIMEOUT_MS : retryConfig.parseTimeoutMs;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            if (isCancelled(control, join.flight)) {
                complete(join, FlightResult.failure(cancelledFailure(route.platform)));
                return;
            }
            if (kuaishouDeadline != null && !kuaishouDeadline.ensureActive()) {
                complete(join, FlightResult.failure(deadlineFailure(route.platform,
                        kuaishouDeadline)));
                return;
            }
            activeControl.set(control);
            ParserResult result;
            try {
                if (isCancelled(control, join.flight)) {
                    engine.cancel();
                    complete(join, FlightResult.failure(cancelledFailure(route.platform)));
                    return;
                }
                result = kuaishouDeadline != null
                        ? engine.parseBlocking(route, kuaishouDeadline.timeoutMillis(),
                        control.cancelled, kuaishouDeadline)
                        : engine.parseBlocking(route, parseTimeoutMs, control.cancelled);
            } catch (RuntimeException e) {
                result = ParserResult.failureWithMeta(route.platform, "PARSE_EXCEPTION",
                        messageOf(e), 0, "", false, false, "UNKNOWN");
            } finally {
                activeControl.compareAndSet(control, null);
            }
            if (result == null) {
                result = ParserResult.failureWithMeta(route.platform, "PARSE_EMPTY_RESULT",
                        "解析器未返回结果", 0, "", false, false, "UNKNOWN");
            }
            if (isCancelled(control, join.flight)) {
                complete(join, FlightResult.failure(cancelledFailure(route.platform)));
                return;
            }
            if (result.success) {
                if (result.platformType != route.platform) {
                    finalFailure = ParserResult.failureWithMeta(route.platform,
                            "PARSE_PLATFORM_MISMATCH", "解析结果平台与链接不一致", 0, "",
                            false, false, "INVALID_RESULT");
                    break;
                }
                if (saveAndCompleteSuccess(result, route, clock.now(), join, control)) {
                    return;
                }
                finalFailure = ParserResult.failureWithMeta(route.platform, "CACHE_RESULT_INVALID",
                        "解析结果不完整，未写入缓存", result.httpStatus, result.retryAfter,
                        result.rateLimited, result.cookieInvalid, "INVALID_RESULT");
                break;
            }
            finalFailure = result;
            if (attempt >= maxAttempts || !isRetryable(result)) {
                break;
            }
            long delay = retryDelay(attempt, result);
            if (delay < 0L) {
                break;
            }
            if (isCancelled(control, join.flight)) {
                complete(join, FlightResult.failure(cancelledFailure(route.platform)));
                return;
            }
            if (delay > 0L) {
                try {
                    sleeper.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    complete(join, FlightResult.failure(cancelledFailure(route.platform)));
                    return;
                }
                if (isCancelled(control, join.flight)) {
                    complete(join, FlightResult.failure(cancelledFailure(route.platform)));
                    return;
                }
            }
        }
        complete(join, FlightResult.failure(finalFailure == null
                ? ParserResult.failure(route.platform, "PARSE_FAILED", "解析失败") : finalFailure));
    }

    private boolean isRetryable(ParserResult result) {
        String category = result.errorCategory == null ? "" : result.errorCategory;
        if ("ACCESS_RESTRICTED".equals(category) || result.cookieInvalid
                || "COOKIE_INVALID".equals(category)) {
            return false;
        }
        if (result.rateLimited || "RATE_LIMITED".equals(category)) {
            return true;
        }
        if ("NETWORK".equals(category) || result.httpStatus == 408
                || result.httpStatus >= 500) {
            return true;
        }
        return false;
    }

    private long retryDelay(int attempt, ParserResult result) {
        long backoff = retryConfig.baseBackoffMs;
        for (int i = 1; i < attempt; i++) {
            if (backoff <= 0L || backoff >= retryConfig.maxBackoffMs) {
                backoff = retryConfig.maxBackoffMs;
                break;
            }
            backoff = Math.min(retryConfig.maxBackoffMs, backoff * 2L);
        }
        backoff = Math.min(retryConfig.maxBackoffMs, backoff);
        long delay = Math.max(backoff, result.retryAfterMillis);
        if (result.rateLimited && result.retryAfterMillis > retryConfig.maxRetryAfterWaitMs) {
            return -1L;
        }
        if (delay > retryConfig.maxRetryAfterWaitMs) {
            return -1L;
        }
        return Math.max(0L, delay);
    }

    private boolean saveAndCompleteSuccess(ParserResult result, PlatformRouteResult route, long now,
                                           ParseSingleFlight.Join<FlightResult> join,
                                           ParseTaskControl control) {
        UnifiedParseResult data = result.data;
        PlatformType platform = result.platformType;
        String workId = LinkIdentityResolver.authoritativeWorkId(platform, data);
        if (workId == null || workId.trim().isEmpty()) {
            return false;
        }
        ParseCacheEntry entry = new ParseCacheEntry();
        entry.platform = platform;
        entry.workId = workId.trim();
        entry.cacheKey = ParseLinkIdentity.keyFor(platform, entry.workId);
        entry.schemaVersion = ParseCachePolicy.SCHEMA_VERSION;
        entry.dataVersion = ParseCachePolicy.DATA_VERSION;
        entry.originalUrl = route.originalUrl == null || route.originalUrl.trim().isEmpty()
                ? route.normalizedUrl : route.originalUrl;
        entry.normalizedUrl = LinkIdentityResolver.normalizeAlias(route.normalizedUrl);
        entry.resolvedUrl = route.normalizedUrl;
        entry.resolvedHost = route.host == null ? "" : route.host;
        entry.redirectCount = route.redirectCount;
        entry.fetchedAt = now;
        entry.expiresAt = now + ParseCachePolicy.CACHE_TTL_MS;
        entry.mediaUrlExpiresAt = MediaUrlExpiry.earliestExpiry(data);
        entry.status = ParseCachePolicy.STATUS_SUCCESS;
        entry.lastAccessAt = now;
        entry.lastErrorCode = "";
        entry.lastErrorMessage = "";
        entry.result = data;
        if (!ParseCacheValidator.isValid(entry)) {
            return false;
        }
        List<String> aliases = aliasesFor(entry, data, route);
        final ParseSingleFlight.Flight<FlightResult> flight = join.flight;
        final FlightResult successValue = FlightResult.success(entry);
        final AtomicReference<ParseSingleFlight.Completion<FlightResult>> completionRef =
                new AtomicReference<>();
        ParseCacheStore.PutResult putResult;
        try {
            putResult = store.putWithResult(entry, aliases, now,
                    () -> isCancelled(control, flight), control.gate,
                    () -> runPostCommitCompletionLocked(control, flight, successValue, completionRef));
        } catch (SQLiteException e) {
            Log.w(TAG, "persist cache failed", e);
            putResult = ParseCacheStore.PutResult.notCommitted();
        }
        if (putResult.isCommitted()) {
            if (putResult.afterCommitFailure() != null) {
                Log.w(TAG, "post-commit completion failed; recovering key=" + entry.cacheKey,
                        putResult.afterCommitFailure());
            }
            ParseSingleFlight.Completion<FlightResult> completion = completionRef.get();
            synchronized (control.gate) {
                if (completion == null || !completion.isCompleted()) {
                    completion = singleFlight.preparedCompletion(flight);
                    if (!completion.isCompleted()) {
                        completion = singleFlight.prepareComplete(flight, successValue);
                    }
                    if (completion.isCompleted()) {
                        completionRef.set(completion);
                    }
                }
                if (completion.isCompleted()) {
                    // 幂等最终清理：即使 afterCommitLocked 在清理前抛异常，也不能留下 Control 残留。
                    finishControlLocked(control, flight);
                }
            }
            if (completion == null || !completion.isCompleted()) {
                throw new IllegalStateException("committed cache has no completion for key="
                        + entry.cacheKey, putResult.afterCommitFailure());
            }
            putL1(entry, aliases);
            // 监听者回调必须在 store monitor / commitLock / control.gate 全部释放后执行。
            completion.notifyListeners(successValue);
            return true;
        }

        ParseSingleFlight.Completion<FlightResult> completion = completionRef.get();
        if (completion == null) {
            synchronized (control.gate) {
                if (isCancelled(control, flight)) {
                    return true;
                }
                completion = singleFlight.prepareComplete(flight, successValue);
                completionRef.set(completion);
                if (completion.isCompleted()) {
                    Throwable cleanupFailure = finishControlWithRecoveryLocked(control, flight);
                    if (cleanupFailure != null) {
                        Log.w(TAG, "control finish recovered after fallback key=" + entry.cacheKey,
                                cleanupFailure);
                    }
                }
            }
        }
        if (!completion.isCompleted()) {
            return true;
        }
        Log.w(TAG, "cache not persisted key=" + entry.cacheKey
                + " size=" + entry.payloadSize);
        putL1(entry, aliases);
        completion.notifyListeners(successValue);
        return true;
    }

    /**
     * SQLite 事务提交成功后、仍持有 control.gate 时执行的完成状态迁移。
     * 任何阶段抛出的 RuntimeException/Error 都在完成可恢复清理后返回给 store 记录，
     * 不得让已提交事务被当作失败，也不得让 Flight 已完成而 Control 残留。
     */
    private void runPostCommitCompletionLocked(
            ParseTaskControl control,
            ParseSingleFlight.Flight<FlightResult> flight,
            FlightResult successValue,
            AtomicReference<ParseSingleFlight.Completion<FlightResult>> completionRef) {
        // 提交已经成功：后续取消必须失败，绝不能让 L2 成功缓存被伪装成 PARSE_CANCELLED。
        control.committed = true;
        Throwable failure = null;
        if (testHooks != null && testHooks.afterCommitBeforePrepare != null) {
            try {
                testHooks.afterCommitBeforePrepare.run();
            } catch (Throwable t) {
                failure = mergeFailure(failure, t);
            }
        }
        ParseSingleFlight.Completion<FlightResult> completion = null;
        try {
            completion = singleFlight.prepareComplete(flight, successValue);
        } catch (Throwable t) {
            failure = mergeFailure(failure, t);
        }
        if (completion != null) {
            completionRef.set(completion);
        } else {
            completion = singleFlight.preparedCompletion(flight);
            if (completion.isCompleted()) {
                completionRef.set(completion);
            }
        }
        if (testHooks != null && testHooks.afterPrepareComplete != null) {
            try {
                testHooks.afterPrepareComplete.run();
            } catch (Throwable t) {
                failure = mergeFailure(failure, t);
            }
        }
        if (completion != null && completion.isCompleted()) {
            Throwable cleanupFailure = finishControlWithRecoveryLocked(control, flight);
            failure = mergeFailure(failure, cleanupFailure);
        } else {
            // 防御性恢复：prepareComplete 未成功完成时，在仍持有 control.gate 的窗口内再尝试一次。
            try {
                completion = singleFlight.prepareComplete(flight, successValue);
                if (completion.isCompleted()) {
                    completionRef.set(completion);
                    Throwable cleanupFailure = finishControlWithRecoveryLocked(control, flight);
                    failure = mergeFailure(failure, cleanupFailure);
                }
            } catch (Throwable t) {
                failure = mergeFailure(failure, t);
            }
        }
        if (failure != null) {
            rethrowUnchecked(failure);
        }
    }

    private Throwable finishControlWithRecoveryLocked(ParseTaskControl control,
                                                      ParseSingleFlight.Flight<FlightResult> flight) {
        Throwable failure = null;
        try {
            if (testHooks != null && testHooks.beforeFinishControl != null) {
                testHooks.beforeFinishControl.run();
            }
            finishControlLocked(control, flight);
        } catch (Throwable t) {
            failure = t;
            // 恢复路径不经过故障注入，直接执行幂等清理，避免 Control 永久残留。
            finishControlLocked(control, flight);
        }
        return failure;
    }

    private static Throwable mergeFailure(Throwable first, Throwable next) {
        if (next == null) {
            return first;
        }
        if (first == null) {
            return next;
        }
        if (first != next) {
            first.addSuppressed(next);
        }
        return first;
    }

    private static void rethrowUnchecked(Throwable failure) {
        if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        throw new RuntimeException(failure);
    }

    private List<String> aliasesFor(ParseCacheEntry entry, UnifiedParseResult data,
                                    PlatformRouteResult route) {
        List<String> aliases = new ArrayList<>();
        addAlias(aliases, entry.originalUrl);
        addAlias(aliases, entry.normalizedUrl);
        addAlias(aliases, entry.resolvedUrl);
        if (route != null) {
            addAlias(aliases, route.originalUrl);
            addAlias(aliases, route.normalizedUrl);
        }
        if (data != null) {
            addAlias(aliases, data.originalUrl);
            addAlias(aliases, data.resolvedUrl);
            if (data.platformType == PlatformType.DOUYIN && data.douyinAweme != null) {
                addAlias(aliases, data.douyinAweme.pageUrl());
            } else if (data.platformType == PlatformType.XHS && data.xhsData != null) {
                addAlias(aliases, data.xhsData.sourceUrl);
            } else if (data.platformType == PlatformType.KUAISHOU && data.kuaishouData != null) {
                addAlias(aliases, data.kuaishouData.sourceUrl);
                addAlias(aliases, data.kuaishouData.resolvedUrl);
                addAlias(aliases, data.kuaishouData.canonicalUrl);
            }
        }
        return aliases;
    }

    private static void addAlias(List<String> aliases, String url) {
        if (url == null) {
            return;
        }
        String normalized = LinkIdentityResolver.normalizeAlias(url);
        if (!normalized.isEmpty() && !aliases.contains(normalized)) {
            aliases.add(normalized);
        }
    }

    private FlightStart startOwnedFlight(
            String key,
            ParseSingleFlight.Listener<FlightResult> listener,
            FlightRunner runner,
            boolean forceRefresh) {
        return startOwnedFlight(key, listener, runner, forceRefresh, null);
    }

    private FlightStart startOwnedFlight(
            String key,
            ParseSingleFlight.Listener<FlightResult> listener,
            FlightRunner runner,
            boolean forceRefresh,
            RequestDeadline inheritedDeadline) {
        final String flightKey = key == null ? "" : key;
        ParseSingleFlight.Join<FlightResult> join =
                singleFlight.join(flightKey, listener, forceRefresh);
        if (!join.owner) {
            return new FlightStart(join, null);
        }
        final ParseTaskControl control = new ParseTaskControl(flightKey, join.flight);
        control.deadline = inheritedDeadline;
        synchronized (controls) {
            controls.put(flightKey, control);
        }
        FlightResult rejection = null;
        try {
            parseQueue.execute(() -> {
                try {
                    runner.run(join, control);
                } catch (Throwable t) {
                    Log.w(TAG, "flight failed", t);
                    complete(join, FlightResult.failure(ParserResult.failureWithMeta(
                            PlatformType.UNKNOWN, "PARSE_INTERNAL", messageOf(t), 0, "",
                            false, false, "UNKNOWN")));
                }
            });
        } catch (RejectedExecutionException e) {
            rejection = FlightResult.failure(ParserResult.failureWithMeta(
                    PlatformType.UNKNOWN, "REPOSITORY_CLOSED", "解析服务已关闭", 0, "",
                    false, false, "UNKNOWN"));
        }
        // 不在调用方锁内同步 complete；由调用方退出 handle/父 gate 后统一执行。
        return new FlightStart(join, rejection);
    }

    private void startRequest(RequestHandle handle, FlightRunner runner) {
        ParseSingleFlight.Join<FlightResult> join;
        FlightResult rejection;
        synchronized (handle) {
            if (handle.preStartCancelled) {
                return;
            }
            FlightStart start = startOwnedFlight(handle.requestKey,
                    value -> completeHandle(handle, value), runner, handle.refreshed);
            join = start.join;
            rejection = start.rejection;
            handle.join = join;
        }
        // 用户回调必须在 RequestHandle 锁释放之后执行，即使使用同步 DIRECT Dispatcher。
        if (rejection != null) {
            complete(join, rejection);
        }
    }

    private void registerRequest(RequestHandle handle) {
        synchronized (requestLock) {
            List<RequestHandle> list = requests.get(handle.requestKey);
            if (list == null) {
                list = new ArrayList<>();
                requests.put(handle.requestKey, list);
            }
            list.add(handle);
        }
    }

    private void unregisterRequest(RequestHandle handle) {
        synchronized (requestLock) {
            List<RequestHandle> list = requests.get(handle.requestKey);
            if (list == null) {
                return;
            }
            list.remove(handle);
            if (list.isEmpty()) {
                requests.remove(handle.requestKey);
            }
        }
    }

    private List<RequestHandle> removeRequestHandles(String key) {
        synchronized (requestLock) {
            List<RequestHandle> list = requests.remove(key);
            return list == null ? Collections.<RequestHandle>emptyList() : list;
        }
    }

    private RequestHandle removeRequestHandle(String key, String requestToken) {
        synchronized (requestLock) {
            List<RequestHandle> list = requests.get(key);
            if (list == null || list.isEmpty()) {
                return null;
            }
            for (int i = 0; i < list.size(); i++) {
                RequestHandle handle = list.get(i);
                if (handle.requestToken.equals(requestToken)) {
                    list.remove(i);
                    if (list.isEmpty()) {
                        requests.remove(key);
                    }
                    return handle;
                }
            }
            return null;
        }
    }

    private void completeHandle(RequestHandle handle, FlightResult value) {
        if (!handle.finished.compareAndSet(false, true)) {
            return;
        }
        unregisterRequest(handle);
        deliverFlight(value, handle.listener, handle.fallback, handle.refreshed,
                handle.requestKey);
    }

    private void complete(ParseSingleFlight.Join<FlightResult> join, FlightResult value) {
        completeFlight(join.flight, value);
    }

    private void complete(ParseSingleFlight.Flight<FlightResult> flight, FlightResult value) {
        completeFlight(flight, value);
    }

    /**
     * 所有非落盘完成路径的统一入口：在 control.gate 内完成 Flight 与 Control 状态迁移，
     * 释放锁之后再通知监听者；取消路径也在同一 control.gate 内判定，两者严格线性化。
     */
    private void completeFlight(ParseSingleFlight.Flight<FlightResult> flight,
                                FlightResult value) {
        ParseTaskControl control = findControl(flight);
        ParseSingleFlight.Completion<FlightResult> completion;
        if (control != null) {
            synchronized (control.gate) {
                completion = singleFlight.prepareComplete(flight, value);
                if (completion.isCompleted()) {
                    finishControlLocked(control, flight);
                }
            }
        } else {
            completion = singleFlight.prepareComplete(flight, value);
        }
        if (completion.isCompleted()) {
            completion.notifyListeners(value);
        }
    }

    private static RequestDeadline ensureKuaishouDeadline(ParseTaskControl control,
                                                           PlatformType platform) {
        if (control == null || platform != PlatformType.KUAISHOU) {
            return null;
        }
        RequestDeadline existing = control.deadline;
        if (existing != null) {
            existing.armExpiryWatchdog();
            return existing;
        }
        synchronized (control.gate) {
            if (control.deadline == null) {
                RequestDeadline created = new RequestDeadline();
                created.armExpiryWatchdog();
                control.deadline = created;
            }
            return control.deadline;
        }
    }

    private static ParserResult deadlineFailure(PlatformType platform,
                                                RequestDeadline deadline) {
        if (deadline != null && deadline.isCancelled()) {
            return ParserResult.failureWithMeta(platform, "PARSE_CANCELLED", "解析已取消",
                    0, "", false, false, "CANCELLED");
        }
        return ParserResult.failureWithMeta(platform, "PARSE_TIMEOUT", "解析超时，请稍后重试",
                0, "", false, false, "TIMEOUT");
    }

    /** 调用方必须持有 control.gate。幂等：即使上次清理只完成一半也可安全重试。 */
    private void finishControlLocked(ParseTaskControl control,
                                     ParseSingleFlight.Flight<FlightResult> flight) {
        if (control == null || control.flight != flight) {
            return;
        }
        control.finished = true;
        control.childJoin = null;
        control.childKey = null;
        RequestDeadline deadline = control.deadline;
        control.deadline = null;
        synchronized (controls) {
            controls.remove(flight.key, control);
        }
        if (deadline != null) {
            deadline.close();
        }
    }

    /** 调用方必须持有 control.gate。 */
    private void markControlCanceledLocked(ParseTaskControl control) {
        if (control == null || control.finished) {
            return;
        }
        control.finished = true;
        control.cancelled.set(true);
        control.childJoin = null;
        control.childKey = null;
        synchronized (controls) {
            controls.remove(control.key, control);
        }
    }

    /**
     * 取消判定与锁顺序（固定为父 control.gate -> 子 control.gate -> SingleFlight -> controls）：
     * - 普通/直接 Flight 只需 control.gate；
     * - 父短链 Flight 必须先取得子 Work Flight 的 control.gate 检查子是否已完成提交，
     *   子已完成后取消直接返回 null（由子完成通知交付成功/失败），避免父取消抢在子落盘之后误报取消；
     * - 子未完成时在同一临界区内摘除父子依赖，只有子 Flight 也因此为空才取消子 Control。
     */
    private CancelPlan prepareCancelJoin(ParseSingleFlight.Join<FlightResult> join) {
        if (join == null) {
            return null;
        }
        ParseTaskControl control = findControl(join.flight);
        if (control == null) {
            ParseSingleFlight.CancelHandle<FlightResult> handle = singleFlight.prepareCancel(join);
            return handle == null ? null : new CancelPlan(handle, null, null);
        }
        synchronized (control.gate) {
            if (control.committed) {
                return null;
            }
            ParseSingleFlight.Join<FlightResult> childJoin = control.childJoin;
            if (childJoin != null) {
                ParseSingleFlight.Flight<FlightResult> childFlight = childJoin.flight;
                ParseTaskControl childControl = findControl(childFlight);
                if (childControl != null) {
                    synchronized (childControl.gate) {
                        if (childFlight.isFinished() || childControl.finished
                                || childControl.committed) {
                            return null;
                        }
                        return prepareCancelWithChildLocked(join, control, childJoin, childControl);
                    }
                }
                if (childFlight.isFinished()) {
                    return null;
                }
                return prepareCancelSimpleLocked(join, control);
            }
            return prepareCancelSimpleLocked(join, control);
        }
    }

    /** 调用方必须持有 control.gate。 */
    private CancelPlan prepareCancelSimpleLocked(ParseSingleFlight.Join<FlightResult> join,
                                                 ParseTaskControl control) {
        ParseSingleFlight.CancelHandle<FlightResult> handle = singleFlight.prepareCancel(join);
        if (handle == null) {
            return null;
        }
        if (!handle.flightEmpty) {
            return new CancelPlan(handle, null, null);
        }
        markControlCanceledLocked(control);
        return new CancelPlan(handle, control, null);
    }

    /** 调用方必须同时持有父 control.gate 与子 childControl.gate。 */
    private CancelPlan prepareCancelWithChildLocked(ParseSingleFlight.Join<FlightResult> join,
                                                    ParseTaskControl control,
                                                    ParseSingleFlight.Join<FlightResult> childJoin,
                                                    ParseTaskControl childControl) {
        ParseSingleFlight.CancelHandle<FlightResult> handle = singleFlight.prepareCancel(join);
        if (handle == null) {
            return null;
        }
        if (!handle.flightEmpty) {
            return new CancelPlan(handle, null, null);
        }
        ParseSingleFlight.CancelHandle<FlightResult> childHandle =
                singleFlight.prepareCancel(childJoin);
        ParseTaskControl childToCancel = null;
        if (childHandle != null && childHandle.flightEmpty
                && !childControl.finished && !childControl.committed) {
            markControlCanceledLocked(childControl);
            childToCancel = childControl;
        }
        markControlCanceledLocked(control);
        return new CancelPlan(handle, control, childToCancel);
    }

    private ParseTaskControl findControl(ParseSingleFlight.Flight<FlightResult> flight) {
        synchronized (controls) {
            ParseTaskControl control = controls.get(flight.key);
            return control != null && control.flight == flight ? control : null;
        }
    }

    // ---------- 结果投递 ----------

    private void deliverFlight(FlightResult value, Listener listener, ParseCacheEntry fallback,
                               boolean refreshed, String requestKey) {
        if (listener == null) {
            return;
        }
        long now = clock.now();
        ParseOutcome outcome;
        if (value == null) {
            outcome = ParseOutcome.error("PARSE_FAILED", "解析失败", "", requestKey,
                    0, 0L, false, false, false, fallback, now);
        } else if (value.fromCache && value.entry != null) {
            outcome = ParseOutcome.cacheHit(value.entry, now);
        } else if (value.entry != null) {
            outcome = ParseOutcome.success(value.entry, refreshed, now);
        } else {
            outcome = ParseOutcome.fromParserFailure(value.failure, fallback, requestKey, now);
        }
        dispatchOutcome(outcome, listener);
    }

    private void dispatchOutcome(ParseOutcome outcome, Listener listener) {
        if (listener == null) {
            return;
        }
        dispatcher.dispatch(() -> {
            try {
                listener.onOutcome(outcome);
            } catch (RuntimeException ignored) {
                // 页面已销毁时监听者可能抛异常，不得影响解析任务与缓存写入。
            }
        });
    }

    private void dispatchError(String code, String message, String category, String requestKey,
                               int httpStatus, long retryAfterMillis, boolean rateLimited,
                               boolean accessRestricted, boolean cookieInvalid,
                               ParseCacheEntry fallback, long now, Listener listener) {
        dispatchOutcome(ParseOutcome.error(code, message, category, requestKey, httpStatus,
                retryAfterMillis, rateLimited, accessRestricted, cookieInvalid, fallback, now),
                listener);
    }

    // ---------- 本地缓存查找（L1 / L2） ----------

    private ParseCacheEntry findLocal(PlatformRouteResult route, long now) {
        PlatformType platform = route.platform;
        ParseLinkIdentity identity = LinkIdentityResolver.fromRoute(route);
        String key = identity.hasWorkId() ? identity.cacheKey : "";
        String alias = identity.normalizedUrl;
        ParseCacheEntry entry = key.isEmpty() ? null : getL1ByKey(key, now);
        if (entry == null && !alias.isEmpty()) {
            entry = getL1ByAlias(platform, alias, now);
        }
        if (entry == null && !key.isEmpty()) {
            try {
                entry = store.findByKey(key, now);
            } catch (SQLiteException e) {
                Log.w(TAG, "L2 read failed", e);
            }
        }
        if (entry == null && !alias.isEmpty()) {
            try {
                entry = store.findByAlias(platform, alias, now);
            } catch (SQLiteException e) {
                Log.w(TAG, "L2 alias read failed", e);
            }
        }
        if (entry != null) {
            if (now - entry.fetchedAt >= ParseCachePolicy.HARD_RETENTION_MS) {
                synchronized (l1Lock) {
                    removeL1Locked(entry.cacheKey);
                }
                return null;
            }
            entry.lastAccessAt = now;
            List<String> aliases = aliasesFor(entry, entry.result, null);
            if (!alias.isEmpty()) {
                addAlias(aliases, alias);
            }
            putL1(entry, aliases);
        }
        return entry;
    }

    private ParseCacheEntry findEntryByKey(String cacheKey, long now) {
        ParseCacheEntry entry = getL1ByKey(cacheKey, now);
        if (entry != null) {
            return entry;
        }
        try {
            entry = store.findByKey(cacheKey, now);
        } catch (SQLiteException e) {
            Log.w(TAG, "L2 read failed", e);
            return null;
        }
        if (entry != null) {
            entry.lastAccessAt = now;
            putL1(entry, aliasesFor(entry, entry.result, null));
        }
        return entry;
    }

    private void putL1(ParseCacheEntry entry, List<String> aliases) {
        if (entry == null || entry.cacheKey == null || entry.cacheKey.isEmpty()) {
            return;
        }
        synchronized (l1Lock) {
            l1.put(entry.cacheKey, entry);
            while (l1.size() > ParseCachePolicy.L1_MAX_ENTRIES) {
                Iterator<Map.Entry<String, ParseCacheEntry>> iterator = l1.entrySet().iterator();
                if (!iterator.hasNext()) {
                    break;
                }
                String victim = iterator.next().getKey();
                iterator.remove();
                removeAliasesForLocked(victim);
            }
            if (aliases != null) {
                for (String raw : aliases) {
                    String alias = LinkIdentityResolver.normalizeAlias(raw);
                    if (!alias.isEmpty()) {
                        l1Aliases.put(aliasMapKey(entry.platform, alias), entry.cacheKey);
                    }
                }
            }
            while (l1Aliases.size() > L1_ALIAS_MAX) {
                Iterator<Map.Entry<String, String>> iterator = l1Aliases.entrySet().iterator();
                if (!iterator.hasNext()) {
                    break;
                }
                iterator.next();
                iterator.remove();
            }
        }
    }

    private ParseCacheEntry getL1ByKey(String cacheKey, long now) {
        if (cacheKey == null || cacheKey.isEmpty()) {
            return null;
        }
        synchronized (l1Lock) {
            ParseCacheEntry entry = l1.get(cacheKey);
            if (entry == null) {
                return null;
            }
            if (now - entry.fetchedAt >= ParseCachePolicy.HARD_RETENTION_MS) {
                removeL1Locked(cacheKey);
                return null;
            }
            entry.lastAccessAt = now;
            return entry;
        }
    }

    private ParseCacheEntry getL1ByAlias(PlatformType platform, String aliasUrl, long now) {
        if (platform == null || aliasUrl == null || aliasUrl.trim().isEmpty()) {
            return null;
        }
        String alias = LinkIdentityResolver.normalizeAlias(aliasUrl);
        String mapKey = aliasMapKey(platform, alias);
        synchronized (l1Lock) {
            String key = l1Aliases.get(mapKey);
            if (key == null) {
                return null;
            }
            ParseCacheEntry entry = getL1ByKey(key, now);
            if (entry == null) {
                l1Aliases.remove(mapKey);
            }
            return entry;
        }
    }

    private void removeL1Locked(String cacheKey) {
        l1.remove(cacheKey);
        removeAliasesForLocked(cacheKey);
    }

    private void removeAliasesForLocked(String cacheKey) {
        Iterator<Map.Entry<String, String>> iterator = l1Aliases.entrySet().iterator();
        while (iterator.hasNext()) {
            if (cacheKey.equals(iterator.next().getValue())) {
                iterator.remove();
            }
        }
    }

    private static String aliasMapKey(PlatformType platform, String normalizedAlias) {
        return (platform == null ? "unknown" : platform.id) + "|" + normalizedAlias;
    }

    // ---------- 维护与下载失效标记 ----------

    /** 硬保留期（30 天）到期清理只删除解析缓存，不影响历史摘要、不触发解析。 */
    public int purgeHardExpired() {
        long now = clock.now();
        int removed = 0;
        try {
            removed = store.clearHardExpired(now);
        } catch (SQLiteException e) {
            Log.w(TAG, "purge failed", e);
        }
        synchronized (l1Lock) {
            Iterator<Map.Entry<String, ParseCacheEntry>> iterator = l1.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<String, ParseCacheEntry> next = iterator.next();
                if (next.getValue() == null || next.getValue().isHardExpired(now)) {
                    String key = next.getKey();
                    iterator.remove();
                    removeAliasesForLocked(key);
                }
            }
        }
        return removed;
    }

    /** 独立的清空解析缓存入口（不操作历史记录）。 */
    public void clearAllCache() {
        try {
            store.clearAll();
        } catch (SQLiteException e) {
            Log.w(TAG, "clear cache failed", e);
        }
        synchronized (l1Lock) {
            l1.clear();
            l1Aliases.clear();
        }
    }

    /** 下载遇到 401/403/410 时标记对应媒体 URL 可能失效，保留完整解析结果，不自动解析。 */
    public boolean markMediaUrlStale(String cacheKey, String sourceUrl) {
        if (cacheKey == null || cacheKey.isEmpty()) {
            return false;
        }
        long now = clock.now();
        boolean updated = false;
        try {
            updated = store.markMediaStale(cacheKey, sourceUrl, now);
        } catch (SQLiteException e) {
            Log.w(TAG, "mark stale failed", e);
        }
        ParseCacheEntry entry = null;
        try {
            entry = store.findByKey(cacheKey, now);
        } catch (SQLiteException e) {
            Log.w(TAG, "reload stale entry failed", e);
        }
        if (entry != null) {
            putL1(entry, aliasesFor(entry, entry.result, null));
            updated = true;
        } else {
            synchronized (l1Lock) {
                ParseCacheEntry cached = l1.get(cacheKey);
                if (cached != null) {
                    cached.mediaUrlsStale = true;
                    if (sourceUrl != null && !sourceUrl.trim().isEmpty()) {
                        cached.staleMediaUrls.add(sourceUrl.trim());
                    }
                    updated = true;
                }
            }
        }
        return updated;
    }

    /**
     * 按请求键取消该键下全部顶层请求（保留原有语义）：每个句柄独立判定；
     * 同一 Flight 上仍有其他监听者/父 Flight 依赖时保持执行，只有最后一个监听者取消才取消执行。
     * 需要只取消某一次 submit/refresh 时使用 {@link #cancelRequest(RequestId)}。
     */
    public boolean cancel(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        List<RequestHandle> handles = removeRequestHandles(key);
        return cancelHandles(handles);
    }

    /** 精确取消单次 submit()/refresh() 创建的请求，不影响同一 requestKey 下的其他 RequestHandle。 */
    public boolean cancelRequest(RequestId requestId) {
        if (requestId == null) {
            return false;
        }
        return cancelRequest(requestId.requestKey, requestId.requestToken);
    }

    /** 精确取消指定 requestKey + requestToken 的单个请求；token 不匹配时不做任何事。 */
    public boolean cancelRequest(String key, String requestToken) {
        if (key == null || key.isEmpty() || requestToken == null || requestToken.isEmpty()) {
            return false;
        }
        RequestHandle handle = removeRequestHandle(key, requestToken);
        if (handle == null) {
            return false;
        }
        return cancelHandles(Collections.singletonList(handle));
    }

    private boolean cancelHandles(List<RequestHandle> handles) {
        if (handles == null || handles.isEmpty()) {
            return false;
        }
        List<CancelPlan> plans = new ArrayList<>();
        boolean cancelledAny = false;
        for (RequestHandle handle : handles) {
            ParseSingleFlight.Join<FlightResult> join = null;
            boolean preStartCancel = false;
            synchronized (handle) {
                if (handle.finished.get()) {
                    continue;
                }
                if (handle.join == null) {
                    // 尚未启动的请求才在 handle 锁内标记；已启动请求的取消线性化由 control.gate 决定。
                    handle.preStartCancelled = true;
                    preStartCancel = true;
                } else {
                    join = handle.join;
                }
            }
            if (preStartCancel) {
                completeHandle(handle, cancelledFlightResult());
                cancelledAny = true;
                continue;
            }
            CancelPlan plan = prepareCancelJoin(join);
            if (plan != null) {
                plans.add(plan);
                cancelledAny = true;
            }
        }
        for (CancelPlan plan : plans) {
            applyCancelPlan(plan);
            plan.handle.deliver(cancelledFlightResult());
        }
        return cancelledAny;
    }

    private void applyCancelPlan(CancelPlan plan) {
        cancelDeadline(plan.control);
        cancelDeadline(plan.childControl);
        if (plan.control != null && activeControl.get() == plan.control) {
            engine.cancel();
        }
        if (plan.childControl != null && activeControl.get() == plan.childControl) {
            engine.cancel();
        }
    }

    private static void cancelDeadline(ParseTaskControl control) {
        if (control == null) {
            return;
        }
        RequestDeadline deadline = control.deadline;
        if (deadline != null) {
            deadline.cancel();
        }
    }

    private static boolean isCancelled(ParseTaskControl control,
                                       ParseSingleFlight.Flight<FlightResult> flight) {
        return control.cancelled.get() || flight.isFinished();
    }

    private static FlightResult cancelledFlightResult() {
        return FlightResult.failure(cancelledFailure(PlatformType.UNKNOWN));
    }

    public int inFlightCount() {
        return singleFlight.inFlightCount();
    }

    public int l1Size() {
        synchronized (l1Lock) {
            return l1.size();
        }
    }

    public void close() {
        parseQueue.shutdownNow();
        store.close();
    }

    private static ParserResult cancelledFailure(PlatformType platform) {
        return ParserResult.failureWithMeta(platform, "PARSE_CANCELLED", "解析已取消",
                0, "", false, false, "CANCELLED");
    }

    private static String messageOf(Throwable t) {
        if (t == null) {
            return "解析内部错误";
        }
        String message = t.getMessage();
        return message == null || message.trim().isEmpty()
                ? t.getClass().getSimpleName() : message;
    }

    private interface FlightRunner {
        void run(ParseSingleFlight.Join<FlightResult> join, ParseTaskControl control);
    }

    private static final class FlightStart {
        final ParseSingleFlight.Join<FlightResult> join;
        final FlightResult rejection;

        FlightStart(ParseSingleFlight.Join<FlightResult> join, FlightResult rejection) {
            this.join = join;
            this.rejection = rejection;
        }
    }

    private static final class ParseTaskControl {
        final String key;
        final ParseSingleFlight.Flight<FlightResult> flight;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final Object gate = new Object();
        boolean finished;
        boolean committed;
        volatile RequestDeadline deadline;
        ParseSingleFlight.Join<FlightResult> childJoin;
        String childKey;

        ParseTaskControl(String key, ParseSingleFlight.Flight<FlightResult> flight) {
            this.key = key;
            this.flight = flight;
        }
    }

    private static final class RequestHandle {
        final String requestKey;
        final String requestToken;
        final Listener listener;
        final ParseCacheEntry fallback;
        final boolean refreshed;
        final AtomicBoolean finished = new AtomicBoolean(false);
        volatile boolean preStartCancelled;
        volatile ParseSingleFlight.Join<FlightResult> join;

        RequestHandle(String requestKey, String requestToken, Listener listener,
                      ParseCacheEntry fallback, boolean refreshed) {
            this.requestKey = requestKey;
            this.requestToken = requestToken;
            this.listener = listener;
            this.fallback = fallback;
            this.refreshed = refreshed;
        }
    }

    private static final class CancelPlan {
        final ParseSingleFlight.CancelHandle<FlightResult> handle;
        final ParseTaskControl control;
        final ParseTaskControl childControl;

        CancelPlan(ParseSingleFlight.CancelHandle<FlightResult> handle,
                   ParseTaskControl control, ParseTaskControl childControl) {
            this.handle = handle;
            this.control = control;
            this.childControl = childControl;
        }
    }

    private static final class FlightResult {
        final ParseCacheEntry entry;
        final boolean fromCache;
        final ParserResult failure;

        private FlightResult(ParseCacheEntry entry, boolean fromCache, ParserResult failure) {
            this.entry = entry;
            this.fromCache = fromCache;
            this.failure = failure;
        }

        static FlightResult success(ParseCacheEntry entry) {
            return new FlightResult(entry, false, null);
        }

        static FlightResult cache(ParseCacheEntry entry) {
            return new FlightResult(entry, true, null);
        }

        static FlightResult failure(ParserResult failure) {
            return new FlightResult(null, false, failure);
        }
    }
}