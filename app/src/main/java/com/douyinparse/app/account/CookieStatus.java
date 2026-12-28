package com.douyinparse.app.account;

/**
 * Cookie 业务状态语义。必须区分「未配置 / 已配置未验证 / 有效 / 失效 / 失败未知 / 网络不可用」，
 * 不允许仅凭字符串非空判为有效，也不允许把网络异常判为失效。
 */
public enum CookieStatus {
    NOT_CONFIGURED,
    UNVERIFIED,
    VALID,
    INVALID,
    FAILED_UNKNOWN,
    NETWORK_UNAVAILABLE
}