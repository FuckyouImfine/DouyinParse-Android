package com.douyinparse.app.xhs.model;

/** 小红书接入状态。 */
public enum XhsIntegrationStatus {
    INTEGRATED("小红书解析模块已接入。"),
    NOT_INTEGRATED("小红书解析模块尚未完成合法来源接入，请稍后使用。");

    public final String userMessage;

    XhsIntegrationStatus(String userMessage) {
        this.userMessage = userMessage;
    }
}