package com.douyinparse.app.account;

import com.douyinparse.app.core.platform.PlatformType;

/** 登录/账号页使用的平台账号状态快照（不含完整 Cookie）。 */
public final class AccountSnapshot {
    public final PlatformType platform;
    public final String platformName;
    public final boolean hasCookie;
    public final CookieStatus cookieStatus;
    public final String accountName;
    public final String avatarUrl;
    public final String statusTitle;
    public final String statusDetail;
    public final String cookiePreview;
    public final long updatedAt;
    public final long lastValidatedAt;

    public AccountSnapshot(PlatformType platform, String platformName, boolean hasCookie,
                           CookieStatus cookieStatus, String accountName, String avatarUrl,
                           String statusTitle, String statusDetail, String cookiePreview,
                           long updatedAt, long lastValidatedAt) {
        this.platform = platform;
        this.platformName = platformName == null ? "" : platformName;
        this.hasCookie = hasCookie;
        this.cookieStatus = cookieStatus == null ? CookieStatus.NOT_CONFIGURED : cookieStatus;
        this.accountName = accountName == null ? "" : accountName;
        this.avatarUrl = avatarUrl == null ? "" : avatarUrl;
        this.statusTitle = statusTitle == null ? "" : statusTitle;
        this.statusDetail = statusDetail == null ? "" : statusDetail;
        this.cookiePreview = cookiePreview == null ? "" : cookiePreview;
        this.updatedAt = updatedAt;
        this.lastValidatedAt = lastValidatedAt;
    }
}