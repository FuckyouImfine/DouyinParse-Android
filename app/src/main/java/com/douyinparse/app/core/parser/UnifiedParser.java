package com.douyinparse.app.core.parser;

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
 */
public class UnifiedParser {

    private final Map<PlatformType, ParserAdapter> adapters =
            new EnumMap<>(PlatformType.class);
    private final PlatformRedirectResolver.HopFetcher hopFetcher;
    private final ExecutorService redirectExecutor = Executors.newSingleThreadExecutor();
    private final Object lock = new Object();
    private Future<?> pendingRedirect;
    private ParserAdapter activeAdapter;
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
        final int generation;
        synchronized (lock) {
            parseGeneration++;
            generation = parseGeneration;
            if (pendingRedirect != null) {
                pendingRedirect.cancel(true);
                pendingRedirect = null;
            }
            if (activeAdapter != null) {
                cancelQuietly(activeAdapter);
                activeAdapter = null;
            }
        }
        PlatformRouteResult route = inspect(input);
        if (!route.isSuccess()) {
            dispatch(callback, generation,
                    ParserResult.failure(route.platform, route.errorCode(), route.message));
            return;
        }
        if (PlatformDetector.requiresRedirectVerification(route.host)) {
            synchronized (lock) {
                pendingRedirect = redirectExecutor.submit(() -> {
                    PlatformRouteResult resolved =
                            PlatformRedirectResolver.resolveIfNeeded(route, hopFetcher);
                    if (isCancelled(generation)) {
                        return;
                    }
                    if (!resolved.isSuccess()) {
                        dispatch(callback, generation, ParserResult.failure(resolved.platform,
                                resolved.errorCode(), resolved.message));
                        return;
                    }
                    startAdapter(resolved, callback, generation);
                });
            }
            return;
        }
        startAdapter(route, callback, generation);
    }

    private void startAdapter(PlatformRouteResult route, ParserAdapter.Callback callback,
                              int generation) {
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
            try {
                // 在锁内完成启动，避免旧线程在锁外调用共享 Adapter 取消新请求任务。
                adapter.parse(route.normalizedUrl,
                        result -> dispatch(callback, generation, result));
            } catch (RuntimeException e) {
                dispatch(callback, generation, ParserResult.failure(route.platform,
                        "ADAPTER_EXCEPTION", adapterError(e)));
            }
        }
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
        synchronized (lock) {
            parseGeneration++;
            if (pendingRedirect != null) {
                pendingRedirect.cancel(true);
                pendingRedirect = null;
            }
            if (activeAdapter != null) {
                cancelQuietly(activeAdapter);
                activeAdapter = null;
            }
        }
    }
}