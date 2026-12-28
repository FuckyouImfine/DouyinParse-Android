package com.douyinparse.app.core.parser;

import androidx.annotation.Nullable;

import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 统一解析调度器：
 * 输入 URL -> UrlValidationPolicy -> PlatformDetector -> 短链安全重定向 -> 对应 ParserAdapter -> 统一结果模型。
 * 快手路径消费外层传入的共享 RequestDeadline，自身不创建、不重置预算；其他平台保持原行为。
 */
public class UnifiedParser {

    private final Map<PlatformType, ParserAdapter> adapters =
            new EnumMap<>(PlatformType.class);
    private final PlatformRedirectResolver.HopFetcher hopFetcher;
    private final ExecutorService redirectExecutor = Executors.newSingleThreadExecutor();
    private final Object lock = new Object();
    private Future<?> pendingRedirect;
    private ParserAdapter activeAdapter;
    private RequestDeadline activeDeadline;
    private int parseGeneration;

    public UnifiedParser(ParserAdapter... adapters) {
        this(new PlatformRedirectResolver.OkHttpHopFetcher(), adapters);
    }

    public UnifiedParser(PlatformRedirectResolver.HopFetcher hopFetcher,
                         ParserAdapter... adapters) {
        this.hopFetcher = hopFetcher;
        if (adapters != null) {
            for (ParserAdapter adapter : adapters) {
                if (adapter != null && adapter.getPlatformType() != null) {
                    this.adapters.put(adapter.getPlatformType(), adapter);
                }
            }
        }
    }

    /** 只做安全校验与平台识别，不发起网络。 */
    public PlatformRouteResult inspect(CharSequence input) {
        return PlatformDetector.detect(input);
    }

    public void parse(CharSequence input, ParserAdapter.Callback callback) {
        parse(input, callback, null);
    }

    /**
     * 快手路径必须由调用方传入共享 deadline（通常来自 ParseRepository 或 UnifiedParserEngine）；
     * 抖音、小红书调用方不传 deadline，保持原行为。
     */
    public void parse(CharSequence input, ParserAdapter.Callback callback,
                      @Nullable RequestDeadline deadline) {
        final int generation;
        final RequestDeadline replacedDeadline;
        synchronized (lock) {
            parseGeneration++;
            generation = parseGeneration;
            replacedDeadline = activeDeadline;
            activeDeadline = null;
            if (pendingRedirect != null) {
                pendingRedirect.cancel(true);
                pendingRedirect = null;
            }
            if (activeAdapter != null) {
                cancelQuietly(activeAdapter);
                activeAdapter = null;
            }
        }
        if (replacedDeadline != null) {
            replacedDeadline.terminate();
        }
        PlatformRouteResult route = inspect(input);
        if (!route.isSuccess()) {
            dispatch(callback, generation,
                    ParserResult.failure(route.platform, route.errorCode(), route.message));
            return;
        }
        final boolean kuaishou = route.platform == PlatformType.KUAISHOU;
        if (kuaishou) {
            if (deadline == null) {
                dispatch(callback, generation, ParserResult.failureWithMeta(route.platform,
                        "KUAISHOU_DEADLINE_MISSING", "缺少共享请求超时预算",
                        0, "", false, false, "TIMEOUT"));
                return;
            }
            deadline.armExpiryWatchdog();
            if (!deadline.ensureActive()) {
                dispatch(callback, generation, deadlineFailure(route.platform, deadline));
                return;
            }
            boolean staleDeadline = false;
            synchronized (lock) {
                if (generation != parseGeneration) {
                    staleDeadline = activeDeadline != deadline;
                } else {
                    activeDeadline = deadline;
                }
            }
            if (staleDeadline) {
                deadline.terminate();
                return;
            }
            if (generation != parseGeneration) {
                return;
            }
        }
        if (PlatformDetector.requiresRedirectVerification(route)) {
            synchronized (lock) {
                pendingRedirect = redirectExecutor.submit(() -> {
                    if (isCancelled(generation)) {
                        return;
                    }
                    PlatformRouteResult resolved = kuaishou
                            ? PlatformRedirectResolver.resolveIfNeeded(route, hopFetcher, deadline)
                            : PlatformRedirectResolver.resolveIfNeeded(route, hopFetcher);
                    if (isCancelled(generation)) {
                        return;
                    }
                    if (!resolved.isSuccess()) {
                        if (kuaishou && resolved.error == PlatformRouteResult.Error.REDIRECT_TIMEOUT) {
                            dispatch(callback, generation, ParserResult.failureWithMeta(
                                    route.platform, "PARSE_TIMEOUT", "解析超时，请稍后重试",
                                    0, "", false, false, "TIMEOUT"));
                        } else {
                            dispatch(callback, generation, ParserResult.failure(resolved.platform,
                                    resolved.errorCode(), resolved.message));
                        }
                        return;
                    }
                    if (kuaishou && !deadline.ensureActive()) {
                        dispatch(callback, generation, deadlineFailure(route.platform, deadline));
                        return;
                    }
                    startAdapter(resolved, callback, generation, deadline);
                });
            }
            return;
        }
        startAdapter(route, callback, generation, deadline);
    }

    private void startAdapter(PlatformRouteResult route, ParserAdapter.Callback callback,
                              int generation, @Nullable RequestDeadline deadline) {
        if (isCancelled(generation)) {
            return;
        }
        ParserAdapter adapter = adapters.get(route.platform);
        if (adapter == null) {
            dispatch(callback, generation, ParserResult.failure(route.platform,
                    "ADAPTER_NOT_FOUND", "暂不支持该平台"));
            return;
        }
        boolean supported;
        try {
            supported = adapter.supports(route.normalizedUrl);
        } catch (RuntimeException e) {
            dispatch(callback, generation, ParserResult.failure(route.platform,
                    "ADAPTER_EXCEPTION", adapterError(e)));
            return;
        }
        if (!supported) {
            dispatch(callback, generation, ParserResult.failure(route.platform,
                    "ADAPTER_UNSUPPORTED", "链接与平台解析器不匹配"));
            return;
        }
        synchronized (lock) {
            if (generation != parseGeneration) {
                return;
            }
            activeAdapter = adapter;
            if (route.platform == PlatformType.KUAISHOU && deadline != null) {
                activeDeadline = deadline;
            }
            try {
                // 在锁内完成启动，避免旧线程在锁外调用共享 Adapter 取消新请求任务。
                if (route.platform == PlatformType.KUAISHOU && deadline != null) {
                    adapter.parse(route.normalizedUrl,
                            result -> dispatch(callback, generation, result), deadline);
                } else {
                    adapter.parse(route.normalizedUrl,
                            result -> dispatch(callback, generation, result));
                }
            } catch (RuntimeException e) {
                dispatch(callback, generation, ParserResult.failure(route.platform,
                        "ADAPTER_EXCEPTION", adapterError(e)));
            }
        }
    }

    private static ParserResult deadlineFailure(PlatformType platform,
                                                RequestDeadline deadline) {
        if (deadline.isCancelled()) {
            return ParserResult.failureWithMeta(platform, "PARSE_CANCELLED",
                    "解析已取消", 0, "", false, false, "CANCELLED");
        }
        return ParserResult.failureWithMeta(platform, "PARSE_TIMEOUT",
                "解析超时，请稍后重试", 0, "", false, false, "TIMEOUT");
    }

    private static String adapterError(RuntimeException e) {
        String message = e.getMessage();
        return message == null || message.trim().isEmpty() ? "解析器内部异常" : message;
    }

    private static void cancelQuietly(ParserAdapter adapter) {
        if (adapter == null) {
            return;
        }
        try {
            adapter.cancel();
        } catch (RuntimeException ignored) {
            // 取消异常不能阻断新请求启动或调用方线程。
        }
    }

    private void dispatch(ParserAdapter.Callback callback, int generation, ParserResult result) {
        if (callback != null && !isCancelled(generation)) {
            try {
                callback.onResult(result);
            } catch (RuntimeException ignored) {
                // 回调异常不能破坏解析器内部状态。
            }
        }
    }

    private boolean isCancelled(int generation) {
        synchronized (lock) {
            return generation != parseGeneration;
        }
    }

    public void cancel() {
        RequestDeadline deadlineToCancel;
        synchronized (lock) {
            parseGeneration++;
            if (pendingRedirect != null) {
                pendingRedirect.cancel(true);
                pendingRedirect = null;
            }
            deadlineToCancel = activeDeadline;
            activeDeadline = null;
            if (activeAdapter != null) {
                cancelQuietly(activeAdapter);
                activeAdapter = null;
            }
        }
        if (deadlineToCancel != null) {
            deadlineToCancel.terminate();
        }
    }
}