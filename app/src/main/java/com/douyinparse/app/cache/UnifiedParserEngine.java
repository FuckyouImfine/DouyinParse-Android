package com.douyinparse.app.cache;

import androidx.annotation.Nullable;

import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.parser.UnifiedParser;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 生产解析引擎：重定向复用 PlatformRedirectResolver 安全逐跳校验；实际解析仍走现有
 * UnifiedParser 统一入口，不修改解析算法、签名或 Cookie 逻辑。
 *
 * 快手路径：只消费共享 RequestDeadline（剩余预算使用单调时钟），外层不再用独立墙钟超时
 * 提前终止或延长内部 15 秒预算；直接调用旧入口且未传 deadline 时，仅在快手入口创建一次。
 */
public final class UnifiedParserEngine implements ParserEngine {

    private static final long KUAISHOU_POLL_MS = 50L;

    private final UnifiedParser parser;
    private final PlatformRedirectResolver.HopFetcher hopFetcher;

    public UnifiedParserEngine(UnifiedParser parser) {
        this(parser, new PlatformRedirectResolver.OkHttpHopFetcher());
    }

    public UnifiedParserEngine(UnifiedParser parser,
                               PlatformRedirectResolver.HopFetcher hopFetcher) {
        this.parser = parser;
        this.hopFetcher = hopFetcher;
    }

    @Override
    public PlatformRouteResult inspect(CharSequence input) {
        return parser.inspect(input);
    }

    @Override
    public PlatformRouteResult resolveRedirect(PlatformRouteResult route) {
        return resolveRedirect(route, null);
    }

    @Override
    public PlatformRouteResult resolveRedirect(PlatformRouteResult route,
                                               @Nullable RequestDeadline deadline) {
        if (route == null || route.platform != PlatformType.KUAISHOU) {
            return PlatformRedirectResolver.resolveIfNeeded(route, hopFetcher);
        }
        RequestDeadline effective = deadline;
        boolean owned = false;
        if (effective == null) {
            effective = new RequestDeadline();
            effective.armExpiryWatchdog();
            owned = true;
        } else {
            effective.armExpiryWatchdog();
        }
        try {
            return PlatformRedirectResolver.resolveIfNeeded(route, hopFetcher, effective);
        } finally {
            if (owned) {
                effective.close();
            }
        }
    }

    @Override
    public ParserResult parseBlocking(PlatformRouteResult resolvedRoute, long timeoutMs,
                                      AtomicBoolean cancelFlag) {
        return parseBlocking(resolvedRoute, timeoutMs, cancelFlag, null);
    }

    @Override
    public ParserResult parseBlocking(PlatformRouteResult resolvedRoute, long timeoutMs,
                                      AtomicBoolean cancelFlag,
                                      @Nullable RequestDeadline deadline) {
        if (resolvedRoute == null || !resolvedRoute.isSuccess()) {
            return ParserResult.failure(PlatformType.UNKNOWN, "INVALID_ROUTE", "链接无效");
        }
        if (resolvedRoute.platform != PlatformType.KUAISHOU) {
            return parseBlockingLegacy(resolvedRoute, timeoutMs, cancelFlag);
        }
        RequestDeadline effective = deadline;
        boolean owned = false;
        if (effective == null) {
            effective = new RequestDeadline();
            effective.armExpiryWatchdog();
            owned = true;
        } else {
            effective.armExpiryWatchdog();
        }
        try {
            final RequestDeadline activeDeadline = effective;
            if (!activeDeadline.ensureActive()) {
                return deadlineFailure(resolvedRoute.platform, activeDeadline);
            }
            final CountDownLatch latch = new CountDownLatch(1);
            final AtomicReference<ParserResult> holder = new AtomicReference<>();
            parser.parse(resolvedRoute.normalizedUrl, result -> {
                holder.set(result);
                latch.countDown();
            }, activeDeadline);
            while (true) {
                if (cancelFlag != null && cancelFlag.get()) {
                    parser.cancel();
                    activeDeadline.terminate();
                    return ParserResult.failureWithMeta(resolvedRoute.platform,
                            "PARSE_CANCELLED", "解析已取消", 0, "", false, false,
                            "CANCELLED");
                }
                if (activeDeadline.isCancelled()) {
                    parser.cancel();
                    activeDeadline.terminate();
                    return ParserResult.failureWithMeta(resolvedRoute.platform,
                            "PARSE_CANCELLED", "解析已取消", 0, "", false, false,
                            "CANCELLED");
                }
                if (!activeDeadline.ensureActive()) {
                    ParserResult failure = deadlineFailure(resolvedRoute.platform, activeDeadline);
                    parser.cancel();
                    return failure;
                }
                long remaining = activeDeadline.remainingMillis();
                if (remaining <= 0L) {
                    ParserResult failure = deadlineFailure(resolvedRoute.platform, activeDeadline);
                    parser.cancel();
                    return failure;
                }
                try {
                    if (latch.await(Math.min(remaining, KUAISHOU_POLL_MS),
                            TimeUnit.MILLISECONDS)) {
                        break;
                    }
                } catch (InterruptedException e) {
                    parser.cancel();
                    activeDeadline.terminate();
                    Thread.currentThread().interrupt();
                    return ParserResult.failureWithMeta(resolvedRoute.platform,
                            "PARSE_CANCELLED", "解析已取消", 0, "", false, false,
                            "CANCELLED");
                }
            }
            ParserResult result = holder.get();
            if (result == null) {
                return ParserResult.failureWithMeta(resolvedRoute.platform,
                        "PARSE_EMPTY_RESULT", "解析器未返回结果", 0, "", false, false,
                        "UNKNOWN");
            }
            return result;
        } finally {
            if (owned) {
                effective.close();
            }
        }
    }

    private ParserResult parseBlockingLegacy(PlatformRouteResult resolvedRoute, long timeoutMs,
                                             AtomicBoolean cancelFlag) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<ParserResult> holder = new AtomicReference<>();
        parser.parse(resolvedRoute.normalizedUrl, result -> {
            holder.set(result);
            latch.countDown();
        });
        long deadline = System.currentTimeMillis() + Math.max(1L, timeoutMs);
        while (true) {
            if (cancelFlag != null && cancelFlag.get()) {
                parser.cancel();
                return ParserResult.failureWithMeta(resolvedRoute.platform, "PARSE_CANCELLED",
                        "解析已取消", 0, "", false, false, "CANCELLED");
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) {
                parser.cancel();
                return ParserResult.failureWithMeta(resolvedRoute.platform, "PARSE_TIMEOUT",
                        "解析超时，请稍后重试", 0, "", false, false, "TIMEOUT");
            }
            try {
                if (latch.await(Math.min(remaining, 100L), TimeUnit.MILLISECONDS)) {
                    break;
                }
            } catch (InterruptedException e) {
                parser.cancel();
                Thread.currentThread().interrupt();
                return ParserResult.failureWithMeta(resolvedRoute.platform, "PARSE_CANCELLED",
                        "解析已取消", 0, "", false, false, "CANCELLED");
            }
        }
        ParserResult result = holder.get();
        if (result == null) {
            return ParserResult.failureWithMeta(resolvedRoute.platform, "PARSE_EMPTY_RESULT",
                    "解析器未返回结果", 0, "", false, false, "UNKNOWN");
        }
        return result;
    }

    private static ParserResult deadlineFailure(PlatformType platform,
                                                RequestDeadline deadline) {
        if (deadline != null && deadline.isCancelled()) {
            return ParserResult.failureWithMeta(platform, "PARSE_CANCELLED",
                    "解析已取消", 0, "", false, false, "CANCELLED");
        }
        return ParserResult.failureWithMeta(platform, "PARSE_TIMEOUT",
                "解析超时，请稍后重试", 0, "", false, false, "TIMEOUT");
    }

    @Override
    public void cancel() {
        parser.cancel();
    }
}