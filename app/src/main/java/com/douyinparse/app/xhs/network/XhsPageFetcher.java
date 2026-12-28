package com.douyinparse.app.xhs.network;

import com.douyinparse.app.xhs.parser.XhsException;

/** 可替换的页面抓取接口，便于单元测试注入响应，不访问真实网络。 */
public interface XhsPageFetcher {
    XhsPage fetch(String normalizedUrl, String cookie) throws XhsException;

    /**
     * 取消当前在途请求（生产 XhsNetworkClient 实现会直接取消底层 OkHttp Call）。
     * 默认空实现兼容仅用于测试的简化 Fetcher；上层仍通过 generation 丢弃过期结果。
     */
    default void cancelActiveRequest() {
    }
}