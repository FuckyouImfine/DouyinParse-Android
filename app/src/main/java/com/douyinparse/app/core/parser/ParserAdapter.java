package com.douyinparse.app.core.parser;

import androidx.annotation.Nullable;

import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.platform.PlatformType;

/** 平台解析适配器统一接口。 */
public interface ParserAdapter {

    interface Callback {
        void onResult(ParserResult result);
    }

    boolean supports(String normalizedUrl);

    void parse(String normalizedUrl, Callback callback);

    /**
     * 可选共享 deadline 入口：快手实现只消费该对象，不创建/重置；
     * 抖音、小红书等既有适配器默认忽略 deadline，保持原行为不变。
     */
    default void parse(String normalizedUrl, Callback callback,
                       @Nullable RequestDeadline deadline) {
        parse(normalizedUrl, callback);
    }

    void cancel();

    PlatformType getPlatformType();
}