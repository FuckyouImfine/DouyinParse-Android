package com.douyinparse.app.xhs.network;

/** 小红书页面请求结果，保留最终 URL 与 HTTP 状态码。 */
public final class XhsPage {
    public final String html;
    public final String finalUrl;
    public final int httpCode;

    public XhsPage(String html, String finalUrl, int httpCode) {
        this.html = html == null ? "" : html;
        this.finalUrl = finalUrl == null ? "" : finalUrl;
        this.httpCode = httpCode;
    }
}