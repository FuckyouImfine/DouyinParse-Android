package com.douyinparse.app.core.parser;

import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;

/** 统一解析调用结果：成功时携带统一模型，失败时携带明确错误码与消息。 */
public final class ParserResult {

    public final PlatformType platformType;
    public final boolean success;
    public final UnifiedParseResult data;
    public final String errorCode;
    public final String errorMessage;

    private ParserResult(PlatformType platformType, boolean success, UnifiedParseResult data,
                         String errorCode, String errorMessage) {
        this.platformType = platformType == null ? PlatformType.UNKNOWN : platformType;
        this.success = success;
        this.data = data;
        this.errorCode = errorCode == null ? "" : errorCode;
        this.errorMessage = errorMessage == null ? "" : errorMessage;
    }

    public static ParserResult success(PlatformType platformType, UnifiedParseResult data) {
        return new ParserResult(platformType, true, data, "", "");
    }

    public static ParserResult failure(PlatformType platformType, String errorCode,
                                       String errorMessage) {
        return new ParserResult(platformType, false, null, errorCode, errorMessage);
    }
}