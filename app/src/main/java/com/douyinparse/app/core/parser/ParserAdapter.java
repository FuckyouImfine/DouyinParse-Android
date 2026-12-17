package com.douyinparse.app.core.parser;

import com.douyinparse.app.core.platform.PlatformType;

/** 平台解析适配器统一接口。 */
public interface ParserAdapter {

    interface Callback {
        void onResult(ParserResult result);
    }

    boolean supports(String normalizedUrl);

    void parse(String normalizedUrl, Callback callback);

    void cancel();

    PlatformType getPlatformType();
}