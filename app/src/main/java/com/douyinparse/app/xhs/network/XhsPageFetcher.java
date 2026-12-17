package com.douyinparse.app.xhs.network;

import com.douyinparse.app.xhs.parser.XhsException;

/** 可替换的页面抓取接口，便于单元测试注入响应，不访问真实网络。 */
public interface XhsPageFetcher {
    XhsPage fetch(String normalizedUrl, String cookie) throws XhsException;
}