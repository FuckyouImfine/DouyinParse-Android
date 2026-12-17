package com.douyinparse.app.xhs.adapter;

import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.core.parser.ParserAdapter;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.xhs.model.XhsIntegrationStatus;

/**
 * 小红书适配器占位：只做平台识别与明确未接入提示，绝不返回伪造解析结果。
 * 未获得许可证及迁移授权前，不复制/改写 XHS 源码。
 */
public final class XhsParserAdapter implements ParserAdapter {

    public static final String ERROR_NOT_INTEGRATED = "XHS_NOT_INTEGRATED";

    private final XhsIntegrationStatus status;

    public XhsParserAdapter() {
        this(XhsIntegrationStatus.NOT_INTEGRATED);
    }

    public XhsParserAdapter(XhsIntegrationStatus status) {
        this.status = status == null ? XhsIntegrationStatus.NOT_INTEGRATED : status;
    }

    public XhsIntegrationStatus getStatus() {
        return status;
    }

    @Override
    public boolean supports(String normalizedUrl) {
        return PlatformDetector.detectDirect(normalizedUrl).platform == PlatformType.XHS;
    }

    @Override
    public void parse(String normalizedUrl, Callback callback) {
        if (callback != null) {
            callback.onResult(ParserResult.failure(PlatformType.XHS, ERROR_NOT_INTEGRATED,
                    status.userMessage));
        }
    }

    @Override
    public void cancel() {
        // 当前无实际 XHS 网络任务。
    }

    @Override
    public PlatformType getPlatformType() {
        return PlatformType.XHS;
    }
}