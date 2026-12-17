package com.douyinparse.app.core;

/**
 * 全应用统一 User-Agent：抖音 API、小红书接口、短链解析、下载中心与桌面 WebView 均使用同一值，
 * 避免各入口 UA 不一致触发风控或页面兼容问题。
 */
public final class UnifiedUserAgent {

    public static final String VALUE =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36";

    private UnifiedUserAgent() {
    }
}