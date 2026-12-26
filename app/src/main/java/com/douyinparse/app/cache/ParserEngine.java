package com.douyinparse.app.cache;

import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.platform.PlatformRouteResult;

import java.util.concurrent.atomic.AtomicBoolean;

/** 解析仓库依赖的最小解析引擎抽象：生产实现对接 UnifiedParser，测试可注入可控假实现。 */
public interface ParserEngine {

    PlatformRouteResult inspect(CharSequence input);

    PlatformRouteResult resolveRedirect(PlatformRouteResult route);

    ParserResult parseBlocking(PlatformRouteResult resolvedRoute, long timeoutMs,
                               AtomicBoolean cancelFlag);

    void cancel();
}