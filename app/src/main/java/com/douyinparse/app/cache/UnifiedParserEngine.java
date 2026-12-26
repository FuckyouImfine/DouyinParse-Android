package com.douyinparse.app.cache;

import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.parser.UnifiedParser;
import com.douyinparse.app.core.platform.PlatformDetector;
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
 * 调用方在单个后台线程中阻塞等待结果，避免不同请求互相 cancel。
 */
public final class UnifiedParserEngine implements ParserEngine {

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
        return PlatformRedirectResolver.resolveIfNeeded(route, hopFetcher);
    }

    @Override
    public ParserResult parseBlocking(PlatformRouteResult resolvedRoute, long timeoutMs,
                                      AtomicBoolean cancelFlag) {
        if (resolvedRoute == null || !resolvedRoute.isSuccess()) {
            return ParserResult.failure(PlatformType.UNKNOWN, "INVALID_ROUTE", "链接无效");
        }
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

    @Override
    public void cancel() {
        parser.cancel();
    }
}