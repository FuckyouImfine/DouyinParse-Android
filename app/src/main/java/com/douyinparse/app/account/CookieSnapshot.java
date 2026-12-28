package com.douyinparse.app.account;

import com.douyinparse.app.core.platform.PlatformType;

/** 面向 UI 的 Cookie 快照：只包含脱敏摘要和业务状态，绝不携带完整 Cookie。 */
public final class CookieSnapshot {
    public final PlatformType platform;
    public final boolean configured;
    public final String maskedPreview;
    public final long updatedAt;
    public final long lastValidatedAt;
    public final CookieStatus status;
    public final String reason;

    public CookieSnapshot(PlatformType platform, boolean configured, String maskedPreview,
                          long updatedAt, long lastValidatedAt, CookieStatus status, String reason) {
        this.platform = platform;
        this.configured = configured;
        this.maskedPreview = maskedPreview == null ? "" : maskedPreview;
        this.updatedAt = updatedAt;
        this.lastValidatedAt = lastValidatedAt;
        this.status = status == null ? CookieStatus.NOT_CONFIGURED : status;
        this.reason = reason == null ? "" : reason;
    }
}