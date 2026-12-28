package com.douyinparse.app.cache;

import androidx.annotation.Nullable;

import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.platform.PlatformRouteResult;

import java.util.concurrent.atomic.AtomicBoolean;

/** 解析仓库依赖的最小解析引擎抽象：生产实现对接 UnifiedParser，测试可注入可控假实现。 */
public interface ParserEngine {

    PlatformRouteResult inspect(CharSequence input);

    PlatformRouteResult resolveRedirect(PlatformRouteResult route);

    /**
     * 可选共享 deadline 重定向入口：快手路径由 ParseRepository 传入顶层唯一 deadline；
     * 既有假实现/抖音/小红书默认保持旧行为。
     */
    default PlatformRouteResult resolveRedirect(PlatformRouteResult route,
                                                @Nullable RequestDeadline deadline) {
        return resolveRedirect(route);
    }

    ParserResult parseBlocking(PlatformRouteResult resolvedRoute, long timeoutMs,
                               AtomicBoolean cancelFlag);

    /**
     * 可选共享 deadline 解析入口：快手路径外层只等待该 deadline 的剩余预算，
     * 不允许用 timeoutMs 提前终止、延长或重置内部预算。
     */
    default ParserResult parseBlocking(PlatformRouteResult resolvedRoute, long timeoutMs,
                                       AtomicBoolean cancelFlag,
                                       @Nullable RequestDeadline deadline) {
        return parseBlocking(resolvedRoute, timeoutMs, cancelFlag);
    }

    void cancel();
}