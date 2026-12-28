package com.douyinparse.app.account;

import android.content.Context;
import android.content.SharedPreferences;

import com.douyinparse.app.core.platform.PlatformType;

/**
 * 平台隔离的 Cookie 元数据存储（更新时间、最近检测结果、Cookie 指纹）。
 * 只保存脱敏状态与 SHA-256 指纹，禁止写入完整 Cookie 或 Cookie 片段。
 */
public final class CookieMetadataStore {

    public static final class Metadata {
        public long updatedAt;
        public long validatedAt;
        public CookieStatus status = CookieStatus.UNVERIFIED;
        public String reason = "";
        public String cookieHash = "";
    }

    private final Context context;

    public CookieMetadataStore(Context context) {
        this.context = context.getApplicationContext();
    }

    public Metadata load(PlatformType platform) {
        Metadata meta = new Metadata();
        SharedPreferences sp = prefs(platform);
        if (sp == null) {
            return meta;
        }
        meta.updatedAt = sp.getLong("updated_at", 0L);
        meta.validatedAt = sp.getLong("validated_at", 0L);
        meta.reason = sp.getString("reason", "");
        meta.cookieHash = sp.getString("cookie_hash", "");
        meta.status = parseStatus(sp.getString("status", ""));
        return meta;
    }

    public void save(PlatformType platform, Metadata meta) {
        SharedPreferences sp = prefs(platform);
        if (sp == null || meta == null) {
            return;
        }
        sp.edit()
                .putLong("updated_at", meta.updatedAt)
                .putLong("validated_at", meta.validatedAt)
                .putString("status", meta.status == null ? "" : meta.status.name())
                .putString("reason", meta.reason == null ? "" : meta.reason)
                .putString("cookie_hash", meta.cookieHash == null ? "" : meta.cookieHash)
                .apply();
    }

    public void clear(PlatformType platform) {
        SharedPreferences sp = prefs(platform);
        if (sp != null) {
            sp.edit().clear().apply();
        }
    }

    private SharedPreferences prefs(PlatformType platform) {
        if (platform == PlatformType.DOUYIN) {
            return context.getSharedPreferences("douyin_cookie_meta", Context.MODE_PRIVATE);
        }
        if (platform == PlatformType.XHS) {
            return context.getSharedPreferences("xhs_cookie_meta", Context.MODE_PRIVATE);
        }
        if (platform == PlatformType.KUAISHOU) {
            return context.getSharedPreferences("kuaishou_cookie_meta", Context.MODE_PRIVATE);
        }
        return null;
    }

    private static CookieStatus parseStatus(String raw) {
        if (raw == null || raw.isEmpty()) {
            return CookieStatus.UNVERIFIED;
        }
        try {
            CookieStatus status = CookieStatus.valueOf(raw);
            return status == CookieStatus.NOT_CONFIGURED ? CookieStatus.UNVERIFIED : status;
        } catch (IllegalArgumentException e) {
            return CookieStatus.UNVERIFIED;
        }
    }
}