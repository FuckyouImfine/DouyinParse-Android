package com.douyinparse.app.xhs.model;

/** 小红书接入状态；当前仅接口占位，不包含任何 XHS 解析实现。 */
public enum XhsIntegrationStatus {
    NOT_INTEGRATED("小红书解析模块尚未完成合法来源接入，请稍后使用。");

    public final String userMessage;

    XhsIntegrationStatus(String userMessage) {
        this.userMessage = userMessage;
    }
}